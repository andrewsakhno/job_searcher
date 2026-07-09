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

loadProfile();
loadSkillGap();
