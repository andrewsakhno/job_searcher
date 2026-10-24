// Side panel: loads flattened vacancy data from the local server, lets the candidate toggle a
// "pick field" mode on the active tab's content script, and on FIELD_PICKED suggests the best
// matching data block before saving the (domain, xpath) -> dataKey mapping back to the server.
const API_BASE = 'http://localhost:8080';

// Mirrors background.js's FlowState — kept as a literal copy since background/content/sidepanel are
// separate unbundled scripts with no shared import; only the states this panel reacts to directly.
const FlowState = Object.freeze({
  NAVIGATING: 'NAVIGATING',
  VERIFYING_SITE: 'VERIFYING_SITE',
  SITE_UNKNOWN: 'SITE_UNKNOWN',
  READY: 'READY',
  RUNNING: 'RUNNING',
  DONE: 'DONE',
  ERROR: 'ERROR'
});

// Kept open for as long as this side panel document is alive — background.js listens for its
// connect/disconnect to know whether the panel is actually open, and goes inert for THIS window (no
// current-user tab tracking, no managed-contact continuation) the moment it disconnects (panel closed/
// hidden). The side panel is per-window (no per-tab sidePanel.setOptions here), so a candidate can have
// it open in several windows at once (e.g. one on LinkedIn, one on Facebook) — the port announces its
// own windowId right after connecting so background.js can track "open in window X" as a set rather
// than a single flag, and closing one window's panel doesn't wrongly disarm another window's.
const sidepanelPort = chrome.runtime.connect({ name: 'sidepanel' });
let sidepanelWindowId = null;
chrome.windows.getCurrent().then((win) => {
  sidepanelWindowId = win.id;
  sidepanelPort.postMessage({ type: 'ANNOUNCE_WINDOW', windowId: win.id });
}).catch(() => {});

// Fast poll for LinkedIn drafts approved for immediate send from the webapp or the Android
// Notification tab (see PushNotificationService/LinkedinReadyDraft) — while this panel is open, check
// every 3s instead of waiting for the 1-minute linkedinDraftPoll alarm, so "as soon as the model
// answered" and "instant send once approved" both actually feel instant. The interval is scoped to
// this document's lifetime, same as the port connect above — no explicit clearInterval needed, it's
// torn down automatically when the panel closes.
setInterval(() => {
  chrome.runtime.sendMessage({ type: 'POLL_LINKEDIN_APPROVED_SENDS' }).catch(() => {});
}, 3000);

// Mirrors AGENT_MODE_STORAGE_KEY (declared further below, next to loadAgentMode/the radio handlers)
// — read here too since the LinkedIn Auto-Check countdown needs it before that section runs.
let currentAgentMode = 'manual';

let currentBlocks = [];
let pickModeOn = false;
let pendingPick = null;
let cvState = 'none'; // 'none' | 'generating' | 'ready'
let cvPollTimer = null;

// Set while the pick panel is showing a field the "Flow" auto-apply button paused on — see
// background.js's FLOW_NEEDS_INPUT. Saving a mapping while this is set resumes that flow instead of
// just closing the panel.
let flowResumeJobId = null;
// Set while waiting on a CV generation the flow paused for (FLOW_NEEDS_CV) — separate from
// flowResumeJobId so an unrelated CV-status refresh (e.g. browsing a different vacancy) never
// accidentally resumes a paused flow for another jobId.
let flowWaitingForCv = null;
// jobId the currently-shown "Start Processing" button (FlowState.READY) belongs to.
let currentFlowJobId = null;

// Declared here (not next to the "Current user" auto-send section further below that owns it) because
// refreshManagedAutoSendCountdown() is called eagerly at script load (see the LINKEDIN_DRAFTS_UPDATED
// listener setup below) — a `let` declared later in the file would still be in its temporal dead zone
// at that point and throw "Cannot access 'autoSendTimer' before initialization" the moment the panel
// loads, since that synchronous check runs before the function's first `await`.
let autoSendTimer = null;

// Synthetic block for the file-attachment field: not part of the server's data blocks (it has no
// text value), but mapped through the same Pick-mode -> ExtensionFieldSelector flow as every other
// field so "Insert generated CV" below can look up which xpath on this domain holds the resume upload.
const CV_FILE_BLOCK = { key: 'cv.pdf', label: 'CV file attachment (PDF)', value: '(file — map via Pick field on page)', group: 'CV' };

const jobIdInput = document.getElementById('jobId');
const loadBtn = document.getElementById('loadBtn');
const pickBtn = document.getElementById('pickBtn');
const blocksEl = document.getElementById('blocks');
const statusEl = document.getElementById('status');
const cvStatusEl = document.getElementById('cvStatus');
const cvActionBtn = document.getElementById('cvActionBtn');
const pickPanel = document.getElementById('pickPanel');
const pickHint = document.getElementById('pickHint');
const pickSelect = document.getElementById('pickSelect');
const pickSave = document.getElementById('pickSave');
const pickCancel = document.getElementById('pickCancel');
const pickMarkupName = document.getElementById('pickMarkupName');
const pickMarkupText = document.getElementById('pickMarkupText');
const pickMarkupSave = document.getElementById('pickMarkupSave');
const pageMarkupsPanel = document.getElementById('pageMarkupsPanel');
const pageMarkupsList = document.getElementById('pageMarkupsList');
const pageMarkupsApplyBtn = document.getElementById('pageMarkupsApplyBtn');
const pageMarkupsStatus = document.getElementById('pageMarkupsStatus');
const flowPanel = document.getElementById('flowPanel');
const flowStartBtn = document.getElementById('flowStartBtn');
const webappConnectionDot = document.getElementById('webappConnectionDot');
const linkedinIntervalInput = document.getElementById('linkedinIntervalInput');
const linkedinIntervalSaveBtn = document.getElementById('linkedinIntervalSaveBtn');
const linkedinIntervalStatus = document.getElementById('linkedinIntervalStatus');
const linkedinNextCheckTimer = document.getElementById('linkedinNextCheckTimer');
const linkedinForceCheckBtn = document.getElementById('linkedinForceCheckBtn');
const agentModeRadios = document.querySelectorAll('input[name="agentMode"]');
const agentStartBtn = document.getElementById('agentStartBtn');
const linkedinExternalBanner = document.getElementById('linkedinExternalBanner');
const agentStopBtn = document.getElementById('agentStopBtn');
const agentStatus = document.getElementById('agentStatus');
const agentLlmPendingStatus = document.getElementById('agentLlmPendingStatus');
const agentConfirmWrap = document.getElementById('agentConfirmWrap');
const agentConfirmText = document.getElementById('agentConfirmText');
const agentApproveBtn = document.getElementById('agentApproveBtn');
const agentRejectBtn = document.getElementById('agentRejectBtn');
const agentAutoSendWrap = document.getElementById('agentAutoSendWrap');
const agentAutoSendText = document.getElementById('agentAutoSendText');
const agentCancelSendBtn = document.getElementById('agentCancelSendBtn');
const agentHistoryList = document.getElementById('agentHistoryList');
const agentProposedWrap = document.getElementById('agentProposedWrap');
const agentInterpretation = document.getElementById('agentInterpretation');
const agentProposedInput = document.getElementById('agentProposedInput');
const agentProposedSubmitBtn = document.getElementById('agentProposedSubmitBtn');
const agentSaveAsRuleCheckbox = document.getElementById('agentSaveAsRuleCheckbox');
const linkedinPendingQuestionsPanel = document.getElementById('linkedinPendingQuestionsPanel');
const linkedinPendingQuestionsList = document.getElementById('linkedinPendingQuestionsList');
const facebookPanel = document.getElementById('facebookPanel');
const facebookScrapeBtn = document.getElementById('facebookScrapeBtn');
const facebookStatus = document.getElementById('facebookStatus');
const facebookCollectAllBtn = document.getElementById('facebookCollectAllBtn');
const facebookCollectStopBtn = document.getElementById('facebookCollectStopBtn');
const applyFlowStatusDot = document.getElementById('applyFlowStatusDot');
const applyFlowStatusLabel = document.getElementById('applyFlowStatusLabel');
const applyFlowActivityLog = document.getElementById('applyFlowActivityLog');
const applyFlowRecordPanel = document.getElementById('applyFlowRecordPanel');
const applyFlowRecordStatus = document.getElementById('applyFlowRecordStatus');
const applyFlowRecordWarning = document.getElementById('applyFlowRecordWarning');
const applyFlowRecordFinishBtn = document.getElementById('applyFlowRecordFinishBtn');
const applyFlowRecordCancelBtn = document.getElementById('applyFlowRecordCancelBtn');
// Fallback only, used if the settings fetch fails — mirrors background.js's own constant of the same name.
const FACEBOOK_POST_MAX_AGE_HOURS_FALLBACK = 24;
const facebookCollectStatus = document.getElementById('facebookCollectStatus');

let currentPageMarkupFields = [];

// windowId (captured once at connect time above) rather than currentWindow:true — the latter resolves
// against whichever window currently has OS focus, so alt-tabbing away from Chrome (or just clicking into
// another window) and back made this panel briefly read a different window's active tab, e.g. flashing
// the managed-thread Start button on/off (see refreshManagedStartVisibility's visibilitychange caller).
async function getActiveTab() {
  const query = sidepanelWindowId != null
    ? { active: true, windowId: sidepanelWindowId }
    : { active: true, currentWindow: true };
  const [tab] = await chrome.tabs.query(query);
  return tab;
}

function escapeHtml(s) {
  const d = document.createElement('div');
  d.textContent = s ?? '';
  return d.innerHTML;
}

/** Checks the active tab's domain for Markup-mapped fields and shows the "Page markups" + Apply panel if any exist — independent of loading a vacancy by jobId. */
async function loadPageMarkups(tab) {
  tab = tab || await getActiveTab();
  let domain;
  try {
    domain = tab?.url ? new URL(tab.url).hostname : null;
  } catch (e) {
    domain = null;
  }
  if (!domain) {
    pageMarkupsPanel.style.display = 'none';
    return;
  }
  try {
    const res = await fetch(`${API_BASE}/api/extension/markup-fields?domain=${encodeURIComponent(domain)}`);
    currentPageMarkupFields = res.ok ? await res.json() : [];
  } catch (e) {
    currentPageMarkupFields = [];
  }
  if (!currentPageMarkupFields.length) {
    pageMarkupsPanel.style.display = 'none';
    return;
  }
  pageMarkupsList.innerHTML = '';
  for (const f of currentPageMarkupFields) {
    const card = document.createElement('div');
    card.className = 'page-markup-field';
    card.innerHTML = `<div class="block-label">${escapeHtml(f.label || f.xpath)}</div><div class="block-value">${escapeHtml(f.value)}</div>`;
    pageMarkupsList.appendChild(card);
  }
  pageMarkupsStatus.textContent = '';
  pageMarkupsPanel.style.display = 'block';
}

async function applyPageMarkups() {
  if (!currentPageMarkupFields.length) return;
  const tab = await getActiveTab();
  if (!tab?.id) {
    pageMarkupsStatus.textContent = 'No active page to apply to';
    return;
  }
  const ops = currentPageMarkupFields.map(f => ({ xpath: f.xpath, kind: 'text', value: f.value }));
  try {
    const response = await chrome.tabs.sendMessage(tab.id, { type: 'RUN_FLOW_FILL', ops });
    const filled = (response?.results || []).filter(r => r.ok).length;
    pageMarkupsStatus.textContent = `Filled ${filled}/${ops.length} field(s)`;
  } catch (e) {
    pageMarkupsStatus.textContent = 'Apply failed: ' + e.message;
  }
}

// ---- Webapp connection indicator -------------------------------------------------------------------
// Small lamp showing whether the local server (API_BASE) is reachable — polled on an interval since
// the panel has no other way to learn the server came back up after being down.

async function refreshWebappConnection() {
  try {
    const res = await fetch(`${API_BASE}/actuator/health`);
    webappConnectionDot.classList.toggle('connected', res.ok);
    webappConnectionDot.classList.toggle('disconnected', !res.ok);
  } catch (e) {
    webappConnectionDot.classList.remove('connected');
    webappConnectionDot.classList.add('disconnected');
  }
}

refreshWebappConnection();
setInterval(refreshWebappConnection, 15000);

// ---- MCP activity indicator ---------------------------------------------------------------------------
// "MCP" lamp next to "Webapp": green = idle, polling and ready for commands; red = executing a command on
// the page; yellow = waiting (page load after browser_navigate, element/URL in browser_wait_for); grey =
// the command queue itself is unreachable. Counters rather than a flag, since overlapping poll ticks can
// run more than one command at once.

const MCP_STATE = { IDLE: 'idle', BUSY: 'busy', WAITING: 'waiting', OFFLINE: 'offline' };
const MCP_STATE_TITLES = {
  [MCP_STATE.IDLE]: 'MCP: ready, waiting for commands',
  [MCP_STATE.BUSY]: 'MCP: executing a command',
  [MCP_STATE.WAITING]: 'MCP: waiting for the page',
  [MCP_STATE.OFFLINE]: 'MCP: command queue unreachable'
};
const mcpConnection = document.getElementById('mcpConnection');
const mcpConnectionDot = document.getElementById('mcpConnectionDot');
const mcpActivity = { [MCP_STATE.BUSY]: 0, [MCP_STATE.WAITING]: 0, reachable: false };

function renderMcpState() {
  const state = mcpActivity[MCP_STATE.BUSY] > 0 ? MCP_STATE.BUSY
    : mcpActivity[MCP_STATE.WAITING] > 0 ? MCP_STATE.WAITING
      : mcpActivity.reachable ? MCP_STATE.IDLE : MCP_STATE.OFFLINE;
  Object.values(MCP_STATE).forEach((s) => mcpConnectionDot.classList.toggle(`mcp-${s}`, s === state));
  mcpConnection.title = MCP_STATE_TITLES[state];
}

/** Runs one command while the lamp shows `kind` (MCP_STATE.BUSY or MCP_STATE.WAITING). */
async function withMcpActivity(kind, run) {
  mcpActivity[kind]++;
  renderMcpState();
  try {
    return await run();
  } finally {
    mcpActivity[kind]--;
    renderMcpState();
  }
}

renderMcpState();

// ---- Universal browser control (browser_* MCP tools) -----------------------------------------------
// Site-agnostic commands from com.jobsearcher.mcp.UniversalBrowserMcpTools. Tab-level ones are answered
// here via chrome.tabs — navigate and wait must outlive the page's own content script across a
// navigation. Page-level ones are relayed to the top frame's content.js (frameId 0, same
// reason as the LinkedIn/Facebook sets above: an iframe's content.js must never answer).

const BROWSER_COMMANDS = {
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
  FILL_FORM: 'BROWSER_FILL_FORM'
};
const BROWSER_ELEMENT_EXISTS = 'BROWSER_ELEMENT_EXISTS';
const BROWSER_WAITING_COMMANDS = new Set([BROWSER_COMMANDS.NAVIGATE, BROWSER_COMMANDS.WAIT]);
const BROWSER_NAVIGATE_LOAD_TIMEOUT_MS = 30000;
const BROWSER_WAIT_POLL_MS = 250;
const BROWSER_TAB_STATUS_COMPLETE = 'complete';
const BROWSER_EVAL_WORLD = 'MAIN';

const tabSummary = (t) => ({ id: t.id, url: t.url, title: t.title, windowId: t.windowId, active: t.active });
const browserDelay = (ms) => new Promise((r) => setTimeout(r, ms));

/** Falls back to the last-focused window's active tab when this panel's own window has none (e.g. its window was closed/detached). */
async function requireActiveTab() {
  const tab = (await getActiveTab()) || (await chrome.tabs.query({ active: true, lastFocusedWindow: true }))[0];
  if (!tab?.id) throw new Error('no active tab');
  return tab;
}

async function waitForTabLoaded(tabId, timeoutMs) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const tab = await chrome.tabs.get(tabId);
    if (tab.status === BROWSER_TAB_STATUS_COMPLETE) return { tab, loaded: true };
    await browserDelay(BROWSER_WAIT_POLL_MS);
  }
  return { tab: await chrome.tabs.get(tabId), loaded: false };
}

async function browserGetTabInfo() {
  const active = await requireActiveTab();
  const allTabs = await chrome.tabs.query({});
  return { activeTab: tabSummary(active), allTabs: allTabs.map(tabSummary) };
}

async function browserNavigate({ url, newTab }) {
  if (!/^https?:\/\//i.test(url || '')) throw new Error('only http(s) URLs are allowed');
  const target = newTab
    ? await chrome.tabs.create({ url, active: true, ...(sidepanelWindowId != null ? { windowId: sidepanelWindowId } : {}) })
    : await chrome.tabs.update((await requireActiveTab()).id, { url });
  await browserDelay(BROWSER_WAIT_POLL_MS); // let the tab leave the previous page's "complete" status first
  const { tab, loaded } = await waitForTabLoaded(target.id, BROWSER_NAVIGATE_LOAD_TIMEOUT_MS);
  return { ok: true, loaded, tab: tabSummary(tab) };
}

/** Polled from here rather than inside content.js so a navigation mid-wait (URL change, SPA reload) doesn't kill the waiter along with the old page. */
async function browserWait({ selector, urlContains, timeoutMs }) {
  const deadline = Date.now() + timeoutMs;
  let tab;
  while (Date.now() < deadline) {
    tab = await requireActiveTab();
    const urlOk = !urlContains || (tab.url || '').includes(urlContains);
    const selectorOk = !selector || (urlOk && await chrome.tabs
      .sendMessage(tab.id, { type: BROWSER_ELEMENT_EXISTS, selector }, { frameId: 0 })
      .then((res) => res?.exists === true, () => false));
    if (urlOk && selectorOk) return { ok: true, url: tab.url, elapsedMs: timeoutMs - (deadline - Date.now()) };
    await browserDelay(BROWSER_WAIT_POLL_MS);
  }
  throw new Error(`timed out after ${timeoutMs}ms (url: ${tab?.url})`);
}

/**
 * Injected into the page by chrome.scripting.executeScript, so it must stay self-contained: only its
 * arguments cross over, never this file's scope. Returns a JSON string (always structured-clonable)
 * of {result, type} or {error}.
 */
async function browserEvaluateInPage(script, timeoutMs) {
  const PROBE = '__jobSearcherParseProbe__';
  const MAX_DEPTH = 6;
  const MAX_ITEMS = 200;
  const MAX_RESULT_CHARS = 200000;
  const TEXT_PREVIEW_CHARS = 80;

  const describeElement = (el) => {
    const id = el.id ? `#${el.id}` : '';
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
  const parsesAsProgram = (src) => {
    try { (0, eval)(`throw ${JSON.stringify(PROBE)};\n${src}`); } catch (e) { return e === PROBE; }
    return false;
  };

  try {
    const AsyncFunction = (async () => {}).constructor;
    const run = parsesAsProgram(script)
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

/** MAIN world only: MV3's extension CSP forbids eval in the ISOLATED content-script world, so there it could never run. */
async function browserEvaluate({ script, timeoutMs }) {
  const tab = await requireActiveTab();
  const [injection] = await chrome.scripting.executeScript({
    target: { tabId: tab.id, frameIds: [0] },
    world: BROWSER_EVAL_WORLD,
    func: browserEvaluateInPage,
    args: [script, timeoutMs]
  });
  if (typeof injection?.result !== 'string') throw new Error('script produced no result (page navigated or blocked injection?)');
  return { ...JSON.parse(injection.result), url: tab.url };
}

async function browserScreenshot({ format, quality }) {
  const tab = await requireActiveTab();
  const dataUrl = await chrome.tabs.captureVisibleTab(tab.windowId, { format, quality });
  return { dataUrl, tabId: tab.id, url: tab.url, title: tab.title };
}

async function browserGetDownloads({ limit, query, state }) {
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
}

const BROWSER_LOCAL_HANDLERS = {
  [BROWSER_COMMANDS.GET_TAB_INFO]: browserGetTabInfo,
  [BROWSER_COMMANDS.NAVIGATE]: browserNavigate,
  [BROWSER_COMMANDS.WAIT]: browserWait,
  [BROWSER_COMMANDS.EVALUATE]: browserEvaluate,
  [BROWSER_COMMANDS.SCREENSHOT]: browserScreenshot,
  [BROWSER_COMMANDS.GET_DOWNLOADS]: browserGetDownloads
};

async function runBrowserCommand(type, payload) {
  const local = BROWSER_LOCAL_HANDLERS[type];
  if (local) return local(payload);
  const tab = await requireActiveTab();
  return chrome.tabs.sendMessage(tab.id, { type, ...payload }, { frameId: 0 });
}

// ---- MCP debug bridge -------------------------------------------------------------------------------
// Lets the backend's MCP server (`linkedin_debug_scrape` tool, com.jobsearcher.mcp.ExtensionMcpConfig)
// reach into whatever tab this side panel has open, so Claude Code itself can diagnose a scraping bug
// (e.g. "No messages found") without separate browser automation. Polled only while the panel is open —
// that's the only time there's an active tab worth inspecting — via a plain queue/poll pair
// (GET next-command / POST result) rather than a push channel, matching every other extension<->backend
// flow in this app.

// content.js message types that only ever make sense answered by the tab's own top frame — LinkedIn
// and Facebook never render their messaging/post UI inside a sub-iframe, but manifest.json's
// all_frames:true still gives every ad/chat/recaptcha iframe on the tab its own content.js instance,
// so an untargeted send can resolve from a trivial iframe instead (e.g. LinkedIn's invisible reCAPTCHA
// challenge iframe answering before the real top-frame content.js finishes scraping the chat, making
// SCRAPE_LINKEDIN_CHAT come back empty — "No messages found" — even with a real conversation open).
// See the generic relay branch below for why these need frameId:0 pinned explicitly.
const FACEBOOK_TOP_FRAME_DEBUG_MESSAGE_TYPES = new Set([
  'SCRAPE_FACEBOOK_GROUP_LIST', 'SCRAPE_FACEBOOK_POSTS', 'DEBUG_SCRAPE_FACEBOOK_POSTS', 'FACEBOOK_SCROLL_LOAD_MORE'
]);
const LINKEDIN_TOP_FRAME_DEBUG_MESSAGE_TYPES = new Set([
  'SCRAPE_LINKEDIN_CHAT', 'DEBUG_SCRAPE_LINKEDIN_CHAT', 'INSERT_LINKEDIN_REPLY', 'INSERT_AND_SEND_LINKEDIN_REPLY',
  'SEND_LINKEDIN_REPLY', 'CHECK_LINKEDIN_MESSAGES', 'LIST_ALL_LINKEDIN_CONVERSATIONS', 'OPEN_LINKEDIN_CONVERSATION',
  'INSERT_LINKEDIN_REPLY_INTO_CONVERSATION', 'DOWNLOAD_LINKEDIN_ATTACHMENT', 'DOWNLOAD_LINKEDIN_ATTACHMENT_VIA_BUTTON'
]);

/** Executes one queued MCP command (see pollDebugCommand) and returns its result, never throwing. */
async function executeDebugCommand(command) {
  let result;
  try {
    if (Object.values(BROWSER_COMMANDS).includes(command.type)) {
      result = await runBrowserCommand(command.type, command.payload || {});
    } else if (command.type === 'DEBUG_STORAGE_GET') {
      // Read-only: chrome.storage.local is shared across every extension context (background.js,
      // sidepanel.js, content scripts) — no need to relay through a tab at all. Exists so background.js's
      // own in-memory-adjacent state (linkedinReadyDrafts, linkedinManualPendingDrafts, agentMode, ...)
      // can be inspected directly instead of guessing from behavior alone. `payload.keys` is either a
      // single key, an array of keys, or omitted for the full store.
      result = await chrome.storage.local.get(command.payload?.keys ?? null);
    } else if (command.type === 'DEBUG_STORAGE_SET') {
      // Write counterpart, same shared-storage reasoning as above — `payload.entries` is a plain
      // {key: value} map overwriting each named top-level key wholesale (chrome.storage.local.set
      // semantics: only the listed keys are touched, everything else untouched). Exists to manually
      // recover a stuck dedup counter (e.g. linkedinManagedSeenCounts left pointing at a message count
      // whose draft request actually failed, before the fix that stopped writing it early) without
      // needing a throwaway extra test message just to nudge the state forward.
      const entries = command.payload?.entries || {};
      await chrome.storage.local.set(entries);
      result = { ok: true, wrote: Object.keys(entries) };
    } else if (command.type === 'DEBUG_PANEL_TAB_INFO') {
      // Answered directly in this side panel's own context, no tab relay — for diagnosing "Could not
      // establish connection" reports from every other debug command: confirms which window this panel
      // is actually bound to (sidepanelWindowId, set once at panel-open time) and what getActiveTab()
      // currently resolves to within it, since a stale/wrong window binding looks identical from the
      // relayed side (every tab message just fails the same way) to "no content script in the tab".
      const currentTab = await getActiveTab();
      const allTabs = await chrome.tabs.query({});
      result = {
        sidepanelWindowId,
        resolvedActiveTab: currentTab ? { id: currentTab.id, url: currentTab.url, windowId: currentTab.windowId } : null,
        allTabs: allTabs.map((t) => ({ id: t.id, url: t.url, windowId: t.windowId, active: t.active }))
      };
    } else {
      const tab = await getActiveTab();
      if (!tab?.id) {
        result = { error: 'no active tab' };
      } else if (command.type === 'SCRAPE_LINKEDIN_CHAT_DEBUG') {
        result = await chrome.tabs.sendMessage(tab.id, { type: 'DEBUG_SCRAPE_LINKEDIN_CHAT' }, { frameId: 0 });
      } else {
        // Generic relay (linkedin_debug_action MCP tool): command.type is itself a content.js runtime
        // message type (e.g. SEND_LINKEDIN_REPLY, INSERT_LINKEDIN_REPLY), command.payload its extra
        // fields — forwarded verbatim so a new debug action never needs a change on this side.
        // Facebook's and LinkedIn's own scrape/list/reply message types are pinned to frameId 0 for the
        // same reason the real callers in background.js are: manifest.json's all_frames:true gives every
        // ad/chat/recaptcha iframe on the tab its own content.js instance too, and an untargeted send
        // resolves from whichever frame answers first — a trivial empty iframe can beat the real
        // top-frame content still scanning the real page, making a debug call silently report empty
        // results even when the real page has plenty (see the two Set declarations above for a concrete
        // example, LinkedIn's invisible reCAPTCHA iframe).
        const options = (FACEBOOK_TOP_FRAME_DEBUG_MESSAGE_TYPES.has(command.type) || LINKEDIN_TOP_FRAME_DEBUG_MESSAGE_TYPES.has(command.type))
          ? { frameId: 0 } : undefined;
        result = await chrome.tabs.sendMessage(tab.id, { type: command.type, ...(command.payload || {}) }, options);
      }
    }
  } catch (e) {
    result = { error: e.message };
  }
  return result;
}

async function pollDebugCommand() {
  let command;
  try {
    const res = await fetch(`${API_BASE}/api/extension/debug/next-command`);
    mcpActivity.reachable = res.ok;
    renderMcpState();
    if (res.status === 204 || !res.ok) return; // 204 = nothing queued right now
    command = await res.json();
  } catch (e) {
    mcpActivity.reachable = false;
    renderMcpState();
    return;
  }
  const kind = BROWSER_WAITING_COMMANDS.has(command.type) ? MCP_STATE.WAITING : MCP_STATE.BUSY;
  const result = await withMcpActivity(kind, () => executeDebugCommand(command));
  try {
    await fetch(`${API_BASE}/api/extension/debug/result/${encodeURIComponent(command.id)}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(result || {})
    });
  } catch (e) {
    // best-effort — if this fails, the MCP tool call just times out with "no response" rather than hanging forever
  }
}

const DEBUG_POLL_INTERVAL_MS = 1000;
const DEBUG_POLL_TICKER_SCRIPT = 'poll-ticker.js';

// Driven by a worker heartbeat (see poll-ticker.js) so the poll keeps its 1s cadence while Chrome is
// minimized/unfocused — the backend treats a panel silent for 5s as disconnected and fails browser_* calls
// fast. Plain setInterval only if the worker can't start.
function startDebugPollLoop() {
  try {
    const ticker = new Worker(DEBUG_POLL_TICKER_SCRIPT);
    ticker.onmessage = () => pollDebugCommand();
    ticker.postMessage({ intervalMs: DEBUG_POLL_INTERVAL_MS });
  } catch (e) {
    setInterval(pollDebugCommand, DEBUG_POLL_INTERVAL_MS);
  }
  // Re-poll at once when the window comes back, rather than on the next tick.
  document.addEventListener('visibilitychange', () => { if (!document.hidden) pollDebugCommand(); });
  window.addEventListener('focus', () => pollDebugCommand());
}
startDebugPollLoop();

// ---- MCP apply-flow bridge --------------------------------------------------------------------------
// Structural twin of the chat-control bridge (now in background.js) (com.jobsearcher.service.ApplyFlowBridgeService) —
// backs the apply_flow_* MCP tools so an external model can record/replay a "fill out this application"
// step sequence on a vacancy's own apply page. Routed by tabId rather than a LinkedIn threadId:
// OPEN_VACANCY has no tab yet (this file creates one and reports its id back); every other command
// already carries the tabId a prior OPEN_VACANCY returned, so — unlike chat-control's SEND_MESSAGE —
// there's no need to search open tabs for a URL match.

/** Local copies of background.js's own generic tab-load-wait/retry-send helpers (waitForFacebookTabLoad/sendTabMessageWithRetry) — separate unbundled scripts, no shared import, same "kept as a literal copy" precedent as the rest of this file. */
function waitForApplyFlowTabLoad(tabId, timeoutMs = 20000) {
  return new Promise((resolve) => {
    let done = false;
    const finish = () => { if (!done) { done = true; chrome.tabs.onUpdated.removeListener(listener); resolve(); } };
    const timer = setTimeout(finish, timeoutMs);
    function listener(id, changeInfo) {
      if (id === tabId && changeInfo.status === 'complete') { clearTimeout(timer); finish(); }
    }
    chrome.tabs.onUpdated.addListener(listener);
  });
}

function sendApplyFlowTabMessageWithRetry(tabId, message, retries = 3, delayMs = 1000) {
  return new Promise((resolve) => {
    let attempt = 0;
    const tryOnce = () => {
      attempt++;
      chrome.tabs.sendMessage(tabId, message).then(resolve).catch(() => {
        if (attempt >= retries) { resolve(null); return; }
        setTimeout(tryOnce, delayMs);
      });
    };
    tryOnce();
  });
}

async function executeApplyFlowCommand(command) {
  let result;
  try {
    const claimRes = await fetch(`${API_BASE}/api/extension/apply-flow/claim/${encodeURIComponent(command.id)}`, { method: 'POST' });
    if (claimRes.status === 409) return; // another open side panel window already claimed this one
    if (!claimRes.ok) return;
    if (command.type === 'OPEN_VACANCY') {
      const url = command.payload?.url;
      if (!url) {
        result = { error: 'payload.url is required' };
      } else {
        const tab = await chrome.tabs.create({ url, active: true });
        await chrome.windows.update(tab.windowId, { focused: true }).catch(() => {});
        await waitForApplyFlowTabLoad(tab.id);
        const finalTab = await chrome.tabs.get(tab.id).catch(() => null);
        result = { tabId: tab.id, finalUrl: (finalTab && finalTab.url) || url };
      }
    } else if (command.type === 'READ_PAGE') {
      const res = await sendApplyFlowTabMessageWithRetry(command.tabId, { type: 'AGENT_READ_PAGE' });
      result = res || { error: `no response from tab ${command.tabId} — is it still open?` };
    } else if (command.type === 'EXECUTE_STEP') {
      const res = await sendApplyFlowTabMessageWithRetry(command.tabId, { type: 'AGENT_EXECUTE_ACTION', action: command.payload?.action });
      result = res || { ok: false, error: `no response from tab ${command.tabId} — is it still open?` };
    } else if (command.type === 'REPLAY_FLOW') {
      const jobId = command.payload?.jobId;
      const url = command.payload?.url;
      logApplyFlowActivity(`Auto-applying ${jobId}…`);
      const res = await chrome.runtime.sendMessage({ type: 'APPLY_FLOW_REPLAY_ONE', jobId, url }).catch(() => null);
      result = res
          ? { ok: res.ok, jobId, url, platformKey: res.platformKey, state: res.state }
          : { ok: false, jobId, url, error: 'background.js gave no response' };
      logApplyFlowActivity(`${jobId}: ${result.ok ? 'applied' : (result.state || result.error || 'failed')}`);
      renderApplyFlowRepairLink(result);
    } else {
      result = { error: `unknown apply-flow command type: ${command.type}` };
    }
  } catch (e) {
    result = { error: e.message };
  }
  try {
    await fetch(`${API_BASE}/api/extension/apply-flow/result/${encodeURIComponent(command.id)}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(result || {})
    });
  } catch (e) {
    // best-effort — if this fails, the MCP tool call just times out with "no response" rather than hanging forever
  }
}

/** Appends one line to the always-visible activity log (no manual trigger any more — see ARCHITECTURE.md "100% external control"), capped so a long-running MCP session doesn't grow the DOM unbounded. */
const APPLY_FLOW_LOG_MAX_LINES = 50;
function logApplyFlowActivity(text) {
  if (!applyFlowActivityLog) return;
  const line = document.createElement('div');
  line.className = 'agent-history-row';
  line.textContent = `${new Date().toLocaleTimeString()} — ${text}`;
  applyFlowActivityLog.prepend(line);
  while (applyFlowActivityLog.children.length > APPLY_FLOW_LOG_MAX_LINES) {
    applyFlowActivityLog.removeChild(applyFlowActivityLog.lastChild);
  }
}

/** Drives the always-visible "Auto-apply" status dot/label — reflects the polling loop below's own last fetch outcome (no manual trigger exists any more, see ARCHITECTURE.md's "100% external control" note). */
function setApplyFlowStatus(online) {
  if (applyFlowStatusDot) {
    applyFlowStatusDot.classList.toggle('connected', online);
    applyFlowStatusDot.classList.toggle('disconnected', !online);
  }
  if (applyFlowStatusLabel) {
    applyFlowStatusLabel.textContent = online ? 'Online — ready for MCP commands' : 'Offline — reconnecting…';
  }
}

const APPLY_FLOW_POLL_INTERVAL_MS = 2000;
let applyFlowPollInFlight = false;

/**
 * Polls for pending apply-flow commands every 2s instead of an SSE stream (chat-control above still uses
 * SSE) — the SSE connection to this endpoint was observed dropping without reliably reconnecting.
 * executeApplyFlowCommand already claims each command itself (POST .../claim/{id}, 409 on a race with
 * another open panel window), so running every pending command through it on each tick is a safe,
 * naturally-deduped drop-in for what the stream's 'command' event used to do.
 */
async function pollApplyFlowCommands() {
  if (applyFlowPollInFlight) return;
  applyFlowPollInFlight = true;
  try {
    const res = await fetch(`${API_BASE}/api/extension/apply-flow/pending`);
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    setApplyFlowStatus(true);
    const commands = await res.json();
    commands.forEach(executeApplyFlowCommand);
  } catch (e) {
    setApplyFlowStatus(false);
  } finally {
    applyFlowPollInFlight = false;
  }
}

pollApplyFlowCommands();
setInterval(pollApplyFlowCommands, APPLY_FLOW_POLL_INTERVAL_MS);

// ---- LinkedIn Auto-Check ---------------------------------------------------------------------------
// Always visible — configures background.js's periodic alarm and shows what it's found. The interval is persisted server-side
// (GET/PUT /api/extension/linkedin-chat/check-interval) rather than in chrome.storage so it survives
// reinstalling the extension the same way every other candidate setting does. Saving pushes the new
// value to background.js via LINKEDIN_INTERVAL_UPDATED so the running alarm picks it up immediately
// instead of waiting for the next service-worker restart.

async function loadLinkedinCheckInterval() {
  try {
    const res = await fetch(`${API_BASE}/api/extension/linkedin-chat/check-interval`);
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const { minutes } = await res.json();
    linkedinIntervalInput.value = minutes;
  } catch (e) {
    linkedinIntervalStatus.textContent = 'Failed to load interval: ' + e.message;
  }
}

async function saveLinkedinCheckInterval() {
  const minutes = parseInt(linkedinIntervalInput.value, 10);
  if (!Number.isInteger(minutes) || minutes < 1) {
    linkedinIntervalStatus.textContent = 'Enter a whole number of minutes (1 or more)';
    return;
  }
  try {
    const res = await fetch(`${API_BASE}/api/extension/linkedin-chat/check-interval`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ minutes })
    });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    chrome.runtime.sendMessage({ type: 'LINKEDIN_INTERVAL_UPDATED', minutes });
    linkedinIntervalStatus.textContent = 'Saved';
  } catch (e) {
    linkedinIntervalStatus.textContent = 'Save failed: ' + e.message;
  }
}

// Countdown to the alarm's next tick. scheduledTime comes straight from chrome.alarms (background.js's
// GET_LINKEDIN_CHECK_ALARM_INFO), so re-fetching it is the only way to stay correct after a save
// (chrome.alarms.create restarts the countdown) or once the previous tick has fired.
let linkedinNextCheckAt = null;
let linkedinCountdownTimer = null;
let linkedinCountdownRefreshInFlight = false;

function formatLinkedinCountdown(ms) {
  const totalSeconds = Math.max(0, Math.round(ms / 1000));
  const minutes = Math.floor(totalSeconds / 60);
  const seconds = totalSeconds % 60;
  return `Next check in ${minutes}:${String(seconds).padStart(2, '0')}`;
}

function stopLinkedinCountdown() {
  if (linkedinCountdownTimer) {
    clearInterval(linkedinCountdownTimer);
    linkedinCountdownTimer = null;
  }
  linkedinNextCheckAt = null;
  linkedinNextCheckTimer.textContent = '';
}

function tickLinkedinCountdown() {
  if (linkedinNextCheckAt == null) return;
  const remaining = linkedinNextCheckAt - Date.now();
  if (remaining <= 0) {
    linkedinNextCheckTimer.textContent = 'Checking…';
    if (!linkedinCountdownRefreshInFlight) {
      linkedinCountdownRefreshInFlight = true;
      // The alarm fires on the browser's schedule, not ours — poll every second until
      // chrome.alarms reports the next (rescheduled) fire time rather than assuming a fixed delay.
      refreshLinkedinCountdown().finally(() => { linkedinCountdownRefreshInFlight = false; });
    }
    return;
  }
  linkedinNextCheckTimer.textContent = formatLinkedinCountdown(remaining);
}

// Only 'auto' mode ever fires the underlying check (background.js's alarm handler is gated on
// agentMode === 'auto'), so the countdown itself must stay silent in every other mode — otherwise it
// keeps ticking down to a check that will never actually run.
async function refreshLinkedinCountdown() {
  if (currentAgentMode !== 'auto') {
    stopLinkedinCountdown();
    return;
  }
  try {
    const response = await chrome.runtime.sendMessage({ type: 'GET_LINKEDIN_CHECK_ALARM_INFO' });
    linkedinNextCheckAt = response?.scheduledTime ?? null;
    if (linkedinNextCheckAt == null) {
      linkedinNextCheckTimer.textContent = '';
      return;
    }
    tickLinkedinCountdown();
    if (!linkedinCountdownTimer) linkedinCountdownTimer = setInterval(tickLinkedinCountdown, 1000);
  } catch (e) {
    linkedinNextCheckTimer.textContent = '';
  }
}

linkedinIntervalSaveBtn.onclick = async () => {
  await saveLinkedinCheckInterval();
  refreshLinkedinCountdown();
};
linkedinForceCheckBtn.onclick = async () => {
  linkedinForceCheckBtn.disabled = true;
  try {
    await chrome.runtime.sendMessage({ type: 'FORCE_LINKEDIN_CHECK' });
    await refreshLinkedinCountdown();
  } finally {
    linkedinForceCheckBtn.disabled = false;
  }
};
chrome.runtime.onMessage.addListener((msg) => {
  if (msg.type === 'LINKEDIN_DRAFTS_UPDATED') {
    refreshLinkedinCountdown();
    refreshManagedAutoSendCountdown();
  }
});

loadLinkedinCheckInterval();
refreshLinkedinCountdown();
refreshManagedAutoSendCountdown();

// ---- Agent mode --------------------------------------------------------------------------------------
// Which of the three LinkedIn-reply mechanisms is armed: 'auto' (this app's own LLM is switched off
// entirely — see applyAgentMode's externalAutoMode coupling below — and an external LLM/MCP client is
// expected to drive every reply itself via chat_send_message; background.js's periodic inbox scan,
// runLinkedinCheck, still runs to keep chat history logged but drafts nothing while this is selected),
// 'currentUser' (background.js watches only the currently open conversation and auto-replies via this
// app's own LLM whenever the candidate tabs back to it), or 'manual' (today's default — only the
// Start button above does anything). Persisted in chrome.storage.local (AGENT_MODE_STORAGE_KEY,
// mirrored in background.js) so both contexts agree on it across service-worker restarts; changing it
// here also pushes AGENT_MODE_UPDATED so a running service worker picks it up immediately.
const AGENT_MODE_STORAGE_KEY = 'agentMode';

async function loadAgentMode() {
  const { [AGENT_MODE_STORAGE_KEY]: mode } = await chrome.storage.local.get(AGENT_MODE_STORAGE_KEY);
  const value = mode || 'manual';
  currentAgentMode = value;
  agentModeRadios.forEach((r) => { r.checked = r.value === value; });
  refreshLinkedinCountdown();
  // Re-assert the auto <-> externalAutoMode coupling on every panel load (not just on a live radio
  // click) so a stored 'auto' from before this coupling existed, or any other drift between the two
  // storage keys, self-heals instead of leaving this app's own LLM silently drafting under a radio
  // that now promises full external control.
  await applyExternalAutoMode(value === 'auto');
}

/**
 * Shared body behind the radio group's own onchange handler below AND the MCP chat-control 'SET_MODE'
 * command (see background.js#executeChatControlCommand) — an external MCP client flips this same switch, so it must
 * go through the exact same storage-write + AGENT_MODE_UPDATED broadcast + countdown bookkeeping a
 * candidate's own click would, rather than a parallel path that could drift from it.
 */
async function applyAgentMode(value) {
  currentAgentMode = value;
  agentModeRadios.forEach((r) => { r.checked = r.value === value; });
  await chrome.storage.local.set({ [AGENT_MODE_STORAGE_KEY]: value });
  chrome.runtime.sendMessage({ type: 'AGENT_MODE_UPDATED', mode: value }).catch(() => {});
  // 'auto' now means full external control, not "this app's own LLM auto-replies unattended" — picking
  // it disables every internal-LLM drafting call site (see externalAutoMode below) the same way the MCP
  // 'linkedin_set_auto_mode' tool always has; picking anything else hands drafting back to this app.
  // SET_MODE's own explicit applyExternalAutoMode call right after this one still wins for that path —
  // this just keeps a candidate's own radio click in sync with the exact same switch.
  await applyExternalAutoMode(value === 'auto');
  // Switching away from 'auto' stops the countdown immediately (see refreshLinkedinCountdown) —
  // switching to it restarts the countdown right away instead of waiting for the next poll.
  refreshLinkedinCountdown();
  // Only 'currentUser' promises auto-send (see sidepanel.html) — switching away from it mid-countdown
  // must not send behind the candidate's back.
  if (value !== 'currentUser') cancelAutoSendCountdown();
  // Switching to 'manual' must also call off an already-queued background (managedAutoSend) send —
  // its own autoSend flag was fixed at draft-request time (agentMode !== 'manual'), so without this it
  // would still fire on background.js's next tick even though the candidate just picked "manual".
  if (value === 'manual' && managedAutoSendPending) {
    chrome.runtime.sendMessage({ type: 'CANCEL_MANAGED_AUTO_SEND', id: managedAutoSendPending.id }).catch(() => {});
    stopManagedAutoSendCountdown();
    agentAutoSendWrap.style.display = 'none';
  }
}

agentModeRadios.forEach((radio) => {
  radio.onchange = () => {
    if (!radio.checked) return;
    applyAgentMode(radio.value);
  };
});

// ---- External (MCP-driven) Auto mode -----------------------------------------------------------------
// A persistent, global override distinct from the per-thread, 15-minute isExternal TTL flag
// (background.js#isLinkedinThreadExternal): while this is on, background.js's own internal-LLM
// drafting call sites (runLinkedinCheck's managed branch, checkManagedContinuation,
// checkCurrentUserConversation) are unconditionally skipped for every thread, not just ones the
// external client happened to touch in the last 15 minutes — chat history keeps being logged either
// way. Set by the MCP 'linkedin_set_auto_mode' tool (see background.js#executeChatControlCommand's 'SET_MODE' case
// below) AND, since this app's own 'auto' radio option was redefined to mean the same thing, by
// applyAgentMode/loadAgentMode above whenever the candidate picks (or the panel loads onto) 'auto' —
// the banner in sidepanel.html is the only place this shows up, there's no separate checkbox for it.
const EXTERNAL_AUTO_MODE_STORAGE_KEY = 'linkedinExternalAutoMode';
const linkedinExternalAutoModeBanner = document.getElementById('linkedinExternalAutoModeBanner');

async function loadExternalAutoMode() {
  const { [EXTERNAL_AUTO_MODE_STORAGE_KEY]: enabled } = await chrome.storage.local.get(EXTERNAL_AUTO_MODE_STORAGE_KEY);
  linkedinExternalAutoModeBanner.style.display = enabled ? 'block' : 'none';
}

async function applyExternalAutoMode(enabled) {
  await chrome.storage.local.set({ [EXTERNAL_AUTO_MODE_STORAGE_KEY]: !!enabled });
  chrome.runtime.sendMessage({ type: 'EXTERNAL_AUTO_MODE_UPDATED', enabled: !!enabled }).catch(() => {});
  linkedinExternalAutoModeBanner.style.display = enabled ? 'block' : 'none';
}

loadExternalAutoMode();

// Mode flipped by the MCP chat-control SET_MODE command, executed in background.js (works with no panel
// open) — background already persisted both flags, so this only refreshes this panel's own UI.
chrome.runtime.onMessage.addListener((msg) => {
  if (msg.type === 'CHAT_CONTROL_MODE_CHANGED') {
    applyAgentMode(msg.mode);
    applyExternalAutoMode(!!msg.externalAuto);
  }
});

loadAgentMode();

// ---- Browser Agent ---------------------------------------------------------------------------------
// Start reads the open LinkedIn conversation and drafts/inserts a reply (see startLinkedinAutoReply
// below). background.js still exposes goal-directed AgentRun (read -> decide -> act loop against
// content.js's AGENT_READ_PAGE/AGENT_EXECUTE_ACTION layer) and this panel still renders its
// state/confirm UI, but nothing in the sidepanel triggers AGENT_START with a goal anymore. Every
// render re-fetches the current run from background.js (AGENT_GET_STATE) rather than trusting a
// pushed AGENT_STATE payload directly, so switching tabs always reflects whichever run (if any)
// belongs to the tab now active.

// Counter, not a boolean — startLinkedinAutoReply's own request and a background.js watch can both be
// in flight at once (e.g. Start clicked on one thread while a managed thread drafts in another tab), so
// the line must only hide once every outstanding request has actually resolved.
let llmRequestsInFlight = 0;
function setLlmRequestPending(pending) {
  llmRequestsInFlight = Math.max(0, llmRequestsInFlight + (pending ? 1 : -1));
  agentLlmPendingStatus.style.display = llmRequestsInFlight > 0 ? 'block' : 'none';
}

let currentAgentTabId = null;
// Conversation transcript kept between the first (no-answer) draft attempt and a follow-up call
// once the candidate types their own answer into agentProposedInput — see startLinkedinAutoReply.
// agentPendingThreadId identifies WHICH conversation that transcript belongs to (LinkedIn's own
// thread id, parsed from the URL) — the candidate can freely switch to a different person's chat
// while the proposed-answer box is still showing, and submitting must never silently phrase an
// answer meant for one person into whichever conversation happens to be open by then.
let agentPendingMessages = null;
let agentPendingThreadId = null;
// Conversation partner's name, best-effort scraped alongside agentPendingMessages — carried through
// to the backend's queue entry (see draftLinkedinReply) purely so a LINKEDIN_CHAT_REPLY row is
// identifiable on /llm-config instead of anonymous, e.g. while diagnosing a "draft timed out".
let agentPendingName = '';

function agentHistoryLabel(h) {
  if (h.note) return h.note;
  let label = h.action || '';
  if (h.targetText) label += ` — "${h.targetText}"`;
  if (h.value) label += ` = "${h.value}"`;
  if (h.ok === false && h.error) label += ` (failed: ${h.error})`;
  return label;
}

function renderAgentState(state) {
  currentAgentTabId = state?.tabId ?? null;
  const running = state?.state === 'RUNNING' || state?.state === 'NEEDS_CONFIRM';
  agentStartBtn.disabled = running;
  agentStopBtn.style.display = running ? '' : 'none';
  agentStatus.textContent = state ? `Step ${state.stepCount} — ${state.state}` : '';
  agentHistoryList.innerHTML = '';
  (state?.history || []).slice().reverse().forEach((h) => {
    const row = document.createElement('div');
    row.className = 'agent-history-row' + (h.ok === false ? ' agent-history-fail' : '');
    row.textContent = agentHistoryLabel(h);
    if (h.reason) row.title = h.reason;
    agentHistoryList.appendChild(row);
  });
  if (state?.state === 'NEEDS_CONFIRM' && state.pendingAction) {
    agentConfirmWrap.style.display = 'block';
    const p = state.pendingAction;
    agentConfirmText.textContent = `About to ${p.type} "${p.targetText || p.targetId}"`
      + (p.reason ? ` — ${p.reason}` : '') + '. Approve?';
  } else {
    agentConfirmWrap.style.display = 'none';
  }
}

async function loadAgentState() {
  try {
    const state = await chrome.runtime.sendMessage({ type: 'AGENT_GET_STATE' });
    renderAgentState(state);
  } catch (e) {
    renderAgentState(null);
  }
}

// ---- Empty-goal shortcut: reply to the open LinkedIn conversation ----------------------------------
// Leaving the goal blank on an open LinkedIn conversation skips the generic click/type agent loop
// entirely (which has no grounding in the master CV, hence the quality gap a blind "type" action has)
// and instead reuses LinkedinChatReplyService — the same CV-grounded drafter the "LinkedIn Assistant"
// panel's "Suggest reply" button already rides, just triggered from here and auto-inserted (never
// auto-sent) when the model itself is confident it can answer. When it isn't confident — the CV
// doesn't support a real answer, or what's being asked falls outside a chat reply entirely (e.g. "send
// me an email") — it returns a plain-language interpretation of what's actually being asked instead of
// guessing, and the candidate's own typed answer (any language) is phrased into the actual reply by a
// second call instead.

function isLinkedinConversationUrl(url) {
  try {
    return new URL(url).hostname.endsWith('linkedin.com') && /\/messaging\//.test(new URL(url).pathname);
  } catch (e) {
    return false;
  }
}

/** LinkedIn's own thread id from a `/messaging/thread/<id>/` URL, or null for the plain inbox (no thread open) / a non-LinkedIn URL — used to detect the candidate switching to a different person's conversation. */
function linkedinThreadId(url) {
  try {
    const match = new URL(url).pathname.match(/\/messaging\/thread\/([^/]+)/);
    return match ? decodeURIComponent(match[1]) : null;
  } catch (e) {
    return null;
  }
}

/** Called alongside the panel's other tab-change hooks: if a proposed-answer box is showing and the candidate has since switched to a different LinkedIn conversation (or navigated away from LinkedIn), that draft no longer applies to what's on screen — discard it rather than risk phrasing a stale answer into the wrong person's chat. */
async function checkLinkedinConversationChanged(tab) {
  if (agentProposedWrap.style.display === 'none' || !agentPendingThreadId) return;
  tab = tab || await getActiveTab();
  const currentThreadId = tab?.url ? linkedinThreadId(tab.url) : null;
  if (currentThreadId === agentPendingThreadId) return;
  agentProposedWrap.style.display = 'none';
  agentPendingMessages = null;
  agentPendingThreadId = null;
  agentPendingName = '';
  agentStatus.textContent = 'Conversation changed — click Start again to draft a reply for this person';
}

/** Hides the Start button once this thread is on the webapp's managed list (background.js's checkManagedContinuation takes over from here on); shows it again for any other conversation. Called on every tab-change hook alongside checkLinkedinConversationChanged, and pushed live via LINKEDIN_MANAGED_STATUS whenever background.js's own tab-focus handling resolves it first. Also toggles the "external control active" banner (see linkedinExternalBanner) off the same fetch's `external` field — an MCP client (chat_read_conversation/chat_send_message) touching this thread, not a candidate-facing toggle. */
async function refreshManagedStartVisibility(tab) {
  tab = tab || await getActiveTab();
  if (!tab?.url || !isLinkedinConversationUrl(tab.url)) {
    agentStartBtn.style.display = '';
    linkedinExternalBanner.style.display = 'none';
    return;
  }
  const threadId = linkedinThreadId(tab.url);
  if (!threadId) {
    agentStartBtn.style.display = '';
    linkedinExternalBanner.style.display = 'none';
    return;
  }
  try {
    const res = await fetch(`${API_BASE}/api/extension/linkedin-chat/managed?threadId=${encodeURIComponent(threadId)}`);
    const data = res.ok ? await res.json() : { managed: false, external: false };
    agentStartBtn.style.display = data.managed ? 'none' : '';
    linkedinExternalBanner.style.display = data.external ? '' : 'none';
  } catch (e) {
    agentStartBtn.style.display = '';
    linkedinExternalBanner.style.display = 'none';
  }
}

// ---- Facebook group post collector --------------------------------------------------------------
// MVP: manual, one tab at a time, storage-only — no relevance filtering or LLM call yet (see
// chrome-extension/ARCHITECTURE.md). The candidate opens either a single group's feed or the
// aggregated cross-group feed (facebook.com/groups/feed/, covers every group — public or private —
// the account belongs to, without visiting each one) and clicks the button; content.js scrapes
// whatever's currently rendered and this posts the raw batch to the backend for dedup/storage.

function isFacebookUrl(url) {
  try {
    return new URL(url).hostname.endsWith('facebook.com');
  } catch (e) {
    return false;
  }
}

/** Mirrors the "collect all groups" run's own fetchFacebookMaxAgeHours (background.js) so the button
 * label always shows the /fbgroups page's actual "За последние, ч" setting instead of a stale hardcoded
 * number — the run itself already re-fetches this fresh per click, only the label lagged behind. */
async function refreshFacebookCollectAllLabel() {
  let hours = FACEBOOK_POST_MAX_AGE_HOURS_FALLBACK;
  try {
    const res = await fetch(`${API_BASE}/api/extension/facebook/max-age-hours`);
    if (res.ok) hours = (await res.json()).hours || hours;
  } catch (e) {
    // best-effort — keep showing the fallback rather than blocking the panel on a backend hiccup
  }
  facebookCollectAllBtn.textContent = `Collect all my groups (last ${hours}h)`;
}

async function refreshFacebookPanelVisibility(tab) {
  tab = tab || await getActiveTab();
  const visible = tab?.url && isFacebookUrl(tab.url);
  facebookPanel.style.display = visible ? '' : 'none';
  if (visible) refreshFacebookCollectAllLabel();
}

async function scrapeAndIngestFacebookPosts() {
  const tab = await getActiveTab();
  if (!tab?.id || !isFacebookUrl(tab.url || '')) {
    facebookStatus.textContent = 'Open a Facebook group, or the groups feed, first';
    return;
  }
  facebookScrapeBtn.disabled = true;
  facebookStatus.textContent = 'Loading more posts…';
  try {
    // Facebook virtualizes off-screen posts as empty [role="article"] placeholders until scrolled
    // into view, so scraping immediately misses anything below the fold — same reason
    // FacebookCollectRun scrolls before each scrape (background.js).
    // frameId: 0 — manifest.json's all_frames:true means this tab's own ad/chat iframes each run
    // content.js too; without pinning to the top frame, chrome.tabs.sendMessage's default
    // first-response-wins broadcast can resolve from an unrelated empty iframe instead (see
    // background.js#sendTabMessageWithRetry's own comment for the full story).
    await chrome.tabs.sendMessage(tab.id, { type: 'FACEBOOK_SCROLL_LOAD_MORE', rounds: 3 }, { frameId: 0 });
    facebookStatus.textContent = 'Scraping…';
    // Same window as the /fbgroups page's "За последние, ч" setting (ExtensionApiController#facebookMaxAgeHours),
    // so a manual scrape only keeps posts as recent as the webapp is currently configured to show —
    // mirrors FacebookCollectRun's own fetchFacebookMaxAgeHours call in background.js.
    let maxAgeHours = null;
    try {
      const settingsRes = await fetch(`${API_BASE}/api/extension/facebook/max-age-hours`);
      if (settingsRes.ok) maxAgeHours = (await settingsRes.json()).hours;
    } catch (e) {
      // best-effort — an unreachable backend degrades to "no age filter" rather than blocking the scrape
    }
    const scrapeRes = await chrome.tabs.sendMessage(tab.id, { type: 'SCRAPE_FACEBOOK_POSTS', maxAgeHours }, { frameId: 0 });
    const posts = scrapeRes?.posts || [];
    if (!posts.length) {
      facebookStatus.textContent = 'No posts found on this page';
      return;
    }
    facebookStatus.textContent = `Scraped ${posts.length}, storing…`;
    const res = await fetch(`${API_BASE}/api/extension/facebook/posts`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ posts })
    });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const { ingested, skipped } = await res.json();
    facebookStatus.textContent = `Scraped ${posts.length} — ${ingested} new, ${skipped} already seen`;
  } catch (e) {
    facebookStatus.textContent = 'Failed: ' + e.message;
  } finally {
    facebookScrapeBtn.disabled = false;
  }
}

facebookScrapeBtn.onclick = scrapeAndIngestFacebookPosts;

// ---- "Collect all groups" batch crawl -----------------------------------------------------------
// Candidate-triggered only, drives background.js's FacebookCollectRun (see its own header comment) —
// navigates the active tab through facebook.com/groups/joins/ then every group in it, capped in
// breadth (FACEBOOK_COLLECT_MAX_GROUPS) and filtered to posts within the /fbgroups page's "За последние, ч"
// window, all in background.js. This button owns no navigation/scrolling logic itself, only starts/stops
// the run and renders progress; its label is kept in sync with that window by refreshFacebookCollectAllLabel.

async function startFacebookCollectAll() {
  const tab = await getActiveTab();
  if (!tab?.id || !isFacebookUrl(tab.url || '')) {
    facebookCollectStatus.textContent = 'Open Facebook first';
    return;
  }
  facebookCollectAllBtn.disabled = true;
  facebookCollectStopBtn.style.display = '';
  facebookCollectStatus.textContent = 'Opening your groups list…';
  chrome.runtime.sendMessage({ type: 'START_FACEBOOK_COLLECT', tabId: tab.id });
}

function stopFacebookCollectAll() {
  chrome.runtime.sendMessage({ type: 'STOP_FACEBOOK_COLLECT', tabId: currentFacebookCollectTabId });
  facebookCollectStatus.textContent += ' — stopping…';
}

facebookCollectAllBtn.onclick = startFacebookCollectAll;
facebookCollectStopBtn.onclick = stopFacebookCollectAll;

let currentFacebookCollectTabId = null;

chrome.runtime.onMessage.addListener((msg) => {
  if (msg.type === 'FACEBOOK_COLLECT_PROGRESS') {
    currentFacebookCollectTabId = msg.tabId;
    if (msg.phase === 'listed') {
      facebookCollectStatus.textContent = `Found ${msg.total} group(s), collecting…`;
    } else if (msg.phase === 'group') {
      facebookCollectStatus.textContent = `Group ${msg.current}/${msg.total}: ${msg.groupName}…`;
    } else if (msg.phase === 'group-done') {
      facebookCollectStatus.textContent = `Group ${msg.current}/${msg.total}: ${msg.groupName} (${msg.foundOnPage} found) — ${msg.ingestedTotal} new, ${msg.skippedTotal} seen so far`;
    } else if (msg.phase === 'group-error') {
      facebookCollectStatus.textContent = `Group ${msg.current}/${msg.total}: ${msg.groupName} — skipped (${msg.error})`;
    }
  }
  if (msg.type === 'FACEBOOK_COLLECT_DONE') {
    facebookCollectAllBtn.disabled = false;
    facebookCollectStopBtn.style.display = 'none';
    facebookCollectStatus.textContent = msg.error
      ? `Failed: ${msg.error}`
      : `Done — ${msg.current}/${msg.total} groups, ${msg.ingestedTotal} new, ${msg.skippedTotal} already seen`;
  }
});

// ---- Manual apply-flow recording (side panel status/controls) ------------------------------------
// The recording itself is started from vacancies.html's per-row "Record" button (or a "Repair" link
// below), relayed through content.js/background.js exactly like the single-vacancy Flow button — this
// panel only ever reflects state background.js already owns (recordingTabs), never starts one itself.
let applyFlowRecordingTabId = null;

/**
 * One "Repair" link per REPLAY_FLOW result the apply_flow_execute_marked MCP tool reports back as
 * NEEDS_REPAIR/SITE_UNKNOWN, appended to the activity log next to that vacancy's own line — resumes a
 * manual recording session from that platform's own brokenStepIndex (fetched lazily on click, not for
 * every result up front) instead of re-recording the whole flow from scratch. Additive (one call per
 * REPLAY_FLOW completion) rather than replacing a whole batch's worth at once, since there is no more
 * single "batch done" moment to render them all together.
 */
function renderApplyFlowRepairLink(result) {
  if (result.state !== 'NEEDS_REPAIR' && result.state !== 'SITE_UNKNOWN') return;
  const url = result.url;
  if (!url) return;
  const link = document.createElement('a');
  link.className = 'agent-history-row agent-history-fail';
  link.href = '#';
  link.textContent = `Repair ${result.jobId} (${result.state})`;
  link.style.display = 'block';
  link.onclick = async (e) => {
    e.preventDefault();
    let resumeFromStepIndex;
    try {
      const host = new URL(url).hostname;
      const keyRes = await fetch(`${API_BASE}/api/extension/apply-flow/platform-key?host=${encodeURIComponent(host)}`);
      const { platformKey } = keyRes.ok ? await keyRes.json() : { platformKey: host };
      const flowRes = await fetch(`${API_BASE}/api/extension/apply-flow?platformKey=${encodeURIComponent(platformKey)}`);
      if (flowRes.ok) {
        const flow = await flowRes.json();
        if (flow.brokenStepIndex != null) resumeFromStepIndex = flow.brokenStepIndex;
      }
    } catch (err) {
      // fall through with resumeFromStepIndex left undefined — a fresh recording is still useful
    }
    chrome.runtime.sendMessage({ type: 'APPLY_FLOW_RECORD_START', jobId: result.jobId, url, resumeFromStepIndex });
  };
  if (applyFlowActivityLog) applyFlowActivityLog.prepend(link);
}

applyFlowRecordFinishBtn.onclick = () => {
  if (applyFlowRecordingTabId == null) return;
  chrome.runtime.sendMessage({ type: 'APPLY_FLOW_RECORD_FINISH', tabId: applyFlowRecordingTabId, success: true });
};

applyFlowRecordCancelBtn.onclick = () => {
  if (applyFlowRecordingTabId == null) return;
  chrome.runtime.sendMessage({ type: 'APPLY_FLOW_RECORD_FINISH', tabId: applyFlowRecordingTabId, success: false });
};

chrome.runtime.onMessage.addListener((msg) => {
  if (msg.type === 'APPLY_FLOW_RECORDING_STARTED') {
    applyFlowRecordingTabId = msg.tabId;
    applyFlowRecordPanel.style.display = '';
    applyFlowRecordStatus.textContent = `Recording for platform "${msg.platformKey}" — 0 steps`;
    if (msg.existingFlow) {
      applyFlowRecordWarning.style.display = '';
      applyFlowRecordWarning.textContent = `This platform already has a ${msg.existingFlow.stepCount}-step ${msg.existingFlow.status} flow — Finish & Save will replace it.`;
    } else {
      applyFlowRecordWarning.style.display = 'none';
    }
    return;
  }
  if (msg.type === 'APPLY_FLOW_TAB_CHANGED') {
    if (msg.oldTabId === applyFlowRecordingTabId) applyFlowRecordingTabId = msg.newTabId;
    return;
  }
  if (msg.type === 'APPLY_FLOW_STEP_RECORDED') {
    if (msg.tabId !== applyFlowRecordingTabId) return;
    const count = msg.stepCount == null ? '?' : msg.stepCount;
    applyFlowRecordStatus.textContent = applyFlowRecordStatus.textContent.replace(/\d+ steps$|\? steps$/, `${count} steps`);
    return;
  }
  if (msg.type === 'APPLY_FLOW_RECORDING_FINISHED') {
    if (msg.tabId !== applyFlowRecordingTabId) return;
    applyFlowRecordingTabId = null;
    applyFlowRecordPanel.style.display = 'none';
  }
});

// ---- "Current user" mode auto-send countdown ---------------------------------------------------
// Only the 'currentUser' mode label promises auto-send ("Manual" explicitly promises "review, hit Send
// yourself" — see sidepanel.html). Once a confident reply lands in the compose box (see
// applyLinkedinDraft below), this runs a visible 1-minute countdown in the panel and then clicks Send
// on that same tab via content.js#sendLinkedInReply — which never re-types anything, so a candidate who
// edits or clears the box in the meantime is always respected. Ticks off Date.now() against a fixed
// deadline (not a decrementing counter) so it stays correct even if a tick is delayed.
const AUTO_SEND_DELAY_MS = 60000;
let autoSendDeadline = null;
let autoSendTabId = null;
let autoSendThreadId = null;
let autoSendReplyText = null;
let autoSendDraftId = null;

/** Tells the backend this LinkedinReadyDraft actually went out, mirroring background.js#reportLinkedinDraftSent — otherwise the row stays sent=false and piles up in Android. Best-effort. */
function reportLinkedinDraftSent(draftId) {
  if (!draftId) return;
  fetch(`${API_BASE}/api/extension/linkedin-chat/ready-drafts/${draftId}/mark-sent`, { method: 'PATCH' }).catch(() => {});
}

function cancelAutoSendCountdown() {
  autoSendDraftId = null;
  if (autoSendTimer) clearInterval(autoSendTimer);
  autoSendTimer = null;
  autoSendDeadline = null;
  autoSendTabId = null;
  autoSendThreadId = null;
  autoSendReplyText = null;
  agentAutoSendWrap.style.display = 'none';
}

/** Called from the same tab-change hooks as checkLinkedinConversationChanged: if a countdown is pending and the candidate has since navigated that tab to a different conversation (or away from LinkedIn), abort it — sendLinkedInReply always targets "whatever this tab is showing right now", so a stale countdown could otherwise send into the wrong person's chat. */
async function checkAutoSendConversationChanged() {
  if (autoSendThreadId == null) return;
  let tab;
  try {
    tab = await chrome.tabs.get(autoSendTabId);
  } catch (e) {
    cancelAutoSendCountdown(); // tab closed
    return;
  }
  const currentThreadId = tab?.url ? linkedinThreadId(tab.url) : null;
  if (currentThreadId !== autoSendThreadId) {
    cancelAutoSendCountdown();
    agentStatus.textContent = 'Conversation changed — auto-send cancelled';
  }
}

async function tickAutoSendCountdown() {
  if (autoSendDeadline == null) return;
  const remaining = autoSendDeadline - Date.now();
  if (remaining > 0) {
    agentAutoSendText.textContent = `Sending in ${Math.ceil(remaining / 1000)}s — review the compose box, or cancel below`;
    return;
  }
  const tabId = autoSendTabId;
  const replyText = autoSendReplyText;
  const draftId = autoSendDraftId;
  cancelAutoSendCountdown();
  const result = await chrome.tabs.sendMessage(tabId, { type: 'SEND_LINKEDIN_REPLY', text: replyText })
    .catch(() => ({ sent: false, alreadyAnswered: false }));
  // Same resolution rule as background.js#processLinkedinAutoSend: sent, or the candidate already answered.
  if (result?.sent || result?.alreadyAnswered) reportLinkedinDraftSent(draftId);
  agentStatus.textContent = result?.sent
    ? 'Reply sent'
    : result?.alreadyAnswered
      ? 'You already replied — auto-send skipped'
      : 'Auto-send timer elapsed, but could not find the Send button — send it yourself';
}

function startAutoSendCountdown(tabId, threadId, replyText, draftId) {
  cancelAutoSendCountdown();
  stopManagedAutoSendCountdown(); // this widget can only show one countdown at a time
  autoSendDraftId = draftId ?? null;
  autoSendTabId = tabId;
  autoSendThreadId = threadId;
  autoSendReplyText = replyText;
  autoSendDeadline = Date.now() + AUTO_SEND_DELAY_MS;
  agentAutoSendWrap.style.display = 'block';
  tickAutoSendCountdown();
  autoSendTimer = setInterval(tickAutoSendCountdown, 1000);
}

agentCancelSendBtn.onclick = () => {
  if (managedAutoSendPending) {
    chrome.runtime.sendMessage({ type: 'CANCEL_MANAGED_AUTO_SEND', id: managedAutoSendPending.id }).catch(() => {});
    stopManagedAutoSendCountdown();
    agentAutoSendWrap.style.display = 'none';
    agentStatus.textContent = 'Auto-send cancelled — review and hit Send yourself';
    return;
  }
  cancelAutoSendCountdown();
  agentStatus.textContent = 'Auto-send cancelled — review and hit Send yourself';
};

// ---- Background-driven ("Current user"/managed) auto-send countdown ----------------------------------
// Counterpart to the widget above, but for a reply background.js drafted and inserted entirely on its
// own (checkManagedContinuation/checkCurrentUserConversation, e.g. while this panel was showing a
// different tab or the Browser Agent section wasn't touched at all) rather than via the Start button —
// see processLinkedinAutoSend's managedAutoSend/sendAt handling. Reuses the exact same wrap/text/cancel
// elements as startAutoSendCountdown above (mutually exclusive — see the stop calls on both sides), the
// only difference is this one never sends anything itself: background.js's own 1-minute alarm tick does
// that once `sendAt` elapses, this is purely a display + CANCEL_MANAGED_AUTO_SEND trigger. Tracked by the
// ready-draft's own id, not tabId, since the drafting tab and whatever tab is active in this panel right
// now often differ.
let managedAutoSendTimer = null;
let managedAutoSendPending = null; // the background.js `ready` entry currently shown, or null

function stopManagedAutoSendCountdown() {
  if (managedAutoSendTimer) clearInterval(managedAutoSendTimer);
  managedAutoSendTimer = null;
  managedAutoSendPending = null;
}

function tickManagedAutoSendCountdown() {
  if (!managedAutoSendPending) return;
  const remaining = managedAutoSendPending.sendAt - Date.now();
  if (remaining > 0) {
    agentAutoSendText.textContent = `Sending to ${managedAutoSendPending.name || 'contact'} in ${Math.ceil(remaining / 1000)}s — review the compose box, or cancel below`;
    return;
  }
  // Deadline reached — nudge background.js to send right now instead of waiting for
  // LINKEDIN_DRAFT_POLL_ALARM's next 1-minute tick (processLinkedinAutoSend is idempotent, so this is
  // safe even if that alarm already handled it, or fires again a moment later).
  chrome.runtime.sendMessage({ type: 'TRIGGER_LINKEDIN_AUTO_SEND' }).catch(() => {});
  stopManagedAutoSendCountdown();
  agentAutoSendWrap.style.display = 'none';
}

/** Called on load and on every LINKEDIN_DRAFTS_UPDATED push — finds whichever managedAutoSend entry (if any) is still awaiting its sendAt deadline and shows/updates/hides the countdown widget accordingly. */
async function refreshManagedAutoSendCountdown() {
  if (autoSendTimer) return; // the Start-button countdown owns the widget right now — don't fight it
  let drafts = [];
  try {
    const res = await chrome.runtime.sendMessage({ type: 'GET_LINKEDIN_AUTO_DRAFTS' });
    drafts = res?.drafts || [];
  } catch (e) {
    return;
  }
  const pending = drafts.find((d) => d.managedAutoSend && d.inserted && !d.sent && !d.cancelled && d.sendAt);
  if (!pending) {
    if (managedAutoSendPending) {
      stopManagedAutoSendCountdown();
      agentAutoSendWrap.style.display = 'none';
    }
    return;
  }
  managedAutoSendPending = pending;
  agentAutoSendWrap.style.display = 'block';
  tickManagedAutoSendCountdown();
  if (!managedAutoSendTimer) managedAutoSendTimer = setInterval(tickManagedAutoSendCountdown, 1000);
}

/**
 * Fetches each pending attachment's actual bytes via the content script already on this thread's tab
 * (content.js#downloadLinkedInAttachment — this backend has no LinkedIn session of its own) and uploads
 * them, mirroring background.js's own downloadAndUploadLinkedinAttachments (same idiom duplicated rather
 * than shared, see postLinkedinChatHistory's own doc below). Best-effort: no tab found or a download
 * failure just leaves that attachment un-fetched, no retry.
 */
async function downloadAndUploadLinkedinAttachments(threadId, pendingAttachments) {
  if (!pendingAttachments || !pendingAttachments.length) return;
  const tab = await findLinkedinMessagingTabByThreadId(threadId);
  if (!tab) return;
  for (const pending of pendingAttachments) {
    try {
      // buttonId (no plain href — LinkedIn's JS-only "download" button, see content.js#findLinkedInMessageAttachments)
      // vs url (a plain CDN href) each need a different content-script fetch path.
      const downloaded = pending.buttonId
        ? await chrome.tabs.sendMessage(tab.id, { type: 'DOWNLOAD_LINKEDIN_ATTACHMENT_VIA_BUTTON', buttonId: pending.buttonId }, { frameId: 0 })
        : await chrome.tabs.sendMessage(tab.id, { type: 'DOWNLOAD_LINKEDIN_ATTACHMENT', url: pending.url }, { frameId: 0 });
      if (!downloaded?.ok) continue;
      await fetch(`${API_BASE}/api/extension/linkedin-chat/attachment`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          threadId,
          chatMessageId: pending.chatMessageId,
          name: downloaded.fileName || pending.name,
          url: pending.url || null,
          contentType: downloaded.contentType,
          dataBase64: downloaded.dataBase64
        })
      });
    } catch (e) {
      // best-effort, see function doc
    }
  }
}

/** Fire-and-forget — appends whatever's new in this scrape to the webapp's durable per-thread transcript (LinkedinChatMessage), mirroring background.js's own postLinkedinChatHistory (separate, unbundled scripts, same idiom duplicated rather than shared). Any attachment on a newly-appended message is then downloaded and uploaded too. */
function postLinkedinChatHistory(threadId, messages) {
  fetch(`${API_BASE}/api/extension/linkedin-chat/history`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ threadId, messages })
  })
    .then((res) => (res.ok ? res.json() : null))
    .then((body) => downloadAndUploadLinkedinAttachments(threadId, body?.pendingAttachments))
    .catch(() => {});
}

/** First Start click for a contact — adds it to the webapp's managed list (LinkedinManagedContact) so background.js's checkManagedContinuation keeps drafting/sending for this thread from now on without the button being clicked again, and hides the button immediately rather than waiting for the next tab-change check. */
async function markLinkedinContactManaged(threadId, threadUrl, contactName) {
  if (!threadId) return;
  try {
    await fetch(`${API_BASE}/api/extension/linkedin-chat/managed`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ threadId, threadUrl, contactName })
    });
    agentStartBtn.style.display = 'none';
  } catch (e) {
    // best-effort — worst case Start stays visible and the next click marks it managed again
  }
}

async function startLinkedinAutoReply() {
  const tab = await getActiveTab();
  if (!tab?.id || !isLinkedinConversationUrl(tab.url || '')) {
    agentStatus.textContent = 'Leave the goal empty only with an open LinkedIn conversation — it reads the chat and drafts/inserts a reply';
    return;
  }
  agentStartBtn.disabled = true;
  agentProposedWrap.style.display = 'none';
  agentHistoryList.innerHTML = '';
  cancelAutoSendCountdown();
  agentStatus.textContent = 'Reading conversation…';
  try {
    const scrapeRes = await chrome.tabs.sendMessage(tab.id, { type: 'SCRAPE_LINKEDIN_CHAT' }, { frameId: 0 });
    const messages = scrapeRes?.messages || [];
    if (!messages.length) {
      agentStatus.textContent = 'No messages found — open a conversation first';
      return;
    }
    agentPendingMessages = messages;
    agentPendingThreadId = linkedinThreadId(tab.url);
    agentPendingName = scrapeRes?.name || '';
    postLinkedinChatHistory(agentPendingThreadId, messages);
    await markLinkedinContactManaged(agentPendingThreadId, tab.url, agentPendingName);
    agentStatus.textContent = 'Drafting a reply…';
    const draft = await draftLinkedinReply(messages, undefined, agentPendingName, tab.url,
      'chrome-extension:sidepanel.js#startLinkedinAutoReply (candidate clicked Start)');
    await applyLinkedinDraft(tab.id, draft, agentPendingThreadId);
  } catch (e) {
    agentStatus.textContent = 'Failed: ' + e.message;
  } finally {
    agentStartBtn.disabled = false;
  }
}

/**
 * POSTs to the /api/extension/linkedin-chat/reply endpoint, plus the optional candidateAnswer, and
 * polls it to completion. `name` (the conversation partner, best-effort) is only used to tag the
 * backend's queue entry for this request — it does not affect drafting. `threadUrl` (the tab's URL
 * at call time) is only used if this poll loop times out — see below.
 *
 * The interactive lane also carries KB_DIALOGUE and BROWSER_AGENT_STEP calls (see
 * RateLimiterService#laneFor), so a reply already waiting behind one or two of those is normal, not
 * stuck — the deadline below is generous for that reason. If it's ever hit anyway, the request is not
 * abandoned: it's handed off to background.js (REGISTER_PENDING_LINKEDIN_DRAFT) so its own
 * linkedinDraftPoll alarm keeps checking every minute — same durable poll the Auto-Check drafting path
 * already relies on — and once ready it's inserted into the compose box (if that tab is still open) and
 * logged server-side, visible in the webapp's LinkedIn Agent tab, even though this call already gave up
 * and threw.
 */
async function draftLinkedinReply(messages, candidateAnswer, name, threadUrl, source) {
  setLlmRequestPending(true);
  try {
    const res = await fetch(`${API_BASE}/api/extension/linkedin-chat/reply`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        messages, candidateAnswer: candidateAnswer || undefined, name: name || undefined,
        threadId: threadUrl ? linkedinThreadId(threadUrl) : undefined, threadUrl: threadUrl || undefined,
        // The side panel calling this is, by definition, open right now and about to render a
        // confident=false result live via applyLinkedinDraft's own proposed-answer box below — tells the
        // backend not to also persist a durable question row for it (see
        // LinkedinChatReplyService#enqueue's `liveAnswerBox` param).
        liveAnswerBox: true,
        source: source || 'chrome-extension:sidepanel.js#draftLinkedinReply (unspecified caller)'
      })
    });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const { id } = await res.json();
    const deadline = Date.now() + 180000;
    while (Date.now() < deadline) {
      const pollRes = await fetch(`${API_BASE}/api/extension/linkedin-chat/reply/poll/${encodeURIComponent(id)}`);
      const data = pollRes.ok ? await pollRes.json() : { status: 'FAILED' };
      if (data.status === 'DONE') return data;
      if (data.status === 'FAILED') throw new Error(data.error || 'draft failed');
      await new Promise((r) => setTimeout(r, 700));
    }
    chrome.runtime.sendMessage({ type: 'REGISTER_PENDING_LINKEDIN_DRAFT', id, threadUrl, name }).catch(() => {});
    throw new Error('still queued behind other requests — it\'ll be inserted here (or logged in the webapp\'s LinkedIn Agent tab) once ready, no need to retry');
  } finally {
    setLlmRequestPending(false);
  }
}

/**
 * Best-effort — a failure here never blocks the actual reply flow, it just means the rule wasn't
 * saved. `situation` is the model's own `interpretation` of what was being asked (already a decent
 * situation description, no need to make the candidate write one from scratch); `guidance` is
 * whatever the candidate just typed as their answer.
 */
async function saveLinkedinReplyRule(situation, guidance) {
  try {
    await fetch(`${API_BASE}/api/linkedin-reply-rules`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ situation, guidance })
    });
  } catch (e) {
    // Non-fatal — the reply itself already went through.
  }
}

/** Confident: inserts straight into the compose box (never sends — same convention as every other LinkedIn insert in this extension). Not confident: shows the model's interpretation of what's being asked plus the "type your own answer" box instead of guessing. */
async function applyLinkedinDraft(tabId, draft, threadId) {
  if (draft.confident && draft.reply) {
    const insertRes = await chrome.tabs.sendMessage(tabId, { type: 'INSERT_LINKEDIN_REPLY', text: draft.reply });
    if (insertRes?.ok && currentAgentMode !== 'manual') {
      startAutoSendCountdown(tabId, threadId, draft.reply, draft.draftId);
      agentStatus.textContent = 'Reply drafted and inserted';
    } else {
      agentStatus.textContent = insertRes?.ok ? 'Reply drafted and inserted — review and hit Send yourself' : 'Drafted, but could not find the compose box';
    }
    const row = document.createElement('div');
    row.className = 'agent-history-row';
    row.textContent = draft.reply;
    agentHistoryList.appendChild(row);
    agentProposedWrap.style.display = 'none';
    agentPendingMessages = null;
    agentPendingThreadId = null;
    agentPendingName = '';
  } else {
    agentStatus.textContent = "Not confident enough to answer on its own — see below";
    agentInterpretation.textContent = draft.interpretation || "Couldn't tell what's being asked — check the conversation yourself.";
    agentProposedInput.value = '';
    agentSaveAsRuleCheckbox.checked = false;
    agentProposedWrap.style.display = 'block';
  }
}

agentProposedSubmitBtn.onclick = async () => {
  const answer = agentProposedInput.value.trim();
  if (!answer || !agentPendingMessages) return;
  const tab = await getActiveTab();
  if (!tab?.id) return;
  // Hard guard: the candidate may have switched to a different person's conversation while this
  // box was open (see checkLinkedinConversationChanged, which handles the common case proactively) —
  // re-verify right before the call fires regardless, since that's the one check that actually
  // prevents phrasing this answer into the wrong chat.
  if (linkedinThreadId(tab.url || '') !== agentPendingThreadId) {
    agentProposedWrap.style.display = 'none';
    agentPendingMessages = null;
    agentPendingThreadId = null;
    agentPendingName = '';
    agentStatus.textContent = 'Conversation changed — click Start again to draft a reply for this person';
    return;
  }
  const saveAsRule = agentSaveAsRuleCheckbox.checked;
  const situation = agentInterpretation.textContent;
  agentProposedSubmitBtn.disabled = true;
  agentStatus.textContent = 'Phrasing your answer…';
  try {
    const draft = await draftLinkedinReply(agentPendingMessages, answer, agentPendingName, tab.url,
      'chrome-extension:sidepanel.js#submitProposedAnswer (candidate answered the low-confidence proposed-answer box)');
    // The candidate supplied the content this time — always insert, don't loop back into "not confident".
    const insertRes = await chrome.tabs.sendMessage(tab.id, { type: 'INSERT_LINKEDIN_REPLY', text: draft.reply }, { frameId: 0 });
    if (insertRes?.ok && currentAgentMode !== 'manual') {
      startAutoSendCountdown(tab.id, agentPendingThreadId, draft.reply, draft.draftId);
      agentStatus.textContent = 'Reply inserted';
    } else {
      agentStatus.textContent = insertRes?.ok ? 'Reply inserted — review and hit Send yourself' : 'Drafted, but could not find the compose box';
    }
    if (saveAsRule && situation) {
      await saveLinkedinReplyRule(situation, answer);
    }
    const row = document.createElement('div');
    row.className = 'agent-history-row';
    row.textContent = draft.reply;
    agentHistoryList.appendChild(row);
    agentProposedWrap.style.display = 'none';
    agentProposedInput.value = '';
    agentSaveAsRuleCheckbox.checked = false;
    agentPendingMessages = null;
    agentPendingThreadId = null;
    agentPendingName = '';
  } catch (e) {
    agentStatus.textContent = 'Failed: ' + e.message;
  } finally {
    agentProposedSubmitBtn.disabled = false;
  }
};

// ---- Unattended low-confidence questions (answerable here or from the Android app — whichever the
// candidate reaches first; the backend resolves the same LinkedinReadyDraft row for both, so the
// second answer to arrive just gets a 404) --------------------------------------------------------
// Backed by the same server-side LinkedinReadyDraft rows the Android LinkedIn Notifications tab reads
// (see LinkedinChatReplyService#recordPendingQuestion) — GET .../ready-drafts already returns every
// not-yet-sent row, question or ordinary draft, so no dedicated backend endpoint is needed here, just
// a client-side filter on needsAnswer.
let linkedinPendingQuestionsInFlight = false;

async function pollLinkedinPendingQuestions() {
  if (linkedinPendingQuestionsInFlight) return;
  linkedinPendingQuestionsInFlight = true;
  try {
    const res = await fetch(`${API_BASE}/api/extension/linkedin-chat/ready-drafts`);
    if (!res.ok) return;
    const drafts = await res.json();
    renderLinkedinPendingQuestions(drafts.filter((d) => d.needsAnswer));
  } catch (e) {
    // best-effort — retried on the next tick
  } finally {
    linkedinPendingQuestionsInFlight = false;
  }
}

function renderLinkedinPendingQuestions(questions) {
  if (!questions.length) {
    linkedinPendingQuestionsPanel.style.display = 'none';
    linkedinPendingQuestionsList.innerHTML = '';
    return;
  }
  linkedinPendingQuestionsPanel.style.display = '';
  linkedinPendingQuestionsList.innerHTML = '';
  for (const q of questions) {
    const wrap = document.createElement('div');
    wrap.className = 'agent-proposed';
    const who = document.createElement('div');
    who.textContent = q.contactName || 'Unknown contact';
    who.style.fontWeight = '600';
    const interpretation = document.createElement('div');
    interpretation.className = 'agent-interpretation';
    interpretation.textContent = q.interpretation || '';
    const input = document.createElement('textarea');
    input.rows = 3;
    input.placeholder = 'What do you want to say? Any language — the agent will phrase it as a reply.';
    input.style.width = '100%';
    input.style.boxSizing = 'border-box';
    input.style.fontFamily = 'inherit';
    input.style.resize = 'vertical';
    input.style.marginBottom = '6px';
    const submitBtn = document.createElement('button');
    submitBtn.className = 'apply-btn';
    submitBtn.textContent = 'Use this answer';
    const status = document.createElement('div');
    status.className = 'status';
    submitBtn.onclick = async () => {
      const answer = input.value.trim();
      if (!answer) return;
      submitBtn.disabled = true;
      status.textContent = 'Sending…';
      try {
        const res = await fetch(`${API_BASE}/api/extension/linkedin-chat/ready-drafts/${q.id}/answer`, {
          method: 'PATCH',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ answer })
        });
        if (res.status === 404) {
          // Already answered from the phone (or elsewhere) in the meantime — not an error, just lost the race.
          status.textContent = 'Already answered elsewhere';
          setTimeout(pollLinkedinPendingQuestions, 1000);
          return;
        }
        if (!res.ok) throw new Error(`HTTP ${res.status}`);
        status.textContent = 'Answer sent — drafting the reply now';
        setTimeout(pollLinkedinPendingQuestions, 1000);
      } catch (e) {
        status.textContent = 'Failed: ' + e.message;
        submitBtn.disabled = false;
      }
    };
    wrap.append(who, interpretation, input, submitBtn, status);
    linkedinPendingQuestionsList.appendChild(wrap);
  }
}

pollLinkedinPendingQuestions();
setInterval(pollLinkedinPendingQuestions, 5000);

function stopAgent() {
  if (currentAgentTabId == null) return;
  chrome.runtime.sendMessage({ type: 'AGENT_STOP', tabId: currentAgentTabId });
}

function approveAgentAction() {
  if (currentAgentTabId == null) return;
  chrome.runtime.sendMessage({ type: 'AGENT_APPROVE', tabId: currentAgentTabId });
}

function rejectAgentAction() {
  if (currentAgentTabId == null) return;
  chrome.runtime.sendMessage({ type: 'AGENT_REJECT', tabId: currentAgentTabId });
}

agentStartBtn.onclick = startLinkedinAutoReply;
agentStopBtn.onclick = stopAgent;
agentApproveBtn.onclick = approveAgentAction;
agentRejectBtn.onclick = rejectAgentAction;

chrome.runtime.onMessage.addListener((msg) => {
  if (msg.type === 'AGENT_STATE') loadAgentState();
});

loadAgentState();

function renderBlocks(highlightKeys = []) {
  blocksEl.innerHTML = '';
  const groups = new Map();
  for (const b of currentBlocks) {
    if (!groups.has(b.group)) groups.set(b.group, []);
    groups.get(b.group).push(b);
  }
  for (const [group, items] of groups) {
    const h = document.createElement('div');
    h.className = 'group-title';
    h.textContent = group;
    blocksEl.appendChild(h);
    for (const b of items) {
      const card = document.createElement('div');
      card.className = 'block-card' + (highlightKeys.includes(b.key) ? ' block-highlight' : '');
      card.innerHTML = `<div class="block-label">${escapeHtml(b.label)}</div><div class="block-value">${escapeHtml(b.value)}</div>`;
      const copyBtn = document.createElement('button');
      copyBtn.textContent = 'Copy';
      copyBtn.onclick = () => navigator.clipboard.writeText(b.value);
      card.appendChild(copyBtn);
      blocksEl.appendChild(card);
    }
  }
}

async function loadVacancyData(jobId) {
  jobId = (jobId ?? jobIdInput.value).trim();
  if (!jobId) return;
  jobIdInput.value = jobId;
  statusEl.textContent = 'Loading…';
  try {
    const res = await fetch(`${API_BASE}/api/extension/vacancy-data?jobId=${encodeURIComponent(jobId)}`);
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const data = await res.json();
    currentBlocks = data.blocks || [];
    currentBlocks.push(CV_FILE_BLOCK);
    renderBlocks();
    statusEl.textContent = currentBlocks.length > 1
      ? `Loaded ${currentBlocks.length - 1} blocks`
      : 'No CV/cover letter generated yet for this vacancy';
  } catch (e) {
    statusEl.textContent = 'Load failed: ' + e.message;
  }
  refreshCvStatus(jobId);
}

/** Checks whether a tailored CV already exists for this vacancy and sets the attachment button's state accordingly. Also
 * recovers the "Generating…" indicator after a side panel reload, when a generation kicked off before the reload is
 * still running server-side (202 {status: PENDING} — see CvGenerateController#get) but this script's in-memory
 * cvState/cvPollTimer were just reset to their initial values. */
async function refreshCvStatus(jobId) {
  stopCvPolling();
  try {
    const res = await fetch(`${API_BASE}/api/cv-generate?jobId=${encodeURIComponent(jobId)}`);
    if (res.status === 202) {
      setCvState('generating');
      cvPollTimer = setInterval(() => pollCvStillGenerating(jobId), 2000);
      return;
    }
    applyCvMeta(res, res.ok ? await res.json() : null);
  } catch (e) {
    setCvState('none');
  }
}

/** One tick of the reload-recovery poll started by {@link refreshCvStatus} — stops as soon as the generation this panel didn't start itself resolves. */
async function pollCvStillGenerating(jobId) {
  try {
    const res = await fetch(`${API_BASE}/api/cv-generate?jobId=${encodeURIComponent(jobId)}`);
    if (res.status === 202) return; // still running
    stopCvPolling();
    applyCvMeta(res, res.ok ? await res.json() : null);
  } catch (e) {
    stopCvPolling();
    setCvState('none');
  }
}

/** Interprets a resolved (non-202) GET /api/cv-generate response — including the stored row's status (OK/NEEDS_INPUT/ERROR), which the panel used to ignore and misreport any 200 as "ready". */
function applyCvMeta(res, data) {
  if (!res.ok) {
    setCvState('none');
    return;
  }
  if (data.status === 'NEEDS_INPUT') {
    setCvState('none');
    cvStatusEl.textContent = 'Generation needs clarification — finish it on the main app page';
  } else if (data.status === 'ERROR') {
    setCvState('none');
    cvStatusEl.textContent = 'Last generation attempt failed — see the main app page for details';
  } else {
    setCvState('ready');
  }
}

function setCvState(state) {
  cvState = state;
  cvActionBtn.style.display = '';
  cvActionBtn.disabled = state === 'generating';
  if (state === 'none') {
    cvActionBtn.textContent = 'Generate CV';
    cvStatusEl.textContent = 'No CV generated for this vacancy yet';
  } else if (state === 'generating') {
    cvActionBtn.textContent = 'Generating…';
    cvStatusEl.textContent = 'Generating tailored CV…';
  } else {
    cvActionBtn.textContent = 'Insert generated CV';
    cvStatusEl.textContent = 'CV ready';
    if (flowWaitingForCv && flowWaitingForCv === jobIdInput.value.trim()) {
      flowWaitingForCv = null;
      chrome.runtime.sendMessage({ type: 'FLOW_RESUME', jobId: jobIdInput.value.trim() });
    }
  }
}

function stopCvPolling() {
  if (cvPollTimer) {
    clearInterval(cvPollTimer);
    cvPollTimer = null;
  }
}

async function generateCv() {
  const jobId = jobIdInput.value.trim();
  if (!jobId) return;
  setCvState('generating');
  try {
    const res = await fetch(`${API_BASE}/api/cv-generate`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ jobId })
    });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const { id } = await res.json();
    cvPollTimer = setInterval(() => pollCvGeneration(id, jobId), 2000);
  } catch (e) {
    setCvState('none');
    cvStatusEl.textContent = 'Generation failed to start: ' + e.message;
  }
}

async function pollCvGeneration(pollId, jobId) {
  try {
    const res = await fetch(`${API_BASE}/api/cv-generate/poll/${encodeURIComponent(pollId)}`);
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const data = await res.json();
    if (data.status === 'DONE') {
      stopCvPolling();
      setCvState('ready');
    } else if (data.status === 'ERROR' || data.status === 'NEEDS_INPUT') {
      stopCvPolling();
      setCvState('none');
      cvStatusEl.textContent = data.status === 'NEEDS_INPUT'
        ? 'Generation needs clarification — finish it on the main app page'
        : 'Generation failed: ' + (data.error || 'unknown error');
    }
    // else PENDING — keep polling
  } catch (e) {
    stopCvPolling();
    setCvState('none');
    cvStatusEl.textContent = 'Poll failed: ' + e.message;
  }
}

function arrayBufferToBase64(buffer) {
  let binary = '';
  const bytes = new Uint8Array(buffer);
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    binary += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
  }
  return btoa(binary);
}

/** Downloads the already-generated CV PDF and hands it to the content script to drop into the mapped file input via DataTransfer. */
async function insertGeneratedCv() {
  const jobId = jobIdInput.value.trim();
  if (!jobId) return;
  const tab = await getActiveTab();
  if (!tab?.id || !tab.url) {
    cvStatusEl.textContent = 'No active page to insert into';
    return;
  }
  const domain = new URL(tab.url).hostname;
  try {
    const selectorsRes = await fetch(`${API_BASE}/api/extension/selectors?domain=${encodeURIComponent(domain)}`);
    if (!selectorsRes.ok) throw new Error(`HTTP ${selectorsRes.status}`);
    const selectors = await selectorsRes.json();
    const selector = selectors.find(s => s.dataKey === CV_FILE_BLOCK.key);
    if (!selector) {
      cvStatusEl.textContent = `No field mapped to "${CV_FILE_BLOCK.label}" on this page — use "Pick field on page" first`;
      return;
    }
    const pdfRes = await fetch(`${API_BASE}/cv-generate/pdf?jobId=${encodeURIComponent(jobId)}`);
    if (!pdfRes.ok) throw new Error(`HTTP ${pdfRes.status}`);
    const buffer = await pdfRes.arrayBuffer();
    const disposition = pdfRes.headers.get('Content-Disposition') || '';
    const match = disposition.match(/filename\*?=(?:UTF-8'')?"?([^";]+)"?/i);
    const filename = match ? decodeURIComponent(match[1]) : 'CV.pdf';
    const response = await chrome.tabs.sendMessage(tab.id, {
      type: 'INSERT_FILE',
      xpath: selector.xpath,
      base64: arrayBufferToBase64(buffer),
      filename,
      mime: 'application/pdf'
    });
    cvStatusEl.textContent = response && response.ok ? 'CV file inserted' : 'Could not find the mapped field on the page';
  } catch (e) {
    cvStatusEl.textContent = 'Insert failed: ' + e.message;
  }
}

cvActionBtn.onclick = () => {
  if (cvState === 'none') generateCv();
  else if (cvState === 'ready') insertGeneratedCv();
};

async function togglePickMode() {
  pickModeOn = !pickModeOn;
  pickBtn.textContent = pickModeOn ? 'Stop picking' : 'Pick field on page';
  pickBtn.classList.toggle('active', pickModeOn);
  const tab = await getActiveTab();
  if (tab?.id) {
    chrome.tabs.sendMessage(tab.id, { type: 'SET_PICK_MODE', active: pickModeOn }).catch(() => {});
  }
}

// Cheap suggestion heuristic: does the picked element's hint text contain the data block's key or
// a significant word from its label? Good enough to pre-select the likely match; the candidate
// always confirms via the dropdown before saving.
function guessMatches(hint) {
  if (!hint) return [];
  const h = hint.toLowerCase();
  return currentBlocks
    .filter(b => h.includes(b.key.toLowerCase())
      || b.label.toLowerCase().split(/\s+/).some(w => w.length > 2 && h.includes(w)))
    .map(b => b.key);
}

/** Shared by a real pick-mode click (FIELD_PICKED) and a flow-paused field (FLOW_NEEDS_INPUT) — same dropdown / "create a new Markup" fallback either way. */
function showPickPanel(pick) {
  pendingPick = pick;
  const matches = guessMatches(pick.hint);
  renderBlocks(matches);
  pickPanel.style.display = 'block';
  pickHint.textContent = `Field: ${pick.tagName || ''}${pick.hint ? ' — ' + pick.hint : ''}`;
  pickSelect.innerHTML = currentBlocks
    .map(b => `<option value="${escapeHtml(b.key)}">${escapeHtml(b.label)}</option>`)
    .join('');
  if (matches.length) pickSelect.value = matches[0];
  // Prefills the "new Markup" name with the picked element's own id/name attribute (e.g.
  // "job_application_phone") — usually the closest thing to a stable, readable field name a page
  // gives us, but the candidate can freely overwrite it before saving.
  pickMarkupName.value = pick.elementId || pick.elementName || '';
  pickMarkupText.value = pick.existingText || '';
}

/** background.js's FlowRun state notifications (see FlowState there) — drives the "Start Processing" button. NEEDS_INPUT/NEEDS_CV arrive via their own richer messages below instead, so aren't handled here. */
function handleFlowState(msg) {
  switch (msg.state) {
    case FlowState.NAVIGATING:
    case FlowState.VERIFYING_SITE:
      flowPanel.style.display = 'none';
      statusEl.textContent = 'Flow: loading vacancy page…';
      break;
    case FlowState.SITE_UNKNOWN:
      flowPanel.style.display = 'none';
      statusEl.textContent = `Flow: no field mapping known yet for ${msg.domain} — map its fields with "Pick field on page", then click "Flow" again`;
      break;
    case FlowState.READY:
      currentFlowJobId = msg.jobId;
      flowPanel.style.display = 'block';
      statusEl.textContent = `Flow: ready to fill ${msg.domain}`;
      loadVacancyData(msg.jobId);
      break;
    case FlowState.RUNNING:
      flowPanel.style.display = 'none';
      statusEl.textContent = 'Flow: filling…';
      break;
    case FlowState.DONE:
      flowPanel.style.display = 'none';
      statusEl.textContent = 'Flow: done';
      break;
    case FlowState.ERROR:
      flowPanel.style.display = 'none';
      statusEl.textContent = 'Flow: failed — click "Flow" again to retry';
      break;
  }
}

flowStartBtn.onclick = () => {
  if (!currentFlowJobId) return;
  flowPanel.style.display = 'none';
  chrome.runtime.sendMessage({ type: 'FLOW_RUN', jobId: currentFlowJobId });
};

chrome.runtime.onMessage.addListener((msg) => {
  if (msg.type === 'VACANCY_SELECTED') {
    if (msg.jobId) loadVacancyData(msg.jobId);
    return;
  }
  if (msg.type === 'FIELD_PICKED') {
    showPickPanel(msg);
    return;
  }
  if (msg.type === 'FLOW_STATE') {
    handleFlowState(msg);
    return;
  }
  // background.js's checkManagedContinuation resolved the managed-list check for whichever thread the
  // active tab is currently on — update the Start button without waiting for this panel's own fetch.
  if (msg.type === 'LINKEDIN_MANAGED_STATUS') {
    getActiveTab().then((tab) => {
      if (tab?.url && linkedinThreadId(tab.url) === msg.threadId) {
        agentStartBtn.style.display = msg.managed ? 'none' : '';
        linkedinExternalBanner.style.display = msg.external ? '' : 'none';
      }
    });
    return;
  }
  // background.js's watches (checkManagedContinuation/checkCurrentUserConversation/runLinkedinCheck)
  // broadcast this right before/after their own POST to /reply, same as draftLinkedinReply below does
  // for the Start-button flow — a single counter (not per-thread) since the panel only needs "is
  // something in flight right now", not which conversation it belongs to.
  if (msg.type === 'LINKEDIN_LLM_REQUEST_PENDING') {
    setLlmRequestPending(msg.pending);
    return;
  }
  // The "Flow" auto-apply button (background.js) paused because a mapped field has no Markup/CV
  // value to fill it with — reuse the same pick panel so the candidate resolves it exactly like a
  // manual pick, then resume the flow instead of just closing the panel.
  if (msg.type === 'FLOW_NEEDS_INPUT') {
    flowResumeJobId = msg.jobId;
    statusEl.textContent = 'Flow paused — a mapped field has no value, fill it in below to continue';
    showPickPanel({ domain: msg.domain, xpath: msg.xpath, tagName: 'Flow field', hint: msg.hint, elementId: '', elementName: '' });
    return;
  }
  // The "Flow" auto-apply button paused because the file-attachment field has no generated CV yet —
  // surface the existing Generate/Insert CV button; setCvState('ready') resumes the flow once done.
  if (msg.type === 'FLOW_NEEDS_CV') {
    flowWaitingForCv = msg.jobId;
    statusEl.textContent = 'Flow paused — generate a CV below to continue';
    loadVacancyData(msg.jobId);
    return;
  }
});

pickSave.onclick = async () => {
  if (!pendingPick) return;
  const dataKey = pickSelect.value;
  const block = currentBlocks.find(b => b.key === dataKey);
  try {
    await fetch(`${API_BASE}/api/extension/selectors`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        domain: pendingPick.domain,
        xpath: pendingPick.xpath,
        dataKey,
        label: block ? block.label : dataKey,
        elementHint: pendingPick.hint
      })
    });
    statusEl.textContent = 'Mapping saved';
    resumeFlowIfPending();
  } catch (e) {
    statusEl.textContent = 'Save failed: ' + e.message;
  }
  pickPanel.style.display = 'none';
  pendingPick = null;
  renderBlocks();
};

/** After a pick-panel save, resumes whatever "Flow" run paused on this field (see FLOW_NEEDS_INPUT) — no-op outside a flow. */
function resumeFlowIfPending() {
  if (!flowResumeJobId) return;
  chrome.runtime.sendMessage({ type: 'FLOW_RESUME', jobId: flowResumeJobId });
  flowResumeJobId = null;
}

pickCancel.onclick = () => {
  // Leave the flow paused (still NEEDS_INPUT server-side) rather than silently resuming with a
  // field left unfilled — clears the linked jobId so a later unrelated pick save can't misfire a
  // resume for it.
  if (flowResumeJobId) {
    statusEl.textContent = 'Flow left paused — click "Flow" again once this field is mapped';
    flowResumeJobId = null;
  }
  pickPanel.style.display = 'none';
  pendingPick = null;
  renderBlocks();
};

// Covers the "the resulting page has fields no fixed data block matches" case (e.g. a combined
// phone/LinkedIn/Facebook contact field): creates a new Markup row, then maps the picked element
// to it exactly like pickSave does for an existing block — same (domain, xpath) upsert.
pickMarkupSave.onclick = async () => {
  if (!pendingPick) return;
  const name = pickMarkupName.value.trim();
  const text = pickMarkupText.value.trim();
  if (!name || !text) {
    statusEl.textContent = 'Markup name and text are both required';
    return;
  }
  try {
    const markupRes = await fetch(`${API_BASE}/api/markup`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name, text })
    });
    if (!markupRes.ok) throw new Error(`HTTP ${markupRes.status}`);
    const markup = await markupRes.json();
    const dataKey = 'markup.' + markup.id;
    await fetch(`${API_BASE}/api/extension/selectors`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        domain: pendingPick.domain,
        xpath: pendingPick.xpath,
        dataKey,
        label: name,
        elementHint: pendingPick.hint
      })
    });
    statusEl.textContent = 'Markup created and mapping saved';
    const jobId = jobIdInput.value.trim();
    if (jobId) await loadVacancyData(jobId);
    resumeFlowIfPending();
  } catch (e) {
    statusEl.textContent = 'Save failed: ' + e.message;
  }
  pickPanel.style.display = 'none';
  pendingPick = null;
  renderBlocks();
};

loadBtn.onclick = loadVacancyData;
jobIdInput.addEventListener('keydown', (e) => { if (e.key === 'Enter') loadVacancyData(); });
pickBtn.onclick = togglePickMode;
pageMarkupsApplyBtn.onclick = applyPageMarkups;

// Re-check for Markup-mapped fields whenever the panel's view of the active tab could have changed —
// switching tabs, navigating, or first opening the panel. Resolves the tab from activeInfo.tabId
// (same as background.js's own onActivated listeners) rather than re-querying getActiveTab()'s
// currentWindow:true — that query resolves against whichever window currently has OS focus, so just
// alt-tabbing to an unrelated browser window (no real tab/conversation change) made it read a
// different window's active tab and wrongly reset every one of these, e.g. showing the Start button
// again for a LinkedIn thread that never stopped being managed.
chrome.tabs.onActivated.addListener(({ tabId }) => {
  chrome.tabs.get(tabId).then((tab) => {
    loadPageMarkups(tab); loadAgentState(); checkLinkedinConversationChanged(tab); checkAutoSendConversationChanged();
    refreshManagedStartVisibility(tab); refreshFacebookPanelVisibility(tab);
  }).catch(() => {});
});
chrome.tabs.onUpdated.addListener((tabId, changeInfo, tab) => {
  if (changeInfo.status === 'complete' && tab.active) {
    loadPageMarkups();
    loadAgentState();
  }
  // LinkedIn is a single-page app — switching conversations changes the URL via history.pushState,
  // which still fires this listener with changeInfo.url set even though status never leaves
  // 'complete' (no real navigation happens). Checked separately from the block above since that one
  // is gated on a fresh page load.
  if (changeInfo.url && tab.active) {
    checkLinkedinConversationChanged();
    checkAutoSendConversationChanged();
  }
  if (tab.active && (changeInfo.status === 'complete' || changeInfo.url)) {
    refreshManagedStartVisibility(tab);
    refreshFacebookPanelVisibility(tab);
  }
});
loadPageMarkups();
refreshManagedStartVisibility();
refreshFacebookPanelVisibility();

// The side panel document isn't destroyed and reloaded just from being hidden (browser
// minimized/restored, switching away without disconnecting the 'sidepanel' port above) — only
// closing the panel does that, per the port-connect comment at the top of this file. So while
// hidden, every one-shot load above just sits on whatever it last fetched; on becoming visible
// again, re-read everything that could have drifted meanwhile instead of trusting stale state —
// the same settings/tab resync the onActivated hook below already does on a tab switch, plus the
// settings that are otherwise only ever read once at script load.
document.addEventListener('visibilitychange', () => {
  if (document.visibilityState !== 'visible') return;
  refreshWebappConnection();
  loadLinkedinCheckInterval();
  loadAgentMode();
  loadAgentState();
  getActiveTab().then((tab) => {
    loadPageMarkups(tab);
    checkLinkedinConversationChanged(tab);
    checkAutoSendConversationChanged(tab);
    refreshManagedStartVisibility(tab);
    refreshFacebookPanelVisibility(tab);
  }).catch(() => {});
});
