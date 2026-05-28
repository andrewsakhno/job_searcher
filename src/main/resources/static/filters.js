// Filters logic

import { persistFilterState, clearFilterState } from './api.js';

const preferredSkillsSet    = new Set(Array.from(document.querySelectorAll('.pref-skill')).map(el => el.value));
const preferredTitlesSet    = new Set(Array.from(document.querySelectorAll('.pref-title')).map(el => el.value));
const preferredCompaniesSet = new Set(Array.from(document.querySelectorAll('.pref-company')).map(el => el.value));
const preferredLocationsSet = new Set(Array.from(document.querySelectorAll('.pref-location')).map(el => el.value));

// Skills filter
let skillsFilterState = {};

export function initSkillsFilter() {
    const urlSkills = new URLSearchParams(window.location.search).getAll('skills');
    const fromHidden = urlSkills.length === 0;
    const sources = fromHidden
        ? Array.from(document.querySelectorAll('#keywordForm input[name="skills"]')).map(el => el.value).filter(Boolean)
        : urlSkills;
    sources.forEach(skill => {
        if (skill.startsWith('-')) {
            skillsFilterState[skill.substring(1)] = 'exclude';
        } else if (skill) {
            skillsFilterState[skill] = 'include';
        }
    });
    if (fromHidden && sources.length > 0) {
        const url = new URL(window.location.href);
        sources.forEach(v => url.searchParams.append('skills', v));
        history.replaceState(null, '', url.toString());
    }
    updateSkillsFilterRow();

    document.getElementById('clearSkillsFilterBtn')?.addEventListener('click', async () => {
        skillsFilterState = {};
        updateSkillsFilterRow();
        const url = new URL(window.location.href);
        url.searchParams.delete('skills');
        url.searchParams.set('page', '0');
        await clearFilterState('skills');
        window.location.href = url.toString();
    });

    document.addEventListener('click', (e) => {
        if (e.target.classList.contains('clickable-skill')) {
            showSkillModal(e.target.dataset.skill);
        }
    });
}

function updateSkillsFilterRow() {
    const row = document.getElementById('skillsFilterRow');
    const pillsContainer = document.getElementById('skillsFilterPills');

    const skills = Object.entries(skillsFilterState);
    if (skills.length === 0) {
        row.style.display = 'none';
        return;
    }

    row.style.display = 'block';
    pillsContainer.innerHTML = '';

    skills.forEach(([skill, type]) => {
        const pill = document.createElement('div');
        pill.className = `skill-filter-pill${preferredSkillsSet.has(skill) ? ' preferred' : type === 'exclude' ? ' exclude' : ''}`;
        pill.innerHTML = `${skill} <span class="remove-pill">×</span>`;
        pill.querySelector('.remove-pill').addEventListener('click', () => {
            removeSkillFilter(skill);
        });
        pillsContainer.appendChild(pill);
    });
}

function removeSkillFilter(skill) {
    delete skillsFilterState[skill];
    updateSkillsFilterRow();
    navigateWithSkillFilter();
}

function navigateWithSkillFilter(preferred = false) {
    const url = new URL(window.location.href);
    url.searchParams.delete('skills');
    Object.entries(skillsFilterState).forEach(([skill, type]) => {
        const value = type === 'exclude' ? `-${skill}` : skill;
        url.searchParams.append('skills', value);
    });
    url.searchParams.set('page', '0');

    const values = Object.entries(skillsFilterState)
        .map(([skill, type]) => type === 'exclude' ? `-${skill}` : skill)
        .sort().join(',');
    navigator.sendBeacon(
        '/api/properties/filter-state/skills',
        new Blob([JSON.stringify({value: values, preferred: preferred})], {type: 'application/json'})
    );

    window.location.href = url.toString();
}

function showSkillModal(skill) {
    showCellModal('skill', skill, () => {
        skillsFilterState[skill] = 'exclude';
        updateSkillsFilterRow();
        navigateWithSkillFilter(true);
    }, () => {
        skillsFilterState[skill] = 'exclude';
        updateSkillsFilterRow();
        navigateWithSkillFilter(false);
    });
}

function showCellModal(type, value, onInclude, onExclude) {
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

    const backdrop = document.getElementById('skillModalBackdrop');
    const newBackdrop = backdrop.cloneNode(true);
    backdrop.replaceWith(newBackdrop);
    newBackdrop.addEventListener('click', closeSkillModal);
}

function closeSkillModal() {
    document.getElementById('skillModalBackdrop').style.display = 'none';
    document.getElementById('skillModalDialog').style.display = 'none';
}

// Companies filter (blacklist)
let companiesFilterState = new Set();

export function initCompaniesFilter() {
    companiesFilterState = new Set();
    const urlCompanies = new URLSearchParams(window.location.search).getAll('companies');
    const fromHidden = urlCompanies.length === 0;
    const sources = fromHidden
        ? Array.from(document.querySelectorAll('#keywordForm input[name="companies"]')).map(el => el.value).filter(Boolean)
        : urlCompanies;
    sources.forEach(c => { if (c) companiesFilterState.add(c); });
    if (fromHidden && sources.length > 0) {
        const url = new URL(window.location.href);
        sources.forEach(v => url.searchParams.append('companies', v));
        history.replaceState(null, '', url.toString());
    }
    updateCompaniesFilterRow();

    document.addEventListener('click', (e) => {
        const td = e.target.closest('.clickable-company');
        if (!td) return;
        const company = td.dataset.company;
        if (!company || !company.trim()) return;
        showCellModal('company', company, () => {
            companiesFilterState.add(company);
            updateCompaniesFilterRow();
            navigateWithCompaniesFilter(true);
        }, () => {
            companiesFilterState.add(company);
            updateCompaniesFilterRow();
            navigateWithCompaniesFilter(false);
        });
    });

    document.getElementById('clearCompaniesFilterBtn')?.addEventListener('click', async () => {
        companiesFilterState.clear();
        updateCompaniesFilterRow();
        const url = new URL(window.location.href);
        url.searchParams.delete('companies');
        url.searchParams.set('page', '0');
        await clearFilterState('companies');
        window.location.href = url.toString();
    });
}

function updateCompaniesFilterRow() {
    const row = document.getElementById('companiesFilterRow');
    const pillsContainer = document.getElementById('companiesFilterPills');
    if (companiesFilterState.size === 0) { row.style.display = 'none'; return; }
    row.style.display = 'block';
    pillsContainer.innerHTML = '';
    Array.from(companiesFilterState).sort().forEach(company => {
        const pill = document.createElement('div');
        pill.className = `skill-filter-pill${preferredCompaniesSet.has(company) ? ' preferred' : ' exclude'}`;
        const span = document.createElement('span');
        span.textContent = company;
        const removeSpan = document.createElement('span');
        removeSpan.className = 'remove-pill';
        removeSpan.textContent = '×';
        removeSpan.addEventListener('click', () => removeCompanyFilter(company));
        pill.appendChild(span);
        pill.appendChild(document.createTextNode(' '));
        pill.appendChild(removeSpan);
        pillsContainer.appendChild(pill);
    });
}

function removeCompanyFilter(company) {
    companiesFilterState.delete(company);
    updateCompaniesFilterRow();
    navigateWithCompaniesFilter();
}

function navigateWithCompaniesFilter(preferred = false) {
    const url = new URL(window.location.href);
    url.searchParams.delete('companies');
    Array.from(companiesFilterState).forEach(c => url.searchParams.append('companies', c));
    url.searchParams.set('page', '0');
    const values = Array.from(companiesFilterState).sort().join(',');
    navigator.sendBeacon('/api/properties/filter-state/companies',
        new Blob([JSON.stringify({value: values, preferred: preferred})], {type: 'application/json'}));
    window.location.href = url.toString();
}

// Locations filter (blacklist)
let locationsFilterState = new Set();

export function initLocationsFilter() {
    locationsFilterState = new Set();
    const urlLocations = new URLSearchParams(window.location.search).getAll('locations');
    const fromHidden = urlLocations.length === 0;
    const sources = fromHidden
        ? Array.from(document.querySelectorAll('#keywordForm input[name="locations"]')).map(el => el.value).filter(Boolean)
        : urlLocations;
    sources.forEach(l => { if (l) locationsFilterState.add(l); });
    if (fromHidden && sources.length > 0) {
        const url = new URL(window.location.href);
        sources.forEach(v => url.searchParams.append('locations', v));
        history.replaceState(null, '', url.toString());
    }
    updateLocationsFilterRow();

    document.addEventListener('click', (e) => {
        const td = e.target.closest('.clickable-location');
        if (!td) return;
        const location = td.dataset.location;
        if (!location || !location.trim()) return;
        showCellModal('location', location, () => {
            locationsFilterState.add(location);
            updateLocationsFilterRow();
            navigateWithLocationsFilter(true);
        }, () => {
            locationsFilterState.add(location);
            updateLocationsFilterRow();
            navigateWithLocationsFilter(false);
        });
    });

    document.getElementById('clearLocationsFilterBtn')?.addEventListener('click', async () => {
        locationsFilterState.clear();
        updateLocationsFilterRow();
        const url = new URL(window.location.href);
        url.searchParams.delete('locations');
        url.searchParams.set('page', '0');
        await clearFilterState('locations');
        window.location.href = url.toString();
    });
}

function updateLocationsFilterRow() {
    const row = document.getElementById('locationsFilterRow');
    const pillsContainer = document.getElementById('locationsFilterPills');
    if (locationsFilterState.size === 0) { row.style.display = 'none'; return; }
    row.style.display = 'block';
    pillsContainer.innerHTML = '';
    Array.from(locationsFilterState).sort().forEach(location => {
        const pill = document.createElement('div');
        pill.className = `skill-filter-pill${preferredLocationsSet.has(location) ? ' preferred' : ' exclude'}`;
        const span = document.createElement('span');
        span.textContent = location;
        const removeSpan = document.createElement('span');
        removeSpan.className = 'remove-pill';
        removeSpan.textContent = '×';
        removeSpan.addEventListener('click', () => removeLocationFilter(location));
        pill.appendChild(span);
        pill.appendChild(document.createTextNode(' '));
        pill.appendChild(removeSpan);
        pillsContainer.appendChild(pill);
    });
}

function removeLocationFilter(location) {
    locationsFilterState.delete(location);
    updateLocationsFilterRow();
    navigateWithLocationsFilter();
}

function navigateWithLocationsFilter(preferred = false) {
    const url = new URL(window.location.href);
    url.searchParams.delete('locations');
    Array.from(locationsFilterState).forEach(l => url.searchParams.append('locations', l));
    url.searchParams.set('page', '0');
    const values = Array.from(locationsFilterState).sort().join(',');
    navigator.sendBeacon('/api/properties/filter-state/locations',
        new Blob([JSON.stringify({value: values, preferred: preferred})], {type: 'application/json'}));
    window.location.href = url.toString();
}

// Titles filter
let titlesFilterState = {};

export function initTitlesFilter() {
    const urlTitles = new URLSearchParams(window.location.search).getAll('titles');
    const fromHidden = urlTitles.length === 0;
    const sources = fromHidden
        ? Array.from(document.querySelectorAll('#keywordForm input[name="titles"]')).map(el => el.value).filter(Boolean)
        : urlTitles;
    sources.forEach(t => {
        if (t.startsWith('-')) {
            titlesFilterState[t.substring(1)] = 'exclude';
        } else if (t) {
            titlesFilterState[t] = 'include';
        }
    });
    if (fromHidden && sources.length > 0) {
        const url = new URL(window.location.href);
        sources.forEach(v => url.searchParams.append('titles', v));
        history.replaceState(null, '', url.toString());
    }
    updateTitlesFilterRow();

    document.addEventListener('click', (e) => {
        const btn = e.target.closest('.title-filter-btn');
        if (!btn) return;
        const title = btn.dataset.title;
        if (!title) return;
        titlesFilterState[title] = 'exclude';
        updateTitlesFilterRow();
        navigateWithTitleFilter(btn.classList.contains('title-include-btn'));
    });

    document.getElementById('clearTitlesFilterBtn')?.addEventListener('click', async () => {
        titlesFilterState = {};
        updateTitlesFilterRow();
        const url = new URL(window.location.href);
        url.searchParams.delete('titles');
        url.searchParams.set('page', '0');
        await clearFilterState('titles');
        window.location.href = url.toString();
    });
}

function updateTitlesFilterRow() {
    const row = document.getElementById('titlesFilterRow');
    const pillsContainer = document.getElementById('titlesFilterPills');
    const entries = Object.entries(titlesFilterState);
    if (entries.length === 0) {
        row.style.display = 'none';
        return;
    }
    row.style.display = 'block';
    pillsContainer.innerHTML = '';
    entries.forEach(([title, type]) => {
        const pill = document.createElement('div');
        pill.className = `skill-filter-pill${preferredTitlesSet.has(title) ? ' preferred' : type === 'exclude' ? ' exclude' : ''}`;
        const titleSpan = document.createElement('span');
        titleSpan.textContent = title;
        const removeSpan = document.createElement('span');
        removeSpan.className = 'remove-pill';
        removeSpan.textContent = '×';
        removeSpan.addEventListener('click', () => removeTitleFilter(title));
        pill.appendChild(titleSpan);
        pill.appendChild(document.createTextNode(' '));
        pill.appendChild(removeSpan);
        pillsContainer.appendChild(pill);
    });
}

function removeTitleFilter(title) {
    delete titlesFilterState[title];
    updateTitlesFilterRow();
    navigateWithTitleFilter();
}

function navigateWithTitleFilter(preferred = false) {
    const url = new URL(window.location.href);
    url.searchParams.delete('titles');
    Object.entries(titlesFilterState).forEach(([title, type]) => {
        url.searchParams.append('titles', type === 'exclude' ? '-' + title : title);
    });
    url.searchParams.set('page', '0');

    const values = Object.entries(titlesFilterState)
        .map(([title, type]) => type === 'exclude' ? '-' + title : title)
        .sort().join(',');
    navigator.sendBeacon(
        '/api/properties/filter-state/titles',
        new Blob([JSON.stringify({value: values, preferred: preferred})], {type: 'application/json'})
    );

    window.location.href = url.toString();
}

// Column filter dropdowns
export function initColumnFilters() {
    document.querySelectorAll('th .col-filter-btn[data-bs-toggle="dropdown"]').forEach(btn => {
        new bootstrap.Dropdown(btn, {
            boundary: 'viewport',
            popperConfig: (cfg) => ({...cfg, strategy: 'fixed'})
        });
    });

    const filterPersistTimers = {};
    function currentFilterValue(param) {
        const values = new URLSearchParams(window.location.search).getAll(param);
        return values.slice().sort().join(',');
    }

    document.querySelectorAll('th .dropdown').forEach(dd => {
        const itemsEl = dd.querySelector('[data-param]');
        if (!itemsEl) return;
        const param = itemsEl.dataset.param;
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
                persistFilterState(param, currentFilterValue(param));
            }, 2000);
        });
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
            const checked = Array.from(container.querySelectorAll('.col-filter-cb:checked'))
                                 .map(el => el.value);
            navigateWithFilterChange(param, checked);
        });
    });

    document.querySelectorAll('.col-filter-clear').forEach(btn => {
        btn.addEventListener('click', e => {
            const menu = btn.closest('.dropdown-menu');
            const itemsEl = menu.querySelector('[data-param]');
            if (!itemsEl) return;
            navigateWithParam(itemsEl.dataset.param, []);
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
        const skills = itemsEl.querySelectorAll('.col-filter-skill');
        return {
            param: itemsEl.dataset.param,
            entries: Array.from(skills).map(b => ({
                value: b.dataset.value,
                visible: b.style.display !== 'none',
                selected: b.classList.contains('active')
            }))
        };
    }

    document.querySelectorAll('.col-filter-actions').forEach(actions => {
        const clearBtn = actions.querySelector('.col-filter-clear');
        if (!clearBtn) return;

        const selAllBtn = document.createElement('button');
        selAllBtn.type = 'button';
        selAllBtn.className = 'btn btn-sm btn-outline-secondary me-1';
        selAllBtn.textContent = 'sel all';
        selAllBtn.addEventListener('click', () => {
            const data = collectFilterEntries(actions.closest('.dropdown-menu'));
            if (!data) return;
            const next = data.entries
                .filter(e => e.visible || e.selected)
                .map(e => e.value);
            navigateWithFilterChange(data.param, next);
        });

        const invBtn = document.createElement('button');
        invBtn.type = 'button';
        invBtn.className = 'btn btn-sm btn-outline-secondary me-1';
        invBtn.textContent = 'inv sel';
        invBtn.addEventListener('click', () => {
            const data = collectFilterEntries(actions.closest('.dropdown-menu'));
            if (!data) return;
            const next = data.entries
                .filter(e => e.visible ? !e.selected : e.selected)
                .map(e => e.value);
            navigateWithFilterChange(data.param, next);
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
            menu.querySelectorAll('.col-filter-skill').forEach(btn => {
                btn.style.display = btn.dataset.value.toLowerCase().includes(q) ? '' : 'none';
            });
        });
        input.addEventListener('click', e => e.stopPropagation());
        input.addEventListener('keydown', e => e.stopPropagation());
    });
}
