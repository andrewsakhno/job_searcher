// Main initialization and event handlers

import { triggerSearch, refreshNewIndicator, refreshUnprocessed, applyForJob, dismissJob, updateRecruiterName } from './api.js';
import { initNotes } from './notes.js';
import { initSkillsFilter, initCompaniesFilter, initLocationsFilter, initTitlesFilter, initColumnFilters } from './filters.js';

function initRecruiterInputs() {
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
            await updateRecruiterName(jobId, input.value);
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
}

function initApplyButtons() {
    document.addEventListener('click', async (e) => {
        const btn = e.target.closest('.apply-btn');
        if (!btn) return;

        const jobId = btn.dataset.id;
        const row = document.getElementById('row-' + jobId);
        try {
            const resp = await applyForJob(jobId);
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
}

function initDeleteButtons() {
    document.addEventListener('click', async (e) => {
        const btn = e.target.closest('.delete-btn');
        if (!btn) return;

        const jobId = btn.dataset.id;
        try {
            const resp = await dismissJob(jobId);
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
}

function adaptPagination() {
    const nav = document.getElementById('paginationNav');
    if (!nav) return;
    const ul = nav.querySelector('ul');
    ul.querySelectorAll('.page-ellipsis').forEach(e => e.remove());

    const current = parseInt(nav.dataset.current);
    const total   = parseInt(nav.dataset.total);
    const w = window.innerWidth;
    const delta = w < 480 ? 1 : w < 768 ? 2 : w < 1200 ? 3 : 5;

    let lastShown = null;
    ul.querySelectorAll('.page-num-item').forEach(item => {
        const p = parseInt(item.dataset.page);
        const show = p === 0 || p === total - 1 || Math.abs(p - current) <= delta;
        item.hidden = !show;
        if (show) {
            if (lastShown !== null && p - lastShown > 1) {
                const el = document.createElement('li');
                el.className = 'page-item disabled page-ellipsis';
                el.innerHTML = '<span class="page-link px-2">…</span>';
                ul.insertBefore(el, item);
            }
            lastShown = p;
        }
    });
}

document.addEventListener('DOMContentLoaded', function () {
    initSkillsFilter();
    initTitlesFilter();
    initCompaniesFilter();
    initLocationsFilter();
    initColumnFilters();
    initNotes();
    initRecruiterInputs();
    initApplyButtons();
    initDeleteButtons();

    refreshNewIndicator();
    refreshUnprocessed();

    adaptPagination();
    window.addEventListener('resize', adaptPagination);
});

// Make triggerSearch globally accessible for inline onclick handler
window.triggerSearch = triggerSearch;
