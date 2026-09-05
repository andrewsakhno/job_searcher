// Profile page functionality

import { apiFetch, upsertKnowledgeBankEntry, previewCombineKnowledgeBankEntries, confirmCombineKnowledgeBankEntries, revertKnowledgeBankEntry, renameKnowledgeBankSkill, pollGeminiRequest,
    getExtensionSites, getExtensionSelectors, renameExtensionSelector, deleteExtensionSelector,
    getMarkups, updateMarkup, deleteMarkup, getMarkupMacros,
    getLinkedinManagedContacts, getLinkedinChatHistory, deleteLinkedinManagedContact,
    getLinkedinContactClassifications, saveLinkedinContactClassification, deleteLinkedinContactClassification,
    requestLinkedinContactSummary, getLinkedinContactSummaryStatus, pollLinkedinContactSummary, saveLinkedinContactSummary, clearLinkedinContactSummary,
    getLinkedinAutoSendSettings, saveLinkedinManagedAutoSendDelay, setLinkedinDraftCancelled, sendLinkedinChatMessage } from './api.js';
import { escapeAttr } from './utils.js';
import { openKnowledgeBankInterviewDialog } from './knowledge-bank-dialog.js';

function escapeHtml(str) {
    const div = document.createElement('div');
    div.textContent = str;
    return div.innerHTML;
}

function formatAttachmentSize(bytes) {
    if (bytes < 1024) return `${bytes} B`;
    if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
    return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

// --- Tabs ---

document.querySelectorAll('#profileTabs [data-tab]').forEach(btn => {
    btn.addEventListener('click', () => {
        document.querySelectorAll('#profileTabs [data-tab]').forEach(b => b.classList.remove('active'));
        document.querySelectorAll('.tab-pane').forEach(p => p.classList.add('d-none'));
        btn.classList.add('active');
        document.getElementById('tab-pane-' + btn.dataset.tab).classList.remove('d-none');
    });
});

// --- Master CV textarea fills the current browser window height ---

let masterCvReservedHeight;

function resizeMasterCvTextarea() {
    const ta = document.getElementById('profileText');
    if (!ta) return;
    if (masterCvReservedHeight === undefined) {
        masterCvReservedHeight = document.body.scrollHeight - ta.clientHeight;
    }
    ta.style.height = Math.max(300, window.innerHeight - masterCvReservedHeight) + 'px';
}

window.addEventListener('resize', resizeMasterCvTextarea);
resizeMasterCvTextarea();

// --- Bold rendering of the Master CV's own markup ('**skill**' manual bold, '&skill' autocomplete
// mention — see MasterCvSkillMentions on the backend) directly inside the textarea. A plain <textarea>
// can't style substrings, so #profileTextHighlight is an inset-0 div sitting behind it: the textarea's
// own text is made transparent (only the caret stays visible) and the div underneath renders the same
// text with the matched markup wrapped in <strong>, kept in sync on every edit/scroll.
const MASTER_CV_MARKUP_RE = /(\*\*[^\n*]+?\*\*)|(&[^\s&]+)/g;

/** True if `name` matches a Knowledge Bank skill, case-insensitively (allSkills is populated by loadAllSkills below). */
function isKnownSkill(name) {
    const lower = name.toLowerCase();
    return allSkills.some(s => s.toLowerCase() === lower);
}

function renderMasterCvMarkupHtml(text) {
    let result = '';
    let lastIndex = 0;
    let match;
    MASTER_CV_MARKUP_RE.lastIndex = 0;
    while ((match = MASTER_CV_MARKUP_RE.exec(text)) !== null) {
        result += escapeHtml(text.slice(lastIndex, match.index));
        const raw = match[0];
        const skillName = raw.startsWith('&') ? raw.slice(1) : raw.slice(2, -2);
        if (isKnownSkill(skillName)) {
            result += '<strong>' + escapeHtml(raw) + '</strong>';
        } else {
            result += '<span class="master-cv-unknown-skill">' + escapeHtml(raw) + '</span>';
        }
        lastIndex = MASTER_CV_MARKUP_RE.lastIndex;
    }
    result += escapeHtml(text.slice(lastIndex));
    return result;
}

function updateMasterCvHighlight() {
    const ta = document.getElementById('profileText');
    const hl = document.getElementById('profileTextHighlight');
    hl.innerHTML = renderMasterCvMarkupHtml(ta.value);
    hl.scrollTop = ta.scrollTop;
    hl.scrollLeft = ta.scrollLeft;
}

/** Sets the textarea's value and keeps the bold-markup overlay in sync — use instead of a raw `.value =` assignment. */
function setProfileText(text) {
    document.getElementById('profileText').value = text;
    updateMasterCvHighlight();
}

document.getElementById('profileText').addEventListener('scroll', updateMasterCvHighlight);

async function loadProfile() {
    const resp = await apiFetch('/api/profile');
    const data = await resp.json();
    setProfileText(data.profileText || '');
}

// Title/description of the posting behind each currently-rendered missing skill, keyed by normalized
// skill name — populated by loadSkillGap, read by the gapTableBody click handler below so opening the
// preview modal doesn't need another round trip.
let gapSkillPostings = {};

// Full missing-skills list from the last /api/skills/gap load, kept around so the search box can
// re-filter and re-render without another round trip.
let gapMissingSkills = [];

function renderGapTable(missing) {
    const tbody = document.getElementById('gapTableBody');
    if (missing.length === 0) {
        tbody.innerHTML = '<tr><td colspan="3" class="text-muted small">No matching skills</td></tr>';
        return;
    }
    tbody.innerHTML = missing.map(item => {
        const skillCell = item.jobTitle
            ? '<a href="#" class="gap-skill-link" data-skill="' + escapeAttr(item.skill)
                + '" title="Show a posting that asks for this skill">' + escapeHtml(item.skill) + '</a>'
            : escapeHtml(item.skill);
        return '<tr><td>' + skillCell + '</td><td class="text-end">' + item.count + '</td>'
            + '<td><button type="button" class="btn btn-sm btn-outline-primary add-skill-btn" data-skill="'
            + escapeAttr(item.skill) + '"><i class="bi bi-chat-left-question"></i> Add skill</button></td></tr>';
    }).join('');
}

function applyGapSearchFilter() {
    const query = document.getElementById('gapSearchInput').value.trim().toLowerCase();
    const filtered = query
        ? gapMissingSkills.filter(item => item.skill.toLowerCase().includes(query))
        : gapMissingSkills;
    renderGapTable(filtered);
}

document.getElementById('gapSearchInput').addEventListener('input', applyGapSearchFilter);

async function loadSkillGap() {
    const tbody = document.getElementById('gapTableBody');
    try {
        const resp = await apiFetch('/api/skills/gap');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        gapMissingSkills = data.missing || [];
        gapSkillPostings = {};
        gapMissingSkills.forEach(item => {
            gapSkillPostings[item.skill] = {title: item.jobTitle, description: item.jobDescription};
        });
        if (gapMissingSkills.length === 0) {
            tbody.innerHTML = '<tr><td colspan="3" class="text-muted small">No gap — nice!</td></tr>';
            return;
        }
        applyGapSearchFilter();
    } catch (err) {
        tbody.innerHTML = '<tr><td colspan="3" class="text-danger small">Failed to load: ' + escapeHtml(err.message) + '</td></tr>';
    }
}

// Shows the title/description of the posting behind a missing skill (already in gapSkillPostings —
// no extra request needed) in a throwaway Bootstrap modal.
function showGapSkillPostingModal(skill) {
    const posting = gapSkillPostings[skill];
    if (!posting) return;
    document.getElementById('gapPostingModal')?.remove();
    const el = document.createElement('div');
    el.className = 'modal fade';
    el.id = 'gapPostingModal';
    el.setAttribute('tabindex', '-1');
    el.innerHTML = `
        <div class="modal-dialog modal-lg">
            <div class="modal-content">
                <div class="modal-header">
                    <h5 class="modal-title">${escapeHtml(posting.title || '')}</h5>
                    <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                </div>
                <div class="modal-body" style="white-space: pre-wrap;">${escapeHtml(posting.description || '')}</div>
            </div>
        </div>`;
    document.body.appendChild(el);
    el.addEventListener('hidden.bs.modal', () => el.remove());
    new bootstrap.Modal(el).show();
}

document.getElementById('gapTableBody').addEventListener('click', (e) => {
    const link = e.target.closest('.gap-skill-link');
    if (!link) return;
    e.preventDefault();
    showGapSkillPostingModal(link.dataset.skill);
});

// "Add skill" in the gap table opens the same interview widget as the CV-match modal's per-skill
// button, but files a MANUAL-source row (no jobId — the gap is aggregated across postings, not tied
// to one vacancy) via upsertKnowledgeBankEntry, same as cv-generate-manual.js's unmatched-skill pills
// — except fromGap:true here so the row is stored status=GAP, flagging it as a detected-gap capture.
document.getElementById('gapTableBody').addEventListener('click', (e) => {
    const btn = e.target.closest('.add-skill-btn');
    if (!btn) return;
    const skill = btn.dataset.skill;
    openKnowledgeBankInterviewDialog(skill,
        (project, projectId, description) => upsertKnowledgeBankEntry(project, skill, description, true));
});

document.getElementById('saveProfileBtn').addEventListener('click', async () => {
    const btn = document.getElementById('saveProfileBtn');
    const spinner = document.getElementById('saveSpinner');
    const status = document.getElementById('saveStatus');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    status.classList.add('d-none');

    try {
        const resp = await apiFetch('/api/profile', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({
                profileText: document.getElementById('profileText').value
            })
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        status.classList.remove('d-none');
        setTimeout(() => status.classList.add('d-none'), 2000);
        await loadSkillGap();
    } catch (err) {
        alert('Failed to save profile: ' + err.message);
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
});

document.getElementById('resetProfileBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текст профиля дефолтным CV?')) return;
    try {
        const resp = await apiFetch('/api/profile/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        setProfileText(data.profileText || '');
    } catch (err) {
        alert('Failed to load default profile: ' + err.message);
    }
});

document.getElementById('importCvBtn').addEventListener('click', async () => {
    const fileInput = document.getElementById('cvPdfFile');
    const file = fileInput.files[0];
    if (!file) {
        alert('Choose a PDF file first');
        return;
    }
    const btn = document.getElementById('importCvBtn');
    const spinner = document.getElementById('importSpinner');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    try {
        const formData = new FormData();
        formData.append('file', file);
        const resp = await apiFetch('/api/profile/import-cv', {method: 'POST', body: formData});
        const data = await resp.json();
        if (!resp.ok) throw new Error(data.error || 'Status ' + resp.status);
        setProfileText(data.text || '');
    } catch (err) {
        alert('Failed to import CV PDF: ' + err.message);
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
});

async function loadCvGenerateSettings() {
    const resp = await apiFetch('/api/cv-generate-settings');
    const data = await resp.json();
    document.getElementById('cvGeneratePrompt').value = data.prompt || '';
}

async function saveCvGeneratePrompt(prompt) {
    const btn = document.getElementById('saveCvGenerateSettingsBtn');
    const spinner = document.getElementById('saveCvGenerateSettingsSpinner');
    const msg = document.getElementById('saveCvGenerateSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/cv-generate-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadCvGenerateSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveCvGenerateSettingsBtn').addEventListener('click', () =>
    saveCvGeneratePrompt(document.getElementById('cvGeneratePrompt').value));

document.getElementById('resetCvGeneratePromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт генерации CV дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/cv-generate-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveCvGeneratePrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadCvGenerateSettings();

loadProfile();
loadSkillGap();

// --- Skills tab: extraction prompt, model override, candidate skills table ---

async function loadSkillExtractSettings() {
    const resp = await apiFetch('/api/candidate-skill-extraction-settings');
    const data = await resp.json();
    document.getElementById('skillExtractPrompt').value = data.prompt || '';
}

async function saveSkillExtractPrompt(prompt) {
    const btn = document.getElementById('saveSkillExtractPromptBtn');
    const spinner = document.getElementById('saveSkillExtractPromptSpinner');
    const msg = document.getElementById('saveSkillExtractPromptMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/candidate-skill-extraction-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadSkillExtractSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveSkillExtractPromptBtn').addEventListener('click', () =>
    saveSkillExtractPrompt(document.getElementById('skillExtractPrompt').value));

document.getElementById('resetSkillExtractPromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить промпт извлечения скиллов дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/candidate-skill-extraction-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveSkillExtractPrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadSkillExtractSettings();

// Model override — same PROVIDER|MODEL mechanism as the "Model override" cards on /llm-config, scoped
// to just the skill-extraction request type (see LlmConfigController#MODEL_OVERRIDE_KEYS).
async function loadSkillExtractModelOverride() {
    const resp = await apiFetch('/api/llm-config/model-override/SKILL_EXTRACT');
    const data = await resp.json();
    const select = document.getElementById('skillExtractModelSelect');
    const models = data.models || [];
    const groups = new Map();
    for (const m of models) {
        if (!groups.has(m.provider)) groups.set(m.provider, []);
        groups.get(m.provider).push(m);
    }
    let html = '<option value="">По умолчанию (обычный каскад)</option>';
    for (const [provider, entries] of groups) {
        html += `<optgroup label="${escapeHtml(provider)}">`;
        html += entries.map(e => `<option value="${e.provider}|${e.model}">${escapeHtml(e.model)}</option>`).join('');
        html += '</optgroup>';
    }
    select.innerHTML = html;
    select.value = (data.selectedProvider && data.selectedModel) ? `${data.selectedProvider}|${data.selectedModel}` : '';
}

document.getElementById('saveSkillExtractModelBtn').addEventListener('click', async () => {
    const msg = document.getElementById('skillExtractModelMsg');
    const [provider, model] = document.getElementById('skillExtractModelSelect').value.split('|');
    try {
        const resp = await apiFetch('/api/llm-config/model-override/SKILL_EXTRACT', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({provider: provider || '', model: model || ''})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        msg.className = 'small text-success';
        msg.textContent = 'Saved';
        setTimeout(() => { msg.textContent = ''; }, 2000);
    } catch (err) {
        msg.className = 'small text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    }
});

loadSkillExtractModelOverride();

// Candidate skills table — infinite scroll, PAGE_SIZE=10 (see CandidateSkillManager.PAGE_SIZE).
let skillsScrollState = {page: 0, totalPages: 1, loading: false};

function renderSkillRow(s) {
    const tr = document.createElement('tr');
    const added = s.createdAt ? new Date(s.createdAt).toLocaleDateString() : '—';
    tr.innerHTML = '<td>' + escapeHtml(s.skill) + '</td><td class="text-muted small">' + escapeHtml(added) + '</td>';
    return tr;
}

function updateSkillsScrollStatus() {
    const el = document.getElementById('skillsInfiniteScrollStatus');
    if (!el) return;
    el.style.display = skillsScrollState.loading ? 'block' : 'none';
    el.textContent = skillsScrollState.loading ? 'Loading more…' : '';
}

async function loadSkillsPage(page) {
    const resp = await apiFetch('/api/candidate-skills/page?page=' + page);
    if (!resp.ok) throw new Error('Status ' + resp.status);
    return await resp.json();
}

async function refreshSkillsTable() {
    const tbody = document.getElementById('skillsTableBody');
    try {
        const data = await loadSkillsPage(0);
        tbody.innerHTML = '';
        if ((data.content || []).length === 0) {
            tbody.innerHTML = '<tr><td colspan="2" class="text-muted small">No skills yet — use "Import from Master CV" below.</td></tr>';
        } else {
            data.content.forEach(s => tbody.appendChild(renderSkillRow(s)));
        }
        skillsScrollState = {page: 0, totalPages: data.totalPages, loading: false};
        await fillSkillsViewportIfNeeded();
    } catch (err) {
        tbody.innerHTML = '<tr><td colspan="2" class="text-danger small">Failed to load: ' + escapeHtml(err.message) + '</td></tr>';
    }
}

async function loadMoreSkillsIfNeeded() {
    if (skillsScrollState.loading) return;
    if (skillsScrollState.page + 1 >= skillsScrollState.totalPages) return;
    const container = document.getElementById('skillsTable');
    if (container.scrollTop + container.clientHeight < container.scrollHeight - 100) return;
    await loadNextSkillsPage();
    await fillSkillsViewportIfNeeded();
}

async function loadNextSkillsPage() {
    skillsScrollState.loading = true;
    updateSkillsScrollStatus();
    const nextPage = skillsScrollState.page + 1;
    try {
        const data = await loadSkillsPage(nextPage);
        const tbody = document.getElementById('skillsTableBody');
        data.content.forEach(s => tbody.appendChild(renderSkillRow(s)));
        skillsScrollState.page = nextPage;
        skillsScrollState.totalPages = data.totalPages;
    } catch (err) {
        console.error('[profile] loadNextSkillsPage failed', err);
    } finally {
        skillsScrollState.loading = false;
        updateSkillsScrollStatus();
    }
}

// With only PAGE_SIZE=10 rows per fetch, a single page often doesn't overflow the scroll area, so no
// 'scroll' event ever fires to pull in the rest. Keep pulling pages right after render until either the
// content overflows (scroll takes over) or every page has been loaded.
async function fillSkillsViewportIfNeeded() {
    const container = document.getElementById('skillsTable');
    while (skillsScrollState.page + 1 < skillsScrollState.totalPages
            && container.scrollHeight <= container.clientHeight) {
        await loadNextSkillsPage();
    }
}

document.getElementById('skillsTable').addEventListener('scroll', loadMoreSkillsIfNeeded);

document.getElementById('importSkillsBtn').addEventListener('click', async () => {
    const btn = document.getElementById('importSkillsBtn');
    const spinner = document.getElementById('importSkillsSpinner');
    const status = document.getElementById('importSkillsStatus');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    status.textContent = 'Extracting...';
    try {
        const resp = await apiFetch('/api/candidate-skills/extract', {method: 'POST'});
        if (!resp.ok) {
            const data = await resp.json().catch(() => ({}));
            throw new Error(data.error || 'Status ' + resp.status);
        }
        const {id} = await resp.json();
        const data = await pollGeminiRequest(`/api/candidate-skills/extract/poll/${id}`);
        if (data.status === 'FAILED' || data.error) throw new Error(data.error || 'Extraction failed');

        status.textContent = 'Extracted ' + (data.extracted ?? 0) + ', added ' + (data.added ?? 0) + ' new';
        setTimeout(() => { status.textContent = ''; }, 4000);
        await refreshSkillsTable();
        await loadSkillGap();
    } catch (err) {
        status.textContent = '';
        alert('Failed to import skills: ' + err.message);
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
});

document.getElementById('clearSkillsBtn').addEventListener('click', async () => {
    if (!confirm('Очистить всю таблицу skills?')) return;
    try {
        const resp = await apiFetch('/api/candidate-skills', {method: 'DELETE'});
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await refreshSkillsTable();
        await loadSkillGap();
    } catch (err) {
        alert('Failed to clear skills: ' + err.message);
    }
});

refreshSkillsTable();

// --- Skill autocomplete in the Master CV textarea, triggered by '**' ---
//
// The skills list is fetched once at page load (loadAllSkills) rather than on every keystroke —
// filtering afterward is purely client-side against that cached list. The trigger is '**' (not a
// single character) and selection wraps the skill in closing '**' too, because skill names in the
// bank can contain spaces — a single delimiter couldn't mark where the skill name ends.

let allSkills = [];

async function loadAllSkills() {
    try {
        const resp = await apiFetch('/api/skills/all');
        if (!resp.ok) return;
        const data = await resp.json();
        allSkills = data.skills || [];
        updateMasterCvHighlight();
    } catch (err) {
        // Best-effort — autocomplete just stays empty if this fails.
    }
}

loadAllSkills();

let skillAcMatches = [];
let skillAcActiveIndex = -1;
let skillAcStart = -1; // index of the triggering '**' in the textarea value

/** Mirrors the textarea into an offscreen div to find the pixel position of a caret offset (no native API for this). */
function getCaretCoordinates(textarea, position) {
    const div = document.createElement('div');
    const style = getComputedStyle(textarea);
    const mirroredProps = [
        'boxSizing', 'width', 'borderTopWidth', 'borderRightWidth', 'borderBottomWidth', 'borderLeftWidth',
        'paddingTop', 'paddingRight', 'paddingBottom', 'paddingLeft', 'fontStyle', 'fontVariant', 'fontWeight',
        'fontSize', 'fontFamily', 'lineHeight', 'textAlign', 'textIndent', 'letterSpacing', 'wordSpacing', 'tabSize'
    ];
    div.style.position = 'absolute';
    div.style.visibility = 'hidden';
    div.style.whiteSpace = 'pre-wrap';
    div.style.wordWrap = 'break-word';
    mirroredProps.forEach(p => { div.style[p] = style[p]; });
    document.body.appendChild(div);
    div.textContent = textarea.value.substring(0, position);
    const span = document.createElement('span');
    span.textContent = textarea.value.substring(position) || '.';
    div.appendChild(span);
    const coords = {
        top: span.offsetTop + parseInt(style.borderTopWidth, 10) - textarea.scrollTop,
        left: span.offsetLeft + parseInt(style.borderLeftWidth, 10) - textarea.scrollLeft,
        height: parseInt(style.lineHeight, 10) || Math.round(parseInt(style.fontSize, 10) * 1.2)
    };
    document.body.removeChild(div);
    return coords;
}

function closeSkillAutocomplete() {
    document.getElementById('skillAutocompleteDropdown').classList.add('d-none');
    skillAcMatches = [];
    skillAcActiveIndex = -1;
    skillAcStart = -1;
}

function updateSkillAutocompleteActive() {
    document.getElementById('skillAutocompleteDropdown').querySelectorAll('[data-idx]').forEach(el => {
        const isActive = Number(el.dataset.idx) === skillAcActiveIndex;
        el.classList.toggle('active', isActive);
        if (isActive) {
            el.scrollIntoView({ block: 'nearest' });
        }
    });
}

function renderSkillAutocomplete(textarea, query) {
    const dd = document.getElementById('skillAutocompleteDropdown');
    const q = query.toLowerCase();
    skillAcMatches = allSkills.filter(s => s.toLowerCase().includes(q)).slice(0, 20);
    if (skillAcMatches.length === 0) {
        dd.classList.add('d-none');
        return;
    }
    skillAcActiveIndex = 0;
    dd.innerHTML = skillAcMatches.map((s, i) =>
        `<button type="button" class="list-group-item list-group-item-action py-1 px-2 small" data-idx="${i}">${escapeHtml(s)}</button>`
    ).join('');
    updateSkillAutocompleteActive();
    const coords = getCaretCoordinates(textarea, textarea.selectionStart);
    dd.style.left = (textarea.offsetLeft + coords.left) + 'px';
    dd.style.top = (textarea.offsetTop + coords.top + coords.height) + 'px';
    dd.classList.remove('d-none');
}

function selectSkillAutocomplete(idx) {
    const textarea = document.getElementById('profileText');
    const skill = skillAcMatches[idx];
    if (!skill || skillAcStart < 0) return;
    const value = textarea.value;
    const cursor = textarea.selectionStart;
    const before = value.slice(0, skillAcStart);
    const after = value.slice(cursor);
    const insertion = '**' + skill + '** ';
    textarea.value = before + insertion + after;
    updateMasterCvHighlight();
    const newCursor = before.length + insertion.length;
    textarea.setSelectionRange(newCursor, newCursor);
    textarea.focus();
    closeSkillAutocomplete();
}

/**
 * Finds the currently-open '**...' mention ending at the caret, if any. Occurrences of '**' toggle
 * open/closed like a pair of quotes: an odd count up to the caret means the last one is still
 * unclosed, and everything after it (spaces included — that's the point) is the live query. A
 * newline bails out, since a mention shouldn't span paragraph breaks.
 */
function findActiveSkillMention(text) {
    let count = 0;
    let lastIdx = -1;
    let searchFrom = 0;
    while (true) {
        const found = text.indexOf('**', searchFrom);
        if (found === -1) break;
        lastIdx = found;
        count++;
        searchFrom = found + 2;
    }
    if (count % 2 === 0) return null;
    const rest = text.slice(lastIdx + 2);
    if (rest.includes('\n')) return null;
    return {start: lastIdx, query: rest};
}

const profileTextEl = document.getElementById('profileText');

profileTextEl.addEventListener('input', () => {
    updateMasterCvHighlight();
    const cursor = profileTextEl.selectionStart;
    const uptoCursor = profileTextEl.value.slice(0, cursor);
    const mention = findActiveSkillMention(uptoCursor);
    if (!mention) {
        closeSkillAutocomplete();
        return;
    }
    skillAcStart = mention.start;
    renderSkillAutocomplete(profileTextEl, mention.query);
});

profileTextEl.addEventListener('keydown', (e) => {
    if (document.getElementById('skillAutocompleteDropdown').classList.contains('d-none') || skillAcMatches.length === 0) return;
    if (e.key === 'ArrowDown') {
        e.preventDefault();
        skillAcActiveIndex = (skillAcActiveIndex + 1) % skillAcMatches.length;
        updateSkillAutocompleteActive();
    } else if (e.key === 'ArrowUp') {
        e.preventDefault();
        skillAcActiveIndex = (skillAcActiveIndex - 1 + skillAcMatches.length) % skillAcMatches.length;
        updateSkillAutocompleteActive();
    } else if (e.key === 'Enter' || e.key === 'Tab') {
        e.preventDefault();
        selectSkillAutocomplete(skillAcActiveIndex);
    } else if (e.key === 'Escape') {
        closeSkillAutocomplete();
    }
});

// mousedown (not click) fires before the textarea would blur, so preventDefault here keeps focus/selection intact.
document.getElementById('skillAutocompleteDropdown').addEventListener('mousedown', (e) => {
    const btn = e.target.closest('[data-idx]');
    if (!btn) return;
    e.preventDefault();
    selectSkillAutocomplete(Number(btn.dataset.idx));
});

profileTextEl.addEventListener('blur', closeSkillAutocomplete);

// --- Knowledge Bank ---

// ids of rows checked in the Knowledge Bank table, kept across re-renders so a refresh mid-selection
// (e.g. after an edit) doesn't silently clobber what the user had picked for a bulk action.
const kbSelectedIds = new Set();

function updateKbBulkActionsBar() {
    const combineBtn = document.getElementById('kbCombineBtn');
    const countEl = document.getElementById('kbSelectedCount');
    const n = kbSelectedIds.size;
    combineBtn.disabled = n < 2;
    countEl.textContent = n > 0 ? `Выбрано: ${n}` : '';
    const selectAll = document.getElementById('kbSelectAll');
    const rowCheckboxes = document.querySelectorAll('#kbTableBody .kb-row-checkbox:not(:disabled)');
    selectAll.checked = rowCheckboxes.length > 0 && n === rowCheckboxes.length;
    selectAll.indeterminate = n > 0 && n < rowCheckboxes.length;
}

document.getElementById('kbSelectAll').addEventListener('change', (ev) => {
    const checked = ev.target.checked;
    document.querySelectorAll('#kbTableBody .kb-row-checkbox:not(:disabled)').forEach(cb => {
        cb.checked = checked;
        if (checked) kbSelectedIds.add(cb.dataset.id); else kbSelectedIds.delete(cb.dataset.id);
    });
    updateKbBulkActionsBar();
});

// Entries from the last successful load, kept around so the Combine dialog can look up the skill of
// whichever row was checked first (its default for the resulting-skill input) without a re-fetch.
let lastKbEntries = [];

async function loadKnowledgeBank() {
    const tbody = document.getElementById('kbTableBody');
    try {
        const resp = await apiFetch('/api/knowledge-bank');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const entries = await resp.json();
        // Stable sort: deprecated rows sink to the bottom, everything else keeps its original order.
        entries.sort((a, b) => (a.status === 'DEPRECATED' ? 1 : 0) - (b.status === 'DEPRECATED' ? 1 : 0));
        lastKbEntries = entries;
        kbSelectedIds.clear();
        if (entries.length === 0) {
            tbody.innerHTML = '<tr><td colspan="7" class="text-muted small">Пусто.</td></tr>';
            updateKbBulkActionsBar();
            return;
        }
        tbody.innerHTML = entries.map(e => {
            // Only entries that currently count as a usable fact (CONFIRMED, or legacy null status) can
            // be selected for Combine — a DRAFT/SKIPPED/already-DEPRECATED row has nothing to merge.
            const combinable = !e.status || e.status === 'CONFIRMED';
            const pillClass = e.status === 'DEPRECATED' ? 'bg-danger-subtle text-danger-emphasis'
                : (!e.status || e.status === 'CONFIRMED') ? 'bg-success-subtle text-success-emphasis'
                : 'bg-secondary-subtle text-secondary-emphasis';
            return `
            <tr>
                <td><input type="checkbox" class="kb-row-checkbox" data-id="${e.id}" ${combinable ? '' : 'disabled'}></td>
                <td class="small">${escapeHtml(e.project || '')}</td>
                <td class="small"><span class="badge rounded-pill kb-skill-pill ${pillClass}" role="button"
                    data-id="${e.id}" data-skill="${escapeAttr(e.skill || '')}">${escapeHtml(e.skill || '')}</span></td>
                <td class="small text-truncate" style="max-width: 320px;">${escapeHtml(e.description || '')}</td>
                <td class="small text-truncate" style="max-width: 320px;">${escapeHtml(e.aiAssistantResult || '')}</td>
                <td class="small text-muted">${escapeHtml(e.source || '')}${e.status === 'DRAFT'
                    ? ' <span class="badge bg-warning text-dark">pending</span>' : ''}${e.status === 'GAP'
                    ? ' <span class="badge bg-info text-dark">gap</span>' : ''}${e.status === 'IN_PROGRESS'
                    ? ' <span class="badge bg-orange text-dark" style="background-color:#fd7e14!important">не завершено</span>' : ''}${e.status === 'SKIPPED'
                    ? ' <span class="badge bg-secondary">skipped</span>' : ''}${e.status === 'DEPRECATED'
                    ? ' <span class="badge bg-secondary">deprecated</span>' : ''}</td>
                <td class="text-end text-nowrap">
                    ${e.status === 'DEPRECATED'
                        ? `<button class="btn btn-sm btn-outline-warning kb-revert-btn" data-id="${e.id}" title="Вернуть в CONFIRMED"><i class="bi bi-arrow-counterclockwise"></i></button>`
                        : ''}
                    <button class="btn btn-sm btn-outline-danger kb-delete-btn" data-id="${e.id}" title="Удалить"><i class="bi bi-trash"></i></button>
                </td>
            </tr>`;
        }).join('');
        tbody.querySelectorAll('.kb-row-checkbox').forEach(cb => cb.addEventListener('change', () => {
            if (cb.checked) kbSelectedIds.add(cb.dataset.id); else kbSelectedIds.delete(cb.dataset.id);
            updateKbBulkActionsBar();
        }));
        updateKbBulkActionsBar();
        tbody.querySelectorAll('.kb-revert-btn').forEach(btn => btn.addEventListener('click', async () => {
            btn.disabled = true;
            try {
                const resp = await revertKnowledgeBankEntry(btn.dataset.id);
                if (!resp.ok) throw new Error('Status ' + resp.status);
                await loadKnowledgeBank();
            } catch (err) {
                alert('Failed to revert entry: ' + err.message);
                btn.disabled = false;
            }
        }));
        tbody.querySelectorAll('.kb-delete-btn').forEach(btn => btn.addEventListener('click', async () => {
            if (!confirm('Удалить эту запись из банка знаний?')) return;
            try {
                const resp = await apiFetch('/api/knowledge-bank/' + encodeURIComponent(btn.dataset.id), {method: 'DELETE'});
                if (!resp.ok) throw new Error('Status ' + resp.status);
                await loadKnowledgeBank();
            } catch (err) {
                alert('Failed to delete entry: ' + err.message);
            }
        }));
        tbody.querySelectorAll('.kb-skill-pill').forEach(pill => pill.addEventListener('click', async () => {
            const newSkill = await openRenameSkillDialog(pill.dataset.skill);
            if (newSkill === null || newSkill === pill.dataset.skill) return;
            try {
                const resp = await renameKnowledgeBankSkill(pill.dataset.id, newSkill);
                if (!resp.ok) {
                    const body = await resp.json().catch(() => ({}));
                    throw new Error(body.error || 'Status ' + resp.status);
                }
                await loadKnowledgeBank();
            } catch (err) {
                alert('Failed to rename skill: ' + err.message);
            }
        }));
    } catch (err) {
        tbody.innerHTML = '<tr><td colspan="7" class="text-danger small">Failed to load: ' + escapeHtml(err.message) + '</td></tr>';
    }
}

// Prompts for a new name for one entry's skill (opened by clicking its pill in the Knowledge Bank
// table). Resolves with the trimmed name on "Сохранить", or null on "Отмена"/dismiss.
function openRenameSkillDialog(currentSkill) {
    return new Promise(resolve => {
        document.getElementById('kbRenameSkillModal')?.remove();
        const el = document.createElement('div');
        el.className = 'modal fade';
        el.id = 'kbRenameSkillModal';
        el.setAttribute('tabindex', '-1');
        el.innerHTML = `
            <div class="modal-dialog">
                <div class="modal-content">
                    <div class="modal-header">
                        <h5 class="modal-title">Переименовать скилл</h5>
                        <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                    </div>
                    <div class="modal-body">
                        <label class="form-label small" for="kbRenameSkillInput">Название скилла (без пробелов)</label>
                        <input type="text" class="form-control form-control-sm" id="kbRenameSkillInput">
                        <div id="kbRenameSkillError"></div>
                    </div>
                    <div class="modal-footer">
                        <button type="button" class="btn btn-secondary" data-bs-dismiss="modal">Отмена</button>
                        <button type="button" class="btn btn-primary" id="kbRenameSkillConfirmBtn">Сохранить</button>
                    </div>
                </div>
            </div>`;
        document.body.appendChild(el);

        const modal = new bootstrap.Modal(el);
        const input = el.querySelector('#kbRenameSkillInput');
        const errBox = el.querySelector('#kbRenameSkillError');
        input.value = currentSkill || '';

        let resolved = false;
        el.querySelector('#kbRenameSkillConfirmBtn').addEventListener('click', () => {
            const value = input.value.trim();
            if (!value || /\s/.test(value)) {
                errBox.innerHTML = '<div class="alert alert-danger py-2 small mb-0 mt-2">Название скилла обязательно и не должно содержать пробелов.</div>';
                return;
            }
            resolved = true;
            modal.hide();
            resolve(value);
        });
        el.addEventListener('shown.bs.modal', () => { input.focus(); input.select(); });
        el.addEventListener('hidden.bs.modal', () => {
            el.remove();
            if (!resolved) resolve(null);
        });
        modal.show();
    });
}

// Single-window Combine dialog: the candidate types the resulting skill name and, on "Подтвердить",
// the same window switches to showing a spinner over the (disabled) text area while `generate(skill)`
// runs — then fills the text area with the result for review/editing. A second "Подтвердить" saves.
// Resolves with {skill, mergedText} on final confirm, or null on "Отмена"/dismiss at any point.
function openCombineDialog(defaultSkill, generate) {
    return new Promise(resolve => {
        document.getElementById('kbCombineModal')?.remove();
        const el = document.createElement('div');
        el.className = 'modal fade';
        el.id = 'kbCombineModal';
        el.setAttribute('tabindex', '-1');
        el.innerHTML = `
            <div class="modal-dialog modal-lg">
                <div class="modal-content">
                    <div class="modal-header">
                        <h5 class="modal-title">Объединение скиллов</h5>
                        <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                    </div>
                    <div class="modal-body">
                        <label class="form-label small" for="kbCombineSkillInput">Название скилла (без пробелов)</label>
                        <input type="text" class="form-control form-control-sm mb-3" id="kbCombineSkillInput">
                        <label class="form-label small" for="kbCombineTextInput">Результирующий текст</label>
                        <div class="position-relative">
                            <textarea class="form-control form-control-sm" id="kbCombineTextInput" rows="10" disabled></textarea>
                            <div id="kbCombineTextSpinner" class="position-absolute top-50 start-50 translate-middle d-none">
                                <span class="spinner-border spinner-border-sm"></span>
                            </div>
                        </div>
                        <div id="kbCombineError"></div>
                    </div>
                    <div class="modal-footer">
                        <button type="button" class="btn btn-secondary" data-bs-dismiss="modal">Отмена</button>
                        <button type="button" class="btn btn-primary" id="kbCombineConfirmBtn">Подтвердить</button>
                    </div>
                </div>
            </div>`;
        document.body.appendChild(el);

        const modal = new bootstrap.Modal(el);
        const skillInput = el.querySelector('#kbCombineSkillInput');
        const textInput = el.querySelector('#kbCombineTextInput');
        const textSpinner = el.querySelector('#kbCombineTextSpinner');
        const errBox = el.querySelector('#kbCombineError');
        const confirmBtn = el.querySelector('#kbCombineConfirmBtn');
        skillInput.value = defaultSkill || '';

        let resolved = false;
        let generated = false;

        confirmBtn.addEventListener('click', async () => {
            if (!generated) {
                const skill = skillInput.value.trim();
                if (!skill || /\s/.test(skill)) {
                    errBox.innerHTML = '<div class="alert alert-danger py-2 small mb-0 mt-2">Название скилла обязательно и не должно содержать пробелов.</div>';
                    return;
                }
                errBox.innerHTML = '';
                skillInput.disabled = true;
                confirmBtn.disabled = true;
                textSpinner.classList.remove('d-none');
                try {
                    const mergedText = await generate(skill);
                    textInput.value = mergedText || '';
                    textInput.disabled = false;
                    generated = true;
                } catch (err) {
                    errBox.innerHTML = `<div class="alert alert-danger py-2 small mb-0 mt-2">${err.message}</div>`;
                    skillInput.disabled = false;
                } finally {
                    textSpinner.classList.add('d-none');
                    confirmBtn.disabled = false;
                }
                return;
            }
            const text = textInput.value.trim();
            if (!text) {
                errBox.innerHTML = '<div class="alert alert-danger py-2 small mb-0 mt-2">Текст не может быть пустым.</div>';
                return;
            }
            resolved = true;
            modal.hide();
            resolve({skill: skillInput.value.trim(), mergedText: text});
        });
        el.addEventListener('shown.bs.modal', () => { skillInput.focus(); skillInput.select(); });
        el.addEventListener('hidden.bs.modal', () => {
            el.remove();
            if (!resolved) resolve(null);
        });
        modal.show();
    });
}

document.getElementById('kbCombineBtn').addEventListener('click', async () => {
    const ids = Array.from(kbSelectedIds);
    if (ids.length < 2) return;
    const firstEntry = lastKbEntries.find(e => String(e.id) === ids[0]);
    const status = document.getElementById('kbCombineStatus');
    status.classList.add('d-none');

    const result = await openCombineDialog(firstEntry ? firstEntry.skill : '', async (skill) => {
        const enqueued = await previewCombineKnowledgeBankEntries(ids, skill);
        if (enqueued.error || !enqueued.id) throw new Error(enqueued.error || 'Failed to start combine');
        const preview = await pollGeminiRequest(`/api/knowledge-bank/combine/poll/${encodeURIComponent(enqueued.id)}`,
            {intervalMs: 2000});
        if (preview.status !== 'DONE') throw new Error(preview.error || 'Combine failed');
        return preview.mergedText;
    });
    if (result === null) return;

    const btn = document.getElementById('kbCombineBtn');
    const spinner = document.getElementById('kbCombineSpinner');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    try {
        const confirmed = await confirmCombineKnowledgeBankEntries(ids, result.skill, result.mergedText);
        if (confirmed.error) throw new Error(confirmed.error);
        status.className = 'small ms-2 text-success';
        status.textContent = 'Объединено';
        status.classList.remove('d-none');
        setTimeout(() => status.classList.add('d-none'), 2000);
        await loadKnowledgeBank();
    } catch (err) {
        status.className = 'small ms-2 text-danger';
        status.textContent = 'Failed to combine: ' + err.message;
        status.classList.remove('d-none');
    } finally {
        spinner.classList.add('d-none');
        updateKbBulkActionsBar();
    }
});

loadKnowledgeBank();

// --- Fields mapping ---
//
// Two tables: sites the extension has learned mappings for (left), and that site's field
// mappings (right) — field name is editable inline (saved on blur), xpath is read-only (it's an
// identity, not a label), rows are only added via the extension's "Pick field on page". A mapping
// whose dataKey is "markup.<id>" is backed by a candidate-authored Markup snippet (see
// ExtensionDataService#addMarkupBlocks) — its Text and Macro cells are editable and edits save to
// that Markup (Macro picks a markup-macros/*.groovy script — see MarkupMacroService — that
// transforms Text on every resolve instead of returning it verbatim); deleting such a row deletes
// the Markup too, since nothing else can reference it by dataKey.

const MARKUP_DATA_KEY_PREFIX = 'markup.';

let fmSelectedDomain = null;

function markupIdForSelector(sel) {
    if (!sel.dataKey || !sel.dataKey.startsWith(MARKUP_DATA_KEY_PREFIX)) return null;
    return sel.dataKey.slice(MARKUP_DATA_KEY_PREFIX.length);
}

async function loadFmSites() {
    const tbody = document.getElementById('fmSitesTableBody');
    try {
        const sites = await getExtensionSites();
        if (sites.length === 0) {
            tbody.innerHTML = '<tr><td class="text-muted small">No sites yet — use the Chrome extension to pick a field.</td></tr>';
            return;
        }
        tbody.innerHTML = sites.map(s =>
            `<tr class="fm-site-row" role="button" data-domain="${escapeAttr(s.domain)}">
                <td class="small${s.domain === fmSelectedDomain ? ' fw-bold' : ''}">${escapeHtml(s.domain)}</td>
            </tr>`
        ).join('');
        tbody.querySelectorAll('.fm-site-row').forEach(row => row.addEventListener('click', () => {
            fmSelectedDomain = row.dataset.domain;
            document.getElementById('fmSelectedSite').textContent = fmSelectedDomain;
            loadFmSites();
            loadFmSelectors(fmSelectedDomain);
        }));
    } catch (err) {
        tbody.innerHTML = '<tr><td class="text-danger small">Failed to load: ' + escapeHtml(err.message) + '</td></tr>';
    }
}

async function loadFmSelectors(domain) {
    const tbody = document.getElementById('fmSelectorsTableBody');
    tbody.innerHTML = '<tr><td colspan="5" class="text-muted small">Loading...</td></tr>';
    try {
        const [selectors, markups, macroNames] = await Promise.all([getExtensionSelectors(domain), getMarkups(), getMarkupMacros()]);
        if (selectors.length === 0) {
            tbody.innerHTML = '<tr><td colspan="5" class="text-muted small">No mappings for this site yet.</td></tr>';
            return;
        }
        const markupById = new Map(markups.map(m => [String(m.id), m]));
        const macroOptionsHtml = ['<option value="">—</option>']
            .concat(macroNames.map(name => `<option value="${escapeAttr(name)}">${escapeHtml(name)}</option>`))
            .join('');
        tbody.innerHTML = selectors.map(sel => {
            const markupId = markupIdForSelector(sel);
            const markup = markupId !== null ? (markupById.get(markupId) || {}) : null;
            const textCell = markup
                ? `<input type="text" class="form-control form-control-sm fm-text-input" data-id="${escapeAttr(markupId)}" value="${escapeAttr(markup.text || '')}">`
                : '<span class="text-muted small">—</span>';
            const macroCell = markup
                ? `<select class="form-select form-select-sm fm-macro-select" data-id="${escapeAttr(markupId)}">${macroOptionsHtml}</select>`
                : '<span class="text-muted small">—</span>';
            return `
            <tr>
                <td><input type="text" class="form-control form-control-sm fm-label-input" data-id="${sel.id}" value="${escapeAttr(sel.label || sel.dataKey || '')}"></td>
                <td class="small text-truncate" style="max-width: 220px;" title="${escapeAttr(sel.xpath)}">${escapeHtml(sel.xpath)}</td>
                <td>${textCell}</td>
                <td>${macroCell}</td>
                <td class="text-end"><button class="btn btn-sm btn-outline-danger fm-delete-btn" data-id="${sel.id}" data-markup-id="${markupId !== null ? escapeAttr(markupId) : ''}" title="Удалить"><i class="bi bi-trash"></i></button></td>
            </tr>`;
        }).join('');
        tbody.querySelectorAll('.fm-macro-select').forEach(select => {
            const markup = markupById.get(select.dataset.id) || {};
            select.value = markup.macro || '';
        });
        tbody.querySelectorAll('.fm-label-input').forEach(input => {
            const original = input.value;
            input.addEventListener('blur', async () => {
                if (input.value.trim() === original || !input.value.trim()) return;
                try {
                    const resp = await renameExtensionSelector(input.dataset.id, input.value.trim());
                    if (!resp.ok) throw new Error('Status ' + resp.status);
                } catch (err) {
                    alert('Failed to rename mapping: ' + err.message);
                }
            });
        });
        const macroSelectFor = id => tbody.querySelector(`.fm-macro-select[data-id="${CSS.escape(id)}"]`);
        const textInputFor = id => tbody.querySelector(`.fm-text-input[data-id="${CSS.escape(id)}"]`);
        tbody.querySelectorAll('.fm-text-input').forEach(input => {
            const original = input.value;
            input.addEventListener('blur', async () => {
                if (input.value.trim() === original || !input.value.trim()) return;
                try {
                    const macro = macroSelectFor(input.dataset.id)?.value || '';
                    const resp = await updateMarkup(input.dataset.id, input.value.trim(), macro);
                    if (!resp.ok) throw new Error('Status ' + resp.status);
                } catch (err) {
                    alert('Failed to save text: ' + err.message);
                }
            });
        });
        tbody.querySelectorAll('.fm-macro-select').forEach(select => {
            select.addEventListener('change', async () => {
                try {
                    const text = textInputFor(select.dataset.id)?.value.trim() || '';
                    if (!text) return;
                    const resp = await updateMarkup(select.dataset.id, text, select.value);
                    if (!resp.ok) throw new Error('Status ' + resp.status);
                } catch (err) {
                    alert('Failed to save macro: ' + err.message);
                }
            });
        });
        tbody.querySelectorAll('.fm-delete-btn').forEach(btn => btn.addEventListener('click', async () => {
            if (!confirm('Удалить этот mapping?')) return;
            try {
                const resp = await deleteExtensionSelector(btn.dataset.id);
                if (!resp.ok) throw new Error('Status ' + resp.status);
                if (btn.dataset.markupId) await deleteMarkup(btn.dataset.markupId);
                await loadFmSelectors(domain);
            } catch (err) {
                alert('Failed to delete mapping: ' + err.message);
            }
        }));
    } catch (err) {
        tbody.innerHTML = '<tr><td colspan="5" class="text-danger small">Failed to load: ' + escapeHtml(err.message) + '</td></tr>';
    }
}

loadFmSites();

// --- LinkedIn Agent tab: live status (SSE) + recent activity history ---

const LINKEDIN_STAGE_LABELS = {
    started: 'Drafting…',
    drafted: 'Draft ready',
    'needs-input': 'Needs your input',
    sent: 'Sent',
    error: 'Error',
};
const LINKEDIN_STAGE_DOT_CLASS = {
    started: 'bg-warning',
    drafted: 'bg-success',
    'needs-input': 'bg-info',
    sent: 'bg-success',
    error: 'bg-danger',
};

function renderLinkedinAgentStatus(event) {
    const dot = document.getElementById('linkedinAgentStatusDot');
    const text = document.getElementById('linkedinAgentStatusText');
    const meta = document.getElementById('linkedinAgentStatusMeta');
    const detail = document.getElementById('linkedinAgentStatusDetail');
    dot.className = 'rounded-circle d-inline-block ' + (LINKEDIN_STAGE_DOT_CLASS[event.stage] || 'bg-secondary');
    text.textContent = LINKEDIN_STAGE_LABELS[event.stage] || event.stage;
    meta.textContent = event.contactName ? ('— ' + event.contactName) : '';
    detail.textContent = event.detail || '';
}

let linkedinSelectedThreadId = null;
let linkedinComposerSelectedFile = null; // {name, contentType, dataBase64} — set by pickLinkedinComposerFile, cleared on send/remove/contact switch

async function loadLinkedinAutoSendDelay() {
    const input = document.getElementById('linkedinAutoSendDelayInput');
    const status = document.getElementById('linkedinAutoSendDelayStatus');
    try {
        const settings = await getLinkedinAutoSendSettings();
        input.value = settings.managedAutoSendDelaySeconds ?? 60;
    } catch (e) {
        status.textContent = 'Failed to load: ' + e.message;
        status.className = 'small ms-2 text-danger';
    }
}

function initLinkedinAutoSendDelay() {
    document.getElementById('linkedinAutoSendDelaySaveBtn').addEventListener('click', async () => {
        const input = document.getElementById('linkedinAutoSendDelayInput');
        const status = document.getElementById('linkedinAutoSendDelayStatus');
        const seconds = parseInt(input.value, 10);
        if (!Number.isInteger(seconds) || seconds < 1) {
            status.textContent = 'Enter a whole number of seconds (1 or more)';
            status.className = 'small ms-2 text-danger';
            return;
        }
        try {
            const resp = await saveLinkedinManagedAutoSendDelay(seconds);
            if (!resp.ok) throw new Error('status ' + resp.status);
            status.textContent = 'Saved';
            status.className = 'small ms-2 text-success';
        } catch (e) {
            status.textContent = 'Save failed: ' + e.message;
            status.className = 'small ms-2 text-danger';
        }
    });
    loadLinkedinAutoSendDelay();
}

async function loadLinkedinContacts() {
    const list = document.getElementById('linkedinContactsList');
    try {
        const contacts = await getLinkedinManagedContacts();
        if (contacts.length === 0) {
            list.innerHTML = '<div class="p-3 text-muted small">No managed contacts yet.</div>';
            return;
        }
        list.innerHTML = contacts.map(c => {
            const active = c.threadId === linkedinSelectedThreadId;
            const when = (c.lastMessageAt || c.createdAt || '').replace('T', ' ').slice(0, 16);
            return `<div class="list-group-item la-contact-item${active ? ' active' : ''}" data-thread-id="${escapeAttr(c.threadId)}">
                <div class="d-flex justify-content-between align-items-start">
                    <div class="flex-grow-1 min-w-0 la-contact-select" data-thread-id="${escapeAttr(c.threadId)}">
                        <div class="fw-semibold text-truncate">${escapeHtml(c.contactName || c.threadId)}</div>
                        <div class="small ${active ? '' : 'text-muted'}">${escapeHtml(when)}${c.inService ? ' • online' : ''}</div>
                    </div>
                    <div class="d-flex align-items-start ms-2">
                        ${contactSummaryWidgetHtml(c)}
                        <button type="button" class="btn btn-sm btn-link text-danger la-contact-delete p-0" data-thread-id="${escapeAttr(c.threadId)}" title="Delete contact and chat history">
                            <i class="bi bi-trash"></i>
                        </button>
                    </div>
                </div>
                <div class="la-contact-summary-panel small mt-2" data-thread-id="${escapeAttr(c.threadId)}" style="display:none;"></div>
            </div>`;
        }).join('');
        list.querySelectorAll('.la-contact-select').forEach(el => {
            el.addEventListener('click', () => selectLinkedinContact(el.dataset.threadId));
        });
        list.querySelectorAll('.la-contact-delete').forEach(btn => {
            btn.addEventListener('click', (e) => {
                e.stopPropagation();
                deleteLinkedinContact(btn.dataset.threadId);
            });
        });
        list.querySelectorAll('.la-contact-summarize').forEach(btn => {
            btn.addEventListener('click', (e) => {
                e.stopPropagation();
                startContactSummarize(btn.dataset.threadId);
            });
        });
        list.querySelectorAll('.la-contact-summary-ready').forEach(btn => {
            btn.addEventListener('click', (e) => {
                e.stopPropagation();
                const panel = list.querySelector('.la-contact-summary-panel[data-thread-id="' + CSS.escape(btn.dataset.threadId) + '"]');
                toggleContactSummaryPanel(btn.dataset.threadId, panel);
            });
        });
        // Resubscribes any summarize widget left in the "waiting…" state — the initial server-rendered
        // list carries summaryQueued from LinkedinContactSummaryService#queuedThreadIds, see contactSummaryWidgetHtml.
        contacts.filter(c => c.summaryQueued).forEach(c => pollContactSummary(c.threadId));
    } catch (err) {
        list.innerHTML = '<div class="p-3 text-danger small">Failed to load: ' + escapeHtml(err.message) + '</div>';
    }
}

async function selectLinkedinContact(threadId) {
    linkedinSelectedThreadId = threadId;
    document.querySelectorAll('#linkedinContactsList .la-contact-item').forEach(el => {
        el.classList.toggle('active', el.dataset.threadId === threadId);
    });
    const header = document.getElementById('linkedinChatHeader');
    const messages = document.getElementById('linkedinChatMessages');
    header.textContent = threadId;
    messages.innerHTML = '<div class="text-muted small">Loading...</div>';
    linkedinTagsOpenPanel = null;
    resetLinkedinComposer();
    document.getElementById('linkedinChatComposer').classList.remove('d-none');
    try {
        const history = await getLinkedinChatHistory(threadId);
        if (history.length === 0) {
            messages.innerHTML = '<div class="text-muted small">No messages yet.</div>';
            return;
        }
        messages.innerHTML = history.map((m, idx) => {
            const mine = m.sender === 'me';
            // status (LinkedinMessageStatus: DRAFT/SEND) only means anything for the candidate's own
            // messages — "them" rows only ever land here already-sent, via a scrape. A still-DRAFT row
            // the candidate has cancelled (readyDraftId's LinkedinReadyDraft#cancelled) reads as its own
            // "cancelled" pill state rather than "draft", since it's never going to promote to "sent".
            const draft = mine && m.status === 'DRAFT';
            const statusPill = mine && m.status
                ? `<span class="la-msg-status-pill la-msg-status-${draft && m.cancelled ? 'cancelled' : m.status.toLowerCase()}">${draft ? (m.cancelled ? 'cancelled' : 'draft') : 'sent'}</span>`
                : '';
            // Only a still-DRAFT row with a backing LinkedinReadyDraft can be cancelled — a SEND row
            // already went out, cancelling it after the fact would be a no-op lie (see setCancelled).
            const cancelToggle = draft && m.readyDraftId
                ? `<button type="button" class="la-msg-cancel-toggle" data-ready-draft-id="${m.readyDraftId}" data-cancelled="${m.cancelled ? '1' : '0'}" title="${m.cancelled ? 'Un-cancel — allow this draft to be sent' : 'Cancel — the extension will never send this draft'}">${m.cancelled ? 'Uncancel' : 'Cancel'}</button>`
                : '';
            // Classification is thread-scoped, not per-message (see LinkedinContactClassification), but the
            // affordance to add/edit it lives on each of the persona's own posts rather than on the persona/
            // contact row — any of "their" bubbles opens the same underlying thread-level tag panel.
            const tagToggle = !mine
                ? `<button type="button" class="la-msg-tag-toggle" data-msg-idx="${idx}" title="Add/edit classification tags"><i class="bi bi-tag"></i></button>`
                : '';
            // Files the extension downloaded off this message (chrome-extension/content.js#downloadLinkedInAttachment) and
            // uploaded to LinkedinChatAttachment — each one links straight at the download endpoint, no JS fetch needed.
            const attachmentsHtml = (m.attachments || []).map(a => `
                <a class="la-msg-attachment" href="/api/extension/linkedin-chat/attachment/${a.id}/download" download="${escapeHtml(a.fileName)}">
                    <i class="bi bi-paperclip"></i> ${escapeHtml(a.fileName)}${a.fileSize ? ` <span class="text-muted small">(${formatAttachmentSize(a.fileSize)})</span>` : ''}
                </a>`).join('');
            return `<div class="la-msg-row${mine ? ' la-msg-row-me' : ''}">
                <div class="la-msg-bubble ${mine ? 'la-msg-me' : 'la-msg-them'}">${escapeHtml(m.text || '')}${statusPill}${attachmentsHtml}</div>
                ${cancelToggle}${tagToggle}
            </div>
            ${!mine ? `<div class="la-msg-tags-panel small mb-2" data-msg-idx="${idx}" style="display:none;"></div>` : ''}`;
        }).join('');
        messages.scrollTop = messages.scrollHeight;
        messages.querySelectorAll('.la-msg-cancel-toggle').forEach(btn => {
            btn.addEventListener('click', () => toggleLinkedinDraftCancelled(btn.dataset.readyDraftId, btn.dataset.cancelled !== '1'));
        });
        messages.querySelectorAll('.la-msg-tag-toggle').forEach(btn => {
            btn.addEventListener('click', (e) => {
                e.stopPropagation();
                const panel = messages.querySelector('.la-msg-tags-panel[data-msg-idx="' + btn.dataset.msgIdx + '"]');
                toggleContactTagsPanel(threadId, panel);
            });
        });
    } catch (err) {
        messages.innerHTML = '<div class="text-danger small">Failed to load: ' + escapeHtml(err.message) + '</div>';
    }
}

/** Clears the composer's text/file/status back to empty — called on every contact switch so a file picked for one thread never accidentally gets sent into another. */
function resetLinkedinComposer() {
    linkedinComposerSelectedFile = null;
    const textInput = document.getElementById('linkedinComposerTextInput');
    if (textInput) textInput.value = '';
    const fileInput = document.getElementById('linkedinComposerFileInput');
    if (fileInput) fileInput.value = '';
    const status = document.getElementById('linkedinComposerStatus');
    if (status) { status.textContent = ''; status.className = 'small mt-1'; }
    renderLinkedinComposerAttachmentPreview();
}

function renderLinkedinComposerAttachmentPreview() {
    const preview = document.getElementById('linkedinComposerAttachmentPreview');
    if (!linkedinComposerSelectedFile) {
        preview.classList.add('d-none');
        preview.innerHTML = '';
        return;
    }
    preview.classList.remove('d-none');
    preview.innerHTML = `<i class="bi bi-paperclip"></i> <span class="text-truncate">${escapeHtml(linkedinComposerSelectedFile.name)}</span>
        <button type="button" class="la-composer-remove-attachment" title="Remove attachment">&times;</button>`;
    preview.querySelector('.la-composer-remove-attachment').addEventListener('click', () => {
        linkedinComposerSelectedFile = null;
        document.getElementById('linkedinComposerFileInput').value = '';
        renderLinkedinComposerAttachmentPreview();
    });
}

/** Max attachment size the backend/extension will accept — see LinkedinChatSendService.MAX_ATTACHMENT_BYTES. */
const LINKEDIN_COMPOSER_MAX_ATTACHMENT_BYTES = 15 * 1024 * 1024;

/** Reads the file picked from linkedinComposerFileInput into base64 and stages it for send — mirrors how the MCP chat_send_message tool's caller is expected to supply attachments, just sourced from a local file picker instead. */
function pickLinkedinComposerFile(file) {
    if (!file) return;
    if (file.size > LINKEDIN_COMPOSER_MAX_ATTACHMENT_BYTES) {
        const status = document.getElementById('linkedinComposerStatus');
        status.textContent = 'File exceeds the 15MB attachment limit.';
        status.className = 'small mt-1 text-danger';
        return;
    }
    const reader = new FileReader();
    reader.onloadend = () => {
        linkedinComposerSelectedFile = {
            name: file.name,
            contentType: file.type || 'application/octet-stream',
            dataBase64: String(reader.result).split(',')[1] || ''
        };
        renderLinkedinComposerAttachmentPreview();
    };
    reader.readAsDataURL(file);
}

/** Sends whatever text/attachment is currently staged in the composer via sendLinkedinChatMessage (the web-side counterpart to chat_send_message), then reloads the thread so the new message/attachment shows up immediately. */
async function sendFromLinkedinComposer() {
    if (!linkedinSelectedThreadId) return;
    const textInput = document.getElementById('linkedinComposerTextInput');
    const sendBtn = document.getElementById('linkedinComposerSendBtn');
    const status = document.getElementById('linkedinComposerStatus');
    const text = textInput.value.trim();
    const attachments = linkedinComposerSelectedFile ? [linkedinComposerSelectedFile] : [];
    if (!text && attachments.length === 0) return;
    sendBtn.disabled = true;
    status.textContent = 'Sending...';
    status.className = 'small mt-1 text-muted';
    try {
        const result = await sendLinkedinChatMessage(linkedinSelectedThreadId, text, attachments);
        if (result.sent) {
            resetLinkedinComposer();
            await selectLinkedinContact(linkedinSelectedThreadId);
        } else {
            status.textContent = 'Not sent: ' + (result.error || 'unknown error');
            status.className = 'small mt-1 text-danger';
        }
    } catch (err) {
        status.textContent = 'Failed: ' + err.message;
        status.className = 'small mt-1 text-danger';
    } finally {
        sendBtn.disabled = false;
    }
}

/** Wires the composer footer's controls once at page load — selectLinkedinContact only shows/resets the footer, it never re-attaches these listeners. */
function initLinkedinComposer() {
    const attachBtn = document.getElementById('linkedinComposerAttachBtn');
    const fileInput = document.getElementById('linkedinComposerFileInput');
    const sendBtn = document.getElementById('linkedinComposerSendBtn');
    const textInput = document.getElementById('linkedinComposerTextInput');
    if (!attachBtn || !fileInput || !sendBtn || !textInput) return;
    attachBtn.addEventListener('click', () => fileInput.click());
    fileInput.addEventListener('change', () => pickLinkedinComposerFile(fileInput.files[0]));
    sendBtn.addEventListener('click', sendFromLinkedinComposer);
    textInput.addEventListener('keydown', (e) => {
        if (e.key === 'Enter') sendFromLinkedinComposer();
    });
}

/** "Cancel"/"Uncancel" toggle on a still-DRAFT message bubble in the Recent-activity chat pane — see setLinkedinDraftCancelled. Reloads the thread on success so the pill/toggle reflect the new state. */
async function toggleLinkedinDraftCancelled(readyDraftId, cancelled) {
    try {
        const resp = await setLinkedinDraftCancelled(readyDraftId, cancelled);
        if (!resp.ok) throw new Error('Status ' + resp.status);
        if (linkedinSelectedThreadId) await selectLinkedinContact(linkedinSelectedThreadId);
    } catch (err) {
        alert('Failed to update: ' + err.message);
    }
}

async function deleteLinkedinContact(threadId) {
    if (!confirm('Delete this contact and its entire chat history? This cannot be undone.')) return;
    try {
        const resp = await deleteLinkedinManagedContact(threadId);
        if (!resp.ok) throw new Error('Status ' + resp.status);
        if (linkedinSelectedThreadId === threadId) {
            linkedinSelectedThreadId = null;
            document.getElementById('linkedinChatHeader').textContent = 'Select a contact';
            document.getElementById('linkedinChatMessages').innerHTML = '';
            resetLinkedinComposer();
            document.getElementById('linkedinChatComposer').classList.add('d-none');
        }
        await loadLinkedinContacts();
    } catch (err) {
        alert('Failed to delete contact: ' + err.message);
    }
}

let linkedinTagsOpenPanel = null;

/** Toggles the manually-curated key:value classification panel open/closed for one of the persona's message
 * bubbles. Classification is thread-scoped (see LinkedinContactClassification), so every one of "their"
 * bubbles edits the same underlying data — tracked by panel element (not threadId) since several bubbles
 * from the same thread can each carry their own toggle. */
async function toggleContactTagsPanel(threadId, panelEl) {
    if (linkedinTagsOpenPanel === panelEl) {
        linkedinTagsOpenPanel = null;
        panelEl.style.display = 'none';
        panelEl.innerHTML = '';
        return;
    }
    if (linkedinTagsOpenPanel) {
        linkedinTagsOpenPanel.style.display = 'none';
        linkedinTagsOpenPanel.innerHTML = '';
    }
    linkedinTagsOpenPanel = panelEl;
    panelEl.style.display = '';
    panelEl.innerHTML = '<div class="text-muted">Loading...</div>';
    await renderContactTagsPanel(threadId, panelEl);
}

async function renderContactTagsPanel(threadId, panelEl) {
    let entries = [];
    try {
        entries = await getLinkedinContactClassifications(threadId);
    } catch (err) {
        panelEl.innerHTML = '<div class="text-danger">Failed to load: ' + escapeHtml(err.message) + '</div>';
        return;
    }
    const tagsHtml = entries.map(e => `
        <span class="badge bg-secondary-subtle text-dark border me-1 mb-1 fw-normal">
            ${escapeHtml(e.key)}: ${escapeHtml(e.value || '')}
            <a href="#" class="la-tag-delete text-danger ms-1" data-key="${escapeAttr(e.key)}" title="Remove">&times;</a>
        </span>`).join('') || '<span class="text-muted">No tags yet.</span>';
    panelEl.innerHTML = `
        <div class="mb-1">${tagsHtml}</div>
        <div class="input-group input-group-sm">
            <input type="text" class="form-control la-tag-key" placeholder="key" style="max-width:90px;">
            <input type="text" class="form-control la-tag-value" placeholder="value">
            <button class="btn btn-outline-primary la-tag-save" type="button">Add</button>
        </div>`;
    panelEl.querySelectorAll('.la-tag-delete').forEach(a => {
        a.addEventListener('click', async (e) => {
            e.preventDefault();
            e.stopPropagation();
            await deleteLinkedinContactClassification(threadId, a.dataset.key);
            await renderContactTagsPanel(threadId, panelEl);
        });
    });
    panelEl.querySelector('.la-tag-save').addEventListener('click', async (e) => {
        e.stopPropagation();
        const keyInput = panelEl.querySelector('.la-tag-key');
        const valueInput = panelEl.querySelector('.la-tag-value');
        const key = keyInput.value.trim();
        if (!key) return;
        await saveLinkedinContactClassification(threadId, key, valueInput.value.trim());
        await renderContactTagsPanel(threadId, panelEl);
    });
}

// ---- Contact transcript summarize (async request-reply, mirrors fbgroups.js's post-summarize widget) ----

let linkedinSummaryOpenThreadId = null;

/** Renders the pill's summarize widget for its current state — a button that morphs from "Summarize" to a spinner to a highlighted "summary ready" toggle, mirroring fbgroups.js's summaryWidgetHtml. */
function contactSummaryWidgetHtml(c) {
    if (c.summaryText) {
        return `<button type="button" class="btn btn-sm btn-link la-contact-summary-ready text-success p-0 me-1" data-thread-id="${escapeAttr(c.threadId)}" title="View/edit summary">
            <i class="bi bi-file-text-fill"></i>
        </button>`;
    }
    if (c.summaryQueued) {
        return `<button type="button" class="btn btn-sm btn-link p-0 me-1" disabled title="Summarizing…">
            <span class="spinner-border spinner-border-sm"></span>
        </button>`;
    }
    const errCls = c.summaryError ? ' text-danger' : '';
    const title = escapeAttr(c.summaryError || 'Summarize conversation');
    const icon = c.summaryError ? '<i class="bi bi-exclamation-triangle"></i>' : '<i class="bi bi-stars"></i>';
    return `<button type="button" class="btn btn-sm btn-link la-contact-summarize${errCls} p-0 me-1" data-thread-id="${escapeAttr(c.threadId)}" title="${title}">${icon}</button>`;
}

/** Enqueues a summary for one contact, then reloads the pill list so its widget picks up the new "queued" state and starts polling. */
async function startContactSummarize(threadId) {
    try {
        await requestLinkedinContactSummary(threadId);
    } catch (err) {
        alert('Failed to start summarize: ' + err.message);
        return;
    }
    await loadLinkedinContacts();
}

/** Polls until the summarize job finishes (or fails), then reloads the pill list so the widget shows its final state. Uses the shared task-registry poller (api.js's pollUntilDone, via pollLinkedinContactSummary). */
async function pollContactSummary(threadId) {
    try {
        await pollLinkedinContactSummary(threadId);
    } catch (err) {
        console.error('[profile] linkedin contact summary poll failed', err);
    }
    await loadLinkedinContacts();
}

/** Toggles the editable summary panel open/closed for one contact's pill — same open/close idiom as toggleContactTagsPanel. */
async function toggleContactSummaryPanel(threadId, panelEl) {
    if (linkedinSummaryOpenThreadId === threadId) {
        linkedinSummaryOpenThreadId = null;
        panelEl.style.display = 'none';
        panelEl.innerHTML = '';
        return;
    }
    linkedinSummaryOpenThreadId = threadId;
    panelEl.style.display = '';
    panelEl.innerHTML = '<div class="text-muted">Loading...</div>';
    await renderContactSummaryPanel(threadId, panelEl);
}

async function renderContactSummaryPanel(threadId, panelEl) {
    let data;
    try {
        data = await getLinkedinContactSummaryStatus(threadId);
    } catch (err) {
        panelEl.innerHTML = '<div class="text-danger">Failed to load: ' + escapeHtml(err.message) + '</div>';
        return;
    }
    panelEl.innerHTML = `
        <textarea class="form-control form-control-sm la-summary-edit" rows="3">${escapeHtml(data.summary || '')}</textarea>
        <div class="mt-1 d-flex gap-1">
            <button class="btn btn-sm btn-outline-primary la-summary-save" type="button">Save</button>
            <button class="btn btn-sm btn-outline-secondary la-summary-regenerate" type="button">Regenerate</button>
            <button class="btn btn-sm btn-outline-danger la-summary-clear" type="button">Clear</button>
        </div>`;
    panelEl.querySelector('.la-summary-save').addEventListener('click', async (e) => {
        e.stopPropagation();
        const text = panelEl.querySelector('.la-summary-edit').value;
        await saveLinkedinContactSummary(threadId, text);
        linkedinSummaryOpenThreadId = null;
        await loadLinkedinContacts();
    });
    panelEl.querySelector('.la-summary-regenerate').addEventListener('click', async (e) => {
        e.stopPropagation();
        await requestLinkedinContactSummary(threadId);
        linkedinSummaryOpenThreadId = null;
        await loadLinkedinContacts();
    });
    panelEl.querySelector('.la-summary-clear').addEventListener('click', async (e) => {
        e.stopPropagation();
        await clearLinkedinContactSummary(threadId);
        linkedinSummaryOpenThreadId = null;
        await loadLinkedinContacts();
    });
}

function refreshLinkedinActivity(threadId) {
    loadLinkedinContacts();
    if (threadId && threadId === linkedinSelectedThreadId) {
        selectLinkedinContact(linkedinSelectedThreadId);
    }
}

function subscribeLinkedinAgentStream() {
    const source = new EventSource('/api/extension/linkedin-chat/agent-stream');
    source.addEventListener('agent-status', (e) => {
        let event = null;
        try {
            event = JSON.parse(e.data);
            renderLinkedinAgentStatus(event);
        } catch (err) {
            console.error('Failed to parse agent-status event', err);
        }
        refreshLinkedinActivity(event && event.threadId);
    });
    // Fired for a plain extension scrape (background.js checkManagedContinuation, sidepanel.js
    // Start-click) that appended new transcript rows without ever running the reply-generation agent —
    // "agent-status" alone would miss these, leaving the panel stale until the next agent run.
    source.addEventListener('history-updated', (e) => {
        let event = null;
        try {
            event = JSON.parse(e.data);
        } catch (err) {
            console.error('Failed to parse history-updated event', err);
        }
        refreshLinkedinActivity(event && event.threadId);
    });
    source.onerror = () => {
        // EventSource auto-reconnects; nothing to do here besides letting the status go stale.
    };
}

loadLinkedinContacts();
subscribeLinkedinAgentStream();
initLinkedinAutoSendDelay();
initLinkedinComposer();
