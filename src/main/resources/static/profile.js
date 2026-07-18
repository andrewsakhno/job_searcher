// Profile page functionality

function escapeHtml(str) {
    const div = document.createElement('div');
    div.textContent = str;
    return div.innerHTML;
}

async function loadProfile() {
    const resp = await fetch('/api/profile');
    const data = await resp.json();
    document.getElementById('profileText').value = data.profileText || '';
    document.getElementById('profileSkills').value = data.skills || '';
}

async function loadSkillGap() {
    const tbody = document.getElementById('gapTableBody');
    try {
        const resp = await fetch('/api/skills/gap');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        const missing = data.missing || [];
        if (missing.length === 0) {
            tbody.innerHTML = '<tr><td colspan="2" class="text-muted small">No gap — nice!</td></tr>';
            return;
        }
        tbody.innerHTML = missing.map(item =>
            '<tr><td>' + escapeHtml(item.skill) + '</td><td class="text-end">' + item.count + '</td></tr>'
        ).join('');
    } catch (err) {
        tbody.innerHTML = '<tr><td colspan="2" class="text-danger small">Failed to load: ' + escapeHtml(err.message) + '</td></tr>';
    }
}

document.getElementById('saveProfileBtn').addEventListener('click', async () => {
    const btn = document.getElementById('saveProfileBtn');
    const spinner = document.getElementById('saveSpinner');
    const status = document.getElementById('saveStatus');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    status.classList.add('d-none');

    try {
        const resp = await fetch('/api/profile', {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({
                profileText: document.getElementById('profileText').value,
                skills: document.getElementById('profileSkills').value
            })
        });
        if (!resp.ok) throw new Error('Status ' + resp.status);
        status.classList.remove('d-none');
        setTimeout(() => status.classList.add('d-none'), 2000);
        await loadSkillGap();
    } catch (err) {
        alert('Failed to save profile: ' + err.message);
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
});

document.getElementById('resetProfileBtn').addEventListener('click', async () => {
    if (!confirm('Заменить текст профиля дефолтным CV?')) return;
    try {
        const resp = await fetch('/api/profile/default');
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        document.getElementById('profileText').value = data.profileText || '';
    } catch (err) {
        alert('Failed to load default profile: ' + err.message);
    }
});

document.getElementById('importCvBtn').addEventListener('click', async () => {
    const fileInput = document.getElementById('cvPdfFile');
    const file = fileInput.files[0];
    if (!file) {
        alert('Choose a PDF file first');
        return;
    }
    const btn = document.getElementById('importCvBtn');
    const spinner = document.getElementById('importSpinner');
    btn.disabled = true;
    spinner.classList.remove('d-none');
    try {
        const formData = new FormData();
        formData.append('file', file);
        const resp = await fetch('/api/profile/import-cv', {method: 'POST', body: formData});
        const data = await resp.json();
        if (!resp.ok) throw new Error(data.error || 'Status ' + resp.status);
        document.getElementById('profileText').value = data.text || '';
    } catch (err) {
        alert('Failed to import CV PDF: ' + err.message);
    } finally {
        btn.disabled = false;
        spinner.classList.add('d-none');
    }
});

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

loadProfile();
loadSkillGap();
