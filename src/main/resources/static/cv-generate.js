// Per-row "Tailored CV" button in the Actions column of /vacancies.
//
// Not generated yet  → language-select modal → POST /api/cv-generate → poll until DONE/FAILED.
// Already generated  → preview modal (iframe /cv-generate/html) with "Скачать PDF" and
//                      "Очистить" (DELETE /api/cv-generate) buttons.
// Last attempt failed → red/warning button; preview modal shows the stored error page instead of
//                      a CV, no PDF link, plus a "Попробовать снова" retry button. Server only
//                      persists this state when the vacancy has no working CV yet — a failed
//                      retry never clobbers one that already exists (see
//                      GeneratedCvManager.markErrorIfAbsent).
//
// The generated/error state source of truth for rendering is lastRowContext.generatedCvJobIds /
// .errorCvJobIds (seeded from window._generatedCvJobIds / _errorCvJobIds, refreshed by every
// table reload); this module mutates those same Sets so re-rendered rows keep the correct button
// state without a full reload.

import { requestCvGenerate, pollCvGenerate, deleteGeneratedCv, getGeneratedCv, getLastRowContext } from './api.js';
import { escapeAttr } from './utils.js';

const LANGUAGES = ['English', 'Polish', 'Russian', 'Ukrainian'];

// jobIds with a generation currently in flight (client-side only; a page reload loses the
// spinner but the poll keeps running server-side and the row shows generated after completion).
const generating = new Set();

function generatedSet() {
    return getLastRowContext()?.generatedCvJobIds ?? new Set(window._generatedCvJobIds || []);
}

// jobIds whose last generation attempt failed (no PDF available; /cv-generate/html serves an
// error page instead of a real CV). Never contains a jobId that's also in generatedSet() — a
// failed retry on a vacancy with a working CV never touches that CV (see markErrorIfAbsent).
function errorSet() {
    return getLastRowContext()?.errorCvJobIds ?? new Set(window._errorCvJobIds || []);
}

function findBtn(jobId) {
    return document.getElementById('row-' + jobId)?.querySelector('.cv-gen-btn') ?? null;
}

function setBtnState(jobId, state) { // 'none' | 'generating' | 'generated' | 'error'
    const btn = findBtn(jobId);
    if (!btn) return;
    btn.classList.remove('btn-primary', 'btn-outline-secondary', 'btn-danger');
    btn.disabled = false;
    if (state === 'generating') {
        btn.classList.add('btn-outline-secondary');
        btn.disabled = true;
        btn.innerHTML = '<span class="spinner-border spinner-border-sm"></span>';
        btn.title = 'Generating CV…';
    } else if (state === 'generated') {
        btn.classList.add('btn-primary');
        btn.dataset.generated = 'true';
        btn.dataset.error = 'false';
        btn.innerHTML = '<i class="bi bi-file-earmark-person"></i>';
        btn.title = 'View generated CV';
    } else if (state === 'error') {
        btn.classList.add('btn-danger');
        btn.dataset.generated = 'false';
        btn.dataset.error = 'true';
        btn.innerHTML = '<i class="bi bi-exclamation-triangle-fill"></i>';
        btn.title = 'CV generation failed — click for details';
    } else {
        btn.classList.add('btn-outline-secondary');
        btn.dataset.generated = 'false';
        btn.dataset.error = 'false';
        btn.innerHTML = '<i class="bi bi-file-earmark-person"></i>';
        btn.title = 'Generate tailored CV';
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
    const el = buildModal('cvGenLangModal', `
        <div class="modal-dialog modal-sm">
            <div class="modal-content">
                <div class="modal-header">
                    <h5 class="modal-title">Generate tailored CV</h5>
                    <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                </div>
                <div class="modal-body">
                    <label class="form-label small mb-1" for="cvGenModalLanguage">CV language</label>
                    <select id="cvGenModalLanguage" class="form-select form-select-sm">${options}</select>
                    <div class="small text-muted mt-2">Generation waits for the LLM rate-limit slot — this can take a few minutes.</div>
                </div>
                <div class="modal-footer">
                    <button type="button" class="btn btn-secondary btn-sm" data-bs-dismiss="modal">Cancel</button>
                    <button type="button" class="btn btn-primary btn-sm" id="cvGenModalStartBtn">Generate</button>
                </div>
            </div>
        </div>`);
    const modal = new bootstrap.Modal(el);
    el.querySelector('#cvGenModalStartBtn').addEventListener('click', async () => {
        const language = el.querySelector('#cvGenModalLanguage').value;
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
        const resp = await requestCvGenerate(jobId, language);
        const data = await resp.json().catch(() => ({}));
        if (!resp.ok) throw new Error(data.error || 'Status ' + resp.status);
        const result = await pollCvGenerate(data.id);
        if (result.status !== 'DONE') throw new Error(result.error || 'Generation failed');
        generatedSet().add(jobId);
        errorSet().delete(jobId);
        setBtnState(jobId, 'generated');
    } catch {
        // A failed retry never overwrites an existing working CV (see markErrorIfAbsent) — only
        // reflect the error state client-side when there wasn't already a generated CV to fall back to.
        // No alert here: the red icon plus the error page shown in the preview modal (click the icon) is enough.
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
    const metaResp = await getGeneratedCv(jobId);
    const meta = metaResp.ok ? await metaResp.json().catch(() => ({})) : {};
    const isError = meta.status === 'ERROR';
    const el = buildModal('cvGenPreviewModal', `
        <div class="modal-dialog modal-xl modal-dialog-scrollable">
            <div class="modal-content" style="height:90vh">
                <div class="modal-header py-2">
                    <h5 class="modal-title">${isError ? 'CV generation failed' : 'Generated CV'}</h5>
                    <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                </div>
                <div class="modal-body p-0">
                    <iframe src="${escapeAttr('/cv-generate/html' + q)}" style="width:100%;height:100%;border:0" title="CV preview"></iframe>
                </div>
                <div class="modal-footer py-2">
                    <button type="button" class="btn btn-outline-danger btn-sm me-auto" id="cvGenClearBtn">Очистить</button>
                    ${isError ? '<button type="button" class="btn btn-primary btn-sm" id="cvGenRetryBtn">Попробовать снова</button>'
                              : `<a class="btn btn-success btn-sm" href="${escapeAttr('/cv-generate/pdf' + q)}">Скачать PDF</a>`}
                    <button type="button" class="btn btn-secondary btn-sm" data-bs-dismiss="modal">Close</button>
                </div>
            </div>
        </div>`);
    const modal = new bootstrap.Modal(el);
    el.querySelector('#cvGenClearBtn').addEventListener('click', async () => {
        if (!confirm('Удалить сгенерированное CV (HTML и PDF) для этой вакансии?')) return;
        try {
            const resp = await deleteGeneratedCv(jobId);
            if (!resp.ok) throw new Error('Status ' + resp.status);
            generatedSet().delete(jobId);
            errorSet().delete(jobId);
            setBtnState(jobId, 'none');
            modal.hide();
        } catch (err) {
            alert('Failed to delete generated CV: ' + err.message);
        }
    });
    el.querySelector('#cvGenRetryBtn')?.addEventListener('click', () => {
        modal.hide();
        openGenerateModal(jobId);
    });
    el.addEventListener('hidden.bs.modal', () => el.remove());
    modal.show();
}

// --- click delegation ---

document.addEventListener('click', (e) => {
    const btn = e.target.closest('.cv-gen-btn');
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
