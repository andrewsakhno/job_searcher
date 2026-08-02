// CV key points page functionality

import { apiFetch } from './api.js';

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

async function loadCvGenerateSettings() {
    const resp = await apiFetch('/api/cv-generate-settings');
    const data = await resp.json();
    document.getElementById('cvGeneratePrompt').value = data.prompt || '';
    document.getElementById('cvGenerateReviewerEnabled').checked = !!data.reviewerEnabled;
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
                reviewerEnabled: document.getElementById('cvGenerateReviewerEnabled').checked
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
