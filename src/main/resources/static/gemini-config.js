// Gemini config page functionality

import { pollGeminiRequest } from './api.js';

const apiKeyInput = document.getElementById('geminiApiKey');
const verifyBtn = document.getElementById('verifyBtn');
const verifySpinner = document.getElementById('verifySpinner');
const verifyError = document.getElementById('verifyError');
const modelSelectWrap = document.getElementById('modelSelectWrap');
const modelSelect = document.getElementById('geminiModel');
const saveConfigBtn = document.getElementById('saveConfigBtn');
const saveConfigSpinner = document.getElementById('saveConfigSpinner');
const saveConfigMsg = document.getElementById('saveConfigMsg');
const currentConfigInfo = document.getElementById('currentConfigInfo');
const queueSizeEl = document.getElementById('queueSize');
const cvMatchQueueBody = document.getElementById('cvMatchQueueBody');
const cvMatchQueueTotalEl = document.getElementById('cvMatchQueueTotal');
const rateLimitIntervalInput = document.getElementById('rateLimitIntervalSecs');
const saveRateLimitBtn = document.getElementById('saveRateLimitBtn');
const saveRateLimitSpinner = document.getElementById('saveRateLimitSpinner');
const saveRateLimitMsg = document.getElementById('saveRateLimitMsg');
const effectiveIntervalEl = document.getElementById('effectiveIntervalSecs');
const cvMatchPauseBtn = document.getElementById('cvMatchPauseBtn');
const cvMatchStopClearBtn = document.getElementById('cvMatchStopClearBtn');

let cvMatchQueuePaused = false;

function formatEta(seconds) {
    if (seconds <= 0) return 'now';
    const m = Math.floor(seconds / 60);
    const s = seconds % 60;
    return m > 0 ? `${m}m ${s}s` : `${s}s`;
}

function renderCvMatchQueue(data) {
    const items = data.cvMatchQueue || [];
    cvMatchQueueBody.innerHTML = items.length
        ? items.map(i => `<tr><td>${i.jobId}</td><td>${formatEta(i.etaSeconds)}</td></tr>`).join('')
        : '<tr><td colspan="2" class="text-muted small">No pending CV-match requests</td></tr>';
    cvMatchQueueTotalEl.textContent = data.cvMatchQueueTotal ?? 0;
    cvMatchQueuePaused = !!data.cvMatchQueuePaused;
    cvMatchPauseBtn.textContent = cvMatchQueuePaused ? 'Возобновить' : 'Приостановить';
    cvMatchPauseBtn.classList.toggle('btn-outline-warning', !cvMatchQueuePaused);
    cvMatchPauseBtn.classList.toggle('btn-warning', !!data.cvMatchQueuePaused);
}

async function loadCurrentConfig() {
    const resp = await fetch('/api/gemini-config');
    const data = await resp.json();
    if (data.hasApiKey) {
        currentConfigInfo.textContent = `Current: ${data.apiKeyMasked} — model: ${data.model || '—'}`;
    }
    rateLimitIntervalInput.value = data.rateLimitIntervalSecs || 60;
    queueSizeEl.textContent = data.queueSize ?? 0;
    effectiveIntervalEl.textContent = data.effectiveIntervalSecs ?? '—';
    renderCvMatchQueue(data);
}

async function refreshQueueSize() {
    try {
        const resp = await fetch('/api/gemini-config');
        const data = await resp.json();
        queueSizeEl.textContent = data.queueSize ?? 0;
        effectiveIntervalEl.textContent = data.effectiveIntervalSecs ?? '—';
        renderCvMatchQueue(data);
    } catch (err) {
        // ignore transient polling failures
    }
}

setInterval(refreshQueueSize, 3000);

function resetModelSelection() {
    modelSelect.innerHTML = '';
    modelSelectWrap.classList.add('d-none');
    saveConfigBtn.disabled = true;
}

verifyBtn.addEventListener('click', async () => {
    const apiKey = apiKeyInput.value.trim();
    verifyError.textContent = '';
    saveConfigMsg.textContent = '';
    resetModelSelection();

    if (!apiKey) {
        verifyError.textContent = 'Enter an API key first';
        return;
    }

    verifyBtn.disabled = true;
    verifySpinner.classList.remove('d-none');

    try {
        const resp = await fetch('/api/gemini-config/verify', {
            method: 'POST',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({apiKey})
        });
        let data = await resp.json();
        if (!resp.ok) throw new Error(data.error || 'Status ' + resp.status);

        data = await pollGeminiRequest(`/api/gemini-config/verify/${data.id}`);
        if (data.status === 'FAILED' || data.error) throw new Error(data.error || 'Verification failed');

        if (!data.models || data.models.length === 0) {
            verifyError.textContent = 'No models available for this key';
            return;
        }

        modelSelect.innerHTML = data.models.map(m => `<option value="${m}">${m}</option>`).join('');
        modelSelectWrap.classList.remove('d-none');
        saveConfigBtn.disabled = false;
    } catch (err) {
        verifyError.textContent = err.message;
    } finally {
        verifyBtn.disabled = false;
        verifySpinner.classList.add('d-none');
    }
});

saveConfigBtn.addEventListener('click', async () => {
    const apiKey = apiKeyInput.value.trim();
    const model = modelSelect.value;
    if (!apiKey || !model) return;

    saveConfigBtn.disabled = true;
    saveConfigSpinner.classList.remove('d-none');
    saveConfigMsg.textContent = '';

    try {
        const resp = await fetch('/api/gemini-config', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({apiKey, model})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        saveConfigMsg.className = 'small mt-2 text-success';
        saveConfigMsg.textContent = 'Saved';
        apiKeyInput.value = '';
        resetModelSelection();
        loadCurrentConfig();
    } catch (err) {
        saveConfigMsg.className = 'small mt-2 text-danger';
        saveConfigMsg.textContent = 'Failed to save: ' + err.message;
        saveConfigBtn.disabled = false;
    } finally {
        saveConfigSpinner.classList.add('d-none');
    }
});

saveRateLimitBtn.addEventListener('click', async () => {
    const intervalSecs = parseInt(rateLimitIntervalInput.value, 10);
    saveRateLimitMsg.textContent = '';
    if (!Number.isInteger(intervalSecs) || intervalSecs <= 0) {
        saveRateLimitMsg.className = 'small text-danger';
        saveRateLimitMsg.textContent = 'Enter a positive number of seconds';
        return;
    }

    saveRateLimitBtn.disabled = true;
    saveRateLimitSpinner.classList.remove('d-none');

    try {
        const resp = await fetch('/api/gemini-config/rate-limit', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({intervalSecs})
        });
        const data = resp.status === 204 ? {} : await resp.json();
        if (!resp.ok) throw new Error(data.error || 'Status ' + resp.status);
        saveRateLimitMsg.className = 'small text-success';
        saveRateLimitMsg.textContent = 'Saved';
    } catch (err) {
        saveRateLimitMsg.className = 'small text-danger';
        saveRateLimitMsg.textContent = 'Failed to save: ' + err.message;
    } finally {
        saveRateLimitBtn.disabled = false;
        saveRateLimitSpinner.classList.add('d-none');
    }
});

cvMatchPauseBtn.addEventListener('click', async () => {
    cvMatchPauseBtn.disabled = true;
    try {
        const resp = await fetch('/api/jobs/cv-match/queue/paused', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({paused: !cvMatchQueuePaused})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        cvMatchQueuePaused = !cvMatchQueuePaused;
        await refreshQueueSize();
    } catch (err) {
        // ignore transient failures; next poll will reflect the actual state
    } finally {
        cvMatchPauseBtn.disabled = false;
    }
});

cvMatchStopClearBtn.addEventListener('click', async () => {
    cvMatchStopClearBtn.disabled = true;
    try {
        const resp = await fetch('/api/jobs/cv-match/queue', {method: 'DELETE'});
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await refreshQueueSize();
    } catch (err) {
        // ignore transient failures; next poll will reflect the actual state
    } finally {
        cvMatchStopClearBtn.disabled = false;
    }
});

loadCurrentConfig();
