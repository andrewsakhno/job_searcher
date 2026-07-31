// /applications page — the "Проверить почту" (Check email) scan + per-vacancy email history modal.
//
// The scan (POST /api/applications/check-email) now just STARTS a background full-mailbox backfill +
// "Отклики" matching server-side and returns {started} immediately. We then poll its progress
// (GET /api/applications/check-email/status) until running===false, showing live progress in the banner.
// The final status carries queuedIds — the per-email LLM classification jobs the matching spawned; we
// poll each to completion (GET /api/applications/email-classify/poll/{id}) — mirroring cv-generate.js's
// pollCvGenerate idiom — then reload the page so the server-rendered status badges pick up the results.

import { apiFetch } from './api.js';

(function () {
    'use strict';

    function escapeHtml(s) {
        return String(s == null ? '' : s)
            .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;');
    }

    // --- inbox ("Вся почта") tab state ---

    let currentInboxPage = 0;
    let currentInboxRows = [];
    // Generation counter: bumped on every loadInboxPage so a still-running status poll from a
    // previously-rendered page notices token !== inboxPollToken and bails before it can clobber the
    // rows the newer page just rendered (guards against overlapping polls when the user flips pages).
    let inboxPollToken = 0;

    // --- inline result/error banner ---

    function showBanner(kind, message) {
        const el = document.getElementById('checkEmailResult');
        if (!el) return;
        el.className = 'alert py-2 small alert-' + kind;
        el.innerHTML = message;
        el.classList.remove('d-none');
    }

    // --- polling (same shape as api.js pollCvGenerate) ---

    async function pollEmailClassify(id, {intervalMs = 3000, timeoutMs = 15 * 60 * 1000} = {}) {
        const start = Date.now();
        while (Date.now() - start < timeoutMs) {
            const resp = await apiFetch('/api/applications/email-classify/poll/' + encodeURIComponent(id));
            const data = await resp.json().catch(() => ({}));
            if (data.status && data.status !== 'PENDING') return data;
            await new Promise(r => setTimeout(r, intervalMs));
        }
        return {status: 'FAILED', error: 'Timed out waiting for email classification'};
    }

    // Polls one inbox row until its content has been fetched (or failed) — same idiom as pollEmailClassify,
    // used by openInboxPreview after it queues a lazy body fetch for a PENDING row.
    async function pollInboxContent(id, {intervalMs = 1500, timeoutMs = 60 * 1000} = {}) {
        const start = Date.now();
        while (Date.now() - start < timeoutMs) {
            const resp = await apiFetch('/api/applications/inbox/' + encodeURIComponent(id));
            if (resp.ok) {
                const row = await resp.json();
                if (row.contentStatus !== 'PENDING') return row;
            }
            await new Promise(r => setTimeout(r, intervalMs));
        }
        return null;
    }

    // --- check-email flow ---

    // Polls the background full-mailbox backfill's status until running===false (or the timeout), calling
    // onProgress with each snapshot so the banner can show live progress. Returns the final status.
    async function pollCheckEmailStatus(onProgress, {intervalMs = 2500, timeoutMs = 60 * 60 * 1000} = {}) {
        const start = Date.now();
        let last = {running: false, queuedIds: []};
        while (Date.now() - start < timeoutMs) {
            const resp = await apiFetch('/api/applications/check-email/status');
            const data = await resp.json().catch(() => ({}));
            last = data;
            if (onProgress) onProgress(data);
            if (data.running === false) return data;
            await new Promise(r => setTimeout(r, intervalMs));
        }
        return last;
    }

    async function checkEmail() {
        const btn = document.getElementById('checkEmailBtn');
        const spinner = document.getElementById('checkEmailSpinner');
        btn.disabled = true;
        spinner.classList.remove('d-none');
        try {
            const resp = await apiFetch('/api/applications/check-email', {method: 'POST'});
            const data = await resp.json().catch(() => ({}));
            if (!resp.ok) {
                // Gmail not connected (409) or start error — show the server's message inline,
                // with a link to /llm-config when it's a connection problem.
                showBanner('warning', escapeHtml(data.error || ('Ошибка ' + resp.status)));
                return;
            }
            // Something is/was running (started now, or a run was already in progress) — poll its status
            // until it finishes, showing live progress meanwhile.
            showBanner('info', 'Проверяю почту…');
            const status = await pollCheckEmailStatus((s) => {
                showBanner('info', 'Обработано страниц: ' + (s.pagesProcessed || 0)
                    + ', писем: ' + (s.messagesSeen || 0)
                    + ', совпадений: ' + (s.matchedCount || 0) + '…');
            });
            // Refresh the inbox tab now that the mirror has grown.
            loadInboxPage(currentInboxPage);
            if (status.lastError) {
                showBanner('warning', 'Проверка почты завершилась с ошибкой: ' + escapeHtml(status.lastError));
            }
            const ids = status.queuedIds || [];
            if (ids.length === 0) {
                // Don't overwrite an error banner with a "nothing found" message.
                if (!status.lastError) showBanner('info', 'Новых писем по вашим откликам не найдено.');
                return;
            }
            showBanner('info', 'Найдено новых писем: ' + (status.matchedCount || ids.length)
                + '. Классифицирую через LLM (это может занять несколько минут)…');
            // Wait for every queued classification to settle, then reload so the badges refresh.
            await Promise.all(ids.map(id => pollEmailClassify(id)));
            window.location.reload();
        } catch (err) {
            showBanner('danger', 'Не удалось проверить почту: ' + escapeHtml(err.message));
        } finally {
            spinner.classList.add('d-none');
            btn.disabled = false;
        }
    }

    // --- inbox ("Вся почта") loading / pagination / preview ---

    // Lightweight refresh (list ids + metadata-only fetch for new ones, no message bodies) — triggered
    // when the "Вся почта" tab is opened, independent of the "Проверить почту" / "Отклики" scan.
    let inboxRefreshInFlight = false;

    async function refreshInbox() {
        if (inboxRefreshInFlight) return;
        inboxRefreshInFlight = true;
        try {
            await apiFetch('/api/applications/inbox/refresh', {method: 'POST'});
            await loadInboxPage(currentInboxPage);
        } catch { /* best-effort — the tab still shows whatever was already loaded */ }
        finally {
            inboxRefreshInFlight = false;
        }
    }

    async function loadInboxPage(page) {
        const tbody = document.getElementById('inboxTableBody');
        const nav = document.getElementById('inboxPaginationNav');
        if (!tbody) return;
        // Invalidate any in-flight poll from the page we're leaving before we render the new one.
        const token = ++inboxPollToken;
        try {
            const resp = await apiFetch('/api/applications/inbox?page=' + encodeURIComponent(page));
            const data = await resp.json().catch(() => ({}));
            currentInboxPage = data.page || 0;
            currentInboxRows = data.content || [];
            renderInboxTable(currentInboxRows);
            renderInboxPagination(nav, currentInboxPage, data.totalPages || 0);
            // Item 3 of the feature: queue a body fetch for anything not yet fetched on this page as
            // the user pages through. The per-row endpoint is idempotent and dedups server-side, so
            // firing it for every PENDING row is safe even if a click/poll races it.
            currentInboxRows.forEach(r => {
                if (r.contentStatus === 'PENDING') {
                    apiFetch('/api/applications/inbox/' + encodeURIComponent(r.id) + '/fetch-content', {method: 'POST'})
                        .catch(() => { /* best-effort — the poll below still reflects whatever state the row reaches */ });
                }
            });
            // Live-refresh the status icons until every row on this page has settled.
            pollInboxPage(currentInboxPage, token);
        } catch (err) {
            tbody.innerHTML = '<tr><td colspan="6" class="text-muted small p-3">Не удалось загрузить письма.</td></tr>';
        }
    }

    // A row's body-fetch lifecycle is "settled" once it can no longer change on its own: FETCHED
    // (body available) or FAILED (gave up, snippet fallback). PENDING/QUEUED/REQUESTED are still
    // in motion — either just enqueued or actively being drained by the fetch worker pool.
    function inboxRowSettled(status) {
        return status === 'FETCHED' || status === 'FAILED';
    }

    // Page-scoped poll: while any row on the currently-rendered "Вся почта" page is unsettled, re-read
    // the page every ~2s and swap just that row's status icon in place (leaving checkboxes/preview
    // untouched). `token` is the loadInboxPage generation this poll belongs to; the moment the user
    // pages elsewhere, loadInboxPage bumps inboxPollToken, so this poll sees token !== inboxPollToken
    // and bails without touching the new page's rows. The timeout is a backstop so a row that never
    // leaves PENDING (e.g. its fetch enqueue failed) can't spin forever.
    async function pollInboxPage(page, token, {intervalMs = 2000, timeoutMs = 3 * 60 * 1000} = {}) {
        const start = Date.now();
        while (Date.now() - start < timeoutMs) {
            if (token !== inboxPollToken) return;                              // superseded by a newer load
            if (currentInboxRows.every(r => inboxRowSettled(r.contentStatus))) return;
            await new Promise(r => setTimeout(r, intervalMs));
            if (token !== inboxPollToken) return;                              // page changed while sleeping
            let rows;
            try {
                const resp = await apiFetch('/api/applications/inbox?page=' + encodeURIComponent(page));
                if (token !== inboxPollToken) return;                          // page changed while awaiting
                if (!resp.ok) continue;
                const data = await resp.json().catch(() => ({}));
                rows = data.content || [];
            } catch {
                continue;                                                      // transient hiccup — keep polling
            }
            rows.forEach(nr => {
                const existing = currentInboxRows.find(r => String(r.id) === String(nr.id));
                if (!existing) return;
                if (nr.bodyText != null) existing.bodyText = nr.bodyText;      // keep click-to-preview fresh
                if (existing.contentStatus !== nr.contentStatus) {
                    existing.contentStatus = nr.contentStatus;
                    updateInboxStatusCell(existing);
                }
            });
        }
    }

    function truncate(text, max) {
        const s = String(text || '');
        return s.length > max ? s.slice(0, max) + '…' : s;
    }

    // Small icon + short label for a row's body-fetch lifecycle (contentStatus), matching the app's
    // existing bi-* / spinner-border idiom (cf. jobAlertCard's bi-check-circle, the "В очереди" badge).
    function inboxStatusCell(status) {
        switch (status) {
            case 'FETCHED':
                return '<i class="bi bi-check-circle text-success me-1"></i><span class="small text-muted">получено</span>';
            case 'FAILED':
                return '<i class="bi bi-exclamation-triangle text-danger me-1"></i><span class="small text-muted">ошибка</span>';
            case 'REQUESTED':
                return '<span class="spinner-border spinner-border-sm text-secondary me-1" style="width:.8rem;height:.8rem;"></span><span class="small text-muted">запрошено</span>';
            case 'QUEUED':
                return '<i class="bi bi-hourglass-split text-warning me-1"></i><span class="small text-muted">в очереди</span>';
            case 'PENDING':
            default:
                return '<i class="bi bi-dash-circle text-muted me-1"></i><span class="small text-muted">не запрошено</span>';
        }
    }

    // In-place swap of one row's status cell (found by data-id) — used by the page poll so a status
    // update doesn't rebuild the whole table (which would drop checkbox state).
    function updateInboxStatusCell(row) {
        const tbody = document.getElementById('inboxTableBody');
        if (!tbody) return;
        const cell = tbody.querySelector('td.inbox-status[data-id="' + CSS.escape(String(row.id)) + '"]');
        if (cell) cell.innerHTML = inboxStatusCell(row.contentStatus);
    }

    function renderInboxTable(rows) {
        const tbody = document.getElementById('inboxTableBody');
        if (!tbody) return;
        if (!rows.length) {
            tbody.innerHTML = '<tr><td colspan="6" class="text-muted small p-3">Писем не найдено.</td></tr>';
            return;
        }
        tbody.innerHTML = rows.map(r => `
            <tr class="inbox-row" style="cursor:pointer" data-id="${r.id}">
                <td><input type="checkbox" onclick="event.stopPropagation()"></td>
                <td class="small">${escapeHtml(r.senderEmail || '')}</td>
                <td class="small">${escapeHtml(r.subject || '(без темы)')}</td>
                <td class="small text-muted">${escapeHtml(truncate(r.snippet, 120))}</td>
                <td class="small text-muted">${escapeHtml(r.messageId || '')}</td>
                <td class="inbox-status text-nowrap" data-id="${r.id}">${inboxStatusCell(r.contentStatus)}</td>
            </tr>`).join('');
    }

    function renderInboxPagination(nav, page, totalPages) {
        if (!nav) return;
        if (totalPages <= 1) { nav.innerHTML = ''; return; }
        const items = [];
        items.push(`<li class="page-item ${page === 0 ? 'disabled' : ''}"><button class="page-link" data-page="${page - 1}">«</button></li>`);
        for (let p = 0; p < totalPages; p++) {
            items.push(`<li class="page-item ${p === page ? 'active' : ''}"><button class="page-link" data-page="${p}">${p + 1}</button></li>`);
        }
        items.push(`<li class="page-item ${page >= totalPages - 1 ? 'disabled' : ''}"><button class="page-link" data-page="${page + 1}">»</button></li>`);
        nav.innerHTML = `<ul class="pagination pagination-sm">${items.join('')}</ul>`;
    }

    // --- history modal ---

    const CLASSIFICATION_BADGE = {
        INTERVIEW: '<span class="badge text-bg-success">Приглашение на интервью</span>',
        REJECTION: '<span class="badge text-bg-danger">Отказ</span>',
        OTHER: '<span class="badge text-bg-secondary">Другое</span>'
    };

    function buildModal(id, contentHtml) {
        document.getElementById(id)?.remove();
        const el = document.createElement('div');
        el.className = 'modal fade';
        el.id = id;
        el.setAttribute('tabindex', '-1');
        el.innerHTML = contentHtml;
        document.body.appendChild(el);
        return el;
    }

    function matchRow(m) {
        const badge = CLASSIFICATION_BADGE[m.classification]
            || '<span class="badge text-bg-light border text-primary">В очереди</span>';
        const reason = m.classificationReason
            ? `<div class="small text-muted fst-italic">${escapeHtml(m.classificationReason)}</div>` : '';
        return `
            <div class="list-group-item">
                <div class="d-flex justify-content-between align-items-start">
                    <div class="fw-semibold">${escapeHtml(m.subject || '(без темы)')}</div>
                    <div class="ms-2 flex-shrink-0">${badge}</div>
                </div>
                <div class="small text-muted">
                    ${escapeHtml(m.senderEmail || m.senderDomain || '')}
                    ${m.receivedAt ? ' · ' + escapeHtml(m.receivedAt) : ''}
                </div>
                ${reason}
                <div class="small mt-1">${escapeHtml(m.snippet || '')}</div>
            </div>`;
    }

    async function openHistory(jobId, title) {
        let matches = [];
        try {
            const resp = await apiFetch('/api/applications/' + encodeURIComponent(jobId) + '/email-matches');
            if (resp.ok) matches = await resp.json();
        } catch { /* fall through to empty list */ }

        const body = matches.length
            ? `<div class="list-group list-group-flush">${matches.map(matchRow).join('')}</div>`
            : '<div class="p-3 text-muted small">Для этой вакансии писем не найдено.</div>';

        const el = buildModal('emailHistoryModal', `
            <div class="modal-dialog modal-lg modal-dialog-scrollable">
                <div class="modal-content">
                    <div class="modal-header py-2">
                        <h5 class="modal-title">Письма — ${escapeHtml(title || '')}</h5>
                        <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                    </div>
                    <div class="modal-body p-0">${body}</div>
                    <div class="modal-footer py-2">
                        <button type="button" class="btn btn-secondary btn-sm" data-bs-dismiss="modal">Закрыть</button>
                    </div>
                </div>
            </div>`);
        const modal = new bootstrap.Modal(el);
        el.addEventListener('hidden.bs.modal', () => el.remove());
        modal.show();
    }

    // --- LinkedIn "job alert" digest rendering (see LinkedInJobAlertParser / the job-alert endpoint) ---

    const LINKEDIN_JOB_ALERT_SENDER = 'jobalerts-noreply@linkedin.com';

    // Cheap client-side gate so normal emails never trigger the extra job-alert request.
    function isJobAlertSender(row) {
        return String(row && row.senderEmail || '').toLowerCase().includes(LINKEDIN_JOB_ALERT_SENDER);
    }

    function jobAlertCard(job) {
        const badge = job.badge === 'hiring'
            ? '<span class="badge text-bg-warning">Активно нанимает</span>'
            : job.badge === 'connection'
                ? '<span class="badge text-bg-light border">Есть контакты</span>'
                : '';
        const matched = job.matched
            ? '<span class="badge text-bg-light border text-success ms-2"><i class="bi bi-check-circle me-1"></i>уже в базе</span>'
            : '';
        const linkAttrs = job.matched ? '' : ' target="_blank" rel="noopener"';
        const locLine = [job.company, job.location].filter(Boolean).map(escapeHtml).join(' · ');
        return `
            <div class="list-group-item">
                <div class="d-flex justify-content-between align-items-start">
                    <div>
                        <div class="fw-semibold">${escapeHtml(job.title)}${matched}</div>
                        <div class="small text-muted">${locLine}</div>
                        ${badge ? '<div class="mt-1">' + badge + '</div>' : ''}
                    </div>
                    <div class="ms-2 flex-shrink-0">
                        <a class="btn btn-sm btn-outline-primary" href="${escapeHtml(job.url)}"${linkAttrs}>Открыть</a>
                    </div>
                </div>
            </div>`;
    }

    // Job-alert sender only: fetch the parsed/cross-checked digest and swap the raw body for job cards.
    // Returns true when it took over the render, false (leaving the plain body untouched) otherwise.
    async function maybeRenderDigest(el, row) {
        if (!isJobAlertSender(row)) return false;
        try {
            const resp = await apiFetch('/api/applications/inbox/' + encodeURIComponent(row.id) + '/job-alert');
            if (!resp.ok) return false;
            const data = await resp.json().catch(() => ({}));
            if (!data.isDigest || !(data.jobs && data.jobs.length)) return false;
            if (!document.body.contains(el)) return true; // modal closed meanwhile
            const bodyEl = el.querySelector('#emailPreviewBody');
            if (bodyEl) {
                bodyEl.innerHTML = `<div class="list-group list-group-flush">${data.jobs.map(jobAlertCard).join('')}</div>`;
            }
            return true;
        } catch {
            return false;
        }
    }

    function inboxPreviewBody(row, loading) {
        if (loading) {
            return '<div class="text-muted small"><span class="spinner-border spinner-border-sm me-2"></span>Загружаю текст письма…</div>';
        }
        if (row.contentStatus === 'FAILED' && !row.bodyText) {
            return '<div class="text-muted small fst-italic">Не удалось загрузить полный текст письма.</div>'
                + `<div style="white-space:pre-wrap">${escapeHtml(row.snippet || '')}</div>`;
        }
        return `<div style="white-space:pre-wrap">${escapeHtml(row.bodyText || row.snippet || '')}</div>`;
    }

    function openInboxPreview(row) {
        if (!row) return;
        // FAILED is retried too (e.g. a transient Gmail API timeout) — not just PENDING.
        const needsFetch = row.contentStatus === 'PENDING' || row.contentStatus === 'FAILED';
        const el = buildModal('emailPreviewModal', `
            <div class="modal-dialog modal-lg modal-dialog-scrollable">
                <div class="modal-content">
                    <div class="modal-header py-2">
                        <h5 class="modal-title">${escapeHtml(row.subject || '(без темы)')}</h5>
                        <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                    </div>
                    <div class="modal-body">
                        <div class="small text-muted mb-2">
                            ${escapeHtml(row.senderEmail || '')}${row.receivedAt ? ' · ' + escapeHtml(row.receivedAt) : ''}
                        </div>
                        <div id="emailPreviewBody">${inboxPreviewBody(row, needsFetch)}</div>
                    </div>
                    <div class="modal-footer py-2">
                        <button type="button" class="btn btn-secondary btn-sm" data-bs-dismiss="modal">Закрыть</button>
                    </div>
                </div>
            </div>`);
        const modal = new bootstrap.Modal(el);
        el.addEventListener('hidden.bs.modal', () => el.remove());
        modal.show();

        (async () => {
            if (needsFetch) {
                // Body not fetched yet (or previously failed) — queue it (FIFO, one at a time server-side)
                // and poll this row until it settles.
                try {
                    await apiFetch('/api/applications/inbox/' + encodeURIComponent(row.id) + '/fetch-content', {method: 'POST'});
                    const fetched = await pollInboxContent(row.id);
                    if (!fetched || !document.body.contains(el)) return; // modal closed meanwhile
                    Object.assign(row, fetched); // keep currentInboxRows in sync for a re-open without refetching
                    const bodyEl = el.querySelector('#emailPreviewBody');
                    if (bodyEl) bodyEl.innerHTML = inboxPreviewBody(row, false);
                } catch { return; /* leave the spinner state — user can close and reopen to retry */ }
            }
            // Body now available (freshly fetched or already present) — if this is a LinkedIn job-alert
            // digest, replace the raw pre-wrap text with clean job cards; any non-digest / failure leaves
            // the plain rendering exactly as-is.
            await maybeRenderDigest(el, row);
        })();
    }

    // --- mail-fetch worker-pool thread-count control ---

    // Populate the "Потоков загрузки писем" input with the current live pool size on page load.
    async function loadMailFetchConfig() {
        const input = document.getElementById('mailFetchThreads');
        if (!input) return;
        try {
            const resp = await apiFetch('/api/applications/mail-fetch-config');
            if (!resp.ok) return;
            const data = await resp.json().catch(() => ({}));
            if (data.threads != null) input.value = data.threads;
        } catch { /* leave the input blank — a save still works */ }
    }

    // PUT the new pool size; on a 400 surface the server's `error` inline next to the input, else clear it.
    async function saveMailFetchConfig() {
        const input = document.getElementById('mailFetchThreads');
        const errEl = document.getElementById('mailFetchThreadsError');
        if (!input) return;
        const threads = parseInt(input.value, 10);
        const showError = (msg) => {
            if (!errEl) return;
            errEl.textContent = msg;
            errEl.classList.remove('d-none');
        };
        const clearError = () => {
            if (!errEl) return;
            errEl.textContent = '';
            errEl.classList.add('d-none');
        };
        clearError();
        try {
            const resp = await apiFetch('/api/applications/mail-fetch-config', {
                method: 'PUT',
                headers: {'Content-Type': 'application/json'},
                body: JSON.stringify({threads})
            });
            if (!resp.ok) {
                const data = await resp.json().catch(() => ({}));
                showError(data.error || ('Ошибка ' + resp.status));
            }
        } catch (err) {
            showError('Не удалось сохранить: ' + err.message);
        }
    }

    // --- wiring ---

    document.addEventListener('DOMContentLoaded', () => {
        document.getElementById('checkEmailBtn')?.addEventListener('click', checkEmail);
        loadInboxPage(0);
        loadMailFetchConfig();
        document.getElementById('mailFetchThreads')?.addEventListener('change', saveMailFetchConfig);
        // Kick off the lightweight refresh as soon as the "Вся почта" tab is actually shown — not tied
        // to "Проверить почту" at all, and not run on every page load if the user never opens the tab.
        document.getElementById('tab-btn-allmail')?.addEventListener('shown.bs.tab', refreshInbox, {once: true});
    });

    document.addEventListener('click', (e) => {
        const btn = e.target.closest('.history-btn');
        if (!btn) return;
        openHistory(btn.dataset.jobId, btn.dataset.title);
    });

    document.addEventListener('click', (e) => {
        const btn = e.target.closest('#inboxPaginationNav .page-link');
        if (!btn) return;
        const page = parseInt(btn.dataset.page, 10);
        if (!Number.isNaN(page) && page >= 0) loadInboxPage(page);
    });

    document.addEventListener('click', (e) => {
        const row = e.target.closest('.inbox-row');
        if (!row) return;
        const id = row.dataset.id;
        const found = currentInboxRows.find(r => String(r.id) === String(id));
        openInboxPreview(found);
    });
})();
