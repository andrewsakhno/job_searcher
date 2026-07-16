// API calls

import { escapeHtml, renderJobRow, adaptPagination } from './utils.js';

let lastRowContext = typeof window._columnVisibility !== 'undefined'
    ? {
        columnVisibility: window._columnVisibility,
        preferredHighlightSet: new Set(window._preferredHighlightJobIds  || []),
        preferredTitleJobIds:  new Set(window._preferredTitleMatchJobIds || []),
        preferredNames: {
            companies:        new Set((window._preferredNames || {}).companies        || []),
            locations:        new Set((window._preferredNames || {}).locations        || []),
            skills:           new Set((window._preferredNames || {}).skills           || []),
            excludedLocations: new Set((window._preferredNames || {}).excludedLocations || [])
        },
        preferredTitleNames: window._preferredTitleNames || [],
        refreshableSources:  new Set(window._refreshableSources || []),
        cvMatchQueuedJobIds: new Set(window._cvMatchQueuedJobIds || []),
        cvMatchQueueTooltips: window._cvMatchQueueTooltips || {},
        generatedCvJobIds:   new Set(window._generatedCvJobIds || []),
        errorCvJobIds:       new Set(window._errorCvJobIds || [])
      }
    : null;
export function getLastRowContext() { return lastRowContext; }

function setSearching(isSearching) {
    const btn = document.getElementById('searchBtn');
    const spinner = document.getElementById('searchSpinner');
    if (!btn || !spinner) return;
    btn.disabled = isSearching;
    spinner.classList.toggle('d-none', !isSearching);
}

// Polls GET /api/jobs/search-status until the server-side search finishes, then
// reloads. Used both as a fallback when POST /api/jobs/search returns 409 (a
// search is already running, e.g. started from another tab) and to restore the
// spinner on page load if a search outlived a navigation away from /vacancies.
function pollSearchStatus() {
    const status = document.getElementById('searchStatus');
    const interval = setInterval(async () => {
        try {
            const resp = await fetch('/api/jobs/search-status');
            if (!resp.ok) return;
            const data = await resp.json();
            if (!data.running) {
                clearInterval(interval);
                if (status) {
                    status.textContent = 'Search complete. Refreshing...';
                    status.className = 'small text-secondary';
                }
                setTimeout(() => window.location.reload(), 500);
            }
        } catch (e) {
            // transient network hiccup - keep polling
        }
    }, 2000);
}

export async function checkSearchStatusOnLoad() {
    try {
        const resp = await fetch('/api/jobs/search-status');
        if (!resp.ok) return;
        const data = await resp.json();
        if (data.running) {
            setSearching(true);
            const status = document.getElementById('searchStatus');
            if (status) {
                status.textContent = 'Searching...';
                status.className = 'small text-warning';
            }
            pollSearchStatus();
        }
    } catch (e) {
        // status endpoint unreachable - leave the button in its default state
    }
}

export async function triggerSearch() {
    const status = document.getElementById('searchStatus');
    const since = Date.now();

    setSearching(true);
    status.textContent = 'Searching...';
    status.className = 'small text-warning';

    try {
        const resp = await fetch('/api/jobs/search', {method: 'POST'});
        if (resp.status === 409) {
            // Already running (started elsewhere) - keep spinning and poll instead of erroring.
            pollSearchStatus();
            return;
        }
        if (!resp.ok) throw new Error('Server error ' + resp.status);
        const data = await resp.json();

        if (data.newJobs > 0) {
            sessionStorage.setItem('lastSearch', JSON.stringify({count: data.newJobs, since}));
            status.textContent = `Found ${data.newJobs} new job(s)! Refreshing...`;
            status.className = 'small text-success';
        } else {
            status.textContent = 'Search complete. Refreshing...';
            status.className = 'small text-secondary';
        }

        const unknown = data.unknownLocations;
        if (unknown && unknown.length > 0) {
            showUnknownLocationsModal(unknown, () => window.location.reload());
        } else {
            setTimeout(() => window.location.reload(), 1000);
        }
    } catch (e) {
        status.textContent = 'Error: ' + e.message;
        status.className = 'small text-danger';
        setSearching(false);
    } finally {
        refreshUnprocessed();
    }
}

export async function refreshUnprocessed() {
    const el = document.getElementById('unprocessedIndicator');
    try {
        const [unprocessedResp, lastRunResp] = await Promise.all([
            fetch('/api/jobs/unprocessed'),
            fetch('/api/jobs/last-run')
        ]);
        const data = unprocessedResp.ok ? await unprocessedResp.json() : [];
        const lastRunData = lastRunResp.ok ? await lastRunResp.json() : {};
        const parts = data.map(d => `${d.scraper}: ${d.count} unprocessed`);
        if (lastRunData.lastRun) parts.push(`last: ${lastRunData.lastRun}`);
        if (!parts.length) {
            el.classList.add('d-none');
            el.textContent = '';
            return;
        }
        el.textContent = parts.join(' · ');
        el.classList.remove('d-none');
    } catch (e) {}
}

export function showNewIndicator(count) {
    const el = document.getElementById('newJobsIndicator');
    document.getElementById('newJobsCount').textContent = '+' + count + ' added';
    el.classList.remove('d-none');
    el.classList.add('d-flex');
}

export async function refreshNewIndicator() {
    const raw = sessionStorage.getItem('lastSearch');
    if (!raw) return;
    const {since} = JSON.parse(raw);
    const params = new URLSearchParams(window.location.search);
    const keyword = params.get('keyword') ?? '';
    const colParams = new URLSearchParams();
    params.getAll('locations').forEach(v => colParams.append('locations', v));
    params.getAll('companies').forEach(v => colParams.append('companies', v));
    params.getAll('titles').forEach(v => colParams.append('titles', v));
    params.getAll('skills').forEach(v => colParams.append('skills', v));
    params.getAll('actions').forEach(v => colParams.append('actions', v));
    const colStr = colParams.toString();
    try {
        const resp = await fetch(
            `/api/jobs/new-count?since=${since}&keyword=${encodeURIComponent(keyword)}${colStr ? '&' + colStr : ''}`
        );
        if (!resp.ok) return;
        const data = await resp.json();
        if (data.count > 0) {
            showNewIndicator(data.count);
        } else {
            sessionStorage.removeItem('lastSearch');
        }
    } catch (e) {}
}

export async function updateRecruiterName(jobId, recruiterName) {
    const resp = await fetch('/api/jobs/recruiter?jobId=' + encodeURIComponent(jobId), {
        method: 'PATCH',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({recruiter: recruiterName})
    });
    return resp;
}

export async function applyForJob(jobId) {
    const resp = await fetch('/api/jobs/apply?jobId=' + encodeURIComponent(jobId), {method: 'PATCH'});
    return resp;
}

export async function dismissJob(jobId) {
    const resp = await fetch('/api/jobs/dismiss?jobId=' + encodeURIComponent(jobId), {method: 'POST'});
    return resp;
}

export async function setMarked(jobId, marked) {
    const resp = await fetch('/api/jobs/marked?jobId=' + encodeURIComponent(jobId) + '&marked=' + marked, {method: 'PATCH'});
    return resp;
}

export async function refreshSingleJob(jobId, url) {
    const resp = await fetch(
        '/api/jobs/refresh?jobId=' + encodeURIComponent(jobId) + '&url=' + encodeURIComponent(url),
        {method: 'POST'}
    );
    return resp;
}

export async function compactVacancies(days) {
    return fetch('/api/jobs/compact?days=' + encodeURIComponent(days), {method: 'POST'});
}

export async function requestCvMatch(jobId) {
    return fetch('/api/jobs/cv-match?jobId=' + encodeURIComponent(jobId), {method: 'POST'});
}

export async function getCvMatchStatus(jobId) {
    const resp = await fetch('/api/jobs/cv-match?jobId=' + encodeURIComponent(jobId));
    if (!resp.ok) throw new Error('Status ' + resp.status);
    return resp.json();
}

export async function getCvMatchQueue() {
    const resp = await fetch('/api/jobs/cv-match/queue');
    if (!resp.ok) return [];
    return resp.json();
}

export async function clearCvMatch(jobId) {
    const resp = await fetch('/api/jobs/cv-match?jobId=' + encodeURIComponent(jobId), {method: 'DELETE'});
    if (!resp.ok) throw new Error('Status ' + resp.status);
}

export async function requestCvGenerate(jobId, language) {
    return fetch('/api/cv-generate', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({jobId, language})
    });
}

// Polls GET /api/cv-generate/poll/{id} until the generation leaves PENDING (LLM generation can
// take minutes behind the rate-limited queue, hence the long timeout).
export async function pollCvGenerate(id, {intervalMs = 3000, timeoutMs = 15 * 60 * 1000} = {}) {
    const start = Date.now();
    while (Date.now() - start < timeoutMs) {
        const resp = await fetch('/api/cv-generate/poll/' + encodeURIComponent(id));
        const data = await resp.json();
        if (data.status !== 'PENDING') return data;
        await new Promise(r => setTimeout(r, intervalMs));
    }
    return {status: 'FAILED', error: 'Timed out waiting for CV generation'};
}

export async function getGeneratedCv(jobId) {
    return fetch('/api/cv-generate?jobId=' + encodeURIComponent(jobId));
}

export async function deleteGeneratedCv(jobId) {
    return fetch('/api/cv-generate?jobId=' + encodeURIComponent(jobId), {method: 'DELETE'});
}

// Manual analogue of requestCvGenerate — generates a tailored CV from a pasted vacancy
// description instead of a stored job. Poll the returned id with pollCvGenerate(); the DONE
// result carries {contentJson, html} directly (no jobId, nothing stored server-side).
export async function requestCvGenerateManual(description, language) {
    return fetch('/api/cv-generate/manual', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({description, language})
    });
}

export async function downloadManualCvPdf(contentJson) {
    return fetch('/api/cv-generate/manual/pdf', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({contentJson})
    });
}

export async function getCvMatchRateLimitStatus() {
    const resp = await fetch('/api/jobs/cv-match/rate-limit-status');
    if (!resp.ok) return {exhausted: false, untilEpochMillis: 0};
    return resp.json();
}

export async function getActiveLlmProvider() {
    const resp = await fetch('/api/llm-config/status');
    if (!resp.ok) return 'GEMINI';
    const data = await resp.json();
    return data.activeProvider || 'GEMINI';
}

export async function setActiveLlmProvider(provider) {
    return fetch('/api/llm-config/active', {
        method: 'PUT',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({provider})
    });
}

function showUnknownLocationsModal(locations, onOk) {
    const existing = document.getElementById('unknownLocationsModal');
    if (existing) existing.remove();

    const items = locations.map(l => `<li><code>${l}</code></li>`).join('');
    const el = document.createElement('div');
    el.className = 'modal fade';
    el.id = 'unknownLocationsModal';
    el.setAttribute('tabindex', '-1');
    el.innerHTML = `
        <div class="modal-dialog">
            <div class="modal-content">
                <div class="modal-header">
                    <h5 class="modal-title">Unknown location values</h5>
                </div>
                <div class="modal-body">
                    <p>The following work-mode values from scrapers were not recognized:</p>
                    <ul>${items}</ul>
                    <p class="text-muted small">Add them to <code>location-normalization</code> in <code>application.yml</code>.</p>
                </div>
                <div class="modal-footer">
                    <button type="button" class="btn btn-primary" id="unknownLocOkBtn">OK</button>
                </div>
            </div>
        </div>`;
    document.body.appendChild(el);

    const modal = new bootstrap.Modal(el, {backdrop: 'static', keyboard: false});
    document.getElementById('unknownLocOkBtn').addEventListener('click', () => {
        modal.hide();
        onOk();
    });
    modal.show();
}

async function persistFilterState(param, value) {
    fetch(`/api/properties/filter-state/${encodeURIComponent(param)}`, {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({value})
    }).catch(() => {});
}

async function clearFilterState(param) {
    await fetch(`/api/properties/filter-state/${encodeURIComponent(param)}`, {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({value: ''})
    }).catch(() => {});
}

export async function fetchTranslatePrompts() {
    const resp = await fetch('/api/translate/prompts');
    return await resp.json();
}

// Polls a `{status: 'PENDING'|'DONE'|'FAILED', ...}` endpoint (the persisted Gemini request
// queue) until the request leaves PENDING, then returns the final body as-is.
export async function pollGeminiRequest(statusUrl, {intervalMs = 1000, timeoutMs = 120000} = {}) {
    const start = Date.now();
    while (Date.now() - start < timeoutMs) {
        const resp = await fetch(statusUrl);
        const data = await resp.json();
        if (data.status !== 'PENDING') return data;
        await new Promise(r => setTimeout(r, intervalMs));
    }
    return {error: 'Timed out waiting for Gemini response'};
}

export async function translateText(text, promptKey) {
    const resp = await fetch('/api/translate', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({text, promptKey})
    });
    const data = await resp.json();
    if (!resp.ok) return data;
    return await pollGeminiRequest(`/api/translate/${data.id}`);
}

export async function loadNotes() {
    const resp = await fetch('/api/notes');
    return await resp.json();
}

export async function saveNote(noteId, text, width, height) {
    if (noteId) {
        return await fetch(`/api/notes/${noteId}`, {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({text, width, height})
        });
    } else {
        return await fetch('/api/notes', {
            method: 'POST',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({text, width, height})
        });
    }
}

export async function deleteNote(noteId) {
    const resp = await fetch(`/api/notes/${noteId}`, {method: 'DELETE'});
    return resp;
}

export async function fetchVacanciesPage(pageNum) {
    const url = new URL('/api/vacancies/page', window.location.origin);
    url.searchParams.set('page', pageNum.toString());
    url.searchParams.set('noFilters', 'true');
    const resp = await fetch(url.toString());
    if (!resp.ok) throw new Error('Failed to fetch');
    return await resp.json();
}

export { persistFilterState, clearFilterState };

export async function getFilterState(name) {
    const resp = await fetch(`/api/properties/filter-state/${encodeURIComponent(name)}`);
    if (!resp.ok) return [];
    return resp.json();
}

export async function addFilterValue(name, value, preferred) {
    await fetch(`/api/properties/filter-state/${encodeURIComponent(name)}`, {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({value, preferred: preferred ? 'true' : 'false'})
    });
}

export async function removeFilterValue(name, value) {
    await fetch(`/api/properties/filter-state/${encodeURIComponent(name)}/${encodeURIComponent(value)}`, {
        method: 'DELETE'
    });
}

function buildPageUrl(page) {
    const params = new URLSearchParams(window.location.search);
    params.set('page', page);
    params.delete('companies');
    params.delete('locations');
    params.delete('titles');
    params.delete('skills');
    return '/vacancies?' + params.toString();
}

function rebuildPaginationNav(currentPage, totalPages) {
    let nav = document.getElementById('paginationNav');

    if (totalPages <= 1) {
        nav?.remove();
        return;
    }

    if (!nav) {
        nav = document.createElement('nav');
        nav.id = 'paginationNav';
        nav.setAttribute('aria-label', 'Vacancies pagination');
        nav.style.cssText = 'width:fit-content;margin:1rem auto';
        document.getElementById('vacanciesTable')?.after(nav);
    }

    nav.dataset.current = currentPage;
    nav.dataset.total = totalPages;

    const prevDisabled = currentPage === 0 ? 'disabled' : '';
    const nextDisabled = currentPage === totalPages - 1 ? 'disabled' : '';

    let pagesHtml = '';
    for (let i = 0; i < totalPages; i++) {
        const active = i === currentPage ? 'active' : '';
        pagesHtml += `<li class="page-item page-num-item ${active}" data-page="${i}">
            <a class="page-link" href="${buildPageUrl(i)}">${i + 1}</a>
        </li>`;
    }

    nav.innerHTML = `<ul class="pagination mb-0">
        <li class="page-item ${prevDisabled}"><a class="page-link" href="${buildPageUrl(currentPage - 1)}">&#8592;</a></li>
        ${pagesHtml}
        <li class="page-item ${nextDisabled}"><a class="page-link" href="${buildPageUrl(currentPage + 1)}">&#8594;</a></li>
    </ul>`;

    adaptPagination();
}

function showLoadingPanel() {
    const panel = document.getElementById('loadingPanel');
    if (panel) panel.style.display = 'flex';
}

function hideLoadingPanel() {
    const panel = document.getElementById('loadingPanel');
    if (panel) panel.style.display = 'none';
}

export async function refreshVacanciesTable(page = 0) {
    showLoadingPanel();

    try {
        const params = new URLSearchParams(window.location.search);
        const keyword = params.get('keyword') ?? '';
        const url = new URL('/api/vacancies/page', window.location.origin);
        url.searchParams.set('page', String(page));
        if (keyword) url.searchParams.set('keyword', keyword);
        params.getAll('actions').forEach(v => url.searchParams.append('actions', v));

        const resp = await fetch(url.toString());
        if (!resp.ok) return;
        const data = await resp.json();

        if (data.cvMatchThresholds) window._cvMatchThresholds = data.cvMatchThresholds;

        const tbody = document.querySelector('tbody');
        tbody.innerHTML = '';
        if (data.jobs.content.length === 0) {
            const tr = document.createElement('tr');
            const colspan = (data.columnVisibility?.Recruiter ?? true) ? 11 : 10;
            tr.innerHTML = `<td colspan="${colspan}" class="text-center text-muted py-4">No vacancies match the current filters</td>`;
            tbody.appendChild(tr);
        } else {
            const preferredHighlightSet = new Set(data.preferredHighlightJobIds || []);
            const preferredTitleJobIds  = new Set(data.preferredTitleJobIds     || []);
            const preferredNames = {
                companies:        new Set(data.preferredCompanyNames   || []),
                locations:        new Set(data.preferredLocationNames  || []),
                skills:           new Set(data.preferredSkillNames     || []),
                excludedLocations: new Set(data.excludedLocationNames  || [])
            };
            const refreshableSources = new Set(data.refreshableSources || []);
            const cvMatchQueuedJobIds = new Set(data.cvMatchQueuedJobIds || []);
            const cvMatchQueueTooltips = data.cvMatchQueueTooltips || {};
            const generatedCvJobIds = new Set(data.generatedCvJobIds || []);
            const errorCvJobIds = new Set(data.errorCvJobIds || []);
            data.jobs.content.forEach(job => tbody.appendChild(renderJobRow(job, preferredHighlightSet, preferredNames, data.columnVisibility, preferredTitleJobIds, null, refreshableSources, cvMatchQueuedJobIds, cvMatchQueueTooltips, generatedCvJobIds, errorCvJobIds)));
            lastRowContext = { preferredHighlightSet, preferredTitleJobIds, preferredNames, columnVisibility: data.columnVisibility, refreshableSources, cvMatchQueuedJobIds, cvMatchQueueTooltips, generatedCvJobIds, errorCvJobIds, preferredTitleNames: data.preferredTitleNames || [] };
        }

        const statsEl = document.getElementById('vacanciesStats');
        if (statsEl) {
            statsEl.innerHTML = `Showing <strong>${data.jobs.content.length}</strong> of <strong>${data.jobs.totalElements}</strong> vacancies`
                + (keyword ? ` for "<strong>${escapeHtml(keyword)}</strong>"` : '');
        }

        rebuildPaginationNav(page, data.jobs.totalPages);
    } finally {
        hideLoadingPanel();
    }
}