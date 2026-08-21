// Prompts page functionality (CV key points + every user-editable LLM prompt in the app)

import { apiFetch } from './api.js';
import { escapeHtml, escapeAttr } from './utils.js';
import { initModelOverrideWidget } from './model-override-widget.js';

async function loadCvText() {
    const resp = await apiFetch('/api/cv');
    const data = await resp.json();
    document.getElementById('cvText').value = data.text || '';
}

document.getElementById('saveCvBtn').addEventListener('click', async () => {
    const btn = document.getElementById('saveCvBtn');
    const spinner = document.getElementById('saveCvSpinner');
    btn.disabled = true;
    spinner.classList.remove('d-none');

    try {
        const resp = await apiFetch('/api/cv', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({text: document.getElementById('cvText').value})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        window.location.href = '/vacancies';
    } catch (err) {
        alert('Failed to save: ' + err.message);
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
});

loadCvText();

async function loadCvMatchSettings() {
    const resp = await apiFetch('/api/cv-match-settings');
    const data = await resp.json();
    document.getElementById('cvMatchPrompt').value = data.prompt || '';
    document.getElementById('cvMatchThresholdGreen').value = data.thresholdGreen ?? 80;
    document.getElementById('cvMatchThresholdYellowLow').value = data.thresholdYellowLow ?? 40;
    document.getElementById('cvMatchThresholdYellowHigh').value = data.thresholdYellowHigh ?? 60;
}

async function saveCvMatchPrompt(prompt) {
    const btn = document.getElementById('saveCvMatchSettingsBtn');
    const spinner = document.getElementById('saveCvMatchSettingsSpinner');
    const msg = document.getElementById('saveCvMatchSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/cv-match-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({
                prompt,
                thresholdGreen: parseInt(document.getElementById('cvMatchThresholdGreen').value, 10),
                thresholdYellowLow: parseInt(document.getElementById('cvMatchThresholdYellowLow').value, 10),
                thresholdYellowHigh: parseInt(document.getElementById('cvMatchThresholdYellowHigh').value, 10)
            })
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadCvMatchSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveCvMatchSettingsBtn').addEventListener('click', () =>
    saveCvMatchPrompt(document.getElementById('cvMatchPrompt').value));

document.getElementById('resetCvMatchPromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт CV-мэтчинга дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/cv-match-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveCvMatchPrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadCvMatchSettings();

initModelOverrideWidget(document.getElementById('cvMatchModelOverride'), 'CV_MATCH', {
    title: 'CV Match — model override',
    showCascadeSlider: true,
    showUseRag: true,
});

async function loadCvMatchManualSettings() {
    const resp = await apiFetch('/api/cv-match-manual-settings');
    const data = await resp.json();
    document.getElementById('cvMatchManualPrompt').value = data.prompt || '';
}

async function saveCvMatchManualPrompt(prompt) {
    const btn = document.getElementById('saveCvMatchManualSettingsBtn');
    const spinner = document.getElementById('saveCvMatchManualSettingsSpinner');
    const msg = document.getElementById('saveCvMatchManualSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/cv-match-manual-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadCvMatchManualSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveCvMatchManualSettingsBtn').addEventListener('click', () =>
    saveCvMatchManualPrompt(document.getElementById('cvMatchManualPrompt').value));

document.getElementById('resetCvMatchManualPromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт ручного CV-мэтчинга дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/cv-match-manual-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveCvMatchManualPrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadCvMatchManualSettings();

initModelOverrideWidget(document.getElementById('cvMatchManualModelOverride'), 'CV_MATCH_MANUAL', {
    title: 'CV Match (manual paste) — model override',
});

async function loadCvMatchVectorSettings() {
    const resp = await apiFetch('/api/cv-match-vector-settings');
    const data = await resp.json();
    document.getElementById('cvMatchVectorThreshold').value = data.threshold ?? 0.5;
    document.getElementById('cvMatchVectorAliases').value = data.aliases ?? '';
}

document.getElementById('saveCvMatchVectorSettingsBtn').addEventListener('click', async () => {
    const btn = document.getElementById('saveCvMatchVectorSettingsBtn');
    const spinner = document.getElementById('saveCvMatchVectorSettingsSpinner');
    const msg = document.getElementById('saveCvMatchVectorSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/cv-match-vector-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({
                threshold: parseFloat(document.getElementById('cvMatchVectorThreshold').value),
                aliases: document.getElementById('cvMatchVectorAliases').value
            })
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadCvMatchVectorSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
});

loadCvMatchVectorSettings();

async function loadVacancyDeviationSettings() {
    const resp = await apiFetch('/api/vacancy-deviation-settings');
    const data = await resp.json();
    document.getElementById('vacancyDeviationPrompt').value = data.prompt || '';
}

async function saveVacancyDeviationPrompt(prompt) {
    const btn = document.getElementById('saveVacancyDeviationSettingsBtn');
    const spinner = document.getElementById('saveVacancyDeviationSettingsSpinner');
    const msg = document.getElementById('saveVacancyDeviationSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/vacancy-deviation-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadVacancyDeviationSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveVacancyDeviationSettingsBtn').addEventListener('click', () =>
    saveVacancyDeviationPrompt(document.getElementById('vacancyDeviationPrompt').value));

document.getElementById('resetVacancyDeviationPromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт сравнения вакансий дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/vacancy-deviation-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveVacancyDeviationPrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadVacancyDeviationSettings();

async function loadFbGroupsSummarySettings() {
    const resp = await apiFetch('/api/fbgroups-summary-settings');
    const data = await resp.json();
    document.getElementById('fbGroupsSummaryPrompt').value = data.prompt || '';
}

async function saveFbGroupsSummaryPrompt(prompt) {
    const btn = document.getElementById('saveFbGroupsSummarySettingsBtn');
    const spinner = document.getElementById('saveFbGroupsSummarySettingsSpinner');
    const msg = document.getElementById('saveFbGroupsSummarySettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/fbgroups-summary-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadFbGroupsSummarySettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveFbGroupsSummarySettingsBtn').addEventListener('click', () =>
    saveFbGroupsSummaryPrompt(document.getElementById('fbGroupsSummaryPrompt').value));

document.getElementById('resetFbGroupsSummaryPromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт саммари постов дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/fbgroups-summary-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveFbGroupsSummaryPrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadFbGroupsSummarySettings();

initModelOverrideWidget(document.getElementById('fbGroupsSummaryModelOverride'), 'SUMMARIZE_FB_POST', {
    title: 'FB Post Summary — model override',
});

async function loadFbGroupsRelevanceSettings() {
    const resp = await apiFetch('/api/fbgroups-relevance-settings');
    const data = await resp.json();
    document.getElementById('fbGroupsRelevancePrompt').value = data.prompt || '';
}

async function saveFbGroupsRelevancePrompt(prompt) {
    const btn = document.getElementById('saveFbGroupsRelevanceSettingsBtn');
    const spinner = document.getElementById('saveFbGroupsRelevanceSettingsSpinner');
    const msg = document.getElementById('saveFbGroupsRelevanceSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/fbgroups-relevance-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadFbGroupsRelevanceSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveFbGroupsRelevanceSettingsBtn').addEventListener('click', () =>
    saveFbGroupsRelevancePrompt(document.getElementById('fbGroupsRelevancePrompt').value));

document.getElementById('resetFbGroupsRelevancePromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт оценки релевантности постов дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/fbgroups-relevance-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveFbGroupsRelevancePrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadFbGroupsRelevanceSettings();

initModelOverrideWidget(document.getElementById('fbGroupsRelevanceModelOverride'), 'RELEVANCE_FB_POST', {
    title: 'FB Post Relevance — model override',
});

async function loadCvGenerateSettings() {
    const resp = await apiFetch('/api/cv-generate-settings');
    const data = await resp.json();
    document.getElementById('cvGeneratePrompt').value = data.prompt || '';
    document.getElementById('cvGenerateReviewerEnabled').checked = !!data.reviewerEnabled;
    document.getElementById('cvGenerateOptimizedEnabled').checked = !!data.optimizedEnabled;
}

async function saveCvGeneratePrompt(prompt) {
    const btn = document.getElementById('saveCvGenerateSettingsBtn');
    const spinner = document.getElementById('saveCvGenerateSettingsSpinner');
    const msg = document.getElementById('saveCvGenerateSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/cv-generate-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({
                prompt,
                reviewerEnabled: document.getElementById('cvGenerateReviewerEnabled').checked,
                optimizedEnabled: document.getElementById('cvGenerateOptimizedEnabled').checked
            })
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadCvGenerateSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveCvGenerateSettingsBtn').addEventListener('click', () =>
    saveCvGeneratePrompt(document.getElementById('cvGeneratePrompt').value));

document.getElementById('resetCvGeneratePromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт генерации CV дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/cv-generate-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveCvGeneratePrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadCvGenerateSettings();

initModelOverrideWidget(document.getElementById('cvGenerateModelOverride'), 'CV_GENERATE', {
    title: 'CV Generation — model override',
});

async function loadCvGenerateReviewerSettings() {
    const resp = await apiFetch('/api/cv-generate-reviewer-settings');
    const data = await resp.json();
    document.getElementById('cvGenerateReviewerPrompt').value = data.prompt || '';
}

async function saveCvGenerateReviewerPrompt(prompt) {
    const btn = document.getElementById('saveCvGenerateReviewerSettingsBtn');
    const spinner = document.getElementById('saveCvGenerateReviewerSettingsSpinner');
    const msg = document.getElementById('saveCvGenerateReviewerSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/cv-generate-reviewer-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadCvGenerateReviewerSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveCvGenerateReviewerSettingsBtn').addEventListener('click', () =>
    saveCvGenerateReviewerPrompt(document.getElementById('cvGenerateReviewerPrompt').value));

document.getElementById('resetCvGenerateReviewerPromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт ревью CV дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/cv-generate-reviewer-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveCvGenerateReviewerPrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadCvGenerateReviewerSettings();

async function loadCvGenerateClarificationSettings() {
    const resp = await apiFetch('/api/cv-generate-clarification-settings');
    const data = await resp.json();
    document.getElementById('cvGenerateClarificationPrompt').value = data.prompt || '';
}

async function saveCvGenerateClarificationPrompt(prompt) {
    const btn = document.getElementById('saveCvGenerateClarificationSettingsBtn');
    const spinner = document.getElementById('saveCvGenerateClarificationSettingsSpinner');
    const msg = document.getElementById('saveCvGenerateClarificationSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/cv-generate-clarification-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadCvGenerateClarificationSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveCvGenerateClarificationSettingsBtn').addEventListener('click', () =>
    saveCvGenerateClarificationPrompt(document.getElementById('cvGenerateClarificationPrompt').value));

document.getElementById('resetCvGenerateClarificationPromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт уточняющих вопросов дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/cv-generate-clarification-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveCvGenerateClarificationPrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadCvGenerateClarificationSettings();

async function loadCvGenerateBaseSettings() {
    const resp = await apiFetch('/api/cv-generate-base-settings');
    const data = await resp.json();
    document.getElementById('cvGenerateBasePrompt').value = data.prompt || '';
}

async function saveCvGenerateBasePrompt(prompt) {
    const btn = document.getElementById('saveCvGenerateBaseSettingsBtn');
    const spinner = document.getElementById('saveCvGenerateBaseSettingsSpinner');
    const msg = document.getElementById('saveCvGenerateBaseSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/cv-generate-base-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadCvGenerateBaseSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveCvGenerateBaseSettingsBtn').addEventListener('click', () =>
    saveCvGenerateBasePrompt(document.getElementById('cvGenerateBasePrompt').value));

document.getElementById('resetCvGenerateBasePromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт базового CV дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/cv-generate-base-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveCvGenerateBasePrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadCvGenerateBaseSettings();

async function loadCvGeneratePatchSettings() {
    const resp = await apiFetch('/api/cv-generate-patch-settings');
    const data = await resp.json();
    document.getElementById('cvGeneratePatchPrompt').value = data.prompt || '';
}

async function saveCvGeneratePatchPrompt(prompt) {
    const btn = document.getElementById('saveCvGeneratePatchSettingsBtn');
    const spinner = document.getElementById('saveCvGeneratePatchSettingsSpinner');
    const msg = document.getElementById('saveCvGeneratePatchSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/cv-generate-patch-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadCvGeneratePatchSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveCvGeneratePatchSettingsBtn').addEventListener('click', () =>
    saveCvGeneratePatchPrompt(document.getElementById('cvGeneratePatchPrompt').value));

document.getElementById('resetCvGeneratePatchPromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт патча дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/cv-generate-patch-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveCvGeneratePatchPrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadCvGeneratePatchSettings();

async function loadCoverLetterSettings() {
    const resp = await apiFetch('/api/cover-letter-settings');
    const data = await resp.json();
    document.getElementById('coverLetterPrompt').value = data.prompt || '';
}

async function saveCoverLetterPrompt(prompt) {
    const btn = document.getElementById('saveCoverLetterSettingsBtn');
    const spinner = document.getElementById('saveCoverLetterSettingsSpinner');
    const msg = document.getElementById('saveCoverLetterSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/cover-letter-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadCoverLetterSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveCoverLetterSettingsBtn').addEventListener('click', () =>
    saveCoverLetterPrompt(document.getElementById('coverLetterPrompt').value));

document.getElementById('resetCoverLetterPromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт генерации сопроводительного письма дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/cover-letter-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveCoverLetterPrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadCoverLetterSettings();

initModelOverrideWidget(document.getElementById('coverLetterModelOverride'), 'COVER_LETTER_GENERATE', {
    title: 'Cover Letter — model override',
});

async function loadKbDialogueSettings() {
    const resp = await apiFetch('/api/knowledge-bank/dialogue/settings');
    const data = await resp.json();
    document.getElementById('kbDialoguePrompt').value = data.prompt || '';
}

async function saveKbDialoguePrompt(prompt) {
    const btn = document.getElementById('saveKbDialogueSettingsBtn');
    const spinner = document.getElementById('saveKbDialogueSettingsSpinner');
    const msg = document.getElementById('saveKbDialogueSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/knowledge-bank/dialogue/settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadKbDialogueSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveKbDialogueSettingsBtn').addEventListener('click', () =>
    saveKbDialoguePrompt(document.getElementById('kbDialoguePrompt').value));

document.getElementById('resetKbDialoguePromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт диалога Knowledge Bank дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/knowledge-bank/dialogue/settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveKbDialoguePrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadKbDialogueSettings();

initModelOverrideWidget(document.getElementById('kbDialogueModelOverride'), 'KB_DIALOGUE', {
    title: 'AI Assistant (KB dialogue) — model override',
});

async function loadKbQuizSettings() {
    const resp = await apiFetch('/api/knowledge-bank/quiz/settings');
    const data = await resp.json();
    document.getElementById('kbQuizPrompt').value = data.prompt || '';
}

async function saveKbQuizPrompt(prompt) {
    const btn = document.getElementById('saveKbQuizSettingsBtn');
    const spinner = document.getElementById('saveKbQuizSettingsSpinner');
    const msg = document.getElementById('saveKbQuizSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/knowledge-bank/quiz/settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadKbQuizSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveKbQuizSettingsBtn').addEventListener('click', () =>
    saveKbQuizPrompt(document.getElementById('kbQuizPrompt').value));

document.getElementById('resetKbQuizPromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт квиза Knowledge Bank дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/knowledge-bank/quiz/settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveKbQuizPrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadKbQuizSettings();

async function loadEmailClassifySettings() {
    const resp = await apiFetch('/api/email-classify-settings');
    const data = await resp.json();
    document.getElementById('emailClassifyPrompt').value = data.prompt || '';
}

async function saveEmailClassifyPrompt(prompt) {
    const btn = document.getElementById('saveEmailClassifySettingsBtn');
    const spinner = document.getElementById('saveEmailClassifySettingsSpinner');
    const msg = document.getElementById('saveEmailClassifySettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/email-classify-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadEmailClassifySettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveEmailClassifySettingsBtn').addEventListener('click', () =>
    saveEmailClassifyPrompt(document.getElementById('emailClassifyPrompt').value));

document.getElementById('resetEmailClassifyPromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт классификации писем дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/email-classify-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveEmailClassifyPrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadEmailClassifySettings();

initModelOverrideWidget(document.getElementById('emailClassifyModelOverride'), 'EMAIL_CLASSIFY', {
    title: 'Email Classify — model override',
});

async function loadKbCombineSettings() {
    const resp = await apiFetch('/api/kb-combine-settings');
    const data = await resp.json();
    document.getElementById('kbCombinePrompt').value = data.prompt || '';
}

async function saveKbCombinePrompt(prompt) {
    const btn = document.getElementById('saveKbCombineSettingsBtn');
    const spinner = document.getElementById('saveKbCombineSettingsSpinner');
    const msg = document.getElementById('saveKbCombineSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/kb-combine-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadKbCombineSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveKbCombineSettingsBtn').addEventListener('click', () =>
    saveKbCombinePrompt(document.getElementById('kbCombinePrompt').value));

document.getElementById('resetKbCombinePromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт объединения Knowledge Bank дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/kb-combine-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveKbCombinePrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadKbCombineSettings();

initModelOverrideWidget(document.getElementById('kbCombineModelOverride'), 'KB_COMBINE', {
    title: 'KB Combine — model override',
});

async function loadLinkedinChatSettings() {
    const resp = await apiFetch('/api/linkedin-chat-settings');
    const data = await resp.json();
    document.getElementById('linkedinChatPrompt').value = data.prompt || '';
    document.getElementById('linkedinAutoAnswerEnabled').checked = !!data.autoAnswerEnabled;
    document.getElementById('linkedinAutoSendTimeoutSeconds').value = data.autoSendTimeoutSeconds || 30;
    document.getElementById('linkedinManagedStaleHours').value = data.managedStaleHours || 24;
    document.getElementById('linkedinPushConfiguredStatus').textContent = data.pushConfigured ? 'configured' : 'not configured';
    document.getElementById('linkedinPushTokenStatus').textContent = data.deviceTokenRegistered ? 'registered' : 'not registered yet';
}

async function saveLinkedinChatPrompt(prompt) {
    const btn = document.getElementById('saveLinkedinChatSettingsBtn');
    const spinner = document.getElementById('saveLinkedinChatSettingsSpinner');
    const msg = document.getElementById('saveLinkedinChatSettingsMsg');
    const autoAnswerEnabled = document.getElementById('linkedinAutoAnswerEnabled').checked;
    const autoSendTimeoutSeconds = parseInt(document.getElementById('linkedinAutoSendTimeoutSeconds').value, 10) || 30;
    const managedStaleHours = parseInt(document.getElementById('linkedinManagedStaleHours').value, 10) || 24;
    const firebaseServiceAccountJson = document.getElementById('linkedinFirebaseServiceAccount').value.trim();
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/linkedin-chat-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt, autoAnswerEnabled, autoSendTimeoutSeconds, managedStaleHours, firebaseServiceAccountJson})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        document.getElementById('linkedinFirebaseServiceAccount').value = '';
        await loadLinkedinChatSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveLinkedinChatSettingsBtn').addEventListener('click', () =>
    saveLinkedinChatPrompt(document.getElementById('linkedinChatPrompt').value));

document.getElementById('resetLinkedinChatPromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт ответов в LinkedIn чате дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/linkedin-chat-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveLinkedinChatPrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadLinkedinChatSettings();

initModelOverrideWidget(document.getElementById('linkedinChatModelOverride'), 'LINKEDIN_CHAT_REPLY', {
    title: 'LinkedIn Chat Reply — model override',
    showPaidOnly: true,
});

function renderLinkedinReplyRuleRow(rule) {
    const tr = document.createElement('tr');
    tr.innerHTML = `
        <td>${escapeHtml(rule.situation)}</td>
        <td>${escapeHtml(rule.guidance)}</td>
        <td>${escapeHtml(rule.tone || '')}</td>
        <td class="text-nowrap">
            <button class="btn btn-sm btn-outline-secondary" data-action="edit">Изменить</button>
            <button class="btn btn-sm btn-outline-danger" data-action="delete">Удалить</button>
        </td>
    `;
    tr.querySelector('[data-action="edit"]').addEventListener('click', () => startEditLinkedinReplyRule(tr, rule));
    tr.querySelector('[data-action="delete"]').addEventListener('click', () => deleteLinkedinReplyRule(rule.id));
    return tr;
}

function startEditLinkedinReplyRule(tr, rule) {
    tr.innerHTML = `
        <td><textarea class="form-control form-control-sm" rows="2">${escapeHtml(rule.situation)}</textarea></td>
        <td><textarea class="form-control form-control-sm" rows="2">${escapeHtml(rule.guidance)}</textarea></td>
        <td><textarea class="form-control form-control-sm" rows="2" placeholder="e.g. warm, brief">${escapeHtml(rule.tone || '')}</textarea></td>
        <td class="text-nowrap">
            <button class="btn btn-sm btn-success" data-action="save">Сохранить</button>
            <button class="btn btn-sm btn-outline-secondary" data-action="cancel">Отмена</button>
        </td>
    `;
    const [situationEl, guidanceEl, toneEl] = tr.querySelectorAll('textarea');
    tr.querySelector('[data-action="save"]').addEventListener('click',
        () => saveLinkedinReplyRule(rule.id, situationEl.value.trim(), guidanceEl.value.trim(), toneEl.value.trim()));
    tr.querySelector('[data-action="cancel"]').addEventListener('click', () => tr.replaceWith(renderLinkedinReplyRuleRow(rule)));
}

async function saveLinkedinReplyRule(id, situation, guidance, tone) {
    if (!situation || !guidance) {
        alert('Both fields are required');
        return;
    }
    try {
        const resp = await apiFetch('/api/linkedin-reply-rules/' + id, {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({situation, guidance, tone})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadLinkedinReplyRules();
    } catch (err) {
        alert('Failed to save: ' + err.message);
    }
}

async function loadLinkedinReplyRules() {
    const resp = await apiFetch('/api/linkedin-reply-rules');
    const rules = await resp.json();
    const body = document.getElementById('linkedinReplyRulesBody');
    body.innerHTML = '';
    for (const rule of rules) {
        body.appendChild(renderLinkedinReplyRuleRow(rule));
    }
}

async function deleteLinkedinReplyRule(id) {
    if (!confirm('Удалить это правило?')) return;
    try {
        const resp = await apiFetch('/api/linkedin-reply-rules/' + id, {method: 'DELETE'});
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadLinkedinReplyRules();
    } catch (err) {
        alert('Failed to delete: ' + err.message);
    }
}

document.getElementById('addLinkedinReplyRuleBtn').addEventListener('click', async () => {
    const situationEl = document.getElementById('linkedinReplyRuleSituation');
    const guidanceEl = document.getElementById('linkedinReplyRuleGuidance');
    const toneEl = document.getElementById('linkedinReplyRuleTone');
    const msg = document.getElementById('linkedinReplyRulesMsg');
    const situation = situationEl.value.trim();
    const guidance = guidanceEl.value.trim();
    const tone = toneEl.value.trim();
    if (!situation || !guidance) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Both fields are required';
        return;
    }
    try {
        const resp = await apiFetch('/api/linkedin-reply-rules', {
            method: 'POST',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({situation, guidance, tone})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        situationEl.value = '';
        guidanceEl.value = '';
        toneEl.value = '';
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Added';
        await loadLinkedinReplyRules();
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to add: ' + err.message;
    }
});

loadLinkedinReplyRules();

// Rephrase model override — same shared widget as every other override on this page
// (LinkedinChatReplyService.REPHRASE_MODEL_OVERRIDE_KEY via RequestType.LINKEDIN_CHAT_REPLY_REPHRASE),
// scoped to just this sub-feature (the "known response policies" rephrase pass).
initModelOverrideWidget(document.getElementById('linkedinChatRephraseModelOverride'), 'LINKEDIN_CHAT_REPLY_REPHRASE', {
    defaultOptionLabel: 'По умолчанию (та же модель, что и черновик ответа)',
});

async function loadBrowserAgentSettings() {
    const resp = await apiFetch('/api/browser-agent-settings');
    const data = await resp.json();
    document.getElementById('browserAgentPrompt').value = data.prompt || '';
}

async function saveBrowserAgentPrompt(prompt) {
    const btn = document.getElementById('saveBrowserAgentSettingsBtn');
    const spinner = document.getElementById('saveBrowserAgentSettingsSpinner');
    const msg = document.getElementById('saveBrowserAgentSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await apiFetch('/api/browser-agent-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        await loadBrowserAgentSettings();
        msg.className = 'small ms-2 text-success';
        msg.textContent = 'Saved';
    } catch (err) {
        msg.className = 'small ms-2 text-danger';
        msg.textContent = 'Failed to save: ' + err.message;
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
}

document.getElementById('saveBrowserAgentSettingsBtn').addEventListener('click', () =>
    saveBrowserAgentPrompt(document.getElementById('browserAgentPrompt').value));

document.getElementById('resetBrowserAgentPromptBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текущий промпт Browser Agent дефолтным?')) return;
    try {
        const resp = await apiFetch('/api/browser-agent-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveBrowserAgentPrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadBrowserAgentSettings();

initModelOverrideWidget(document.getElementById('browserAgentModelOverride'), 'BROWSER_AGENT_STEP', {
    title: 'Browser Agent — model override',
});

// Translate has several named prompts (per language/style) instead of one — render one
// textarea+save+reset per prompt, keyed by its `key`.
async function loadTranslateSettings() {
    const resp = await apiFetch('/api/translate-settings');
    const prompts = await resp.json();
    const container = document.getElementById('translatePromptsList');
    container.innerHTML = prompts.map(p => `
        <div class="card shadow-sm mb-4" data-translate-key="${escapeAttr(p.key)}">
            <div class="card-body">
                <h5 class="card-title">Translate — ${escapeHtml(p.label)}</h5>
                <div class="mb-3">
                    <textarea class="form-control translate-prompt-text" rows="6">${escapeHtml(p.text)}</textarea>
                </div>
                <button class="btn btn-success save-translate-btn">
                    <span class="spinner-border spinner-border-sm d-none me-1"></span>
                    Сохранить
                </button>
                <button class="btn btn-outline-secondary ms-2 reset-translate-btn">Сбросить к дефолту</button>
                <span class="small ms-2 save-translate-msg"></span>
            </div>
        </div>
    `).join('');

    container.querySelectorAll('[data-translate-key]').forEach(card => {
        const key = card.dataset.translateKey;
        const textarea = card.querySelector('.translate-prompt-text');
        const btn = card.querySelector('.save-translate-btn');
        const spinner = btn.querySelector('.spinner-border');
        const msg = card.querySelector('.save-translate-msg');
        const resetBtn = card.querySelector('.reset-translate-btn');

        const save = async (text) => {
            btn.disabled = true;
            spinner.classList.remove('d-none');
            msg.textContent = '';
            try {
                const resp = await apiFetch('/api/translate-settings', {
                    method: 'PUT',
                    headers: {'Content-Type': 'application/json'},
                    body: JSON.stringify({key, text})
                });
                if (!resp.ok) throw new Error('Status ' + resp.status);
                textarea.value = text;
                msg.className = 'small ms-2 text-success';
                msg.textContent = 'Saved';
            } catch (err) {
                msg.className = 'small ms-2 text-danger';
                msg.textContent = 'Failed to save: ' + err.message;
            } finally {
                btn.disabled = false;
                spinner.classList.add('d-none');
            }
        };

        btn.addEventListener('click', () => save(textarea.value));

        resetBtn.addEventListener('click', async () => {
            if (!confirm(`Заменить промпт перевода "${key}" дефолтным?`)) return;
            try {
                const resp = await apiFetch(`/api/translate-settings/default?key=${encodeURIComponent(key)}`);
                if (!resp.ok) throw new Error('Status ' + resp.status);
                const data = await resp.json();
                await save(data.text || '');
            } catch (err) {
                alert('Failed to load default prompt: ' + err.message);
            }
        });
    });
}

loadTranslateSettings();

initModelOverrideWidget(document.getElementById('translateModelOverride'), 'TRANSLATE', {
    title: 'Model override',
});

// No user-editable prompt for these two — see the "Other model overrides" tab.
initModelOverrideWidget(document.getElementById('linkedinContactSummaryModelOverride'), 'LINKEDIN_CONTACT_SUMMARY', {
    title: 'Model override',
});
initModelOverrideWidget(document.getElementById('linkedinCvIntentModelOverride'), 'LINKEDIN_CV_INTENT_CLASSIFY', {
    title: 'Model override',
});
