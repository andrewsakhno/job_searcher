// Side panel: loads flattened vacancy data from the local server, lets the candidate toggle a
// "pick field" mode on the active tab's content script, and on FIELD_PICKED suggests the best
// matching data block before saving the (domain, xpath) -> dataKey mapping back to the server.
const API_BASE = 'http://localhost:8080';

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

let currentPageMarkupFields = [];

async function getActiveTab() {
  const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
  return tab;
}

function escapeHtml(s) {
  const d = document.createElement('div');
  d.textContent = s ?? '';
  return d.innerHTML;
}

/** Checks the active tab's domain for Markup-mapped fields and shows the "Page markups" + Apply panel if any exist — independent of loading a vacancy by jobId. */
async function loadPageMarkups() {
  const tab = await getActiveTab();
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

/** Checks whether a tailored CV already exists for this vacancy and sets the attachment button's state accordingly. */
async function refreshCvStatus(jobId) {
  stopCvPolling();
  try {
    const res = await fetch(`${API_BASE}/api/cv-generate?jobId=${encodeURIComponent(jobId)}`);
    setCvState(res.ok ? 'ready' : 'none');
  } catch (e) {
    setCvState('none');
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
  pickMarkupText.value = '';
}

chrome.runtime.onMessage.addListener((msg) => {
  if (msg.type === 'VACANCY_SELECTED') {
    if (msg.jobId) loadVacancyData(msg.jobId);
    return;
  }
  if (msg.type === 'FIELD_PICKED') {
    showPickPanel(msg);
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
// switching tabs, navigating, or first opening the panel.
chrome.tabs.onActivated.addListener(() => loadPageMarkups());
chrome.tabs.onUpdated.addListener((tabId, changeInfo, tab) => {
  if (changeInfo.status === 'complete' && tab.active) loadPageMarkups();
});
loadPageMarkups();
