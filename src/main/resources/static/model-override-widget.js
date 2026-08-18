// Reusable "Model override" widget — same PROVIDER|MODEL mechanism/endpoint used by every
// per-request-type override (GET/PUT /api/llm-config/model-override/{type},
// LlmConfigController#getModelOverride/#saveModelOverride). Mounted directly above the prompt it
// affects on /prompts (one instance per request type that has an override key — see
// LlmConfigController.MODEL_OVERRIDE_KEYS) instead of on a separate /llm-config tab, so tuning a
// prompt and picking the model that runs it happen in the same place.

import { apiFetch } from './api.js';

const PROVIDER_OPTGROUP_LABELS = { GEMINI: 'Gemini', OLLAMA: 'Ollama (local)' };

// Active-provider status is the same for every widget on the page — fetch it at most once, lazily,
// only when a CV_MATCH-style cascade slider actually needs it.
let activeProviderPromise = null;
function getActiveProvider() {
    if (!activeProviderPromise) {
        activeProviderPromise = apiFetch('/api/llm-config/status')
            .then(r => r.json())
            .then(d => d.activeProvider)
            .catch(() => 'GEMINI');
    }
    return activeProviderPromise;
}

/**
 * @param {HTMLElement} mountEl empty container to render into
 * @param {string} type RateLimiterService.RequestType enum name
 * @param {{title?: string, defaultOptionLabel?: string, showCascadeSlider?: boolean, showPaidOnly?: boolean, showUseRag?: boolean}} options
 */
export function initModelOverrideWidget(mountEl, type, options = {}) {
    const {
        title = 'Model override',
        defaultOptionLabel = 'По умолчанию (обычный каскад)',
        showCascadeSlider = false,
        showPaidOnly = false,
        showUseRag = false,
    } = options;

    mountEl.innerHTML = `
        <div class="card bg-light border mb-3">
            <div class="card-body py-3">
                <h6 class="card-title mb-2">${title}</h6>
                <div class="mb-2 d-flex flex-wrap gap-4 align-items-end">
                    <div style="max-width: 400px; flex: 1 1 300px;">
                        <label class="form-label small mb-1">Модель</label>
                        <select class="form-select form-select-sm model-override-select"></select>
                    </div>
                    <div class="cascade-slider-wrap d-none" style="flex: 1 1 240px; max-width: 320px;">
                        <label class="form-label small mb-1">Каскад (heaviest → lightest)</label>
                        <input type="range" class="form-range cascade-slider" min="0" max="0" step="1" value="0">
                        <div class="text-center small mt-1"><strong class="cascade-slider-model-name">—</strong></div>
                    </div>
                </div>
                <div class="paid-only-wrap form-check mb-2 d-none">
                    <input type="checkbox" class="form-check-input paid-only-checkbox">
                    <label class="form-check-label small">Использовать только платную модель (игнорировать бесплатный ключ Gemini)</label>
                </div>
                <div class="use-rag-wrap form-check mb-2 d-none">
                    <input type="checkbox" class="form-check-input use-rag-checkbox">
                    <label class="form-check-label small">Use embedding (RAG) — грунтовать промпт релевантными записями Knowledge Bank вместо/вместе с cv_key_points</label>
                </div>
                <button class="btn btn-success btn-sm save-model-override-btn">
                    <span class="spinner-border spinner-border-sm d-none me-1"></span>
                    Сохранить
                </button>
                <span class="small ms-2 save-model-override-msg"></span>
            </div>
        </div>
    `;

    const select = mountEl.querySelector('.model-override-select');
    const cascadeWrap = mountEl.querySelector('.cascade-slider-wrap');
    const cascadeSlider = mountEl.querySelector('.cascade-slider');
    const cascadeModelName = mountEl.querySelector('.cascade-slider-model-name');
    const paidOnlyWrap = mountEl.querySelector('.paid-only-wrap');
    const paidOnlyCheckbox = mountEl.querySelector('.paid-only-checkbox');
    const useRagWrap = mountEl.querySelector('.use-rag-wrap');
    const useRagCheckbox = mountEl.querySelector('.use-rag-checkbox');
    const saveBtn = mountEl.querySelector('.save-model-override-btn');
    const saveSpinner = saveBtn.querySelector('.spinner-border');
    const saveMsg = mountEl.querySelector('.save-model-override-msg');

    let cascadeModels = [];

    function updateCascadeSliderVisibility() {
        cascadeWrap.classList.toggle('d-none', !(showCascadeSlider && select.value === '' && cascadeModels.length > 0));
    }

    function renderCascadeSlider(models) {
        cascadeModels = models;
        cascadeSlider.max = String(Math.max(models.length - 1, 0));
        cascadeSlider.value = '0';
        cascadeModelName.textContent = models[0] || '—';
    }

    cascadeSlider.addEventListener('input', () => {
        cascadeModelName.textContent = cascadeModels[Number(cascadeSlider.value)] || '—';
    });
    select.addEventListener('change', updateCascadeSliderVisibility);

    async function load() {
        const resp = await apiFetch(`/api/llm-config/model-override/${type}`);
        const data = await resp.json();

        const models = data.models || [];
        const groups = new Map();
        for (const m of models) {
            if (!groups.has(m.provider)) groups.set(m.provider, []);
            groups.get(m.provider).push(m);
        }
        let html = `<option value="">${defaultOptionLabel}</option>`;
        for (const [provider, entries] of groups) {
            const label = PROVIDER_OPTGROUP_LABELS[provider] || provider;
            html += `<optgroup label="${label}">`;
            html += entries.map(e => {
                const mismatched = e.mismatched === 'true';
                const style = mismatched ? ' style="color:red"' : '';
                const suffix = mismatched ? ' ⚠ нет пары free/paid' : '';
                return `<option value="${e.provider}|${e.model}"${style}>${e.model}${suffix}</option>`;
            }).join('');
            html += '</optgroup>';
        }
        select.innerHTML = html;
        select.value = (data.selectedProvider && data.selectedModel) ? `${data.selectedProvider}|${data.selectedModel}` : '';

        if (showCascadeSlider) {
            const activeProvider = await getActiveProvider();
            const sliderModels = activeProvider === 'GEMINI'
                ? (data.geminiCascade || [])
                : (groups.get(activeProvider) || []).map(e => e.model);
            renderCascadeSlider(sliderModels);
        }
        updateCascadeSliderVisibility();

        paidOnlyWrap.classList.toggle('d-none', !showPaidOnly);
        if (showPaidOnly) paidOnlyCheckbox.checked = !!data.paidOnly;

        useRagWrap.classList.toggle('d-none', !showUseRag);
        if (showUseRag) useRagCheckbox.checked = !!data.useRag;
    }

    saveBtn.addEventListener('click', async () => {
        const val = select.value;
        const pipe = val.indexOf('|');
        const provider = val ? val.slice(0, pipe) : '';
        const model = val ? val.slice(pipe + 1) : '';
        const body = { provider, model };
        if (showPaidOnly) body.paidOnly = String(paidOnlyCheckbox.checked);
        if (showUseRag) body.useRag = String(useRagCheckbox.checked);

        saveBtn.disabled = true;
        saveSpinner.classList.remove('d-none');
        saveMsg.textContent = '';
        try {
            const resp = await apiFetch(`/api/llm-config/model-override/${type}`, {
                method: 'PUT',
                headers: {'Content-Type': 'application/json'},
                body: JSON.stringify(body)
            });
            if (!resp.ok) throw new Error('Status ' + resp.status);
            saveMsg.className = 'small ms-2 text-success';
            saveMsg.textContent = 'Saved';
        } catch (err) {
            saveMsg.className = 'small ms-2 text-danger';
            saveMsg.textContent = 'Failed to save: ' + err.message;
        } finally {
            saveBtn.disabled = false;
            saveSpinner.classList.add('d-none');
        }
    });

    load();
}
