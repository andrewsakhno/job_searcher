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
// Needs input        → amber button (bi-chat-left-question-fill icon, distinct from the ats-warning
//                      CV-icon) → a persistent chat widget: the LLM stopped to ask which master-CV
//                      project/skill pair a vacancy requirement maps to. The modal fetches (never
//                      caches) the pending questions (getGeneratedCv → pendingClarifications JSON)
//                      plus the resolved knowledge-bank history for this vacancy
//                      (getClarificationHistory) and renders both as one scrolling thread. Answering
//                      a round posts (answerClarifications) and polls in place — WITHOUT closing the
//                      modal: on NEEDS_INPUT the thread just re-renders with the next round's
//                      questions appended, on DONE it shows a success bubble + "View CV" action, on
//                      FAILED it shows an error inline. No manual reopen between rounds.
//
// The generated/error state source of truth for rendering is lastRowContext.generatedCvJobIds /
// .errorCvJobIds (seeded from window._generatedCvJobIds / _errorCvJobIds, refreshed by every
// table reload); this module mutates those same Sets so re-rendered rows keep the correct button
// state without a full reload.

import { requestCvGenerate, pollCvGenerate, deleteGeneratedCv, getGeneratedCv, getLastRowContext,
         answerClarifications, getClarificationHistory } from './api.js';
import { escapeAttr, escapeHtml } from './utils.js';

const LANGUAGES = ['English', 'Polish', 'Russian', 'Ukrainian'];

// jobIds with a generation currently in flight, client-side only — but recovered on reload (see
// recoverInFlightGenerations below) from window._generatingCvJobIds, which the server derives
// from the durable llm_processing_queue table, so the spinner and its recovery poll survive a
// page reload instead of silently reverting to "Generate tailored CV".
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

// jobIds of generated CVs whose rendered PDF tripped the passive ATS-readability check (still a
// real, downloadable CV — see CvRenderService.verifyAts). Subset of generatedSet(); drives the
// amber button + the warning banner in the preview modal.
function atsWarningSet() {
    return getLastRowContext()?.atsWarningCvJobIds ?? new Set(window._atsWarningCvJobIds || []);
}

// jobIds whose generation stopped to ask the candidate a clarifying question (server status
// NEEDS_INPUT — the LLM couldn't confidently map a vacancy technology onto a master-CV project).
// While pending, the row has content_json=null so it's never also in generatedSet(); the amber
// button routes to the clarification "chat" modal instead of preview/generate.
function needsInputSet() {
    return getLastRowContext()?.needsInputCvJobIds ?? new Set(window._needsInputCvJobIds || []);
}

function findBtn(jobId) {
    return document.getElementById('row-' + jobId)?.querySelector('.cv-gen-btn') ?? null;
}

function setBtnState(jobId, state) { // 'none' | 'generating' | 'generated' | 'ats-warning' | 'error' | 'needs-input'
    const btn = findBtn(jobId);
    if (!btn) return;
    btn.classList.remove('btn-primary', 'btn-outline-secondary', 'btn-danger', 'btn-warning');
    btn.disabled = false;
    if (state === 'generating') {
        btn.classList.add('btn-outline-secondary');
        btn.disabled = true;
        btn.innerHTML = '<span class="spinner-border spinner-border-sm"></span>';
        btn.title = 'Generating CV…';
    } else if (state === 'needs-input') {
        // Amber background (a response awaits your attention) but a distinct chat-question icon so
        // it never looks identical to the amber ats-warning state — keep this icon in sync with utils.js.
        btn.classList.add('btn-warning');
        btn.dataset.generated = 'false';
        btn.dataset.error = 'false';
        btn.dataset.atsWarning = 'false';
        btn.dataset.needsInput = 'true';
        btn.innerHTML = '<i class="bi bi-chat-left-question-fill"></i>';
        btn.title = 'CV generation needs your input — click to answer';
    } else if (state === 'generated' || state === 'ats-warning') {
        const warn = state === 'ats-warning';
        btn.classList.add(warn ? 'btn-warning' : 'btn-primary');
        btn.dataset.generated = 'true';
        btn.dataset.error = 'false';
        btn.dataset.atsWarning = String(warn);
        btn.dataset.needsInput = 'false';
        btn.innerHTML = '<i class="bi bi-file-earmark-person"></i>';
        btn.title = warn ? 'Generated CV — ATS readability warning, click for details' : 'View generated CV';
    } else if (state === 'error') {
        btn.classList.add('btn-danger');
        btn.dataset.generated = 'false';
        btn.dataset.error = 'true';
        btn.dataset.needsInput = 'false';
        btn.innerHTML = '<i class="bi bi-exclamation-triangle-fill"></i>';
        btn.title = 'CV generation failed — click for details';
    } else {
        btn.classList.add('btn-outline-secondary');
        btn.dataset.generated = 'false';
        btn.dataset.error = 'false';
        btn.dataset.atsWarning = 'false';
        btn.dataset.needsInput = 'false';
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
        // The poll result carries only the jobId — read the stored meta to learn whether the
        // passive ATS check flagged the freshly-rendered PDF, so the button reflects it at once
        // (rather than waiting for the next table reload).
        let atsWarn = false;
        try {
            const metaResp = await getGeneratedCv(jobId);
            if (metaResp.ok) atsWarn = !!(await metaResp.json().catch(() => ({})))?.atsWarning;
        } catch { /* meta fetch is best-effort; fall back to the plain generated look */ }
        if (atsWarn) atsWarningSet().add(jobId); else atsWarningSet().delete(jobId);
        setBtnState(jobId, atsWarn ? 'ats-warning' : 'generated');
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
    // A successful CV can still carry a passive ATS-readability warning (see CvRenderService.verifyAts) —
    // surface it as a dismissible amber banner above the preview, distinct from the ERROR case.
    const atsWarning = !isError && meta.atsWarning ? String(meta.atsWarning) : '';
    const atsBanner = atsWarning
        ? `<div class="alert alert-warning border-0 rounded-0 mb-0 py-2 small">
               <i class="bi bi-exclamation-triangle-fill me-1"></i>
               <strong>ATS readability warning:</strong> ${escapeAttr(atsWarning)}.
               The PDF is still available, but a real ATS parser may read it poorly — review it before applying.
           </div>`
        : '';
    const el = buildModal('cvGenPreviewModal', `
        <div class="modal-dialog modal-xl modal-dialog-scrollable">
            <div class="modal-content" style="height:90vh">
                <div class="modal-header py-2">
                    <h5 class="modal-title">${isError ? 'CV generation failed' : 'Generated CV'}</h5>
                    <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                </div>
                <div class="modal-body p-0 d-flex flex-column">
                    ${atsBanner}
                    <iframe src="${escapeAttr('/cv-generate/html' + q)}" style="width:100%;flex:1 1 auto;border:0" title="CV preview"></iframe>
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
            atsWarningSet().delete(jobId);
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

// --- clarification chat widget ---

// Re-fetches the current pending questions + resolved knowledge-bank history fresh from the server
// (never cached client-side) — pending state isn't cleared server-side until a fresh generation
// actually runs, so this is safe to call again mid-session to refresh the thread in place.
async function fetchClarificationState(jobId) {
    let pending = [];
    let history = [];
    let language = '';
    const [metaResp, histResp] = await Promise.all([
        getGeneratedCv(jobId),
        getClarificationHistory(jobId)
    ]);
    if (metaResp.ok) {
        const meta = await metaResp.json().catch(() => ({}));
        language = meta.language || '';
        if (meta.pendingClarifications) {
            try { pending = JSON.parse(meta.pendingClarifications) || []; } catch { pending = []; }
        }
    }
    if (histResp.ok) {
        history = (await histResp.json().catch(() => ({})))?.history || [];
    }
    return { pending, history, language };
}

function clarBubble(align, headerHtml, bodyHtml) {
    const bot = align === 'bot';
    return `<div class="d-flex ${bot ? '' : 'justify-content-end'} mb-2">
        <div class="p-2 px-3 rounded-3 ${bot ? 'bg-light border' : 'bg-primary text-white'}" style="max-width:85%">
            ${headerHtml ? `<div class="small ${bot ? 'text-muted' : 'text-white-50'} mb-1">${headerHtml}</div>` : ''}
            <div class="small">${bodyHtml}</div>
        </div>
    </div>`;
}

// Resolved rounds render as read-only bot/candidate bubble pairs, pending questions as a bot
// bubble followed by an inline answer textarea (data-project/data-skill key the answer back to its
// question on submit — see the submit handler below). Each pending block gets an anchor id so the
// skill pill bar (renderClarPills below) can jump to it when there's more than one open question.
function renderClarThread(history, pending) {
    let html = '';
    for (const h of history) {
        const label = [h.project, h.skill].filter(Boolean).map(escapeHtml).join(' · ');
        html += clarBubble('bot', label, escapeHtml(h.question || ''));
        html += clarBubble('me', h.resolvedAt ? escapeHtml(h.resolvedAt) : '', escapeHtml(h.answer || ''));
    }
    pending.forEach((c, i) => {
        const label = [c.project, c.skill].filter(Boolean).map(escapeHtml).join(' · ');
        html += `<div id="clarQ${i}">`;
        html += clarBubble('bot', label, escapeHtml(c.question || ''));
        html += `<div class="mb-3">
            <textarea id="clarAns${i}" class="form-control form-control-sm clar-answer" rows="2"
                data-project="${escapeAttr(c.project || '')}" data-skill="${escapeAttr(c.skill || '')}"
                placeholder="Ваш ответ…"></textarea>
        </div>`;
        html += `</div>`;
    });
    return html || '<div class="text-muted small">Нет вопросов.</div>';
}

// When more than one clarification is pending, a pill per skill lets the user jump straight to
// that question instead of scrolling through the whole thread.
function renderClarPills(pending) {
    if (pending.length < 2) return '';
    return pending.map((c, i) => {
        const label = [c.project, c.skill].filter(Boolean).join(' · ') || `Вопрос ${i + 1}`;
        return `<span class="skill-filter-pill clar-skill-pill" data-idx="${i}">${escapeHtml(label)}</span>`;
    }).join('');
}

async function openClarificationChat(jobId) {
    let state;
    try {
        state = await fetchClarificationState(jobId);
    } catch {
        alert('Failed to load clarification questions.');
        return;
    }

    const el = buildModal('cvClarModal', `
        <div class="modal-dialog modal-lg modal-dialog-scrollable">
            <div class="modal-content">
                <div class="modal-header py-2">
                    <h5 class="modal-title">CV generation — уточняющие вопросы</h5>
                    <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                </div>
                <div class="modal-body">
                    <div id="clarPillsBar" class="mb-2 d-flex flex-wrap gap-1"></div>
                    <div id="cvChatThread" style="max-height:60vh;overflow-y:auto"></div>
                    <div id="clarError"></div>
                </div>
                <div class="modal-footer py-2">
                    <button type="button" class="btn btn-secondary btn-sm" data-bs-dismiss="modal">Закрыть</button>
                    <button type="button" class="btn btn-primary btn-sm" id="clarSubmitBtn">Ответить</button>
                </div>
            </div>
        </div>`);
    const modal = new bootstrap.Modal(el);
    const threadEl = el.querySelector('#cvChatThread');
    const pillsEl = el.querySelector('#clarPillsBar');
    const errBox = el.querySelector('#clarError');
    let submitBtn = el.querySelector('#clarSubmitBtn');
    let language = state.language;

    function render() {
        pillsEl.innerHTML = renderClarPills(state.pending);
        threadEl.innerHTML = renderClarThread(state.history, state.pending);
        submitBtn.disabled = state.pending.length === 0;
        threadEl.scrollTop = threadEl.scrollHeight;
    }
    render();

    // Clicking a skill pill jumps the thread to that question and focuses its answer box, rather
    // than filtering anything out — every pending answer is still submitted together.
    pillsEl.addEventListener('click', (e) => {
        const pill = e.target.closest('.clar-skill-pill');
        if (!pill) return;
        pillsEl.querySelectorAll('.clar-skill-pill').forEach(p => p.classList.remove('active'));
        pill.classList.add('active');
        const target = threadEl.querySelector('#clarQ' + pill.dataset.idx);
        target?.scrollIntoView({ block: 'start', behavior: 'smooth' });
        threadEl.querySelector('#clarAns' + pill.dataset.idx)?.focus();
    });

    submitBtn.addEventListener('click', async () => {
        const answers = [];
        el.querySelectorAll('.clar-answer').forEach(ta => {
            const val = ta.value.trim();
            if (val) answers.push({ project: ta.dataset.project, skill: ta.dataset.skill, answer: val });
        });
        if (answers.length === 0) {
            errBox.innerHTML = '<div class="alert alert-danger py-2 small mb-0">Заполните хотя бы один ответ.</div>';
            return;
        }
        errBox.innerHTML = '';
        submitBtn.disabled = true;
        el.querySelectorAll('.clar-answer').forEach(ta => ta.disabled = true);
        threadEl.insertAdjacentHTML('beforeend',
            '<div id="cvChatStatus" class="text-muted small mb-2"><span class="spinner-border spinner-border-sm me-1"></span>Генерация обновлённого CV…</div>');
        threadEl.scrollTop = threadEl.scrollHeight;

        let resp;
        try {
            resp = await answerClarifications(jobId, language, answers);
        } catch {
            el.querySelector('#cvChatStatus')?.remove();
            errBox.innerHTML = '<div class="alert alert-danger py-2 small mb-0">Сетевая ошибка, попробуйте ещё раз.</div>';
            submitBtn.disabled = false;
            el.querySelectorAll('.clar-answer').forEach(ta => ta.disabled = false);
            return;
        }
        const data = await resp.json().catch(() => ({}));
        if (!resp.ok) {
            el.querySelector('#cvChatStatus')?.remove();
            errBox.innerHTML = `<div class="alert alert-danger py-2 small mb-0">${escapeHtml(data.error || ('Status ' + resp.status))}</div>`;
            submitBtn.disabled = false;
            el.querySelectorAll('.clar-answer').forEach(ta => ta.disabled = false);
            return;
        }

        // Same underlying regenerate-the-whole-CV mechanism as a normal generation, just driven
        // from inside the still-open chat modal instead of a detached background poll — see the
        // header comment for what each outcome does to the thread.
        generating.add(jobId);
        setBtnState(jobId, 'generating');
        let result;
        try {
            result = await pollCvGenerate(data.id);
        } catch (err) {
            result = { status: 'FAILED', error: err.message || 'Polling failed' };
        } finally {
            generating.delete(jobId);
        }
        el.querySelector('#cvChatStatus')?.remove();

        if (result.status === 'NEEDS_INPUT') {
            generatedSet().delete(jobId);
            errorSet().delete(jobId);
            needsInputSet().add(jobId);
            setBtnState(jobId, 'needs-input');
            try {
                state = await fetchClarificationState(jobId);
                language = state.language || language;
            } catch { /* keep the just-answered thread visible if the refetch fails */ }
            render();
            return;
        }

        if (result.status !== 'DONE') {
            // A failed retry never overwrites an existing working CV (see markErrorIfAbsent) — only
            // reflect the error state when there wasn't already a generated CV to fall back to.
            const hadGenerated = generatedSet().has(jobId);
            if (!hadGenerated) {
                errorSet().add(jobId);
                needsInputSet().delete(jobId);
            }
            setBtnState(jobId, hadGenerated ? 'generated' : 'error');
            threadEl.insertAdjacentHTML('beforeend',
                `<div class="alert alert-danger py-2 small mb-0">${escapeHtml(result.error || 'Generation failed')}</div>`);
            threadEl.scrollTop = threadEl.scrollHeight;
            return;
        }

        generatedSet().add(jobId);
        errorSet().delete(jobId);
        needsInputSet().delete(jobId);
        let atsWarn = false;
        try {
            const metaResp = await getGeneratedCv(jobId);
            if (metaResp.ok) atsWarn = !!(await metaResp.json().catch(() => ({})))?.atsWarning;
        } catch { /* meta fetch is best-effort; fall back to the plain generated look */ }
        if (atsWarn) atsWarningSet().add(jobId); else atsWarningSet().delete(jobId);
        setBtnState(jobId, atsWarn ? 'ats-warning' : 'generated');

        threadEl.insertAdjacentHTML('beforeend',
            '<div class="alert alert-success py-2 small mb-0"><i class="bi bi-check-circle-fill me-1"></i>CV обновлён.</div>');
        threadEl.scrollTop = threadEl.scrollHeight;
        const viewBtn = document.createElement('button');
        viewBtn.type = 'button';
        viewBtn.className = 'btn btn-success btn-sm';
        viewBtn.textContent = 'Посмотреть CV';
        viewBtn.addEventListener('click', () => { modal.hide(); openPreviewModal(jobId); });
        submitBtn.replaceWith(viewBtn);
        submitBtn = viewBtn;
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
    // A pending clarification is the most actionable state — route to the chat modal before the
    // generated/error preview check (a NEEDS_INPUT row has no CV to preview anyway).
    if (btn.dataset.needsInput === 'true' || needsInputSet().has(jobId)) {
        openClarificationChat(jobId);
    } else if (btn.dataset.generated === 'true' || generatedSet().has(jobId)
        || btn.dataset.error === 'true' || errorSet().has(jobId)) {
        openPreviewModal(jobId);
    } else {
        openGenerateModal(jobId);
    }
});

// --- reload recovery ---

// Runs once per page load: restores the spinner for every jobId the server still reports as
// queued/running (window._generatingCvJobIds, derived from the durable llm_processing_queue
// table — see VacanciesController), then polls each until it resolves. Without this, a reload
// during an in-flight generation would fall back to whatever generated/error/needs-input state
// was last persisted (usually "none"), losing the spinner even though the generation is still
// running server-side — same fix as cover-letter-generate.js's recoverInFlightGenerations.
function recoverInFlightGenerations() {
    for (const jobId of window._generatingCvJobIds || []) {
        generating.add(jobId);
        setBtnState(jobId, 'generating');
        pollRecovery(jobId);
    }
}

// A row for a jobId already in `generating` (added above, or via a fresh generate click) can be
// appended to the DOM later than that — infinite-scroll and temp-filters both build rows lazily,
// well after this module's initial recoverInFlightGenerations() pass. findBtn() failed silently
// at that point (setBtnState is a no-op when the button isn't in the DOM yet — see above), so the
// jobId stayed stuck in `generating` (blocking clicks) while the freshly-rendered button kept
// showing its default icon instead of the spinner. Row-appenders (api.js, temp-filters.js)
// dispatch this event right after inserting each row so the spinner gets applied retroactively.
document.addEventListener('job-row-rendered', (e) => {
    const jobId = e.detail?.jobId;
    if (jobId && generating.has(jobId)) setBtnState(jobId, 'generating');
});

async function pollRecovery(jobId) {
    for (;;) {
        let resp;
        try {
            resp = await getGeneratedCv(jobId);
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
        if (meta.status === 'NEEDS_INPUT') {
            needsInputSet().add(jobId);
            generatedSet().delete(jobId);
            errorSet().delete(jobId);
            setBtnState(jobId, 'needs-input');
        } else if (meta.status === 'ERROR') {
            errorSet().add(jobId);
            generatedSet().delete(jobId);
            needsInputSet().delete(jobId);
            setBtnState(jobId, 'error');
        } else {
            generatedSet().add(jobId);
            errorSet().delete(jobId);
            needsInputSet().delete(jobId);
            if (meta.atsWarning) atsWarningSet().add(jobId); else atsWarningSet().delete(jobId);
            setBtnState(jobId, meta.atsWarning ? 'ats-warning' : 'generated');
        }
        return;
    }
}

recoverInFlightGenerations();
