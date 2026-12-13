// node --test chrome-extension/test — exercises cdp-file-uploader.js against test doubles of the chrome.* APIs
// and the CDP session, so the hostPath / rename / failure-reason paths are checked without a browser.
const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');

const WINDOWS_PDF = 'e:\\projects\\ai-job-search-gemini\\cv\\tailored\\Andrei Sakhno CV - Backend Product Engineer.pdf';
const RENAMED = 'Andrei Sakhno CV - Senior Java Developer.pdf';
const DOWNLOADS_DIR = 'C:\\Users\\tester\\Downloads\\job-searcher-uploads\\';
const PDF_BASE64 = Buffer.from('%PDF-1.4 test').toString('base64');
const PDF_SIZE = 53198;
const TAB_ID = 7;

/** Fake page: PREPARE/VERIFY/RELEASE answers plus a recorder of which paths CDP attached. */
function createHarness({ verify, readResult = { base64: PDF_BASE64, size: PDF_SIZE, type: 'application/pdf' }, failMethod } = {}) {
  const attachedPaths = [];
  let downloadedName = null;
  globalThis.self = globalThis;
  globalThis.chrome = {
    tabs: {
      async sendMessage(tabId, message) {
        assert.equal(tabId, TAB_ID);
        switch (message.type) {
          case 'BROWSER_PREPARE_UPLOAD':
            return { kind: 'input', selectorMatched: true, candidates: 1, ambiguous: false, input: { id: 'resume', filesAttached: 0 } };
          case 'BROWSER_VERIFY_UPLOAD':
            return verify(attachedPaths.at(-1));
          case 'BROWSER_RELEASE_UPLOAD':
            return { ok: true };
          default:
            throw new Error(`unexpected message ${message.type}`);
        }
      }
    },
    downloads: {
      async download({ filename }) { downloadedName = path.win32.basename(filename); return 1; },
      async search() { return [{ state: 'complete', filename: DOWNLOADS_DIR + downloadedName }]; },
      async erase() {},
      onChanged: { addListener() {}, removeListener() {} }
    }
  };
  const withCdpSession = async (tabId, run) => run(async (method, params) => {
    if (method === failMethod) throw new Error('Not allowed');
    if (method === 'Runtime.evaluate') return { result: { objectId: 'node-1' } };
    if (method === 'DOM.setFileInputFiles') { attachedPaths.push(params.files[0]); return {}; }
    if (method === 'Runtime.callFunctionOn') return { result: { value: readResult } };
    throw new Error(`unexpected CDP ${method}`);
  });
  delete require.cache[require.resolve('../cdp-file-uploader.js')];
  require('../cdp-file-uploader.js');
  return { uploader: globalThis.createCdpFileUploader({ withCdpSession }), attachedPaths };
}

const attachedVerify = (size) => (attachedPath) => ({
  found: true, changeFired: true, attachedSize: size, attachedName: path.win32.basename(attachedPath),
  input: { id: 'resume', filesAttached: 1 }, consumedByPage: false
});

test('Windows filePath is attached natively', async () => {
  const { uploader, attachedPaths } = createHarness({ verify: attachedVerify(PDF_SIZE) });
  const result = await uploader.upload(TAB_ID, { hostPath: WINDOWS_PDF, selector: 'input[type="file"]' });
  assert.equal(result.source, 'hostPath');
  assert.deepEqual(attachedPaths, [WINDOWS_PDF]);
  assert.ok(result.input.filesAttached > 0);
});

test('filePath + fileName override is renamed browser-side, no backend bytes needed', async () => {
  const { uploader, attachedPaths } = createHarness({ verify: attachedVerify(PDF_SIZE) });
  const result = await uploader.upload(TAB_ID, { hostPath: WINDOWS_PDF, filename: RENAMED, selector: 'input[type="file"]' });
  assert.equal(result.source, 'renamedCopy');
  assert.equal(result.filename, RENAMED);
  assert.equal(result.renamedFrom, WINDOWS_PDF);
  assert.deepEqual(attachedPaths, [WINDOWS_PDF, DOWNLOADS_DIR + RENAMED]);
  assert.ok(result.input.filesAttached > 0);
});

test('a page that consumes the file and resets the input still counts as attached', async () => {
  const { uploader } = createHarness({
    verify: () => ({ found: true, changeFired: true, attachedSize: PDF_SIZE, consumedByPage: true, input: { id: 'resume', filesAttached: 0 } })
  });
  const result = await uploader.upload(TAB_ID, { hostPath: WINDOWS_PDF, selector: 'input[type="file"]' });
  assert.equal(result.ok, true);
  assert.equal(result.consumedByPage, true);
});

test('an unreadable path reports the 0-byte reason', async () => {
  const { uploader } = createHarness({ verify: attachedVerify(0) });
  await assert.rejects(uploader.upload(TAB_ID, { hostPath: WINDOWS_PDF, selector: 'input[type="file"]' }), /attached 0 bytes/);
});

test('a CDP rejection surfaces the method and chrome.runtime.lastError text', async () => {
  const { uploader } = createHarness({ verify: attachedVerify(PDF_SIZE), failMethod: 'DOM.setFileInputFiles' });
  await assert.rejects(uploader.upload(TAB_ID, { hostPath: WINDOWS_PDF, selector: 'input[type="file"]' }),
      /CDP DOM\.setFileInputFiles failed: Not allowed/);
});

test('an unreadable path on rename reports why the browser could not read it', async () => {
  const { uploader } = createHarness({ verify: attachedVerify(PDF_SIZE), readResult: null });
  await assert.rejects(uploader.upload(TAB_ID, { hostPath: WINDOWS_PDF, filename: RENAMED, selector: 'input[type="file"]' }),
      /renamedCopy: browser could not read .* \(0 bytes/);
});
