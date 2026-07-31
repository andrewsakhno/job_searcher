// Vacancy page functionality

import { apiFetch } from './api.js';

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
        await apiFetch('/api/jobs/recruiter?jobId=' + encodeURIComponent(jobId), {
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
        const resp = await apiFetch('/api/jobs/apply?jobId=' + encodeURIComponent(jobId), {method: 'PATCH'});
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
        const resp = await apiFetch('/api/jobs/dismiss?jobId=' + encodeURIComponent(jobId), {method: 'POST'});
        if (!resp.ok) throw new Error('Status ' + resp.status);
        const row = document.getElementById('row-' + jobId);
        row.classList.remove('row-applied');
        row.classList.add('row-dismissed');
        row.classList.remove('row-marked');
        btn.disabled = true;
        row.querySelector('.apply-btn').disabled = true;
        const markBtn = row.querySelector('.mark-btn');
        if (markBtn) markBtn.textContent = 'Mark';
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
        const resp = await apiFetch('/api/jobs/marked?jobId=' + encodeURIComponent(jobId) + '&marked=' + newMarked, {method: 'PATCH'});
        if (!resp.ok) throw new Error('Status ' + resp.status);
        row.classList.remove('row-marked');
        if (newMarked) row.classList.add('row-marked');
        btn.textContent = newMarked ? 'Unmark' : 'Mark';
    } catch (e) {
        alert('Failed to update marked state: ' + e.message);
    }
});

// --- Tailored CV generation (card below the vacancy table) ---

const cvGenCard = document.getElementById('cvGenCard');

function cvGenElements() {
    return {
        jobId: cvGenCard.dataset.jobId,
        btn: document.getElementById('cvGenBtn'),
        btnLabel: document.getElementById('cvGenBtnLabel'),
        spinner: document.getElementById('cvGenSpinner'),
        language: document.getElementById('cvGenLanguage'),
        viewLink: document.getElementById('cvGenViewLink'),
        pdfLink: document.getElementById('cvGenPdfLink'),
        deleteBtn: document.getElementById('cvGenDeleteBtn'),
        status: document.getElementById('cvGenStatus')
    };
}

function cvGenShowResult(meta) {
    const el = cvGenElements();
    const q = '?jobId=' + encodeURIComponent(el.jobId);
    el.viewLink.href = '/cv-generate/html' + q;
    el.pdfLink.href = '/cv-generate/pdf' + q;
    el.viewLink.classList.remove('d-none');
    el.pdfLink.classList.remove('d-none');
    el.deleteBtn.classList.remove('d-none');
    el.btnLabel.textContent = 'Regenerate';
    el.status.textContent = 'Generated (' + (meta.language || '?') + ', ' + (meta.provider || '?') + ') at '
        + (meta.updatedAt ? meta.updatedAt.replace('T', ' ').substring(0, 16) : '?');
    el.status.className = 'small text-muted mt-2';
}

function cvGenShowEmpty() {
    const el = cvGenElements();
    el.viewLink.classList.add('d-none');
    el.pdfLink.classList.add('d-none');
    el.deleteBtn.classList.add('d-none');
    el.btnLabel.textContent = 'Generate CV';
    el.status.textContent = '';
}

async function cvGenLoad() {
    const el = cvGenElements();
    try {
        const resp = await apiFetch('/api/cv-generate?jobId=' + encodeURIComponent(el.jobId));
        if (resp.ok) {
            cvGenShowResult(await resp.json());
        } else {
            cvGenShowEmpty();
        }
    } catch (e) {
        cvGenShowEmpty();
    }
}

async function cvGenPoll(id, {intervalMs = 3000, timeoutMs = 15 * 60 * 1000} = {}) {
    const start = Date.now();
    while (Date.now() - start < timeoutMs) {
        const resp = await apiFetch('/api/cv-generate/poll/' + encodeURIComponent(id));
        const data = await resp.json();
        if (data.status !== 'PENDING') return data;
        await new Promise(r => setTimeout(r, intervalMs));
    }
    return {status: 'FAILED', error: 'Timed out waiting for CV generation'};
}

if (cvGenCard) {
    cvGenLoad();

    document.getElementById('cvGenBtn').addEventListener('click', async () => {
        const el = cvGenElements();
        el.btn.disabled = true;
        el.spinner.classList.remove('d-none');
        el.status.textContent = 'Queued — generation waits for the LLM rate-limit slot, this can take a few minutes...';
        el.status.className = 'small text-muted mt-2';
        try {
            const resp = await apiFetch('/api/cv-generate', {
                method: 'POST',
                headers: {'Content-Type': 'application/json'},
                body: JSON.stringify({jobId: el.jobId, language: el.language.value})
            });
            const data = await resp.json();
            if (!resp.ok) throw new Error(data.error || 'Status ' + resp.status);
            const result = await cvGenPoll(data.id);
            if (result.status !== 'DONE') throw new Error(result.error || 'Generation failed');
            await cvGenLoad();
        } catch (err) {
            el.status.textContent = 'Failed: ' + err.message;
            el.status.className = 'small text-danger mt-2';
        } finally {
            el.btn.disabled = false;
            el.spinner.classList.add('d-none');
        }
    });

    document.getElementById('cvGenDeleteBtn').addEventListener('click', async () => {
        const el = cvGenElements();
        if (!confirm('Delete the generated CV for this vacancy?')) return;
        try {
            const resp = await apiFetch('/api/cv-generate?jobId=' + encodeURIComponent(el.jobId), {method: 'DELETE'});
            if (!resp.ok) throw new Error('Status ' + resp.status);
            cvGenShowEmpty();
        } catch (err) {
            alert('Failed to delete generated CV: ' + err.message);
        }
    });
}

document.addEventListener('click', async (e) => {
    const btn = e.target.closest('.refresh-btn');
    if (!btn) return;

    const jobId = btn.dataset.id;
    const url = btn.dataset.url;
    const originalHTML = btn.innerHTML;
    btn.disabled = true;
    btn.innerHTML = '<span class="spinner-border spinner-border-sm"></span>';

    try {
        const resp = await apiFetch(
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
