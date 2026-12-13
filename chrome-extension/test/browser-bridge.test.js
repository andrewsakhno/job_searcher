// node --test "chrome-extension/test/*.test.js" — drives browser-bridge.js's command loop against test doubles of the
// chrome.* APIs and the backend's next-command/result endpoints: tab listing/switching and click outcomes.
const test = require('node:test');
const assert = require('node:assert/strict');

const API_BASE = 'http://backend.test';
const WINDOW_ID = 3;
const FORM_TAB = { id: 11, url: 'https://ats.test/apply', title: 'Apply', windowId: WINDOW_ID, active: false, status: 'complete' };
const OTHER_TAB = { id: 12, url: 'https://other.test/', title: 'Other', windowId: WINDOW_ID, active: true, status: 'complete' };
const MISSING_TAB_ID = 999;
const SHORT_SETTLE_MS = 30;
const VALIDATION = { validationErrors: [{ text: 'Field is required' }], invalidFields: [{ name: 'location' }] };

/**
 * @param onMessage (tabId, message, tabs) => response for chrome.tabs.sendMessage; may throw or mutate `tabs`
 */
function createHarness({ onMessage = () => ({ ok: true }), cdpFails = false } = {}) {
  const tabs = new Map([FORM_TAB, OTHER_TAB].map((t) => [t.id, { ...t }]));
  const calls = { tabUpdates: [], windowUpdates: [], messages: [], cdp: [] };
  const createdListeners = new Set();
  const session = {};
  const queue = [];
  const results = new Map();
  let tick = null;

  globalThis.self = globalThis;
  globalThis.setInterval = (fn) => { tick = fn; return 1; };
  globalThis.chrome = {
    tabs: {
      async query(filter) {
        return [...tabs.values()].filter((t) => filter.active === undefined || t.active === filter.active);
      },
      async get(id) {
        if (!tabs.has(id)) throw new Error(`No tab with id: ${id}`);
        return { ...tabs.get(id) }; // a snapshot, like the real API
      },
      async update(id, props) {
        calls.tabUpdates.push({ id, props });
        if (props.active) tabs.forEach((t) => { t.active = t.id === id; });
        return { ...tabs.get(id) };
      },
      async sendMessage(tabId, message, options) {
        calls.messages.push({ tabId, type: message.type, frameId: options?.frameId });
        return onMessage(tabId, message, tabs);
      },
      onCreated: {
        addListener: (fn) => createdListeners.add(fn),
        removeListener: (fn) => createdListeners.delete(fn)
      }
    },
    debugger: {
      async attach() { if (cdpFails) throw new Error('debugger unavailable'); },
      async detach() {},
      async sendCommand(target, method, params) { calls.cdp.push({ method, type: params.type, x: params.x, y: params.y }); }
    },
    windows: { async update(id, props) { calls.windowUpdates.push({ id, props }); } },
    storage: {
      session: {
        async get(key) { return key in session ? { [key]: session[key] } : {}; },
        async set(entries) { Object.assign(session, entries); }
      }
    },
    alarms: { async get() { return {}; }, create() {} }
  };
  globalThis.fetch = async (url, init) => {
    if (!init) {
      const command = queue.shift();
      return command ? { ok: true, status: 200, json: async () => command } : { ok: true, status: 204 };
    }
    results.get(decodeURIComponent(url.split('/').pop()))(JSON.parse(init.body));
    return { ok: true, status: 200 };
  };

  delete require.cache[require.resolve('../browser-bridge.js')];
  require('../browser-bridge.js');
  const bridge = globalThis.createBrowserCommandBridge({
    apiBase: API_BASE, evaluator: {}, preferredWindowIds: () => [WINDOW_ID], atsCspRelaxer: {}, fileUploader: {}
  });
  bridge.start();

  let nextId = 0;
  /** Queues one command the way the backend would and resolves with what the bridge posts back. */
  function run(type, payload = {}) {
    const id = `cmd-${++nextId}`;
    const posted = new Promise((resolve) => results.set(id, resolve));
    queue.push({ id, type, payload });
    tick();
    return posted;
  }

  /** Simulates the browser opening a tab (as window.open from `openerTabId` would). */
  function openTab(tab) {
    tabs.set(tab.id, { ...tab });
    createdListeners.forEach((fn) => fn({ ...tab }));
  }

  return { run, calls, tabs, openTab };
}

test('browser_list_tabs lists every tab and flags the working one', async () => {
  const { run } = createHarness();
  const before = await run('BROWSER_LIST_TABS');
  assert.equal(before.workingTabId, null);
  assert.deepEqual(before.tabs.map((t) => t.id), [FORM_TAB.id, OTHER_TAB.id]);

  await run('BROWSER_SWITCH_TAB', { tabId: FORM_TAB.id });
  const after = await run('BROWSER_LIST_TABS');
  assert.equal(after.workingTabId, FORM_TAB.id);
  assert.deepEqual(after.tabs.filter((t) => t.working).map((t) => t.id), [FORM_TAB.id]);
});

test('browser_switch_tab activates the tab without reloading it and pins it as the working tab', async () => {
  const { run, calls } = createHarness();
  const result = await run('BROWSER_SWITCH_TAB', { tabId: FORM_TAB.id });
  assert.equal(result.ok, true);
  assert.equal(result.tab.id, FORM_TAB.id);
  assert.deepEqual(calls.tabUpdates, [{ id: FORM_TAB.id, props: { active: true } }]); // no url => no reload
  assert.deepEqual(calls.windowUpdates, [{ id: WINDOW_ID, props: { focused: true } }]);

  await run('BROWSER_READ_PAGE', { mode: 'interactive' });
  assert.deepEqual(calls.messages.at(-1), { tabId: FORM_TAB.id, type: 'BROWSER_READ_PAGE', frameId: 0 });
});

test('browser_switch_tab reports an unknown tab id', async () => {
  const { run, calls } = createHarness();
  const result = await run('BROWSER_SWITCH_TAB', { tabId: MISSING_TAB_ID });
  assert.match(result.error, /browser_list_tabs/);
  assert.match(result.error, new RegExp(String(MISSING_TAB_ID)));
  assert.deepEqual(calls.tabUpdates, []);
});

test('a submit click that leaves the URL unchanged returns the page validation errors', async () => {
  const { run, calls } = createHarness({
    onMessage: (tabId, message) => (message.type === 'BROWSER_CLICK' ? { ok: true, submitLike: true } : VALIDATION)
  });
  await run('BROWSER_SWITCH_TAB', { tabId: FORM_TAB.id });
  const result = await run('BROWSER_CLICK', { text: 'Apply', waitForNavigationMs: SHORT_SETTLE_MS });
  assert.equal(result.urlChanged, false);
  assert.equal(result.url, FORM_TAB.url);
  assert.deepEqual(result.validationErrors, VALIDATION.validationErrors);
  assert.deepEqual(result.invalidFields, VALIDATION.invalidFields);
  assert.deepEqual(calls.messages.map((m) => m.type), ['BROWSER_CLICK', 'BROWSER_COLLECT_FORM_ERRORS']);
  assert.equal(calls.messages[0].waitForNavigationMs, undefined);
});

test('a submit click that navigates reports the new URL even though the page never answered', async () => {
  const submittedUrl = 'https://ats.test/thank-you';
  const { run, calls } = createHarness({
    onMessage: (tabId, message, tabs) => {
      tabs.get(tabId).url = submittedUrl;
      throw new Error('The message port closed before a response was received.');
    }
  });
  await run('BROWSER_SWITCH_TAB', { tabId: FORM_TAB.id });
  const result = await run('BROWSER_CLICK', { selector: 'button[type="submit"]', waitForNavigationMs: SHORT_SETTLE_MS });
  assert.equal(result.ok, true);
  assert.equal(result.urlChanged, true);
  assert.equal(result.url, submittedUrl);
  assert.equal(result.urlBefore, FORM_TAB.url);
  assert.deepEqual(calls.messages.map((m) => m.type), ['BROWSER_CLICK']);
});

test('an ordinary click is returned as is, with no outcome watch', async () => {
  const clicked = { ok: true, submitLike: false, text: 'Next' };
  const { run, calls } = createHarness({ onMessage: () => clicked });
  await run('BROWSER_SWITCH_TAB', { tabId: FORM_TAB.id });
  assert.deepEqual(await run('BROWSER_CLICK', { text: 'Next' }), { ...clicked, tabId: FORM_TAB.id });
  assert.deepEqual(calls.messages.map((m) => m.type), ['BROWSER_CLICK']);
});

test('a failed click surfaces the page error instead of a fake success', async () => {
  const { run } = createHarness({ onMessage: () => ({ error: 'element not found' }) });
  await run('BROWSER_SWITCH_TAB', { tabId: FORM_TAB.id });
  assert.deepEqual(await run('BROWSER_CLICK', { text: 'Apply', waitForNavigationMs: SHORT_SETTLE_MS }), { error: 'element not found', tabId: FORM_TAB.id });
});

test('an explicit tabId targets that tab without switching focus or moving the working tab', async () => {
  const { run, calls } = createHarness({ onMessage: (tabId) => ({ ok: true, seenBy: tabId }) });
  await run('BROWSER_SWITCH_TAB', { tabId: OTHER_TAB.id });
  const updatesBefore = calls.tabUpdates.length;
  const windowUpdatesBefore = calls.windowUpdates.length;

  const result = await run('BROWSER_FILL_FORM', { tabId: FORM_TAB.id, fields: [] });

  assert.deepEqual(calls.messages.at(-1), { tabId: FORM_TAB.id, type: 'BROWSER_FILL_FORM', frameId: 0 });
  assert.equal(result.tabId, FORM_TAB.id);
  assert.equal(calls.tabUpdates.length, updatesBefore);
  assert.equal(calls.windowUpdates.length, windowUpdatesBefore);
  assert.equal((await run('BROWSER_LIST_TABS')).workingTabId, OTHER_TAB.id);

  await run('BROWSER_READ_PAGE', { mode: 'text' });
  assert.equal(calls.messages.at(-1).tabId, OTHER_TAB.id); // omitted tabId still means the working tab
});

test('tabId is not forwarded to the page and the working tab is echoed back when tabId is omitted', async () => {
  const seen = [];
  const { run } = createHarness({ onMessage: (tabId, message) => { seen.push(message); return { ok: true }; } });
  await run('BROWSER_SWITCH_TAB', { tabId: FORM_TAB.id });
  const result = await run('BROWSER_READ_PAGE', { mode: 'text', tabId: OTHER_TAB.id });
  assert.equal('tabId' in seen.at(-1), false);
  assert.equal(result.tabId, OTHER_TAB.id);
  assert.equal((await run('BROWSER_READ_PAGE', { mode: 'text' })).tabId, FORM_TAB.id);
});

test('an explicit tabId that was closed is a clear error, never a fallback to another tab', async () => {
  const { run, calls } = createHarness();
  await run('BROWSER_SWITCH_TAB', { tabId: FORM_TAB.id });
  const messagesBefore = calls.messages.length;
  const result = await run('BROWSER_EVALUATE', { tabId: MISSING_TAB_ID, script: '1' });
  assert.match(result.error, /browser_list_tabs/);
  assert.match(result.error, new RegExp(String(MISSING_TAB_ID)));
  assert.equal(calls.messages.length, messagesBefore);
  const click = await run('BROWSER_CLICK', { tabId: MISSING_TAB_ID, text: 'Next' });
  assert.match(click.error, new RegExp(String(MISSING_TAB_ID)));
});

test('an explicit tabId also applies to a submit click and its outcome watch', async () => {
  const { run, calls } = createHarness({ onMessage: (tabId, message) => (message.type === 'BROWSER_CLICK' ? { ok: true, submitLike: true } : VALIDATION) });
  await run('BROWSER_SWITCH_TAB', { tabId: OTHER_TAB.id });
  const result = await run('BROWSER_CLICK', { tabId: FORM_TAB.id, text: 'Apply', waitForNavigationMs: SHORT_SETTLE_MS });
  assert.deepEqual([...new Set(calls.messages.slice(-2).map((m) => m.tabId))], [FORM_TAB.id]);
  assert.equal(result.tabId, FORM_TAB.id);
  assert.equal(result.urlChanged, false);
});

const POPUP_TAB = { id: 21, url: 'https://external-ats.test/form', title: 'External ATS', windowId: WINDOW_ID, active: true, status: 'complete' };
const CLICK_POINT = { x: 40, y: 25 };

test('a trusted click dispatches CDP mouse events and reports a tab the click opened, pinning it as working tab', async () => {
  let harness;
  harness = createHarness({
    onMessage: (tabId, message) => {
      if (message.type === 'BROWSER_CLICK') {
        harness.openTab({ ...POPUP_TAB, openerTabId: tabId });
        return { ok: true, submitLike: false, clickPoint: CLICK_POINT };
      }
      return { ok: true };
    }
  });
  await harness.run('BROWSER_SWITCH_TAB', { tabId: FORM_TAB.id });
  const result = await harness.run('BROWSER_CLICK', { text: 'Continue' });
  assert.deepEqual(result.openedTab, { id: POPUP_TAB.id, url: POPUP_TAB.url, title: POPUP_TAB.title });
  assert.equal(result.trustedClick, true);
  assert.equal(result.clickPoint, undefined);
  assert.deepEqual(harness.calls.cdp.map((c) => c.type), ['mouseMoved', 'mousePressed', 'mouseReleased']);
  assert.deepEqual(harness.calls.cdp.map((c) => [c.x, c.y]), [[40, 25], [40, 25], [40, 25]]);
  const tabs = await harness.run('BROWSER_LIST_TABS');
  assert.equal(tabs.workingTabId, POPUP_TAB.id);
});

test('a tab opened by an unrelated tab is not attributed to the click', async () => {
  let harness;
  harness = createHarness({
    onMessage: (tabId, message) => {
      if (message.type === 'BROWSER_CLICK') {
        harness.openTab({ ...POPUP_TAB, openerTabId: OTHER_TAB.id });
        return { ok: true, clickPoint: CLICK_POINT };
      }
      return { ok: true };
    }
  });
  await harness.run('BROWSER_SWITCH_TAB', { tabId: FORM_TAB.id });
  const result = await harness.run('BROWSER_CLICK', { text: 'Continue' });
  assert.equal(result.openedTab, undefined);
});

test('an explicit tabId keeps the working tab when a click opens a new tab', async () => {
  let harness;
  harness = createHarness({
    onMessage: (tabId, message) => {
      if (message.type === 'BROWSER_CLICK') {
        harness.openTab({ ...POPUP_TAB, openerTabId: tabId });
        return { ok: true, clickPoint: CLICK_POINT };
      }
      return { ok: true };
    }
  });
  await harness.run('BROWSER_SWITCH_TAB', { tabId: OTHER_TAB.id });
  const result = await harness.run('BROWSER_CLICK', { tabId: FORM_TAB.id, text: 'Continue' });
  assert.equal(result.openedTab.id, POPUP_TAB.id);
  assert.equal((await harness.run('BROWSER_LIST_TABS')).workingTabId, OTHER_TAB.id);
});

test('when CDP is unavailable the click falls back to a synthetic click', async () => {
  const { run, calls } = createHarness({
    cdpFails: true,
    onMessage: (tabId, message) => (message.deferClick ? { ok: true, clickPoint: CLICK_POINT } : { ok: true, clicked: true })
  });
  await run('BROWSER_SWITCH_TAB', { tabId: FORM_TAB.id });
  const result = await run('BROWSER_CLICK', { text: 'Continue' });
  assert.equal(result.trustedClick, false);
  assert.equal(result.clicked, true);
  assert.deepEqual(calls.messages.map((m) => m.type), ['BROWSER_CLICK', 'BROWSER_CLICK']);
});

test('trusted:false skips deferral so content.js clicks synthetically', async () => {
  const seen = [];
  const { run, calls } = createHarness({ onMessage: (tabId, message) => { seen.push(message.deferClick); return { ok: true }; } });
  await run('BROWSER_SWITCH_TAB', { tabId: FORM_TAB.id });
  await run('BROWSER_CLICK', { text: 'Next', trusted: false });
  assert.deepEqual(seen, [false]);
  assert.deepEqual(calls.cdp, []);
});
