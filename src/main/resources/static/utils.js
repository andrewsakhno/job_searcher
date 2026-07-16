// Utility functions

export function escapeHtml(text) {
    const map = {'&': '&amp;', '<': '&lt;', '>': '&gt;'};
    return String(text).replace(/[&<>]/g, m => map[m]);
}

export function escapeAttr(text) {
    const map = {'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#039;'};
    return String(text).replace(/[&<>"']/g, m => map[m]);
}

export function formatDiscoveredTime(discoveredEpochMs) {
    if (!discoveredEpochMs) return '—';
    const date = new Date(discoveredEpochMs);
    const now = new Date();
    const days = Math.floor((now - date) / (1000 * 60 * 60 * 24));
    const minutes = Math.floor((now - date) / (1000 * 60));

    if (days > 0) {
        return days === 1 ? '1 day ago' : days + ' days ago';
    }
    if (minutes >= 0 && minutes <= 30) return 'today just now';
    if (minutes < 60) return 'today ' + minutes + 'm ago';
    const hours = Math.floor(minutes / 60);
    const mins = minutes % 60;
    return mins === 0 ? 'today ' + hours + 'h ago' : 'today ' + hours + 'h ' + mins + 'm ago';
}

function isLanguageSkill(skill) {
    return /:[abc][12]$/i.test(skill) || /:native$/i.test(skill);
}

export function getAgeDaysClass(discoveredEpochMs) {
    if (!discoveredEpochMs) return '';
    const ageDays = Math.floor((Date.now() - discoveredEpochMs) / (1000 * 60 * 60 * 24));
    return ageDays <= 0 ? 'age-today' : (ageDays === 1 ? 'age-1' : (ageDays === 2 ? 'age-2' : (ageDays === 3 ? 'age-3' : 'age-4plus')));
}

export function getCvMatchThresholds() {
    return window._cvMatchThresholds || {green: 80, yellowLow: 40, yellowHigh: 60};
}

export function cvMatchScoreClass(score) {
    const t = getCvMatchThresholds();
    return score > t.green ? 'score-green' : (score > t.yellowLow && score < t.yellowHigh ? 'score-yellow' : 'score-red');
}

function renderCvMatchButton(job, cvMatchQueuedJobIds, cvMatchQueueTooltips) {
    const queued = cvMatchQueuedJobIds?.has(job.jobId) ?? false;
    const score = job.cvMatchScore;
    let cls = '';
    let inner = '<i class="bi bi-percent"></i>';
    let title = 'CV match score';
    if (queued) {
        cls = ' waiting';
        inner = '<i class="bi bi-hourglass-split"></i>';
        title = (cvMatchQueueTooltips && cvMatchQueueTooltips[job.jobId]) || title;
    } else if (score !== null && score !== undefined) {
        cls = ' ' + cvMatchScoreClass(score);
        inner = `<span>${score}%</span>`;
    }
    return `<button type="button" class="cv-match-btn${cls}" data-id="${escapeAttr(job.jobId)}" title="${escapeAttr(title)}">${inner}</button>`;
}

function renderCvGenButton(job, generatedCvJobIds, errorCvJobIds) {
    const generated = generatedCvJobIds?.has(job.jobId) ?? false;
    const errored = !generated && (errorCvJobIds?.has(job.jobId) ?? false);
    const cls = generated ? 'btn-primary' : (errored ? 'btn-danger' : 'btn-outline-secondary');
    const title = generated ? 'View generated CV' : (errored ? 'CV generation failed — click for details' : 'Generate tailored CV');
    const icon = errored ? 'bi-exclamation-triangle-fill' : 'bi-file-earmark-person';
    return `<button class="btn btn-sm ${cls} me-1 cv-gen-btn" data-id="${escapeAttr(job.jobId)}"`
        + ` data-generated="${generated}" data-error="${errored}" title="${title}"><i class="bi ${icon}"></i></button>`;
}

export function renderJobRow(job, preferredHighlightSet = null, preferredNames = null, columnVisibility = null, preferredTitleJobIds = null, excludedTitleJobIds = null, refreshableSources = null, cvMatchQueuedJobIds = null, cvMatchQueueTooltips = null, generatedCvJobIds = null, errorCvJobIds = null) {
    const tr = document.createElement('tr');
    tr.id = 'row-' + job.jobId;
    tr.dataset.url = job.url || '';
    if (job.marked) tr.classList.add('row-marked');
    else if (job.appliedAt) tr.classList.add('row-applied');
    else if (job.dismissed) tr.classList.add('row-dismissed');

    const ageClass = getAgeDaysClass(job.discoveredEpochMs);
    const discoveredCellClass = 'text-muted small sticky-r sticky-r-discovered'
        + (preferredHighlightSet?.has(job.jobId) ? ' discovered-preferred-highlight' : '');
    const prefCompanies = preferredNames?.companies ?? new Set();
    const prefLocations = preferredNames?.locations ?? new Set();
    const excLocations  = preferredNames?.excludedLocations ?? new Set();
    const prefSkills    = preferredNames?.skills         ?? new Set();
    const excSkills     = preferredNames?.excludedSkills ?? new Set();
    const skillsHtml = job.skills
        ? job.skills.split(',').map(s => s.trim()).filter(Boolean).map(s => {
            const sl = s.toLowerCase();
            const isNth = sl.endsWith(':nth');
            const isRole = sl.endsWith(':role');
            const displayName = isNth ? s.slice(0, -4) : (isRole ? s.slice(0, -5) : s);
            const cls = (prefSkills.has(sl) ? ' preferred-badge' : (excSkills.has(sl) ? ' excluded-skill-badge' : ''))
                + (isLanguageSkill(s) ? ' language-skill' : '')
                + (isNth ? ' nice-to-have-skill' : '')
                + (isRole ? ' role-skill' : '');
            return `<span class="badge bg-light text-dark border skill-badge clickable-skill${cls}" data-skill="${escapeAttr(s)}" style="cursor:pointer">${escapeHtml(displayName.toUpperCase())}</span>`;
          }).join('')
        : '<span class="text-muted small">—</span>';

    const recruiterCell = (columnVisibility?.Recruiter ?? false) ? `
        <td>
            <input type="text" class="form-control form-control-sm recruiter-input"
                value="${escapeAttr(job.recruiter || '')}"
                data-id="${escapeAttr(job.jobId)}"
                placeholder="Agency / recruiter..."
                style="min-width:130px">
        </td>` : '';

    tr.innerHTML = `
        <td class="text-muted small${ageClass ? ' ' + ageClass : ''}">${job.id != null ? job.id : ''}</td>
        <td>
            <a href="${escapeAttr(job.url || '')}" target="_blank" rel="noopener noreferrer" class="skill-filter-pill title-pill text-decoration-none${preferredTitleJobIds?.has(job.jobId) ? ' preferred' : (excludedTitleJobIds?.has(job.jobId) ? ' exclude' : '')}">${escapeHtml(job.title || '')}</a>
            <div class="mt-1">
                <button type="button" class="title-filter-btn" data-title="${escapeAttr(job.title || '')}" title="Add to filter">&#9660;</button>
                ${renderCvMatchButton(job, cvMatchQueuedJobIds, cvMatchQueueTooltips)}
            </div>
        </td>
        <td class="clickable-company" data-company="${escapeAttr(job.company || '')}">
            <span class="company-badge${prefCompanies.has(job.company || '') ? ' preferred-badge' : ''}">${escapeHtml(job.company || '')}</span>
        </td>
        <td>${(job.locations || []).map(token => {
            const cls = prefLocations.has(token) ? ' preferred-badge'
                      : (excLocations.has(token) ? ' excluded-location-badge' : '');
            return `<span class="location-badge clickable-location${cls}" data-location="${escapeAttr(token)}">${escapeHtml(token)}</span>`;
        }).join('')}</td>
        <td>
            ${job.salary ? `<span class="badge bg-success salary-badge">${escapeHtml(job.salary)}</span>` : '<span class="text-muted small">—</span>'}
        </td>
        <td>
            <span class="badge bg-secondary">${escapeHtml(job.source || '')}</span>
            ${job.postedAtLabel ? `<div class="text-muted small mt-1">${escapeHtml(job.postedAtLabel)}</div>` : ''}
        </td>
        <td class="skills-cell">${skillsHtml}</td>
        <td>${job.duplicateOf ? `<a href="/vacancy?id=${escapeAttr(job.duplicateOf)}" class="badge bg-warning text-dark text-decoration-none">дубликат</a>` : ''}</td>
        ${recruiterCell}
        <td class="${discoveredCellClass}">
            <strong>${formatDiscoveredTime(job.discoveredEpochMs)}</strong>
        </td>
        <td class="text-nowrap text-center sticky-r sticky-r-actions">
            <button class="btn btn-sm btn-outline-success me-1 apply-btn" data-id="${escapeAttr(job.jobId)}" ${job.appliedAt || job.dismissed ? 'disabled' : ''}>Apply</button>
            <button class="btn btn-sm btn-outline-danger me-1 delete-btn" data-id="${escapeAttr(job.jobId)}" ${job.appliedAt || job.dismissed ? 'disabled' : ''}>Delete</button>
            <button class="btn btn-sm btn-outline-warning me-1 mark-btn" data-id="${escapeAttr(job.jobId)}">${job.marked ? 'Unmark' : 'Mark'}</button>
            ${renderCvGenButton(job, generatedCvJobIds, errorCvJobIds)}
            ${refreshableSources?.has(job.source) ? `<button class="btn btn-sm btn-outline-secondary refresh-btn" data-id="${escapeAttr(job.jobId)}" data-url="${escapeAttr(job.url || '')}" title="Refresh vacancy data"><i class="bi bi-arrow-clockwise"></i></button>` : ''}
            ${job.appliedAtLabel ? `<div class="text-muted small mt-1">${escapeHtml(job.appliedAtLabel)}</div>` : ''}
        </td>
    `;
    return tr;
}

export function adaptPagination() {
    const nav = document.getElementById('paginationNav');
    if (!nav) return;
    const ul = nav.querySelector('ul');
    if (!ul) return;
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
