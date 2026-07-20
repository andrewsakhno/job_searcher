// "Generate CV..." button on /vacancies (stats row, where the "Showing X of Y vacancies" label
// used to sit before it moved left) — manual analogue of the per-row Tailored CV button for a
// vacancy the app hasn't scraped: paste the vacancy description text by hand instead of picking
// an existing row, generate, preview the rendered CV, then download the PDF.
//
// Not tied to any jobId — POST /api/cv-generate/manual enqueues the same way as the per-row flow,
// but the DONE poll result carries {contentJson, html} directly (see
// CvGenerationService.enqueueManual); nothing is stored server-side. "Download PDF" re-renders on
// demand from that same contentJson via POST /api/cv-generate/manual/pdf.

import { requestCvGenerateManual, pollCvGenerate, downloadManualCvPdf } from './api.js';

const LANGUAGES = ['English', 'Polish', 'Russian', 'Ukrainian'];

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

function openInputModal() {
    const options = LANGUAGES.map((l, i) =>
        `<option value="${l}"${i === 0 ? ' selected' : ''}>${l}</option>`).join('');
    const el = buildModal('cvGenManualModal', `
        <div class="modal-dialog modal-lg">
            <div class="modal-content">
                <div class="modal-header">
                    <h5 class="modal-title">Generate CV from pasted vacancy text</h5>
                    <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                </div>
                <div class="modal-body">
                    <label class="form-label small mb-1" for="cvGenManualText">Vacancy description</label>
                    <textarea id="cvGenManualText" class="form-control" rows="12" placeholder="Paste the job description text here..."></textarea>
                    <div class="d-flex align-items-center gap-2 mt-2">
                        <label class="form-label small mb-0" for="cvGenManualLanguage">CV language</label>
                        <select id="cvGenManualLanguage" class="form-select form-select-sm" style="width:auto;">${options}</select>
                    </div>
                    <div id="cvGenManualError" class="alert alert-danger py-2 mt-2 d-none"></div>
                    <div id="cvGenManualPending" class="small text-muted mt-2 d-none">
                        <span class="spinner-border spinner-border-sm me-1"></span>
                        Generating — waits for the LLM rate-limit slot, this can take a few minutes.
                    </div>
                </div>
                <div class="modal-footer">
                    <button type="button" class="btn btn-secondary btn-sm" data-bs-dismiss="modal">Cancel</button>
                    <button type="button" class="btn btn-primary btn-sm" id="cvGenManualStartBtn">Generate</button>
                </div>
            </div>
        </div>`);
    const modal = new bootstrap.Modal(el);
    el.querySelector('#cvGenManualStartBtn').addEventListener('click', () => startGeneration(el, modal));
    el.addEventListener('hidden.bs.modal', () => el.remove());
    modal.show();
    return el;
}

async function startGeneration(el, modal) {
    const description = el.querySelector('#cvGenManualText').value.trim();
    const language = el.querySelector('#cvGenManualLanguage').value;
    const errorBox = el.querySelector('#cvGenManualError');
    errorBox.classList.add('d-none');
    if (!description) {
        errorBox.textContent = 'Paste the vacancy description text first.';
        errorBox.classList.remove('d-none');
        return;
    }
    const startBtn = el.querySelector('#cvGenManualStartBtn');
    startBtn.disabled = true;
    el.querySelector('#cvGenManualPending').classList.remove('d-none');
    try {
        const resp = await requestCvGenerateManual(description, language);
        const data = await resp.json().catch(() => ({}));
        if (!resp.ok) throw new Error(data.error || 'Status ' + resp.status);
        const result = await pollCvGenerate(data.id);
        if (result.status !== 'DONE') throw new Error(result.error || 'Generation failed');
        modal.hide();
        openPreviewModal(result.contentJson, result.html);
    } catch (err) {
        errorBox.textContent = err.message;
        errorBox.classList.remove('d-none');
    } finally {
        startBtn.disabled = false;
        el.querySelector('#cvGenManualPending').classList.add('d-none');
    }
}

function openPreviewModal(contentJson, html) {
    const el = buildModal('cvGenManualPreviewModal', `
        <div class="modal-dialog modal-xl modal-dialog-scrollable">
            <div class="modal-content" style="height:90vh">
                <div class="modal-header py-2">
                    <h5 class="modal-title">Generated CV</h5>
                    <button type="button" class="btn-close" data-bs-dismiss="modal"></button>
                </div>
                <div class="modal-body p-0">
                    <iframe id="cvGenManualPreviewFrame" style="width:100%;height:100%;border:0" title="CV preview"></iframe>
                </div>
                <div class="modal-footer py-2">
                    <button type="button" class="btn btn-success btn-sm" id="cvGenManualDownloadBtn">Download PDF</button>
                    <button type="button" class="btn btn-secondary btn-sm" data-bs-dismiss="modal">Close</button>
                </div>
            </div>
        </div>`);
    const modal = new bootstrap.Modal(el);
    el.querySelector('#cvGenManualPreviewFrame').srcdoc = html;
    const downloadBtn = el.querySelector('#cvGenManualDownloadBtn');
    downloadBtn.addEventListener('click', async () => {
        downloadBtn.disabled = true;
        try {
            const resp = await downloadManualCvPdf(contentJson);
            if (!resp.ok) throw new Error('Status ' + resp.status);
            const blob = await resp.blob();
            const disposition = resp.headers.get('Content-Disposition') || '';
            // Prefer the RFC 5987 filename*=UTF-8''... parameter (percent-encoded, unambiguous) over the
            // plain filename="..." one — Spring emits both, but the plain one is a quoted-printable
            // (=?UTF-8?Q?...?=) fallback for legacy user agents, not something meant to be read literally.
            const starMatch = disposition.match(/filename\*=UTF-8''([^;]+)/i);
            const plainMatch = disposition.match(/filename="?([^";]+)"?/i);
            const filename = starMatch ? decodeURIComponent(starMatch[1]) : (plainMatch ? plainMatch[1] : 'CV.pdf');
            const url = URL.createObjectURL(blob);
            const a = document.createElement('a');
            a.href = url;
            a.download = filename;
            document.body.appendChild(a);
            a.click();
            a.remove();
            URL.revokeObjectURL(url);
        } catch (err) {
            alert('Failed to download PDF: ' + err.message);
        } finally {
            downloadBtn.disabled = false;
        }
    });
    el.addEventListener('hidden.bs.modal', () => el.remove());
    modal.show();
}

document.getElementById('cvGenManualBtn')?.addEventListener('click', openInputModal);
