// Temporary filters toggle (Vue.js)

import { fetchVacanciesPage, refreshVacanciesTable, getFilterState } from './api.js';
import { renderJobRow, isScrolledPast } from './utils.js';

const { createApp, ref, onMounted } = Vue;

let currentTempPage = 0;
let tempTotalPages = 1;
let tempLoading = false;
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
            companies:        new Set(companies.filter(i => i.preferred).map(i => i.value.toLowerCase())),
            locations:        new Set(locations.filter(i => i.preferred).map(i => i.value.toLowerCase())),
            skills:           new Set(skills.filter(i => i.preferred).map(i => i.value.toLowerCase())),
            excludedLocations: new Set(locations.filter(i => !i.preferred).map(i => i.value.toLowerCase())),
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

function renderTempFiltersRows(tbody, jobs, columnVisibility) {
    if (cachedPreferredData) {
        const preferredTitleJobIds = computeTitleIds(jobs, cachedPreferredData.prefTitles);
        const excludedTitleJobIds  = computeTitleIds(jobs, cachedPreferredData.excTitles);
        jobs.forEach(job => {
            tbody.appendChild(renderJobRow(job, null, cachedPreferredData.names, columnVisibility, preferredTitleJobIds, excludedTitleJobIds));
            document.dispatchEvent(new CustomEvent('job-row-rendered', {detail: {jobId: job.jobId}}));
        });
    } else {
        jobs.forEach(job => {
            tbody.appendChild(renderJobRow(job, null, null, columnVisibility));
            document.dispatchEvent(new CustomEvent('job-row-rendered', {detail: {jobId: job.jobId}}));
        });
    }
}

// Fetches and appends the next page of vacancies (under the temp-filters preview) once the table
// has been scrolled past 80% — the temp-filters analogue of api.js's loadMoreVacanciesIfNeeded().
export async function loadMoreTempFiltersIfNeeded() {
    if (tempLoading) return;
    if (currentTempPage + 1 >= tempTotalPages) return;
    if (!isScrolledPast(document.getElementById('vacanciesTable'))) return;

    tempLoading = true;
    const nextPage = currentTempPage + 1;
    try {
        const data = await fetchVacanciesPage(nextPage);
        const tbody = document.getElementById('vacanciesTableBody');
        renderTempFiltersRows(tbody, data.jobs.content, data.columnVisibility);
        currentTempPage = nextPage;
        tempTotalPages = data.jobs.totalPages;
    } catch (e) {
        console.error('[vacancies] loadMoreTempFiltersIfNeeded: error loading page', e);
    } finally {
        tempLoading = false;
    }
}

createApp({
    setup() {
        const tempFiltersEnabled = ref(false);
        const isLoading = ref(false);
        const currentPage = ref(0);

        const loadTempFiltersPage = async (pageNum) => {
            isLoading.value = true;
            tempLoading = true;
            try {
                console.debug('[vacancies] loadTempFiltersPage: start, page', pageNum);
                const data = await fetchVacanciesPage(pageNum);
                console.debug('[vacancies] loadTempFiltersPage: fetched jobs=', data.jobs.content.length);

                const tbody = document.getElementById('vacanciesTableBody');
                tbody.innerHTML = '';
                renderTempFiltersRows(tbody, data.jobs.content, data.columnVisibility);

                currentTempPage = pageNum;
                tempTotalPages = data.jobs.totalPages;
                currentPage.value = pageNum;
                console.debug('[vacancies] loadTempFiltersPage: render complete for page', pageNum);
            } catch (e) {
                console.error('[vacancies] loadTempFiltersPage: error loading page', e);
            } finally {
                isLoading.value = false;
                tempLoading = false;
            }
        };

        const toggleTempFilters = async (enabled) => {
            if (enabled) {
                currentPage.value = 0;
                currentTempPage = 0;
                cachedPreferredData = await loadPreferredData();
                await loadTempFiltersPage(0);
                document.getElementById('tempFiltersStatus').style.display = 'inline-block';
            } else {
                cachedPreferredData = null;
                document.getElementById('tempFiltersStatus').style.display = 'none';
                await refreshVacanciesTable(0);
            }
        };

        onMounted(() => {
            document.addEventListener('filterChanged', async () => {
                console.debug('[vacancies] filterChanged event received (temp-filters), tempFiltersEnabled=', tempFiltersEnabled.value);
                if (!tempFiltersEnabled.value) return;
                cachedPreferredData = await loadPreferredData();
                await loadTempFiltersPage(0);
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
