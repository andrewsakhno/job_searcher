// browser_upload_file through the DevTools protocol, loaded into background.js via importScripts.
// A content script can only fake `input.files` with DataTransfer, which Chromium ignores or rejects on many
// forms (Angular Material dialogs, React 18 dropzones); DOM.setFileInputFiles / Input.dispatchDragEvent
// attach a real file from the browser host's disk with trusted events instead. content.js still picks the
// target (it owns the selector/shadow-DOM heuristics) and tags it; this module only acts on the tagged node.
(() => {
  const TOP_FRAME_ID = 0;
  const MESSAGES = Object.freeze({
    PREPARE: 'BROWSER_PREPARE_UPLOAD',
    VERIFY: 'BROWSER_VERIFY_UPLOAD',
    RELEASE: 'BROWSER_RELEASE_UPLOAD',
    LEGACY_UPLOAD: 'BROWSER_UPLOAD_FILE'
  });
  const TARGET_KIND = Object.freeze({ INPUT: 'input', DROPZONE: 'dropzone' });
  const VIA = Object.freeze({ CDP: 'cdp', DATA_TRANSFER: 'dataTransfer' });
  const CDP_METHOD = Object.freeze({ SET_FILES: 'setFileInputFiles', DRAG_DROP: 'dispatchDragEvent' });
  // RENAMED_COPY: the browser reads hostPath itself and rewrites it under fileName — a rename that needs no
  // bytes from the backend (which, in Docker, usually can't see the Windows path at all).
  const FILE_SOURCE = Object.freeze({ HOST_PATH: 'hostPath', RENAMED_COPY: 'renamedCopy', MATERIALIZED: 'materialized' });
  const NO_FILE_ACCESS_HINT = 'file missing/locked, or the extension lacks "Allow access to file URLs"';
  const DETACHED_FILE_INPUT_EXPRESSION = `(() => { const i = document.createElement('input'); i.type = 'file'; return i; })()`;
  // Must match content.js's UPLOAD_TARGET_ATTR.
  const UPLOAD_TARGET_ATTR = 'data-job-searcher-upload-target';
  const DRAG_EVENT_TYPES = ['dragEnter', 'dragOver', 'drop'];
  const DRAG_OPERATION_COPY = 1;
  const UPLOAD_DOWNLOAD_DIR = 'job-searcher-uploads';
  const DOWNLOAD_TIMEOUT_MS = 30000;
  const DOWNLOAD_STATE = Object.freeze({ COMPLETE: 'complete', INTERRUPTED: 'interrupted' });
  // Characters Chrome's downloads API refuses in a target filename.
  const UNSAFE_FILENAME_CHARS = /[\\/:*?"<>|\u0000-\u001f]/g;

  const basename = (path) => path.split(/[\\/]/).pop();

  /** Self-contained: evaluated in the page by Runtime.evaluate, finds the tagged node through open shadow roots. */
  const findTaggedExpression = (token) => `(() => {
    const selector = ${JSON.stringify(`[${UPLOAD_TARGET_ATTR}="${token}"]`)};
    const search = (root) => {
      const direct = root.querySelector(selector);
      if (direct) return direct;
      for (const host of root.querySelectorAll('*')) {
        const deep = host.shadowRoot && search(host.shadowRoot);
        if (deep) return deep;
      }
      return null;
    };
    return search(document);
  })()`;

  function centerOfFunction() {
    this.scrollIntoView({ block: 'center' });
    const r = this.getBoundingClientRect();
    return { x: r.left + r.width / 2, y: r.top + r.height / 2 };
  }

  /** Self-contained: called on a detached file input DOM.setFileInputFiles just filled; resolves its bytes. */
  function readFirstFileFunction() {
    const file = this.files && this.files[0];
    if (!file) return Promise.resolve(null);
    return new Promise((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve({ base64: String(reader.result).split(',')[1] || '', size: file.size, type: file.type });
      reader.onerror = () => reject(new Error(reader.error ? reader.error.message : 'FileReader failed'));
      reader.readAsDataURL(file);
    });
  }

  /** Prefixes chrome.debugger rejections (chrome.runtime.lastError text) with the CDP method that failed. */
  const describingCdpErrors = (send) => async (method, params) => {
    try {
      return await send(method, params);
    } catch (e) {
      throw new Error(`CDP ${method} failed: ${e?.message || e}`);
    }
  };

  /** Why a CDP attach that threw nothing still left no file — returned to the MCP caller verbatim. */
  function attachFailureReason(verified, path) {
    if (!verified?.found) return 'upload target was removed from the page right after the attach';
    if (!verified.changeFired) return `DOM.setFileInputFiles had no effect on the input (no change event) for ${path}`;
    if (verified.attachedSize === 0) return `browser could not read ${path} (attached 0 bytes: ${NO_FILE_ACCESS_HINT})`;
    return `input stayed empty after attaching ${path} (${NO_FILE_ACCESS_HINT})`;
  }

  function waitForDownload(downloadId) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => finish(new Error(`upload file was not written within ${DOWNLOAD_TIMEOUT_MS}ms`)), DOWNLOAD_TIMEOUT_MS);
      const listener = (delta) => {
        if (delta.id !== downloadId || !delta.state) return;
        if (delta.state.current === DOWNLOAD_STATE.COMPLETE) finish(null);
        else if (delta.state.current === DOWNLOAD_STATE.INTERRUPTED) finish(new Error(`writing the upload file failed: ${delta.error?.current || 'interrupted'}`));
      };
      function finish(error) {
        clearTimeout(timer);
        chrome.downloads.onChanged.removeListener(listener);
        if (error) reject(error); else resolve();
      }
      chrome.downloads.onChanged.addListener(listener);
      // It may have completed before the listener was attached (small data: URLs often do).
      chrome.downloads.search({ id: downloadId }).then(([item]) => {
        if (item?.state === DOWNLOAD_STATE.COMPLETE) finish(null);
      });
    });
  }

  /** Writes base64 bytes to the browser host's Downloads/<dir>/<name> and returns that absolute path. */
  async function materializeOnHost(base64, filename, mime) {
    const safeName = (filename || 'upload').replace(UNSAFE_FILENAME_CHARS, '_');
    const downloadId = await chrome.downloads.download({
      url: `data:${mime || 'application/octet-stream'};base64,${base64}`,
      filename: `${UPLOAD_DOWNLOAD_DIR}/${safeName}`,
      conflictAction: 'overwrite',
      saveAs: false
    });
    await waitForDownload(downloadId);
    const [item] = await chrome.downloads.search({ id: downloadId });
    // Drop the history entry only — the file must stay on disk for the page to read it.
    await chrome.downloads.erase({ id: downloadId }).catch(() => {});
    if (!item?.filename) throw new Error('upload file was written but its path is unknown');
    return item.filename;
  }

  /**
   * @param withCdpSession (tabId, run(send)) => result — see browser-bridge.js
   */
  function createCdpFileUploader({ withCdpSession }) {
    const sendToTopFrame = (tabId, message) => chrome.tabs.sendMessage(tabId, message, { frameId: TOP_FRAME_ID });

    /** The browser reads its own disk through a throwaway input — no bytes cross the MCP/LLM boundary. */
    async function readHostFile(tabId, hostPath) {
      return withCdpSession(tabId, async (rawSend) => {
        const send = describingCdpErrors(rawSend);
        const { result } = await send('Runtime.evaluate', { expression: DETACHED_FILE_INPUT_EXPRESSION });
        await send('DOM.setFileInputFiles', { files: [hostPath], objectId: result.objectId });
        const read = await send('Runtime.callFunctionOn', {
          objectId: result.objectId, functionDeclaration: readFirstFileFunction.toString(), awaitPromise: true, returnByValue: true
        });
        if (read.exceptionDetails) {
          throw new Error(`reading ${hostPath} failed: ${read.exceptionDetails.exception?.description || read.exceptionDetails.text}`);
        }
        const file = read.result?.value;
        if (!file?.size) throw new Error(`browser could not read ${hostPath} (0 bytes: ${NO_FILE_ACCESS_HINT})`);
        return file;
      });
    }

    async function attachViaCdp(tabId, token, kind, path) {
      return withCdpSession(tabId, async (rawSend) => {
        const send = describingCdpErrors(rawSend);
        const { result, exceptionDetails } = await send('Runtime.evaluate', { expression: findTaggedExpression(token) });
        if (exceptionDetails || !result?.objectId) throw new Error('upload target disappeared before the file could be attached');
        if (kind === TARGET_KIND.INPUT) {
          await send('DOM.setFileInputFiles', { files: [path], objectId: result.objectId });
          return CDP_METHOD.SET_FILES;
        }
        const center = await send('Runtime.callFunctionOn', {
          objectId: result.objectId, functionDeclaration: centerOfFunction.toString(), returnByValue: true
        });
        const { x, y } = center.result.value;
        const data = { items: [], files: [path], dragOperationsMask: DRAG_OPERATION_COPY };
        for (const type of DRAG_EVENT_TYPES) await send('Input.dispatchDragEvent', { type, x, y, data });
        return CDP_METHOD.DRAG_DROP;
      });
    }

    /** Ordered (source, path) attempts: the raw host path first (no bytes to write), base64 materialized second. */
    function fileSources(tabId, kind, { hostPath, base64, filename, mime }) {
      const sources = [];
      // A renamed upload can't come from the raw path: the site sees the on-disk basename. A drop can't be
      // verified afterwards (the widget keeps the file), so when bytes are at hand a dropzone never gambles on the raw path.
      const renamed = filename && basename(hostPath || '') !== filename;
      if (hostPath && !renamed && !(kind === TARGET_KIND.DROPZONE && base64)) {
        sources.push({ source: FILE_SOURCE.HOST_PATH, path: async () => hostPath });
      }
      if (hostPath && renamed && !base64) {
        sources.push({
          source: FILE_SOURCE.RENAMED_COPY,
          path: async () => {
            const file = await readHostFile(tabId, hostPath);
            return materializeOnHost(file.base64, filename, mime || file.type);
          }
        });
      }
      if (base64) sources.push({ source: FILE_SOURCE.MATERIALIZED, path: () => materializeOnHost(base64, filename, mime) });
      return sources;
    }

    const attached = (kind, verified) => kind === TARGET_KIND.DROPZONE || (verified?.attachedSize ?? 0) > 0;

    return {
      async upload(tabId, payload) {
        const token = crypto.randomUUID();
        const prepared = await sendToTopFrame(tabId, { type: MESSAGES.PREPARE, selector: payload.selector, token });
        if (prepared?.error) throw new Error(prepared.error);
        const sources = fileSources(tabId, prepared.kind, payload);
        if (sources.length === 0) throw new Error('no file to upload: pass fileContentBase64 or filePath');
        const failures = [];
        try {
          for (const { source, path } of sources) {
            try {
              const resolvedPath = await path();
              const method = await attachViaCdp(tabId, token, prepared.kind, resolvedPath);
              const verified = await sendToTopFrame(tabId, { type: MESSAGES.VERIFY, token });
              if (!attached(prepared.kind, verified)) {
                failures.push(`${source}: ${attachFailureReason(verified, resolvedPath)}`);
                continue;
              }
              return {
                ok: true, via: VIA.CDP, method, source, path: resolvedPath, filename: basename(resolvedPath),
                attachedSize: verified?.attachedSize ?? null, consumedByPage: !!verified?.consumedByPage,
                ...(source === FILE_SOURCE.RENAMED_COPY ? { renamedFrom: payload.hostPath } : {}),
                kind: prepared.kind, selectorMatched: prepared.selectorMatched, input: verified.input ?? prepared.input,
                candidates: prepared.candidates, ambiguous: prepared.ambiguous
              };
            } catch (e) {
              failures.push(`${source}: ${e.message}`);
            }
          }
        } finally {
          await sendToTopFrame(tabId, { type: MESSAGES.RELEASE, token }).catch(() => {});
        }
        // Debugger unavailable (DevTools-protected page, another client attached) — last resort is the in-page DataTransfer path.
        if (payload.base64) {
          const legacy = await sendToTopFrame(tabId, { ...payload, type: MESSAGES.LEGACY_UPLOAD });
          return { ...legacy, via: VIA.DATA_TRANSFER, cdpFailures: failures };
        }
        throw new Error(`file upload failed (${failures.join('; ')}). If the file is not on the browser's machine, pass fileContentBase64.`);
      }
    };
  }

  self.createCdpFileUploader = createCdpFileUploader;
})();
