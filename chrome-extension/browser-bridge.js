// MCP debug/browser bridge, loaded into background.js via importScripts. Owned by the service worker
// (not the side panel) so browser_* / linkedin_debug_* MCP calls keep working with the panel closed: the
// panel used to be the only poller, so closing it made every call sit out its full 30s timeout.
// Everything is wrapped in factories and exposed on `self` under three names only, since importScripts
// shares background.js's global scope.
(() => {
  const BROWSER_COMMANDS = Object.freeze({
    GET_TAB_INFO: 'BROWSER_GET_TAB_INFO',
    NAVIGATE: 'BROWSER_NAVIGATE',
    READ_PAGE: 'BROWSER_READ_PAGE',
    CLICK: 'BROWSER_CLICK',
    TYPE: 'BROWSER_TYPE',
    SELECT: 'BROWSER_SELECT',
    UPLOAD_FILE: 'BROWSER_UPLOAD_FILE',
    WAIT: 'BROWSER_WAIT',
    SCROLL: 'BROWSER_SCROLL',
    PRESS_KEY: 'BROWSER_PRESS_KEY',
    HOVER: 'BROWSER_HOVER',
    GET_ATTRIBUTE: 'BROWSER_GET_ATTRIBUTE',
    CHECK: 'BROWSER_CHECK',
    EVALUATE: 'BROWSER_EVALUATE',
    SCREENSHOT: 'BROWSER_SCREENSHOT',
    GET_DOWNLOADS: 'BROWSER_GET_DOWNLOADS',
    DISMISS_COOKIE_BANNER: 'BROWSER_DISMISS_COOKIE_BANNER',
    FILL_FORM: 'BROWSER_FILL_FORM',
    GET_CONSOLE_ERRORS: 'BROWSER_GET_CONSOLE_ERRORS',
    LIST_TABS: 'BROWSER_LIST_TABS',
    SWITCH_TAB: 'BROWSER_SWITCH_TAB'
  });
  const BROWSER_COMMAND_TYPES = new Set(Object.values(BROWSER_COMMANDS));
  const DEBUG_COMMANDS = Object.freeze({
    STORAGE_GET: 'DEBUG_STORAGE_GET',
    STORAGE_SET: 'DEBUG_STORAGE_SET',
    PANEL_TAB_INFO: 'DEBUG_PANEL_TAB_INFO',
    SCRAPE_LINKEDIN_CHAT: 'SCRAPE_LINKEDIN_CHAT_DEBUG'
  });
  const BROWSER_ELEMENT_EXISTS = 'BROWSER_ELEMENT_EXISTS';
  const BROWSER_COLLECT_FORM_ERRORS = 'BROWSER_COLLECT_FORM_ERRORS';
  // How long a click on a submit control is watched for a URL change before the page's validation errors are collected.
  const SUBMIT_CLICK_SETTLE_MS = 1500;
  const BROWSER_WAITING_COMMANDS = new Set([BROWSER_COMMANDS.NAVIGATE, BROWSER_COMMANDS.WAIT]);
  const BROWSER_NAVIGATE_LOAD_TIMEOUT_MS = 30000;
  // After a trusted click, how long to wait for a popup/new tab the click may have opened (onCreated fires async).
  const OPENED_TAB_PROBE_MS = 400;
  const CDP_MOUSE = Object.freeze({ MOVED: 'mouseMoved', PRESSED: 'mousePressed', RELEASED: 'mouseReleased', LEFT: 'left' });
  const BROWSER_WAIT_POLL_MS = 250;
  const BROWSER_TAB_STATUS_COMPLETE = 'complete';
  const TOP_FRAME_ID = 0;

  // content.js message types that only ever make sense answered by the tab's own top frame — manifest.json's
  // all_frames:true gives every ad/chat/recaptcha iframe its own content.js, and an untargeted send resolves
  // from whichever frame answers first (e.g. LinkedIn's invisible reCAPTCHA iframe making
  // SCRAPE_LINKEDIN_CHAT come back empty — "No messages found").
  const TOP_FRAME_DEBUG_MESSAGE_TYPES = new Set([
    'SCRAPE_FACEBOOK_GROUP_LIST', 'SCRAPE_FACEBOOK_POSTS', 'DEBUG_SCRAPE_FACEBOOK_POSTS', 'FACEBOOK_SCROLL_LOAD_MORE',
    'SCRAPE_LINKEDIN_CHAT', 'DEBUG_SCRAPE_LINKEDIN_CHAT', 'INSERT_LINKEDIN_REPLY', 'INSERT_AND_SEND_LINKEDIN_REPLY',
    'SEND_LINKEDIN_REPLY', 'CHECK_LINKEDIN_MESSAGES', 'LIST_ALL_LINKEDIN_CONVERSATIONS', 'OPEN_LINKEDIN_CONVERSATION',
    'INSERT_LINKEDIN_REPLY_INTO_CONVERSATION', 'DOWNLOAD_LINKEDIN_ATTACHMENT', 'DOWNLOAD_LINKEDIN_ATTACHMENT_VIA_BUTTON'
  ]);

  const POLL_INTERVAL_MS = 1000;
  const HEARTBEAT_TABS_PARAM = 'tabs';
  // Backend's ExtensionDebugCommandService treats >5s without a poll as "disconnected"; an alarm can't fire
  // more often than every 30s, so it only restarts a loop killed with the worker, it doesn't drive it.
  const WAKE_ALARM = 'browserBridgeWake';
  const WAKE_ALARM_PERIOD_MINUTES = 0.5;
  const ACTIVITY_STORAGE_KEY = 'mcpBridgeActivity';
  const ACTIVITY_KIND = Object.freeze({ BUSY: 'busy', WAITING: 'waiting' });

  // ---- JS evaluation -------------------------------------------------------------------------------

  const EVAL_WORLD = 'MAIN';
  const CDP_PROTOCOL_VERSION = '1.3';
  const EVAL_ERROR_PREFIX = 'EvalError';
  const CDP_ILLEGAL_RETURN = 'Illegal return statement';

  /**
   * Injected into the page by chrome.scripting.executeScript (and its source sent through
   * Runtime.callFunctionOn), so it must stay self-contained: only its arguments cross over. With
   * `script === null` it skips evaluation and serializes `preEvaluated` instead (the CDP path, where the
   * script already ran outside the page's CSP). Returns a JSON string of {result, type} or {error}.
   */
  async function evaluateInPage(script, timeoutMs, preEvaluated) {
    const PROBE = '__jobSearcherParseProbe__';
    const MAX_DEPTH = 6;
    const MAX_ITEMS = 200;
    const MAX_RESULT_CHARS = 200000;
    const TEXT_PREVIEW_CHARS = 80;

    const describeElement = (el) => {
      // A digit-leading id (Recruitify's "6checkbox0") is not a valid #id selector, so it is shown in the attribute form.
      const id = !el.id ? '' : /^-?[A-Za-z_][\w-]*$/.test(el.id) ? `#${el.id}` : `[id="${el.id}"]`;
      const cls = typeof el.className === 'string' && el.className.trim()
        ? '.' + el.className.trim().split(/\s+/).join('.') : '';
      const text = (el.textContent || '').trim().slice(0, TEXT_PREVIEW_CHARS);
      return `<${el.tagName.toLowerCase()}${id}${cls}>${text ? ' ' + text : ''}`;
    };

    const toPlain = (value, depth, seen) => {
      if (value === null || typeof value === 'boolean' || typeof value === 'string') return value;
      if (typeof value === 'number') return Number.isFinite(value) ? value : String(value);
      if (typeof value === 'undefined') return null;
      if (typeof value === 'bigint') return `${value}n`;
      if (typeof value === 'symbol') return value.toString();
      if (typeof value === 'function') return `[Function ${value.name || 'anonymous'}]`;
      if (value === window) return '[Window]';
      if (typeof Element !== 'undefined' && value instanceof Element) return describeElement(value);
      if (typeof Node !== 'undefined' && value instanceof Node) return `[${value.nodeName}]`;
      if (value instanceof Date) return value.toISOString();
      if (value instanceof RegExp) return String(value);
      if (value instanceof Error) return { name: value.name, message: value.message, stack: value.stack };
      if (seen.has(value)) return '[Circular]';
      const isList = Array.isArray(value) || (typeof NodeList !== 'undefined' && value instanceof NodeList)
        || (typeof HTMLCollection !== 'undefined' && value instanceof HTMLCollection);
      if (depth >= MAX_DEPTH) return isList ? `[Array(${value.length})]` : '[Object]';
      seen.add(value);
      try {
        if (isList) return Array.from(value).slice(0, MAX_ITEMS).map((v) => toPlain(v, depth + 1, seen));
        if (value instanceof Set) return Array.from(value).slice(0, MAX_ITEMS).map((v) => toPlain(v, depth + 1, seen));
        if (value instanceof Map) {
          return Object.fromEntries(Array.from(value).slice(0, MAX_ITEMS)
            .map(([k, v]) => [String(k), toPlain(v, depth + 1, seen)]));
        }
        const out = {};
        for (const key of Object.keys(value).slice(0, MAX_ITEMS)) {
          try { out[key] = toPlain(value[key], depth + 1, seen); } catch (e) { out[key] = `[Threw ${e?.message}]`; }
        }
        return out;
      } finally {
        seen.delete(value);
      }
    };

    // Parses without running anything: the leading throw fires before the first real statement. An
    // indirect eval keeps let/const local to itself, so the probe can't leave TDZ bindings behind.
    // Under a CSP without 'unsafe-eval' both this and the run below throw EvalError, which the caller
    // treats as "retry through CDP".
    const parsesAsProgram = (src) => {
      try { (0, eval)(`throw ${JSON.stringify(PROBE)};\n${src}`); } catch (e) {
        if (e instanceof EvalError) throw e;
        return e === PROBE;
      }
      return false;
    };

    try {
      const AsyncFunction = (async () => {}).constructor;
      const run = script === null
        ? preEvaluated
        : parsesAsProgram(script)
          ? (0, eval)(script) // console-style: value of the last expression
          : new AsyncFunction(script)(); // has top-level return/await: async function body
      let timer;
      const timeout = new Promise((_, reject) => {
        timer = setTimeout(() => reject(new Error(`script did not settle within ${timeoutMs}ms`)), timeoutMs);
      });
      const value = await Promise.race([Promise.resolve(run), timeout]).finally(() => clearTimeout(timer));
      const json = JSON.stringify({ result: toPlain(value, 0, new Set()), type: value === null ? 'null' : typeof value });
      return json.length <= MAX_RESULT_CHARS
        ? json
        : JSON.stringify({ result: json.slice(0, MAX_RESULT_CHARS), truncated: true, type: 'string' });
    } catch (e) {
      return JSON.stringify({ error: `${e?.name || 'Error'}: ${e?.message ?? e}` });
    }
  }

  /** Strategy 1: page's own realm via executeScript — sees React/Vue internals, but its eval obeys the page CSP. */
  async function evaluateViaScripting(tabId, frameId, script, timeoutMs) {
    const [injection] = await chrome.scripting.executeScript({
      target: { tabId, frameIds: [frameId] },
      world: EVAL_WORLD,
      func: evaluateInPage,
      args: [script, timeoutMs, null]
    });
    if (typeof injection?.result !== 'string') throw new Error('script produced no result (page navigated or blocked injection?)');
    return JSON.parse(injection.result);
  }

  const withTimeout = (promise, timeoutMs, message) => {
    let timer;
    const timeout = new Promise((_, reject) => { timer = setTimeout(() => reject(new Error(message)), timeoutMs); });
    return Promise.race([promise, timeout]).finally(() => clearTimeout(timer));
  };

  const cdpException = (details) => details?.exception?.description || details?.text || 'script threw';

  /**
   * Strategy 2, top frame only: DevTools-protocol Runtime.evaluate compiles the script outside the page's
   * CSP (same as typing it into the DevTools console), so it works on eRecruiter/Workday/banking portals
   * whose script-src lacks 'unsafe-eval'. Shows Chrome's "started debugging this browser" bar while attached.
   */
  async function evaluateViaDebugger(tabId, script, timeoutMs) {
    return withCdpSession(tabId, async (send) => {
      const runOnce = (expression) => send('Runtime.evaluate', {
        expression, awaitPromise: true, replMode: true, userGesture: true, returnByValue: false
      });
      let evaluated = await withTimeout(runOnce(script), timeoutMs, `script did not settle within ${timeoutMs}ms`);
      if (cdpException(evaluated.exceptionDetails).includes(CDP_ILLEGAL_RETURN)) {
        evaluated = await withTimeout(runOnce(`(async () => {\n${script}\n})()`), timeoutMs,
          `script did not settle within ${timeoutMs}ms`);
      }
      if (evaluated.exceptionDetails) return { error: cdpException(evaluated.exceptionDetails) };
      const { result } = evaluated;
      if (!result.objectId) {
        const value = result.unserializableValue ?? result.value ?? null;
        return { result: value, type: result.type };
      }
      const serialized = await send('Runtime.callFunctionOn', {
        objectId: result.objectId,
        functionDeclaration: evaluateInPage.toString(),
        arguments: [{ value: null }, { value: timeoutMs }, { objectId: result.objectId }],
        awaitPromise: true,
        returnByValue: true
      });
      if (serialized.exceptionDetails) return { error: cdpException(serialized.exceptionDetails) };
      return JSON.parse(serialized.result.value);
    });
  }

  /** Attaches the debugger to a tab's top frame for the duration of `run(send)`, always detaching after. */
  async function withCdpSession(tabId, run) {
    const target = { tabId };
    await chrome.debugger.attach(target, CDP_PROTOCOL_VERSION);
    try {
      return await run((method, params) => chrome.debugger.sendCommand(target, method, params));
    } finally {
      await chrome.debugger.detach(target).catch(() => {});
    }
  }

  /**
   * Clicks at viewport point `point` with real input events. Unlike el.click(), Chrome treats these as a trusted
   * user gesture, so a handler's window.open() is not popup-blocked.
   */
  function dispatchTrustedClick(tabId, point) {
    return withCdpSession(tabId, async (send) => {
      const base = { x: point.x, y: point.y, button: CDP_MOUSE.LEFT };
      await send('Input.dispatchMouseEvent', { ...base, type: CDP_MOUSE.MOVED });
      await send('Input.dispatchMouseEvent', { ...base, type: CDP_MOUSE.PRESSED, clickCount: 1 });
      await send('Input.dispatchMouseEvent', { ...base, type: CDP_MOUSE.RELEASED, clickCount: 1 });
    });
  }

  /** Runs `script` in a tab's frame: MAIN-world injection first, CDP fallback when the page CSP blocks eval. */
  function createPageEvaluator() {
    return {
      async evaluate(tabId, frameId, script, timeoutMs) {
        const outcome = await evaluateViaScripting(tabId, frameId, script, timeoutMs);
        const blockedByCsp = typeof outcome.error === 'string' && outcome.error.startsWith(EVAL_ERROR_PREFIX);
        if (!blockedByCsp || frameId !== TOP_FRAME_ID) return outcome;
        return { ...(await evaluateViaDebugger(tabId, script, timeoutMs)), via: 'debugger' };
      }
    };
  }

  // ---- Working tab ---------------------------------------------------------------------------------

  const WORKING_TAB_STORAGE_KEY = 'mcpBridgeWorkingTab';
  // A pin older than this belongs to a finished external-LLM session; the next command re-pins the active tab.
  const WORKING_TAB_IDLE_EXPIRY_MS = 30 * 60 * 1000;
  const NO_ACTIVE_TAB_ERROR = 'no active tab';
  const WORKING_TAB_CLOSED_ERROR = 'The working tab was closed by the user. Call browser_navigate with the URL '
    + 'you need: it will open a NEW tab and make it the working tab, then continue your work there.';
  const TAB_NOT_FOUND_ERROR = 'No open tab with this id (call browser_list_tabs for the current ids):';
  const WORKING_TAB_REOPENED_NOTE = 'The previous working tab was closed, so a new tab was opened; it is now the working tab.';

  /**
   * Pins the tab an external LLM works in, so browser_* commands keep targeting it after the user switches
   * tabs. The first command pins the then-active tab; once the pinned tab is closed every command fails with
   * WORKING_TAB_CLOSED_ERROR until a new one is pinned. State lives in chrome.storage.session to survive
   * service-worker eviction (tab ids don't outlive the browser session anyway).
   *
   * @param resolveActiveTab () => Promise<tab|undefined>, the fallback used when nothing is pinned
   */
  function createWorkingTabTracker({ resolveActiveTab }) {
    let state; // undefined = not loaded yet; null = nothing pinned

    async function load() {
      if (state === undefined) {
        const stored = await chrome.storage.session.get(WORKING_TAB_STORAGE_KEY).catch(() => ({}));
        state = stored[WORKING_TAB_STORAGE_KEY] || null;
      }
      return state;
    }

    async function save(next) {
      state = next;
      await chrome.storage.session.set({ [WORKING_TAB_STORAGE_KEY]: next }).catch(() => {});
    }

    async function pin(tab) {
      await save({ tabId: tab.id, closed: false, lastUsedAt: Date.now() });
      return tab;
    }

    /** @returns {{tab: object, closed: false} | {tab: null, closed: true}} */
    async function resolve() {
      const current = await load();
      if (!current || Date.now() - current.lastUsedAt > WORKING_TAB_IDLE_EXPIRY_MS) {
        const tab = await resolveActiveTab();
        if (!tab?.id) throw new Error(NO_ACTIVE_TAB_ERROR);
        return { tab: await pin(tab), closed: false };
      }
      const tab = current.closed ? null : await chrome.tabs.get(current.tabId).catch(() => null);
      if (!tab) {
        if (!current.closed) await save({ ...current, closed: true });
        return { tab: null, closed: true };
      }
      return { tab: await pin(tab), closed: false };
    }

    return {
      resolve,
      pin,
      peek: load,
      async require() {
        const { tab, closed } = await resolve();
        if (closed) throw new Error(WORKING_TAB_CLOSED_ERROR);
        return tab;
      }
    };
  }

  // ---- Command bridge ------------------------------------------------------------------------------

  const tabSummary = (t) => ({ id: t.id, url: t.url, title: t.title, windowId: t.windowId, active: t.active });
  const delay = (ms) => new Promise((r) => setTimeout(r, ms));

  /**
   * @param apiBase backend origin
   * @param evaluator see createPageEvaluator
   * @param preferredWindowIds () => windowIds with the side panel open, tried before the last-focused window
   * @param atsCspRelaxer see ats-csp-relaxer.js
   * @param fileUploader see cdp-file-uploader.js
   */
  function createBrowserCommandBridge({ apiBase, evaluator, preferredWindowIds, atsCspRelaxer, fileUploader }) {
    const activity = { [ACTIVITY_KIND.BUSY]: 0, [ACTIVITY_KIND.WAITING]: 0, reachable: false };
    let ticker = null;

    const publishActivity = () => chrome.storage.session.set({ [ACTIVITY_STORAGE_KEY]: { ...activity } }).catch(() => {});

    async function activeTab() {
      for (const windowId of preferredWindowIds()) {
        const [tab] = await chrome.tabs.query({ active: true, windowId });
        if (tab?.id) return tab;
      }
      const [tab] = await chrome.tabs.query({ active: true, lastFocusedWindow: true });
      return tab;
    }

    async function requireActiveTab() {
      const tab = await activeTab();
      if (!tab?.id) throw new Error(NO_ACTIVE_TAB_ERROR);
      return tab;
    }

    const workingTab = createWorkingTabTracker({ resolveActiveTab: activeTab });

    /**
     * The tab a page-level command acts on: the exact `payload.tabId` when given (no focus change, no re-pin,
     * no fallback to another tab), else the pinned working tab. Records the tab on `ctx` so execute() can echo it.
     */
    async function targetTab(payload, ctx) {
      const explicitId = payload.tabId;
      let tab;
      if (explicitId === undefined || explicitId === null) {
        tab = await workingTab.require();
      } else {
        tab = Number.isInteger(explicitId) ? await chrome.tabs.get(explicitId).catch(() => null) : null;
        if (!tab) throw new Error(`${TAB_NOT_FOUND_ERROR} ${explicitId}`);
      }
      ctx.tabId = tab.id;
      return tab;
    }

    async function waitForTabLoaded(tabId, timeoutMs) {
      const deadline = Date.now() + timeoutMs;
      while (Date.now() < deadline) {
        const tab = await chrome.tabs.get(tabId);
        if (tab.status === BROWSER_TAB_STATUS_COMPLETE) return { tab, loaded: true };
        await delay(BROWSER_WAIT_POLL_MS);
      }
      return { tab: await chrome.tabs.get(tabId), loaded: false };
    }

    const sendToTopFrame = (tabId, type, payload) =>
      chrome.tabs.sendMessage(tabId, { type, ...payload }, { frameId: TOP_FRAME_ID });

    /**
     * What a click led to: a URL change within `settleMs`, or — the URL staying put — the page's visible
     * validation errors / invalid fields / unsolved captcha, so a silently rejected submit explains itself.
     */
    async function observeClickOutcome(tabId, urlBefore, settleMs, openedTabs = []) {
      const deadline = Date.now() + settleMs;
      let tab;
      do {
        await delay(Math.min(BROWSER_WAIT_POLL_MS, Math.max(0, deadline - Date.now())));
        tab = await chrome.tabs.get(tabId).catch(() => null);
        if (!tab) return { urlChanged: false, tabClosed: true };
        if (tab.url !== urlBefore) return { urlChanged: true, urlBefore, url: tab.url };
        if (openedTabs.length) return { urlChanged: false, url: tab.url };
      } while (Date.now() < deadline);
      const diagnosis = await sendToTopFrame(tabId, BROWSER_COLLECT_FORM_ERRORS).catch(() => null);
      return { urlChanged: false, url: tab.url, ...(diagnosis && !diagnosis.error ? diagnosis : {}) };
    }

    /** Collects tabs opened by `openerTabId` (popups, target=_blank, window.open) until stop() is called. */
    function trackOpenedTabs(openerTabId) {
      const opened = [];
      const listener = (created) => { if (created.openerTabId === openerTabId) opened.push(created); };
      chrome.tabs.onCreated?.addListener(listener);
      return { opened, stop: () => chrome.tabs.onCreated?.removeListener(listener) };
    }

    /** Waits for the opened tab to load; unless the caller named a tab, pins it so the next command acts on it. */
    async function describeOpenedTab(created, pin) {
      const { tab } = await waitForTabLoaded(created.id, BROWSER_NAVIGATE_LOAD_TIMEOUT_MS).catch(() => ({ tab: created }));
      if (pin) await workingTab.pin(tab);
      return { id: tab.id, url: tab.url, title: tab.title };
    }

    /** Tries a trusted CDP click at the point content.js resolved; falls back to the synthetic click when CDP is unavailable. */
    async function clickTrusted(tabId, clicked, payload) {
      try {
        await dispatchTrustedClick(tabId, clicked.clickPoint);
        const { clickPoint, ...rest } = clicked;
        return { ...rest, trustedClick: true };
      } catch (e) {
        const fallback = await sendToTopFrame(tabId, BROWSER_COMMANDS.CLICK, { ...payload, deferClick: false });
        return { ...fallback, trustedClick: false };
      }
    }

    /** True when the caller (or a submit-like click) asked for a real settle window, not just the new-tab probe. */
    const settleMsRequested = (waitForNavigationMs, clicked, relayError) =>
      waitForNavigationMs !== undefined && waitForNavigationMs !== null || !!clicked?.submitLike || !!relayError;

    const localHandlers = {
      async [BROWSER_COMMANDS.LIST_TABS]() {
        const [tabs, pinned] = await Promise.all([chrome.tabs.query({}), workingTab.peek()]);
        const workingTabId = pinned && !pinned.closed ? pinned.tabId : null;
        return {
          workingTabId,
          tabs: tabs.map((t) => ({ ...tabSummary(t), status: t.status, working: t.id === workingTabId }))
        };
      },
      /** Brings an already-open tab (and its window) to the front without reloading it, and makes it the working tab. */
      async [BROWSER_COMMANDS.SWITCH_TAB]({ tabId }) {
        const tab = await chrome.tabs.get(tabId).catch(() => null);
        if (!tab) throw new Error(`${TAB_NOT_FOUND_ERROR} ${tabId}`);
        const activated = await chrome.tabs.update(tabId, { active: true });
        await chrome.windows.update(tab.windowId, { focused: true }).catch(() => {});
        await workingTab.pin(activated);
        return { ok: true, tab: tabSummary(activated) };
      },
      /**
       * Relayed like any page command, but answered from here: a submit that navigates unloads content.js
       * before it can reply, so the outcome (URL change vs. validation errors) has to be observed from outside.
       */
      async [BROWSER_COMMANDS.CLICK]({ waitForNavigationMs, tabId, trusted, pinOpenedTab, ...payload }, ctx) {
        const tab = await targetTab({ tabId }, ctx);
        const urlBefore = tab.url;
        const tracker = trackOpenedTabs(tab.id);
        try {
          let clicked;
          let relayError = null;
          try {
            clicked = await sendToTopFrame(tab.id, BROWSER_COMMANDS.CLICK, { ...payload, deferClick: trusted !== false });
            if (clicked?.clickPoint) clicked = await clickTrusted(tab.id, clicked, payload);
          } catch (e) {
            relayError = e;
          }
          if (clicked?.error) return clicked;
          let settleMs = waitForNavigationMs ?? (clicked?.submitLike || relayError ? SUBMIT_CLICK_SETTLE_MS : 0);
          if (!settleMs && clicked?.trustedClick) settleMs = OPENED_TAB_PROBE_MS;
          if (!settleMs) {
            if (relayError) throw relayError;
            return clicked;
          }
          const outcome = await observeClickOutcome(tab.id, urlBefore, settleMs, tracker.opened);
          const [created] = tracker.opened;
          if (created) {
            outcome.openedTab = await describeOpenedTab(created, pinOpenedTab !== false && (tabId === undefined || tabId === null));
          } else if (!settleMsRequested(waitForNavigationMs, clicked, relayError)) {
            if (relayError) throw relayError;
            return clicked;
          }
          if (relayError && !outcome.urlChanged && !created) throw relayError;
          return { ...(clicked || { ok: true }), ...outcome };
        } finally {
          tracker.stop();
        }
      },
      async [BROWSER_COMMANDS.GET_TAB_INFO]() {
        // `activeTab` is the pinned working tab (key kept for existing callers), not necessarily the focused one.
        const working = await workingTab.require();
        const allTabs = await chrome.tabs.query({});
        return { activeTab: tabSummary(working), allTabs: allTabs.map(tabSummary) };
      },
      /** A closed working tab is replaced here: the URL opens in a new tab, which becomes the working tab. */
      async [BROWSER_COMMANDS.NAVIGATE]({ url, newTab }, ctx) {
        if (!/^https?:\/\//i.test(url || '')) throw new Error('only http(s) URLs are allowed');
        const { tab: current, closed } = await workingTab.resolve();
        const openNew = newTab || closed;
        let target;
        if (openNew) {
          const windowId = current?.windowId ?? (await activeTab())?.windowId;
          target = await workingTab.pin(await atsCspRelaxer.openTab({ url, active: true, windowId }));
        } else {
          await atsCspRelaxer.relaxForTab(current.id);
          target = await chrome.tabs.update(current.id, { url });
        }
        await delay(BROWSER_WAIT_POLL_MS); // let the tab leave the previous page's "complete" status first
        const { tab, loaded } = await waitForTabLoaded(target.id, BROWSER_NAVIGATE_LOAD_TIMEOUT_MS);
        ctx.tabId = tab.id;
        return { ok: true, loaded, tab: tabSummary(tab), ...(closed ? { note: WORKING_TAB_REOPENED_NOTE } : {}) };
      },
      /** Polled from here rather than inside content.js so a navigation mid-wait doesn't kill the waiter along with the old page. */
      async [BROWSER_COMMANDS.WAIT]({ selector, urlContains, timeoutMs, tabId }, ctx) {
        const deadline = Date.now() + timeoutMs;
        let tab;
        while (Date.now() < deadline) {
          tab = await targetTab({ tabId }, ctx);
          const urlOk = !urlContains || (tab.url || '').includes(urlContains);
          const selectorOk = !selector || (urlOk && await chrome.tabs
            .sendMessage(tab.id, { type: BROWSER_ELEMENT_EXISTS, selector }, { frameId: TOP_FRAME_ID })
            .then((res) => res?.exists === true, () => false));
          if (urlOk && selectorOk) return { ok: true, url: tab.url, elapsedMs: timeoutMs - (deadline - Date.now()) };
          await delay(BROWSER_WAIT_POLL_MS);
        }
        throw new Error(`timed out after ${timeoutMs}ms (url: ${tab?.url})`);
      },
      async [BROWSER_COMMANDS.EVALUATE]({ script, timeoutMs, tabId }, ctx) {
        const tab = await targetTab({ tabId }, ctx);
        return { ...(await evaluator.evaluate(tab.id, TOP_FRAME_ID, script, timeoutMs)), url: tab.url };
      },
      async [BROWSER_COMMANDS.UPLOAD_FILE]({ tabId, ...payload }, ctx) {
        const tab = await targetTab({ tabId }, ctx);
        return { ...(await fileUploader.upload(tab.id, payload)), url: tab.url };
      },
      async [BROWSER_COMMANDS.SCREENSHOT]({ format, quality, tabId }, ctx) {
        const tab = await targetTab({ tabId }, ctx);
        if (!tab.active) {
          // captureVisibleTab only sees a window's foreground tab, so the working tab has to be brought forward.
          await chrome.tabs.update(tab.id, { active: true });
          await delay(BROWSER_WAIT_POLL_MS);
        }
        const dataUrl = await chrome.tabs.captureVisibleTab(tab.windowId, { format, quality });
        return { dataUrl, tabId: tab.id, url: tab.url, title: tab.title };
      },
      async [BROWSER_COMMANDS.GET_DOWNLOADS]({ limit, query, state }) {
        const items = await chrome.downloads.search({
          orderBy: ['-startTime'],
          limit,
          ...(query ? { query: [query] } : {}),
          ...(state ? { state } : {})
        });
        return {
          downloads: items.map((d) => ({
            id: d.id, filename: d.filename, fileSize: d.fileSize, mime: d.mime, state: d.state, endTime: d.endTime ?? null
          }))
        };
      },
      // chrome.storage.local is shared across every extension context; `payload.keys` is a key, an array of keys, or omitted for the full store.
      [DEBUG_COMMANDS.STORAGE_GET]: (payload) => chrome.storage.local.get(payload.keys ?? null),
      // Overwrites each named top-level key wholesale — for manually recovering stuck state (e.g. a dedup counter).
      async [DEBUG_COMMANDS.STORAGE_SET](payload) {
        const entries = payload.entries || {};
        await chrome.storage.local.set(entries);
        return { ok: true, wrote: Object.keys(entries) };
      },
      // For diagnosing "Could not establish connection": which window/tab the bridge currently resolves to.
      async [DEBUG_COMMANDS.PANEL_TAB_INFO]() {
        const currentTab = await activeTab();
        const allTabs = await chrome.tabs.query({});
        return {
          panelWindowIds: [...preferredWindowIds()],
          workingTab: await workingTab.peek(),
          resolvedActiveTab: currentTab ? { id: currentTab.id, url: currentTab.url, windowId: currentTab.windowId } : null,
          allTabs: allTabs.map((t) => ({ id: t.id, url: t.url, windowId: t.windowId, active: t.active }))
        };
      },
      async [DEBUG_COMMANDS.SCRAPE_LINKEDIN_CHAT]() {
        const tab = await requireActiveTab();
        return chrome.tabs.sendMessage(tab.id, { type: 'DEBUG_SCRAPE_LINKEDIN_CHAT' }, { frameId: TOP_FRAME_ID });
      }
    };

    /**
     * Page-level browser_* commands go to the top frame's content.js; anything else is the generic
     * linkedin_debug_action relay — command.type is itself a content.js message type, forwarded verbatim.
     * browser_* commands target the pinned working tab; debug relays inspect whatever tab the user is looking at.
     */
    async function relayToTab(type, { tabId, ...payload }, ctx) {
      const isBrowserCommand = BROWSER_COMMAND_TYPES.has(type);
      const tab = isBrowserCommand ? await targetTab({ tabId }, ctx) : await requireActiveTab();
      const options = isBrowserCommand || TOP_FRAME_DEBUG_MESSAGE_TYPES.has(type)
        ? { frameId: TOP_FRAME_ID } : undefined;
      return chrome.tabs.sendMessage(tab.id, { type, ...payload }, options);
    }

    async function execute(command) {
      try {
        const payload = command.payload || {};
        const ctx = {};
        const local = localHandlers[command.type];
        const result = await (local ? local(payload, ctx) : relayToTab(command.type, payload, ctx));
        const isPlainObject = result && typeof result === 'object' && !Array.isArray(result);
        return ctx.tabId !== undefined && isPlainObject && result.tabId === undefined ? { ...result, tabId: ctx.tabId } : result;
      } catch (e) {
        return { error: e.message };
      }
    }

    async function withActivity(kind, run) {
      activity[kind]++;
      publishActivity();
      try {
        return await run();
      } finally {
        activity[kind]--;
        publishActivity();
      }
    }

    async function setReachable(reachable) {
      if (activity.reachable === reachable) return;
      activity.reachable = reachable;
      await publishActivity();
    }

    async function poll() {
      // Any extension API call resets the worker's 30s idle timer; fetch alone doesn't reliably. The tab
      // count rides along as the backend's heartbeat log detail.
      const tabCount = await chrome.tabs.query({}).then((tabs) => tabs.length, () => null);
      let command;
      try {
        const query = tabCount == null ? '' : `?${HEARTBEAT_TABS_PARAM}=${tabCount}`;
        const res = await fetch(`${apiBase}/api/extension/debug/next-command${query}`);
        await setReachable(res.ok);
        if (res.status === 204 || !res.ok) return; // 204 = nothing queued right now
        command = await res.json();
      } catch (e) {
        await setReachable(false);
        return;
      }
      const kind = BROWSER_WAITING_COMMANDS.has(command.type) ? ACTIVITY_KIND.WAITING : ACTIVITY_KIND.BUSY;
      const result = await withActivity(kind, () => execute(command));
      try {
        await fetch(`${apiBase}/api/extension/debug/result/${encodeURIComponent(command.id)}`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(result || {})
        });
      } catch (e) {
        // best-effort — if this fails, the MCP tool call just times out with "no response" rather than hanging forever
      }
    }

    return {
      /** Idempotent; overlapping ticks may run several commands at once, same as the old panel loop. */
      start() {
        if (ticker) return;
        ticker = setInterval(poll, POLL_INTERVAL_MS);
        poll();
        chrome.alarms.get(WAKE_ALARM).then((existing) => {
          if (!existing) chrome.alarms.create(WAKE_ALARM, { periodInMinutes: WAKE_ALARM_PERIOD_MINUTES });
        });
      },
      isWakeAlarm: (alarm) => alarm.name === WAKE_ALARM
    };
  }

  self.createPageEvaluator = createPageEvaluator;
  self.withCdpSession = withCdpSession;
  self.createBrowserCommandBridge = createBrowserCommandBridge;
})();
