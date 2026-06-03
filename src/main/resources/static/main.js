// Main initialization and event handlers

import { triggerSearch, refreshNewIndicator, refreshUnprocessed, applyForJob, dismissJob, updateRecruiterName, refreshVacanciesTable, refreshSingleJob, getLastRowContext } from './api.js';
import { adaptPagination, renderJobRow } from './utils.js';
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

            const now = new Date();
            const pad = n => String(n).padStart(2, '0');
            const label = `${pad(now.getDate())}.${pad(now.getMonth() + 1)}.${now.getFullYear()} ${pad(now.getHours())}:${pad(now.getMinutes())}`;
            const dateDiv = document.createElement('div');
            dateDiv.className = 'text-muted small mt-1';
            dateDiv.textContent = label;
            btn.closest('td').appendChild(dateDiv);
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

const SEARCH_DIVIDER_KEY = 'search_divider_width';
const SEARCH_DIVIDER_MIN = 80;
const SEARCH_DIVIDER_DEFAULT = 200;

async function initSearchDivider() {
    const handle = document.getElementById('searchDivider');
    const inputGroup = document.getElementById('keywordInputGroup');
    if (!handle || !inputGroup) return;

    const applyWidth = (w) => {
        inputGroup.style.width = w + 'px';
        inputGroup.style.flexShrink = '0';
    };

    let savedWidth = SEARCH_DIVIDER_DEFAULT;
    try {
        const resp = await fetch('/api/properties/kv/' + SEARCH_DIVIDER_KEY);
        if (resp.ok) {
            const data = await resp.json();
            const w = parseInt(data.value, 10);
            if (!isNaN(w) && w >= SEARCH_DIVIDER_MIN) savedWidth = w;
        }
    } catch (e) {}
    applyWidth(savedWidth);

    let startX, startWidth;

    handle.addEventListener('pointerdown', (e) => {
        e.preventDefault();
        handle.setPointerCapture(e.pointerId);
        startX = e.clientX;
        startWidth = inputGroup.offsetWidth;
        handle.classList.add('dragging');
        document.body.style.userSelect = 'none';
    });

    handle.addEventListener('pointermove', (e) => {
        if (!handle.hasPointerCapture(e.pointerId)) return;
        applyWidth(Math.max(SEARCH_DIVIDER_MIN, startWidth + (e.clientX - startX)));
    });

    const onDragEnd = (e) => {
        if (!handle.hasPointerCapture(e.pointerId)) return;
        handle.releasePointerCapture(e.pointerId);
        handle.classList.remove('dragging');
        document.body.style.userSelect = '';
        const finalWidth = Math.max(SEARCH_DIVIDER_MIN, startWidth + (e.clientX - startX));
        fetch('/api/properties/kv/' + SEARCH_DIVIDER_KEY, {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({value: String(finalWidth)})
        }).catch(() => {});
    };
    handle.addEventListener('pointerup', onDragEnd);
    handle.addEventListener('pointercancel', onDragEnd);
}

function initKeywordInput() {
    const input = document.querySelector('#keywordForm input[name="keyword"]');
    const form = document.getElementById('keywordForm');
    if (!input || !form) return;

    let emptyTimer = null;

    input.addEventListener('input', () => {
        clearTimeout(emptyTimer);
        if (input.value === '') {
            emptyTimer = setTimeout(() => form.submit(), 2000);
        }
    });
}

function initRefreshButtons() {
    document.addEventListener('click', async (e) => {
        const btn = e.target.closest('.refresh-btn');
        if (!btn) return;

        const jobId = btn.dataset.id;
        const url = btn.dataset.url;
        const originalHTML = btn.innerHTML;
        btn.disabled = true;
        btn.innerHTML = '<span class="spinner-border spinner-border-sm"></span>';

        try {
            const resp = await refreshSingleJob(jobId, url);
            if (!resp.ok) {
                const body = await resp.json().catch(() => ({}));
                throw new Error(body.message || 'Status ' + resp.status);
            }
            const job = await resp.json();
            const existingRow = document.getElementById('row-' + jobId);
            if (existingRow) {
                const ctx = getLastRowContext();
                const newRow = renderJobRow(
                    job,
                    ctx?.preferredHighlightSet ?? new Set(),
                    ctx?.preferredNames        ?? null,
                    ctx?.columnVisibility      ?? null,
                    ctx?.preferredTitleJobIds  ?? new Set(),
                    null,
                    ctx?.refreshableSources    ?? new Set()
                );
                existingRow.replaceWith(newRow);
            }
        } catch (err) {
            btn.disabled = false;
            btn.innerHTML = originalHTML;
            alert('Refresh failed: ' + err.message);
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
    initRefreshButtons();

    refreshNewIndicator();
    refreshUnprocessed();

    adaptPagination();
    window.addEventListener('resize', adaptPagination);

    document.addEventListener('filterChanged', () => {
        if (document.getElementById('tempFiltersToggle')?.checked) return;
        refreshVacanciesTable(0);
    });

    document.getElementById('refreshTableBtn')?.addEventListener('click', () => refreshVacanciesTable(0));

    initSearchDivider();
    initKeywordInput();
});

// Make triggerSearch globally accessible for inline onclick handler
window.triggerSearch = triggerSearch;
