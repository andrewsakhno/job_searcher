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

const LINK_STATUS_ICONS = {
    GONE:          {icon: 'bi-x-octagon-fill',  cls: 'text-danger',  label: 'Ссылка не работает — вакансия удалена'},
    CLOSED:        {icon: 'bi-door-closed-fill', cls: 'text-warning', label: 'Вакансия закрыта'},
    NOT_ACCEPTING: {icon: 'bi-slash-circle',     cls: 'text-warning', label: 'Больше не принимает отклики'}
};

function renderLinkStatusIcon(job) {
    const status = LINK_STATUS_ICONS[job.linkStatus];
    if (!status) return '';
    return ` <i class="bi ${status.icon} link-status-icon ${status.cls}" title="${escapeAttr(status.label)}"></i>`;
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
        if (job.cvMatchFromCache) {
            cls += ' from-cache';
            inner += ' <i class="bi bi-arrow-repeat cv-match-cache-icon"></i>';
            title = 'Оценка взята из похожей ранее оценённой вакансии (semantic cache), не свежий вызов LLM';
        }
    }
    return `<button type="button" class="cv-match-btn${cls}" data-id="${escapeAttr(job.jobId)}" title="${escapeAttr(title)}">${inner}</button>`;
}

// Fixed bands (not user-configurable, unlike CV-match's LLM-scored thresholds) — this is a coarse,
// free vector-similarity signal, not worth its own threshold-tuning surface.
export function vectorMatchScoreClass(score) {
    return score >= 70 ? 'score-green' : (score >= 40 ? 'score-yellow' : 'score-red');
}

function renderVectorMatchButton(job) {
    const score = job.cvMatchVectorScore;
    let cls = '';
    let inner = '<i class="bi bi-diagram-3"></i>';
    let title = 'Vector match (free, no LLM) — skills only';
    if (score !== null && score !== undefined) {
        cls = ' ' + vectorMatchScoreClass(score);
        inner = `<span>${score}%</span>`;
    }
    return `<button type="button" class="vector-match-btn${cls}" data-id="${escapeAttr(job.jobId)}" title="${escapeAttr(title)}">${inner}</button>`;
}

// Fixed bands (not user-configurable, unlike CV-match's thresholds) — deviation score is a
// secondary/advisory signal, not worth another settings surface.
export function deviationScoreClass(score) {
    const abs = Math.abs(score);
    return abs > 50 ? 'score-red' : (abs > 20 ? 'score-yellow' : 'score-green');
}

function renderDeviationButton(job, appliedCompanies, deviationQueuedJobIds) {
    const alreadyAppliedCompany = !job.appliedAt && job.company
        && (appliedCompanies?.has(job.company.toLowerCase()) ?? false);
    if (!alreadyAppliedCompany) return '';

    const queued = deviationQueuedJobIds?.has(job.jobId) ?? false;
    const score = job.deviationScore;
    let cls = '';
    let inner = '<i class="bi bi-arrow-left-right"></i>';
    let title = 'Сравнить с вакансией, на которую вы уже откликались в этой компании';
    if (queued) {
        cls = ' waiting';
        inner = '<i class="bi bi-hourglass-split"></i>';
        title = 'Сравнение с прошлой вакансией...';
    } else if (score !== null && score !== undefined) {
        cls = ' ' + deviationScoreClass(score);
        inner = `<span>${score > 0 ? '+' : ''}${score}%</span>`;
        title = 'vs: ' + (job.deviationComparedTitle || '');
    }
    return `<button type="button" class="btn btn-sm deviation-btn${cls}" data-id="${escapeAttr(job.jobId)}" title="${escapeAttr(title)}">${inner}</button>`;
}

function renderCvGenButton(job, generatedCvJobIds, errorCvJobIds, atsWarningCvJobIds, needsInputCvJobIds) {
    // A pending clarification from the LLM (NEEDS_INPUT) is the most actionable state — checked
    // FIRST, ahead of generated/error, so a "needs your input" button is never masked by a stale
    // look (in practice content_json is null while pending, so `generated` is already false).
    const needsInput = needsInputCvJobIds?.has(job.jobId) ?? false;
    const generated = !needsInput && (generatedCvJobIds?.has(job.jobId) ?? false);
    const errored = !needsInput && !generated && (errorCvJobIds?.has(job.jobId) ?? false);
    // A generated CV whose rendered PDF tripped the passive ATS-readability check: still a real,
    // downloadable CV (distinct from an outright ERROR), just flagged. Amber vs. the danger-red error.
    const atsWarn = generated && (atsWarningCvJobIds?.has(job.jobId) ?? false);
    // needsInput reuses the amber btn-warning background (per requirement: "a response awaits your
    // attention"), but a distinct chat-question icon keeps it visually apart from the amber ats-warning.
    const cls = needsInput ? 'btn-warning' : (generated ? (atsWarn ? 'btn-warning' : 'btn-primary') : (errored ? 'btn-danger' : 'btn-outline-secondary'));
    const title = needsInput
        ? 'CV generation needs your input — click to answer'
        : (generated
            ? (atsWarn ? 'Generated CV — ATS readability warning, click for details' : 'View generated CV')
            : (errored ? 'CV generation failed — click for details' : 'Generate tailored CV'));
    const icon = needsInput ? 'bi-chat-left-question-fill' : (errored ? 'bi-exclamation-triangle-fill' : 'bi-file-earmark-person');
    return `<button class="btn btn-sm ${cls} me-1 cv-gen-btn" data-id="${escapeAttr(job.jobId)}"`
        + ` data-generated="${generated}" data-error="${errored}" data-ats-warning="${atsWarn}" data-needs-input="${needsInput}" title="${title}"><i class="bi ${icon}"></i></button>`;
}

// Per-row cover-letter button — structural twin of renderCvGenButton (same generated/error/
// ats-warning states, distinct icon/class prefix so the two buttons are independent).
function renderCoverLetterButton(job, coverLetterJobIds, errorCoverLetterJobIds, atsWarningCoverLetterJobIds) {
    const generated = coverLetterJobIds?.has(job.jobId) ?? false;
    const errored = !generated && (errorCoverLetterJobIds?.has(job.jobId) ?? false);
    const atsWarn = generated && (atsWarningCoverLetterJobIds?.has(job.jobId) ?? false);
    const cls = generated ? (atsWarn ? 'btn-warning' : 'btn-info') : (errored ? 'btn-danger' : 'btn-outline-secondary');
    const title = generated
        ? (atsWarn ? 'Generated cover letter — readability warning, click for details' : 'View generated cover letter')
        : (errored ? 'Cover letter generation failed — click for details' : 'Generate cover letter');
    const icon = errored ? 'bi-exclamation-triangle-fill' : 'bi-envelope-paper';
    return `<button class="btn btn-sm ${cls} me-1 cover-letter-btn" data-id="${escapeAttr(job.jobId)}"`
        + ` data-generated="${generated}" data-error="${errored}" data-ats-warning="${atsWarn}" title="${title}"><i class="bi ${icon}"></i></button>`;
}

export function renderJobRow(job, preferredHighlightSet = null, preferredNames = null, columnVisibility = null, preferredTitleJobIds = null, excludedTitleJobIds = null, refreshableSources = null, cvMatchQueuedJobIds = null, cvMatchQueueTooltips = null, generatedCvJobIds = null, errorCvJobIds = null, atsWarningCvJobIds = null, needsInputCvJobIds = null, coverLetterJobIds = null, errorCoverLetterJobIds = null, atsWarningCoverLetterJobIds = null, appliedCompanies = null, deviationQueuedJobIds = null, noFlowJobIds = null, activeFlowJobIds = null, brokenFlowJobIds = null, brokenFlowStepIndexByJobId = null) {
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
    const prefSubSources = preferredNames?.subSources     ?? new Set();
    const alreadyAppliedCompany = !job.appliedAt && job.company
        && (appliedCompanies?.has(job.company.toLowerCase()) ?? false);
    const skillBadges = job.skills
        ? job.skills.split(',').map(s => s.trim()).filter(Boolean).map(s => {
            const sl = s.toLowerCase();
            const isNth = sl.endsWith(':nth');
            const displayName = isNth ? s.slice(0, -4) : s;
            const cls = (prefSkills.has(sl) ? ' preferred-badge' : (excSkills.has(sl) ? ' excluded-skill-badge' : ''))
                + (isLanguageSkill(s) ? ' language-skill' : '')
                + (isNth ? ' nice-to-have-skill' : '');
            return `<span class="badge bg-light text-dark border skill-badge skill-badge-wrap${cls}" data-skill="${escapeAttr(s)}">${escapeHtml(displayName.toUpperCase())}` +
                `<span class="skill-badge-actions">` +
                `<button type="button" class="skill-include-btn mini-filter-btn include" data-skill="${escapeAttr(s)}" title="Include in filter">+</button>` +
                `<button type="button" class="skill-exclude-btn mini-filter-btn exclude" data-skill="${escapeAttr(s)}" title="Exclude from filter">&minus;</button>` +
                `<button type="button" class="skill-notskill-btn mini-filter-btn not-skill" data-skill="${escapeAttr(s)}" title="Mark as not a skill">&oslash;</button>` +
                `</span></span>`;
          })
        : [];
    const roleBadges = job.roles
        ? job.roles.split(',').map(r => r.trim()).filter(Boolean).map(r => {
            const rl = r.toLowerCase();
            const cls = (prefSkills.has(rl) ? ' preferred-badge' : (excSkills.has(rl) ? ' excluded-skill-badge' : '')) + ' role-skill';
            return `<span class="badge bg-light text-dark border skill-badge skill-badge-wrap${cls}" data-skill="${escapeAttr(r)}">${escapeHtml(r.toUpperCase())}` +
                `<span class="skill-badge-actions">` +
                `<button type="button" class="skill-include-btn mini-filter-btn include" data-skill="${escapeAttr(r)}" title="Include in filter">+</button>` +
                `<button type="button" class="skill-exclude-btn mini-filter-btn exclude" data-skill="${escapeAttr(r)}" title="Exclude from filter">&minus;</button>` +
                `<button type="button" class="skill-notskill-btn mini-filter-btn not-skill" data-skill="${escapeAttr(r)}" title="Mark as not a skill">&oslash;</button>` +
                `</span></span>`;
          })
        : [];
    const skillsHtml = (skillBadges.length || roleBadges.length)
        ? skillBadges.join('') + roleBadges.join('')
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
            <span class="skill-filter-pill title-pill title-pill-wrap${preferredTitleJobIds?.has(job.jobId) ? ' preferred' : (excludedTitleJobIds?.has(job.jobId) ? ' exclude' : '')}">
                <a href="${escapeAttr(job.url || '')}" target="_blank" rel="noopener noreferrer" class="text-decoration-none" style="color:inherit">${escapeHtml(job.title || '')}</a>
                <span class="title-pill-actions">
                    <button type="button" class="title-include-btn mini-filter-btn include" data-title="${escapeAttr(job.title || '')}" title="Include in filter">+</button>
                    <button type="button" class="title-exclude-btn mini-filter-btn exclude" data-title="${escapeAttr(job.title || '')}" title="Exclude from filter">&minus;</button>
                </span>
            </span>${job.recommended ? `<button type="button" class="recommended-btn" data-id="${escapeAttr(job.jobId)}" title="Recommended — click to clear"><i class="bi bi-star-fill"></i></button>` : ''}${job.imported ? '<i class="bi bi-box-arrow-in-down imported-icon" title="Imported"></i>' : ''}${renderLinkStatusIcon(job)}
            <div class="mt-1">
                ${renderCvMatchButton(job, cvMatchQueuedJobIds, cvMatchQueueTooltips)}
                ${renderVectorMatchButton(job)}
            </div>
            ${job.salary ? `<div class="mt-1"><span class="badge bg-success salary-badge">${escapeHtml(job.salary)}</span></div>` : ''}
            ${job.duplicateOf ? `<div class="mt-1"><a href="/vacancy?id=${escapeAttr(job.duplicateOf)}" class="badge bg-warning text-dark text-decoration-none">дубликат</a></div>` : ''}
            <div class="d-flex flex-wrap gap-1 mt-1">
                <button class="btn btn-sm btn-outline-success apply-btn" data-id="${escapeAttr(job.jobId)}" ${job.appliedAt || job.dismissed ? 'disabled' : ''}>Apply</button>
                <button class="btn btn-sm btn-outline-danger delete-btn" data-id="${escapeAttr(job.jobId)}" ${job.appliedAt || job.dismissed ? 'disabled' : ''}>Delete</button>
                <button class="btn btn-sm btn-outline-warning mark-btn" data-id="${escapeAttr(job.jobId)}">${job.marked ? 'Unmark' : 'Mark'}</button>
                ${activeFlowJobIds?.has(job.jobId) ? `<span class="badge flow-ready-badge" title="A working recorded apply flow exists for this platform — one-click auto-apply is available.">⚡ Ready</span>` : ''}
                ${brokenFlowJobIds?.has(job.jobId) ? `<span class="badge flow-broken-badge" title="This platform's recorded apply flow broke on a previous replay — needs a quick repair recording.">⚠️ Needs Repair</span>` : ''}
                <button class="btn btn-sm btn-outline-primary flow-btn${activeFlowJobIds?.has(job.jobId) ? ' flow-btn-ready' : ''}${job.flowStatus === 'NEEDS_INPUT' ? ' btn-warning' : (job.flowStatus === 'DONE' ? ' btn-success' : (job.flowStatus === 'ERROR' ? ' btn-danger' : ''))}"
                        data-id="${escapeAttr(job.jobId)}" data-url="${escapeAttr(job.url || '')}"
                        title="Auto-fill this vacancy's application form via the Job Searcher Helper extension">${job.flowStatus == null ? 'Flow' : escapeHtml(job.flowStatus)}</button>
                ${brokenFlowJobIds?.has(job.jobId)
                    ? `<button class="btn btn-sm record-flow-btn record-flow-btn-broken" data-id="${escapeAttr(job.jobId)}" data-url="${escapeAttr(job.url || '')}" data-resume-from-step-index="${escapeAttr(String(brokenFlowStepIndexByJobId?.[job.jobId] ?? ''))}"
                        title="This platform's apply flow broke on a previous replay — click to repair it (resumes recording from the broken step)">🔧 Repair</button>`
                    : `<button class="btn btn-sm btn-outline-secondary record-flow-btn${noFlowJobIds?.has(job.jobId) ? ' record-flow-btn-no-flow' : ''}" data-id="${escapeAttr(job.jobId)}" data-url="${escapeAttr(job.url || '')}"
                        title="${noFlowJobIds?.has(job.jobId) ? 'This platform has no working apply flow (auto-apply gave up) — record it manually' : "Record this platform's ATS apply flow by filling out the real form yourself — replayed automatically on every other vacancy on the same platform"}">🔴 Record</button>`}
            </div>
            <div class="d-flex flex-wrap gap-1 mt-1">
                ${renderCvGenButton(job, generatedCvJobIds, errorCvJobIds, atsWarningCvJobIds, needsInputCvJobIds)}
                ${renderCoverLetterButton(job, coverLetterJobIds, errorCoverLetterJobIds, atsWarningCoverLetterJobIds)}
                ${refreshableSources?.has(job.source) ? `<button class="btn btn-sm btn-outline-secondary refresh-btn" data-id="${escapeAttr(job.jobId)}" data-url="${escapeAttr(job.url || '')}" title="Refresh vacancy data"><i class="bi bi-arrow-clockwise"></i></button>` : ''}
            </div>
            ${job.appliedAtLabel ? `<div class="text-muted small mt-1">${escapeHtml(job.appliedAtLabel)}</div>` : ''}
        </td>
        <td>
            <span class="company-badge company-badge-wrap${prefCompanies.has((job.company || '').toLowerCase()) ? ' preferred-badge' : ''}${alreadyAppliedCompany ? ' applied-company-badge' : ''}"${alreadyAppliedCompany ? ' title="Вы уже откликались на вакансию этой компании"' : ''}>
                <span>${escapeHtml(job.company || '')}</span>
                <span class="company-pill-actions">
                    <button type="button" class="company-include-btn mini-filter-btn include" data-company="${escapeAttr(job.company || '')}" title="Include in filter">+</button>
                    <button type="button" class="company-exclude-btn mini-filter-btn exclude" data-company="${escapeAttr(job.company || '')}" title="Exclude from filter">&minus;</button>
                </span>
            </span>
            ${renderDeviationButton(job, appliedCompanies, deviationQueuedJobIds)}
        </td>
        <td>${(job.locations || []).map(token => {
            const tokenLower = token.toLowerCase();
            const cls = prefLocations.has(tokenLower) ? ' preferred-badge'
                      : (excLocations.has(tokenLower) ? ' excluded-location-badge' : '');
            return `<span class="location-badge location-pill-wrap${cls}"><span>${escapeHtml(token)}</span>` +
                `<span class="location-pill-actions">` +
                `<button type="button" class="location-include-btn mini-filter-btn include" data-location="${escapeAttr(token)}" title="Include in filter">+</button>` +
                `<button type="button" class="location-exclude-btn mini-filter-btn exclude" data-location="${escapeAttr(token)}" title="Exclude from filter">&minus;</button>` +
                `</span></span>`;
        }).join('')}</td>
        <td>
            <span class="badge bg-secondary">${escapeHtml(job.source || '')}</span>
            ${job.subSource ? `<div class="mt-1"><button type="button" class="btn btn-sm btn-outline-secondary subsource-filter-btn${prefSubSources.has(job.subSource.toLowerCase()) ? ' preferred-badge' : ''}" data-subsource="${escapeAttr(job.subSource)}" title="Add to sub-source filter">${escapeHtml(job.subSource)}</button></div>` : ''}
            ${job.postedAtLabel ? `<div class="text-muted small mt-1">${escapeHtml(job.postedAtLabel)}</div>` : ''}
        </td>
        <td class="skills-cell">${skillsHtml}</td>
        ${recruiterCell}
        <td class="${discoveredCellClass}">
            <strong>${formatDiscoveredTime(job.discoveredEpochMs)}</strong>
        </td>
    `;
    return tr;
}

// Infinite-scroll trigger check: true once a scrollable container has been scrolled past
// `ratio` of its scrollable height (default 80%, per the lazy-loading UX for /vacancies).
export function isScrolledPast(container, ratio = 0.8) {
    if (!container) return false;
    const {scrollTop, scrollHeight, clientHeight} = container;
    if (scrollHeight <= clientHeight) return false;
    return (scrollTop + clientHeight) / scrollHeight >= ratio;
}
