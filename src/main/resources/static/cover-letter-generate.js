// Per-row "Cover letter" button in the Actions column of /vacancies — structural twin of
// cv-generate.js (see that file for the full flow description).
//
// Not generated yet  → language-select modal → POST /api/cover-letter → poll until DONE/FAILED.
// Already generated  → preview modal (iframe /cover-letter/html) with "Скачать PDF" and
//                      "Очистить" (DELETE /api/cover-letter) buttons.
// Last attempt failed → red/warning button; preview modal shows the stored error page, no PDF
//                      link, plus a retry button. Server only persists the error state when the
//                      vacancy has no working cover letter yet (see markErrorIfAbsent).
//
// The generated/error state source of truth for rendering is lastRowContext.coverLetterJobIds /
// .errorCoverLetterJobIds (seeded from window._generatedCoverLetterJobIds / _errorCoverLetterJobIds,
// refreshed by every table reload); this module mutates those same Sets so re-rendered rows keep
// the correct button state without a full reload.

import { requestCoverLetter, pollCoverLetter, deleteGeneratedCoverLetter, getGeneratedCoverLetter, getLastRowContext } from './api.js';
import { escapeAttr } from './utils.js';

const LANGUAGES = ['English', 'Polish', 'Russian', 'Ukrainian'];

// jobIds with a generation currently in flight, client-side only — but recovered on reload (see
// recoverInFlightGenerations below) from window._generatingCoverLetterJobIds, which the server
// derives from the durable llm_processing_queue table, so the spinner and its recovery poll
// survive a page reload instead of silently reverting to "Generate cover letter".
const generating = new Set();

function generatedSet() {
    return getLastRowContext()?.coverLetterJobIds ?? new Set(window._generatedCoverLetterJobIds || []);
}

function errorSet() {
    return getLastRowContext()?.errorCoverLetterJobIds ?? new Set(window._errorCoverLetterJobIds || []);
}

// jobIds of generated cover letters whose rendered PDF tripped the passive readability check (still
// a real, downloadable letter). Subset of generatedSet(); drives the amber button + warning banner.
function atsWarningSet() {
    return getLastRowContext()?.atsWarningCoverLetterJobIds ?? new Set(window._atsWarningCoverLetterJobIds || []);
}

function findBtn(jobId) {
    return document.getElementById('row-' + jobId)?.querySelector('.cover-letter-btn') ?? null;
}

function setBtnState(jobId, state) { // 'none' | 'generating' | 'generated' | 'ats-warning' | 'error'
    const btn = findBtn(jobId);
    if (!btn) return;
    btn.classList.remove('btn-info', 'btn-outline-secondary', 'btn-danger', 'btn-warning');
    btn.disabled = false;
    if (state === 'generating') {
        btn.classList.add('btn-outline-secondary');
        btn.disabled = true;
        btn.innerHTML = '<span class="spinner-border spinner-border-sm"></span>';
        btn.title = 'Generating cover letter…';
    } else if (state === 'generated' || state === 'ats-warning') {
        const warn = state === 'ats-warning';
        btn.classList.add(warn ? 'btn-warning' : 'btn-info');
        btn.dataset.generated = 'true';
        btn.dataset.error = 'false';
        btn.dataset.atsWarning = String(warn);
        btn.innerHTML = '<i class="bi bi-envelope-paper"></i>';
        btn.title = warn ? 'Generated cover letter — readability warning, click for details' : 'View generated cover letter';
    } else if (state === 'error') {
        btn.classList.add('btn-danger');
        btn.dataset.generated = 'false';
        btn.dataset.error = 'true';
        btn.innerHTML = '<i class="bi bi-exclamation-triangle-fill"></i>';
        btn.title = 'Cover letter generation failed — click for details';
    } else {
        btn.classList.add('btn-outline-secondary');
        btn.dataset.generated = 'false';
        btn.dataset.error = 'false';
        btn.dataset.atsWarning = 'false';
        btn.innerHTML = '<i class="bi bi-envelope-paper"></i>';
        btn.title = 'Generate cover letter';
    }
}

function buildModal(id, contentHtml) {
    document.getElementById(id)?.remove();
    const el = document.createElement('div');
    el.className = 'modal fade';
    el.id = id;
    el.setAttribute('tabindex', '-1');
    el.innerHTML = contentHtml;
    document.body.appendChild(el);
    return el;
}

// --- generate flow ---

function openGenerateModal(jobId) {
    const options = LANGUAGES.map((l, i) =>
        `<option value="${l}"${i === 0 ? ' selected' : ''}>${l}</option>`).join('');
    const el = buildModal('coverLetterLangModal', `
        <div class="modal-dialog modal-sm">
            <div class="modal-content">
                <div class="modal-header">
                    <h5 class="modal-title">Generate cover letter</h5>
                    <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                </div>
                <div class="modal-body">
                    <label class="form-label small mb-1" for="coverLetterModalLanguage">Cover letter language</label>
                    <select id="coverLetterModalLanguage" class="form-select form-select-sm">${options}</select>
                    <div class="small text-muted mt-2">Generation waits for the LLM rate-limit slot — this can take a few minutes.</div>
                </div>
                <div class="modal-footer">
                    <button type="button" class="btn btn-secondary btn-sm" data-bs-dismiss="modal">Cancel</button>
                    <button type="button" class="btn btn-primary btn-sm" id="coverLetterModalStartBtn">Generate</button>
                </div>
            </div>
        </div>`);
    const modal = new bootstrap.Modal(el);
    el.querySelector('#coverLetterModalStartBtn').addEventListener('click', async () => {
        const language = el.querySelector('#coverLetterModalLanguage').value;
        modal.hide();
        await startGeneration(jobId, language);
    });
    el.addEventListener('hidden.bs.modal', () => el.remove());
    modal.show();
}

async function startGeneration(jobId, language) {
    generating.add(jobId);
    setBtnState(jobId, 'generating');
    try {
        const resp = await requestCoverLetter(jobId, language);
        const data = await resp.json().catch(() => ({}));
        if (!resp.ok) throw new Error(data.error || 'Status ' + resp.status);
        const result = await pollCoverLetter(data.id);
        if (result.status !== 'DONE') throw new Error(result.error || 'Generation failed');
        generatedSet().add(jobId);
        errorSet().delete(jobId);
        // Read the stored meta to learn whether the passive readability check flagged the freshly-
        // rendered PDF, so the button reflects it at once (rather than after the next table reload).
        let atsWarn = false;
        try {
            const metaResp = await getGeneratedCoverLetter(jobId);
            if (metaResp.ok) atsWarn = !!(await metaResp.json().catch(() => ({})))?.atsWarning;
        } catch { /* meta fetch is best-effort; fall back to the plain generated look */ }
        if (atsWarn) atsWarningSet().add(jobId); else atsWarningSet().delete(jobId);
        setBtnState(jobId, atsWarn ? 'ats-warning' : 'generated');
    } catch {
        // A failed retry never overwrites an existing working cover letter (see markErrorIfAbsent).
        const hadGenerated = generatedSet().has(jobId);
        if (!hadGenerated) errorSet().add(jobId);
        setBtnState(jobId, hadGenerated ? 'generated' : 'error');
    } finally {
        generating.delete(jobId);
    }
}

// --- preview flow ---

async function openPreviewModal(jobId) {
    const q = '?jobId=' + encodeURIComponent(jobId);
    const metaResp = await getGeneratedCoverLetter(jobId);
    const meta = metaResp.ok ? await metaResp.json().catch(() => ({})) : {};
    const isError = meta.status === 'ERROR';
    const atsWarning = !isError && meta.atsWarning ? String(meta.atsWarning) : '';
    const atsBanner = atsWarning
        ? `<div class="alert alert-warning border-0 rounded-0 mb-0 py-2 small">
               <i class="bi bi-exclamation-triangle-fill me-1"></i>
               <strong>Readability warning:</strong> ${escapeAttr(atsWarning)}.
               The PDF is still available, but review it before sending.
           </div>`
        : '';
    const el = buildModal('coverLetterPreviewModal', `
        <div class="modal-dialog modal-xl modal-dialog-scrollable">
            <div class="modal-content" style="height:90vh">
                <div class="modal-header py-2">
                    <h5 class="modal-title">${isError ? 'Cover letter generation failed' : 'Generated cover letter'}</h5>
                    <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                </div>
                <div class="modal-body p-0 d-flex flex-column">
                    ${atsBanner}
                    <iframe src="${escapeAttr('/cover-letter/html' + q)}" style="width:100%;flex:1 1 auto;border:0" title="Cover letter preview"></iframe>
                </div>
                <div class="modal-footer py-2">
                    <button type="button" class="btn btn-outline-danger btn-sm me-auto" id="coverLetterClearBtn">Очистить</button>
                    ${isError ? '<button type="button" class="btn btn-primary btn-sm" id="coverLetterRetryBtn">Попробовать снова</button>'
                              : `<a class="btn btn-success btn-sm" href="${escapeAttr('/cover-letter/pdf' + q)}">Скачать PDF</a>`}
                    <button type="button" class="btn btn-secondary btn-sm" data-bs-dismiss="modal">Close</button>
                </div>
            </div>
        </div>`);
    const modal = new bootstrap.Modal(el);
    el.querySelector('#coverLetterClearBtn').addEventListener('click', async () => {
        if (!confirm('Удалить сгенерированное сопроводительное письмо (HTML и PDF) для этой вакансии?')) return;
        try {
            const resp = await deleteGeneratedCoverLetter(jobId);
            if (!resp.ok) throw new Error('Status ' + resp.status);
            generatedSet().delete(jobId);
            errorSet().delete(jobId);
            atsWarningSet().delete(jobId);
            setBtnState(jobId, 'none');
            modal.hide();
        } catch (err) {
            alert('Failed to delete generated cover letter: ' + err.message);
        }
    });
    el.querySelector('#coverLetterRetryBtn')?.addEventListener('click', () => {
        modal.hide();
        openGenerateModal(jobId);
    });
    el.addEventListener('hidden.bs.modal', () => el.remove());
    modal.show();
}

// --- click delegation ---

document.addEventListener('click', (e) => {
    const btn = e.target.closest('.cover-letter-btn');
    if (!btn) return;
    const jobId = btn.dataset.id;
    if (generating.has(jobId)) return;
    if (btn.dataset.generated === 'true' || generatedSet().has(jobId)
        || btn.dataset.error === 'true' || errorSet().has(jobId)) {
        openPreviewModal(jobId);
    } else {
        openGenerateModal(jobId);
    }
});

// --- reload recovery ---

// Runs once per page load: restores the spinner for every jobId the server still reports as
// queued/running (window._generatingCoverLetterJobIds, derived from the durable
// llm_processing_queue table — see VacanciesController), then polls each until it resolves.
// Without this, a reload during an in-flight generation would fall back to whatever
// generated/error state was last persisted (usually "none"), losing the spinner even though the
// generation is still running server-side.
function recoverInFlightGenerations() {
    for (const jobId of window._generatingCoverLetterJobIds || []) {
        generating.add(jobId);
        setBtnState(jobId, 'generating');
        pollRecovery(jobId);
    }
}

async function pollRecovery(jobId) {
    for (;;) {
        let resp;
        try {
            resp = await getGeneratedCoverLetter(jobId);
        } catch {
            generating.delete(jobId);
            setBtnState(jobId, 'none');
            return;
        }
        if (resp.status === 202) {
            await new Promise(r => setTimeout(r, 3000));
            continue;
        }
        generating.delete(jobId);
        if (!resp.ok) {
            setBtnState(jobId, 'none');
            return;
        }
        const meta = await resp.json().catch(() => ({}));
        if (meta.status === 'ERROR') {
            errorSet().add(jobId);
            generatedSet().delete(jobId);
            setBtnState(jobId, 'error');
        } else {
            generatedSet().add(jobId);
            errorSet().delete(jobId);
            if (meta.atsWarning) atsWarningSet().add(jobId); else atsWarningSet().delete(jobId);
            setBtnState(jobId, meta.atsWarning ? 'ats-warning' : 'generated');
        }
        return;
    }
}

recoverInFlightGenerations();
