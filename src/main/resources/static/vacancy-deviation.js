// Deviation-score pill in the vacancies table's Company column: click to compare the current
// vacancy against the candidate's own prior application(s) at the same company, click again to
// view the breakdown. Structural twin of cv-match.js, minus the interview/retrain widgets.

import { escapeHtml, deviationScoreClass } from './utils.js';
import { requestVacancyDeviation, getVacancyDeviationStatus, getVacancyDeviationQueue, clearVacancyDeviation } from './api.js';

function setButtonState(btn, { queued, score, comparedToTitle, lastError }) {
    btn.classList.remove('waiting', 'score-green', 'score-yellow', 'score-red', 'score-error');
    btn.title = '';
    if (queued) {
        btn.classList.add('waiting');
        btn.innerHTML = '<i class="bi bi-hourglass-split"></i>';
        return;
    }
    if (score !== null && score !== undefined) {
        btn.classList.add(deviationScoreClass(score));
        btn.innerHTML = `<span>${score > 0 ? '+' : ''}${score}%</span>`;
        btn.title = 'vs: ' + (comparedToTitle || '');
        return;
    }
    if (lastError) {
        btn.classList.add('score-error');
        btn.innerHTML = '<i class="bi bi-exclamation-triangle"></i>';
        btn.title = lastError;
        return;
    }
    btn.innerHTML = '<i class="bi bi-arrow-left-right"></i>';
}

function renderList(items, emptyLabel) {
    return items && items.length
        ? `<ul class="mb-0">${items.map(i => `<li>${escapeHtml(i)}</li>`).join('')}</ul>`
        : `<p class="text-muted small mb-0">${emptyLabel}</p>`;
}

function showDeviationModal(jobId, btn, { score, summary, comparedToTitle, detail }) {
    const existing = document.getElementById('deviationModal');
    if (existing) existing.remove();

    const tech = detail?.techStackChanges || {};
    const exp = detail?.experienceLevel || {};
    const resp = detail?.responsibilitiesChanges || {};
    const cond = detail?.conditionsAndBenefits || {};

    const el = document.createElement('div');
    el.className = 'modal fade';
    el.id = 'deviationModal';
    el.setAttribute('tabindex', '-1');
    el.innerHTML = `
        <div class="modal-dialog modal-lg">
            <div class="modal-content">
                <div class="modal-header">
                    <h5 class="modal-title">Deviation: ${score != null ? (score > 0 ? '+' : '') + score + '%' : '—'}</h5>
                    <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                </div>
                <div class="modal-body">
                    <p class="text-muted small">Compared to: <strong>${escapeHtml(comparedToTitle || '—')}</strong></p>
                    <p>${escapeHtml(summary || 'No summary reported')}</p>
                    <hr>
                    <h6>Tech stack</h6>
                    <div class="row">
                        <div class="col-4"><div class="small text-success fw-bold">Added</div>${renderList(tech.added, '—')}</div>
                        <div class="col-4"><div class="small text-danger fw-bold">Removed</div>${renderList(tech.removed, '—')}</div>
                        <div class="col-4"><div class="small text-muted fw-bold">Unchanged</div>${renderList(tech.unchanged, '—')}</div>
                    </div>
                    <hr>
                    <h6>Experience level</h6>
                    <p class="mb-0 small">${escapeHtml(exp.previous || '—')} &rarr; ${escapeHtml(exp.current || '—')} (${escapeHtml(exp.delta || '—')})</p>
                    <hr>
                    <h6>Responsibilities</h6>
                    <div class="row">
                        <div class="col-6"><div class="small text-success fw-bold">New</div>${renderList(resp.newResponsibilities, '—')}</div>
                        <div class="col-6"><div class="small text-danger fw-bold">Removed</div>${renderList(resp.removedResponsibilities, '—')}</div>
                    </div>
                    <hr>
                    <h6>Conditions &amp; benefits</h6>
                    <p class="mb-1 small">Salary: ${escapeHtml(cond.salaryChange || 'not specified')}</p>
                    <p class="mb-1 small">Work mode: ${escapeHtml(cond.workModeChange || 'no change')}</p>
                    ${renderList(cond.otherChanges, '')}
                </div>
                <div class="modal-footer">
                    <button type="button" class="btn btn-outline-danger" id="deviationClearBtn">Очистить результаты</button>
                    <button type="button" class="btn btn-secondary" data-bs-dismiss="modal">Close</button>
                </div>
            </div>
        </div>`;
    document.body.appendChild(el);

    const modal = new bootstrap.Modal(el);
    document.getElementById('deviationClearBtn').addEventListener('click', async () => {
        try {
            await clearVacancyDeviation(jobId);
            setButtonState(btn, { queued: false, score: null });
            modal.hide();
        } catch (e) {
            alert('Failed to clear results: ' + e.message);
        }
    });
    el.addEventListener('hidden.bs.modal', () => el.remove());
    modal.show();
}

function initDeviationButtons() {
    document.addEventListener('click', async (e) => {
        const btn = e.target.closest('.deviation-btn');
        if (!btn) return;

        const jobId = btn.dataset.id;
        if (btn.classList.contains('waiting')) return;

        const hasScore = btn.classList.contains('score-green')
            || btn.classList.contains('score-yellow')
            || btn.classList.contains('score-red');

        if (hasScore) {
            try {
                const data = await getVacancyDeviationStatus(jobId);
                showDeviationModal(jobId, btn, data);
            } catch (err) {
                alert('Failed to load deviation details: ' + err.message);
            }
            return;
        }

        setButtonState(btn, { queued: true, score: null });
        try {
            const resp = await requestVacancyDeviation(jobId);
            if (!resp.ok) {
                const body = await resp.json().catch(() => ({}));
                throw new Error(body.message || 'Status ' + resp.status);
            }
        } catch (err) {
            setButtonState(btn, { queued: false, score: null });
            alert('Failed to queue vacancy comparison: ' + err.message);
        }
    });
}

async function pollQueue() {
    try {
        const queueItems = await getVacancyDeviationQueue();
        const waitingButtons = document.querySelectorAll('.deviation-btn.waiting');
        if (waitingButtons.length === 0) return;

        const queued = new Map(queueItems.map(i => [i.jobId, i]));
        for (const btn of waitingButtons) {
            const jobId = btn.dataset.id;
            if (queued.has(jobId)) continue;
            try {
                const data = await getVacancyDeviationStatus(jobId);
                setButtonState(btn, data);
            } catch (e) {
                // transient — retry next poll
            }
        }
    } catch (e) {
        // ignore transient polling failures
    }
}

document.addEventListener('DOMContentLoaded', () => {
    initDeviationButtons();
    pollQueue();
    setInterval(pollQueue, 3000);
});
