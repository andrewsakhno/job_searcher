// API calls

import { escapeHtml, renderJobRow, isScrolledPast } from './utils.js';

// Fire-and-forget: report a failed client request to the server so backend-invisible
// failures (e.g. a fetch that returned a non-ok status) leave a trace on the server.
// Always uses the RAW global fetch to avoid recursing through apiFetch, and swallows
// its own errors so logging can never surface to the user or break the caller.
function reportClientError({method, url, status, message, duration}) {
    fetch('/api/client-log', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({method, url, status, message, duration, page: window.location.pathname})
    }).catch(() => {});
}

// Centralized wrapper around fetch that makes request failures visible: network-level
// throws and non-ok responses are logged to the console and reported to the server,
// while the original Response (or original error) is passed through unchanged so every
// call site keeps behaving exactly as it did with a raw fetch.
export async function apiFetch(url, options) {
    const method = (options && options.method) || 'GET';
    const start = Date.now();
    let response;
    try {
        response = await fetch(url, options);
    } catch (e) {
        const duration = Date.now() - start;
        console.error(`apiFetch network error: ${method} ${url}`, e);
        if (url !== '/api/client-log') {
            reportClientError({method, url, status: 0, message: e.message, duration});
        }
        throw e;
    }
    const duration = Date.now() - start;
    if (!response.ok) {
        console.error(`apiFetch failed: ${method} ${url} -> ${response.status} (${duration}ms)`);
        if (url !== '/api/client-log') {
            reportClientError({method, url, status: response.status, message: response.statusText, duration});
        }
    } else {
        console.debug(`apiFetch ok: ${method} ${url} -> ${response.status} (${duration}ms)`);
    }
    return response;
}

let lastRowContext = typeof window._columnVisibility !== 'undefined'
    ? {
        columnVisibility: window._columnVisibility,
        preferredHighlightSet: new Set(window._preferredHighlightJobIds  || []),
        preferredTitleJobIds:  new Set(window._preferredTitleMatchJobIds || []),
        preferredNames: {
            companies:        new Set(((window._preferredNames || {}).companies        || []).map(v => v.toLowerCase())),
            locations:        new Set(((window._preferredNames || {}).locations        || []).map(v => v.toLowerCase())),
            skills:           new Set((window._preferredNames || {}).skills           || []),
            excludedLocations: new Set(((window._preferredNames || {}).excludedLocations || []).map(v => v.toLowerCase())),
            subSources:       new Set(((window._preferredNames || {}).subSources       || []).map(v => v.toLowerCase()))
        },
        preferredTitleNames: window._preferredTitleNames || [],
        refreshableSources:  new Set(window._refreshableSources || []),
        cvMatchQueuedJobIds: new Set(window._cvMatchQueuedJobIds || []),
        cvMatchQueueTooltips: window._cvMatchQueueTooltips || {},
        generatedCvJobIds:   new Set(window._generatedCvJobIds || []),
        errorCvJobIds:       new Set(window._errorCvJobIds || []),
        atsWarningCvJobIds:  new Set(window._atsWarningCvJobIds || []),
        needsInputCvJobIds:  new Set(window._needsInputCvJobIds || []),
        coverLetterJobIds:            new Set(window._generatedCoverLetterJobIds || []),
        errorCoverLetterJobIds:       new Set(window._errorCoverLetterJobIds || []),
        atsWarningCoverLetterJobIds:  new Set(window._atsWarningCoverLetterJobIds || []),
        appliedCompanies:             new Set(window._appliedCompanies || []),
        deviationQueuedJobIds:        new Set(window._deviationQueuedJobIds || []),
        noFlowJobIds:                 new Set(window._noFlowJobIds || []),
        activeFlowJobIds:             new Set(window._activeFlowJobIds || []),
        brokenFlowJobIds:             new Set(window._brokenFlowJobIds || []),
        brokenFlowStepIndexByJobId:   window._brokenFlowStepIndexByJobId || {}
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
            const resp = await apiFetch('/api/jobs/search-status');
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
        const resp = await apiFetch('/api/jobs/search-status');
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
        const resp = await apiFetch('/api/jobs/search', {method: 'POST'});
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
            apiFetch('/api/jobs/unprocessed'),
            apiFetch('/api/jobs/last-run')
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
        const resp = await apiFetch(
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
    const resp = await apiFetch('/api/jobs/recruiter?jobId=' + encodeURIComponent(jobId), {
        method: 'PATCH',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({recruiter: recruiterName})
    });
    return resp;
}

export async function applyForJob(jobId) {
    const resp = await apiFetch('/api/jobs/apply?jobId=' + encodeURIComponent(jobId), {method: 'PATCH'});
    return resp;
}

export async function dismissJob(jobId) {
    const resp = await apiFetch('/api/jobs/dismiss?jobId=' + encodeURIComponent(jobId), {method: 'POST'});
    return resp;
}

export async function setMarked(jobId, marked) {
    const resp = await apiFetch('/api/jobs/marked?jobId=' + encodeURIComponent(jobId) + '&marked=' + marked, {method: 'PATCH'});
    return resp;
}

export async function clearRecommended(jobId) {
    const resp = await apiFetch('/api/jobs/recommended/clear?jobId=' + encodeURIComponent(jobId), {method: 'PATCH'});
    return resp;
}

export async function startFlow(jobId) {
    const resp = await apiFetch('/api/jobs/flow/start?jobId=' + encodeURIComponent(jobId), {method: 'PATCH'});
    return resp;
}

export async function setFlowStatus(jobId, status) {
    const resp = await apiFetch('/api/jobs/flow/status?jobId=' + encodeURIComponent(jobId) + '&status=' + encodeURIComponent(status), {method: 'PATCH'});
    return resp;
}

export async function refreshSingleJob(jobId, url) {
    const resp = await apiFetch(
        '/api/jobs/refresh?jobId=' + encodeURIComponent(jobId) + '&url=' + encodeURIComponent(url),
        {method: 'POST'}
    );
    return resp;
}

export async function compactVacancies(days) {
    return apiFetch('/api/jobs/compact?days=' + encodeURIComponent(days), {method: 'POST'});
}

export async function purgeArchive(days) {
    return apiFetch('/api/jobs/purge-archive?days=' + encodeURIComponent(days), {method: 'POST'});
}

export async function requestCvMatch(jobId) {
    return apiFetch('/api/jobs/cv-match?jobId=' + encodeURIComponent(jobId), {method: 'POST'});
}

export async function getCvMatchStatus(jobId) {
    const resp = await apiFetch('/api/jobs/cv-match?jobId=' + encodeURIComponent(jobId));
    if (!resp.ok) throw new Error('Status ' + resp.status);
    return resp.json();
}

export async function getCvMatchQueue() {
    const resp = await apiFetch('/api/jobs/cv-match/queue');
    if (!resp.ok) return [];
    return resp.json();
}

export async function clearCvMatch(jobId) {
    const resp = await apiFetch('/api/jobs/cv-match?jobId=' + encodeURIComponent(jobId), {method: 'DELETE'});
    if (!resp.ok) throw new Error('Status ' + resp.status);
}

// Manual analogue of requestCvMatch — scores a pasted vacancy description instead of a stored job
// (the "Check skills" button on the manual CV-generate modal, cv-generate-manual.js). Poll with
// pollCvMatchManual(); the DONE result carries {score, matches, differences, requiredSkills}
// directly (nothing stored server-side).
export async function requestCvMatchManual(description) {
    return apiFetch('/api/jobs/cv-match/manual', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({description})
    });
}

// VectorMatchService's free, LLM-generation-free % match — synchronous throughout (no queue/poll,
// only cached embeddings), structural sibling of requestCvMatch/getCvMatchStatus/clearCvMatch.
export async function requestVectorMatch(jobId) {
    return apiFetch('/api/jobs/cv-match-vector?jobId=' + encodeURIComponent(jobId), {method: 'POST'});
}

export async function getVectorMatchStatus(jobId) {
    const resp = await apiFetch('/api/jobs/cv-match-vector?jobId=' + encodeURIComponent(jobId));
    if (!resp.ok) throw new Error('Status ' + resp.status);
    return resp.json();
}

export async function clearVectorMatch(jobId) {
    const resp = await apiFetch('/api/jobs/cv-match-vector?jobId=' + encodeURIComponent(jobId), {method: 'DELETE'});
    if (!resp.ok) throw new Error('Status ' + resp.status);
}

// Manual analogue — scores a pasted vacancy description (the "vacancy skills" side is approximated
// from the known skills vocabulary literally found in the text, see VectorMatchService#scoreManual).
export async function requestVectorMatchManual(description) {
    return apiFetch('/api/jobs/cv-match-vector/manual', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({description})
    });
}

export async function pollCvMatchManual(id, {intervalMs = 3000} = {}) {
    return pollUntilDone('/api/jobs/cv-match/manual/poll/' + encodeURIComponent(id), {intervalMs});
}

// Retrain helpers — the (bad answer → ideal answer) training-example dataset behind retrain.js.
// captureTrainingExample returns the raw Response (like requestCvMatch) because the caller needs to
// tell 404 "unknown job" from 400 "never scored yet" and show the server's reason instead of a
// generic failure.
export async function captureTrainingExample(jobId) {
    return apiFetch('/api/retrain/examples?jobId=' + encodeURIComponent(jobId), {method: 'POST'});
}

export async function getRetrainExamples() {
    const resp = await apiFetch('/api/retrain/examples');
    if (!resp.ok) return [];
    return resp.json();
}

export async function getRetrainExample(id) {
    const resp = await apiFetch('/api/retrain/examples/' + encodeURIComponent(id));
    if (!resp.ok) throw new Error('Status ' + resp.status);
    return resp.json();
}

// Synchronous on the server (asks Gemini for the ideal answer, several seconds) — no polling:
// resolves with the full detail shape, already `LABELED`. 400 = Gemini unconfigured, 502 = call failed.
export async function labelRetrainExample(id) {
    const resp = await apiFetch('/api/retrain/examples/' + encodeURIComponent(id) + '/label', {method: 'POST'});
    if (!resp.ok) {
        const body = await resp.json().catch(() => ({}));
        throw new Error(body.message || body.error || 'Status ' + resp.status);
    }
    return resp.json();
}

// Only *starts* the run and returns as soon as the script is spawned: `{started: true, exampleCount}`.
// Progress and the final outcome come from getRetrainStatus() polling, never from this response.
// A pre-flight failure (nothing labeled, blank script path) is still 200, with the old
// `{exitCode: -1, error, …}` shape — the run never launched, so nothing will ever be polled for it.
// 409 = a run is already active.
export async function runRetrainExport() {
    const resp = await apiFetch('/api/retrain/run', {method: 'POST'});
    if (!resp.ok) {
        const body = await resp.json().catch(() => ({}));
        throw new Error(body.message || body.error || 'Status ' + resp.status);
    }
    return resp.json();
}

// `{running: false}` when nothing has run since boot, else
// `{running, startedAt, finishedAt, exitCode, error, exampleCount, stdout, stderr}` — stdout/stderr
// are the live output so far while running, the complete output once finished.
export async function getRetrainStatus() {
    const resp = await apiFetch('/api/retrain/status');
    if (!resp.ok) throw new Error('Status ' + resp.status);
    return resp.json();
}

export async function getRetrainConfig() {
    const resp = await apiFetch('/api/retrain-config');
    if (!resp.ok) throw new Error('Status ' + resp.status);
    return resp.json();
}

export async function saveRetrainConfig(scriptPath, outputPath) {
    return apiFetch('/api/retrain-config', {
        method: 'PUT',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({scriptPath, outputPath})
    });
}

export async function requestCvGenerate(jobId, language) {
    return apiFetch('/api/cv-generate', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({jobId, language})
    });
}

// Polls GET /api/cv-generate/poll/{id} until the generation leaves PENDING (LLM generation can
// take minutes behind the rate-limited queue, hence the long timeout).
export async function pollCvGenerate(id, {intervalMs = 3000} = {}) {
    return pollUntilDone('/api/cv-generate/poll/' + encodeURIComponent(id), {intervalMs});
}

export async function getGeneratedCv(jobId) {
    return apiFetch('/api/cv-generate?jobId=' + encodeURIComponent(jobId));
}

export async function answerClarifications(jobId, language, answers) {
    return apiFetch('/api/cv-generate/answer-clarifications', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({jobId, language, answers})
    });
}

export async function getClarificationHistory(jobId) {
    return apiFetch('/api/cv-generate/clarification-history?jobId=' + encodeURIComponent(jobId));
}

export async function deleteGeneratedCv(jobId) {
    return apiFetch('/api/cv-generate?jobId=' + encodeURIComponent(jobId), {method: 'DELETE'});
}

// Manual analogue of requestCvGenerate — generates a tailored CV from a pasted vacancy
// description instead of a stored job. Poll the returned id with pollCvGenerate(); the DONE
// result carries {contentJson, html} directly (no jobId, nothing stored server-side).
export async function requestCvGenerateManual(description, language) {
    return apiFetch('/api/cv-generate/manual', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({description, language})
    });
}

export async function downloadManualCvPdf(contentJson) {
    return apiFetch('/api/cv-generate/manual/pdf', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({contentJson})
    });
}

// Looks up a previously generated result for this exact (description, language) pair — 200
// {contentJson, html} if cached, 404 if not. Lets the manual-generate modal skip the LLM
// rate-limit queue entirely when re-opened with unchanged pasted text.
export async function getCachedManualCv(description, language) {
    return apiFetch('/api/cv-generate/manual/cached', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({description, language})
    });
}

// Deletes the cached result for this (description, language) pair — called alongside clearing the
// pasted text so a stale cached CV doesn't outlive the text it was generated from.
export async function clearCachedManualCv(description, language) {
    return apiFetch('/api/cv-generate/manual/cached', {
        method: 'DELETE',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({description, language})
    });
}

// Cover-letter generation — structural twin of the CV-generate helpers above.
export async function requestCoverLetter(jobId, language) {
    return apiFetch('/api/cover-letter', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({jobId, language})
    });
}

// Polls GET /api/cover-letter/poll/{id} until the generation leaves PENDING (same long timeout as
// pollCvGenerate — generation waits behind the shared rate-limited queue).
export async function pollCoverLetter(id, {intervalMs = 3000} = {}) {
    return pollUntilDone('/api/cover-letter/poll/' + encodeURIComponent(id), {intervalMs});
}

// Manual analogue of the cover-letter helpers — generates a cover letter from a pasted vacancy
// description instead of a stored job; poll the returned id with the same pollCoverLetter().
export async function requestCoverLetterManual(description, language) {
    return apiFetch('/api/cover-letter/manual', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({description, language})
    });
}

export async function downloadManualCoverLetterPdf(contentJson) {
    return apiFetch('/api/cover-letter/manual/pdf', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({contentJson})
    });
}

// Looks up a previously generated cover letter for this exact (description, language) pair — 200
// {contentJson, html} if cached, 404 if not. Lets the manual-generate preview modal restore a
// cover letter it already generated for the current pasted text on reopen.
export async function getCachedManualCoverLetter(description, language) {
    return apiFetch('/api/cover-letter/manual/cached', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({description, language})
    });
}

// Deletes the cached cover letter for this (description, language) pair — called alongside clearing
// the pasted text so a stale cached cover letter doesn't outlive the text it was generated from.
export async function clearCachedManualCoverLetter(description, language) {
    return apiFetch('/api/cover-letter/manual/cached', {
        method: 'DELETE',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({description, language})
    });
}

export async function getGeneratedCoverLetter(jobId) {
    return apiFetch('/api/cover-letter?jobId=' + encodeURIComponent(jobId));
}

export async function deleteGeneratedCoverLetter(jobId) {
    return apiFetch('/api/cover-letter?jobId=' + encodeURIComponent(jobId), {method: 'DELETE'});
}

// Knowledge-bank capture from the CV-match modal's "interview me about this skill" widget.
// The suggestion is a pure UX convenience (prefills the Project field), so it degrades to
// {project: null} on any failure rather than throwing and blocking the dialog from opening.
export async function suggestKnowledgeBankProject(skill) {
    const resp = await apiFetch('/api/knowledge-bank/suggest-project?skill=' + encodeURIComponent(skill));
    if (!resp.ok) return {project: null};
    return resp.json();
}

// Lower-cased skill names already in the knowledge bank — lets the CV-match modal fill in a skill's
// pill solid instead of outlined once it's already covered. Degrades to an empty list on failure so a
// transient error just leaves every pill outlined rather than blocking the modal.
export async function getKnownKnowledgeBankSkills() {
    const resp = await apiFetch('/api/knowledge-bank/known-skills');
    if (!resp.ok) return [];
    const data = await resp.json();
    return data.skills || [];
}

// Returns the raw Response (like requestCvMatch) so the caller can surface the server's own
// validation message on a 400 instead of a generic failure. projectId is a best-effort hint
// (CandidateProject.id, may be null for a free-text "Other" project) — never authoritative, see
// CandidateProjectManager#findAllOrdered's staleness caveat.
export async function submitKnowledgeBankInterview(jobId, skill, project, projectId, description) {
    return apiFetch('/api/knowledge-bank/interview', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({jobId, skill, project, projectId, description})
    });
}

// MANUAL-source knowledge-bank capture (source=MANUAL, no jobId) — upserts by (project, skill).
// Used by profile.js's Skill Gap tab "Add skill" button and by the unmatched-skill pills on the
// manual CV-generate modal (cv-generate-manual.js), where there is no jobId to key an `interview`
// row by. Same DRAFT -> AI-assistant-dialogue lifecycle as the interview widget, except fromGap:true
// (Skill Gap tab only) stores the row as GAP instead of DRAFT.
export async function upsertKnowledgeBankEntry(project, skill, description, fromGap = false) {
    return apiFetch('/api/knowledge-bank', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({project, skill, description, fromGap})
    });
}

// Step 1 of the "Combine" bulk action: enqueues an LLM merge preview for 2+ entries under `skill`
// (returns {id} to poll, or {error} on a validation 400 — e.g. a skill name containing spaces). Nothing
// is written yet. Poll the returned id with pollGeminiRequest(`/api/knowledge-bank/combine/poll/${id}`)
// — the DONE result carries {mergedText}. Pass that (as-is or edited) to confirmCombineKnowledgeBankEntries.
export async function previewCombineKnowledgeBankEntries(ids, skill) {
    const resp = await apiFetch('/api/knowledge-bank/combine/preview', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({ids, skill})
    });
    return await resp.json();
}

// Step 2 of the "Combine" bulk action: synchronous, no LLM call — files `text` (the merge preview,
// possibly edited by the candidate) under `skill` for the same `ids`. Returns the new combined entry's
// {id, project, skill, description}, or {error} on a validation 400.
export async function confirmCombineKnowledgeBankEntries(ids, skill, text) {
    const resp = await apiFetch('/api/knowledge-bank/combine/confirm', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({ids, skill, text})
    });
    return await resp.json();
}

// Flips one DEPRECATED (combined-away) row back to CONFIRMED.
export async function revertKnowledgeBankEntry(id) {
    return apiFetch(`/api/knowledge-bank/${encodeURIComponent(id)}/revert`, {method: 'POST'});
}

// Renames one entry's skill (backs the Knowledge Bank table's clickable skill pill). The server also
// sweeps the Master CV text for leftover mentions of the old name, same as "Combine" already does.
export async function renameKnowledgeBankSkill(id, skill) {
    return apiFetch(`/api/knowledge-bank/${encodeURIComponent(id)}/skill`, {
        method: 'PUT',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({skill})
    });
}

// The candidate's parsed-from-master-CV project catalog ({id, label} pairs), backing the "Project"
// dropdown on the Knowledge Bank UI. Degrades to an empty list on failure — the caller falls back
// to just the "Other" manual-entry option rather than blocking.
export async function getCandidateProjects() {
    const resp = await apiFetch('/api/candidate-projects');
    if (!resp.ok) return {projects: []};
    return resp.json();
}

// Knowledge-bank "AI assistant" dialogue widget (KnowledgeBankDialogueController).
export async function getPendingKnowledgeBankDrafts() {
    const resp = await apiFetch('/api/knowledge-bank/pending');
    if (!resp.ok) return {drafts: [], count: 0};
    return resp.json();
}

export async function enqueueKbDialogueTurn(entryId, answer, skipped) {
    return apiFetch('/api/knowledge-bank/dialogue/turn', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({entryId, answer, skipped})
    });
}

// Poll the returned id with pollGeminiRequest(`/api/knowledge-bank/dialogue/poll/${id}`,
// {intervalMs: 3000}) — same shared rate-limited-queue latency as CV generation, so it never
// gives up client-side (see pollUntilDone).

export async function confirmKbDialogueDraft(entryId, finalText) {
    return apiFetch('/api/knowledge-bank/dialogue/confirm', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({entryId, finalText})
    });
}

// The candidate's "skip this whole interview" action — marks the draft SKIPPED, which drops it from
// the widget's queue and permanently excludes it from CV-generation prompts (no un-skip; only delete).
export async function skipKbDialogueDraft(entryId) {
    return apiFetch('/api/knowledge-bank/dialogue/skip', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({entryId})
    });
}

export async function requestVacancyDeviation(jobId) {
    return apiFetch('/api/jobs/vacancy-deviation?jobId=' + encodeURIComponent(jobId), {method: 'POST'});
}

export async function getVacancyDeviationStatus(jobId) {
    const resp = await apiFetch('/api/jobs/vacancy-deviation?jobId=' + encodeURIComponent(jobId));
    if (!resp.ok) throw new Error('Status ' + resp.status);
    return resp.json();
}

export async function getVacancyDeviationQueue() {
    const resp = await apiFetch('/api/jobs/vacancy-deviation/queue');
    if (!resp.ok) return [];
    return resp.json();
}

export async function lookupSkill(name) {
    const resp = await apiFetch('/api/skills/lookup?name=' + encodeURIComponent(name));
    if (!resp.ok) return {exists: false, notSkill: false};
    return resp.json();
}

export async function markSkillNotSkill(name) {
    return apiFetch('/api/skills/not-skill?name=' + encodeURIComponent(name), {method: 'POST'});
}

export async function clearVacancyDeviation(jobId) {
    const resp = await apiFetch('/api/jobs/vacancy-deviation?jobId=' + encodeURIComponent(jobId), {method: 'DELETE'});
    if (!resp.ok) throw new Error('Status ' + resp.status);
}

export async function requestFbPostSummary(id) {
    return apiFetch(`/api/fbgroups/${id}/summarize`, {method: 'POST'});
}

export async function getFbPostSummaryStatus(id) {
    const resp = await apiFetch(`/api/fbgroups/${id}/summarize`);
    if (!resp.ok) throw new Error('Status ' + resp.status);
    return resp.json();
}

export async function clearFbPostSummary(id) {
    const resp = await apiFetch(`/api/fbgroups/${id}/summarize`, {method: 'DELETE'});
    if (!resp.ok) throw new Error('Status ' + resp.status);
}

export async function requestFbPostRelevance(id) {
    return apiFetch(`/api/fbgroups/${id}/relevance`, {method: 'POST'});
}

export async function getFbPostRelevanceStatus(id) {
    const resp = await apiFetch(`/api/fbgroups/${id}/relevance`);
    if (!resp.ok) throw new Error('Status ' + resp.status);
    return resp.json();
}

export async function clearFbPostRelevance(id) {
    const resp = await apiFetch(`/api/fbgroups/${id}/relevance`, {method: 'DELETE'});
    if (!resp.ok) throw new Error('Status ' + resp.status);
}

export async function getFbQueueStatus() {
    const resp = await apiFetch('/api/fbgroups/queue-status');
    if (!resp.ok) throw new Error('Status ' + resp.status);
    return resp.json();
}

export async function fetchFbTopicTags() {
    const resp = await apiFetch('/api/fbgroups/topics');
    if (!resp.ok) throw new Error('Status ' + resp.status);
    return resp.json();
}

export async function addFbTopicTag(text, positive, postText) {
    const resp = await apiFetch('/api/fbgroups/topics', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({text, positive, postText})
    });
    if (!resp.ok) throw new Error('Status ' + resp.status);
    return resp.json();
}

export async function deleteFbTopicTag(id) {
    const resp = await apiFetch(`/api/fbgroups/topics/${id}`, {method: 'DELETE'});
    if (!resp.ok) throw new Error('Status ' + resp.status);
}

export async function getCvMatchRateLimitStatus() {
    const resp = await apiFetch('/api/jobs/cv-match/rate-limit-status');
    if (!resp.ok) return {exhausted: false, untilEpochMillis: 0};
    return resp.json();
}

export async function getActiveLlmProvider() {
    const resp = await apiFetch('/api/llm-config/status');
    if (!resp.ok) return 'GEMINI';
    const data = await resp.json();
    return data.activeProvider || 'GEMINI';
}

export async function setActiveLlmProvider(provider) {
    return apiFetch('/api/llm-config/active', {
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
    apiFetch(`/api/properties/filter-state/${encodeURIComponent(param)}`, {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({value})
    }).catch(() => {});
}

async function clearFilterState(param) {
    await apiFetch(`/api/properties/filter-state/${encodeURIComponent(param)}`, {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({value: ''})
    }).catch(() => {});
}

export async function fetchTranslatePrompts() {
    const resp = await apiFetch('/api/translate/prompts');
    return await resp.json();
}

// Generic poller for the async task-registry endpoints backed by RateLimiterService's persisted
// queue (or an equivalent durable server-side job): every such request survives a restart and is
// retried there until it succeeds or a non-retryable failure is recorded, so there is no client-side
// timeout to guess — a slow model or a long backlog just takes as long as it takes. Same philosophy
// as subscribeTranslateResult's SSE stream, just as a plain awaited poll for callers that don't need
// a callback. `isDone` defaults to the shared `{status: 'PENDING'|'DONE'|'FAILED'|...}` shape used by
// every persisted-queue endpoint; pass a different predicate for endpoints with their own shape.
export async function pollUntilDone(url, {intervalMs = 3000, isDone = d => d.status !== 'PENDING'} = {}) {
    while (true) {
        const resp = await apiFetch(url);
        const data = await resp.json().catch(() => ({}));
        if (isDone(data)) return data;
        await new Promise(r => setTimeout(r, intervalMs));
    }
}

// Polls a `{status: 'PENDING'|'DONE'|'FAILED', ...}` endpoint (the persisted Gemini request
// queue) until the request leaves PENDING, then returns the final body as-is.
export async function pollGeminiRequest(statusUrl, {intervalMs = 1000} = {}) {
    return pollUntilDone(statusUrl, {intervalMs});
}

export async function translateText(text, promptKey) {
    const resp = await apiFetch('/api/translate', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({text, promptKey})
    });
    const data = await resp.json();
    if (!resp.ok) return data;
    return await pollGeminiRequest(`/api/translate/${data.id}`);
}

// Subscribes to the SSE push for a persisted /api/translate/{id} result (TranslateController#streamTranslate).
// Same never-gives-up philosophy as pollGeminiRequest/pollUntilDone, pushed instead of polled: the
// backend request keeps running (and survives a restart) whether or not anyone is listening, so a
// slow local model just takes as long as it takes. If the connection drops (e.g. the server restarts
// mid-translation), EventSource auto-reconnects and the backend re-subscribes against the same
// still-persisted queue row — nothing to do here besides letting it retry. Calls onResult(data) once,
// then closes the stream.
export function subscribeTranslateResult(id, onResult) {
    const source = new EventSource(`/api/translate/${id}/stream`);
    source.addEventListener('result', (e) => {
        source.close();
        onResult(JSON.parse(e.data));
    });
    source.onerror = () => {
        // EventSource auto-reconnects; nothing to do here besides letting the wait continue.
    };
    return source;
}

export async function loadNotes() {
    const resp = await apiFetch('/api/notes');
    return await resp.json();
}

export async function saveNote(noteId, text, width, height) {
    if (noteId) {
        return await apiFetch(`/api/notes/${noteId}`, {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({text, width, height})
        });
    } else {
        return await apiFetch('/api/notes', {
            method: 'POST',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({text, width, height})
        });
    }
}

export async function deleteNote(noteId) {
    const resp = await apiFetch(`/api/notes/${noteId}`, {method: 'DELETE'});
    return resp;
}

// Chrome extension field-mapping store (ExtensionApiController) — backs the Profile page's
// "Fields mapping" tab. Rows are normally created by the extension's side panel; this tab is a
// read/rename/delete view onto the same table.
export async function getExtensionSites() {
    const resp = await apiFetch('/api/extension/sites');
    if (!resp.ok) return [];
    return resp.json();
}

export async function getExtensionSelectors(domain) {
    const resp = await apiFetch('/api/extension/selectors?domain=' + encodeURIComponent(domain));
    if (!resp.ok) return [];
    return resp.json();
}

export async function renameExtensionSelector(id, label) {
    return apiFetch('/api/extension/selectors/' + encodeURIComponent(id), {
        method: 'PATCH',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({label})
    });
}

export async function deleteExtensionSelector(id) {
    return apiFetch('/api/extension/selectors/' + encodeURIComponent(id), {method: 'DELETE'});
}

/** Recent LinkedIn agent activity (LinkedinBotLog) — backs the Profile page's "LinkedIn Agent" tab. */
export async function getLinkedinBotLogs(limit = 50) {
    const resp = await apiFetch('/api/extension/linkedin-chat/bot-logs?limit=' + encodeURIComponent(limit));
    if (!resp.ok) return [];
    return resp.json();
}

/** Every managed LinkedIn contact, most recently active first — left-hand list of the Profile page's chat view. */
export async function getLinkedinManagedContacts() {
    const resp = await apiFetch('/api/extension/linkedin-chat/managed-contacts');
    if (!resp.ok) return [];
    return resp.json();
}

/** Full durable transcript for one managed contact's thread, oldest first. */
export async function getLinkedinChatHistory(threadId) {
    const resp = await apiFetch('/api/extension/linkedin-chat/history?threadId=' + encodeURIComponent(threadId));
    if (!resp.ok) return [];
    return resp.json();
}

/** Sends a message (text and/or attachments) into a LinkedIn thread via the extension's side panel — the web-side counterpart to the chat_send_message MCP tool. attachments: [{fileName, contentType, dataBase64}]. Requires the side panel to be open in Chrome with this thread's messaging tab open. */
export async function sendLinkedinChatMessage(threadId, text, attachments) {
    const resp = await apiFetch('/api/extension/linkedin-chat/send', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({threadId, text, attachments})
    });
    if (!resp.ok) return {sent: false, error: 'Request rejected (status ' + resp.status + ')'};
    return resp.json();
}

/** Candidate marks (or un-marks) a still-unsent draft "don't send this" — the chrome-extension excludes it from every send path once cancelled=true. */
export async function setLinkedinDraftCancelled(readyDraftId, cancelled) {
    return apiFetch('/api/extension/linkedin-chat/ready-drafts/' + encodeURIComponent(readyDraftId) + '/cancel', {
        method: 'PATCH',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({cancelled})
    });
}

/** Auto-send settings for background-driven LinkedIn drafts (Auto-Check timeout/toggle, managed/current-user delay). */
export async function getLinkedinAutoSendSettings() {
    const resp = await apiFetch('/api/extension/linkedin-chat/auto-send-settings');
    if (!resp.ok) return {};
    return resp.json();
}

/** Seconds a background-drafted ("Current user"/managed) reply sits in the compose box before auto-send, unless cancelled. */
export async function saveLinkedinManagedAutoSendDelay(seconds) {
    return apiFetch('/api/extension/linkedin-chat/managed-auto-send-delay', {
        method: 'PUT',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({seconds})
    });
}

/** Removes a managed contact AND its full chat history — irreversible. */
export async function deleteLinkedinManagedContact(threadId) {
    return apiFetch('/api/extension/linkedin-chat/managed-contacts/' + encodeURIComponent(threadId), {method: 'DELETE'});
}

/** Candidate-curated key:value facts about a contact — see the LinkedIn Agent pill's tag button. */
export async function getLinkedinContactClassifications(threadId) {
    const resp = await apiFetch('/api/extension/linkedin-chat/classifications?threadId=' + encodeURIComponent(threadId));
    if (!resp.ok) return [];
    return resp.json();
}

export async function saveLinkedinContactClassification(threadId, key, value) {
    return apiFetch('/api/extension/linkedin-chat/classifications', {
        method: 'PUT',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({threadId, key, value})
    });
}

export async function deleteLinkedinContactClassification(threadId, key) {
    return apiFetch('/api/extension/linkedin-chat/classifications?threadId=' + encodeURIComponent(threadId) + '&key=' + encodeURIComponent(key), {method: 'DELETE'});
}

/** LLM-generated, candidate-editable gist of a managed contact's transcript — the "summarize" widget on the LinkedIn Agent pill. Async request-reply, same shape as the FB post summarize widget above. */
export async function requestLinkedinContactSummary(threadId) {
    return apiFetch('/api/extension/linkedin-chat/summary', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({threadId})
    });
}

export async function getLinkedinContactSummaryStatus(threadId) {
    const resp = await apiFetch('/api/extension/linkedin-chat/summary?threadId=' + encodeURIComponent(threadId));
    if (!resp.ok) throw new Error('Status ' + resp.status);
    return resp.json();
}

/** Task-registry poll for the summarize widget above — endpoint's done-marker is {@code queued: false}, not the shared {@code status} shape, hence the custom isDone. */
export async function pollLinkedinContactSummary(threadId, {intervalMs = 2000} = {}) {
    return pollUntilDone('/api/extension/linkedin-chat/summary?threadId=' + encodeURIComponent(threadId), {
        intervalMs,
        isDone: d => !d.queued
    });
}

export async function saveLinkedinContactSummary(threadId, summary) {
    return apiFetch('/api/extension/linkedin-chat/summary', {
        method: 'PUT',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({threadId, summary})
    });
}

export async function clearLinkedinContactSummary(threadId) {
    return apiFetch('/api/extension/linkedin-chat/summary?threadId=' + encodeURIComponent(threadId), {method: 'DELETE'});
}

// Candidate-authored free-text snippets (MarkupApiController) — backs the Profile page's "Markup" tab.
export async function getMarkups() {
    const resp = await apiFetch('/api/markup');
    if (!resp.ok) return [];
    return resp.json();
}

export async function updateMarkup(id, text, macro) {
    return apiFetch('/api/markup/' + encodeURIComponent(id), {
        method: 'PUT',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({text, macro: macro || ''})
    });
}

export async function deleteMarkup(id) {
    return apiFetch('/api/markup/' + encodeURIComponent(id), {method: 'DELETE'});
}

/** Macro names available to assign to a Markup (MarkupMacroService, `markup-macros/*.groovy`). */
export async function getMarkupMacros() {
    const resp = await apiFetch('/api/markup/macros');
    if (!resp.ok) return [];
    return resp.json();
}

export async function fetchVacanciesPage(pageNum) {
    const url = new URL('/api/vacancies/page', window.location.origin);
    url.searchParams.set('page', pageNum.toString());
    url.searchParams.set('noFilters', 'true');
    const resp = await apiFetch(url.toString());
    if (!resp.ok) throw new Error('Failed to fetch');
    const data = await resp.json();
    console.debug('[vacancies] fetchVacanciesPage: received page', pageNum, 'jobs=', data.jobs.content.length);
    return data;
}

export { persistFilterState, clearFilterState };

export async function getFilterState(name) {
    const resp = await apiFetch(`/api/properties/filter-state/${encodeURIComponent(name)}`);
    if (!resp.ok) return [];
    const data = await resp.json();
    console.debug('[vacancies] getFilterState: received', name, data);
    return data;
}

export async function addFilterValue(name, value, preferred) {
    await apiFetch(`/api/properties/filter-state/${encodeURIComponent(name)}`, {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({value, preferred: preferred ? 'true' : 'false'})
    });
}

export async function removeFilterValue(name, value) {
    await apiFetch(`/api/properties/filter-state/${encodeURIComponent(name)}/${encodeURIComponent(value)}`, {
        method: 'DELETE'
    });
}

// Infinite-scroll state for the /vacancies table — tracks which page was loaded last so
// loadMoreVacanciesIfNeeded() knows whether there's anything left to fetch.
let scrollState = {page: 0, totalPages: 1, loading: false};

function setScrollState(page, totalPages) {
    scrollState = {page, totalPages, loading: false};
    updateScrollStatus();
}

function updateScrollStatus() {
    const el = document.getElementById('infiniteScrollStatus');
    if (!el) return;
    if (scrollState.loading) {
        el.textContent = 'Loading more vacancies…';
        el.style.display = 'block';
    } else {
        el.style.display = 'none';
        el.textContent = '';
    }
}

// Pulls every per-job-page lookup set (preferred highlights, CV/cover-letter status, etc.) off a
// /api/vacancies/page response into the shape renderJobRow() expects. Shared by the initial render
// and infinite-scroll appends so both stay in sync with the response shape.
function extractRowContextSets(data) {
    return {
        preferredHighlightSet: new Set(data.preferredHighlightJobIds || []),
        preferredTitleJobIds:  new Set(data.preferredTitleJobIds     || []),
        preferredNames: {
            companies:        new Set((data.preferredCompanyNames   || []).map(v => v.toLowerCase())),
            locations:        new Set((data.preferredLocationNames  || []).map(v => v.toLowerCase())),
            skills:           new Set(data.preferredSkillNames     || []),
            excludedLocations: new Set((data.excludedLocationNames  || []).map(v => v.toLowerCase())),
            subSources:       new Set((data.preferredSubSourceNames || []).map(v => v.toLowerCase()))
        },
        preferredTitleNames: data.preferredTitleNames || [],
        columnVisibility: data.columnVisibility,
        refreshableSources:  new Set(data.refreshableSources || []),
        cvMatchQueuedJobIds: new Set(data.cvMatchQueuedJobIds || []),
        cvMatchQueueTooltips: data.cvMatchQueueTooltips || {},
        generatedCvJobIds:   new Set(data.generatedCvJobIds || []),
        errorCvJobIds:       new Set(data.errorCvJobIds || []),
        atsWarningCvJobIds:  new Set(data.atsWarningCvJobIds || []),
        needsInputCvJobIds:  new Set(data.needsInputCvJobIds || []),
        coverLetterJobIds:            new Set(data.generatedCoverLetterJobIds || []),
        errorCoverLetterJobIds:       new Set(data.errorCoverLetterJobIds || []),
        atsWarningCoverLetterJobIds:  new Set(data.atsWarningCoverLetterJobIds || []),
        appliedCompanies:             new Set(data.appliedCompanies || []),
        deviationQueuedJobIds:        new Set(data.deviationQueuedJobIds || []),
        noFlowJobIds:                 new Set(data.noFlowJobIds || []),
        activeFlowJobIds:             new Set(data.activeFlowJobIds || []),
        brokenFlowJobIds:             new Set(data.brokenFlowJobIds || []),
        brokenFlowStepIndexByJobId:   data.brokenFlowStepIndexByJobId || {}
    };
}

function appendJobRows(tbody, jobs, ctx, columnVisibility) {
    for (const job of jobs) {
        try {
            tbody.appendChild(renderJobRow(job, ctx.preferredHighlightSet, ctx.preferredNames, columnVisibility,
                ctx.preferredTitleJobIds, null, ctx.refreshableSources, ctx.cvMatchQueuedJobIds, ctx.cvMatchQueueTooltips,
                ctx.generatedCvJobIds, ctx.errorCvJobIds, ctx.atsWarningCvJobIds, ctx.needsInputCvJobIds,
                ctx.coverLetterJobIds, ctx.errorCoverLetterJobIds, ctx.atsWarningCoverLetterJobIds,
                ctx.appliedCompanies, ctx.deviationQueuedJobIds, ctx.noFlowJobIds,
                ctx.activeFlowJobIds, ctx.brokenFlowJobIds, ctx.brokenFlowStepIndexByJobId));
            document.dispatchEvent(new CustomEvent('job-row-rendered', {detail: {jobId: job.jobId}}));
        } catch (e) {
            console.error('[vacancies] renderJobRow failed for job', job.jobId, e);
        }
    }
}

function buildVacanciesPageUrl(page) {
    const params = new URLSearchParams(window.location.search);
    const keyword = params.get('keyword') ?? '';
    const url = new URL('/api/vacancies/page', window.location.origin);
    url.searchParams.set('page', String(page));
    if (keyword) url.searchParams.set('keyword', keyword);
    params.getAll('actions').forEach(v => url.searchParams.append('actions', v));
    return url;
}

// Reads the server-rendered page's pagination state (vacancies.html renders page 0 directly via
// Thymeleaf) so infinite scroll knows where to resume without an extra fetch on load.
export function initScrollStateFromDom() {
    const container = document.getElementById('vacanciesTable');
    if (!container) return;
    const page = parseInt(container.dataset.currentPage ?? '0', 10) || 0;
    const totalPages = parseInt(container.dataset.totalPages ?? '1', 10) || 1;
    setScrollState(page, totalPages);
}

// Called on every scroll of #vacanciesTable; fetches and appends the next 20 vacancies once the
// user has scrolled past 80% of the currently loaded content.
export async function loadMoreVacanciesIfNeeded() {
    if (scrollState.loading) return;
    if (scrollState.page + 1 >= scrollState.totalPages) return;
    if (!isScrolledPast(document.getElementById('vacanciesTable'))) return;

    scrollState.loading = true;
    updateScrollStatus();
    const nextPage = scrollState.page + 1;
    const start = Date.now();
    try {
        const resp = await apiFetch(buildVacanciesPageUrl(nextPage).toString());
        if (!resp.ok) return;
        const data = await resp.json();
        if (data.cvMatchThresholds) window._cvMatchThresholds = data.cvMatchThresholds;

        const tbody = document.getElementById('vacanciesTableBody');
        const ctx = extractRowContextSets(data);
        appendJobRows(tbody, data.jobs.content, ctx, data.columnVisibility);
        lastRowContext = ctx;

        scrollState.page = nextPage;
        scrollState.totalPages = data.jobs.totalPages;

        const statsEl = document.getElementById('vacanciesStats');
        if (statsEl) {
            const shownCount = tbody.querySelectorAll('tr[id]').length;
            const params = new URLSearchParams(window.location.search);
            const keyword = params.get('keyword') ?? '';
            statsEl.innerHTML = `Showing <strong>${shownCount}</strong> of <strong>${data.jobs.totalElements}</strong> vacancies`
                + (keyword ? ` for "<strong>${escapeHtml(keyword)}</strong>"` : '');
        }
    } catch (e) {
        console.error('[vacancies] loadMoreVacanciesIfNeeded failed', e);
        reportClientError({method: 'GET', url: '/api/vacancies/page', status: 0, message: e.message, duration: Date.now() - start});
    } finally {
        scrollState.loading = false;
        updateScrollStatus();
    }
}

function showLoadingPanel() {
    const panel = document.getElementById('loadingPanel');
    if (panel) panel.style.display = 'flex';
}

function hideLoadingPanel() {
    const panel = document.getElementById('loadingPanel');
    if (panel) panel.style.display = 'none';
}

// Full reset of the vacancies table (filters changed, manual refresh, archiving). Always starts
// from `page` and re-arms infinite scroll from there — further pages are appended by
// loadMoreVacanciesIfNeeded() as the user scrolls, instead of separate pagination links.
export async function refreshVacanciesTable(page = 0) {
    showLoadingPanel();

    const start = Date.now();
    try {
        const params = new URLSearchParams(window.location.search);
        const keyword = params.get('keyword') ?? '';
        const url = buildVacanciesPageUrl(page);

        console.debug('[vacancies] refreshVacanciesTable: fetching', url.toString());
        const resp = await apiFetch(url.toString());
        if (!resp.ok) return;
        const data = await resp.json();
        console.debug('[vacancies] refreshVacanciesTable: response', resp.status, 'jobs=', data.jobs.content.length, 'jobIds=', data.jobs.content.map(j => j.jobId));

        if (data.cvMatchThresholds) window._cvMatchThresholds = data.cvMatchThresholds;

        const tbody = document.getElementById('vacanciesTableBody');
        tbody.innerHTML = '';
        if (data.jobs.content.length === 0) {
            const tr = document.createElement('tr');
            const colspan = (data.columnVisibility?.Recruiter ?? true) ? 11 : 10;
            tr.innerHTML = `<td colspan="${colspan}" class="text-center text-muted py-4">No vacancies match the current filters</td>`;
            tbody.appendChild(tr);
        } else {
            const ctx = extractRowContextSets(data);
            appendJobRows(tbody, data.jobs.content, ctx, data.columnVisibility);
            lastRowContext = ctx;
        }

        const statsEl = document.getElementById('vacanciesStats');
        if (statsEl) {
            statsEl.innerHTML = `Showing <strong>${data.jobs.content.length}</strong> of <strong>${data.jobs.totalElements}</strong> vacancies`
                + (keyword ? ` for "<strong>${escapeHtml(keyword)}</strong>"` : '');
        }

        setScrollState(page, data.jobs.totalPages);
        console.debug('[vacancies] refreshVacanciesTable: render complete for page', page);
    } catch (e) {
        console.error('[vacancies] refreshVacanciesTable failed', e);
        reportClientError({method: 'GET', url: '/api/vacancies/page', status: 0, message: e.message, duration: Date.now() - start});
    } finally {
        hideLoadingPanel();
    }
}