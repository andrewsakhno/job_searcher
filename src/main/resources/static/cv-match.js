// CV match score button: click to score, click again to view matches/differences

import { escapeHtml, cvMatchScoreClass } from './utils.js';
import { requestCvMatch, getCvMatchStatus, getCvMatchQueue, clearCvMatch } from './api.js';

function setButtonState(btn, { queued, score }) {
    btn.classList.remove('waiting', 'score-green', 'score-yellow', 'score-red');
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
    btn.innerHTML = '<i class="bi bi-percent"></i>';
}

function showCvMatchModal(jobId, btn, { score, matches, differences }) {
    const existing = document.getElementById('cvMatchModal');
    if (existing) existing.remove();

    const renderList = (items, emptyLabel) => items && items.length
        ? `<ul class="mb-0">${items.map(i => `<li>${escapeHtml(i)}</li>`).join('')}</ul>`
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
                    ${renderList(differences, 'No differences reported')}
                </div>
                <div class="modal-footer">
                    <button type="button" class="btn btn-outline-danger me-auto" id="cvMatchClearBtn">Очистить результаты</button>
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
    el.addEventListener('hidden.bs.modal', () => el.remove());
    modal.show();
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

document.addEventListener('DOMContentLoaded', () => {
    initCvMatchButtons();
    pollQueue();
    setInterval(pollQueue, 3000);
});
