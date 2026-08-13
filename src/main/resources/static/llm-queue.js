// "LLM queue" button on /vacancies — dropdown showing RateLimiterService's shared queue (all request types).
// Reuses GET /api/llm-config/status (same endpoint/shape llm-config.js polls for its full queue table).

import { escapeHtml } from './utils.js';
import { apiFetch } from './api.js';

const btn = document.getElementById('llmQueueBtn');
const popup = document.getElementById('llmQueuePopup');
const body = document.getElementById('llmQueuePopupBody');
const totalEl = document.getElementById('llmQueuePopupTotal');
const configWarningBadge = document.getElementById('llmConfigWarningBadge');

let pollTimer = null;
const CONFIG_WARNING_POLL_INTERVAL_MS = 30000;

function formatEta(seconds) {
    if (seconds <= 0) return 'now';
    const m = Math.floor(seconds / 60);
    const s = seconds % 60;
    return m > 0 ? `${m}m ${s}s` : `${s}s`;
}

async function refresh() {
    try {
        const resp = await apiFetch('/api/llm-config/status');
        const data = await resp.json();
        const items = data.llmQueue || [];
        body.innerHTML = items.length
            ? items.map(i => `<tr><td>${escapeHtml(i.type)}</td><td>${escapeHtml(i.jobId || '—')}</td><td>${escapeHtml(i.model || '—')}</td><td>${formatEta(i.etaSeconds)}</td></tr>`).join('')
            : '<tr><td colspan="4" class="text-muted small">No pending requests</td></tr>';
        totalEl.textContent = data.llmQueueTotal ?? 0;
    } catch (err) {
        // ignore transient polling failures
    }
}

function openPopup() {
    popup.classList.add('show');
    refresh();
    pollTimer = setInterval(refresh, 3000);
}

function closePopup() {
    popup.classList.remove('show');
    if (pollTimer) {
        clearInterval(pollTimer);
        pollTimer = null;
    }
}

btn.addEventListener('click', (e) => {
    e.stopPropagation();
    if (popup.classList.contains('show')) {
        closePopup();
    } else {
        openPopup();
    }
});

document.addEventListener('click', (e) => {
    if (popup.classList.contains('show') && !popup.contains(e.target) && e.target !== btn) {
        closePopup();
    }
});

// Independent of the popup's open/closed state — a stale/retired model (Gemini 404) should keep
// warning on the navbar even while the queue popup is never opened.
async function refreshConfigWarning() {
    if (!configWarningBadge) return;
    try {
        const resp = await apiFetch('/api/llm-config/status');
        const data = await resp.json();
        configWarningBadge.classList.toggle('d-none', !data.hasUnavailableModels);
    } catch (err) {
        // ignore transient polling failures
    }
}

refreshConfigWarning();
setInterval(refreshConfigWarning, CONFIG_WARNING_POLL_INTERVAL_MS);
