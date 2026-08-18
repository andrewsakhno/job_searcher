// LLM config page functionality — one tab per provider (Gemini / Ollama)

import { pollGeminiRequest, apiFetch } from './api.js';

const tabButtons = document.querySelectorAll('#providerTabs [data-provider]');
const geminiTierTabs = document.getElementById('geminiTierTabs');
const geminiTierHint = document.getElementById('geminiTierHint');
const geminiTierButtons = document.querySelectorAll('#geminiTierTabs [data-tier]');
const providerTitle = document.getElementById('providerTitle');
const currentConfigInfo = document.getElementById('currentConfigInfo');
const activeControls = document.getElementById('activeControls');
const activeBadge = document.getElementById('activeBadge');
const makeActiveBtn = document.getElementById('makeActiveBtn');

const geminiApiKeyWrap = document.getElementById('geminiApiKeyWrap');
const ollamaBaseUrlWrap = document.getElementById('ollamaBaseUrlWrap');
const geminiApiKeyInput = document.getElementById('geminiApiKey');
const ollamaBaseUrlInput = document.getElementById('ollamaBaseUrl');
const verifyBtn = document.getElementById('verifyBtn');
const verifySpinner = document.getElementById('verifySpinner');
const verifyBtn2 = document.getElementById('verifyBtn2');
const verifySpinner2 = document.getElementById('verifySpinner2');
const verifyError = document.getElementById('verifyError');
const embeddingModelWrap = document.getElementById('embeddingModelWrap');
const embeddingModelInput = document.getElementById('embeddingModel');

const modelSelectWrap = document.getElementById('modelSelectWrap');
const modelCheckboxList = document.getElementById('modelCheckboxList');
const saveConfigBtn = document.getElementById('saveConfigBtn');
const saveConfigSpinner = document.getElementById('saveConfigSpinner');
const saveConfigMsg = document.getElementById('saveConfigMsg');

const queueSizeEl = document.getElementById('queueSize');
const llmQueueBody = document.getElementById('llmQueueBody');
const llmQueueTotalEl = document.getElementById('llmQueueTotal');
const rateLimitIntervalInput = document.getElementById('rateLimitIntervalSecs');
const quotaMaxAttemptsInput = document.getElementById('quotaMaxAttempts');
const allModelsExhaustedWaitHoursWrap = document.getElementById('allModelsExhaustedWaitHoursWrap');
const allModelsExhaustedWaitHoursInput = document.getElementById('allModelsExhaustedWaitHours');
const ollamaTimeoutWrap = document.getElementById('ollamaTimeoutWrap');
const ollamaTimeoutInput = document.getElementById('ollamaTimeoutSecs');
const saveRateLimitBtn = document.getElementById('saveRateLimitBtn');
const saveRateLimitSpinner = document.getElementById('saveRateLimitSpinner');
const saveRateLimitMsg = document.getElementById('saveRateLimitMsg');
const effectiveIntervalEl = document.getElementById('effectiveIntervalSecs');
const backoffReasonWrap = document.getElementById('backoffReasonWrap');
const backoffReasonEl = document.getElementById('backoffReason');
const quotaExhaustedNoticeEl = document.getElementById('quotaExhaustedNotice');
const llmQueuePauseBtn = document.getElementById('llmQueuePauseBtn');
const llmQueueStopClearBtn = document.getElementById('llmQueueStopClearBtn');

const providerConfigCard = document.getElementById('providerConfigCard');
const rateLimitCard = document.getElementById('rateLimitCard');

let currentProvider = 'GEMINI';
let activeProvider = 'GEMINI';
let llmQueuePaused = false;
// Which Gemini key tab is showing — 'paid' (default) or 'free'. Irrelevant for every other tab.
let currentGeminiTier = 'paid';

// Every normal call tries the free-tier cascade first, falling through to the paid one within the
// same request (see LLMGeminiEngine's Javadoc) — these just point the shared form at the right
// `js_properties` keys/endpoints for whichever sub-tab is showing.
function geminiConfigUrl() {
    return currentGeminiTier === 'free' ? '/api/llm-config/gemini-free' : '/api/llm-config/GEMINI';
}
function geminiRateLimitUrl() {
    return currentGeminiTier === 'free' ? '/api/llm-config/gemini-free/rate-limit' : '/api/llm-config/GEMINI/rate-limit';
}
function geminiVerifyUrl() {
    return currentGeminiTier === 'free' ? '/api/llm-config/gemini-free/verify' : '/api/llm-config/GEMINI/verify';
}

// Cascade order (heaviest first, lightest last) = the order models were checked in, tracked separately from DOM order.
let selectedModelOrder = [];

function formatEta(seconds) {
    if (seconds <= 0) return 'now';
    const m = Math.floor(seconds / 60);
    const s = seconds % 60;
    return m > 0 ? `${m}m ${s}s` : `${s}s`;
}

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

function renderModelCheckboxes(modelNames, preSelected = [], unavailable = []) {
    selectedModelOrder = [...preSelected];
    modelCheckboxList.innerHTML = modelNames.map(m => {
        const isUnavailable = unavailable.includes(m);
        return `
        <label class="d-flex align-items-center gap-2 border rounded px-2 py-1 ${isUnavailable ? 'border-danger' : ''}" data-model="${m}">
            <input type="checkbox" class="form-check-input model-checkbox" value="${m}" ${preSelected.includes(m) ? 'checked' : ''}>
            <span class="badge bg-primary model-order-badge d-none"></span>
            <span class="${isUnavailable ? 'text-danger' : ''}">${m}</span>
            ${isUnavailable ? '<span class="text-danger small ms-auto" title="Google API вернула 404 — модель больше недоступна">⚠ недоступна</span>' : ''}
        </label>
    `;
    }).join('');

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
    updateOrderBadges();
}

function switchTab(provider) {
    currentProvider = provider;
    currentGeminiTier = 'paid';
    geminiTierButtons.forEach(btn => btn.classList.toggle('active', btn.dataset.tier === 'paid'));
    tabButtons.forEach(btn => btn.classList.toggle('active', btn.dataset.provider === provider));

    providerConfigCard.classList.remove('d-none');
    rateLimitCard.classList.remove('d-none');
    geminiTierTabs.classList.toggle('d-none', provider !== 'GEMINI');
    geminiTierHint.classList.toggle('d-none', provider !== 'GEMINI');

    updateGeminiTierUi();
    geminiApiKeyWrap.classList.toggle('d-none', provider !== 'GEMINI');
    ollamaBaseUrlWrap.classList.toggle('d-none', provider !== 'OLLAMA');
    ollamaTimeoutWrap.classList.toggle('d-none', provider !== 'OLLAMA');
    verifyError.textContent = '';
    saveConfigMsg.textContent = '';
    saveRateLimitMsg.textContent = '';
    resetModelSelection();
    loadCurrentConfig();
}

tabButtons.forEach(btn => btn.addEventListener('click', () => switchTab(btn.dataset.provider)));

// Title/active-controls/wait-hours field depend on which Gemini sub-tab (paid/free) is showing —
// separated from switchTab's provider-level toggles since this also runs on a tier switch alone.
function updateGeminiTierUi() {
    const isGeminiFree = currentProvider === 'GEMINI' && currentGeminiTier === 'free';
    providerTitle.textContent = currentProvider !== 'GEMINI'
        ? 'Ollama config'
        : (isGeminiFree ? 'Gemini config — бесплатный ключ' : 'Gemini config — платный ключ');
    // The active-provider toggle is a GEMINI-vs-OLLAMA switch on /vacancies — the free tier isn't a
    // peer-selectable provider (it's always tried first automatically), so it has no toggle of its own.
    activeControls.classList.toggle('d-none', isGeminiFree);
    allModelsExhaustedWaitHoursWrap.classList.toggle('d-none', currentProvider !== 'GEMINI' || isGeminiFree);
    // Embedding model is a single provider-level setting (see FacebookTopicTagEmbeddingService) —
    // no separate free/paid tier concept, so it's hidden on the free-tier sub-tab to avoid confusion.
    embeddingModelWrap.classList.toggle('d-none', isGeminiFree);
}

geminiTierButtons.forEach(btn => btn.addEventListener('click', () => {
    currentGeminiTier = btn.dataset.tier;
    geminiTierButtons.forEach(b => b.classList.toggle('active', b === btn));
    updateGeminiTierUi();
    verifyError.textContent = '';
    saveConfigMsg.textContent = '';
    saveRateLimitMsg.textContent = '';
    resetModelSelection();
    loadCurrentConfig();
}));

async function loadCurrentConfig() {
    const configUrl = currentProvider === 'GEMINI' ? geminiConfigUrl() : `/api/llm-config/${currentProvider}`;
    const resp = await apiFetch(configUrl);
    const data = await resp.json();

    if (currentProvider === 'GEMINI') {
        currentConfigInfo.textContent = data.hasApiKey
            ? `Current: ${data.apiKeyMasked} — models (heaviest → lightest): ${(data.models || []).join(' → ') || '—'}`
            : 'No API key configured yet.';
        if (currentGeminiTier !== 'free') allModelsExhaustedWaitHoursInput.value = data.allModelsExhaustedWaitHours || 6;
    } else {
        ollamaBaseUrlInput.value = data.baseUrl || '';
        currentConfigInfo.textContent = data.baseUrl
            ? `Current: ${data.baseUrl} — models (heaviest → lightest): ${(data.models || []).join(' → ') || '—'}`
            : 'Not configured yet.';
        ollamaTimeoutInput.value = data.timeoutSecs || 120;
    }
    if (currentGeminiTier !== 'free') embeddingModelInput.value = data.embeddingModel || '';

    resetModelSelection();
    // availableModels is the full catalog remembered from the last successful "Verify" (survives reload,
    // no need to re-verify just to browse/reorder); data.models is the saved, ordered subset — pre-check it.
    const modelCatalog = (data.availableModels && data.availableModels.length) ? data.availableModels : (data.models || []);
    if (modelCatalog.length) {
        renderModelCheckboxes(modelCatalog, data.models || [], data.unavailableModels || []);
    }

    rateLimitIntervalInput.value = data.rateLimitIntervalSecs || 60;
    quotaMaxAttemptsInput.value = data.maxAttempts || 10;
    effectiveIntervalEl.textContent = data.effectiveIntervalSecs ?? '—';
    backoffReasonEl.textContent = data.backoffReason || '—';
    backoffReasonWrap.classList.toggle('d-none', !data.backoffReason);
    activeBadge.classList.toggle('d-none', !data.isActive);
    makeActiveBtn.classList.toggle('d-none', data.isActive);
}

function renderQuotaExhausted(data) {
    if (!data.quotaExhausted) {
        quotaExhaustedNoticeEl.classList.add('d-none');
        return;
    }
    const until = new Date(data.quotaExhaustedUntilMillis).toLocaleString();
    quotaExhaustedNoticeEl.textContent = `Активный провайдер (${data.activeProvider}) исчерпан — новые задачи к LLM заблокированы до ${until}.`;
    quotaExhaustedNoticeEl.classList.remove('d-none');
}

function renderLlmQueue(data) {
    const items = data.llmQueue || [];
    llmQueueBody.innerHTML = items.length
        ? items.map(i => `<tr><td>${i.type}</td><td>${i.jobId || '—'}</td><td>${i.model || '—'}</td><td>${formatEta(i.etaSeconds)}</td></tr>`).join('')
        : '<tr><td colspan="4" class="text-muted small">No pending requests</td></tr>';
    llmQueueTotalEl.textContent = data.llmQueueTotal ?? 0;
    llmQueuePaused = !!data.llmQueuePaused;
    llmQueuePauseBtn.textContent = llmQueuePaused ? 'Возобновить' : 'Приостановить';
    llmQueuePauseBtn.classList.toggle('btn-outline-warning', !llmQueuePaused);
    llmQueuePauseBtn.classList.toggle('btn-warning', !!data.llmQueuePaused);
}

async function refreshStatus() {
    try {
        const resp = await apiFetch('/api/llm-config/status');
        const data = await resp.json();
        activeProvider = data.activeProvider;
        queueSizeEl.textContent = data.queueSize ?? 0;
        renderQuotaExhausted(data);
        renderLlmQueue(data);
    } catch (err) {
        // ignore transient polling failures
    }
}

setInterval(refreshStatus, 3000);

verifyBtn.addEventListener('click', async () => {
    const apiKey = geminiApiKeyInput.value.trim();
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
        const resp = await apiFetch(geminiVerifyUrl(), {
            method: 'POST',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({apiKey})
        });
        let data = await resp.json();
        if (!resp.ok) throw new Error(data.error || 'Status ' + resp.status);

        data = await pollGeminiRequest(`/api/llm-config/GEMINI/verify/${data.id}`);
        if (data.status === 'FAILED' || data.error) throw new Error(data.error || 'Verification failed');

        if (!data.models || data.models.length === 0) {
            verifyError.textContent = 'No models available for this key';
            return;
        }

        // The server already persisted the key + full catalog on successful verify — reload from it
        // so the picker shows the complete list with any previously-saved selection pre-checked.
        await loadCurrentConfig();
    } catch (err) {
        verifyError.textContent = err.message;
    } finally {
        verifyBtn.disabled = false;
        verifySpinner.classList.add('d-none');
    }
});

verifyBtn2.addEventListener('click', async () => {
    const baseUrl = ollamaBaseUrlInput.value.trim();
    verifyError.textContent = '';
    saveConfigMsg.textContent = '';
    resetModelSelection();

    if (!baseUrl) {
        verifyError.textContent = 'Enter a base URL first';
        return;
    }

    verifyBtn2.disabled = true;
    verifySpinner2.classList.remove('d-none');

    try {
        const resp = await apiFetch('/api/llm-config/OLLAMA/verify', {
            method: 'POST',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({baseUrl})
        });
        const data = await resp.json();
        if (!resp.ok || data.status === 'FAILED' || data.error) {
            throw new Error(data.error || 'Status ' + resp.status);
        }
        if (!data.models || data.models.length === 0) {
            verifyError.textContent = 'No models installed on this Ollama instance (try `ollama pull <model>`)';
            return;
        }
        // The server already persisted the base URL + full catalog on successful verify — reload from
        // it so the picker shows the complete list with any previously-saved selection pre-checked.
        await loadCurrentConfig();
    } catch (err) {
        verifyError.textContent = err.message;
    } finally {
        verifyBtn2.disabled = false;
        verifySpinner2.classList.add('d-none');
    }
});

saveConfigBtn.addEventListener('click', async () => {
    if (selectedModelOrder.length === 0) return;
    const body = { models: selectedModelOrder };
    // apiKey/baseUrl are left blank when the user only changes the model selection (the fields
    // aren't re-filled with the real value after load) — the server falls back to the stored one.
    if (currentProvider === 'GEMINI') {
        body.apiKey = geminiApiKeyInput.value.trim();
        if (currentGeminiTier !== 'free') body.embeddingModel = embeddingModelInput.value.trim();
    } else {
        body.baseUrl = ollamaBaseUrlInput.value.trim();
        body.embeddingModel = embeddingModelInput.value.trim();
    }

    saveConfigBtn.disabled = true;
    saveConfigSpinner.classList.remove('d-none');
    saveConfigMsg.textContent = '';

    try {
        const configUrl = currentProvider === 'GEMINI' ? geminiConfigUrl() : `/api/llm-config/${currentProvider}`;
        const resp = await apiFetch(configUrl, {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify(body)
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        saveConfigMsg.className = 'small mt-2 text-success';
        saveConfigMsg.textContent = 'Saved';
        if (currentProvider === 'GEMINI') geminiApiKeyInput.value = '';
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
    const maxAttempts = parseInt(quotaMaxAttemptsInput.value, 10);
    saveRateLimitMsg.textContent = '';
    if (!Number.isInteger(intervalSecs) || intervalSecs <= 0) {
        saveRateLimitMsg.className = 'small text-danger';
        saveRateLimitMsg.textContent = 'Enter a positive number of seconds';
        return;
    }
    if (!Number.isInteger(maxAttempts) || maxAttempts <= 0) {
        saveRateLimitMsg.className = 'small text-danger';
        saveRateLimitMsg.textContent = 'Enter a positive number of attempts';
        return;
    }

    const body = {intervalSecs, maxAttempts};
    if (currentProvider === 'GEMINI' && currentGeminiTier !== 'free') {
        const allModelsExhaustedWaitHours = parseInt(allModelsExhaustedWaitHoursInput.value, 10);
        if (!Number.isInteger(allModelsExhaustedWaitHours) || allModelsExhaustedWaitHours <= 0) {
            saveRateLimitMsg.className = 'small text-danger';
            saveRateLimitMsg.textContent = 'Enter a positive number of hours';
            return;
        }
        body.allModelsExhaustedWaitHours = allModelsExhaustedWaitHours;
    } else if (currentProvider === 'OLLAMA') {
        const timeoutSecs = parseInt(ollamaTimeoutInput.value, 10);
        if (!Number.isInteger(timeoutSecs) || timeoutSecs <= 0) {
            saveRateLimitMsg.className = 'small text-danger';
            saveRateLimitMsg.textContent = 'Enter a positive timeout in seconds';
            return;
        }
        body.timeoutSecs = timeoutSecs;
    }

    saveRateLimitBtn.disabled = true;
    saveRateLimitSpinner.classList.remove('d-none');

    try {
        const rateLimitUrl = currentProvider === 'GEMINI' ? geminiRateLimitUrl() : `/api/llm-config/${currentProvider}/rate-limit`;
        const resp = await apiFetch(rateLimitUrl, {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify(body)
        });
        const data = resp.status === 204 ? {} : await resp.json();
        if (!resp.ok) throw new Error(data.error || 'Status ' + resp.status);
        saveRateLimitMsg.className = 'small text-success';
        saveRateLimitMsg.textContent = 'Saved';
        loadCurrentConfig();
    } catch (err) {
        saveRateLimitMsg.className = 'small text-danger';
        saveRateLimitMsg.textContent = 'Failed to save: ' + err.message;
    } finally {
        saveRateLimitBtn.disabled = false;
        saveRateLimitSpinner.classList.add('d-none');
    }
});

makeActiveBtn.addEventListener('click', async () => {
    makeActiveBtn.disabled = true;
    try {
        const resp = await apiFetch('/api/llm-config/active', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({provider: currentProvider})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        activeProvider = currentProvider;
        activeBadge.classList.remove('d-none');
        makeActiveBtn.classList.add('d-none');
    } catch (err) {
        alert('Failed to set active provider: ' + err.message);
    } finally {
        makeActiveBtn.disabled = false;
    }
});

llmQueuePauseBtn.addEventListener('click', async () => {
    llmQueuePauseBtn.disabled = true;
    try {
        const resp = await apiFetch('/api/llm-config/queue/paused', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({paused: !llmQueuePaused})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        llmQueuePaused = !llmQueuePaused;
        await refreshStatus();
    } catch (err) {
        // ignore transient failures; next poll will reflect the actual state
    } finally {
        llmQueuePauseBtn.disabled = false;
    }
});

llmQueueStopClearBtn.addEventListener('click', async () => {
    llmQueueStopClearBtn.disabled = true;
    try {
        const resp = await apiFetch('/api/llm-config/queue', {method: 'DELETE'});
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await refreshStatus();
    } catch (err) {
        // ignore transient failures; next poll will reflect the actual state
    } finally {
        llmQueueStopClearBtn.disabled = false;
    }
});

switchTab('GEMINI');
refreshStatus();
