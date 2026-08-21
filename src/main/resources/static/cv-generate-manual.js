// "Generate CV..." button on /vacancies (stats row, where the "Showing X of Y vacancies" label
// used to sit before it moved left) — manual analogue of the per-row Tailored CV button for a
// vacancy the app hasn't scraped: paste the vacancy description text by hand instead of picking
// an existing row, generate, preview the rendered CV, then download the PDF.
//
// Not tied to any jobId — POST /api/cv-generate/manual enqueues the same way as the per-row flow,
// but the DONE poll result carries {contentJson, html} directly (see
// CvGenerationService.enqueueManual). "Download PDF" re-renders on demand from that same
// contentJson via POST /api/cv-generate/manual/pdf.
//
// Each generated result is cached server-side keyed by (description, language) — see
// ManualCvGenerationManager — so re-opening this modal with the same unmodified pasted text (it
// survives across modal closes via localStorage, see VACANCY_TEXT_STORAGE_KEY below) and pressing
// Generate again returns the cached CV instantly instead of re-queuing an LLM call. The "Clear"
// button wipes both the pasted text and its cached result.
//
// The preview modal also carries a second "Cover letter" tab: an on-demand cover letter for the
// same pasted description, generated in the CV's already-selected language (no separate picker) via
// POST /api/cover-letter/manual, polled the same way, and downloadable through its own stateless
// /api/cover-letter/manual/pdf render. Just like the CV, each generated cover letter is cached
// server-side by (description, language) — see ManualCoverLetterGenerationManager — and the tab
// auto-restores it from that cache whenever the preview modal opens, so nothing is lost by closing
// the modal or re-generating the CV; only the explicit "Clear" button (which also clears this cache)
// wipes it.

import {
    requestCvGenerateManual, pollCvGenerate, downloadManualCvPdf,
    getCachedManualCv, clearCachedManualCv,
    requestCoverLetterManual, pollCoverLetter, downloadManualCoverLetterPdf,
    getCachedManualCoverLetter, clearCachedManualCoverLetter,
    requestCvMatchManual, pollCvMatchManual, upsertKnowledgeBankEntry,
    requestVectorMatchManual
} from './api.js';
import { escapeHtml, escapeAttr } from './utils.js';
import { openKnowledgeBankInterviewDialog } from './knowledge-bank-dialog.js';

const LANGUAGES = ['English', 'Polish', 'Russian', 'Ukrainian'];

// Persists the pasted vacancy text across accidental modal closes (backdrop click, Cancel, X) so
// it isn't lost — cleared only by the explicit "Clear" button, not by closing the modal.
const VACANCY_TEXT_STORAGE_KEY = 'cvGenManualVacancyText';

// Unlike the per-row flow (cv-generate.js's recoverInFlightGenerations, restored from a server-derived
// window._generatingCvJobIds keyed by jobId), the manual flow has no jobId to key an in-flight task by
// — its enqueue id is only ever known client-side. So a page refresh while a manual CV/cover-letter
// generation is still running server-side leaves nothing to reconnect to: reopening the modal shows
// the idle "Generate" button with no memory that a task is already in flight (and re-clicking Generate
// just enqueues a duplicate). These two keys persist {id, description, language} for whichever manual
// task is currently in flight so the modal can resume polling it on reopen instead. See
// resumePendingGeneration below and the matching restore block in openPreviewModal.
const PENDING_CV_TASK_KEY = 'cvGenManualPendingCvTask';
const PENDING_CL_TASK_KEY = 'cvGenManualPendingClTask';

function savePendingTask(key, id, description, language) {
    localStorage.setItem(key, JSON.stringify({id, description, language}));
}
function getPendingTask(key) {
    try {
        const raw = localStorage.getItem(key);
        return raw ? JSON.parse(raw) : null;
    } catch { return null; }
}
function clearPendingTask(key) {
    localStorage.removeItem(key);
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

function openInputModal() {
    const options = LANGUAGES.map((l, i) =>
        `<option value="${l}"${i === 0 ? ' selected' : ''}>${l}</option>`).join('');
    const el = buildModal('cvGenManualModal', `
        <div class="modal-dialog modal-lg">
            <div class="modal-content">
                <div class="modal-header">
                    <h5 class="modal-title">Generate CV from pasted vacancy text</h5>
                    <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                </div>
                <div class="modal-body">
                    <label class="form-label small mb-1" for="cvGenManualText">Vacancy description</label>
                    <textarea id="cvGenManualText" class="form-control" rows="12" placeholder="Paste the job description text here..."></textarea>
                    <div class="d-flex align-items-center gap-2 mt-2">
                        <label class="form-label small mb-0" for="cvGenManualLanguage">CV language</label>
                        <select id="cvGenManualLanguage" class="form-select form-select-sm" style="width:auto;">${options}</select>
                        <button type="button" class="btn btn-outline-info btn-sm ms-auto" id="cvGenManualCheckSkillsBtn">
                            <i class="bi bi-clipboard-check"></i> Check skills
                        </button>
                        <button type="button" class="btn btn-outline-secondary btn-sm" id="cvGenManualVectorCheckBtn"
                                title="Free — no LLM call, compares known-skill mentions to your candidate_skills via embeddings">
                            <i class="bi bi-diagram-3"></i> Vector check (free)
                        </button>
                        <button type="button" class="btn btn-outline-secondary btn-sm" id="cvGenManualClearBtn">Очистить</button>
                    </div>
                    <div id="cvGenManualSkillsError" class="alert alert-danger py-2 mt-2 d-none"></div>
                    <div id="cvGenManualSkillsPending" class="small text-muted mt-2 d-none">
                        <span class="spinner-border spinner-border-sm me-1"></span>
                        Checking skills — waits for the LLM rate-limit slot, this can take a few minutes.
                    </div>
                    <div id="cvGenManualSkillsArea" class="mt-2 d-none">
                        <div class="small text-muted mb-1">Unmatched skills (required by the vacancy, not found in the master CV) — click one to file it in the knowledge bank:</div>
                        <div id="cvGenManualSkillsPills" class="d-flex flex-wrap gap-1"></div>
                    </div>
                    <div id="cvGenManualError" class="alert alert-danger py-2 mt-2 d-none"></div>
                    <div id="cvGenManualPending" class="small text-muted mt-2 d-none">
                        <span class="spinner-border spinner-border-sm me-1"></span>
                        Generating — waits for the LLM rate-limit slot, this can take a few minutes.
                    </div>
                </div>
                <div class="modal-footer">
                    <button type="button" class="btn btn-secondary btn-sm" data-bs-dismiss="modal">Cancel</button>
                    <button type="button" class="btn btn-primary btn-sm" id="cvGenManualStartBtn">Generate</button>
                </div>
            </div>
        </div>`);
    const textarea = el.querySelector('#cvGenManualText');
    textarea.value = localStorage.getItem(VACANCY_TEXT_STORAGE_KEY) || '';

    const modal = new bootstrap.Modal(el);
    el.querySelector('#cvGenManualStartBtn').addEventListener('click', () => startGeneration(el, modal));
    // A CV generation was still running server-side when the page last unloaded (refresh, accidental
    // close) — reconnect instead of showing an idle modal with nothing to suggest a task is in flight.
    const pendingCv = getPendingTask(PENDING_CV_TASK_KEY);
    if (pendingCv) {
        textarea.value = pendingCv.description;
        el.querySelector('#cvGenManualLanguage').value = pendingCv.language;
        resumePendingGeneration(el, modal, pendingCv);
    }
    el.querySelector('#cvGenManualCheckSkillsBtn').addEventListener('click', () => checkSkills(el));
    el.querySelector('#cvGenManualVectorCheckBtn').addEventListener('click', () => checkSkillsVector(el));
    el.querySelector('#cvGenManualClearBtn').addEventListener('click', () => {
        const previousText = textarea.value;
        const language = el.querySelector('#cvGenManualLanguage').value;
        textarea.value = '';
        localStorage.removeItem(VACANCY_TEXT_STORAGE_KEY);
        clearPendingTask(PENDING_CV_TASK_KEY);
        clearPendingTask(PENDING_CL_TASK_KEY);
        textarea.focus();
        if (previousText.trim()) {
            clearCachedManualCv(previousText.trim(), language).catch(() => {});
            clearCachedManualCoverLetter(previousText.trim(), language).catch(() => {});
        }
    });
    el.querySelector('#cvGenManualSkillsPills').addEventListener('click', (e) => {
        const pill = e.target.closest('.unmatched-skill-pill');
        if (!pill) return;
        openProjectDialog(pill.dataset.skill);
    });
    el.addEventListener('hidden.bs.modal', () => {
        localStorage.setItem(VACANCY_TEXT_STORAGE_KEY, textarea.value);
        el.remove();
    });
    modal.show();
    return el;
}

// --- check skills flow ---

async function checkSkills(el) {
    const description = el.querySelector('#cvGenManualText').value.trim();
    const errorBox = el.querySelector('#cvGenManualSkillsError');
    const pending = el.querySelector('#cvGenManualSkillsPending');
    const area = el.querySelector('#cvGenManualSkillsArea');
    errorBox.classList.add('d-none');
    if (!description) {
        errorBox.textContent = 'Paste the vacancy description text first.';
        errorBox.classList.remove('d-none');
        return;
    }
    const btn = el.querySelector('#cvGenManualCheckSkillsBtn');
    btn.disabled = true;
    area.classList.add('d-none');
    pending.classList.remove('d-none');
    try {
        const resp = await requestCvMatchManual(description);
        const data = await resp.json().catch(() => ({}));
        if (!resp.ok) throw new Error(data.error || 'Status ' + resp.status);
        const result = await pollCvMatchManual(data.id);
        if (result.status !== 'DONE') throw new Error(result.error || 'Skill check failed');
        renderUnmatchedSkills(el, result.differences || []);
    } catch (err) {
        errorBox.textContent = err.message;
        errorBox.classList.remove('d-none');
    } finally {
        btn.disabled = false;
        pending.classList.add('d-none');
    }
}

// Free, synchronous analogue of checkSkills — no LLM call, no queue/poll. VectorMatchService
// approximates "vacancy skills" as known-vocabulary names literally found in the pasted text, then
// compares them to candidate_skills via cached embeddings (see cv-match-vector-settings threshold on
// /prompts). Reuses the same pills area/labels as checkSkills — both produce an "unmatched skills" list.
async function checkSkillsVector(el) {
    const description = el.querySelector('#cvGenManualText').value.trim();
    const errorBox = el.querySelector('#cvGenManualSkillsError');
    const pending = el.querySelector('#cvGenManualSkillsPending');
    const area = el.querySelector('#cvGenManualSkillsArea');
    errorBox.classList.add('d-none');
    if (!description) {
        errorBox.textContent = 'Paste the vacancy description text first.';
        errorBox.classList.remove('d-none');
        return;
    }
    const btn = el.querySelector('#cvGenManualVectorCheckBtn');
    btn.disabled = true;
    area.classList.add('d-none');
    pending.classList.remove('d-none');
    try {
        const resp = await requestVectorMatchManual(description);
        const data = await resp.json().catch(() => ({}));
        if (!resp.ok) throw new Error(data.error || 'Status ' + resp.status);
        renderUnmatchedSkills(el, data.missingSkills || []);
    } catch (err) {
        errorBox.textContent = err.message;
        errorBox.classList.remove('d-none');
    } finally {
        btn.disabled = false;
        pending.classList.add('d-none');
    }
}

function renderUnmatchedSkills(el, skills) {
    const area = el.querySelector('#cvGenManualSkillsArea');
    const pillsEl = el.querySelector('#cvGenManualSkillsPills');
    pillsEl.innerHTML = skills.length
        ? skills.map(s => `<span class="skill-filter-pill unmatched-skill-pill" data-skill="${escapeAttr(s)}">${escapeHtml(s)}</span>`).join('')
        : '<span class="text-muted small">No unmatched skills — everything required looks covered.</span>';
    area.classList.remove('d-none');
}

// Clicking an unmatched-skill pill opens the same "interview me about this skill" project-select +
// free-text capture as cv-match.js's widget, but files a MANUAL-source row (no jobId to key an
// `interview` row by here — this is the pasted-text flow, not a stored vacancy) via
// upsertKnowledgeBankEntry, same DRAFT -> AI-assistant-dialogue lifecycle either way.
function openProjectDialog(skill) {
    openKnowledgeBankInterviewDialog(skill,
        (project, projectId, description) => upsertKnowledgeBankEntry(project, skill, description));
}

async function startGeneration(el, modal) {
    const description = el.querySelector('#cvGenManualText').value.trim();
    const language = el.querySelector('#cvGenManualLanguage').value;
    const errorBox = el.querySelector('#cvGenManualError');
    errorBox.classList.add('d-none');
    if (!description) {
        errorBox.textContent = 'Paste the vacancy description text first.';
        errorBox.classList.remove('d-none');
        return;
    }
    // Persisted immediately — not only on modal hide — so a page refresh while this generation is
    // still in flight doesn't lose the text before the "hidden.bs.modal" save point is ever reached.
    localStorage.setItem(VACANCY_TEXT_STORAGE_KEY, description);
    const startBtn = el.querySelector('#cvGenManualStartBtn');
    startBtn.disabled = true;
    el.querySelector('#cvGenManualPending').classList.remove('d-none');
    try {
        // Unchanged pasted text + language previously generated? Skip the LLM queue entirely.
        const cachedResp = await getCachedManualCv(description, language);
        if (cachedResp.ok) {
            const cached = await cachedResp.json();
            modal.hide();
            openPreviewModal(cached.contentJson, cached.html, description, language);
            return;
        }
        const resp = await requestCvGenerateManual(description, language);
        const data = await resp.json().catch(() => ({}));
        if (!resp.ok) throw new Error(data.error || 'Status ' + resp.status);
        // Survives a page refresh while this poll is in flight — see resumePendingGeneration.
        savePendingTask(PENDING_CV_TASK_KEY, data.id, description, language);
        const result = await pollCvGenerate(data.id);
        if (result.status !== 'DONE') throw new Error(result.error || 'Generation failed');
        modal.hide();
        openPreviewModal(result.contentJson, result.html, description, language);
    } catch (err) {
        errorBox.textContent = err.message;
        errorBox.classList.remove('d-none');
    } finally {
        clearPendingTask(PENDING_CV_TASK_KEY);
        startBtn.disabled = false;
        el.querySelector('#cvGenManualPending').classList.add('d-none');
    }
}

// Reconnects to a manual CV generation that was already enqueued before the page was last
// unloaded (see PENDING_CV_TASK_KEY) — same poll-then-preview shape as startGeneration's tail end,
// just skipping the cache check and the enqueue call since the task is already running.
function resumePendingGeneration(el, modal, pending) {
    const errorBox = el.querySelector('#cvGenManualError');
    const startBtn = el.querySelector('#cvGenManualStartBtn');
    startBtn.disabled = true;
    el.querySelector('#cvGenManualPending').classList.remove('d-none');
    pollCvGenerate(pending.id).then(result => {
        if (result.status !== 'DONE') throw new Error(result.error || 'Generation failed');
        modal.hide();
        openPreviewModal(result.contentJson, result.html, pending.description, pending.language);
    }).catch(err => {
        errorBox.textContent = err.message;
        errorBox.classList.remove('d-none');
    }).finally(() => {
        clearPendingTask(PENDING_CV_TASK_KEY);
        startBtn.disabled = false;
        el.querySelector('#cvGenManualPending').classList.add('d-none');
    });
}

// Spring emits both a plain filename="..." and an RFC 5987 filename*=UTF-8''... parameter; prefer
// the latter (percent-encoded, unambiguous) — the plain one is a quoted-printable legacy fallback,
// not meant to be read literally. Shared by the CV and cover-letter download paths below.
function filenameFromDisposition(resp, fallback) {
    const disposition = resp.headers.get('Content-Disposition') || '';
    const starMatch = disposition.match(/filename\*=UTF-8''([^;]+)/i);
    const plainMatch = disposition.match(/filename="?([^";]+)"?/i);
    return starMatch ? decodeURIComponent(starMatch[1]) : (plainMatch ? plainMatch[1] : fallback);
}

async function savePdf(resp, fallbackName) {
    if (!resp.ok) throw new Error('Status ' + resp.status);
    const blob = await resp.blob();
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = filenameFromDisposition(resp, fallbackName);
    document.body.appendChild(a);
    a.click();
    a.remove();
    URL.revokeObjectURL(url);
}

function openPreviewModal(contentJson, html, description, language) {
    // Cover letter is generated on demand from the same pasted description + CV language; its
    // contentJson lands here once DONE so the tab-aware Download button can re-render its PDF.
    let coverLetterContentJson = null;
    let activeTab = 'cv';
    const el = buildModal('cvGenManualPreviewModal', `
        <div class="modal-dialog modal-xl modal-dialog-scrollable">
            <div class="modal-content" style="height:90vh">
                <div class="modal-header py-2">
                    <h5 class="modal-title">Generated CV</h5>
                    <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                </div>
                <div class="modal-body p-0 d-flex flex-column">
                    <ul class="nav nav-tabs px-2 pt-2" role="tablist">
                        <li class="nav-item" role="presentation">
                            <button class="nav-link active" id="cvGenManualTabCvBtn" data-bs-toggle="tab" data-bs-target="#cvGenManualTabCv" type="button" role="tab">CV</button>
                        </li>
                        <li class="nav-item" role="presentation">
                            <button class="nav-link" id="cvGenManualTabClBtn" data-bs-toggle="tab" data-bs-target="#cvGenManualTabCl" type="button" role="tab">Cover letter</button>
                        </li>
                    </ul>
                    <div class="tab-content flex-grow-1">
                        <div class="tab-pane fade show active h-100" id="cvGenManualTabCv" role="tabpanel">
                            <iframe id="cvGenManualPreviewFrame" style="width:100%;height:100%;border:0" title="CV preview"></iframe>
                        </div>
                        <div class="tab-pane fade h-100" id="cvGenManualTabCl" role="tabpanel">
                            <div class="p-3">
                                <button type="button" class="btn btn-primary btn-sm" id="cvGenManualClStartBtn">Generate cover letter</button>
                                <div id="cvGenManualClError" class="alert alert-danger py-2 mt-2 d-none"></div>
                                <div id="cvGenManualClPending" class="small text-muted mt-2 d-none">
                                    <span class="spinner-border spinner-border-sm me-1"></span>
                                    Generating — waits for the LLM rate-limit slot, this can take a few minutes.
                                </div>
                            </div>
                        </div>
                    </div>
                </div>
                <div class="modal-footer py-2">
                    <button type="button" class="btn btn-success btn-sm" id="cvGenManualDownloadBtn">Download PDF</button>
                    <button type="button" class="btn btn-secondary btn-sm" data-bs-dismiss="modal">Close</button>
                </div>
            </div>
        </div>`);
    const modal = new bootstrap.Modal(el);
    el.querySelector('#cvGenManualPreviewFrame').srcdoc = html;

    const downloadBtn = el.querySelector('#cvGenManualDownloadBtn');
    // On the cover-letter tab the Download button stays disabled until a cover letter exists.
    const syncDownloadBtn = () => { downloadBtn.disabled = activeTab === 'cl' && !coverLetterContentJson; };
    el.querySelectorAll('[data-bs-toggle="tab"]').forEach(btn =>
        btn.addEventListener('shown.bs.tab', e => {
            activeTab = e.target.id === 'cvGenManualTabClBtn' ? 'cl' : 'cv';
            syncDownloadBtn();
        }));

    downloadBtn.addEventListener('click', async () => {
        downloadBtn.disabled = true;
        try {
            if (activeTab === 'cl') {
                await savePdf(await downloadManualCoverLetterPdf(coverLetterContentJson), 'Cover Letter.pdf');
            } else {
                await savePdf(await downloadManualCvPdf(contentJson), 'CV.pdf');
            }
        } catch (err) {
            alert('Failed to download PDF: ' + err.message);
        } finally {
            syncDownloadBtn();
        }
    });

    // Shared by a fresh "Generate cover letter" click and the cache-restore below — swaps the tab
    // pane's placeholder button for the rendered iframe and unlocks the Download button.
    const applyCoverLetterResult = (result) => {
        coverLetterContentJson = result.contentJson;
        const pane = el.querySelector('#cvGenManualTabCl');
        pane.innerHTML = '<iframe style="width:100%;height:100%;border:0" title="Cover letter preview"></iframe>';
        pane.querySelector('iframe').srcdoc = result.html;
        syncDownloadBtn();
    };

    const clStartBtn = el.querySelector('#cvGenManualClStartBtn');
    clStartBtn.addEventListener('click', async () => {
        const errorBox = el.querySelector('#cvGenManualClError');
        const pending = el.querySelector('#cvGenManualClPending');
        errorBox.classList.add('d-none');
        clStartBtn.disabled = true;
        pending.classList.remove('d-none');
        try {
            const resp = await requestCoverLetterManual(description, language);
            const data = await resp.json().catch(() => ({}));
            if (!resp.ok) throw new Error(data.error || 'Status ' + resp.status);
            // Survives a page refresh while this poll is in flight — see the restore block below.
            savePendingTask(PENDING_CL_TASK_KEY, data.id, description, language);
            const result = await pollCoverLetter(data.id);
            if (result.status !== 'DONE') throw new Error(result.error || 'Generation failed');
            applyCoverLetterResult(result);
        } catch (err) {
            errorBox.textContent = err.message;
            errorBox.classList.remove('d-none');
            clStartBtn.disabled = false;
            pending.classList.add('d-none');
        } finally {
            clearPendingTask(PENDING_CL_TASK_KEY);
        }
    });

    // Restores a cover letter previously generated for this exact pasted text (same modal reopened,
    // or the CV itself came back from cache) so nothing is lost until the candidate explicitly hits
    // "Clear" — see ManualCoverLetterGenerationManager. Best-effort: a miss just leaves the
    // "Generate cover letter" button in place.
    (async () => {
        // A cover-letter generation for this exact pasted text was still running server-side when
        // the page last unloaded — reconnect to it instead of only checking the (not-yet-populated)
        // cache and falling back to an idle "Generate cover letter" button.
        const pendingCl = getPendingTask(PENDING_CL_TASK_KEY);
        if (pendingCl && pendingCl.description === description && pendingCl.language === language) {
            const errorBox = el.querySelector('#cvGenManualClError');
            const pending = el.querySelector('#cvGenManualClPending');
            clStartBtn.disabled = true;
            pending.classList.remove('d-none');
            try {
                const result = await pollCoverLetter(pendingCl.id);
                if (result.status !== 'DONE') throw new Error(result.error || 'Generation failed');
                applyCoverLetterResult(result);
            } catch (err) {
                errorBox.textContent = err.message;
                errorBox.classList.remove('d-none');
                clStartBtn.disabled = false;
                pending.classList.add('d-none');
            } finally {
                clearPendingTask(PENDING_CL_TASK_KEY);
            }
            return;
        }
        try {
            const cachedResp = await getCachedManualCoverLetter(description, language);
            if (cachedResp.ok) applyCoverLetterResult(await cachedResp.json());
        } catch { /* ignore — fall back to the manual "Generate cover letter" button */ }
    })();

    syncDownloadBtn();
    el.addEventListener('hidden.bs.modal', () => el.remove());
    modal.show();
}

document.getElementById('cvGenManualBtn')?.addEventListener('click', openInputModal);
