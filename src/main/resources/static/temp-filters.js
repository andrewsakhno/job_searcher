// Temporary filters toggle (Vue.js)

import { fetchVacanciesPage } from './api.js';
import { renderJobRow } from './utils.js';

const { createApp, ref, onMounted } = Vue;

let originalTableHtml = '';
let currentTempPage = 0;

const saveOriginalTable = () => {
    const tbody = document.querySelector('tbody');
    if (tbody) originalTableHtml = tbody.innerHTML;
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
                    tbody.appendChild(renderJobRow(job, null, null, data.columnVisibility));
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
