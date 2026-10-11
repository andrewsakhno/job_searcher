// Main initialization and event handlers

import { triggerSearch, checkSearchStatusOnLoad, refreshNewIndicator, refreshUnprocessed, applyForJob, dismissJob, setMarked, clearRecommended, startFlow, updateRecruiterName, refreshVacanciesTable, refreshSingleJob, getLastRowContext, compactVacancies, purgeArchive, apiFetch, initScrollStateFromDom, loadMoreVacanciesIfNeeded } from './api.js';
import { renderJobRow } from './utils.js';
import { initNotes } from './notes.js';
import { initSkillsFilter, initCompaniesFilter, initLocationsFilter, initTitlesFilter, initSubSourcesFilter, initColumnFilters, initFilterPopups } from './filters.js';
import { loadMoreTempFiltersIfNeeded } from './temp-filters.js';

// Infinite scroll for the /vacancies table: at 80% scrolled, fetch and append the next 20 rows.
// Delegates to the temp-filters loader instead when that toggle is active, since it renders a
// separate client-filtered subset with its own paging.
function initInfiniteScroll() {
    initScrollStateFromDom();
    const container = document.getElementById('vacanciesTable');
    if (!container) return;
    container.addEventListener('scroll', () => {
        if (document.getElementById('tempFiltersToggle')?.checked) {
            loadMoreTempFiltersIfNeeded();
        } else {
            loadMoreVacanciesIfNeeded();
        }
    });
}

function initRecruiterInputs() {
    const inputStates = new Map();

    document.addEventListener('focus', (e) => {
        const input = e.target.closest('.recruiter-input');
        if (!input) return;
        inputStates.set(input, input.value);
    }, true);

    document.addEventListener('blur', async (e) => {
        const input = e.target.closest('.recruiter-input');
        if (!input) return;

        const originalValue = inputStates.get(input) ?? input.value;
        if (input.value === originalValue) return;

        const jobId = input.dataset.id;
        try {
            await updateRecruiterName(jobId, input.value);
            inputStates.set(input, input.value);
            input.classList.add('border-success');
            setTimeout(() => input.classList.remove('border-success'), 1500);
        } catch (e) {
            input.classList.add('border-danger');
        }
    }, true);

    document.addEventListener('keydown', (e) => {
        const input = e.target.closest('.recruiter-input');
        if (!input) return;

        const originalValue = inputStates.get(input) ?? input.value;
        if (e.key === 'Enter') input.blur();
        if (e.key === 'Escape') { input.value = originalValue; input.blur(); }
    });
}

function initApplyButtons() {
    document.addEventListener('click', async (e) => {
        const btn = e.target.closest('.apply-btn');
        if (!btn) return;

        const jobId = btn.dataset.id;
        const row = document.getElementById('row-' + jobId);
        try {
            const resp = await applyForJob(jobId);
            if (!resp.ok) throw new Error('Status ' + resp.status);

            window.open(row.dataset.url, '_blank', 'noopener,noreferrer');
            row.classList.remove('row-dismissed');
            row.classList.add('row-applied');
            btn.disabled = true;
            row.querySelector('.delete-btn').disabled = true;

            const now = new Date();
            const pad = n => String(n).padStart(2, '0');
            const label = `${pad(now.getDate())}.${pad(now.getMonth() + 1)}.${now.getFullYear()} ${pad(now.getHours())}:${pad(now.getMinutes())}`;
            const dateDiv = document.createElement('div');
            dateDiv.className = 'text-muted small mt-1';
            dateDiv.textContent = label;
            btn.closest('td').appendChild(dateDiv);
        } catch (e) {
            alert('Failed to mark as applied: ' + e.message);
        }
    });
}

function initDeleteButtons() {
    document.addEventListener('click', async (e) => {
        const btn = e.target.closest('.delete-btn');
        if (!btn) return;

        const jobId = btn.dataset.id;
        try {
            const resp = await dismissJob(jobId);
            if (!resp.ok) throw new Error('Status ' + resp.status);

            const row = document.getElementById('row-' + jobId);
            row.classList.remove('row-applied');
            row.classList.add('row-dismissed');
            row.classList.remove('row-marked');
            btn.disabled = true;
            row.querySelector('.apply-btn').disabled = true;
            const markBtn = row.querySelector('.mark-btn');
            if (markBtn) markBtn.textContent = 'Mark';
        } catch (e) {
            alert('Failed to dismiss: ' + e.message);
        }
    });
}

function initMarkButtons() {
    document.addEventListener('click', async (e) => {
        const btn = e.target.closest('.mark-btn');
        if (!btn) return;

        const jobId = btn.dataset.id;
        const row = document.getElementById('row-' + jobId);
        const newMarked = btn.textContent.trim() === 'Mark';
        try {
            const resp = await setMarked(jobId, newMarked);
            if (!resp.ok) throw new Error('Status ' + resp.status);

            row.classList.remove('row-marked');
            if (newMarked) row.classList.add('row-marked');
            btn.textContent = newMarked ? 'Unmark' : 'Mark';
        } catch (e) {
            alert('Failed to update marked state: ' + e.message);
        }
    });
}

// The "recommended" star is set only by the MCP tool; clicking it can only clear it (the button is
// removed from the row on success, and the row only re-sorts on the next table refresh).
function initRecommendedButtons() {
    document.addEventListener('click', async (e) => {
        const btn = e.target.closest('.recommended-btn');
        if (!btn) return;

        try {
            const resp = await clearRecommended(btn.dataset.id);
            if (!resp.ok) throw new Error('Status ' + resp.status);
            btn.remove();
        } catch (err) {
            alert('Failed to clear recommended flag: ' + err.message);
        }
    });
}

// Kicks off the Chrome extension's auto-apply flow: remembers the vacancy server-side, then hands
// off to content.js via a bubbling DOM event — the page never talks to the extension directly, so
// it works identically whether or not the extension is installed (the event just goes unheard).
//
// Guards against blind automation: a platform with no recorded ACTIVE flow can't safely auto-fill a
// form it's never seen, so this asks the candidate to record one first instead of opening a tab and
// discovering that server-side (see ApplyFlowRun's own SITE_UNKNOWN handling, which is the fallback
// for whenever this client-side check is stale/unavailable — e.g. right after a filter change before
// activeFlowJobIds has been refetched).
function initFlowButtons() {
    document.addEventListener('click', async (e) => {
        const btn = e.target.closest('.flow-btn');
        if (!btn) return;

        const jobId = btn.dataset.id;
        const row = document.getElementById('row-' + jobId);
        const ctx = getLastRowContext();
        if (ctx && !ctx.activeFlowJobIds?.has(jobId)) {
            const shouldRecord = confirm(
                'No working apply flow is recorded yet for this platform — auto-apply can\'t run blind.\n\n' +
                'Click OK to record the flow now (fills out this application yourself once, replayed automatically afterwards), or Cancel to do nothing.'
            );
            if (shouldRecord) {
                row.dispatchEvent(new CustomEvent('job-searcher-apply-flow-record-start', {
                    bubbles: true,
                    detail: { jobId, url: row.dataset.url }
                }));
            }
            return;
        }
        try {
            const resp = await startFlow(jobId);
            if (!resp.ok) throw new Error('Status ' + resp.status);

            btn.textContent = 'IN_PROGRESS';
            btn.classList.remove('btn-outline-primary', 'btn-warning', 'btn-success');
            btn.classList.add('btn-outline-primary');

            row.dispatchEvent(new CustomEvent('job-searcher-flow-start', {
                bubbles: true,
                detail: { jobId, url: row.dataset.url }
            }));
        } catch (e) {
            alert('Failed to start flow: ' + e.message);
        }
    });
}

// Per-row "Record"/"Repair" button: same page-never-needs-to-know-the-extension-exists bridge as the
// Flow button above, but starts a manual (user-driven) apply-flow recording session instead of
// replaying one — no server-side "remember this vacancy" call needed first, recording only ever
// touches the ApplyFlow table. The "Repair" variant (rendered for a BROKEN platform, see
// renderJobRow/vacancies.html's brokenFlowJobIds) carries data-resume-from-step-index so the session
// prefills from the existing flow's steps up to the break instead of re-recording from scratch.
function initRecordFlowButtons() {
    document.addEventListener('click', (e) => {
        const btn = e.target.closest('.record-flow-btn');
        if (!btn) return;
        const row = document.getElementById('row-' + btn.dataset.id);
        const resumeRaw = btn.dataset.resumeFromStepIndex;
        const resumeFromStepIndex = resumeRaw ? parseInt(resumeRaw, 10) : undefined;
        row.dispatchEvent(new CustomEvent('job-searcher-apply-flow-record-start', {
            bubbles: true,
            detail: { jobId: btn.dataset.id, url: row.dataset.url, resumeFromStepIndex }
        }));
    });
}

// Fired by content.js once background.js learns a recording session it started for this page (via the
// Record/Repair button above) has finished and saved successfully — see background.js's
// recordOriginPageTabs and finishApplyFlowRecordingSession. Refreshes the visible page so every
// vacancy on the newly-(re)recorded platform picks up its updated Ready/Needs Repair badge without a
// full page reload.
function initApplyFlowRecordFinishedSync() {
    document.addEventListener('job-searcher-apply-flow-record-finished', () => {
        refreshVacanciesTable();
    });
}

const SEARCH_DIVIDER_KEY = 'search_divider_width';
const SEARCH_DIVIDER_MIN = 80;
const SEARCH_DIVIDER_DEFAULT = 200;

async function initSearchDivider() {
    const handle = document.getElementById('searchDivider');
    const inputGroup = document.getElementById('keywordInputGroup');
    if (!handle || !inputGroup) return;

    const applyWidth = (w) => {
        inputGroup.style.width = w + 'px';
        inputGroup.style.flexShrink = '0';
    };

    let savedWidth = SEARCH_DIVIDER_DEFAULT;
    try {
        const resp = await apiFetch('/api/properties/kv/' + SEARCH_DIVIDER_KEY);
        if (resp.ok) {
            const data = await resp.json();
            const w = parseInt(data.value, 10);
            if (!isNaN(w) && w >= SEARCH_DIVIDER_MIN) savedWidth = w;
        }
    } catch (e) {}
    applyWidth(savedWidth);

    let startX, startWidth;

    handle.addEventListener('pointerdown', (e) => {
        e.preventDefault();
        handle.setPointerCapture(e.pointerId);
        startX = e.clientX;
        startWidth = inputGroup.offsetWidth;
        handle.classList.add('dragging');
        document.body.style.userSelect = 'none';
    });

    handle.addEventListener('pointermove', (e) => {
        if (!handle.hasPointerCapture(e.pointerId)) return;
        applyWidth(Math.max(SEARCH_DIVIDER_MIN, startWidth + (e.clientX - startX)));
    });

    const onDragEnd = (e) => {
        if (!handle.hasPointerCapture(e.pointerId)) return;
        handle.releasePointerCapture(e.pointerId);
        handle.classList.remove('dragging');
        document.body.style.userSelect = '';
        const finalWidth = Math.max(SEARCH_DIVIDER_MIN, startWidth + (e.clientX - startX));
        apiFetch('/api/properties/kv/' + SEARCH_DIVIDER_KEY, {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({value: String(finalWidth)})
        }).catch(() => {});
    };
    handle.addEventListener('pointerup', onDragEnd);
    handle.addEventListener('pointercancel', onDragEnd);
}

const PARSE_SCORE_KEY = 'parse_score_enabled';

async function initParseScoreToggle() {
    const toggle = document.getElementById('parseScoreToggle');
    if (!toggle) return;

    try {
        const resp = await apiFetch('/api/properties/kv/' + PARSE_SCORE_KEY);
        if (resp.ok) {
            const data = await resp.json();
            toggle.checked = data.value !== 'false';
        }
    } catch (e) {}

    toggle.addEventListener('change', () => {
        apiFetch('/api/properties/kv/' + PARSE_SCORE_KEY, {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({value: String(toggle.checked)})
        }).catch(() => {});
    });
}

const HIDE_APPLIED_DELETED_KEY = 'hide_applied_deleted';

// Persists a kv-backed checkbox toggle and re-filters the table. On a failed PUT (network error or
// non-2xx) the checkbox is reverted so the UI never shows a state the server did not save.
function bindPersistedKvToggle(toggleId, key) {
    const toggle = document.getElementById(toggleId);
    if (!toggle) return;

    toggle.addEventListener('change', async () => {
        const desired = toggle.checked;
        let saved = false;
        try {
            const resp = await apiFetch('/api/properties/kv/' + key, {
                method: 'PUT',
                headers: {'Content-Type': 'application/json'},
                body: JSON.stringify({value: String(desired)})
            });
            saved = resp.ok;
        } catch (e) {}
        if (!saved) {
            toggle.checked = !desired;
            console.error('[vacancies] failed to save ' + key + ', toggle reverted');
            return;
        }
        document.dispatchEvent(new CustomEvent('filterChanged'));
    });
}

function initHideAppliedDeletedToggle() {
    bindPersistedKvToggle('hideAppliedDeletedToggle', HIDE_APPLIED_DELETED_KEY);
}

const RECOMMENDED_FIRST_KEY = 'recommended_first';

function initRecommendedFirstToggle() {
    bindPersistedKvToggle('recommendedFirstToggle', RECOMMENDED_FIRST_KEY);
}

const VECTOR_SCORE_MIN_KEY = 'vector_score_min_filter';
const VECTOR_SCORE_MIN_SAVE_DELAY_MS = 5000;

// Numeric "V >=" stepper next to the vacancy count. Unlike the other kv-backed toggles above, this
// one debounces: persisting (and re-filtering the whole table) on every +/- click or keystroke would
// be wasteful, so a save/refresh only fires 5s after the value settles — matches the requested UX of
// "type/click, wait, then it applies." The current value is already server-rendered into the input
// via th:value (VacanciesController#getMinVectorScoreFilter), so no extra fetch is needed on load —
// the filter is already active in the very first page render.
function initVectorScoreFilter() {
    const input    = document.getElementById('vectorScoreMinInput');
    const minusBtn = document.getElementById('vectorScoreMinMinus');
    const plusBtn  = document.getElementById('vectorScoreMinPlus');
    if (!input) return;

    let saveTimer = null;
    const scheduleSave = () => {
        clearTimeout(saveTimer);
        saveTimer = setTimeout(async () => {
            const raw = input.value.trim();
            await apiFetch('/api/properties/kv/' + VECTOR_SCORE_MIN_KEY, {
                method: 'PUT',
                headers: {'Content-Type': 'application/json'},
                body: JSON.stringify({value: raw})
            }).catch(() => {});
            document.dispatchEvent(new CustomEvent('filterChanged'));
        }, VECTOR_SCORE_MIN_SAVE_DELAY_MS);
    };

    minusBtn?.addEventListener('click', () => {
        const v = parseInt(input.value, 10);
        input.value = isNaN(v) ? '' : String(Math.max(0, v - 5));
        scheduleSave();
    });
    plusBtn?.addEventListener('click', () => {
        const v = parseInt(input.value, 10);
        input.value = String(Math.min(100, isNaN(v) ? 5 : v + 5));
        scheduleSave();
    });
    input.addEventListener('input', scheduleSave);
}

function initKeywordInput() {
    const input = document.querySelector('#keywordForm input[name="keyword"]');
    const form = document.getElementById('keywordForm');
    if (!input || !form) return;

    let emptyTimer = null;

    input.addEventListener('input', () => {
        clearTimeout(emptyTimer);
        if (input.value === '') {
            emptyTimer = setTimeout(() => form.submit(), 2000);
        }
    });
}

function initRefreshButtons() {
    document.addEventListener('click', async (e) => {
        const btn = e.target.closest('.refresh-btn');
        if (!btn) return;

        const jobId = btn.dataset.id;
        const url = btn.dataset.url;
        const originalHTML = btn.innerHTML;
        btn.disabled = true;
        btn.innerHTML = '<span class="spinner-border spinner-border-sm"></span>';

        try {
            const resp = await refreshSingleJob(jobId, url);
            if (!resp.ok) {
                const body = await resp.json().catch(() => ({}));
                throw new Error(body.message || 'Status ' + resp.status);
            }
            const job = await resp.json();
            const existingRow = document.getElementById('row-' + jobId);
            if (existingRow) {
                const ctx = getLastRowContext();
                if (ctx?.preferredNames) {
                    const ageDays = job.discoveredEpochMs
                        ? Math.floor((Date.now() - job.discoveredEpochMs) / 86400000) : 999;
                    const prefTitles = ctx.preferredTitleNames || [];
                    const titleLower = (job.title || '').toLowerCase();
                    const locTokens  = job.locations || [];
                    const locTokensLower = locTokens.map(l => l.toLowerCase());
                    const skillNames = job.skills ? job.skills.split(',').map(s => s.trim().toLowerCase()) : [];
                    const isPreferred =
                        (ctx.preferredNames.companies.size && ctx.preferredNames.companies.has((job.company || '').toLowerCase())) ||
                        (ctx.preferredNames.locations.size && locTokensLower.some(l => ctx.preferredNames.locations.has(l))) ||
                        (prefTitles.length && prefTitles.some(t => titleLower.includes(t.toLowerCase()))) ||
                        (ctx.preferredNames.skills.size && skillNames.some(s => ctx.preferredNames.skills.has(s)));
                    if (isPreferred && ageDays <= 3) ctx.preferredHighlightSet.add(job.jobId);
                    else ctx.preferredHighlightSet.delete(job.jobId);
                    const matchesTitle = prefTitles.length > 0 && prefTitles.some(t => titleLower.includes(t.toLowerCase()));
                    if (matchesTitle) ctx.preferredTitleJobIds.add(job.jobId);
                    else ctx.preferredTitleJobIds.delete(job.jobId);
                }
                const newRow = renderJobRow(
                    job,
                    ctx?.preferredHighlightSet ?? new Set(),
                    ctx?.preferredNames        ?? null,
                    ctx?.columnVisibility      ?? null,
                    ctx?.preferredTitleJobIds  ?? new Set(),
                    null,
                    ctx?.refreshableSources    ?? new Set(),
                    ctx?.cvMatchQueuedJobIds   ?? new Set(),
                    ctx?.cvMatchQueueTooltips  ?? {},
                    ctx?.generatedCvJobIds     ?? new Set(),
                    ctx?.errorCvJobIds         ?? new Set(),
                    ctx?.atsWarningCvJobIds    ?? new Set(),
                    ctx?.needsInputCvJobIds    ?? new Set(),
                    ctx?.coverLetterJobIds           ?? new Set(),
                    ctx?.errorCoverLetterJobIds      ?? new Set(),
                    ctx?.atsWarningCoverLetterJobIds ?? new Set(),
                    ctx?.appliedCompanies            ?? new Set(),
                    ctx?.deviationQueuedJobIds       ?? new Set(),
                    ctx?.noFlowJobIds                ?? new Set(),
                    ctx?.activeFlowJobIds            ?? new Set(),
                    ctx?.brokenFlowJobIds            ?? new Set(),
                    ctx?.brokenFlowStepIndexByJobId  ?? {}
                );
                existingRow.replaceWith(newRow);
            }
        } catch (err) {
            btn.disabled = false;
            btn.innerHTML = originalHTML;
            alert('Refresh failed: ' + err.message);
        }
    });
}

function initCompactButton() {
    const btn      = document.getElementById('compactVacanciesBtn');
    const spinner  = document.getElementById('compactSpinner');
    const input    = document.getElementById('compactDaysInput');
    const result   = document.getElementById('compactResult');
    const minusBtn = document.getElementById('compactDaysMinus');
    const plusBtn  = document.getElementById('compactDaysPlus');
    if (!btn || !input) return;

    minusBtn?.addEventListener('click', () => {
        const v = parseInt(input.value, 10) || 10;
        if (v > 1) input.value = v - 1;
    });
    plusBtn?.addEventListener('click', () => {
        const v = parseInt(input.value, 10) || 10;
        input.value = v + 1;
    });

    btn.addEventListener('click', async () => {
        const days = parseInt(input.value, 10);
        if (isNaN(days) || days < 1) { input.focus(); return; }

        btn.disabled = true;
        spinner.classList.remove('d-none');
        result.classList.add('d-none');

        try {
            const resp = await compactVacancies(days);
            if (!resp.ok) throw new Error('Status ' + resp.status);
            const data = await resp.json();

            result.textContent = `Archived: ${data.archived}`;
            result.className = 'small ' + (data.archived > 0 ? 'text-success' : 'text-muted');
            result.classList.remove('d-none');
            if (data.archived > 0) refreshVacanciesTable(0);
        } catch (e) {
            result.textContent = 'Error: ' + e.message;
            result.className = 'small text-danger';
            result.classList.remove('d-none');
        } finally {
            btn.disabled = false;
            spinner.classList.add('d-none');
            setTimeout(() => result.classList.add('d-none'), 4000);
        }
    });
}

function initPurgeArchiveButton() {
    const btn      = document.getElementById('purgeArchiveBtn');
    const spinner  = document.getElementById('purgeArchiveSpinner');
    const input    = document.getElementById('purgeArchiveDaysInput');
    const result   = document.getElementById('purgeArchiveResult');
    const minusBtn = document.getElementById('purgeArchiveDaysMinus');
    const plusBtn  = document.getElementById('purgeArchiveDaysPlus');
    if (!btn || !input) return;

    minusBtn?.addEventListener('click', () => {
        const v = parseInt(input.value, 10) || 60;
        if (v > 1) input.value = v - 1;
    });
    plusBtn?.addEventListener('click', () => {
        const v = parseInt(input.value, 10) || 60;
        input.value = v + 1;
    });

    btn.addEventListener('click', async () => {
        const days = parseInt(input.value, 10);
        if (isNaN(days) || days < 1) { input.focus(); return; }
        if (!confirm(`Permanently delete archived vacancies discovered more than ${days} days ago? This cannot be undone.`)) return;

        btn.disabled = true;
        spinner.classList.remove('d-none');
        result.classList.add('d-none');

        try {
            const resp = await purgeArchive(days);
            if (!resp.ok) throw new Error('Status ' + resp.status);
            const data = await resp.json();

            result.textContent = `Purged: ${data.purged}`;
            result.className = 'small ' + (data.purged > 0 ? 'text-success' : 'text-muted');
            result.classList.remove('d-none');
        } catch (e) {
            result.textContent = 'Error: ' + e.message;
            result.className = 'small text-danger';
            result.classList.remove('d-none');
        } finally {
            btn.disabled = false;
            spinner.classList.add('d-none');
            setTimeout(() => result.classList.add('d-none'), 4000);
        }
    });
}

document.addEventListener('DOMContentLoaded', function () {
    initSkillsFilter();
    initTitlesFilter();
    initCompaniesFilter();
    initLocationsFilter();
    initSubSourcesFilter();
    initColumnFilters();
    initFilterPopups();
    initNotes();
    initRecruiterInputs();
    initApplyButtons();
    initDeleteButtons();
    initMarkButtons();
    initFlowButtons();
    initRecordFlowButtons();
    initApplyFlowRecordFinishedSync();
    initRefreshButtons();
    initCompactButton();
    initPurgeArchiveButton();

    refreshNewIndicator();
    refreshUnprocessed();
    checkSearchStatusOnLoad();

    initInfiniteScroll();

    document.addEventListener('filterChanged', () => {
        console.debug('[vacancies] filterChanged event received');
        if (document.getElementById('tempFiltersToggle')?.checked) {
            console.debug('[vacancies] filterChanged: tempFiltersToggle is on, skipping refreshVacanciesTable');
            return;
        }
        console.debug('[vacancies] filterChanged: calling refreshVacanciesTable(0)');
        refreshVacanciesTable(0);
    });

    document.getElementById('refreshTableBtn')?.addEventListener('click', () => refreshVacanciesTable(0));

    initSearchDivider();
    initKeywordInput();
    initParseScoreToggle();
    initHideAppliedDeletedToggle();
    initRecommendedFirstToggle();
    initRecommendedButtons();
    initVectorScoreFilter();
});

// Make triggerSearch globally accessible for inline onclick handler
window.triggerSearch = triggerSearch;
