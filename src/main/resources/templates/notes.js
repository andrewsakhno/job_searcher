// Notes management

import { loadNotes as apiLoadNotes, saveNote, deleteNote, fetchTranslatePrompts, translateText } from './api.js';

const NOTES_PER_PAGE = 4;
let allNotes = [];
let notesPage = 0;
let notesPanelOpen = false;

export function initNotes() {
    document.getElementById('notesPanelToggle').addEventListener('click', () => {
        notesPanelOpen = !notesPanelOpen;
        const panel = document.getElementById('notesPanel');
        panel.style.display = notesPanelOpen ? 'block' : 'none';
        document.getElementById('notesPanelToggle').classList.toggle('panel-active', notesPanelOpen);
        if (notesPanelOpen) loadNotes();
    });

    document.getElementById('addNoteBtn').addEventListener('click', () => {
        saveCurrentNoteValues();
        allNotes.unshift({id: null, text: '', width: null, height: null});
        notesPage = 0;
        renderNotes();
    });

    document.getElementById('notesPrev').addEventListener('click', () => {
        saveCurrentNoteValues();
        notesPage--;
        renderNotes();
    });

    document.getElementById('notesNext').addEventListener('click', () => {
        saveCurrentNoteValues();
        notesPage++;
        renderNotes();
    });
}

function saveCurrentNoteValues() {
    document.querySelectorAll('.note-card').forEach(card => {
        if (card._noteRef) {
            card._noteRef.text = card.querySelector('textarea').value;
        }
    });
}

async function loadNotes() {
    try {
        allNotes = await apiLoadNotes();
        renderNotes();
    } catch (e) {
        console.error('Failed to load notes', e);
    }
}

function renderNotes() {
    const container = document.getElementById('notesContainer');
    const paginationEl = document.getElementById('notesPagination');
    container.innerHTML = '';

    const totalNotes = allNotes.length;
    const totalPages = Math.max(1, Math.ceil(totalNotes / NOTES_PER_PAGE));

    if (notesPage >= totalPages) notesPage = totalPages - 1;
    if (notesPage < 0) notesPage = 0;

    if (totalPages > 1) {
        paginationEl.classList.remove('d-none');
        paginationEl.classList.add('d-flex');
        document.getElementById('notesPrev').disabled = notesPage === 0;
        document.getElementById('notesNext').disabled = notesPage >= totalPages - 1;
        document.getElementById('notesPageInfo').textContent = (notesPage + 1) + ' / ' + totalPages;
    } else {
        paginationEl.classList.add('d-none');
        paginationEl.classList.remove('d-flex');
    }

    const start = notesPage * NOTES_PER_PAGE;
    allNotes.slice(start, start + NOTES_PER_PAGE).forEach(note => {
        container.appendChild(createNoteCard(note));
    });
}

function createNoteCard(note) {
    const div = document.createElement('div');
    div.className = 'note-card border rounded p-2 mb-2 bg-white';
    div._noteRef = note;

    const textarea = document.createElement('textarea');
    textarea.className = 'form-control mb-1';
    textarea.style.resize = 'both';
    textarea.style.width = note.width ? note.width + 'px' : '100%';
    textarea.style.height = note.height ? note.height + 'px' : '80px';
    textarea.value = note.text || '';
    textarea.placeholder = 'Введите заметку...';

    let resizeTimer = null;
    new ResizeObserver(() => {
        if (!note.id) return;
        clearTimeout(resizeTimer);
        resizeTimer = setTimeout(() => {
            saveNote(note.id, textarea.value, textarea.offsetWidth, textarea.offsetHeight);
        }, 400);
    }).observe(textarea);

    const okBtn = document.createElement('button');
    okBtn.className = 'btn btn-sm btn-success flex-fill note-btn';
    okBtn.textContent = 'ok';

    const translateBtn = document.createElement('button');
    translateBtn.className = 'btn btn-sm btn-primary flex-fill note-btn';
    translateBtn.textContent = 'translate';

    const delBtn = document.createElement('button');
    delBtn.className = 'btn btn-sm btn-danger flex-fill note-btn';
    delBtn.textContent = 'del';

    okBtn.addEventListener('click', async () => {
        const text = textarea.value;
        const width = textarea.offsetWidth;
        const height = textarea.offsetHeight;
        try {
            const resp = await saveNote(note.id, text, width, height);
            if (note.id === null && resp.ok) {
                const saved = await resp.json();
                note.id = saved.id;
            }
            note.text = text;
            note.width = width;
            note.height = height;
            okBtn.textContent = '✓';
            setTimeout(() => { okBtn.textContent = 'ok'; }, 1200);
        } catch (e) {
            okBtn.classList.replace('btn-success', 'btn-danger');
            setTimeout(() => { okBtn.classList.replace('btn-danger', 'btn-success'); }, 2000);
        }
    });

    delBtn.addEventListener('click', async () => {
        try {
            if (note.id) {
                const resp = await deleteNote(note.id);
                if (!resp.ok) throw new Error();
            }
            allNotes.splice(allNotes.indexOf(note), 1);
            renderNotes();
        } catch (e) {
            alert('Ошибка удаления заметки');
        }
    });

    let promptsRow = null;
    translateBtn.addEventListener('click', async () => {
        if (promptsRow) { promptsRow.remove(); promptsRow = null; return; }

        let prompts;
        try {
            prompts = await fetchTranslatePrompts();
        } catch (e) {
            alert('Не удалось загрузить список промтов');
            return;
        }

        promptsRow = document.createElement('div');
        promptsRow.className = 'd-flex flex-wrap gap-1 mt-1';

        prompts.forEach(p => {
            const btn = document.createElement('button');
            btn.className = 'btn btn-sm btn-outline-primary flex-fill';
            btn.style.fontSize = '0.72rem';
            btn.textContent = p.label;
            btn.addEventListener('click', async () => {
                promptsRow.remove(); promptsRow = null;
                translateBtn.disabled = true;
                translateBtn.textContent = '...';
                try {
                    const data = await translateText(textarea.value, p.key);
                    if (data.result) {
                        textarea.value = data.result;
                    } else {
                        alert('Ошибка перевода: ' + (data.error || 'неизвестная ошибка'));
                    }
                } finally {
                    translateBtn.disabled = false;
                    translateBtn.textContent = 'translate';
                }
            });
            promptsRow.appendChild(btn);
        });

        div.appendChild(promptsRow);
    });

    const btnRow = document.createElement('div');
    btnRow.className = 'd-flex gap-1';
    btnRow.appendChild(okBtn);
    btnRow.appendChild(translateBtn);
    btnRow.appendChild(delBtn);

    div.appendChild(textarea);
    div.appendChild(btnRow);
    return div;
}
