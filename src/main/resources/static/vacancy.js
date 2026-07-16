// Vacancy page functionality

const inputStates = new Map();

document.addEventListener('focus', (e) => {
    const input = e.target.closest('.recruiter-input');
    if (!input) return;
    inputStates.set(input, input.value);
}, true);

document.addEventListener('blur', async (e) => {
    const input = e.target.closest('.recruiter-input');
    if (!input) return;

    const originalValue = inputStates.get(input) ?? input.value;
    if (input.value === originalValue) return;

    const jobId = input.dataset.id;
    try {
        await fetch('/api/jobs/recruiter?jobId=' + encodeURIComponent(jobId), {
            method: 'PATCH',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({recruiter: input.value})
        });
        inputStates.set(input, input.value);
        input.classList.add('border-success');
        setTimeout(() => input.classList.remove('border-success'), 1500);
    } catch (e) {
        input.classList.add('border-danger');
    }
}, true);

document.addEventListener('keydown', (e) => {
    const input = e.target.closest('.recruiter-input');
    if (!input) return;

    const originalValue = inputStates.get(input) ?? input.value;
    if (e.key === 'Enter') input.blur();
    if (e.key === 'Escape') { input.value = originalValue; input.blur(); }
});

document.addEventListener('click', async (e) => {
    const btn = e.target.closest('.apply-btn');
    if (!btn) return;

    const jobId = btn.dataset.id;
    const row = document.getElementById('row-' + jobId);
    try {
        const resp = await fetch('/api/jobs/apply?jobId=' + encodeURIComponent(jobId), {method: 'PATCH'});
        if (!resp.ok) throw new Error('Status ' + resp.status);
        window.open(row.dataset.url, '_blank', 'noopener,noreferrer');
        row.classList.remove('row-dismissed');
        row.classList.add('row-applied');
        btn.disabled = true;
        row.querySelector('.delete-btn').disabled = true;
    } catch (e) {
        alert('Failed to mark as applied: ' + e.message);
    }
});

document.addEventListener('click', async (e) => {
    const btn = e.target.closest('.delete-btn');
    if (!btn) return;

    const jobId = btn.dataset.id;
    try {
        const resp = await fetch('/api/jobs/dismiss?jobId=' + encodeURIComponent(jobId), {method: 'POST'});
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const row = document.getElementById('row-' + jobId);
        row.classList.remove('row-applied');
        row.classList.add('row-dismissed');
        btn.disabled = true;
        row.querySelector('.apply-btn').disabled = true;
    } catch (e) {
        alert('Failed to dismiss: ' + e.message);
    }
});

document.addEventListener('click', async (e) => {
    const btn = e.target.closest('.mark-btn');
    if (!btn) return;

    const jobId = btn.dataset.id;
    const row = document.getElementById('row-' + jobId);
    const newMarked = btn.textContent.trim() === 'Mark';
    try {
        const resp = await fetch('/api/jobs/marked?jobId=' + encodeURIComponent(jobId) + '&marked=' + newMarked, {method: 'PATCH'});
        if (!resp.ok) throw new Error('Status ' + resp.status);
        row.classList.remove('row-marked');
        if (newMarked) row.classList.add('row-marked');
        btn.textContent = newMarked ? 'Unmark' : 'Mark';
    } catch (e) {
        alert('Failed to update marked state: ' + e.message);
    }
});

document.addEventListener('click', async (e) => {
    const btn = e.target.closest('.refresh-btn');
    if (!btn) return;

    const jobId = btn.dataset.id;
    const url = btn.dataset.url;
    const originalHTML = btn.innerHTML;
    btn.disabled = true;
    btn.innerHTML = '<span class="spinner-border spinner-border-sm"></span>';

    try {
        const resp = await fetch(
            '/api/jobs/refresh?jobId=' + encodeURIComponent(jobId) + '&url=' + encodeURIComponent(url),
            {method: 'POST'}
        );
        if (!resp.ok) {
            const body = await resp.json().catch(() => ({}));
            throw new Error(body.message || 'Status ' + resp.status);
        }
        location.reload();
    } catch (err) {
        btn.disabled = false;
        btn.innerHTML = originalHTML;
        alert('Refresh failed: ' + err.message);
    }
});
