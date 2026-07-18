// CV key points page functionality

async function loadCvText() {
    const resp = await fetch('/api/cv');
    const data = await resp.json();
    document.getElementById('cvText').value = data.text || '';
}

document.getElementById('saveCvBtn').addEventListener('click', async () => {
    const btn = document.getElementById('saveCvBtn');
    const spinner = document.getElementById('saveCvSpinner');
    btn.disabled = true;
    spinner.classList.remove('d-none');

    try {
        const resp = await fetch('/api/cv', {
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
    const resp = await fetch('/api/cv-match-settings');
    const data = await resp.json();
    document.getElementById('cvMatchPrompt').value = data.prompt || '';
    document.getElementById('cvMatchThresholdGreen').value = data.thresholdGreen ?? 80;
    document.getElementById('cvMatchThresholdYellowLow').value = data.thresholdYellowLow ?? 40;
    document.getElementById('cvMatchThresholdYellowHigh').value = data.thresholdYellowHigh ?? 60;
}

document.getElementById('saveCvMatchSettingsBtn').addEventListener('click', async () => {
    const btn = document.getElementById('saveCvMatchSettingsBtn');
    const spinner = document.getElementById('saveCvMatchSettingsSpinner');
    const msg = document.getElementById('saveCvMatchSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await fetch('/api/cv-match-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({
                prompt: document.getElementById('cvMatchPrompt').value,
                thresholdGreen: parseInt(document.getElementById('cvMatchThresholdGreen').value, 10),
                thresholdYellowLow: parseInt(document.getElementById('cvMatchThresholdYellowLow').value, 10),
                thresholdYellowHigh: parseInt(document.getElementById('cvMatchThresholdYellowHigh').value, 10)
            })
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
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

loadCvMatchSettings();

async function loadCvGenerateSettings() {
    const resp = await fetch('/api/cv-generate-settings');
    const data = await resp.json();
    document.getElementById('cvGeneratePrompt').value = data.prompt || '';
}

async function saveCvGeneratePrompt(prompt) {
    const btn = document.getElementById('saveCvGenerateSettingsBtn');
    const spinner = document.getElementById('saveCvGenerateSettingsSpinner');
    const msg = document.getElementById('saveCvGenerateSettingsMsg');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    msg.textContent = '';

    try {
        const resp = await fetch('/api/cv-generate-settings', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({prompt})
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
        const resp = await fetch('/api/cv-generate-settings/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        await saveCvGeneratePrompt(data.prompt || '');
    } catch (err) {
        alert('Failed to load default prompt: ' + err.message);
    }
});

loadCvGenerateSettings();
