// Gemini config page functionality

import { pollGeminiRequest } from './api.js';

const apiKeyInput = document.getElementById('geminiApiKey');
const verifyBtn = document.getElementById('verifyBtn');
const verifySpinner = document.getElementById('verifySpinner');
const verifyError = document.getElementById('verifyError');
const modelSelectWrap = document.getElementById('modelSelectWrap');
const modelCheckboxList = document.getElementById('modelCheckboxList');
const saveConfigBtn = document.getElementById('saveConfigBtn');
const saveConfigSpinner = document.getElementById('saveConfigSpinner');
const saveConfigMsg = document.getElementById('saveConfigMsg');
const currentConfigInfo = document.getElementById('currentConfigInfo');
const queueSizeEl = document.getElementById('queueSize');
const cvMatchQueueBody = document.getElementById('cvMatchQueueBody');
const cvMatchQueueTotalEl = document.getElementById('cvMatchQueueTotal');
const rateLimitIntervalInput = document.getElementById('rateLimitIntervalSecs');
const quotaMaxAttemptsInput = document.getElementById('quotaMaxAttempts');
const allModelsExhaustedWaitHoursInput = document.getElementById('allModelsExhaustedWaitHours');
const saveRateLimitBtn = document.getElementById('saveRateLimitBtn');
const saveRateLimitSpinner = document.getElementById('saveRateLimitSpinner');
const saveRateLimitMsg = document.getElementById('saveRateLimitMsg');
const effectiveIntervalEl = document.getElementById('effectiveIntervalSecs');
const quotaExhaustedNoticeEl = document.getElementById('quotaExhaustedNotice');
const cvMatchPauseBtn = document.getElementById('cvMatchPauseBtn');
const cvMatchStopClearBtn = document.getElementById('cvMatchStopClearBtn');

let cvMatchQueuePaused = false;

// Cascade order (heaviest first, lightest last) = the order models were checked in, tracked separately from DOM order.
let selectedModelOrder = [];

function formatEta(seconds) {
    if (seconds <= 0) return 'now';
    const m = Math.floor(seconds / 60);
    const s = seconds % 60;
    return m > 0 ? `${m}m ${s}s` : `${s}s`;
}

function renderQuotaExhausted(data) {
    if (!data.quotaExhausted) {
        quotaExhaustedNoticeEl.classList.add('d-none');
        return;
    }
    const until = new Date(data.quotaExhaustedUntilMillis).toLocaleString();
    quotaExhaustedNoticeEl.textContent = `Все модели исчерпаны — новые CV-match задачи заблокированы до ${until}.`;
    quotaExhaustedNoticeEl.classList.remove('d-none');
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
        const models = data.models && data.models.length ? data.models.join(' → ') : '—';
        currentConfigInfo.textContent = `Current: ${data.apiKeyMasked} — models (heaviest → lightest): ${models}`;
    }
    rateLimitIntervalInput.value = data.rateLimitIntervalSecs || 60;
    quotaMaxAttemptsInput.value = data.quotaMaxAttempts || 10;
    allModelsExhaustedWaitHoursInput.value = data.allModelsExhaustedWaitHours || 6;
    queueSizeEl.textContent = data.queueSize ?? 0;
    effectiveIntervalEl.textContent = data.effectiveIntervalSecs ?? '—';
    renderQuotaExhausted(data);
    renderCvMatchQueue(data);
}

async function refreshQueueSize() {
    try {
        const resp = await fetch('/api/gemini-config');
        const data = await resp.json();
        queueSizeEl.textContent = data.queueSize ?? 0;
        effectiveIntervalEl.textContent = data.effectiveIntervalSecs ?? '—';
        renderQuotaExhausted(data);
        renderCvMatchQueue(data);
    } catch (err) {
        // ignore transient polling failures
    }
}

setInterval(refreshQueueSize, 3000);

function resetModelSelection() {
    modelCheckboxList.innerHTML = '';
    modelSelectWrap.classList.add('d-none');
    selectedModelOrder = [];
    saveConfigBtn.disabled = true;
}

function updateOrderBadges() {
    modelCheckboxList.querySelectorAll('[data-model]').forEach(row => {
        const model = row.dataset.model;
        const badge = row.querySelector('.model-order-badge');
        const position = selectedModelOrder.indexOf(model);
        badge.textContent = position === -1 ? '' : String(position + 1);
        badge.classList.toggle('d-none', position === -1);
    });
    saveConfigBtn.disabled = selectedModelOrder.length === 0;
}

function renderModelCheckboxes(modelNames) {
    selectedModelOrder = [];
    modelCheckboxList.innerHTML = modelNames.map(m => `
        <label class="d-flex align-items-center gap-2 border rounded px-2 py-1" data-model="${m}">
            <input type="checkbox" class="form-check-input model-checkbox" value="${m}">
            <span class="badge bg-primary model-order-badge d-none"></span>
            <span>${m}</span>
        </label>
    `).join('');

    modelCheckboxList.querySelectorAll('.model-checkbox').forEach(cb => {
        cb.addEventListener('change', () => {
            const model = cb.value;
            if (cb.checked) {
                if (!selectedModelOrder.includes(model)) selectedModelOrder.push(model);
            } else {
                selectedModelOrder = selectedModelOrder.filter(m => m !== model);
            }
            updateOrderBadges();
        });
    });

    modelSelectWrap.classList.remove('d-none');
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

        renderModelCheckboxes(data.models);
    } catch (err) {
        verifyError.textContent = err.message;
    } finally {
        verifyBtn.disabled = false;
        verifySpinner.classList.add('d-none');
    }
});

saveConfigBtn.addEventListener('click', async () => {
    const apiKey = apiKeyInput.value.trim();
    if (!apiKey || selectedModelOrder.length === 0) return;

    saveConfigBtn.disabled = true;
    saveConfigSpinner.classList.remove('d-none');
    saveConfigMsg.textContent = '';

    try {
        const resp = await fetch('/api/gemini-config', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({apiKey, models: selectedModelOrder})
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
    const quotaMaxAttempts = parseInt(quotaMaxAttemptsInput.value, 10);
    const allModelsExhaustedWaitHours = parseInt(allModelsExhaustedWaitHoursInput.value, 10);
    saveRateLimitMsg.textContent = '';
    if (!Number.isInteger(intervalSecs) || intervalSecs <= 0) {
        saveRateLimitMsg.className = 'small text-danger';
        saveRateLimitMsg.textContent = 'Enter a positive number of seconds';
        return;
    }
    if (!Number.isInteger(quotaMaxAttempts) || quotaMaxAttempts <= 0) {
        saveRateLimitMsg.className = 'small text-danger';
        saveRateLimitMsg.textContent = 'Enter a positive number of attempts';
        return;
    }
    if (!Number.isInteger(allModelsExhaustedWaitHours) || allModelsExhaustedWaitHours <= 0) {
        saveRateLimitMsg.className = 'small text-danger';
        saveRateLimitMsg.textContent = 'Enter a positive number of hours';
        return;
    }

    saveRateLimitBtn.disabled = true;
    saveRateLimitSpinner.classList.remove('d-none');

    try {
        const resp = await fetch('/api/gemini-config/rate-limit', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({intervalSecs, quotaMaxAttempts, allModelsExhaustedWaitHours})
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
