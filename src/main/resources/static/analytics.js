// Analytics page functionality

function escapeHtml(str) {
    const div = document.createElement('div');
    div.textContent = str;
    return div.innerHTML;
}

async function loadSkillStats(days) {
    const tbody = document.getElementById('skillsTableBody');
    tbody.innerHTML = '<tr><td colspan="2" class="text-muted small">Loading...</td></tr>';
    try {
        const resp = await fetch('/api/analytics/skills?days=' + days);
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const data = await resp.json();
        const skills = data.skills || [];
        if (skills.length === 0) {
            tbody.innerHTML = '<tr><td colspan="2" class="text-muted small">No vacancies discovered in this window.</td></tr>';
            return;
        }
        tbody.innerHTML = skills.map(item =>
            '<tr><td>' + escapeHtml(item.skill) + '</td><td class="text-end">' + item.count + '</td></tr>'
        ).join('');
    } catch (err) {
        tbody.innerHTML = '<tr><td colspan="2" class="text-danger small">Failed to load: ' + escapeHtml(err.message) + '</td></tr>';
    }
}

document.getElementById('daysToggle').addEventListener('click', (e) => {
    const btn = e.target.closest('button[data-days]');
    if (!btn) return;
    document.querySelectorAll('#daysToggle button').forEach(b => b.classList.remove('active'));
    btn.classList.add('active');
    loadSkillStats(btn.dataset.days);
});

loadSkillStats(1);
