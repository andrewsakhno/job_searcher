// Temporary filters toggle (Vue.js)

import { fetchVacanciesPage, refreshVacanciesTable, getFilterState } from './api.js';
import { renderJobRow } from './utils.js';

const { createApp, ref, onMounted } = Vue;

let currentTempPage = 0;
let cachedPreferredData = null;

async function loadPreferredData() {
    const [titles, skills, companies, locations] = await Promise.all([
        getFilterState('titles'),
        getFilterState('skills'),
        getFilterState('companies'),
        getFilterState('locations')
    ]);
    return {
        names: {
            companies:        new Set(companies.filter(i => i.preferred).map(i => i.value)),
            locations:        new Set(locations.filter(i => i.preferred).map(i => i.value)),
            skills:           new Set(skills.filter(i => i.preferred).map(i => i.value.toLowerCase())),
            excludedLocations: new Set(locations.filter(i => !i.preferred).map(i => i.value)),
            excludedSkills:    new Set(skills.filter(i => !i.preferred).map(i => i.value.toLowerCase())),
        },
        prefTitles: titles.filter(i => i.preferred).map(i => i.value.toLowerCase()),
        excTitles:  titles.filter(i => !i.preferred).map(i => i.value.toLowerCase())
    };
}

function computeTitleIds(jobs, titlePatterns) {
    if (!titlePatterns || titlePatterns.length === 0) return new Set();
    return new Set(
        jobs
            .filter(job => job.title && titlePatterns.some(t => job.title.toLowerCase().includes(t)))
            .map(job => job.jobId)
    );
}

createApp({
    setup() {
        const tempFiltersEnabled = ref(false);
        const isLoading = ref(false);
        const currentPage = ref(0);

        const loadTempFiltersPage = async (pageNum) => {
            isLoading.value = true;
            try {
                console.debug('[vacancies] loadTempFiltersPage: start, page', pageNum);
                const data = await fetchVacanciesPage(pageNum);
                console.debug('[vacancies] loadTempFiltersPage: fetched jobs=', data.jobs.content.length);

                const tbody = document.getElementById('vacanciesTableBody');
                tbody.innerHTML = '';

                if (cachedPreferredData) {
                    const preferredTitleJobIds = computeTitleIds(data.jobs.content, cachedPreferredData.prefTitles);
                    const excludedTitleJobIds  = computeTitleIds(data.jobs.content, cachedPreferredData.excTitles);
                    data.jobs.content.forEach(job => {
                        tbody.appendChild(renderJobRow(job, null, cachedPreferredData.names, data.columnVisibility, preferredTitleJobIds, excludedTitleJobIds));
                    });
                } else {
                    data.jobs.content.forEach(job => {
                        tbody.appendChild(renderJobRow(job, null, null, data.columnVisibility));
                    });
                }

                currentTempPage = pageNum;
                currentPage.value = pageNum;
                updatePaginationUI(pageNum, data.jobs.totalPages);
                console.debug('[vacancies] loadTempFiltersPage: render complete for page', pageNum);
            } catch (e) {
                console.error('[vacancies] loadTempFiltersPage: error loading page', e);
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
                cachedPreferredData = await loadPreferredData();
                await loadTempFiltersPage(0);
                document.getElementById('tempFiltersStatus').style.display = 'inline-block';
                setupPaginationHandlers();
            } else {
                cachedPreferredData = null;
                document.getElementById('tempFiltersStatus').style.display = 'none';
                removePaginationHandlers();
                await refreshVacanciesTable(0);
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

        onMounted(() => {
            document.addEventListener('filterChanged', async () => {
                console.debug('[vacancies] filterChanged event received (temp-filters), tempFiltersEnabled=', tempFiltersEnabled.value);
                if (!tempFiltersEnabled.value) return;
                cachedPreferredData = await loadPreferredData();
                await loadTempFiltersPage(currentTempPage);
                setupPaginationHandlers();
            });
        });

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
