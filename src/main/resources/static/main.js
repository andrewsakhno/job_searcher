// Main initialization and event handlers

import { triggerSearch, refreshNewIndicator, refreshUnprocessed, applyForJob, dismissJob, updateRecruiterName, refreshVacanciesTable } from './api.js';
import { adaptPagination } from './utils.js';
import { initNotes } from './notes.js';
import { initSkillsFilter, initCompaniesFilter, initLocationsFilter, initTitlesFilter, initColumnFilters, initFilterPopups } from './filters.js';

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

document.addEventListener('DOMContentLoaded', function () {
    initSkillsFilter();
    initTitlesFilter();
    initCompaniesFilter();
    initLocationsFilter();
    initColumnFilters();
    initFilterPopups();
    initNotes();
    initRecruiterInputs();
    initApplyButtons();
    initDeleteButtons();

    refreshNewIndicator();
    refreshUnprocessed();

    adaptPagination();
    window.addEventListener('resize', adaptPagination);

    document.addEventListener('filterChanged', () => refreshVacanciesTable(0));
});

// Make triggerSearch globally accessible for inline onclick handler
window.triggerSearch = triggerSearch;
