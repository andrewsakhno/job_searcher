// App-wide "AI assistant" corner widget — walks DRAFT knowledge-bank entries (the CV-match
// "interview me about this skill" widget's raw notes, see cv-match.js) through a
// KnowledgeBankDialogueService dialogue one at a time. Persistent across every page (no shared
// Thymeleaf layout exists, so this module is imported individually on each real page template).
//
// Each turn is its own enqueue+poll round-trip riding the same shared rate-limited LLM queue as
// CV-match/CV-generate/etc, so a turn can take minutes — the panel shows an explicit "thinking"
// state rather than a bare spinner. Nothing is ever written to the knowledge bank as a confirmed
// fact except via the candidate's explicit Save click.

import { getPendingKnowledgeBankDrafts, enqueueKbDialogueTurn, confirmKbDialogueDraft, skipKbDialogueDraft, pollGeminiRequest } from './api.js';
import { escapeHtml } from './utils.js';

const POLL_TURN_OPTS = { intervalMs: 3000, timeoutMs: 15 * 60 * 1000 };
const BADGE_POLL_INTERVAL_MS = 25000;
const PANEL_STATE_KEY = 'aiAssistantPanelState';
const PANEL_MIN_WIDTH = 280;
const PANEL_MIN_HEIGHT = 300;

let panelEl = null;
let toggleBtn = null;
let badgeEl = null;
let currentEntry = null; // {id, project, skill, description}
let queue = [];
let busy = false;

function bubble(align, headerHtml, bodyHtml) {
    const bot = align === 'bot';
    return `<div class="d-flex ${bot ? '' : 'justify-content-end'} mb-2">
        <div class="p-2 px-3 rounded-3 ${bot ? 'bg-light border' : 'bg-primary text-white'}" style="max-width:88%">
            ${headerHtml ? `<div class="small ${bot ? 'text-muted' : 'text-white-50'} mb-1">${headerHtml}</div>` : ''}
            <div class="small" style="white-space:pre-wrap">${bodyHtml}</div>
        </div>
    </div>`;
}

// Injected rather than added to vacancies.css: this widget is mounted on every page (see the
// module docblock) but vacancies.css is only linked from vacancies.html, so a stylesheet class
// wouldn't reliably apply everywhere the panel can open.
function injectStyles() {
    const style = document.createElement('style');
    style.textContent = `
        .kb-picker-pill {
            display: inline-flex;
            align-items: center;
            padding: 4px 10px;
            background: #0d6efd;
            color: #fff;
            border-radius: 999px;
            font-size: 0.75rem;
            font-weight: 500;
            cursor: pointer;
            user-select: none;
        }
        .kb-picker-pill:hover { background: #0b5ed7; }
        .kb-picker-pill.kb-picker-pill-in-progress { background: #fd7e14; }
        .kb-picker-pill.kb-picker-pill-in-progress:hover { background: #dc6803; }
        #aiAssistantPanel .card-header { cursor: move; touch-action: none; }
        .ai-assistant-resize-handle {
            position: absolute;
            right: 0;
            bottom: 0;
            width: 16px;
            height: 16px;
            cursor: nwse-resize;
            touch-action: none;
            background: linear-gradient(135deg, transparent 50%, rgba(0,0,0,.25) 50%);
        }
    `;
    document.head.appendChild(style);
}

function loadPanelState() {
    try {
        const raw = localStorage.getItem(PANEL_STATE_KEY);
        return raw ? JSON.parse(raw) : null;
    } catch (e) {
        return null;
    }
}

// Called while the panel is still visible (getBoundingClientRect is 0x0 once display:none applies).
function savePanelState() {
    if (!panelEl || panelEl.classList.contains('d-none')) return;
    const rect = panelEl.getBoundingClientRect();
    try {
        localStorage.setItem(PANEL_STATE_KEY, JSON.stringify({
            left: rect.left, top: rect.top, width: rect.width, height: rect.height
        }));
    } catch (e) {
        // storage unavailable (private mode, quota) — position just won't persist
    }
}

function applyPanelState(state) {
    if (!state) return;
    const width = Math.min(Math.max(state.width, PANEL_MIN_WIDTH), window.innerWidth - 8);
    const height = Math.min(Math.max(state.height, PANEL_MIN_HEIGHT), window.innerHeight - 8);
    const left = Math.min(Math.max(state.left, 0), window.innerWidth - width);
    const top = Math.min(Math.max(state.top, 0), window.innerHeight - height);
    panelEl.style.left = left + 'px';
    panelEl.style.top = top + 'px';
    panelEl.style.width = width + 'px';
    panelEl.style.height = height + 'px';
    panelEl.style.right = 'auto';
    panelEl.style.bottom = 'auto';
}

// Pins the panel's current on-screen box as explicit left/top/width/height, replacing the
// default bottom/right-anchored CSS — needed once so drag/resize deltas apply cleanly.
function pinPanelBox() {
    const rect = panelEl.getBoundingClientRect();
    panelEl.style.left = rect.left + 'px';
    panelEl.style.top = rect.top + 'px';
    panelEl.style.width = rect.width + 'px';
    panelEl.style.height = rect.height + 'px';
    panelEl.style.right = 'auto';
    panelEl.style.bottom = 'auto';
    return rect;
}

function makeDraggable(handleEl) {
    let dragging = false;
    let startX, startY, startLeft, startTop;
    handleEl.addEventListener('pointerdown', (e) => {
        if (e.target.closest('#aiAssistantClose')) return;
        dragging = true;
        const rect = pinPanelBox();
        startX = e.clientX;
        startY = e.clientY;
        startLeft = rect.left;
        startTop = rect.top;
        handleEl.setPointerCapture(e.pointerId);
        e.preventDefault();
    });
    handleEl.addEventListener('pointermove', (e) => {
        if (!dragging) return;
        const rect = panelEl.getBoundingClientRect();
        const newLeft = Math.min(Math.max(startLeft + (e.clientX - startX), 0), window.innerWidth - rect.width);
        const newTop = Math.min(Math.max(startTop + (e.clientY - startY), 0), window.innerHeight - rect.height);
        panelEl.style.left = newLeft + 'px';
        panelEl.style.top = newTop + 'px';
    });
    const stop = (e) => {
        if (!dragging) return;
        dragging = false;
        try { handleEl.releasePointerCapture(e.pointerId); } catch (err) { /* already released */ }
    };
    handleEl.addEventListener('pointerup', stop);
    handleEl.addEventListener('pointercancel', stop);
}

function makeResizable(handleEl) {
    let resizing = false;
    let startX, startY, startWidth, startHeight;
    handleEl.addEventListener('pointerdown', (e) => {
        resizing = true;
        const rect = pinPanelBox();
        startX = e.clientX;
        startY = e.clientY;
        startWidth = rect.width;
        startHeight = rect.height;
        handleEl.setPointerCapture(e.pointerId);
        e.preventDefault();
        e.stopPropagation();
    });
    handleEl.addEventListener('pointermove', (e) => {
        if (!resizing) return;
        const rect = panelEl.getBoundingClientRect();
        const newWidth = Math.min(Math.max(startWidth + (e.clientX - startX), PANEL_MIN_WIDTH), window.innerWidth - rect.left);
        const newHeight = Math.min(Math.max(startHeight + (e.clientY - startY), PANEL_MIN_HEIGHT), window.innerHeight - rect.top);
        panelEl.style.width = newWidth + 'px';
        panelEl.style.height = newHeight + 'px';
    });
    const stop = (e) => {
        if (!resizing) return;
        resizing = false;
        try { handleEl.releasePointerCapture(e.pointerId); } catch (err) { /* already released */ }
    };
    handleEl.addEventListener('pointerup', stop);
    handleEl.addEventListener('pointercancel', stop);
}

function buildWidget() {
    injectStyles();
    toggleBtn = document.createElement('button');
    toggleBtn.type = 'button';
    toggleBtn.className = 'btn btn-primary rounded-circle position-fixed d-flex align-items-center justify-content-center';
    toggleBtn.style.cssText = 'bottom:1rem;right:1rem;width:56px;height:56px;z-index:1050;box-shadow:0 2px 8px rgba(0,0,0,.3)';
    toggleBtn.innerHTML = '<i class="bi bi-robot fs-4"></i><span id="aiAssistantBadge" class="badge bg-danger rounded-pill position-absolute d-none" style="top:-4px;right:-4px">0</span>';
    document.body.appendChild(toggleBtn);
    badgeEl = toggleBtn.querySelector('#aiAssistantBadge');

    panelEl = document.createElement('div');
    panelEl.id = 'aiAssistantPanel';
    panelEl.className = 'card position-fixed d-none';
    panelEl.style.cssText = 'bottom:5rem;right:1rem;width:360px;max-width:92vw;height:480px;max-height:75vh;z-index:1050;box-shadow:0 4px 16px rgba(0,0,0,.35)';
    panelEl.innerHTML = `
        <div class="card-header d-flex justify-content-between align-items-center py-2">
            <span class="small fw-semibold"><i class="bi bi-robot"></i> AI assistant</span>
            <button type="button" class="btn-close btn-sm" id="aiAssistantClose"></button>
        </div>
        <div class="card-body d-flex flex-column p-2" style="overflow:hidden">
            <div id="aiAssistantThread" class="flex-grow-1 overflow-auto mb-2 px-1"></div>
            <div id="aiAssistantFooter"></div>
        </div>
        <div class="ai-assistant-resize-handle" title="Изменить размер"></div>`;
    document.body.appendChild(panelEl);
    applyPanelState(loadPanelState());
    makeDraggable(panelEl.querySelector('.card-header'));
    makeResizable(panelEl.querySelector('.ai-assistant-resize-handle'));

    toggleBtn.addEventListener('click', () => panelEl.classList.contains('d-none') ? openPanel() : closePanel());
    panelEl.querySelector('#aiAssistantClose').addEventListener('click', closePanel);
}

function openPanel() {
    panelEl.classList.remove('d-none');
    if (!currentEntry) loadNextDraft();
}

function closePanel() {
    // Snooze semantics: closing mid-dialogue leaves the entry DRAFT server-side, picked up again
    // next time the panel opens — no explicit "pause" call needed.
    savePanelState();
    panelEl.classList.add('d-none');
}

function thread() {
    return panelEl.querySelector('#aiAssistantThread');
}

function footer() {
    return panelEl.querySelector('#aiAssistantFooter');
}

function appendBubble(align, headerHtml, bodyHtml) {
    thread().insertAdjacentHTML('beforeend', bubble(align, headerHtml, bodyHtml));
    thread().scrollTop = thread().scrollHeight;
}

function renderThinking() {
    footer().innerHTML = `<div class="text-muted small"><span class="spinner-border spinner-border-sm me-1"></span>
        думаю… это может занять пару минут (общая очередь LLM-запросов)</div>`;
}

function renderIdle(message) {
    footer().innerHTML = `<div class="text-muted small text-center py-3">${escapeHtml(message)}</div>`;
}

async function refreshBadge() {
    try {
        const data = await getPendingKnowledgeBankDrafts();
        const count = data.count || 0;
        if (count > 0) {
            badgeEl.textContent = String(count);
            badgeEl.classList.remove('d-none');
        } else {
            badgeEl.classList.add('d-none');
        }
    } catch (e) {
        // transient — retry next poll
    }
}

async function loadNextDraft() {
    thread().innerHTML = '';
    currentEntry = null;
    renderIdle('Загружаю очередь…');
    try {
        const data = await getPendingKnowledgeBankDrafts();
        queue = data.drafts || [];
        if (queue.length === 0) {
            renderIdle('Все черновики обработаны — новых вопросов пока нет.');
        } else if (queue.length === 1) {
            await openEntry(queue[0]);
        } else {
            renderPicker();
        }
    } catch (e) {
        renderIdle('Не удалось загрузить очередь. Попробуйте позже.');
    }
}

// More than one draft pending — ask which skill to start with (or continue with, after a
// dialogue finishes) instead of silently always picking the first one in the queue.
function renderPicker() {
    thread().innerHTML = '';
    footer().innerHTML = `
        <div class="text-muted small mb-2">С какого скилла начнём?</div>
        <div id="aiAssistantPicker" class="d-flex flex-wrap gap-1"></div>`;
    const picker = footer().querySelector('#aiAssistantPicker');
    picker.innerHTML = queue.map((entry, i) => {
        const label = [entry.project, entry.skill].filter(Boolean).join(' · ') || `Вопрос ${i + 1}`;
        // IN_PROGRESS = an unfinished chat (at least one question already asked) — highlighted so it's
        // obviously distinct from a not-yet-started DRAFT in the picker.
        const inProgress = entry.status === 'IN_PROGRESS';
        const cls = 'kb-picker-pill' + (inProgress ? ' kb-picker-pill-in-progress' : '');
        const title = inProgress ? ' title="Диалог не завершён — продолжить"' : '';
        return `<span class="${cls}" data-idx="${i}"${title}>${escapeHtml(label)}</span>`;
    }).join('');
    picker.addEventListener('click', (e) => {
        const pill = e.target.closest('.kb-picker-pill');
        if (!pill) return;
        openEntry(queue[Number(pill.dataset.idx)]);
    });
}

function parseTranscript(json) {
    if (!json) return [];
    try {
        const arr = JSON.parse(json);
        return Array.isArray(arr) ? arr : [];
    } catch (e) {
        return [];
    }
}

async function openEntry(entry) {
    currentEntry = entry;
    thread().innerHTML = '';
    appendBubble('me', `${escapeHtml(entry.project)} · ${escapeHtml(entry.skill)}`, escapeHtml(entry.description));
    const transcript = parseTranscript(entry.dialogueTranscript);
    if (transcript.length === 0) {
        await sendTurn(null, false);
        return;
    }
    // Resuming an IN_PROGRESS chat: replay what was already said instead of asking the model for a
    // fresh question against the same context — which used to just re-roll a (possibly duplicate)
    // question every time the panel was reopened mid-dialogue.
    for (const turn of transcript) {
        appendBubble(turn.role === 'bot' ? 'bot' : 'me', '', turn.skipped ? '<em>пропущено</em>' : escapeHtml(turn.text || ''));
    }
    if (transcript[transcript.length - 1].role === 'bot') {
        renderAnswerForm();
    } else {
        // Rare: the hard turn cap was hit right after the candidate's last answer, before a bot reply
        // was persisted — nudge the dialogue forward the same way a fresh draft starts.
        await sendTurn(null, false);
    }
}

async function sendTurn(answer, skipped) {
    if (!currentEntry || busy) return;
    busy = true;
    renderThinking();
    try {
        const resp = await enqueueKbDialogueTurn(currentEntry.id, answer, skipped);
        let id;
        if (resp.status === 409) {
            // A turn for this entry is already in flight server-side — most likely this panel's
            // in-memory state (currentEntry/busy) was reset by a page navigation while the previous
            // turn's LLM call was still running (this widget re-inits fresh on every page, see the
            // module docblock). The queue id is deterministic (KnowledgeBankDialogueService.queueId),
            // so resume polling the existing turn instead of surfacing a raw conflict error.
            id = `kb-dialogue-${currentEntry.id}`;
        } else if (!resp.ok) {
            const body = await resp.json().catch(() => ({}));
            throw new Error(body.error || 'Status ' + resp.status);
        } else {
            ({ id } = await resp.json());
        }
        const result = await pollGeminiRequest(`/api/knowledge-bank/dialogue/poll/${encodeURIComponent(id)}`, POLL_TURN_OPTS);
        if (result.status === 'NEEDS_INPUT') {
            appendBubble('bot', '', escapeHtml(result.question || ''));
            renderAnswerForm();
        } else if (result.status === 'DONE') {
            renderSufficient(result.summary || '');
        } else {
            renderIdle('Диалог прервался с ошибкой: ' + (result.error || 'unknown'));
        }
    } catch (e) {
        renderIdle('Ошибка: ' + e.message);
    } finally {
        busy = false;
    }
}

function renderAnswerForm() {
    footer().innerHTML = `
        <div class="input-group input-group-sm">
            <textarea class="form-control" id="aiAssistantAnswer" rows="2" placeholder="Ваш ответ…"></textarea>
        </div>
        <div class="d-flex justify-content-between gap-1 mt-2">
            <button type="button" class="btn btn-sm btn-outline-secondary" id="aiAssistantSkip">Не знаю / пропустить</button>
            <button type="button" class="btn btn-sm btn-primary" id="aiAssistantSend">Отправить</button>
        </div>
        <div class="d-flex justify-content-end mt-1">
            <button type="button" class="btn btn-sm btn-link text-danger text-decoration-none py-0" id="aiAssistantSkipEntry">Пропустить совсем</button>
        </div>`;
    const answerBox = footer().querySelector('#aiAssistantAnswer');
    const send = () => {
        const val = answerBox.value.trim();
        if (!val) return;
        appendBubble('me', '', escapeHtml(val));
        sendTurn(val, false);
    };
    footer().querySelector('#aiAssistantSend').addEventListener('click', send);
    answerBox.addEventListener('keydown', (e) => {
        if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); send(); }
    });
    footer().querySelector('#aiAssistantSkip').addEventListener('click', () => {
        appendBubble('me', '', '<em>пропущено</em>');
        sendTurn(null, true);
    });
    // Distinct from the per-question skip above: this declines the whole (project, skill) interview,
    // marking the draft SKIPPED server-side so it leaves the queue for good — hence the confirmation.
    footer().querySelector('#aiAssistantSkipEntry').addEventListener('click', async () => {
        if (busy || !currentEntry) return;
        if (!confirm('Пропустить эту тему целиком? Черновик больше не появится в очереди.')) return;
        busy = true;
        try {
            const resp = await skipKbDialogueDraft(currentEntry.id);
            if (!resp.ok) throw new Error('Status ' + resp.status);
            appendBubble('me', '', '<em>вопрос пропущен целиком</em>');
            currentEntry = null;
            await refreshBadge();
            await loadNextDraft();
        } catch (e) {
            renderIdle('Не удалось пропустить: ' + e.message);
        } finally {
            busy = false;
        }
    });
    answerBox.focus();
}

function renderSufficient(summary) {
    appendBubble('bot', '', 'Понятно, думаю достаточно. Можно применить вывод ниже — или уточнить что-то ещё, и диалог продолжится.');
    footer().innerHTML = `
        <div class="d-flex align-items-start gap-1 mb-2">
            <span class="skill-filter-pill kb-summary-pill flex-grow-1" id="aiAssistantSummaryPill">${escapeHtml(summary)}</span>
            <button type="button" class="btn btn-sm btn-outline-secondary flex-shrink-0" id="aiAssistantEdit" title="Править"><i class="bi bi-pencil"></i></button>
        </div>
        <textarea class="form-control form-control-sm mb-2 d-none" id="aiAssistantSummary" rows="3">${escapeHtml(summary)}</textarea>
        <div class="d-flex justify-content-end mb-3">
            <button type="button" class="btn btn-sm btn-success" id="aiAssistantSave"><i class="bi bi-check2"></i> Use</button>
        </div>
        <div class="input-group input-group-sm">
            <textarea class="form-control" id="aiAssistantContinue" rows="2" placeholder="Уточнить ещё что-то…"></textarea>
        </div>
        <div class="d-flex justify-content-end mt-1">
            <button type="button" class="btn btn-sm btn-outline-primary" id="aiAssistantContinueBtn">Отправить</button>
        </div>`;
    const pillEl = footer().querySelector('#aiAssistantSummaryPill');
    const summaryBox = footer().querySelector('#aiAssistantSummary');
    footer().querySelector('#aiAssistantEdit').addEventListener('click', () => {
        pillEl.classList.add('d-none');
        summaryBox.classList.remove('d-none');
        summaryBox.focus();
    });
    footer().querySelector('#aiAssistantSave').addEventListener('click', async () => {
        const finalText = (summaryBox.classList.contains('d-none') ? pillEl.textContent : summaryBox.value).trim();
        if (!finalText) return;
        const saveBtn = footer().querySelector('#aiAssistantSave');
        saveBtn.disabled = true;
        try {
            const resp = await confirmKbDialogueDraft(currentEntry.id, finalText);
            if (!resp.ok) throw new Error('Status ' + resp.status);
            currentEntry = null;
            await refreshBadge();
            await loadNextDraft();
        } catch (e) {
            renderIdle('Не удалось сохранить: ' + e.message);
        }
    });
    // "Uточнить" continues the same server-side dialogue turn cycle as renderAnswerForm's send —
    // the backend has no separate "reopen" concept, a plain follow-up turn is enough to get another
    // question (NEEDS_INPUT) or a refined summary (DONE) back from the LLM.
    const continueBox = footer().querySelector('#aiAssistantContinue');
    const sendContinue = () => {
        const val = continueBox.value.trim();
        if (!val) return;
        appendBubble('me', '', escapeHtml(val));
        sendTurn(val, false);
    };
    footer().querySelector('#aiAssistantContinueBtn').addEventListener('click', sendContinue);
    continueBox.addEventListener('keydown', (e) => {
        if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); sendContinue(); }
    });
}

document.addEventListener('DOMContentLoaded', () => {
    buildWidget();
    refreshBadge();
    setInterval(refreshBadge, BADGE_POLL_INTERVAL_MS);
});
