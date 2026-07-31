// Profile page functionality

import { apiFetch, getCandidateProjects, upsertKnowledgeBankEntry, combineKnowledgeBankEntries, revertKnowledgeBankEntry, pollGeminiRequest } from './api.js';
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

async function loadProfile() {
    const resp = await apiFetch('/api/profile');
    const data = await resp.json();
    document.getElementById('profileText').value = data.profileText || '';
}

async function loadSkillGap() {
    const tbody = document.getElementById('gapTableBody');
    try {
        const resp = await apiFetch('/api/skills/gap');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        const missing = data.missing || [];
        if (missing.length === 0) {
            tbody.innerHTML = '<tr><td colspan="3" class="text-muted small">No gap — nice!</td></tr>';
            return;
        }
        tbody.innerHTML = missing.map(item =>
            '<tr><td>' + escapeHtml(item.skill) + '</td><td class="text-end">' + item.count + '</td>'
            + '<td><button type="button" class="btn btn-sm btn-outline-primary add-skill-btn" data-skill="'
            + escapeAttr(item.skill) + '"><i class="bi bi-chat-left-question"></i> Add skill</button></td></tr>'
        ).join('');
    } catch (err) {
        tbody.innerHTML = '<tr><td colspan="3" class="text-danger small">Failed to load: ' + escapeHtml(err.message) + '</td></tr>';
    }
}

// "Add skill" in the gap table opens the same interview widget as the CV-match modal's per-skill
// button, but files a MANUAL-source row (no jobId — the gap is aggregated across postings, not tied
// to one vacancy) via upsertKnowledgeBankEntry, same as cv-generate-manual.js's unmatched-skill pills.
document.getElementById('gapTableBody').addEventListener('click', (e) => {
    const btn = e.target.closest('.add-skill-btn');
    if (!btn) return;
    const skill = btn.dataset.skill;
    openKnowledgeBankInterviewDialog(skill,
        (project, projectId, description) => upsertKnowledgeBankEntry(project, skill, description));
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
        document.getElementById('profileText').value = data.profileText || '';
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
        document.getElementById('profileText').value = data.text || '';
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

// --- Skill autocomplete in the Master CV textarea, triggered by '&' ---
//
// The skills list is fetched once at page load (loadAllSkills) rather than on every '&' keystroke —
// filtering afterward is purely client-side against that cached list.

let allSkills = [];

async function loadAllSkills() {
    try {
        const resp = await apiFetch('/api/skills/all');
        if (!resp.ok) return;
        const data = await resp.json();
        allSkills = data.skills || [];
    } catch (err) {
        // Best-effort — autocomplete just stays empty if this fails.
    }
}

loadAllSkills();

let skillAcMatches = [];
let skillAcActiveIndex = -1;
let skillAcStart = -1; // index of the triggering '&' in the textarea value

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
    const insertion = '&' + skill + ' ';
    textarea.value = before + insertion + after;
    const newCursor = before.length + insertion.length;
    textarea.setSelectionRange(newCursor, newCursor);
    textarea.focus();
    closeSkillAutocomplete();
}

const profileTextEl = document.getElementById('profileText');

profileTextEl.addEventListener('input', () => {
    const cursor = profileTextEl.selectionStart;
    const uptoCursor = profileTextEl.value.slice(0, cursor);
    // Active mention = an '&' with no whitespace or second '&' between it and the caret.
    const match = uptoCursor.match(/&([^\s&]*)$/);
    if (!match) {
        closeSkillAutocomplete();
        return;
    }
    skillAcStart = cursor - match[0].length;
    renderSkillAutocomplete(profileTextEl, match[1]);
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

const KB_PROJECT_OTHER = '__other__';

/** Populates the Project dropdown from the parsed-from-master-CV catalog. */
async function populateKbProjectOptions() {
    const select = document.getElementById('kbProject');
    const currentValue = select.value === KB_PROJECT_OTHER
        ? document.getElementById('kbProjectOther').value.trim()
        : select.value;
    try {
        const data = await getCandidateProjects();
        const projects = data.projects || [];
        const labels = projects.map(p => p.label);
        select.innerHTML = '<option value="">Project…</option>'
            + projects.map(p => `<option value="${escapeAttr(p.label)}">${escapeHtml(p.label)}</option>`).join('')
            + `<option value="${KB_PROJECT_OTHER}">Other (type manually)…</option>`;
        setKbProject(currentValue, labels);
    } catch (err) {
        // Best-effort — leave whatever options already exist (placeholder + Other at minimum).
    }
}

/** Selects {@code project} in the dropdown if it's one of the known options, else falls back to "Other" + the manual input. */
function setKbProject(project, knownProjects) {
    const select = document.getElementById('kbProject');
    const other = document.getElementById('kbProjectOther');
    const options = knownProjects || Array.from(select.options).map(o => o.value);
    if (!project) {
        select.value = '';
        other.classList.add('d-none');
        other.value = '';
    } else if (options.includes(project)) {
        select.value = project;
        other.classList.add('d-none');
        other.value = '';
    } else {
        select.value = KB_PROJECT_OTHER;
        other.value = project;
        other.classList.remove('d-none');
    }
}

/** The effective selected project — the dropdown value, or the manual input when "Other" is picked. */
function getKbProject() {
    const select = document.getElementById('kbProject');
    if (select.value === KB_PROJECT_OTHER) {
        return document.getElementById('kbProjectOther').value.trim();
    }
    return select.value.trim();
}

document.getElementById('kbProject').addEventListener('change', () => {
    const isOther = document.getElementById('kbProject').value === KB_PROJECT_OTHER;
    const other = document.getElementById('kbProjectOther');
    other.classList.toggle('d-none', !isOther);
    if (isOther) other.focus();
});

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
            tbody.innerHTML = '<tr><td colspan="7" class="text-muted small">Пусто — добавьте первую запись выше.</td></tr>';
            updateKbBulkActionsBar();
            return;
        }
        tbody.innerHTML = entries.map(e => {
            // Only entries that currently count as a usable fact (CONFIRMED, or legacy null status) can
            // be selected for Combine — a DRAFT/SKIPPED/already-DEPRECATED row has nothing to merge.
            const combinable = !e.status || e.status === 'CONFIRMED';
            return `
            <tr>
                <td><input type="checkbox" class="kb-row-checkbox" data-id="${e.id}" ${combinable ? '' : 'disabled'}></td>
                <td class="small">${escapeHtml(e.project || '')}</td>
                <td class="small">${escapeHtml(e.skill || '')}</td>
                <td class="small text-truncate" style="max-width: 320px;">${escapeHtml(e.description || '')}</td>
                <td class="small text-truncate" style="max-width: 320px;">${escapeHtml(e.aiAssistantResult || '')}</td>
                <td class="small text-muted">${escapeHtml(e.source || '')}${e.status === 'DRAFT'
                    ? ' <span class="badge bg-warning text-dark">pending</span>' : ''}${e.status === 'SKIPPED'
                    ? ' <span class="badge bg-secondary">skipped</span>' : ''}${e.status === 'DEPRECATED'
                    ? ' <span class="badge bg-secondary">deprecated</span>' : ''}</td>
                <td class="text-end text-nowrap">
                    ${e.status === 'DEPRECATED'
                        ? `<button class="btn btn-sm btn-outline-warning kb-revert-btn" data-id="${e.id}" title="Вернуть в CONFIRMED"><i class="bi bi-arrow-counterclockwise"></i></button>`
                        : ''}
                    <button class="btn btn-sm btn-outline-secondary kb-edit-btn" data-id="${e.id}" title="Редактировать"><i class="bi bi-pencil"></i></button>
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
        tbody.querySelectorAll('.kb-edit-btn').forEach(btn => btn.addEventListener('click', () => {
            const entry = entries.find(e => String(e.id) === btn.dataset.id);
            if (!entry) return;
            setKbProject(entry.project || '');
            document.getElementById('kbSkill').value = entry.skill || '';
            document.getElementById('kbDescription').value = entry.description || '';
            document.getElementById('kbProject').focus();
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
    } catch (err) {
        tbody.innerHTML = '<tr><td colspan="7" class="text-danger small">Failed to load: ' + escapeHtml(err.message) + '</td></tr>';
    }
}

function clearKbForm() {
    setKbProject('');
    document.getElementById('kbSkill').value = '';
    document.getElementById('kbDescription').value = '';
}

document.getElementById('kbClearFormBtn').addEventListener('click', clearKbForm);

document.getElementById('kbSaveBtn').addEventListener('click', async () => {
    const project = getKbProject();
    const skill = document.getElementById('kbSkill').value.trim();
    const description = document.getElementById('kbDescription').value.trim();
    const status = document.getElementById('kbSaveStatus');
    if (!project || !skill || !description) {
        status.className = 'small ms-2 text-danger';
        status.textContent = 'Заполните project, skill и description';
        status.classList.remove('d-none');
        return;
    }
    const btn = document.getElementById('kbSaveBtn');
    const spinner = document.getElementById('kbSaveSpinner');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    status.classList.add('d-none');
    try {
        // Upsert-by-(project, skill) server-side — editing an existing row and saving under the
        // same project+skill overwrites it rather than creating a duplicate. The saved row lands as a
        // DRAFT ("pending" badge in the table below) and only counts as a usable fact once the AI
        // assistant widget has walked its dialogue and the candidate confirms the result.
        const resp = await apiFetch('/api/knowledge-bank', {
            method: 'POST',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({project, skill, description})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        clearKbForm();
        status.className = 'small ms-2 text-success';
        status.textContent = 'Сохранено';
        status.classList.remove('d-none');
        setTimeout(() => status.classList.add('d-none'), 2000);
        await loadKnowledgeBank();
    } catch (err) {
        status.className = 'small ms-2 text-danger';
        status.textContent = 'Failed to save: ' + err.message;
        status.classList.remove('d-none');
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
});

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
        const enqueued = await combineKnowledgeBankEntries(ids, newSkill);
        if (enqueued.error || !enqueued.id) throw new Error(enqueued.error || 'Failed to start combine');
        const result = await pollGeminiRequest(`/api/knowledge-bank/combine/poll/${encodeURIComponent(enqueued.id)}`,
            {intervalMs: 2000, timeoutMs: 5 * 60 * 1000});
        if (result.status !== 'DONE') throw new Error(result.error || 'Combine failed');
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
populateKbProjectOptions();
