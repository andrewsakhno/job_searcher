// Temporary filters toggle (Vue.js)

import { fetchVacanciesPage } from './api.js';
import { escapeHtml, escapeAttr, formatDiscoveredTime, getAgeDaysClass } from './utils.js';

const { createApp, ref, onMounted } = Vue;

let originalTableHtml = '';
let filteredJobIdsSet = new Set();
let currentTempPage = 0;

const saveOriginalTable = () => {
    const tbody = document.querySelector('tbody');
    if (tbody) {
        originalTableHtml = tbody.innerHTML;
        filteredJobIdsSet = new Set(
            Array.from(tbody.querySelectorAll('tr')).map(tr => tr.id)
        );
    }
};

saveOriginalTable();

createApp({
    setup() {
        const tempFiltersEnabled = ref(false);
        const isLoading = ref(false);
        const currentPage = ref(0);

        const loadTempFiltersPage = async (pageNum) => {
            isLoading.value = true;
            try {
                const data = await fetchVacanciesPage(pageNum);

                const tbody = document.querySelector('tbody');
                tbody.innerHTML = '';

                data.jobs.content.forEach(job => {
                    const row = renderJobRow(job);
                    const isUnmatched = !filteredJobIdsSet.has('row-' + job.jobId);
                    if (isUnmatched) row.classList.add('unmatched-row');
                    tbody.appendChild(row);
                });

                currentTempPage = pageNum;
                currentPage.value = pageNum;
                updatePaginationUI(pageNum, data.jobs.totalPages);
            } catch (e) {
                console.error('Error loading page:', e);
            } finally {
                isLoading.value = false;
            }
        };

        const updatePaginationUI = (activePage, totalPages) => {
            const nav = document.getElementById('paginationNav');
            if (!nav) return;

            nav.querySelectorAll('.page-num-item').forEach(item => {
                item.classList.toggle('active', parseInt(item.dataset.page) === activePage);
            });
        };

        const toggleTempFilters = async (enabled) => {
            if (enabled) {
                currentPage.value = 0;
                currentTempPage = 0;
                await loadTempFiltersPage(0);
                document.getElementById('tempFiltersStatus').style.display = 'inline-block';
                setupPaginationHandlers();
            } else {
                const tbody = document.querySelector('tbody');
                tbody.innerHTML = originalTableHtml;
                document.getElementById('tempFiltersStatus').style.display = 'none';
                removePaginationHandlers();
            }
        };

        const setupPaginationHandlers = () => {
            const nav = document.getElementById('paginationNav');
            if (!nav) return;

            nav.querySelectorAll('.page-num-item a').forEach(link => {
                link.addEventListener('click', (e) => {
                    e.preventDefault();
                    const pageNum = parseInt(link.closest('.page-num-item').dataset.page);
                    loadTempFiltersPage(pageNum);
                });
            });

            const prevBtn = nav.querySelector('.page-item:first-child a');
            if (prevBtn && !nav.querySelector('.page-item:first-child').classList.contains('disabled')) {
                prevBtn.addEventListener('click', (e) => {
                    e.preventDefault();
                    if (currentTempPage > 0) {
                        loadTempFiltersPage(currentTempPage - 1);
                    }
                });
            }

            const nextBtn = nav.querySelector('.page-item:last-child a');
            if (nextBtn && !nav.querySelector('.page-item:last-child').classList.contains('disabled')) {
                nextBtn.addEventListener('click', (e) => {
                    e.preventDefault();
                    const totalPages = parseInt(nav.dataset.total);
                    if (currentTempPage < totalPages - 1) {
                        loadTempFiltersPage(currentTempPage + 1);
                    }
                });
            }
        };

        const removePaginationHandlers = () => {
            const nav = document.getElementById('paginationNav');
            if (!nav) return;
            const newNav = nav.cloneNode(true);
            nav.parentNode.replaceChild(newNav, nav);
        };

        const renderJobRow = (job) => {
            const tr = document.createElement('tr');
            tr.id = 'row-' + job.jobId;

            const ageClass = getAgeDaysClass(job.discoveredAt);

            tr.innerHTML = `
                <td class="${ageClass}">
                    <a href="${escapeAttr(job.url)}" target="_blank" rel="noopener noreferrer" class="fw-semibold text-decoration-none">${escapeHtml(job.title)}</a>
                    <button type="button" class="title-filter-btn title-exclude-btn ms-1" data-title="${escapeAttr(job.title)}" title="Exclude">&#10007;</button>
                </td>
                <td class="clickable-company" data-company="${escapeAttr(job.company || '')}"><span class="company-badge">${escapeHtml(job.company || '')}</span></td>
                <td class="clickable-location" data-location="${escapeAttr(job.location || '')}"><span class="location-badge">${escapeHtml(job.location || '')}</span></td>
                <td>
                    ${job.salary ? `<span class="badge bg-success salary-badge">${escapeHtml(job.salary)}</span>` : '<span class="text-muted small">—</span>'}
                </td>
                <td><span class="badge bg-secondary">${escapeHtml(job.source)}</span></td>
                <td class="skills-cell">
                    ${job.skills ? `<span>${job.skills.split(',').map(s => `<span class="badge bg-light text-dark border skill-badge clickable-skill" data-skill="${escapeAttr(s.trim())}">${escapeHtml(s.trim())}</span>`).join('')}</span>` : '<span class="text-muted small">—</span>'}
                </td>
                <td>${job.duplicateOf ? `<a href="/vacancy?id=${escapeAttr(job.duplicateOf)}" class="badge bg-warning text-dark text-decoration-none">дубликат</a>` : ''}</td>
                <td>
                    <input type="text" class="form-control form-control-sm recruiter-input" value="${escapeAttr(job.recruiter || '')}" data-id="${escapeAttr(job.jobId)}" data-original-value="${escapeAttr(job.recruiter || '')}" placeholder="Agency / recruiter..." style="min-width:130px">
                </td>
                <td class="text-muted small sticky-r sticky-r-discovered">
                    <strong>${formatDiscoveredTime(job.discoveredAt)}</strong>
                </td>
                <td class="text-nowrap text-center sticky-r sticky-r-actions">
                    <button class="btn btn-sm btn-outline-success me-1 apply-btn" data-id="${escapeAttr(job.jobId)}" ${job.applied || job.dismissed ? 'disabled' : ''}>Apply</button>
                    <button class="btn btn-sm btn-outline-danger delete-btn" data-id="${escapeAttr(job.jobId)}" ${job.applied || job.dismissed ? 'disabled' : ''}>Delete</button>
                </td>
            `;
            return tr;
        };

        return {
            tempFiltersEnabled,
            isLoading,
            currentPage,
            toggleTempFilters,
            loadTempFiltersPage
        };
    },
    watch: {
        tempFiltersEnabled(newVal) {
            this.toggleTempFilters(newVal);
        }
    }
}).mount('#tempFiltersControl');
