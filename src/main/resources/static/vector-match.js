// Vector-match button: click to score (synchronous, no LLM call — cached skill embeddings only),
// click again to view the missing-skills breakdown. Structural sibling of cv-match.js, minus the
// queue/polling machinery that one needs for its LLM generation call.

import { escapeHtml, escapeAttr, vectorMatchScoreClass } from './utils.js';
import { requestVectorMatch, getVectorMatchStatus, clearVectorMatch } from './api.js';

function setButtonState(btn, { score }) {
    btn.classList.remove('score-green', 'score-yellow', 'score-red');
    if (score !== null && score !== undefined) {
        btn.classList.add(vectorMatchScoreClass(score));
        btn.innerHTML = `<span>${score}%</span>`;
        return;
    }
    btn.innerHTML = '<i class="bi bi-diagram-3"></i>';
}

function showVectorMatchModal(jobId, btn, { score, matchedSkills, missingSkills }) {
    const existing = document.getElementById('vectorMatchModal');
    if (existing) existing.remove();

    const renderList = (items, emptyLabel) => items && items.length
        ? `<ul class="list-unstyled mb-0">${items.map(i => `<li><span class="skill-filter-pill">${escapeHtml(i)}</span></li>`).join('')}</ul>`
        : `<p class="text-muted small mb-0">${emptyLabel}</p>`;

    const el = document.createElement('div');
    el.className = 'modal fade';
    el.id = 'vectorMatchModal';
    el.setAttribute('tabindex', '-1');
    el.innerHTML = `
        <div class="modal-dialog modal-lg">
            <div class="modal-content">
                <div class="modal-header">
                    <h5 class="modal-title">Vector match (free, no LLM): ${score != null ? score + '%' : '—'}</h5>
                    <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                </div>
                <div class="modal-body">
                    <p class="text-muted small">Доля структурированных требуемых скиллов вакансии, покрытых вашими (candidate_skills на /profile) — без вызова LLM, только сравнение эмбеддингов.</p>
                    <h6 class="text-success">Совпадающие скиллы</h6>
                    ${renderList(matchedSkills, 'Нет совпадений')}
                    <hr>
                    <h6 class="text-danger">Не хватает</h6>
                    ${renderList(missingSkills, 'Нет недостающих скиллов')}
                </div>
                <div class="modal-footer">
                    <button type="button" class="btn btn-outline-danger" id="vectorMatchClearBtn">Очистить результаты</button>
                    <button type="button" class="btn btn-secondary" data-bs-dismiss="modal">Close</button>
                </div>
            </div>
        </div>`;
    document.body.appendChild(el);

    const modal = new bootstrap.Modal(el);
    document.getElementById('vectorMatchClearBtn').addEventListener('click', async () => {
        try {
            await clearVectorMatch(jobId);
            setButtonState(btn, { score: null });
            modal.hide();
        } catch (e) {
            alert('Failed to clear results: ' + e.message);
        }
    });
    el.addEventListener('hidden.bs.modal', () => el.remove());
    modal.show();
}

function initVectorMatchButtons() {
    document.addEventListener('click', async (e) => {
        const btn = e.target.closest('.vector-match-btn');
        if (!btn) return;

        const jobId = btn.dataset.id;
        const hasScore = btn.classList.contains('score-green')
            || btn.classList.contains('score-yellow')
            || btn.classList.contains('score-red');

        if (hasScore) {
            try {
                const data = await getVectorMatchStatus(jobId);
                showVectorMatchModal(jobId, btn, data);
            } catch (err) {
                alert('Failed to load vector match details: ' + err.message);
            }
            return;
        }

        btn.disabled = true;
        btn.innerHTML = '<span class="spinner-border spinner-border-sm"></span>';
        try {
            const resp = await requestVectorMatch(jobId);
            const body = await resp.json().catch(() => ({}));
            if (!resp.ok) throw new Error(body.error || 'Status ' + resp.status);
            setButtonState(btn, body);
        } catch (err) {
            setButtonState(btn, { score: null });
            alert('Failed to compute vector match: ' + err.message);
        } finally {
            btn.disabled = false;
        }
    });
}

document.addEventListener('DOMContentLoaded', initVectorMatchButtons);
