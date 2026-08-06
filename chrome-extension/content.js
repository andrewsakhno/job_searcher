// Field-picker content script: while pick mode is active (toggled from the side panel), the next
// click on the page is captured instead of acting on the page, its XPath computed, and reported to
// the side panel so the candidate can map it to a data block.
(() => {
  let pickModeActive = false;
  let lastHighlighted = null;
  let lastHighlightedOutline = '';

  function computeXPath(el) {
    if (el.id) return `//*[@id="${el.id}"]`;
    const parts = [];
    let node = el;
    while (node && node.nodeType === Node.ELEMENT_NODE) {
      let index = 1;
      let sibling = node.previousElementSibling;
      while (sibling) {
        if (sibling.nodeName === node.nodeName) index++;
        sibling = sibling.previousElementSibling;
      }
      parts.unshift(`${node.nodeName.toLowerCase()}[${index}]`);
      node = node.parentElement;
    }
    return '/' + parts.join('/');
  }

  // Picks a single, most human-readable hint instead of dumping every raw attribute — a visible
  // label beats a placeholder, which beats an aria-label, which beats the raw name/id (often an
  // auto-generated form path like "dynamic_form[properties][779][2666]" that's noise to a human).
  function elementHint(el) {
    const labelEl = el.id ? document.querySelector(`label[for="${CSS.escape(el.id)}"]`) : el.closest('label');
    const labelText = labelEl && labelEl.textContent && labelEl.textContent.trim();
    const placeholder = el.getAttribute && el.getAttribute('placeholder');
    const ariaLabel = el.getAttribute && el.getAttribute('aria-label');
    const best = labelText || placeholder || ariaLabel || el.name || el.id || '';
    return best.slice(0, 200);
  }

  function highlight(el) {
    if (lastHighlighted) lastHighlighted.style.outline = lastHighlightedOutline;
    lastHighlightedOutline = el.style.outline;
    el.style.outline = '2px solid #4f8cff';
    lastHighlighted = el;
  }

  function onClick(e) {
    if (!pickModeActive) return;
    const el = e.target;
    if (!(el instanceof HTMLElement)) return;
    e.preventDefault();
    e.stopPropagation();
    highlight(el);
    chrome.runtime.sendMessage({
      type: 'FIELD_PICKED',
      domain: location.hostname,
      xpath: computeXPath(el),
      tagName: el.tagName,
      hint: elementHint(el),
      // Sent separately (not just folded into `hint`) so the side panel can default the "new
      // markup name" input to something sane without having to re-parse the joined hint string.
      elementId: el.id || '',
      elementName: el.name || ''
    });
  }

  document.addEventListener('click', onClick, true);

  /** Drops a base64-encoded file into a file input via DataTransfer — the only way script can populate `input.files`, since assigning a path is blocked by browsers. */
  function insertFile(xpath, base64, filename, mime) {
    const el = document.evaluate(xpath, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null).singleNodeValue;
    if (!(el instanceof HTMLInputElement) || el.type !== 'file') return false;
    const binary = atob(base64);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    const file = new File([bytes], filename, { type: mime });
    const dt = new DataTransfer();
    dt.items.add(file);
    el.files = dt.files;
    el.dispatchEvent(new Event('change', { bubbles: true }));
    el.dispatchEvent(new Event('input', { bubbles: true }));
    return true;
  }

  /** Writes a plain value into a text-ish field — `<select>`/radio/checkbox groups aren't handled yet. */
  function insertText(xpath, value) {
    const el = document.evaluate(xpath, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null).singleNodeValue;
    if (!(el instanceof HTMLInputElement) && !(el instanceof HTMLTextAreaElement)) return false;
    // File inputs only accept "" when set programmatically; anything else throws InvalidStateError.
    if (el instanceof HTMLInputElement && el.type === 'file') return false;
    el.value = value;
    el.dispatchEvent(new Event('input', { bubbles: true }));
    el.dispatchEvent(new Event('change', { bubbles: true }));
    return true;
  }

  chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
    if (msg.type === 'SET_PICK_MODE') {
      pickModeActive = msg.active;
      document.documentElement.style.cursor = pickModeActive ? 'crosshair' : '';
      return;
    }
    if (msg.type === 'INSERT_FILE') {
      const ok = insertFile(msg.xpath, msg.base64, msg.filename, msg.mime);
      sendResponse({ ok });
      return;
    }
    // Batched apply for the "Flow" auto-apply button (see background.js): background.js resolves
    // every mapped field's value server-side and hands over a plain op list — this content script
    // never talks to the server itself, it only writes into the DOM.
    if (msg.type === 'RUN_FLOW_FILL') {
      const results = msg.ops.map((op) => {
        try {
          return {
            xpath: op.xpath,
            ok: op.kind === 'file'
              ? insertFile(op.xpath, op.base64, op.filename, op.mime)
              : insertText(op.xpath, op.value)
          };
        } catch (e) {
          return { xpath: op.xpath, ok: false };
        }
      });
      sendResponse({ results });
      return;
    }
  });

  // "Flow" button bridge (vacancies.html only): main.js dispatches this bubbling event after
  // recording the flow server-side; relayed to background.js exactly like the vacancy-select
  // checkbox below relays VACANCY_SELECTED, so the page never needs to know the extension exists.
  document.addEventListener('job-searcher-flow-start', (e) => {
    chrome.runtime.sendMessage({ type: 'FLOW_START', jobId: e.detail.jobId, url: e.detail.url });
  });

  // Vacancies list "id" column checkbox: checking it sends the vacancy's jobId to the side panel
  // in place of typing it manually and pressing Load. Acts as a single-select (checking one
  // unchecks any other).
  function onVacancyCheckboxChange(e) {
    const el = e.target;
    if (!(el instanceof HTMLInputElement) || !el.classList.contains('extension-select-checkbox')) return;
    if (el.checked) {
      document.querySelectorAll('.extension-select-checkbox').forEach((other) => {
        if (other !== el) other.checked = false;
      });
      chrome.runtime.sendMessage({ type: 'VACANCY_SELECTED', jobId: el.dataset.jobId });
    }
  }

  document.addEventListener('change', onVacancyCheckboxChange, true);
})();
