// Filters logic — DB-backed, no URL params for companies/locations/titles/skills

import { getFilterState, addFilterValue, removeFilterValue, clearFilterState, apiFetch, lookupSkill, markSkillNotSkill } from './api.js';

// ---- Shared helpers ----

export async function loadFilterPills(name, popupId, pillsId) {
    const items = await getFilterState(name);
    console.debug('[vacancies] loadFilterPills: received', name, items);
    renderPills(name, popupId, pillsId, items);
}

function displayValue(name, value) {
    if (name === 'skills') {
        const vl = value.toLowerCase();
        if (vl.endsWith(':nth')) return value.slice(0, -4);
    }
    return value;
}

function renderPills(name, popupId, pillsId, items) {
    const container = document.getElementById(pillsId);
    if (!container) return;

    // Update button label with +include | -exclude counts
    const preferredCount = items ? items.filter(i => i.preferred).length : 0;
    const excludeCount = items ? items.filter(i => !i.preferred).length : 0;
    const btn = document.querySelector(`.filter-summary-btn[data-filter="${name}"]`);
    if (btn) {
        const label = name.charAt(0).toUpperCase() + name.slice(1);
        btn.textContent = `${label}: +${preferredCount} | -${excludeCount}`;
        btn.classList.toggle('active', items && items.length > 0);
    }

    container.innerHTML = '';
    if (!items || items.length === 0) return;

    items.forEach(({value, preferred}) => {
        const pill = document.createElement('div');
        pill.className = 'skill-filter-pill' + (preferred ? ' preferred' : ' exclude');
        const span = document.createElement('span');
        span.textContent = displayValue(name, value);
        const removeSpan = document.createElement('span');
        removeSpan.className = 'remove-pill';
        removeSpan.textContent = '×';
        removeSpan.addEventListener('click', async () => {
            console.debug('[vacancies] removePill:', name, '=', value);
            await removeFilterValue(name, value);
            await loadFilterPills(name, popupId, pillsId);
            console.debug('[vacancies] removePill: dispatching filterChanged');
            document.dispatchEvent(new CustomEvent('filterChanged'));
        });
        pill.appendChild(span);
        pill.appendChild(document.createTextNode(' '));
        pill.appendChild(removeSpan);
        container.appendChild(pill);
    });

    reapplyPopupSearch(popupId);
}

export async function addAndRefresh(name, value, preferred, popupId, pillsId) {
    console.debug('[vacancies] addAndRefresh:', name, '=', value, 'preferred=', preferred);
    await addFilterValue(name, value, preferred);
    await loadFilterPills(name, popupId, pillsId);
    console.debug('[vacancies] addAndRefresh: dispatching filterChanged');
    document.dispatchEvent(new CustomEvent('filterChanged'));
}

export async function clearAndRefresh(name, popupId, pillsId) {
    console.debug('[vacancies] clearAndRefresh:', name);
    await clearFilterState(name);
    await loadFilterPills(name, popupId, pillsId);
    console.debug('[vacancies] clearAndRefresh: dispatching filterChanged');
    document.dispatchEvent(new CustomEvent('filterChanged'));
}

// ---- Skills filter ----

export function initSkillsFilter() {
    loadFilterPills('skills', 'skillsFilterPopup', 'skillsFilterPills');

    document.getElementById('clearSkillsFilterBtn')?.addEventListener('click', () => {
        clearAndRefresh('skills', 'skillsFilterPopup', 'skillsFilterPills');
    });

    document.addEventListener('click', (e) => {
        if (e.target.classList.contains('clickable-skill')) {
            const skill = e.target.dataset.skill;
            const sl = skill.toLowerCase();
            const displaySkill = sl.endsWith(':nth') ? skill.slice(0, -4) : skill;
            showCellModal('skill', displaySkill,
                () => addAndRefresh('skills', skill, true,  'skillsFilterPopup', 'skillsFilterPills'),
                () => addAndRefresh('skills', skill, false, 'skillsFilterPopup', 'skillsFilterPills')
            );
        }
    });
}

// ---- Companies filter ----

export function initCompaniesFilter() {
    loadFilterPills('companies', 'companiesFilterPopup', 'companiesFilterPills');

    document.addEventListener('click', (e) => {
        if (e.target.closest('.deviation-btn')) return;
        const td = e.target.closest('.clickable-company');
        if (!td) return;
        const company = td.dataset.company;
        if (!company?.trim()) return;
        showCellModal('company', company,
            () => addAndRefresh('companies', company, true,  'companiesFilterPopup', 'companiesFilterPills'),
            () => addAndRefresh('companies', company, false, 'companiesFilterPopup', 'companiesFilterPills')
        );
    });

    document.getElementById('clearCompaniesFilterBtn')?.addEventListener('click', () => {
        clearAndRefresh('companies', 'companiesFilterPopup', 'companiesFilterPills');
    });
}

// ---- Locations filter ----

export function initLocationsFilter() {
    loadFilterPills('locations', 'locationsFilterPopup', 'locationsFilterPills');

    document.addEventListener('click', (e) => {
        const td = e.target.closest('.clickable-location');
        if (!td) return;
        const location = td.dataset.location;
        if (!location?.trim()) return;
        showCellModal('location', location,
            () => addAndRefresh('locations', location, true,  'locationsFilterPopup', 'locationsFilterPills'),
            () => addAndRefresh('locations', location, false, 'locationsFilterPopup', 'locationsFilterPills')
        );
    });

    document.getElementById('clearLocationsFilterBtn')?.addEventListener('click', () => {
        clearAndRefresh('locations', 'locationsFilterPopup', 'locationsFilterPills');
    });
}

// ---- Titles filter ----

export function initTitlesFilter() {
    loadFilterPills('titles', 'titlesFilterPopup', 'titlesFilterPills');

    document.addEventListener('click', (e) => {
        const btn = e.target.closest('.title-filter-btn');
        if (!btn) return;
        const title = btn.dataset.title;
        if (!title) return;
        showCellModal('title', title,
            () => addAndRefresh('titles', title, true,  'titlesFilterPopup', 'titlesFilterPills'),
            () => addAndRefresh('titles', title, false, 'titlesFilterPopup', 'titlesFilterPills')
        );
    });

    document.getElementById('clearTitlesFilterBtn')?.addEventListener('click', () => {
        clearAndRefresh('titles', 'titlesFilterPopup', 'titlesFilterPills');
    });
}

// ---- Sub-sources filter ----

export function initSubSourcesFilter() {
    loadFilterPills('subSources', 'subSourcesFilterPopup', 'subSourcesFilterPills');

    document.addEventListener('click', (e) => {
        const btn = e.target.closest('.subsource-filter-btn');
        if (!btn) return;
        const subSource = btn.dataset.subsource;
        if (!subSource) return;
        showCellModal('sub-source', subSource,
            () => addAndRefresh('subSources', subSource, true,  'subSourcesFilterPopup', 'subSourcesFilterPills'),
            () => addAndRefresh('subSources', subSource, false, 'subSourcesFilterPopup', 'subSourcesFilterPills')
        );
    });

    document.getElementById('clearSubSourcesFilterBtn')?.addEventListener('click', () => {
        clearAndRefresh('subSources', 'subSourcesFilterPopup', 'subSourcesFilterPills');
    });
}

// ---- Column filter dropdowns (actions — URL-based, sources — DB-backed) ----

export function initColumnFilters() {
    document.querySelectorAll('th .col-filter-btn[data-bs-toggle="dropdown"]').forEach(btn => {
        new bootstrap.Dropdown(btn, {
            boundary: 'viewport',
            popperConfig: (cfg) => ({...cfg, strategy: 'fixed'})
        });
    });

    const filterPersistTimers = {};
    function currentFilterValues(param) {
        const values = new URLSearchParams(window.location.search).getAll(param);
        return values.slice().sort();
    }

    document.querySelectorAll('th .dropdown').forEach(dd => {
        const itemsEl = dd.querySelector('[data-param]');
        if (!itemsEl) return;
        const param = itemsEl.dataset.param;

        // Sources uses DB-backed storage; actions still uses URL-based
        if (param === 'sources') {
            dd.addEventListener('hidden.bs.dropdown', () => {
                if (filterPersistTimers[param]) clearTimeout(filterPersistTimers[param]);
                filterPersistTimers[param] = setTimeout(async () => {
                    delete filterPersistTimers[param];
                    const checked = Array.from(itemsEl.querySelectorAll('.col-filter-cb:checked')).map(el => el.value);
                    await persistFilterStateValues(param, checked);
                    updateSourcesActiveClass();
                    document.dispatchEvent(new CustomEvent('filterChanged'));
                }, 2000);
            });
            dd.addEventListener('show.bs.dropdown', () => {
                if (filterPersistTimers[param]) {
                    clearTimeout(filterPersistTimers[param]);
                    delete filterPersistTimers[param];
                }
            });
        } else {
            dd.addEventListener('show.bs.dropdown', () => {
                if (filterPersistTimers[param]) {
                    clearTimeout(filterPersistTimers[param]);
                    delete filterPersistTimers[param];
                }
            });
            dd.addEventListener('hidden.bs.dropdown', () => {
                if (filterPersistTimers[param]) clearTimeout(filterPersistTimers[param]);
                filterPersistTimers[param] = setTimeout(() => {
                    delete filterPersistTimers[param];
                    persistFilterStateValues(param, currentFilterValues(param));
                }, 2000);
            });
        }
    });

    function navigateWithParam(name, values) {
        sessionStorage.setItem('openFilterDropdown', name);
        const itemsEl = document.querySelector(`[data-param="${name}"]`);
        const searchInput = itemsEl?.closest('.dropdown-menu')?.querySelector('.filter-input');
        if (searchInput && searchInput.value) {
            sessionStorage.setItem('openFilterSearch', searchInput.value);
        } else {
            sessionStorage.removeItem('openFilterSearch');
        }
        const url = new URL(window.location.href);
        url.searchParams.delete(name);
        values.forEach(v => url.searchParams.append(name, v));
        url.searchParams.set('page', '0');
        window.location.href = url.toString();
    }

    (function reopenLastFilterDropdown() {
        const param = sessionStorage.getItem('openFilterDropdown');
        if (!param) return;
        sessionStorage.removeItem('openFilterDropdown');
        const itemsEl = document.querySelector(`[data-param="${param}"]`);
        const menu = itemsEl?.closest('.dropdown-menu');
        const btn = menu?.parentElement?.querySelector('[data-bs-toggle="dropdown"]');
        if (!btn) return;
        const dd = bootstrap.Dropdown.getInstance(btn)
            || new bootstrap.Dropdown(btn, {
                boundary: 'viewport',
                popperConfig: (cfg) => ({...cfg, strategy: 'fixed'})
            });
        dd.show();
        const savedSearch = sessionStorage.getItem('openFilterSearch');
        sessionStorage.removeItem('openFilterSearch');
        if (savedSearch) {
            const input = menu.querySelector('.filter-input');
            if (input) {
                input.value = savedSearch;
                input.dispatchEvent(new Event('input'));
            }
        }
    })();

    const EMPTY_SENTINELS = {actions: 'none'};
    function navigateWithFilterChange(name, values) {
        const sentinel = EMPTY_SENTINELS[name];
        if (sentinel && values.length === 0) values = [sentinel];
        navigateWithParam(name, values);
    }

    document.querySelectorAll('.col-filter-items, .filter-items').forEach(container => {
        const param = container.dataset.param;
        if (!param) return;
        container.addEventListener('change', e => {
            const cb = e.target;
            if (!cb.classList.contains('col-filter-cb')) return;
            const checked = Array.from(container.querySelectorAll('.col-filter-cb:checked')).map(el => el.value);
            // Sources uses DB-backed storage; actions still uses URL-based navigation
            if (param === 'sources') {
                // Schedule DB save (will be triggered by dropdown hidden event)
            } else {
                navigateWithFilterChange(param, checked);
            }
        });
    });

    document.querySelectorAll('.col-filter-clear').forEach(btn => {
        btn.addEventListener('click', async () => {
            const menu = btn.closest('.dropdown-menu');
            const itemsEl = menu.querySelector('[data-param]');
            if (!itemsEl) return;
            const param = itemsEl.dataset.param;
            if (param === 'sources') {
                await persistFilterStateValues(param, []);
                itemsEl.querySelectorAll('.col-filter-cb').forEach(cb => cb.checked = false);
                updateSourcesActiveClass();
                document.dispatchEvent(new CustomEvent('filterChanged'));
            } else {
                navigateWithParam(param, []);
            }
        });
    });

    function collectFilterEntries(menu) {
        const itemsEl = menu.querySelector('[data-param]');
        if (!itemsEl) return null;
        const cbs = itemsEl.querySelectorAll('.col-filter-cb');
        if (cbs.length) {
            return {
                param: itemsEl.dataset.param,
                entries: Array.from(cbs).map(cb => ({
                    value: cb.value,
                    visible: cb.closest('.form-check').style.display !== 'none',
                    selected: cb.checked
                }))
            };
        }
        return null;
    }

    document.querySelectorAll('.col-filter-actions').forEach(actions => {
        const clearBtn = actions.querySelector('.col-filter-clear');
        if (!clearBtn) return;

        const selAllBtn = document.createElement('button');
        selAllBtn.type = 'button';
        selAllBtn.className = 'btn btn-sm btn-outline-secondary me-1';
        selAllBtn.textContent = 'sel all';
        selAllBtn.addEventListener('click', async () => {
            const data = collectFilterEntries(actions.closest('.dropdown-menu'));
            if (!data) return;
            const values = data.entries.filter(e => e.visible || e.selected).map(e => e.value);
            if (data.param === 'sources') {
                const itemsEl = actions.closest('.dropdown-menu').querySelector('[data-param]');
                data.entries.forEach(e => {
                    const cb = itemsEl.querySelector(`.col-filter-cb[value="${e.value}"]`);
                    if (cb) cb.checked = e.visible || e.selected;
                });
                await persistFilterStateValues(data.param, values);
                updateSourcesActiveClass();
                document.dispatchEvent(new CustomEvent('filterChanged'));
            } else {
                navigateWithFilterChange(data.param, values);
            }
        });

        const invBtn = document.createElement('button');
        invBtn.type = 'button';
        invBtn.className = 'btn btn-sm btn-outline-secondary me-1';
        invBtn.textContent = 'inv sel';
        invBtn.addEventListener('click', async () => {
            const data = collectFilterEntries(actions.closest('.dropdown-menu'));
            if (!data) return;
            const values = data.entries.filter(e => e.visible ? !e.selected : e.selected).map(e => e.value);
            if (data.param === 'sources') {
                const itemsEl = actions.closest('.dropdown-menu').querySelector('[data-param]');
                data.entries.forEach(e => {
                    const cb = itemsEl.querySelector(`.col-filter-cb[value="${e.value}"]`);
                    if (cb) cb.checked = e.visible ? !e.selected : e.selected;
                });
                await persistFilterStateValues(data.param, values);
                updateSourcesActiveClass();
                document.dispatchEvent(new CustomEvent('filterChanged'));
            } else {
                navigateWithFilterChange(data.param, values);
            }
        });

        actions.insertBefore(selAllBtn, clearBtn);
        actions.insertBefore(invBtn, clearBtn);
    });

    document.querySelectorAll('.col-filter-menu .filter-input, .skills-menu .filter-input').forEach(input => {
        input.addEventListener('input', () => {
            const q = input.value.trim().toLowerCase();
            const menu = input.closest('.dropdown-menu');
            menu.querySelectorAll('.form-check').forEach(row => {
                const label = row.querySelector('label');
                row.style.display = (!label || label.textContent.toLowerCase().includes(q)) ? '' : 'none';
            });
        });
        input.addEventListener('click', e => e.stopPropagation());
        input.addEventListener('keydown', e => e.stopPropagation());
    });
}

// ---- Cell modal (shared by skills, company, location) ----

export function showCellModal(type, value, onInclude, onExclude) {
    document.getElementById('skillModalHeader').textContent = type + ': ' + value;
    document.getElementById('skillModalTitleBold').textContent = value;
    document.getElementById('skillModalBackdrop').style.display = 'block';
    document.getElementById('skillModalDialog').style.display = 'block';

    const includeBtn = document.getElementById('skillModalInclude');
    const newIncludeBtn = includeBtn.cloneNode(true);
    includeBtn.replaceWith(newIncludeBtn);
    newIncludeBtn.addEventListener('click', () => { closeSkillModal(); onInclude(); });

    const excludeBtn = document.getElementById('skillModalExclude');
    const newExcludeBtn = excludeBtn.cloneNode(true);
    excludeBtn.replaceWith(newExcludeBtn);
    newExcludeBtn.addEventListener('click', () => { closeSkillModal(); onExclude(); });

    const notSkillBtn = document.getElementById('skillModalNotSkill');
    const newNotSkillBtn = notSkillBtn.cloneNode(true);
    notSkillBtn.replaceWith(newNotSkillBtn);
    if (type === 'skill') {
        newNotSkillBtn.style.display = '';
        newNotSkillBtn.disabled = true;
        newNotSkillBtn.textContent = 'Not a skill';
        lookupSkill(value).then(({exists, notSkill}) => {
            if (exists && !notSkill) {
                newNotSkillBtn.disabled = false;
            } else if (notSkill) {
                newNotSkillBtn.textContent = 'Already marked';
            }
        });
        newNotSkillBtn.addEventListener('click', async () => {
            newNotSkillBtn.disabled = true;
            await markSkillNotSkill(value);
            closeSkillModal();
        });
    } else {
        newNotSkillBtn.style.display = 'none';
    }

    const backdrop = document.getElementById('skillModalBackdrop');
    const newBackdrop = backdrop.cloneNode(true);
    backdrop.replaceWith(newBackdrop);
    newBackdrop.addEventListener('click', closeSkillModal);
}

function closeSkillModal() {
    document.getElementById('skillModalBackdrop').style.display = 'none';
    document.getElementById('skillModalDialog').style.display = 'none';
}

function updateSourcesActiveClass() {
    const itemsEl = document.querySelector('[data-param="sources"]');
    if (!itemsEl) return;
    const btn = itemsEl.closest('.dropdown')?.querySelector('[data-bs-toggle="dropdown"]');
    if (!btn) return;
    const hasSelected = itemsEl.querySelectorAll('.col-filter-cb:checked').length > 0;
    btn.classList.toggle('active', hasSelected);
}

async function persistFilterStateValues(param, values) {
    await clearAllFilterValues(param);
    for (const value of values) {
        await apiFetch(`/api/properties/filter-state/${encodeURIComponent(param)}`, {
            method: 'POST',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({value, preferred: false})
        }).catch(() => {});
    }
}

async function clearAllFilterValues(param) {
    await apiFetch(`/api/properties/filter-state/${encodeURIComponent(param)}`, {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({value: ''})
    }).catch(() => {});
}

// ---- Filter popups (draggable, resizable, geometry persisted in js_properties) ----

const _popupGeometry = {};   // { filterName: {x, y, w, h} }
const _geoSaveTimers = {};   // debounce per filter

async function loadAllPopupGeometries() {
    const names = Array.from(document.querySelectorAll('.filter-popup[data-filter]'))
        .map(popup => popup.dataset.filter);
    await Promise.all(names.map(async name => {
        try {
            const resp = await apiFetch(`/api/properties/kv/filter_popup_${name}`);
            if (!resp.ok) return;
            const data = await resp.json();
            if (data.value) _popupGeometry[name] = JSON.parse(data.value);
        } catch (e) {}
    }));
}

function savePopupGeometry(filterName, popup) {
    if (_geoSaveTimers[filterName]) clearTimeout(_geoSaveTimers[filterName]);
    _geoSaveTimers[filterName] = setTimeout(async () => {
        delete _geoSaveTimers[filterName];
        const geo = {
            x: Math.round(parseFloat(popup.style.left) || 0),
            y: Math.round(parseFloat(popup.style.top)  || 0),
            w: popup.offsetWidth,
            h: popup.offsetHeight,
        };
        _popupGeometry[filterName] = geo;
        await apiFetch(`/api/properties/kv/filter_popup_${filterName}`, {
            method: 'PUT',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({value: JSON.stringify(geo)})
        }).catch(() => {});
    }, 400);
}

function reapplyPopupSearch(popupId) {
    const popup = document.getElementById(popupId);
    if (!popup) return;
    const input = popup.querySelector('.filter-popup-search-input');
    if (!input) return;
    const q = input.value.trim().toLowerCase();
    if (!q) return;
    popup.querySelector('.filter-popup-body')?.querySelectorAll('.skill-filter-pill').forEach(pill => {
        const text = pill.querySelector('span')?.textContent?.toLowerCase() ?? '';
        pill.style.display = text.includes(q) ? '' : 'none';
    });
}

function applyGeometryToPopup(filterName, popup, fallbackRect) {
    const g = _popupGeometry[filterName];
    if (g) {
        popup.style.left   = g.x + 'px';
        popup.style.top    = g.y + 'px';
        if (g.w) popup.style.width  = g.w + 'px';
        if (g.h) popup.style.height = g.h + 'px';
    } else {
        popup.style.left = Math.max(0, fallbackRect.left) + 'px';
        popup.style.top  = (fallbackRect.bottom + 4) + 'px';
    }
}

let _dragState = null;

document.addEventListener('mousemove', (e) => {
    if (!_dragState) return;
    _dragState.popup.style.left = (_dragState.startLeft + e.clientX - _dragState.startX) + 'px';
    _dragState.popup.style.top  = (_dragState.startTop  + e.clientY - _dragState.startY) + 'px';
});

document.addEventListener('mouseup', () => {
    if (_dragState) savePopupGeometry(_dragState.filterName, _dragState.popup);
    _dragState = null;
});

export function initFilterPopups() {
    // Pre-fetch stored geometries (fire & forget — applied when popup opens)
    loadAllPopupGeometries();

    // Toggle popup open/close on button click
    document.querySelectorAll('.filter-summary-btn').forEach(btn => {
        btn.addEventListener('click', () => {
            const popupId  = btn.dataset.popup;
            const filterName = btn.dataset.filter;
            const popup    = document.getElementById(popupId);
            if (!popup) return;

            if (popup.style.display === 'flex') {
                popup.style.display = 'none';
            } else {
                applyGeometryToPopup(filterName, popup, btn.getBoundingClientRect());
                popup.style.display = 'flex';
                // Reset search on every open
                const searchInput = popup.querySelector('.filter-popup-search-input');
                const searchClear = popup.querySelector('.filter-popup-search-clear');
                if (searchInput) searchInput.value = '';
                if (searchClear) searchClear.style.visibility = 'hidden';
                popup.querySelectorAll('.skill-filter-pill').forEach(p => p.style.display = '');
            }
        });
    });

    // X button closes popup
    document.querySelectorAll('.filter-popup-close').forEach(closeBtn => {
        closeBtn.addEventListener('click', () => {
            closeBtn.closest('.filter-popup').style.display = 'none';
        });
    });

    // Drag via header
    document.querySelectorAll('.filter-popup-header').forEach(header => {
        header.addEventListener('mousedown', (e) => {
            if (e.target.classList.contains('filter-popup-close')) return;
            const popup = header.closest('.filter-popup');
            _dragState = {
                popup,
                filterName: popup.dataset.filter,
                startX:    e.clientX,
                startY:    e.clientY,
                startLeft: parseFloat(popup.style.left) || 0,
                startTop:  parseFloat(popup.style.top)  || 0,
            };
            e.preventDefault();
        });
    });

    // ResizeObserver — save geometry after user resizes popup
    const resizeObserver = new ResizeObserver(entries => {
        for (const entry of entries) {
            const popup = entry.target;
            if (popup.style.display !== 'flex') continue;
            savePopupGeometry(popup.dataset.filter, popup);
        }
    });
    document.querySelectorAll('.filter-popup').forEach(p => resizeObserver.observe(p));

    // Search input — live filter pills, X clears
    document.querySelectorAll('.filter-popup').forEach(popup => {
        const input   = popup.querySelector('.filter-popup-search-input');
        const clearBtn = popup.querySelector('.filter-popup-search-clear');
        const body    = popup.querySelector('.filter-popup-body');
        if (!input || !body) return;

        function filterPills() {
            const q = input.value.trim().toLowerCase();
            clearBtn.style.visibility = q ? 'visible' : 'hidden';
            body.querySelectorAll('.skill-filter-pill').forEach(pill => {
                const text = pill.querySelector('span')?.textContent?.toLowerCase() ?? '';
                pill.style.display = (!q || text.includes(q)) ? '' : 'none';
            });
        }

        input.addEventListener('input', filterPills);

        clearBtn.addEventListener('click', () => {
            input.value = '';
            clearBtn.style.visibility = 'hidden';
            body.querySelectorAll('.skill-filter-pill').forEach(p => p.style.display = '');
            input.focus();
        });
    });
}
