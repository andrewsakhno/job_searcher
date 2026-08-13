// Shared "interview me about this skill" modal: project select + free-text answer + Save.
// Three call sites use it: cv-match.js (per-vacancy, jobId-keyed, submitKnowledgeBankInterview,
// skipDescription:true — see that option below), cv-generate-manual.js's unmatched-skill pills and
// profile.js's Skill Gap "Action" column (both no-jobId, source=MANUAL via upsertKnowledgeBankEntry)
// — see ARCHITECTURE.md §6 for the full DRAFT -> AI-assistant-dialogue lifecycle every entry point feeds.
//
// Callers sometimes stack this on top of an already-open modal (e.g. cv-match.js's CV-match modal),
// hence the explicit z-index bump on the dialog and its backdrop — Bootstrap does not raise them for
// a second concurrently-open modal. It's a harmless no-op when there is no modal underneath.

import { escapeHtml, escapeAttr } from './utils.js';
import { getCandidateProjects, suggestKnowledgeBankProject } from './api.js';

const PROJECT_OTHER = '__other__';
// Synthetic catch-all project (not part of the parsed-from-master-CV catalog) for skills that
// apply generally rather than to one specific project/role. Saved verbatim into
// KnowledgeBankEntry.project — no CandidateProject.id, so it's deliberately absent from
// projectIdByLabel and always resolves to a null projectId hint.
const PROJECT_ALL = 'ALL';

// onSave: (project, projectId, description) => Promise<Response>. Response is checked for `.ok`,
// with a JSON {error|message} body surfaced on failure — same convention as every other save flow
// in this app. projectId is a best-effort (CandidateProject.id, may be null) hint; callers that
// don't key by it (upsertKnowledgeBankEntry) simply ignore the argument.
// skipDescription: cv-match.js's "vacancy score" entry point only — drops the free-text answer
// field so confirming an unknown skill there is just project + Save/Cancel. The real content still
// comes later via the AI-assistant follow-up dialogue (see module doc comment), so the DRAFT is
// filed with the skill name standing in for the answer rather than leaving description blank
// (KnowledgeBankController still requires a non-blank description on both write endpoints).
export function openKnowledgeBankInterviewDialog(skill, onSave, { skipDescription = false } = {}) {
    document.getElementById('kbInterviewModal')?.remove();

    const question = `Describe your experience with ${skill}.`;
    const el = document.createElement('div');
    el.className = 'modal fade';
    el.id = 'kbInterviewModal';
    el.setAttribute('tabindex', '-1');
    el.style.zIndex = '1065';
    el.innerHTML = `
        <div class="modal-dialog">
            <div class="modal-content">
                <div class="modal-header">
                    <h5 class="modal-title">${escapeHtml(skill)}</h5>
                    <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                </div>
                <div class="modal-body">
                    ${skipDescription ? '' : `<p class="mb-3">${escapeHtml(question)}</p>`}
                    <div class="mb-3">
                        <label class="form-label small" for="kbInterviewProject">Project</label>
                        <select class="form-select form-select-sm" id="kbInterviewProject">
                            <option value="">Project…</option>
                        </select>
                        <input type="text" class="form-control form-control-sm mt-1 d-none" id="kbInterviewProjectOther"
                               placeholder="Which project / role was this on?">
                    </div>
                    ${skipDescription ? '' : `
                    <div class="mb-2">
                        <label class="form-label small" for="kbInterviewDescription">Your answer</label>
                        <textarea class="form-control form-control-sm" id="kbInterviewDescription" rows="5"
                                  placeholder="How you actually used it there..."></textarea>
                    </div>`}
                    <div id="kbInterviewError"></div>
                </div>
                <div class="modal-footer">
                    <button type="button" class="btn btn-secondary" data-bs-dismiss="modal">Cancel</button>
                    <button type="button" class="btn btn-primary" id="kbInterviewSubmitBtn">Save</button>
                </div>
            </div>
        </div>`;
    document.body.appendChild(el);

    const modal = new bootstrap.Modal(el);
    const projectSelect = el.querySelector('#kbInterviewProject');
    const projectOther = el.querySelector('#kbInterviewProjectOther');
    const descriptionInput = el.querySelector('#kbInterviewDescription');
    const errBox = el.querySelector('#kbInterviewError');
    const submitBtn = el.querySelector('#kbInterviewSubmitBtn');

    // CandidateProject.id per label — see the module doc comment on the onSave projectId argument.
    let projectIdByLabel = new Map();
    function getSelectedProject() {
        return projectSelect.value === PROJECT_OTHER ? projectOther.value.trim() : projectSelect.value.trim();
    }
    function getSelectedProjectId() {
        if (projectSelect.value === PROJECT_OTHER) return null;
        return projectIdByLabel.has(projectSelect.value) ? projectIdByLabel.get(projectSelect.value) : null;
    }
    function setSelectedProject(project, knownProjects) {
        const options = knownProjects || Array.from(projectSelect.options).map(o => o.value);
        if (!project) return;
        if (options.includes(project)) {
            projectSelect.value = project;
            projectOther.classList.add('d-none');
        } else {
            projectSelect.value = PROJECT_OTHER;
            projectOther.value = project;
            projectOther.classList.remove('d-none');
        }
    }
    projectSelect.addEventListener('change', () => {
        const isOther = projectSelect.value === PROJECT_OTHER;
        projectOther.classList.toggle('d-none', !isOther);
        if (isOther) projectOther.focus();
    });

    // Loads the parsed-from-master-CV project catalog.
    async function loadProjectOptions() {
        if (!document.body.contains(el)) return;
        try {
            const data = await getCandidateProjects();
            const projects = data.projects || [];
            projectIdByLabel = new Map(projects.map(p => [p.label, p.id]));
            const labels = [PROJECT_ALL, ...projects.map(p => p.label)];
            const current = getSelectedProject();
            projectSelect.innerHTML = '<option value="">Project…</option>'
                + `<option value="${PROJECT_ALL}">${PROJECT_ALL}</option>`
                + projects.map(p => `<option value="${escapeAttr(p.label)}">${escapeHtml(p.label)}</option>`).join('')
                + `<option value="${PROJECT_OTHER}">Other (type manually)…</option>`;
            if (current) setSelectedProject(current, labels);
        } catch (e) {}
    }
    loadProjectOptions();

    el.addEventListener('shown.bs.modal', () => {
        const backdrops = document.querySelectorAll('.modal-backdrop');
        if (backdrops.length) backdrops[backdrops.length - 1].style.zIndex = '1060';
        projectSelect.focus();
    });
    el.addEventListener('hidden.bs.modal', () => el.remove());
    modal.show();

    // Prefill is best-effort only: a miss (or an outright failure) just leaves the field blank and
    // must never keep the dialog from opening, so this runs after show() and swallows everything.
    suggestKnowledgeBankProject(skill)
        .then(data => {
            if (data && data.project && !getSelectedProject()) setSelectedProject(data.project);
        })
        .catch(() => {});

    submitBtn.addEventListener('click', async () => {
        const project = getSelectedProject();
        const projectId = getSelectedProjectId();
        const description = skipDescription ? skill : descriptionInput.value.trim();
        if (!project || !description) {
            errBox.innerHTML = '<div class="alert alert-danger py-2 small mb-0">'
                + (skipDescription ? 'Выберите проект.' : 'Заполните и проект, и ответ.') + '</div>';
            return;
        }
        errBox.innerHTML = '';
        submitBtn.disabled = true;
        try {
            const resp = await onSave(project, projectId, description);
            if (!resp.ok) {
                const body = await resp.json().catch(() => ({}));
                throw new Error(body.error || body.message || 'Status ' + resp.status);
            }
            modal.hide();
        } catch (e) {
            errBox.innerHTML = `<div class="alert alert-danger py-2 small mb-0">${escapeHtml(e.message)}</div>`;
            submitBtn.disabled = false;
        }
    });
}
