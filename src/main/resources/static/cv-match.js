// CV match score button: click to score, click again to view matches/differences

import { escapeHtml, escapeAttr, cvMatchScoreClass } from './utils.js';
import { requestCvMatch, getCvMatchStatus, getCvMatchQueue, clearCvMatch, getCvMatchRateLimitStatus, getActiveLlmProvider, setActiveLlmProvider, captureTrainingExample, submitKnowledgeBankInterview, getKnownKnowledgeBankSkills } from './api.js';
import { openKnowledgeBankInterviewDialog } from './knowledge-bank-dialog.js';

function setButtonState(btn, { queued, score, lastError }) {
    btn.classList.remove('waiting', 'score-green', 'score-yellow', 'score-red', 'score-error');
    btn.title = '';
    if (queued) {
        btn.classList.add('waiting');
        btn.innerHTML = '<i class="bi bi-hourglass-split"></i>';
        return;
    }
    if (score !== null && score !== undefined) {
        btn.classList.add(cvMatchScoreClass(score));
        btn.innerHTML = `<span>${score}%</span>`;
        return;
    }
    if (lastError) {
        btn.classList.add('score-error');
        btn.innerHTML = '<i class="bi bi-exclamation-triangle"></i>';
        btn.title = lastError;
        return;
    }
    btn.innerHTML = '<i class="bi bi-percent"></i>';
}

async function showCvMatchModal(jobId, btn, { score, matches, differences, requiredSkills }) {
    const existing = document.getElementById('cvMatchModal');
    if (existing) existing.remove();

    // Best-effort: a failed lookup just leaves every pill outlined rather than blocking the modal.
    const knownSkills = new Set((await getKnownKnowledgeBankSkills()).map(s => s.toLowerCase()));

    const renderList = (items, emptyLabel) => items && items.length
        ? `<ul class="mb-0">${items.map(i => `<li>${escapeHtml(i)}</li>`).join('')}</ul>`
        : `<p class="text-muted small mb-0">${emptyLabel}</p>`;

    // Every extracted skill/difference gets an interview button unconditionally — deliberately NOT
    // gated on whether the knowledge bank already covers it: re-answering an existing
    // (project, skill) pair is an intentional way to refine it (the upsert overwrites rather than
    // duplicating). The button treats the item text as an opaque knowledge-bank key either way, so
    // reusing it for "Differences" (free-text gaps) works the same as for "Required skills" tokens.
    // The pill itself is still filled in solid once the skill is already in the bank, as a visual cue
    // that it's likely already covered (see kb-skill-pill/.kb-covered in vacancies.css).
    const renderSkills = (items, emptyLabel) => items && items.length
        ? `<ul class="list-unstyled mb-0">${items.map(s => {
            const covered = knownSkills.has(s.trim().toLowerCase());
            return `
            <li class="d-flex align-items-center gap-2 mb-1">
                <span class="skill-filter-pill kb-skill-pill${covered ? ' kb-covered' : ''}"
                      title="${covered ? 'Уже есть в банке знаний' : 'Ещё не в банке знаний'}">${escapeHtml(s)}</span>
                <button type="button" class="btn btn-sm btn-outline-primary interview-skill-btn"
                        data-job-id="${escapeAttr(jobId)}" data-skill="${escapeAttr(s)}"
                        title="Рассказать об этом навыке — ответ попадёт в банк знаний">
                    <i class="bi bi-chat-left-question"></i>
                </button>
            </li>`;
        }).join('')}</ul>`
        : `<p class="text-muted small mb-0">${emptyLabel}</p>`;

    const el = document.createElement('div');
    el.className = 'modal fade';
    el.id = 'cvMatchModal';
    el.setAttribute('tabindex', '-1');
    el.innerHTML = `
        <div class="modal-dialog modal-lg">
            <div class="modal-content">
                <div class="modal-header">
                    <h5 class="modal-title">CV match: ${score != null ? score + '%' : '—'}</h5>
                    <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                </div>
                <div class="modal-body">
                    <h6 class="text-success">Matches</h6>
                    ${renderList(matches, 'No matches reported')}
                    <hr>
                    <h6 class="text-danger">Differences</h6>
                    ${renderSkills(differences, 'No differences reported')}
                    <hr>
                    <h6 class="text-primary">Required skills</h6>
                    ${renderSkills(requiredSkills, 'No required skills extracted')}
                </div>
                <div class="modal-footer">
                    <button type="button" class="btn btn-outline-danger" id="cvMatchClearBtn">Очистить результаты</button>
                    <button type="button" class="btn btn-outline-warning me-auto" id="cvMatchRetrainBtn">Сформировать данные для дообучения</button>
                    <button type="button" class="btn btn-secondary" data-bs-dismiss="modal">Close</button>
                </div>
            </div>
        </div>`;
    document.body.appendChild(el);

    const modal = new bootstrap.Modal(el);
    document.getElementById('cvMatchClearBtn').addEventListener('click', async () => {
        try {
            await clearCvMatch(jobId);
            setButtonState(btn, { queued: false, score: null });
            modal.hide();
        } catch (e) {
            alert('Failed to clear results: ' + e.message);
        }
    });
    // Captures this vacancy's last CV-match answer as a training example for the Retrain modal.
    // The modal only opens for an already-scored job, so a 400 ("never scored yet") is unexpected
    // here — it is still surfaced verbatim rather than as a generic failure.
    const retrainBtn = document.getElementById('cvMatchRetrainBtn');
    retrainBtn.addEventListener('click', async () => {
        retrainBtn.disabled = true;
        try {
            const resp = await captureTrainingExample(jobId);
            if (!resp.ok) {
                const body = await resp.json().catch(() => ({}));
                throw new Error(body.message || body.error || 'Status ' + resp.status);
            }
            alert('Пример сохранён. Откройте «Retrain» на странице вакансий, чтобы получить эталонный ответ.');
        } catch (e) {
            alert('Не удалось сформировать данные для дообучения: ' + e.message);
        } finally {
            retrainBtn.disabled = false;
        }
    });
    el.addEventListener('hidden.bs.modal', () => el.remove());
    modal.show();
}

// "Interview me about this skill" — a deliberately lightweight capture widget: a fixed templated
// question, a project, a free-text answer. No LLM call is involved here (unrelated to
// cv-generate.js's clarification chat, which needs a GeneratedCv in NEEDS_INPUT and always
// re-triggers a full CV regeneration) — this just records a DRAFT "preliminary diagnosis"
// (KnowledgeBankManager#createDraft). The app-wide AI assistant widget (ai-assistant.js, every
// page) is what turns it into a confirmed knowledge-bank fact via a follow-up LLM dialogue.
function openInterviewDialog(jobId, skill) {
    openKnowledgeBankInterviewDialog(skill,
        (project, projectId, description) => submitKnowledgeBankInterview(jobId, skill, project, projectId, description),
        { skipDescription: true });
}

function initInterviewButtons() {
    document.addEventListener('click', (e) => {
        const btn = e.target.closest('.interview-skill-btn');
        if (!btn) return;
        openInterviewDialog(btn.dataset.jobId, btn.dataset.skill);
    });
}

function initCvMatchButtons() {
    document.addEventListener('click', async (e) => {
        const btn = e.target.closest('.cv-match-btn');
        if (!btn) return;

        const jobId = btn.dataset.id;

        if (btn.classList.contains('waiting')) return;

        const hasScore = btn.classList.contains('score-green')
            || btn.classList.contains('score-yellow')
            || btn.classList.contains('score-red');

        if (hasScore) {
            try {
                const data = await getCvMatchStatus(jobId);
                showCvMatchModal(jobId, btn, data);
            } catch (err) {
                alert('Failed to load CV match details: ' + err.message);
            }
            return;
        }

        setButtonState(btn, { queued: true, score: null });
        try {
            const resp = await requestCvMatch(jobId);
            if (!resp.ok) {
                const body = await resp.json().catch(() => ({}));
                throw new Error(body.message || 'Status ' + resp.status);
            }
        } catch (err) {
            setButtonState(btn, { queued: false, score: null });
            alert('Failed to queue CV match: ' + err.message);
        }
    });
}

function formatEta(seconds) {
    const m = Math.floor(seconds / 60);
    const s = seconds % 60;
    return m > 0 ? `${m}m ${s}s` : `${s}s`;
}

function updateQueueSummary(queueItems) {
    const el = document.getElementById('cvMatchQueueSummary');
    if (!el) return;
    if (!queueItems.length) {
        el.classList.add('d-none');
        el.textContent = '';
        return;
    }
    const totalEta = queueItems[queueItems.length - 1].etaSeconds;
    el.textContent = `Score queue: ${queueItems.length} · ~${formatEta(totalEta)} remaining`;
    el.classList.remove('d-none');
}

function formatUntil(untilEpochMillis) {
    const remainingMs = untilEpochMillis - Date.now();
    if (remainingMs <= 0) return 'скоро';
    const h = Math.floor(remainingMs / 3600000);
    const m = Math.floor((remainingMs % 3600000) / 60000);
    return h > 0 ? `~${h}ч ${m}м` : `~${m}м`;
}

async function pollRateLimitStatus() {
    const banner = document.getElementById('geminiQuotaExhaustedBanner');
    if (!banner) return;
    try {
        const {exhausted, untilEpochMillis} = await getCvMatchRateLimitStatus();
        if (exhausted) {
            banner.textContent = `Лимит запросов исчерпан по всем моделям. CV-match приостановлен, повтор через ${formatUntil(untilEpochMillis)}.`;
            banner.classList.remove('d-none');
        } else {
            banner.classList.add('d-none');
        }
    } catch (e) {
        // ignore transient polling failures
    }
}

async function pollQueue() {
    try {
        const queueItems = await getCvMatchQueue();
        updateQueueSummary(queueItems);

        const waitingButtons = document.querySelectorAll('.cv-match-btn.waiting');
        if (waitingButtons.length === 0) return;

        const queued = new Map(queueItems.map(i => [i.jobId, i]));
        for (const btn of waitingButtons) {
            const jobId = btn.dataset.id;
            const item = queued.get(jobId);
            if (item) {
                btn.title = `${item.position} job(s) ahead, ~${formatEta(item.etaSeconds)} remaining`;
                continue;
            }
            try {
                const data = await getCvMatchStatus(jobId);
                setButtonState(btn, data);
            } catch (e) {
                // transient — retry next poll
            }
        }
    } catch (e) {
        // ignore transient polling failures
    }
}

async function initLlmProviderSelect() {
    const select = document.getElementById('llmProviderSelect');
    if (!select) return;
    select.value = await getActiveLlmProvider();
    select.addEventListener('change', async () => {
        select.disabled = true;
        try {
            const resp = await setActiveLlmProvider(select.value);
            if (!resp.ok) throw new Error('Status ' + resp.status);
        } catch (err) {
            alert('Failed to switch LLM provider: ' + err.message);
        } finally {
            select.disabled = false;
        }
    });
}

document.addEventListener('DOMContentLoaded', () => {
    initCvMatchButtons();
    initInterviewButtons();
    initLlmProviderSelect();
    pollQueue();
    pollRateLimitStatus();
    setInterval(pollQueue, 3000);
    setInterval(pollRateLimitStatus, 3000);
});
