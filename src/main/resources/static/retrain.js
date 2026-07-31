// "Retrain" button on /vacancies — the LoRA fine-tuning workbench over /api/retrain/*.
// Trigger/wiring mirrors llm-queue.js (module-level lookup of the navbar button + click listener);
// the modal itself is built on demand and removed on hide, like cv-match.js's CV-match modal.
//
// Training examples are captured from the CV-match modal ("Сформировать данные для дообучения"),
// labeled here one by one (Gemini supplies the ideal answer), then exported and fed to the external
// training script by "Запустить дообучение".
//
// A training run lives on the server, not in this page: "Запустить дообучение" only launches it, and
// a single page-level poll of /api/retrain/status (llm-queue.js's setInterval idiom) drives both the
// navbar badge and — when it happens to be open — the modal's live stdout/stderr view. So the run is
// still visible after closing the modal, reloading, or opening the page in another tab.

import { escapeHtml } from './utils.js';
import {
    getRetrainExamples,
    getRetrainExample,
    labelRetrainExample,
    runRetrainExport,
    getRetrainStatus,
    getRetrainConfig,
    saveRetrainConfig
} from './api.js';

const openBtn = document.getElementById('retrainBtn');
const badge = document.getElementById('retrainBadge');

const POLL_INTERVAL_MS = 3000;

let pollTimer = null;
// True while the *modal* is showing a run the poll loop is following, so the flip to finished
// (final result, re-enabled button, reloaded table) fires exactly once and an idle modal is never
// touched by the poll.
let modalFollowingRun = false;
// Last live-output HTML written into #retrainRunResult — re-rendering identical markup every 3s
// would flicker and fight the user's scroll position.
let lastLiveHtml = '';

// Backend timestamps are LocalDateTime.toString() (no zone) — show them as-is, just readable.
function formatTs(ts) {
    if (!ts) return '—';
    return ts.replace('T', ' ').slice(0, 19);
}

function statusBadge(status) {
    const cls = status === 'LABELED' ? 'text-bg-success'
        : status === 'EXPORTED' ? 'text-bg-primary'
        : 'text-bg-secondary';
    return `<span class="badge ${cls}">${escapeHtml(status)}</span>`;
}

function actionCell(ex) {
    if (ex.status === 'CAPTURED') {
        return `<button type="button" class="btn btn-sm btn-outline-primary retrain-label-btn" data-id="${ex.id}">Получить эталон</button>`;
    }
    return `<button type="button" class="btn btn-sm btn-outline-secondary retrain-detail-btn" data-id="${ex.id}">Показать ответы</button>`;
}

// Each example renders as two <tr>s: the summary row and a hidden sibling that holds the
// bad-vs-ideal comparison panel, so expanding a row never disturbs the others.
function rowHtml(ex) {
    return `
        <tr data-row-id="${ex.id}">
            <td>${escapeHtml(ex.jobTitle || ex.jobId)}</td>
            <td>${statusBadge(ex.status)}</td>
            <td class="small text-muted">${escapeHtml(ex.badProvider || '—')} / ${escapeHtml(ex.badModel || '—')}</td>
            <td class="small text-muted">${formatTs(ex.createdAt)}</td>
            <td class="small text-muted">${formatTs(ex.labeledAt)}</td>
            <td class="text-end">${actionCell(ex)}</td>
        </tr>
        <tr class="retrain-detail-row d-none" data-detail-id="${ex.id}">
            <td colspan="6" class="bg-body-tertiary"></td>
        </tr>`;
}

const PRE_STYLE = 'max-height:260px;overflow:auto;white-space:pre-wrap;word-break:break-word;';

function detailHtml(d) {
    const ideal = d.idealResponseRaw
        ? `<pre class="small border rounded p-2 mb-0" style="${PRE_STYLE}">${escapeHtml(d.idealResponseRaw)}</pre>`
        : '<p class="text-muted small mb-0">Эталон ещё не получен</p>';
    const idealWho = d.idealProvider
        ? ` · ${escapeHtml(d.idealProvider)} / ${escapeHtml(d.idealModel || '—')}`
        : '';
    return `
        <div class="row g-3">
            <div class="col-md-6">
                <h6 class="text-danger mb-1 small">Плохой ответ · ${escapeHtml(d.badProvider || '—')} / ${escapeHtml(d.badModel || '—')}</h6>
                <pre class="small border rounded p-2 mb-0" style="${PRE_STYLE}">${escapeHtml(d.badResponseRaw || '')}</pre>
            </div>
            <div class="col-md-6">
                <h6 class="text-success mb-1 small">Эталонный ответ${idealWho}</h6>
                ${ideal}
            </div>
        </div>`;
}

function renderExamples(tbody, examples) {
    tbody.innerHTML = examples.length
        ? examples.map(rowHtml).join('')
        : '<tr><td colspan="6" class="text-muted small">Пока нет сохранённых примеров. Откройте CV match любой вакансии и нажмите «Сформировать данные для дообучения».</td></tr>';
}

async function loadExamples(tbody) {
    try {
        renderExamples(tbody, await getRetrainExamples());
    } catch (e) {
        tbody.innerHTML = `<tr><td colspan="6" class="text-danger small">Не удалось загрузить примеры: ${escapeHtml(e.message)}</td></tr>`;
    }
}

function showDetail(el, id, detail) {
    const detailRow = el.querySelector(`tr[data-detail-id="${id}"]`);
    if (!detailRow) return;
    detailRow.querySelector('td').innerHTML = detailHtml(detail);
    detailRow.classList.remove('d-none');
}

// Replaces just this example's summary row in place after labeling, so the rest of the table
// (and any other expanded detail panel) is left untouched.
function replaceRow(el, id, ex) {
    const row = el.querySelector(`tr[data-row-id="${id}"]`);
    if (!row) return;
    row.querySelector('td:nth-child(2)').innerHTML = statusBadge(ex.status);
    row.querySelector('td:nth-child(5)').textContent = formatTs(ex.labeledAt);
    row.querySelector('td:last-child').innerHTML = actionCell(ex);
}

// Shared by the live view (still running — no verdict to show yet) and the final result.
function outputBlocksHtml(status) {
    const block = (label, text) => text
        ? `<h6 class="small mb-1">${label}</h6><pre class="small border rounded p-2 mb-2" style="${PRE_STYLE}">${escapeHtml(text)}</pre>`
        : '';
    return block('stdout', status.stdout) + block('stderr', status.stderr);
}

function runResultHtml(result) {
    let head;
    if (result.error) {
        head = `<div class="alert alert-danger py-2 mb-2 small">Скрипт не запущен: ${escapeHtml(result.error)}</div>`;
    } else if (result.exitCode === 0) {
        head = `<div class="alert alert-success py-2 mb-2 small">Готово. Код выхода 0, экспортировано примеров: ${result.exampleCount}</div>`;
    } else {
        head = `<div class="alert alert-danger py-2 mb-2 small">Запуск завершился с ошибкой. Код выхода ${result.exitCode}, примеров: ${result.exampleCount}. Строки остались LABELED — можно повторить.</div>`;
    }
    return head + outputBlocksHtml(result);
}

// startedAt/finishedAt are Instants (UTC), unlike the LocalDateTime strings elsewhere in this file —
// let the browser put them back into local time.
function formatInstant(ts) {
    if (!ts) return '—';
    const d = new Date(ts);
    return isNaN(d.getTime()) ? ts : d.toLocaleString();
}

// Applies one poll result to an open modal. Idle modal + no run being followed => left alone.
function applyStatusToModal(el, status) {
    const runBtn = el.querySelector('#retrainRunBtn');
    if (!runBtn) return;
    const runSpinner = el.querySelector('#retrainRunSpinner');
    const runStatus = el.querySelector('#retrainRunStatus');
    const runResult = el.querySelector('#retrainRunResult');

    if (status.running) {
        modalFollowingRun = true;
        runBtn.disabled = true;
        runSpinner.classList.remove('d-none');
        runStatus.textContent = `Обучение уже выполняется (запущено ${formatInstant(status.startedAt)})…`;
        runStatus.className = 'small text-warning';

        const html = outputBlocksHtml(status);
        if (html !== lastLiveHtml) {
            lastLiveHtml = html;
            runResult.innerHTML = html;
            // Follow the tail — the log only ever grows and the interesting part is the end.
            runResult.querySelectorAll('pre').forEach(pre => { pre.scrollTop = pre.scrollHeight; });
        }
        return;
    }

    if (!modalFollowingRun) return;

    modalFollowingRun = false;
    lastLiveHtml = '';
    runSpinner.classList.add('d-none');
    runBtn.disabled = false;
    runStatus.textContent = '';
    runStatus.className = 'small text-muted';
    runResult.innerHTML = runResultHtml(status);
    loadExamples(el.querySelector('#retrainExamplesBody'));
}

async function pollStatus() {
    let status;
    try {
        status = await getRetrainStatus();
    } catch (e) {
        return; // ignore transient polling failures, as llm-queue.js does
    }
    if (badge) {
        badge.classList.toggle('d-none', !status.running);
        badge.textContent = status.running ? 'идёт' : '';
    }

    const el = document.getElementById('retrainModal');
    if (el) applyStatusToModal(el, status);
}

function buildModal() {
    const existing = document.getElementById('retrainModal');
    if (existing) existing.remove();

    const el = document.createElement('div');
    el.className = 'modal fade';
    el.id = 'retrainModal';
    el.setAttribute('tabindex', '-1');
    el.innerHTML = `
        <div class="modal-dialog modal-xl">
            <div class="modal-content">
                <div class="modal-header">
                    <h5 class="modal-title">Retrain — данные для дообучения</h5>
                    <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                </div>
                <div class="modal-body">
                    <div class="table-responsive" style="max-height: 420px; overflow-y: auto;">
                        <table class="table table-sm align-middle mb-0">
                            <thead class="sticky-top bg-body">
                                <tr>
                                    <th>Вакансия</th>
                                    <th>Статус</th>
                                    <th>Провайдер / модель</th>
                                    <th>Создано</th>
                                    <th>Эталон получен</th>
                                    <th></th>
                                </tr>
                            </thead>
                            <tbody id="retrainExamplesBody">
                                <tr><td colspan="6" class="text-muted small">Загрузка…</td></tr>
                            </tbody>
                        </table>
                    </div>
                    <hr>
                    <h6 class="small">Настройки обучения</h6>
                    <div class="row g-2 align-items-end">
                        <div class="col-md-5">
                            <label class="form-label small mb-1" for="retrainScriptPath">Путь к скрипту</label>
                            <input type="text" class="form-control form-control-sm" id="retrainScriptPath" placeholder="/opt/retrain/train.sh">
                        </div>
                        <div class="col-md-5">
                            <label class="form-label small mb-1" for="retrainOutputPath">Каталог результата</label>
                            <input type="text" class="form-control form-control-sm" id="retrainOutputPath" placeholder="./retrain-output">
                        </div>
                        <div class="col-md-2">
                            <button type="button" class="btn btn-sm btn-outline-secondary w-100" id="retrainConfigSaveBtn">Сохранить</button>
                        </div>
                    </div>
                    <span id="retrainConfigStatus" class="small text-muted"></span>
                    <hr>
                    <div class="d-flex align-items-center gap-2">
                        <button type="button" class="btn btn-sm btn-primary" id="retrainRunBtn">
                            <span id="retrainRunSpinner" class="spinner-border spinner-border-sm d-none me-1"></span>
                            Запустить дообучение
                        </button>
                        <span id="retrainRunStatus" class="small text-muted">Экспортирует все LABELED примеры и запускает скрипт обучения. Это может занять до 30 минут — окно можно закрыть, запуск продолжится на сервере.</span>
                    </div>
                    <div id="retrainRunResult" class="mt-2"></div>
                </div>
                <div class="modal-footer">
                    <button type="button" class="btn btn-secondary" data-bs-dismiss="modal">Close</button>
                </div>
            </div>
        </div>`;
    document.body.appendChild(el);
    return el;
}

async function openModal() {
    const el = buildModal();
    const modal = new bootstrap.Modal(el);
    const tbody = el.querySelector('#retrainExamplesBody');
    const scriptInput = el.querySelector('#retrainScriptPath');
    const outputInput = el.querySelector('#retrainOutputPath');
    const configStatus = el.querySelector('#retrainConfigStatus');
    const runBtn = el.querySelector('#retrainRunBtn');
    const runSpinner = el.querySelector('#retrainRunSpinner');
    const runStatus = el.querySelector('#retrainRunStatus');
    const runResult = el.querySelector('#retrainRunResult');

    el.addEventListener('hidden.bs.modal', () => {
        modalFollowingRun = false;
        lastLiveHtml = '';
        el.remove();
    });
    modal.show();

    loadExamples(tbody);

    // Don't make the user wait a poll tick to learn a run is already in flight.
    getRetrainStatus().then(status => {
        if (status.running) {
            applyStatusToModal(el, status);
        } else if (status.startedAt) {
            // The last finished run stays inspectable until the next one starts.
            runResult.innerHTML = runResultHtml(status);
        }
    }).catch(() => { /* the poll loop will catch up */ });

    try {
        const cfg = await getRetrainConfig();
        scriptInput.value = cfg.scriptPath || '';
        outputInput.value = cfg.outputPath || '';
    } catch (e) {
        configStatus.textContent = 'Не удалось загрузить настройки: ' + e.message;
        configStatus.className = 'small text-danger';
    }

    el.querySelector('#retrainConfigSaveBtn').addEventListener('click', async (e) => {
        const btn = e.currentTarget;
        btn.disabled = true;
        try {
            const resp = await saveRetrainConfig(scriptInput.value.trim(), outputInput.value.trim());
            if (!resp.ok) throw new Error('Status ' + resp.status);
            configStatus.textContent = 'Сохранено';
            configStatus.className = 'small text-success';
        } catch (err) {
            configStatus.textContent = 'Не удалось сохранить: ' + err.message;
            configStatus.className = 'small text-danger';
        } finally {
            btn.disabled = false;
        }
    });

    // Labeling is a synchronous multi-second call — spin on the row's own button, never poll.
    el.addEventListener('click', async (e) => {
        const labelBtn = e.target.closest('.retrain-label-btn');
        if (labelBtn) {
            const id = labelBtn.dataset.id;
            labelBtn.disabled = true;
            labelBtn.innerHTML = '<span class="spinner-border spinner-border-sm me-1"></span>Запрос эталона…';
            try {
                const detail = await labelRetrainExample(id);
                replaceRow(el, id, detail);
                showDetail(el, id, detail);
            } catch (err) {
                labelBtn.disabled = false;
                labelBtn.textContent = 'Получить эталон';
                alert('Не удалось получить эталонный ответ: ' + err.message);
            }
            return;
        }

        const detailBtn = e.target.closest('.retrain-detail-btn');
        if (detailBtn) {
            const id = detailBtn.dataset.id;
            const detailRow = el.querySelector(`tr[data-detail-id="${id}"]`);
            if (detailRow && !detailRow.classList.contains('d-none')) {
                detailRow.classList.add('d-none');
                return;
            }
            detailBtn.disabled = true;
            try {
                showDetail(el, id, await getRetrainExample(id));
            } catch (err) {
                alert('Не удалось загрузить ответы: ' + err.message);
            } finally {
                detailBtn.disabled = false;
            }
        }
    });

    // Only launches the run; the poll loop is the single consumer of the status endpoint from here on,
    // so progress and the final verdict are rendered in exactly one place.
    runBtn.addEventListener('click', async () => {
        runBtn.disabled = true;
        runSpinner.classList.remove('d-none');
        runStatus.textContent = 'Экспорт и обучение запущены, это может занять до 30 минут…';
        runStatus.className = 'small text-warning';
        runResult.innerHTML = '';
        lastLiveHtml = '';
        try {
            const result = await runRetrainExport();
            if (result.started) {
                modalFollowingRun = true;
                pollStatus();
                return;
            }
            // Pre-flight failure: nothing was launched, so no poll would ever report it.
            runResult.innerHTML = runResultHtml(result);
        } catch (err) {
            runResult.innerHTML = `<div class="alert alert-danger py-2 mb-0 small">Не удалось запустить дообучение: ${escapeHtml(err.message)}</div>`;
        }
        runSpinner.classList.add('d-none');
        runBtn.disabled = false;
        runStatus.textContent = '';
        runStatus.className = 'small text-muted';
        loadExamples(tbody);
    });
}

if (openBtn) {
    openBtn.addEventListener('click', openModal);
    // Page-lifetime poll: it drives the navbar badge, so unlike llm-queue.js's popup-scoped timer it
    // must keep running whether or not the modal is open.
    pollStatus();
    pollTimer = setInterval(pollStatus, POLL_INTERVAL_MS);
}
