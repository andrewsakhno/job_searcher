// FB Groups page — infinite scroll + Group/Author column filters, structural twin of vacancies'
// Company/Location filters (main.js + filters.js), reusing their generic pill/popup/modal helpers.

import { apiFetch, subscribeTranslateResult, requestFbPostSummary, getFbPostSummaryStatus, clearFbPostSummary, requestFbPostRelevance, getFbPostRelevanceStatus, clearFbPostRelevance, fetchFbTopicTags, addFbTopicTag, deleteFbTopicTag, getFbQueueStatus } from './api.js';
import { loadFilterPills, addAndRefresh, clearAndRefresh, showCellModal, initFilterPopups } from './filters.js';
import { escapeHtml, escapeAttr, isScrolledPast } from './utils.js';

// ---- Groups / Authors filters ----

function initGroupsFilter() {
    loadFilterPills('fbGroups', 'fbGroupsFilterPopup', 'fbGroupsFilterPills');

    document.addEventListener('click', (e) => {
        if (e.target.closest('a')) return;
        const td = e.target.closest('.clickable-fbgroup');
        if (!td) return;
        const group = td.dataset.group;
        if (!group?.trim()) return;
        showCellModal('group', group,
            () => addAndRefresh('fbGroups', group, true,  'fbGroupsFilterPopup', 'fbGroupsFilterPills'),
            () => addAndRefresh('fbGroups', group, false, 'fbGroupsFilterPopup', 'fbGroupsFilterPills')
        );
    });

    document.getElementById('clearFbGroupsFilterBtn')?.addEventListener('click', () => {
        clearAndRefresh('fbGroups', 'fbGroupsFilterPopup', 'fbGroupsFilterPills');
    });
}

function initAuthorsFilter() {
    loadFilterPills('fbAuthors', 'fbAuthorsFilterPopup', 'fbAuthorsFilterPills');

    document.addEventListener('click', (e) => {
        if (e.target.closest('a')) return;
        const td = e.target.closest('.clickable-fbauthor');
        if (!td) return;
        const author = td.dataset.author;
        if (!author?.trim()) return;
        showCellModal('author', author,
            () => addAndRefresh('fbAuthors', author, true,  'fbAuthorsFilterPopup', 'fbAuthorsFilterPills'),
            () => addAndRefresh('fbAuthors', author, false, 'fbAuthorsFilterPopup', 'fbAuthorsFilterPills')
        );
    });

    document.getElementById('clearFbAuthorsFilterBtn')?.addEventListener('click', () => {
        clearAndRefresh('fbAuthors', 'fbAuthorsFilterPopup', 'fbAuthorsFilterPills');
    });
}

// ---- Post text translation ----
//
// The pending state lives server-side (facebook_posts.translate_task_id, see FacebookGroupsController
// and TranslateController#runTranslate) instead of client-side bookkeeping — every post fetch already
// carries translateTaskId when one is in flight, so a reload (or scrolling a pending post back into
// view) just needs to resubscribe to its SSE stream, not reconstruct any state of its own.

function applyTranslateResult(cell, btn, data) {
    btn.querySelector('i').className = 'bi bi-translate';
    btn.disabled = false;
    if (data.result) {
        cell.querySelector('.fbpost-text').textContent = data.result;
    } else {
        alert('Ошибка перевода: ' + (data.error || 'неизвестная ошибка'));
    }
}

function watchTranslateTask(cell, btn, taskId) {
    btn.disabled = true;
    btn.querySelector('i').className = 'spinner-border spinner-border-sm';
    subscribeTranslateResult(taskId, (data) => applyTranslateResult(cell, btn, data));
}

// ---- Post delete ----

function initDelete() {
    document.addEventListener('click', async (e) => {
        const btn = e.target.closest('.fbpost-delete-btn');
        if (!btn) return;
        const cell = btn.closest('.fbpost-text-cell');
        const id = cell?.dataset.id;
        if (!id) return;

        btn.disabled = true;
        try {
            const resp = await apiFetch(`/api/fbgroups/${id}/delete`, {method: 'POST'});
            if (!resp.ok) {
                alert('Ошибка удаления');
                btn.disabled = false;
                return;
            }
            const row = btn.closest('tr');
            if (currentShowDeleted()) {
                row.classList.add('fbpost-deleted-row');
                btn.remove();
            } else {
                row.remove();
            }
        } catch (err) {
            console.error('[fbgroups] delete failed', err);
            alert('Ошибка удаления');
            btn.disabled = false;
        }
    });
}

function initShowDeletedToggle() {
    document.getElementById('showDeletedCheckbox')?.addEventListener('change', () => {
        refreshFbPostsTable();
    });
}

// The relevance filter's checkbox has no `name` (see fbgroups.html) — an unchecked checkbox is simply
// omitted from a GET form submission, which the backend can't tell apart from "field not touched", so a
// hidden field mirrors its checked state on every change instead.
function initRelevanceFilterToggle() {
    const checkbox = document.getElementById('relevanceFilterEnabledCheckbox');
    const hidden = document.getElementById('relevanceFilterEnabledHidden');
    checkbox?.addEventListener('change', () => {
        if (hidden) hidden.value = String(checkbox.checked);
    });
}

function initTranslate() {
    document.addEventListener('click', async (e) => {
        const btn = e.target.closest('.fbpost-translate-btn');
        if (!btn || btn.disabled) return;
        const cell = btn.closest('.fbpost-text-cell');
        const id = cell?.dataset.id;
        if (!id) return;

        try {
            const resp = await apiFetch(`/api/fbgroups/${id}/translate`, {method: 'POST'});
            const data = await resp.json();
            if (!resp.ok) {
                alert('Ошибка перевода: ' + (data.error || 'неизвестная ошибка'));
                return;
            }
            watchTranslateTask(cell, btn, data.id);
        } catch (err) {
            console.error('[fbgroups] translate enqueue failed', err);
            alert('Ошибка перевода');
        }
    });
}

// Resubscribes any translate button still pending (data-task-id set from translateTaskId) within a
// given container — covers the initial server-rendered rows and rows appended later by infinite
// scroll/a filter refresh, since a pending translation can be sitting on a post anywhere in the result set.
function restorePendingTranslations(container) {
    container.querySelectorAll('.fbpost-text-cell[data-task-id]').forEach(cell => {
        const taskId = cell.dataset.taskId;
        const btn = cell.querySelector('.fbpost-translate-btn');
        if (taskId && btn) watchTranslateTask(cell, btn, taskId);
    });
}

// ---- Post summarize ----
//
// Mirrors the translate widget's "pending state lives server-side" idea, but polls instead of SSE:
// task state is the persisted LLM processing queue row keyed by the post's own id (FacebookPostSummaryService),
// not a dedicated stream, so a page load/scroll just needs to see summaryQueued=true and resume polling.

// Texts already present in the "Ключевые темы" table (either sign) — a pill for an already-tagged
// gist hides its +/- icons instead of letting the user tag the same text twice, see summaryWidgetHtml.
const taggedTopicTexts = new Set();

function markTopicTagged(text) {
    taggedTopicTexts.add(text);
    document.querySelectorAll('.fbpost-summary-panel').forEach(panel => {
        if (panel.dataset.text === text) panel.classList.add('fbpost-summary-tagged');
    });
}

function unmarkTopicTagged(text) {
    taggedTopicTexts.delete(text);
    document.querySelectorAll('.fbpost-summary-panel').forEach(panel => {
        if (panel.dataset.text === text) panel.classList.remove('fbpost-summary-tagged');
    });
}

// The original post text behind a summary gist — travels with the pill via data-post-text so it can
// be sent along when the gist gets tagged into the "Ключевые темы" table (see initSummarize).
function findPostText(summaryCell) {
    return summaryCell.closest('tr')?.querySelector('.fbpost-text-cell .fbpost-text')?.textContent ?? '';
}

function summaryWidgetHtml({summaryText, summaryQueued, summaryError, postText}) {
    if (summaryText) {
        const taggedCls = taggedTopicTexts.has(summaryText) ? ' fbpost-summary-tagged' : '';
        return `<span class="fbpost-summary-panel${taggedCls}" data-text="${escapeAttr(summaryText)}" data-post-text="${escapeAttr(postText ?? '')}">` +
            `<span class="fbpost-summary-tag fbpost-summary-tag-plus" title="Тема релевантна"><i class="bi bi-plus-circle-fill"></i></span>` +
            `<span class="fbpost-summary-tag fbpost-summary-tag-minus" title="Тема нерелевантна"><i class="bi bi-dash-circle-fill"></i></span>` +
            `<span class="fbpost-summary-text">${escapeHtml(summaryText)}</span>` +
            `<span class="fbpost-summary-clear" title="Удалить">&times;</span></span>`;
    }
    const errorCls = summaryError ? ' text-danger' : '';
    const title = escapeAttr(summaryError || 'Summarize');
    const icon = summaryQueued
        ? '<i class="spinner-border spinner-border-sm"></i>'
        : (summaryError ? '<i class="bi bi-exclamation-triangle"></i>' : '<i class="bi bi-stars"></i>');
    return `<button type="button" class="btn btn-sm btn-link p-0 fbpost-summarize-btn${errorCls}" title="${title}"${summaryQueued ? ' disabled' : ''}>${icon}</button>`;
}

function applySummaryWidget(cell, state) {
    cell.querySelectorAll('.fbpost-summary-panel, .fbpost-summarize-btn').forEach(el => el.remove());
    (cell.querySelector('.fbpost-widgets-row') ?? cell).insertAdjacentHTML('afterbegin', summaryWidgetHtml(state));
}

async function pollSummaryStatus(cell, id) {
    try {
        const data = await getFbPostSummaryStatus(id);
        if (data.queued) {
            setTimeout(() => pollSummaryStatus(cell, id), 2000);
            return;
        }
        applySummaryWidget(cell, {summaryText: data.summary, summaryQueued: false, summaryError: data.error, postText: findPostText(cell)});
    } catch (e) {
        console.error('[fbgroups] summary poll failed', e);
        setTimeout(() => pollSummaryStatus(cell, id), 2000);
    }
}

function initSummarize() {
    document.addEventListener('click', async (e) => {
        const tagBtn = e.target.closest('.fbpost-summary-tag');
        if (tagBtn) {
            const panel = tagBtn.closest('.fbpost-summary-panel');
            const text = panel?.dataset.text;
            if (!text || taggedTopicTexts.has(text)) return;
            const positive = tagBtn.classList.contains('fbpost-summary-tag-plus');
            tagBtn.classList.add('disabled');
            try {
                const tag = await addFbTopicTag(text, positive, panel.dataset.postText || '');
                upsertTopicTagRow(tag);
                markTopicTagged(text);
            } catch (err) {
                console.error('[fbgroups] tag topic failed', err);
                alert('Не удалось добавить тему');
            } finally {
                tagBtn.classList.remove('disabled');
            }
            return;
        }

        const clearBtn = e.target.closest('.fbpost-summary-clear');
        if (clearBtn) {
            const cell = clearBtn.closest('.fbpost-summary-cell');
            const id = cell?.dataset.id;
            if (!id) return;
            try {
                await clearFbPostSummary(id);
                applySummaryWidget(cell, {summaryText: null, summaryQueued: false, summaryError: null});
            } catch (err) {
                console.error('[fbgroups] clear summary failed', err);
                alert('Ошибка удаления саммари');
            }
            return;
        }

        const btn = e.target.closest('.fbpost-summarize-btn');
        if (!btn || btn.disabled) return;
        const cell = btn.closest('.fbpost-summary-cell');
        const id = cell?.dataset.id;
        if (!id) return;

        applySummaryWidget(cell, {summaryText: null, summaryQueued: true, summaryError: null});
        try {
            const resp = await requestFbPostSummary(id);
            if (!resp.ok) {
                const data = await resp.json().catch(() => ({}));
                throw new Error(data.error || 'Status ' + resp.status);
            }
            pollSummaryStatus(cell, id);
        } catch (err) {
            console.error('[fbgroups] summarize enqueue failed', err);
            applySummaryWidget(cell, {summaryText: null, summaryQueued: false, summaryError: err.message});
        }
    });
}

// Resubscribes any summarize widget left in the "waiting…" state — the initial server-rendered rows
// carry summaryQueued from FacebookPostSummaryService#queuedPostIds, and rows appended later by
// infinite scroll/a filter refresh render the same disabled-spinner button, see summaryWidgetHtml.
function restorePendingSummaries(container) {
    container.querySelectorAll('.fbpost-summary-cell').forEach(cell => {
        const waitingBtn = cell.querySelector('.fbpost-summarize-btn[disabled]');
        if (waitingBtn && cell.dataset.id) pollSummaryStatus(cell, cell.dataset.id);
    });
}

// ---- Post relevance analysis ----
//
// Twin of the summarize widget above: same persisted-queue/poll idiom (FacebookPostRelevanceService),
// but renders a 0-100 score badge (colored by band) instead of a text pill, and lives in the same
// .fbpost-summary-cell as an independent widget — analyzing relevance doesn't require a summary first.

function relevanceWidgetHtml({relevanceScore, relevanceReason, relevanceQueued, relevanceError}) {
    if (relevanceScore != null) {
        const band = relevanceScore >= 70 ? 'fbpost-relevance-high' : (relevanceScore >= 40 ? 'fbpost-relevance-mid' : 'fbpost-relevance-low');
        return `<span class="fbpost-relevance-badge ${band}" title="${escapeAttr(relevanceReason ?? '')}">` +
            `<span class="fbpost-relevance-score">${escapeHtml(String(relevanceScore))}</span>` +
            `<span class="fbpost-relevance-clear" title="Удалить">&times;</span></span>`;
    }
    const errorCls = relevanceError ? ' text-danger' : '';
    const title = escapeAttr(relevanceError || 'Analyze relevance');
    const icon = relevanceQueued
        ? '<i class="spinner-border spinner-border-sm"></i>'
        : (relevanceError ? '<i class="bi bi-exclamation-triangle"></i>' : '<i class="bi bi-speedometer2"></i>');
    return `<button type="button" class="btn btn-sm btn-link p-0 fbpost-relevance-btn${errorCls}" title="${title}"${relevanceQueued ? ' disabled' : ''}>${icon}</button>`;
}

function applyRelevanceWidget(cell, state) {
    cell.querySelectorAll('.fbpost-relevance-badge, .fbpost-relevance-btn').forEach(el => el.remove());
    (cell.querySelector('.fbpost-widgets-row') ?? cell).insertAdjacentHTML('beforeend', relevanceWidgetHtml(state));
}

async function pollRelevanceStatus(cell, id) {
    try {
        const data = await getFbPostRelevanceStatus(id);
        if (data.queued) {
            setTimeout(() => pollRelevanceStatus(cell, id), 2000);
            return;
        }
        applyRelevanceWidget(cell, {relevanceScore: data.score, relevanceReason: data.reason, relevanceQueued: false, relevanceError: data.error});
    } catch (e) {
        console.error('[fbgroups] relevance poll failed', e);
        setTimeout(() => pollRelevanceStatus(cell, id), 2000);
    }
}

function initRelevance() {
    document.addEventListener('click', async (e) => {
        const clearBtn = e.target.closest('.fbpost-relevance-clear');
        if (clearBtn) {
            const cell = clearBtn.closest('.fbpost-summary-cell');
            const id = cell?.dataset.id;
            if (!id) return;
            try {
                await clearFbPostRelevance(id);
                applyRelevanceWidget(cell, {relevanceScore: null, relevanceQueued: false, relevanceError: null});
            } catch (err) {
                console.error('[fbgroups] clear relevance failed', err);
                alert('Ошибка удаления оценки релевантности');
            }
            return;
        }

        const btn = e.target.closest('.fbpost-relevance-btn');
        if (!btn || btn.disabled) return;
        const cell = btn.closest('.fbpost-summary-cell');
        const id = cell?.dataset.id;
        if (!id) return;

        applyRelevanceWidget(cell, {relevanceScore: null, relevanceQueued: true, relevanceError: null});
        try {
            const resp = await requestFbPostRelevance(id);
            if (!resp.ok) {
                const data = await resp.json().catch(() => ({}));
                throw new Error(data.error || 'Status ' + resp.status);
            }
            pollRelevanceStatus(cell, id);
        } catch (err) {
            console.error('[fbgroups] relevance enqueue failed', err);
            applyRelevanceWidget(cell, {relevanceScore: null, relevanceQueued: false, relevanceError: err.message});
        }
    });
}

// Resubscribes any relevance widget left in the "waiting…" state — twin of restorePendingSummaries.
function restorePendingRelevance(container) {
    container.querySelectorAll('.fbpost-summary-cell').forEach(cell => {
        const waitingBtn = cell.querySelector('.fbpost-relevance-btn[disabled]');
        if (waitingBtn && cell.dataset.id) pollRelevanceStatus(cell, cell.dataset.id);
    });
}

// ---- Queue status line ----
//
// Combined size + remaining time for JUST the two background LLM request types this page drives
// (analyze relevance, summarize) — riding RateLimiterService.queueEtaForTypes — see
// FacebookGroupsController#queueStatus. Reported as one figure, not the whole shared
// llm_processing_queue (which also carries CV-match, translate, etc.) and not two independent
// per-type figures, since both types ride the same underlying lane. Polled independently of the
// posts table, same "count * observed per-record interval" idiom cv-match.js's updateQueueSummary
// uses for its own queue line.

function formatEta(seconds) {
    const m = Math.floor(seconds / 60);
    const s = seconds % 60;
    return m > 0 ? `${m}m ${s}s` : `${s}s`;
}

async function pollFbQueueStatus() {
    const el = document.getElementById('fbQueueStatus');
    if (!el) return;
    try {
        const status = await getFbQueueStatus();
        if (status.queueSize === 0) {
            el.classList.add('d-none');
            el.textContent = '';
            return;
        }
        el.textContent = `Summarize + Analyze relevance queue: ${status.queueSize} · ~${formatEta(status.etaSeconds)} remaining`;
        el.classList.remove('d-none');
    } catch (e) {
        // ignore transient polling failures
    }
}

// ---- "Ключевые темы" table ----
//
// Every summary gist tagged so far via the pill's hover +/- buttons (see fbpost-summary-tag above),
// one row per distinct gist, green/red background for relevant/irrelevant. Server upserts by text, so
// re-tagging the same gist the other way just flips its existing row instead of adding a duplicate.

const TOPIC_TAGS_EMPTY_ROW = '<tr class="fbtopic-empty-row"><td colspan="3" class="text-muted small">Пока пусто — наведите на тему у поста и нажмите + или -</td></tr>';

function renderTopicTagRow(tag) {
    const tr = document.createElement('tr');
    tr.dataset.id = tag.id;
    tr.className = tag.positive ? 'fbtopic-row-positive' : 'fbtopic-row-negative';
    tr.innerHTML = `<td>${escapeHtml(tag.text)}</td>` +
        `<td class="small">${escapeHtml(tag.postText ?? '')}</td>` +
        `<td class="text-end"><button type="button" class="btn btn-sm btn-link p-0 text-danger fbtopic-delete-btn" title="Удалить"><i class="bi bi-trash"></i></button></td>`;
    return tr;
}

function upsertTopicTagRow(tag) {
    const tbody = document.getElementById('fbTopicTagsTableBody');
    if (!tbody) return;
    tbody.querySelector('.fbtopic-empty-row')?.remove();
    tbody.querySelector(`tr[data-id="${tag.id}"]`)?.remove();
    tbody.insertBefore(renderTopicTagRow(tag), tbody.firstChild);
}

async function loadTopicTags() {
    const tbody = document.getElementById('fbTopicTagsTableBody');
    if (!tbody) return;
    try {
        const tags = await fetchFbTopicTags();
        tbody.innerHTML = '';
        if (tags.length === 0) {
            tbody.innerHTML = TOPIC_TAGS_EMPTY_ROW;
            return;
        }
        tags.forEach(tag => {
            tbody.appendChild(renderTopicTagRow(tag));
            markTopicTagged(tag.text);
        });
    } catch (e) {
        console.error('[fbgroups] loadTopicTags failed', e);
    }
}

function initTopicTagDelete() {
    document.addEventListener('click', async (e) => {
        const btn = e.target.closest('.fbtopic-delete-btn');
        if (!btn) return;
        const row = btn.closest('tr');
        const id = row?.dataset.id;
        if (!id) return;

        btn.disabled = true;
        try {
            await deleteFbTopicTag(id);
            const text = row.querySelector('td')?.textContent;
            row.remove();
            if (text) unmarkTopicTagged(text);
            const tbody = document.getElementById('fbTopicTagsTableBody');
            if (tbody && !tbody.querySelector('tr')) {
                tbody.innerHTML = TOPIC_TAGS_EMPTY_ROW;
            }
        } catch (err) {
            console.error('[fbgroups] delete topic tag failed', err);
            alert('Ошибка удаления');
            btn.disabled = false;
        }
    });
}

// ---- Row rendering ----

function renderPostRow(post) {
    const tr = document.createElement('tr');
    if (post.deleted) tr.classList.add('fbpost-deleted-row');
    const groupBadgeCls = 'fbgroup-badge' + (post.preferredGroup ? ' preferred-badge' : '');
    const authorBadgeCls = 'fbauthor-badge' + (post.preferredAuthor ? ' preferred-badge' : '');
    const pending = !!post.translateTaskId;
    const deleteBtn = post.deleted ? '' : `<button type="button" class="btn btn-sm btn-link p-0 me-1 text-danger fbpost-delete-btn" title="Удалить"><i class="bi bi-trash"></i></button>`;
    tr.innerHTML = `
        <td class="small text-muted">
            <span>${escapeHtml(String(post.id ?? ''))}</span>
            <div class="text-nowrap" title="Facebook post id">${escapeHtml(post.externalPostId ?? '')}</div>
        </td>
        <td class="fbgroup-author-cell">
            <div class="fbgroup-author-cell-inner">
                <div class="clickable-fbgroup" data-group="${escapeAttr(post.groupName ?? '')}">
                    <span class="${groupBadgeCls}">${escapeHtml(post.groupName ?? '')}</span>
                    ${post.groupUrl ? `<a href="${escapeAttr(post.groupUrl)}" target="_blank" rel="noopener" class="ms-1 text-decoration-none" title="Open group"><i class="bi bi-box-arrow-up-right"></i></a>` : ''}
                </div>
                <div class="clickable-fbauthor" data-author="${escapeAttr(post.author ?? '')}">
                    <span class="${authorBadgeCls}">${escapeHtml(post.author ?? '')}</span>
                    ${post.authorUrl ? `<a href="${escapeAttr(post.authorUrl)}" target="_blank" rel="noopener" class="ms-1 text-decoration-none" title="Open author"><i class="bi bi-box-arrow-up-right"></i></a>` : ''}
                </div>
            </div>
        </td>
        <td class="fbpost-text-cell" style="max-width: 420px; white-space: pre-wrap;" data-id="${post.id}"${pending ? ` data-task-id="${escapeAttr(post.translateTaskId)}"` : ''}>
            <button type="button" class="btn btn-sm btn-link p-0 me-1 fbpost-translate-btn" title="Перевести на русский"${pending ? ' disabled' : ''}><i class="${pending ? 'spinner-border spinner-border-sm' : 'bi bi-translate'}"></i></button>${deleteBtn}<span class="fbpost-text">${escapeHtml((post.translatedText ?? post.text) ?? '')}</span>
        </td>
        <td class="fbpost-summary-cell" data-id="${post.id}">
            <div class="fbpost-summary-cell-inner">
                <span class="small text-muted">${escapeHtml(post.postedAtText ?? '—')}</span>
                <div class="fbpost-widgets-row">
                    ${summaryWidgetHtml({summaryText: post.summaryText, summaryQueued: post.summaryQueued, summaryError: post.summaryError, postText: post.translatedText ?? post.text})}
                    ${relevanceWidgetHtml({relevanceScore: post.relevanceScore, relevanceReason: post.relevanceReason, relevanceQueued: post.relevanceQueued, relevanceError: post.relevanceError})}
                </div>
            </div>
        </td>
        <td class="small text-muted">${escapeHtml(post.scrapedAt ?? '')}</td>
        <td class="text-end">${post.postUrl ? `<a href="${escapeAttr(post.postUrl)}" target="_blank" rel="noopener" class="btn btn-sm btn-outline-secondary"><i class="bi bi-box-arrow-up-right"></i></a>` : ''}</td>
    `;
    return tr;
}

// ---- Infinite scroll ----

let scrollState = {page: 0, totalPages: 1, loading: false};

function currentHours() {
    return document.getElementById('hoursInput')?.value || '24';
}

function currentShowDeleted() {
    return document.getElementById('showDeletedCheckbox')?.checked ?? false;
}

function currentRelevanceFilterEnabled() {
    return document.getElementById('relevanceFilterEnabledCheckbox')?.checked ?? false;
}

function currentRelevanceFilterMinScore() {
    return document.getElementById('relevanceFilterMinScoreInput')?.value || '0';
}

function updateScrollStatus() {
    const el = document.getElementById('infiniteScrollStatus');
    if (!el) return;
    if (scrollState.loading) {
        el.textContent = 'Loading more posts…';
        el.style.display = 'block';
    } else {
        el.style.display = 'none';
        el.textContent = '';
    }
}

function initScrollStateFromDom() {
    const container = document.getElementById('fbPostsTable');
    if (!container) return;
    scrollState = {
        page: parseInt(container.dataset.currentPage ?? '0', 10) || 0,
        totalPages: parseInt(container.dataset.totalPages ?? '1', 10) || 1,
        loading: false
    };
}

async function loadMoreFbPostsIfNeeded() {
    if (scrollState.loading) return;
    if (scrollState.page + 1 >= scrollState.totalPages) return;
    if (!isScrolledPast(document.getElementById('fbPostsTable'))) return;

    scrollState.loading = true;
    updateScrollStatus();
    const nextPage = scrollState.page + 1;
    try {
        const url = new URL('/api/fbgroups/page', window.location.origin);
        url.searchParams.set('page', String(nextPage));
        url.searchParams.set('hours', currentHours());
        url.searchParams.set('showDeleted', String(currentShowDeleted()));
        url.searchParams.set('relevanceFilterEnabled', String(currentRelevanceFilterEnabled()));
        url.searchParams.set('relevanceFilterMinScore', currentRelevanceFilterMinScore());
        const resp = await apiFetch(url.toString());
        if (!resp.ok) return;
        const data = await resp.json();

        const tbody = document.getElementById('fbPostsTableBody');
        data.content.forEach(post => tbody.appendChild(renderPostRow(post)));
        restorePendingTranslations(tbody);
        restorePendingSummaries(tbody);
        restorePendingRelevance(tbody);

        scrollState.page = nextPage;
        scrollState.totalPages = data.totalPages;
    } catch (e) {
        console.error('[fbgroups] loadMoreFbPostsIfNeeded failed', e);
    } finally {
        scrollState.loading = false;
        updateScrollStatus();
    }
}

function initInfiniteScroll() {
    initScrollStateFromDom();
    const container = document.getElementById('fbPostsTable');
    container?.addEventListener('scroll', loadMoreFbPostsIfNeeded);
}

function showLoadingPanel() {
    const panel = document.getElementById('loadingPanel');
    if (panel) panel.style.display = 'flex';
}

function hideLoadingPanel() {
    const panel = document.getElementById('loadingPanel');
    if (panel) panel.style.display = 'none';
}

// Full reset of the posts table (filters changed) — always starts from page 0 and re-arms
// infinite scroll from there, same shape as api.js's refreshVacanciesTable().
async function refreshFbPostsTable() {
    showLoadingPanel();
    try {
        const url = new URL('/api/fbgroups/page', window.location.origin);
        url.searchParams.set('page', '0');
        url.searchParams.set('hours', currentHours());
        url.searchParams.set('showDeleted', String(currentShowDeleted()));
        url.searchParams.set('relevanceFilterEnabled', String(currentRelevanceFilterEnabled()));
        url.searchParams.set('relevanceFilterMinScore', currentRelevanceFilterMinScore());
        const resp = await apiFetch(url.toString());
        if (!resp.ok) return;
        const data = await resp.json();

        const tbody = document.getElementById('fbPostsTableBody');
        tbody.innerHTML = '';
        if (data.content.length === 0) {
            const tr = document.createElement('tr');
            tr.innerHTML = `<td colspan="6" class="text-center text-muted py-4">No posts match the current filters</td>`;
            tbody.appendChild(tr);
        } else {
            data.content.forEach(post => tbody.appendChild(renderPostRow(post)));
            restorePendingTranslations(tbody);
            restorePendingSummaries(tbody);
            restorePendingRelevance(tbody);
        }

        const statsEl = document.getElementById('fbPostsStats');
        if (statsEl) {
            statsEl.innerHTML = `Showing <strong>${data.content.length}</strong> of <strong>${data.totalElements}</strong> posts`;
        }

        scrollState = {page: 0, totalPages: data.totalPages, loading: false};
        updateScrollStatus();
    } catch (e) {
        console.error('[fbgroups] refreshFbPostsTable failed', e);
    } finally {
        hideLoadingPanel();
    }
}

document.addEventListener('DOMContentLoaded', () => {
    initGroupsFilter();
    initAuthorsFilter();
    initFilterPopups();
    initInfiniteScroll();
    initTranslate();
    initSummarize();
    initRelevance();
    initDelete();
    initShowDeletedToggle();
    initRelevanceFilterToggle();
    initTopicTagDelete();
    restorePendingTranslations(document);
    restorePendingSummaries(document);
    restorePendingRelevance(document);
    loadTopicTags();
    pollFbQueueStatus();
    setInterval(pollFbQueueStatus, 3000);

    document.addEventListener('filterChanged', () => {
        refreshFbPostsTable();
    });
});
