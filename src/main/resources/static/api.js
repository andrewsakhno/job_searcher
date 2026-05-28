// API calls

export async function triggerSearch() {
    const btn = document.getElementById('searchBtn');
    const spinner = document.getElementById('searchSpinner');
    const status = document.getElementById('searchStatus');
    const since = Date.now();

    btn.disabled = true;
    spinner.classList.remove('d-none');
    status.textContent = 'Searching...';
    status.className = 'small text-warning';

    try {
        const resp = await fetch('/api/jobs/search', {method: 'POST'});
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
        setTimeout(() => window.location.reload(), 1000);
    } catch (e) {
        status.textContent = 'Error: ' + e.message;
        status.className = 'small text-danger';
        btn.disabled = false;
        spinner.classList.add('d-none');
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
    el.classList.remove('d-flex');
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
    params.getAll('sources').forEach(v => colParams.append('sources', v));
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

export async function translateText(text, promptKey) {
    const resp = await fetch('/api/translate', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({text, promptKey})
    });
    return await resp.json();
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