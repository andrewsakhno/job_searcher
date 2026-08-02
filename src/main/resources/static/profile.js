// Profile page functionality

import { apiFetch, upsertKnowledgeBankEntry, previewCombineKnowledgeBankEntries, confirmCombineKnowledgeBankEntries, revertKnowledgeBankEntry, renameKnowledgeBankSkill, pollGeminiRequest } from './api.js';
import { escapeAttr } from './utils.js';
import { openKnowledgeBankInterviewDialog } from './knowledge-bank-dialog.js';

function escapeHtml(str) {
    const div = document.createElement('div');
    div.textContent = str;
    return div.innerHTML;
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

async function loadSkillGap() {
    const tbody = document.getElementById('gapTableBody');
    try {
        const resp = await apiFetch('/api/skills/gap');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        const missing = data.missing || [];
        gapSkillPostings = {};
        if (missing.length === 0) {
            tbody.innerHTML = '<tr><td colspan="3" class="text-muted small">No gap — nice!</td></tr>';
            return;
        }
        tbody.innerHTML = missing.map(item => {
            gapSkillPostings[item.skill] = {title: item.jobTitle, description: item.jobDescription};
            const skillCell = item.jobTitle
                ? '<a href="#" class="gap-skill-link" data-skill="' + escapeAttr(item.skill)
                    + '" title="Show a posting that asks for this skill">' + escapeHtml(item.skill) + '</a>'
                : escapeHtml(item.skill);
            return '<tr><td>' + skillCell + '</td><td class="text-end">' + item.count + '</td>'
                + '<td><button type="button" class="btn btn-sm btn-outline-primary add-skill-btn" data-skill="'
                + escapeAttr(item.skill) + '"><i class="bi bi-chat-left-question"></i> Add skill</button></td></tr>';
        }).join('');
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

// Prompts for the resulting skill name before combining — prefilled with the skill of whichever row
// was checked first (kbSelectedIds is a Set, which preserves insertion/click order). Resolves with the
// trimmed skill string on "Подтвердить", or null on "Отмена"/dismiss (caller does nothing in that case).
function openCombineSkillDialog(defaultSkill) {
    return new Promise(resolve => {
        document.getElementById('kbCombineSkillModal')?.remove();
        const el = document.createElement('div');
        el.className = 'modal fade';
        el.id = 'kbCombineSkillModal';
        el.setAttribute('tabindex', '-1');
        el.innerHTML = `
            <div class="modal-dialog">
                <div class="modal-content">
                    <div class="modal-header">
                        <h5 class="modal-title">Результирующий скилл</h5>
                        <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                    </div>
                    <div class="modal-body">
                        <label class="form-label small" for="kbCombineSkillInput">Название скилла (без пробелов)</label>
                        <input type="text" class="form-control form-control-sm" id="kbCombineSkillInput">
                        <div id="kbCombineSkillError"></div>
                    </div>
                    <div class="modal-footer">
                        <button type="button" class="btn btn-secondary" data-bs-dismiss="modal">Отмена</button>
                        <button type="button" class="btn btn-primary" id="kbCombineSkillConfirmBtn">Подтвердить</button>
                    </div>
                </div>
            </div>`;
        document.body.appendChild(el);

        const modal = new bootstrap.Modal(el);
        const input = el.querySelector('#kbCombineSkillInput');
        const errBox = el.querySelector('#kbCombineSkillError');
        input.value = defaultSkill || '';

        let resolved = false;
        el.querySelector('#kbCombineSkillConfirmBtn').addEventListener('click', () => {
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

// Shows the LLM-merged text (from the preview poll) for review before it's actually saved — prefilled
// into an editable textarea so the candidate can tweak the wording. Resolves with the (possibly edited,
// trimmed) text on "Подтвердить", or null on "Отмена"/dismiss.
function openCombinePreviewDialog(mergedText) {
    return new Promise(resolve => {
        document.getElementById('kbCombinePreviewModal')?.remove();
        const el = document.createElement('div');
        el.className = 'modal fade';
        el.id = 'kbCombinePreviewModal';
        el.setAttribute('tabindex', '-1');
        el.innerHTML = `
            <div class="modal-dialog modal-lg">
                <div class="modal-content">
                    <div class="modal-header">
                        <h5 class="modal-title">Объединённый текст</h5>
                        <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                    </div>
                    <div class="modal-body">
                        <label class="form-label small" for="kbCombinePreviewInput">Проверьте и при необходимости отредактируйте перед сохранением</label>
                        <textarea class="form-control form-control-sm" id="kbCombinePreviewInput" rows="10"></textarea>
                        <div id="kbCombinePreviewError"></div>
                    </div>
                    <div class="modal-footer">
                        <button type="button" class="btn btn-secondary" data-bs-dismiss="modal">Отмена</button>
                        <button type="button" class="btn btn-primary" id="kbCombinePreviewConfirmBtn">Подтвердить</button>
                    </div>
                </div>
            </div>`;
        document.body.appendChild(el);

        const modal = new bootstrap.Modal(el);
        const input = el.querySelector('#kbCombinePreviewInput');
        const errBox = el.querySelector('#kbCombinePreviewError');
        input.value = mergedText || '';

        let resolved = false;
        el.querySelector('#kbCombinePreviewConfirmBtn').addEventListener('click', () => {
            const value = input.value.trim();
            if (!value) {
                errBox.innerHTML = '<div class="alert alert-danger py-2 small mb-0 mt-2">Текст не может быть пустым.</div>';
                return;
            }
            resolved = true;
            modal.hide();
            resolve(value);
        });
        el.addEventListener('shown.bs.modal', () => { input.focus(); });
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
    const newSkill = await openCombineSkillDialog(firstEntry ? firstEntry.skill : '');
    if (newSkill === null) return;
    const btn = document.getElementById('kbCombineBtn');
    const spinner = document.getElementById('kbCombineSpinner');
    const status = document.getElementById('kbCombineStatus');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    status.classList.add('d-none');
    try {
        const enqueued = await previewCombineKnowledgeBankEntries(ids, newSkill);
        if (enqueued.error || !enqueued.id) throw new Error(enqueued.error || 'Failed to start combine');
        const preview = await pollGeminiRequest(`/api/knowledge-bank/combine/poll/${encodeURIComponent(enqueued.id)}`,
            {intervalMs: 2000, timeoutMs: 5 * 60 * 1000});
        if (preview.status !== 'DONE') throw new Error(preview.error || 'Combine failed');

        spinner.classList.add('d-none');
        const mergedText = await openCombinePreviewDialog(preview.mergedText);
        if (mergedText === null) return;
        spinner.classList.remove('d-none');

        const confirmed = await confirmCombineKnowledgeBankEntries(ids, newSkill, mergedText);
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
