// Opens the side panel on the toolbar icon click instead of a popup.
chrome.runtime.onInstalled.addListener(() => {
  chrome.sidePanel.setPanelBehavior({ openPanelOnActionClick: true }).catch(() => {});
});

// "Flow" auto-apply orchestration. All localhost:8080 networking happens here (a privileged
// extension context, unaffected by the target job site's CSP) — the content script injected into
// the vacancy tab never calls the server itself, it only receives an already-resolved op list to
// write into the DOM (see content.js's RUN_FLOW_FILL handler).
const API_BASE = 'http://localhost:8080';

// jobId -> { tabId, domain }, kept only for this service worker's lifetime. If Chrome recycles the
// worker mid-pause, FLOW_RESUME becomes a silent no-op — the documented v1 limitation is to just
// re-click "Flow", which restarts steps 2-4 from scratch (selectors are keyed by domain, so this is
// naturally idempotent).
const activeFlows = new Map();
// tabId -> jobId, cleared the moment the initial fill pass is kicked off for that tab.
const pendingTabLoads = new Map();

function arrayBufferToBase64(buffer) {
  let binary = '';
  const bytes = new Uint8Array(buffer);
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    binary += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
  }
  return btoa(binary);
}

/** Resolves every selector saved for `domain` into a fill op, or reports the first thing that's missing. */
async function buildFlowPlan(jobId, domain) {
  const [selectorsRes, vacancyRes, cvRes] = await Promise.all([
    fetch(`${API_BASE}/api/extension/selectors?domain=${encodeURIComponent(domain)}`),
    fetch(`${API_BASE}/api/extension/vacancy-data?jobId=${encodeURIComponent(jobId)}`),
    fetch(`${API_BASE}/api/cv-generate?jobId=${encodeURIComponent(jobId)}`)
  ]);
  const selectors = selectorsRes.ok ? await selectorsRes.json() : [];
  const vacancyData = vacancyRes.ok ? await vacancyRes.json() : { blocks: [] };
  const blocks = vacancyData.blocks || [];
  const cvReady = cvRes.ok;

  const ops = [];
  for (const sel of selectors) {
    if (sel.dataKey === 'cv.pdf') {
      if (!cvReady) return { status: 'needs_cv' };
      const pdfRes = await fetch(`${API_BASE}/cv-generate/pdf?jobId=${encodeURIComponent(jobId)}`);
      if (!pdfRes.ok) return { status: 'needs_cv' };
      const buffer = await pdfRes.arrayBuffer();
      const disposition = pdfRes.headers.get('Content-Disposition') || '';
      const match = disposition.match(/filename\*?=(?:UTF-8'')?"?([^";]+)"?/i);
      const filename = match ? decodeURIComponent(match[1]) : 'CV.pdf';
      ops.push({ xpath: sel.xpath, kind: 'file', base64: arrayBufferToBase64(buffer), filename, mime: 'application/pdf' });
      continue;
    }
    const block = blocks.find((b) => b.key === sel.dataKey);
    if (!block) {
      return { status: 'needs_input', selector: sel };
    }
    ops.push({ xpath: sel.xpath, kind: 'text', value: block.value });
  }
  return { status: 'ready', ops };
}

async function setFlowStatus(jobId, status) {
  await fetch(`${API_BASE}/api/jobs/flow/status?jobId=${encodeURIComponent(jobId)}&status=${encodeURIComponent(status)}`,
      { method: 'PATCH' }).catch(() => {});
}

async function runFlow(jobId) {
  const flow = activeFlows.get(jobId);
  if (!flow) return;

  const plan = await buildFlowPlan(jobId, flow.domain);

  if (plan.status === 'needs_cv') {
    await setFlowStatus(jobId, 'NEEDS_INPUT');
    chrome.runtime.sendMessage({ type: 'FLOW_NEEDS_CV', jobId }).catch(() => {});
    return;
  }
  if (plan.status === 'needs_input') {
    await setFlowStatus(jobId, 'NEEDS_INPUT');
    chrome.runtime.sendMessage({
      type: 'FLOW_NEEDS_INPUT',
      jobId,
      domain: flow.domain,
      xpath: plan.selector.xpath,
      hint: plan.selector.elementHint || plan.selector.label
    }).catch(() => {});
    return;
  }

  try {
    await chrome.tabs.sendMessage(flow.tabId, { type: 'RUN_FLOW_FILL', ops: plan.ops });
  } catch (e) {
    // Tab was closed or navigated away — nothing more this flow run can do.
  }
  await setFlowStatus(jobId, 'DONE');
  activeFlows.delete(jobId);
}

chrome.runtime.onMessage.addListener((msg, sender) => {
  if (msg.type === 'FLOW_START') {
    const { jobId, url } = msg;
    // Must run before any await, as close to the original click as possible — Chrome only allows
    // sidePanel.open() when called in direct response to a user gesture.
    if (sender.tab?.id) {
      chrome.sidePanel.open({ tabId: sender.tab.id }).catch(() => {});
    }
    (async () => {
      const domain = new URL(url).hostname;
      const tab = await chrome.tabs.create({ url });
      activeFlows.set(jobId, { tabId: tab.id, domain });
      pendingTabLoads.set(tab.id, jobId);
    })();
    return;
  }
  if (msg.type === 'FLOW_RESUME') {
    runFlow(msg.jobId);
    return;
  }
});

chrome.tabs.onUpdated.addListener((tabId, changeInfo) => {
  if (changeInfo.status !== 'complete') return;
  const jobId = pendingTabLoads.get(tabId);
  if (!jobId) return;
  pendingTabLoads.delete(tabId);
  runFlow(jobId);
});
