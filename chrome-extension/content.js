// Field-picker content script: while pick mode is active (toggled from the side panel), the next
// click on the page is captured instead of acting on the page, its XPath computed, and reported to
// the side panel so the candidate can map it to a data block.
(() => {
  let pickModeActive = false;
  let lastHighlighted = null;
  let lastHighlightedOutline = '';

  /** @param structural skip the id/name shortcuts (which can match several elements) and always emit the positional path */
  function computeXPath(el, structural = false) {
    if (!el) return '';
    if (!structural && el.id) return `//*[@id="${el.id}"]`;
    if (!structural && el.name && ['input', 'select', 'textarea'].includes(el.tagName.toLowerCase())) {
      return `//${el.tagName.toLowerCase()}[@name="${el.name}"]`;
    }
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
      if (node.parentElement) {
        node = node.parentElement;
      } else {
        const root = node.getRootNode && node.getRootNode();
        if (root && root.host) {
          node = root.host;
        } else {
          break;
        }
      }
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

  // Text already sitting in the clicked field (e.g. a placeholder-ish value the page pre-filled,
  // or content the candidate typed before picking) — offered to the side panel so it can seed the
  // "Text to fill this field with" box instead of starting blank.
  function elementExistingText(el) {
    if (el instanceof HTMLInputElement || el instanceof HTMLTextAreaElement) return el.value || '';
    return '';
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
      elementName: el.name || '',
      existingText: elementExistingText(el)
    });
  }

  document.addEventListener('click', onClick, true);

  const FILE_INPUT_SELECTOR = 'input[type="file"]';
  const FILE_INPUT_FALLBACK_SELECTOR = '#file-input, spl-dropzone input, oc-apply-with-resume input, .dropzone input, ' +
      '[class*="dropzone" i] input, [class*="upload" i] input, input[type="file"]';
  // Containers custom upload widgets (React Dropzone, PrimeNG p-fileupload, Ant Design Upload, ...) listen on for drops.
  const FILE_DROPZONE_SELECTOR = '.dropzone, [class*="dropzone" i], [class*="upload" i], spl-dropzone, ' +
      'oc-apply-with-resume, p-fileupload, [data-testid*="drop" i]';
  const FILE_DRAG_EVENT_TYPES = ['dragenter', 'dragover', 'drop'];
  const FILE_DEFAULT_NAME = 'Andrei Sakhno - CV.pdf';
  const FILE_DEFAULT_MIME = 'application/pdf';

  const isFileInput = (el) => el instanceof HTMLInputElement && el.type === 'file';

  /** First element under `root` (open shadow roots included, recursively) matching `selector` and `predicate`. */
  function deepFind(root, selector, predicate = () => true) {
    const direct = Array.from(root.querySelectorAll(selector)).find(predicate);
    if (direct) return direct;
    for (const host of root.querySelectorAll('*')) {
      const deep = host.shadowRoot && deepFind(host.shadowRoot, selector, predicate);
      if (deep) return deep;
    }
    return null;
  }

  function resolveXPathOrCss(selector) {
    if (!selector) return null;
    try {
      const el = document.evaluate(selector, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null).singleNodeValue;
      if (el) return el;
    } catch (e) {}
    try { return JobSearcherSelectors.querySelectorLenient(document, selector); } catch (e) { return null; }
  }

  /** The selector's own file input, else one inside the element it names (a dropzone wrapper), else any on the page. */
  function findFileInput(target) {
    return fileInputAt(target) || deepFind(document, FILE_INPUT_FALLBACK_SELECTOR, isFileInput);
  }

  function fileInputAt(target) {
    if (isFileInput(target)) return target;
    if (!(target instanceof Element)) return null;
    return deepFind(target, FILE_INPUT_SELECTOR, isFileInput)
        || (target.shadowRoot && deepFind(target.shadowRoot, FILE_INPUT_SELECTOR, isFileInput))
        || null;
  }

  /** Every file input under `root`, open shadow roots included, in document order per root. */
  function deepFindFileInputs(root) {
    const found = Array.from(root.querySelectorAll(FILE_INPUT_SELECTOR));
    for (const host of root.querySelectorAll('*')) {
      if (host.shadowRoot) found.push(...deepFindFileInputs(host.shadowRoot));
    }
    return found;
  }

  function describeFileInput(input) {
    return {
      id: input.id || null,
      name: input.name || null,
      accept: input.accept || null,
      visible: input.getClientRects().length > 0,
      inShadowDom: input.getRootNode() instanceof ShadowRoot,
      filesAttached: input.files ? input.files.length : 0
    };
  }

  /** Whether insertFile succeeded, for callers that have no use for which input it picked. */
  function insertFile(xpath, base64, filename, mime) {
    return attachFile(xpath, base64, filename, mime) !== null;
  }

  /** Drops a base64-encoded file into a file input via DataTransfer — the only way script can populate `input.files`, since assigning a path is blocked by browsers. Returns the input it used, or null when there is none. */
  function attachFile(xpath, base64, filename, mime) {
    const target = resolveXPathOrCss(xpath);
    const input = findFileInput(target);
    if (!input) return null;
    const binary = atob(base64);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    const file = new File([bytes], filename || FILE_DEFAULT_NAME, { type: mime || FILE_DEFAULT_MIME });
    const dt = new DataTransfer();
    dt.items.add(file);
    try {
      input.files = dt.files;
    } catch (_) {}
    if (!input.files || input.files.length === 0) {
      const descriptor = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'files');
      if (descriptor && descriptor.set) {
        descriptor.set.call(input, dt.files);
      }
    }
    input.dispatchEvent(new Event('change', { bubbles: true }));
    input.dispatchEvent(new Event('input', { bubbles: true }));
    // Drop-driven widgets (React Dropzone, PrimeNG, Ant Design) only register a file through their own
    // drop handler, so replay a drag cycle on the dropzone itself — once, on the zone only, since a drop
    // dispatched on the inner input would bubble to the same zone listener a second time.
    const zone = (target instanceof Element && target !== input && target.contains(input) ? target : null)
        || input.closest(FILE_DROPZONE_SELECTOR);
    // Only when the input itself didn't take the file: Chromium protects a synthetic DragEvent's
    // dataTransfer, and React 18 dropzones throw on it and take the whole page into their ErrorBoundary.
    if (zone && (!input.files || input.files.length === 0)) {
      for (const type of FILE_DRAG_EVENT_TYPES) {
        try {
          zone.dispatchEvent(new DragEvent(type, { bubbles: true, cancelable: true, dataTransfer: dt }));
        } catch (e) {
          console.warn('[insertFile] synthetic DragEvent failed:', type, e);
        }
      }
    }
    return input;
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

  // ---- LinkedIn chat assistant --------------------------------------------------------------------
  // Reads the currently open LinkedIn messaging conversation and writes a drafted reply back into its
  // compose box. LinkedIn renders the thread as a plain "message list", each item's group carrying an
  // "--own" modifier class for the candidate's own messages — no jobId or vacancy involved, this runs
  // independent of the rest of the side panel's vacancy-driven flow.

  // Caps how much history a reply gets grounded in: an open LinkedIn thread can span months, and
  // feeding all of it to the model every time makes an old, already-resolved exchange bleed into a
  // fresh reply. Scoped to a rolling window instead of a message count since LinkedIn threads vary
  // wildly in density.
  const CHAT_HISTORY_DAYS = 7;
  const TODAY_KEYWORDS = ['today', 'сегодня'];
  const YESTERDAY_KEYWORDS = ['yesterday', 'вчера'];
  const WEEKDAY_NAMES = {
    sunday: 0, monday: 1, tuesday: 2, wednesday: 3, thursday: 4, friday: 5, saturday: 6,
    воскресенье: 0, понедельник: 1, вторник: 2, среда: 3, четверг: 4, пятница: 5, суббота: 6
  };

  /**
   * Best-effort: turns one of LinkedIn's day-divider headings ("Today", "Yesterday", a bare weekday
   * name for the last 7 days, or a full date) into a local midnight Date. Returns null for a format it
   * doesn't recognize (locale/markup drift, same risk as every other page-parsed value here) — the
   * caller treats "can't date this section" as "keep it" rather than risk silently dropping real
   * messages it isn't sure are actually old.
   */
  function parseLinkedInDateHeading(text) {
    const t = (text || '').trim().toLowerCase();
    if (!t) return null;
    const startOfDay = (d) => new Date(d.getFullYear(), d.getMonth(), d.getDate());
    const now = new Date();
    if (TODAY_KEYWORDS.some((k) => t.includes(k))) return startOfDay(now);
    if (YESTERDAY_KEYWORDS.some((k) => t.includes(k))) {
      const d = startOfDay(now);
      d.setDate(d.getDate() - 1);
      return d;
    }
    for (const [name, weekday] of Object.entries(WEEKDAY_NAMES)) {
      if (t === name || t.includes(name)) {
        const d = startOfDay(now);
        const diff = (d.getDay() - weekday + 7) % 7;
        d.setDate(d.getDate() - (diff === 0 ? 7 : diff)); // a bare weekday name is always a past occurrence, never today
        return d;
      }
    }
    const parsed = Date.parse(text);
    return Number.isNaN(parsed) ? null : startOfDay(new Date(parsed));
  }

  /** Returns whichever of two same-selector-family node lists is non-empty, document-order preserved, generic-class fallback last. */
  function queryLinkedInNodes(realSelector, fallbackSelector) {
    const real = document.querySelectorAll(realSelector);
    return real.length ? real : document.querySelectorAll(fallbackSelector);
  }

  /** Every visible message in the open conversation from the last CHAT_HISTORY_DAYS days, oldest first, as `{sender: 'me'|'them', text}`. LinkedIn's own markup (`msg-s-event-listitem`/`msg-s-message-group--own`) is tried first; a generic fallback covers minor markup changes. Walks in document order alongside LinkedIn's day-divider headings (`msg-s-message-list__time-heading`) to date each section; a section whose heading can't be parsed is kept rather than dropped (see parseLinkedInDateHeading). */
  /**
   * Shared files/documents/images LinkedIn renders inside a message bubble — markup for this is even
   * less stable than the plain-text bubbles above (LinkedIn has shipped several different attachment
   * card layouts over time), so this casts a wide net: any element matching a known attachment-card
   * class, plus a generic `[class*="attachment"]` fallback, plus any anchor whose href points at
   * LinkedIn's document/media CDN (`/dms/document/` or `/dms/prfile/`) even outside a recognized card
   * wrapper. Dedups by href since a card can nest more than one element matching these selectors for
   * the same file (e.g. a thumbnail link and a filename link both pointing at the same URL). Some cards
   * (confirmed live: `button.msg-s-event-listitem__download-attachment-button`) carry no href at all —
   * LinkedIn's own JS builds the real download link on click — those get a `buttonId` instead of a
   * `url` (see downloadLinkedInAttachmentViaButton), deduped separately by the actual button element.
   */
  function findLinkedInMessageAttachments(el) {
    const parent = el.closest('.msg-s-message-list__event, [class*="message-list__event"]') || el;
    const nodes = parent.querySelectorAll(
      '.msg-s-event-listitem__attachment-item, [class*="attachment-item"], [class*="attachment-card"], [class*="attachment"], [class*="msg-s-event-listitem__attachment"], a[href*="/dms/"], a[href*="licdn.com"], a[href*="document"], a[download]'
    );
    const attachments = [];
    const seen = new Set();
    const seenButtons = new Set();
    nodes.forEach((node) => {
      const link = node.matches('a[href]') ? node : node.querySelector('a[href]');
      if (link && link.href) {
        if (link.href.includes('/messaging/thread/') || link.href.includes('/in/') || link.href.includes('linkedin.com/in/')) return;
        if (seen.has(link.href)) return;
        seen.add(link.href);
        const nameEl = node.querySelector('[class*="file-name"], [class*="attachment-name"], [class*="document-title"], [class*="title"]');
        const name = ((nameEl || link).textContent || '').trim().split('\n')[0].trim() || 'attachment';
        attachments.push({ name, url: link.href });
        return;
      }
      // No plain href — LinkedIn's own JS builds the real download link only once the button below is
      // clicked (see downloadLinkedInAttachmentViaButton). Stamp a stable id on the button itself so a
      // later, separate DOWNLOAD_LINKEDIN_ATTACHMENT_VIA_BUTTON message can re-find this exact button in
      // the live DOM — there's no URL to carry across that async gap the way the href case has.
      const button = node.matches('button[class*="download-attachment-button"]')
        ? node
        : node.querySelector('button[class*="download-attachment-button"]');
      if (!button || seenButtons.has(button)) return;
      seenButtons.add(button);
      if (!button.dataset.laAttachmentId) {
        button.dataset.laAttachmentId = `la-att-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
      }
      const nameEl = node.querySelector('[class*="file-name"], [class*="attachment-name"], [class*="document-title"], [class*="title"]');
      const name = ((nameEl || button).textContent || '').trim().split('\n')[0].trim() || 'attachment';
      attachments.push({ name, buttonId: button.dataset.laAttachmentId });
    });
    return attachments;
  }

  /**
   * Fetches one attachment's actual bytes from LinkedIn's own CDN, from inside the page's own origin so
   * the request rides the candidate's existing session cookies — the webapp backend has no LinkedIn
   * session of its own and can't fetch these URLs directly, which is why the extension does it here and
   * uploads the result rather than just handing the backend the URL. Returns base64 (not an ArrayBuffer/
   * Blob) since this crosses a `chrome.runtime` message boundary, which only carries JSON-serializable
   * data.
   */
  async function downloadLinkedInAttachment(url) {
    try {
      const res = await fetch(url, { credentials: 'include' });
      if (!res.ok) return { ok: false, error: `HTTP ${res.status}` };
      const blob = await res.blob();
      const dataBase64 = await new Promise((resolve, reject) => {
        const reader = new FileReader();
        reader.onloadend = () => resolve(String(reader.result).split(',')[1] || '');
        reader.onerror = () => reject(reader.error);
        reader.readAsDataURL(blob);
      });
      return { ok: true, contentType: blob.type || 'application/octet-stream', size: blob.size, dataBase64 };
    } catch (e) {
      return { ok: false, error: e.message };
    }
  }

  /**
   * Fetches a shared-document attachment's bytes when LinkedIn only exposes it via a JS-only "download"
   * button rather than a plain href (see findLinkedInMessageAttachments). Clicking the button runs
   * LinkedIn's own JS, which builds a transient `<a download>` pointing at a same-document `blob:` URL,
   * clicks it itself, then discards it — a `blob:` URL is scoped to the document that created it, not to
   * whichever JS "world" created it, so this content script can `fetch()` it directly as long as it
   * grabs the URL before LinkedIn's own click finishes. Intercepts via a capturing document-level click
   * listener that fires before that anchor's native "save to Downloads" side effect, cancels it (so the
   * file doesn't also land in the OS Downloads folder as a side effect of this call), and fetches the
   * blob itself instead — the same blob-to-base64 path downloadLinkedInAttachment above uses for a plain
   * CDN link.
   */
  async function downloadLinkedInAttachmentViaButton(buttonId) {
    const button = document.querySelector(`[data-la-attachment-id="${CSS.escape(buttonId)}"]`);
    if (!button) return { ok: false, error: 'attachment button not found (message list may have re-rendered)' };
    return new Promise((resolve) => {
      let settled = false;
      const finish = (result) => {
        if (settled) return;
        settled = true;
        document.removeEventListener('click', onClick, true);
        resolve(result);
      };
      const onClick = (event) => {
        const target = event.target instanceof Element ? event.target.closest('a[download], a[href^="blob:"]') : null;
        if (!target || !target.href) return;
        event.preventDefault();
        event.stopImmediatePropagation();
        const url = target.href;
        const fileName = target.getAttribute('download') || 'attachment';
        fetch(url)
          .then((res) => res.blob())
          .then((blob) => new Promise((res, rej) => {
            const reader = new FileReader();
            reader.onloadend = () => res(String(reader.result).split(',')[1] || '');
            reader.onerror = () => rej(reader.error);
            reader.readAsDataURL(blob);
          }).then((dataBase64) => ({ ok: true, fileName, contentType: blob.type || 'application/octet-stream', size: blob.size, dataBase64 })))
          .then(finish)
          .catch((e) => finish({ ok: false, error: e.message }));
      };
      document.addEventListener('click', onClick, true);
      button.click();
      setTimeout(() => finish({ ok: false, error: 'timed out waiting for LinkedIn to create a download link' }), 5000);
    });
  }

  function scrapeLinkedInChat() {
    const items = queryLinkedInNodes('.msg-s-event-listitem', '[class*="event-listitem"]');
    const headings = queryLinkedInNodes('.msg-s-message-list__time-heading', '[class*="time-heading"]');
    const nodes = [...items, ...headings].sort((a, b) => {
      const pos = a.compareDocumentPosition(b);
      if (pos & Node.DOCUMENT_POSITION_FOLLOWING) return -1;
      if (pos & Node.DOCUMENT_POSITION_PRECEDING) return 1;
      return 0;
    });
    const cutoff = new Date();
    cutoff.setDate(cutoff.getDate() - CHAT_HISTORY_DAYS);
    cutoff.setHours(0, 0, 0, 0);

    const messages = [];
    let currentSectionDate = null; // null = unknown age for this section — keep its messages
    nodes.forEach((el) => {
      if (el.matches('.msg-s-message-list__time-heading, [class*="time-heading"]')) {
        currentSectionDate = parseLinkedInDateHeading(el.textContent);
        return;
      }
      if (currentSectionDate && currentSectionDate < cutoff) return;
      const message = parseLinkedInMessageItem(el);
      if (message) messages.push(message);
    });
    return messages;
  }

  /** One `.msg-s-event-listitem` as a transcript message, or null for an event with neither text nor attachments. */
  function parseLinkedInMessageItem(el) {
    const bodyEl = el.querySelector('.msg-s-event-listitem__body, [class*="event-listitem__body"]') || el;
    const text = (bodyEl.textContent || '').trim();
    const attachments = findLinkedInMessageAttachments(el);
    if (!text && attachments.length === 0) return null;
    // LinkedIn currently marks the other party's messages with a `--other` modifier directly on the
    // event-listitem itself — confirmed live via linkedin_debug_scrape's ancestor dump, which showed
    // no `.msg-s-message-group` ancestor exists any more at all (own vs. other used to be a modifier
    // on that wrapping group), so the old `.closest(...)` lookup always came back null and every
    // message was silently misreported as 'them', including the extension's own past replies —
    // corrupting the transcript handed to the LLM. Also checking the nearest group ancestor (if any
    // markup variant still has one) for resilience, but the item's own class is the confirmed signal.
    const group = el.closest('.msg-s-message-group, [class*="message-group"]');
    const isOther = /--other\b/.test(el.className) || !!(group && /--other\b/.test(group.className));
    const message = { sender: isOther ? 'them' : 'me', text };
    if (attachments.length) message.attachments = attachments;
    return message;
  }

  /**
   * Diagnostic twin of {@link scrapeLinkedInChat} for the MCP debug tool (`linkedin_debug_scrape`,
   * backend `com.jobsearcher.mcp.ExtensionMcpConfig`): instead of just the parsed messages, reports the
   * real-vs-fallback selector match counts and a small sample of raw matched elements — including each
   * sample's own class name and a short ancestor chain (tag/className/aria-label) — so a scraping
   * failure ("No messages found") or a markup-drift misclassification (e.g. every message silently
   * coming back 'them', as happened when LinkedIn dropped the `.msg-s-message-group` wrapper this
   * ancestor dump was added to catch) can be diagnosed without needing separate browser automation.
   */
  function debugScrapeLinkedInChat() {
    const itemsReal = document.querySelectorAll('.msg-s-event-listitem');
    const itemsFallback = document.querySelectorAll('[class*="event-listitem"]');
    const headingsReal = document.querySelectorAll('.msg-s-message-list__time-heading');
    const headingsFallback = document.querySelectorAll('[class*="time-heading"]');
    const items = itemsReal.length ? itemsReal : itemsFallback;
    const allLinks = Array.from(document.querySelectorAll('.msg-s-message-list a[href], .msg-thread a[href], [class*="message-list"] a[href]')).map(a => ({
      href: a.href,
      text: (a.textContent || '').trim().slice(0, 100),
      className: a.className
    }));
    const lastItem = items.length ? items[items.length - 1] : null;
    const lastItemHtml = lastItem ? lastItem.outerHTML.slice(0, 3000) : null;
    return {
      url: location.href,
      isLinkedinConversationUrl: /\/messaging\//.test(location.pathname),
      itemCount: items.length,
      allLinks,
      lastItemHtml,
      scrapeLinkedInChatResult: scrapeLinkedInChat()
    };
  }

  /**
   * Every clickable row in the messaging inbox's left-hand list — LinkedIn renders these as a
   * `tabindex="0"` div (`msg-conversation-listitem__link`) with a JS click handler, not a real
   * `<a href>`, so there's no per-row URL to key off of any more. Same defensive "real class, then a
   * generic `[class*=...]` fallback" idiom as scrapeLinkedInChat above, since this is exactly the kind
   * of markup LinkedIn changes without notice.
   */
  function findLinkedInConversationRows() {
    let rows = document.querySelectorAll('.msg-conversation-listitem__link');
    if (!rows.length) rows = document.querySelectorAll('[class*="conversation-listitem__link"]');
    return rows;
  }

  /**
   * Extracts a row's name/snippet/unread-ness, plus an `id` synthesized from name+snippet — the only
   * stable identity available since rows carry no real href or durable DOM id (their `ember###` ids
   * are regenerated every page load). This also means a new message from an already-seen conversation
   * naturally gets a fresh id (different snippet) and is treated as unseen again, which is what we want.
   */
  function linkedInConversationRowInfo(row) {
    const nameEl = row.querySelector('.msg-conversation-listitem__participant-names, .msg-conversation-card__participant-names, [class*="participant-names"]');
    const snippetEl = row.querySelector('.msg-conversation-card__message-snippet, [class*="message-snippet"]');
    const name = (nameEl?.textContent || '').trim() || 'Unknown';
    const snippet = (snippetEl?.textContent || '').trim();
    const isUnread = !!row.querySelector('[class*="message-snippet--unread"], [class*="unread-count"], [aria-label*="unread message" i]');
    const isLastSenderMe = OWN_SNIPPET_PREFIX_PATTERN.test(snippet);
    return { name, snippet, isUnread, isLastSenderMe, needsReply: !isLastSenderMe, id: `${name}::${snippet}` };
  }

  /**
   * LinkedIn prefixes an inbox row's preview with "You: …" (or a "You sent/shared/reacted …" activity
   * line) when the candidate had the last word; a contact's last message carries their name or no prefix
   * at all. A bare `You\s` is deliberately NOT matched — a contact's own message can start with "You can…".
   * Russian/Polish UI equivalents ("Вы:", "Ty:") covered too.
   */
  const OWN_SNIPPET_PREFIX_PATTERN = /^(?:(?:you|вы|ty)\s*:|you\s+(?:sent|shared|reacted|replied|liked|forwarded)\b|вы\s+(?:отправили|поделились|отреагировали|ответили))/i;

  /**
   * Which inbox rows a scan keeps. UNREAD backs the periodic auto-check alarm (kept narrow on purpose —
   * it clicks into every hit to draft a reply); UNREAD_OR_NEEDS_REPLY is the MCP default, so a thread the
   * candidate merely opened (LinkedIn drops the unread badge on open) but never answered isn't lost; ALL
   * is linkedin_list_conversations' full discovery listing.
   */
  const LINKEDIN_ROW_FILTER = Object.freeze({
    UNREAD: 'unread',
    UNREAD_OR_NEEDS_REPLY: 'unreadOrNeedsReply',
    ALL: 'all'
  });
  const LINKEDIN_ROW_FILTER_PREDICATES = Object.freeze({
    [LINKEDIN_ROW_FILTER.UNREAD]: (info) => info.isUnread,
    [LINKEDIN_ROW_FILTER.UNREAD_OR_NEEDS_REPLY]: (info) => info.isUnread || info.needsReply,
    [LINKEDIN_ROW_FILTER.ALL]: () => true
  });

  /**
   * Every conversation in the messaging inbox's left-hand list matching `filter` (a LINKEDIN_ROW_FILTER
   * value), tagged with whichever folder is active when called ('focused' or 'requests' — see
   * switchLinkedInFolder). Read rows matter to an external MCP client that needs a conversation the
   * candidate has already read but that never got Start-clicked into the managed list — e.g. a thread
   * opened in the LinkedIn app itself, which the unread-only auto-check scan would never surface.
   */
  function scrapeLinkedInConversations(folder = 'focused', filter = LINKEDIN_ROW_FILTER.UNREAD) {
    const keep = LINKEDIN_ROW_FILTER_PREDICATES[filter] || LINKEDIN_ROW_FILTER_PREDICATES[LINKEDIN_ROW_FILTER.UNREAD];
    const conversations = [];
    findLinkedInConversationRows().forEach((row) => {
      const info = linkedInConversationRowInfo(row);
      if (!info.snippet || !keep(info)) return;
      conversations.push({
        id: info.id, name: info.name, snippet: info.snippet, folder,
        isUnread: info.isUnread, isLastSenderMe: info.isLastSenderMe, needsReply: info.needsReply
      });
    });
    return conversations;
  }

  function delay(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
  }

  /** Polls `check()` until it returns a truthy value or `timeoutMs` elapses — used after a click-driven SPA navigation, since LinkedIn's messaging view has no load event to hook into. */
  function waitUntil(check, timeoutMs = 4000, intervalMs = 150) {
    return new Promise((resolve) => {
      const start = Date.now();
      const attempt = () => {
        const result = check();
        if (result) return resolve(result);
        if (Date.now() - start >= timeoutMs) return resolve(null);
        setTimeout(attempt, intervalMs);
      };
      attempt();
    });
  }

  /**
   * Finds the messaging inbox's folder tabs (e.g. "Focused"/"Other", or the separate "Message
   * requests" filter LinkedIn shows for people you're not connected to) by visible text/aria-label
   * rather than class name, since these are plain nav tabs whose classes churn more than their
   * labels do. English and Russian labels both matched — see REQUESTS_FOLDER_KEYWORDS below.
   */
  function findLinkedInFolderTab(keywords) {
    const candidates = document.querySelectorAll('[role="tab"], button, a');
    for (const el of candidates) {
      const label = `${el.textContent || ''} ${el.getAttribute('aria-label') || ''}`.toLowerCase();
      if (keywords.some((k) => label.includes(k))) return el;
    }
    return null;
  }

  const REQUESTS_FOLDER_KEYWORDS = ['message request', 'заявки на переписку', 'запрос'];
  const OTHER_FOLDER_KEYWORDS = ['other', 'inne', 'другие'];
  const FOCUSED_FOLDER_KEYWORDS = ['focused', 'фокус'];

  /** Clicks a folder tab if found and not already active, then gives the list a moment to re-render. Best-effort: accounts with no separate requests folder simply have no matching tab, and this quietly no-ops (returns false). */
  async function switchLinkedInFolder(keywords) {
    const tab = findLinkedInFolderTab(keywords);
    if (!tab) return false;
    if (tab.getAttribute('aria-selected') === 'true') return true;
    tab.click();
    await delay(400);
    return true;
  }

  /**
   * Scans `filter`-matching rows across the main inbox, "Other" and, if the account has one, the
   * separate "Message requests" folder (pending conversations from people not yet connected) — LinkedIn
   * keeps these behind different folder tabs, so a plain listitem scrape only ever sees whichever folder
   * is currently active. Deliberately leaves the last folder open if it switched into one — the next step
   * (openLinkedInConversationAndScrape) is about to click into a conversation there anyway.
   */
  async function scrapeLinkedInConversationsAcrossFolders(filter) {
    const focused = scrapeLinkedInConversations('focused', filter);
    const switchedToOther = await switchLinkedInFolder(OTHER_FOLDER_KEYWORDS);
    const other = switchedToOther ? scrapeLinkedInConversations('other', filter) : [];
    const switchedToRequests = await switchLinkedInFolder(REQUESTS_FOLDER_KEYWORDS);
    const requests = switchedToRequests ? scrapeLinkedInConversations('requests', filter) : [];
    return [...focused, ...other, ...requests];
  }

  function findConversationRowById(id, expectedName) {
    const rows = findLinkedInConversationRows();
    for (const row of rows) {
      if (linkedInConversationRowInfo(row).id === id) return row;
    }
    if (expectedName) {
      const expNorm = expectedName.toLowerCase().trim();
      for (const row of rows) {
        const name = linkedInConversationRowInfo(row).name.toLowerCase().trim();
        if (name === expNorm || name.includes(expNorm) || expNorm.includes(name)) return row;
      }
    }
    return null;
  }

  /** Name straight from the open thread panel's own header, independent of the inbox list's "active" highlight — the fallback below for when that highlight hasn't caught up yet (e.g. right after a background.js tab-change/navigation event fires, before LinkedIn's SPA re-renders the list) or the panel was reached without a list row ever existing. Same defensive real-selector-then-generic-fallback idiom as the rest of this file.
   * Tries the narrow `entity-title` element first: `.msg-thread__link-to-profile` wraps the whole
   * header lockup (name + a visually-hidden presence string like "Status is offline" + the headline
   * subtitle below it), and reading its textContent directly pulls all three into one string — so it's
   * only used as a fallback when the narrow title element can't be found at all. Querying the two
   * selector groups separately (rather than one combined `querySelector` list) matters here: the wrapper
   * is an ancestor of the title element, so a single combined selector always matches the wrapper first
   * (document order, not selector preference) and the narrow one would never actually be picked.
   * Stripping visually-hidden nodes from whichever element wins keeps the result to just the name. */
  function activeLinkedInThreadHeaderName() {
    const el = document.querySelector('.msg-entity-lockup__entity-title, [class*="entity-lockup__entity-title"]')
      || document.querySelector('.msg-thread__link-to-profile, [class*="thread__link-to-profile"]');
    if (!el) return '';
    const clone = el.cloneNode(true);
    clone.querySelectorAll('.visually-hidden, [class*="visually-hidden"], [class*="a11y-text"]').forEach((n) => n.remove());
    return (clone.textContent || '').trim();
  }

  /** Name of whichever inbox row LinkedIn currently marks as the open conversation, falling back to the thread panel's own header (activeLinkedInThreadHeaderName) when no row is recognizably active. Best-effort like every other LinkedIn selector here: returns '' (never throws) if neither resolves, e.g. markup changed or the panel is showing something other than a single thread. Used to tag the manual "Suggest reply" draft with who it's for, so it's identifiable in the backend's LLM queue view (see LinkedinChatReplyService) instead of showing as an anonymous LINKEDIN_CHAT_REPLY entry. */
  function activeLinkedInConversationName() {
    for (const row of findLinkedInConversationRows()) {
      const container = row.closest('li, [role="option"]') || row;
      const isActive = container.matches?.(
        '.msg-conversation-listitem--active, [aria-current="true"], [aria-current="page"], [aria-selected="true"]'
      ) || /--active\b/.test(container.className || '');
      if (isActive) return linkedInConversationRowInfo(row).name;
    }
    return activeLinkedInThreadHeaderName();
  }

  /**
   * Switches into the conversation's own folder if needed, then clicks its list entry — this is the
   * "switch to the persona" step, so failing to find it (list re-rendered, snippet moved on to a newer
   * message, account has no such item any more) is reported back as false rather than silently doing
   * nothing. Clicking a row only *starts* LinkedIn's SPA navigation — the previous conversation's
   * message list/compose box stays in the DOM for a beat afterward, so a caller that reads either right
   * after the click can silently read/write the WRONG person's thread. When `expectedName` is given
   * (every real caller below supplies it), this also waits for `activeLinkedInConversationName()` to
   * actually report that name before returning true — this is what caught a real bug where a
   * contact-details reply drafted for one person got inserted (and auto-sent) into a different,
   * still-on-screen conversation because the click's target hadn't finished swapping in yet.
   */
  async function openLinkedInThread(id, folder, expectedName) {
    if (folder === 'requests') {
      await switchLinkedInFolder(REQUESTS_FOLDER_KEYWORDS);
    } else if (folder === 'other') {
      await switchLinkedInFolder(OTHER_FOLDER_KEYWORDS);
    } else {
      await switchLinkedInFolder(FOCUSED_FOLDER_KEYWORDS);
    }
    const row = findConversationRowById(id, expectedName);
    if (!row) return false;
    row.click();
    if (expectedName) {
      const switched = await waitUntil(() => activeLinkedInConversationName() === expectedName || null);
      if (!switched) return false;
    }
    return true;
  }

  /**
   * Waits for a thread's compose box to actually be usable after sidepanel.js navigates a tab straight
   * to `https://www.linkedin.com/messaging/thread/{id}/` (chat-control's SEND_MESSAGE, see
   * ensureLinkedinThreadTab) — `chrome.tabs.onUpdated`'s `'complete'` status only means the initial
   * HTML/JS finished loading, LinkedIn's own SPA still takes a further few seconds to hydrate and render
   * the actual thread panel on a fresh full navigation (unlike a same-page folder/row click, which is
   * already covered by openLinkedInThread's own shorter waitUntil calls) — hence the longer default
   * timeout here. When `expectedName` is supplied, also waits for the header to confirm it, same
   * "don't act on a still-swapping-in thread" guard openLinkedInThread already applies to a row click.
   */
  async function waitForLinkedinComposeReady(expectedName, timeoutMs = 15000) {
    const box = await waitUntil(() =>
      document.querySelector('.msg-form__contenteditable[contenteditable="true"], div[role="textbox"][contenteditable="true"]'),
      timeoutMs, 250);
    if (!box) return false;
    if (!expectedName) return true;
    return !!(await waitUntil(() => activeLinkedInConversationName() === expectedName || null, 4000, 150));
  }

  /** Counterpart to waitForLinkedinComposeReady for chat-control's LIST_UNREAD/LIST_ALL/OPEN_CONVERSATION commands, whose target tab may have just been created/navigated to the bare inbox (`https://www.linkedin.com/messaging/`, see ensureAnyLinkedinMessagingTab) rather than already sitting on it. */
  async function waitForLinkedinInboxReady(timeoutMs = 15000) {
    return !!(await waitUntil(() => (findLinkedInConversationRows().length ? true : null), timeoutMs, 250));
  }

  /** Opens the given unread conversation (see openLinkedInThread) and scrapes its full thread the same way the manual "Suggest reply" panel does, grounding the auto-drafted reply in the real transcript instead of just the inbox preview snippet. */
  async function openLinkedInConversationAndScrape(id, folder, expectedName) {
    if (!(await openLinkedInThread(id, folder, expectedName))) return [];
    const loaded = await waitUntil(() => {
      const messages = scrapeLinkedInChat();
      return messages.length ? messages : null;
    });
    return loaded || [];
  }

  /** Re-opens a specific conversation — this can run minutes after the reply was first drafted, once the LLM lane resolves it, so it may not be the thread currently on screen — and types the drafted reply into its compose box. Never sends it; the candidate still reviews and hits Send themselves. */
  async function insertReplyIntoConversation(id, folder, text, expectedName) {
    if (!(await openLinkedInThread(id, folder, expectedName))) return false;
    const boxReady = await waitUntil(() =>
      document.querySelector('.msg-form__contenteditable[contenteditable="true"], div[role="textbox"][contenteditable="true"]'));
    if (!boxReady) return false;
    return insertLinkedInReply(text);
  }

  /** Focuses LinkedIn's rich-text compose box (a contenteditable, not an input/textarea) and replaces its content via execCommand — the one way to inject text that also fires the native input events LinkedIn's own editor listens for. */
  function insertLinkedInReply(text) {
    const box = document.querySelector('.msg-form__contenteditable[contenteditable="true"], div[role="textbox"][contenteditable="true"]');
    if (!box) return false;
    box.focus();
    const range = document.createRange();
    range.selectNodeContents(box);
    const sel = window.getSelection();
    sel.removeAllRanges();
    sel.addRange(range);
    document.execCommand('insertText', false, text);
    // execCommand silently no-ops when the box can't take focus (e.g. a backgrounded tab) — fall back to
    // writing the paragraph directly so the input event below still has real content behind it.
    if (normalizeComposeText(box.textContent) !== normalizeComposeText(text)) {
      const p = document.createElement('p');
      p.textContent = text;
      box.replaceChildren(p);
    }
    try {
      box.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText', data: text }));
      box.dispatchEvent(new Event('change', { bubbles: true }));
    } catch (e) {}
    return normalizeComposeText(box.textContent) === normalizeComposeText(text);
  }

  function normalizeComposeText(s) {
    return (s || '').replace(/\s+/g, ' ').trim();
  }

  const COMPOSE_BOX_READY_TIMEOUT_MS = 4000;

  /**
   * Insert path shared by the immediate send and the delayed (insert-only) chat_send_message: an
   * unaccepted InMail / message request has no editable compose box until its banner's Accept is clicked,
   * so accept first, then wait for the box before typing. Returns a precise error instead of a bare false.
   * With `replyTo`, nothing is typed unless the quote of that message is armed first.
   */
  async function prepareAndInsertLinkedInReply(text, replyTo) {
    const inmailAccepted = await acceptLinkedInInmailIfPresent();
    const box = await waitUntil(() =>
      document.querySelector('.msg-form__contenteditable[contenteditable="true"], div[role="textbox"][contenteditable="true"]'),
      COMPOSE_BOX_READY_TIMEOUT_MS, 150);
    if (!box) return { ok: false, inmailAccepted, error: inmailAccepted ? 'compose box not found after accepting InMail' : 'compose box not found (unaccepted InMail / message request?)' };
    if (replyTo) {
      const armed = await armLinkedInReply(replyTo);
      if (!armed.ok) return { ok: false, inmailAccepted, error: armed.error };
    }
    if (!insertLinkedInReply(text)) return { ok: false, inmailAccepted, error: 'text did not land in the compose box' };
    return { ok: true, inmailAccepted };
  }

  // Selectors and labels below were written without a live LinkedIn page to confirm them against — use the
  // DEBUG_LINKEDIN_REPLY_CONTROLS debug action to see what the current markup actually exposes.
  const REPLY_ACTION_KEYWORDS = ['reply', 'ответить', 'odpowiedz', 'odpowiedź'];
  const REPLY_MORE_ACTIONS_KEYWORDS = ['more', 'options', 'ещё', 'еще', 'параметры', 'więcej', 'opcje'];
  const REPLY_PREVIEW_KEYWORDS = ['replying to', 'в ответ', 'ответ на', 'odpowiedź', 'odpowiadasz'];
  const REPLY_PREVIEW_SELECTOR = '[class*="reply-preview"], [class*="reply-to"], [class*="msg-form__reply"], [class*="quoted"]';
  const REPLY_TRANSCRIPT_SELECTOR = '.msg-s-event-listitem, [class*="event-listitem"], [class*="message-list"]';
  const REPLY_CONTROL_SELECTOR = 'button, [role="button"], [role="menuitem"]';
  const REPLY_OPEN_MENU_SELECTOR = '[role="menu"], .artdeco-dropdown__content--is-open';
  const REPLY_CONTROL_TIMEOUT_MS = 1500;
  const REPLY_PREVIEW_TIMEOUT_MS = 3000;
  const REPLY_PREVIEW_SAMPLE_CHARS = 20;

  function linkedInMessageItems() {
    return [...queryLinkedInNodes('.msg-s-event-listitem', '[class*="event-listitem"]')]
      .map((el) => ({ el, message: parseLinkedInMessageItem(el) }))
      .filter((item) => item.message);
  }

  /** The on-page item for `replyTo` (see LinkedinChatSendService#resolveReply for what each field means); null when it isn't loaded on the page. */
  function findLinkedInReplyTargetItem(replyTo) {
    const snippet = normalizeComposeText(replyTo.snippet);
    const matches = linkedInMessageItems().filter(({ message }) => {
      const text = normalizeComposeText(message.text);
      if (snippet && !text.includes(snippet)) return false;
      if (replyTo.last) return message.sender === 'them';
      return replyTo.sender === undefined || (message.sender === replyTo.sender && text === normalizeComposeText(replyTo.text));
    });
    return matches[matches.length - 1 - (replyTo.occurrenceFromEnd || 0)] || null;
  }

  function linkedInControlLabel(el) {
    return `${el.getAttribute('aria-label') || ''} ${el.getAttribute('title') || ''} ${el.textContent || ''}`.toLowerCase();
  }

  /** Message-own action controls only: a link or button inside the message's body is the sender's content, whatever its label says. */
  function findLinkedInItemControl(item, keywords) {
    const body = item.querySelector('.msg-s-event-listitem__body, [class*="event-listitem__body"]');
    return [...item.querySelectorAll(REPLY_CONTROL_SELECTOR)].find((el) =>
      !(body && body.contains(el)) && keywords.some((k) => linkedInControlLabel(el).includes(k))) || null;
  }

  function findLinkedInOpenMenuReplyControl() {
    for (const menu of document.querySelectorAll(REPLY_OPEN_MENU_SELECTOR)) {
      const control = [...menu.querySelectorAll(REPLY_CONTROL_SELECTOR)].find((el) =>
        REPLY_ACTION_KEYWORDS.some((k) => linkedInControlLabel(el).includes(k)));
      if (control) return control;
    }
    return null;
  }

  /** Where the "Replying to ..." block can live: the compose form and what sits directly above it, minus the box itself. The transcript is excluded, since the target message's own text is there and would pass for a quote. */
  function linkedInComposeAreaElements() {
    const box = findLinkedInComposeBox();
    const form = box && box.closest('form, .msg-form');
    if (!form) return [];
    const above = form.previousElementSibling;
    const aboveIsTranscript = above && (above.matches(REPLY_TRANSCRIPT_SELECTOR) || above.querySelector(REPLY_TRANSCRIPT_SELECTOR));
    return [form, aboveIsTranscript ? null : above].filter(Boolean)
      .flatMap((scope) => [...scope.querySelectorAll('div, section, aside, p, span')])
      .filter((el) => !el.contains(box) && !box.contains(el));
  }

  function isLinkedInReplyPreviewElement(el) {
    const text = (el.textContent || '').toLowerCase();
    return el.matches(REPLY_PREVIEW_SELECTOR) || REPLY_PREVIEW_KEYWORDS.some((k) => text.includes(k));
  }

  /** The target's own text showing up outside the box is the proof; a text-less target (attachment only) can only be checked for a preview existing at all. */
  function linkedInReplyPreviewQuotes(message) {
    const sample = normalizeComposeText(message.text).slice(0, REPLY_PREVIEW_SAMPLE_CHARS);
    return linkedInComposeAreaElements().some((el) =>
      sample ? normalizeComposeText(el.textContent).includes(sample) : isLinkedInReplyPreviewElement(el));
  }

  /**
   * Hovers the target message, clicks its Reply action (directly, or from its overflow menu) and waits for
   * the compose form to quote that exact message. No-op when it already does, so a delayed send can
   * re-check right before clicking Send. Fails rather than falling back: a plain message that was meant as
   * a reply to something specific could read as an answer to the wrong thing.
   */
  async function armLinkedInReply(replyTo) {
    const target = findLinkedInReplyTargetItem(replyTo);
    if (!target) return { ok: false, error: 'the message to reply to is not loaded on the LinkedIn page' };
    if (linkedInReplyPreviewQuotes(target.message)) return { ok: true };
    dispatchHoverEvents(target.el);
    let control = await waitUntil(() => findLinkedInItemControl(target.el, REPLY_ACTION_KEYWORDS), REPLY_CONTROL_TIMEOUT_MS, 100);
    if (!control) {
      const moreActions = findLinkedInItemControl(target.el, REPLY_MORE_ACTIONS_KEYWORDS);
      if (moreActions) {
        moreActions.click();
        control = await waitUntil(findLinkedInOpenMenuReplyControl, REPLY_CONTROL_TIMEOUT_MS, 100);
      }
    }
    if (!control) return { ok: false, error: 'LinkedIn Reply action not found on the target message' };
    control.click();
    const quoted = await waitUntil(() => linkedInReplyPreviewQuotes(target.message), REPLY_PREVIEW_TIMEOUT_MS, 100);
    return quoted ? { ok: true } : { ok: false, error: 'Reply clicked but the compose form did not quote the target message' };
  }

  /** Diagnostic twin of armLinkedInReply (MCP debug tool, messageType DEBUG_LINKEDIN_REPLY_CONTROLS): hovers the latest incoming message and reports what the Reply lookups see, without clicking anything. */
  async function debugLinkedInReplyControls() {
    const target = findLinkedInReplyTargetItem({ last: true });
    if (!target) return { targetFound: false };
    dispatchHoverEvents(target.el);
    await new Promise((r) => setTimeout(r, REPLY_CONTROL_TIMEOUT_MS));
    const preview = linkedInComposeAreaElements().find(isLinkedInReplyPreviewElement);
    return {
      targetFound: true,
      controls: [...target.el.querySelectorAll(REPLY_CONTROL_SELECTOR)].map((el) => ({
        ariaLabel: el.getAttribute('aria-label'), title: el.getAttribute('title'),
        text: (el.textContent || '').trim().slice(0, 60), className: el.className
      })),
      replyControlFound: !!findLinkedInItemControl(target.el, REPLY_ACTION_KEYWORDS),
      moreActionsFound: !!findLinkedInItemControl(target.el, REPLY_MORE_ACTIONS_KEYWORDS),
      preview: preview ? preview.outerHTML.slice(0, 500) : null
    };
  }

  /**
   * Clears LinkedIn's compose box, but only when its current content is an exact match for
   * `expectedText` — i.e. provably our own previously-inserted, now-stale draft (see the "already
   * answered" branch of sendLinkedInReply below), never text the candidate is actively typing
   * themselves. Same execCommand idiom as insertLinkedInReply, this time deleting instead of inserting.
   */
  function clearLinkedInComposeBoxIfMatches(expectedText) {
    const box = document.querySelector('.msg-form__contenteditable[contenteditable="true"], div[role="textbox"][contenteditable="true"]');
    if (!box || (box.textContent || '').trim() !== (expectedText || '').trim()) return false;
    box.focus();
    const range = document.createRange();
    range.selectNodeContents(box);
    const sel = window.getSelection();
    sel.removeAllRanges();
    sel.addRange(range);
    document.execCommand('delete', false);
    return true;
  }

  const SEND_BUTTON_KEYWORDS = ['send', 'отправить', 'wyślij', 'wyslij'];

  /** Locates the compose form's own Send button by real markup first, then by visible text/aria-label (same "real class, then generic fallback" idiom as the rest of the LinkedIn helpers above) — scoped to the form the compose box lives in so a same-labelled button elsewhere on the page is never picked by mistake. */
  function findLinkedInSendButton() {
    const box = document.querySelector('.msg-form__contenteditable[contenteditable="true"], div[role="textbox"][contenteditable="true"]');
    const scope = (box && box.closest('form, .msg-form')) || document;
    const direct = scope.querySelector('.msg-form__send-button, .msg-form__send-btn, button[type="submit"]');
    if (direct) return direct;
    for (const el of scope.querySelectorAll('button')) {
      const label = `${el.textContent || ''} ${el.getAttribute('aria-label') || ''}`.toLowerCase();
      if (SEND_BUTTON_KEYWORDS.some((k) => label.includes(k))) return el;
    }
    return null;
  }

  /**
   * Read-only diagnostic twin of findLinkedInSendButton (MCP debug tool, messageType
   * DEBUG_FIND_SEND_BUTTON): reports whether the compose box's `.closest('form, .msg-form')` scope
   * lookup actually found a scoped ancestor or fell back to the whole `document` — the fallback matters
   * because the inbox list on the left has its own per-row quick-reply forms/submit buttons (see
   * scrapeLinkedInConversationsAcrossFolders), so a `document`-wide `querySelector('button[type="submit"]')`
   * could silently pick one of *those* instead of the open thread's own Send button, letting
   * sendLinkedInReply report `sent: true` off a click that never touched the intended message at all.
   */
  function debugFindLinkedInSendButton() {
    const box = document.querySelector('.msg-form__contenteditable[contenteditable="true"], div[role="textbox"][contenteditable="true"]');
    const scopeEl = box && box.closest('form, .msg-form');
    const scope = scopeEl || document;
    const btn = findLinkedInSendButton();
    return {
      boxFound: !!box,
      scopeFound: !!scopeEl,
      scopeTag: scopeEl ? scopeEl.tagName : null,
      scopeClassName: scopeEl ? scopeEl.className : null,
      chosenButton: btn ? { text: (btn.textContent || '').trim().slice(0, 80), ariaLabel: btn.getAttribute('aria-label'), disabled: btn.disabled, outerHTMLPreview: btn.outerHTML.slice(0, 200) } : null,
      allSubmitButtonsInDocument: [...document.querySelectorAll('button[type="submit"]')].map((el) => ({
        text: (el.textContent || '').trim().slice(0, 60), ariaLabel: el.getAttribute('aria-label'), disabled: el.disabled
      }))
    };
  }

  /** Every `<input type="file">` LinkedIn's own compose toolbar wires up (attach-a-file, add-a-photo — LinkedIn ships them as separate hidden inputs with different `accept` attributes), scoped to the compose form the same way findLinkedInSendButton scopes its own button lookup so a same-typed input elsewhere on the page (e.g. the CV-upload widget on a job posting behind this tab) is never picked by mistake. */
  function findLinkedInComposeFileInputs() {
    const box = document.querySelector('.msg-form__contenteditable[contenteditable="true"], div[role="textbox"][contenteditable="true"]');
    const scope = (box && box.closest('form, .msg-form')) || document;
    return [...scope.querySelectorAll('input[type="file"]')];
  }

  /** Picks whichever of findLinkedInComposeFileInputs' inputs best matches this file's type — LinkedIn's photo input typically declares `accept="image/*"` and rejects anything else, so an image must go there when a separate one exists; everything else goes to the remaining (document/general) input. */
  function pickLinkedInFileInput(inputs, contentType) {
    if (!inputs.length) return null;
    const isImage = (contentType || '').startsWith('image/');
    const imageInput = inputs.find((i) => (i.accept || '').includes('image'));
    const genericInput = inputs.find((i) => i !== imageInput) || inputs[0];
    return isImage ? (imageInput || genericInput) : genericInput;
  }

  /**
   * Same base64→File→DataTransfer idiom as insertFile (used for job-application autofill above), applied
   * to whichever of LinkedIn's own hidden file inputs matches this attachment's type instead of an xpath
   * a caller supplies. Waits for LinkedIn's own pending-attachment chip to render before returning so a
   * caller attaching several files in a row doesn't race LinkedIn's own async upload handling by hitting
   * Send (or attaching the next file into a not-yet-settled form) too soon.
   */
  async function attachFileToLinkedInCompose(dataBase64, fileName, contentType) {
    const input = pickLinkedInFileInput(findLinkedInComposeFileInputs(), contentType);
    if (!input) return { ok: false, error: 'no file input found in the LinkedIn compose form' };
    try {
      const binary = atob(dataBase64);
      const bytes = new Uint8Array(binary.length);
      for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
      const file = new File([bytes], fileName || 'attachment', { type: contentType || 'application/octet-stream' });
      const dt = new DataTransfer();
      dt.items.add(file);
      try {
      input.files = dt.files;
    } catch (_) {}
    if (!input.files || input.files.length === 0) {
      const descriptor = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'files');
      if (descriptor && descriptor.set) {
        descriptor.set.call(input, dt.files);
      }
    }
      input.dispatchEvent(new Event('change', { bubbles: true }));
      input.dispatchEvent(new Event('input', { bubbles: true }));
      const rendered = await waitUntil(() =>
        document.querySelector('[class*="attachment-item"], [class*="attachment-card"], [class*="file-upload-preview"], [class*="msg-form__attachment"]'),
        4000, 150);
      return rendered ? { ok: true } : { ok: false, error: 'file input accepted the file but no attachment preview appeared' };
    } catch (e) {
      return { ok: false, error: e.message };
    }
  }

  /** Attaches each of `attachments` ({name, contentType, dataBase64}) one at a time (LinkedIn's own upload handling is async per-file, see attachFileToLinkedInCompose) and reports per-file success so a caller knows exactly which ones actually landed before it decides whether to still hit Send. */
  async function attachFilesToLinkedInCompose(attachments) {
    const results = [];
    for (const a of attachments || []) {
      const res = await attachFileToLinkedInCompose(a.dataBase64, a.name || a.fileName, a.contentType);
      results.push({ name: a.name || a.fileName, ok: res.ok, error: res.error });
    }
    return results;
  }

  const INMAIL_ACCEPT_KEYWORDS = ['accept', 'interested'];

  /** An unaccepted InMail locks the compose form until its banner's Accept/Interested button is clicked — click it (if present) and give the form a beat to unlock. Returns whether a button was clicked. */
  async function acceptLinkedInInmailIfPresent() {
    let btn = document.querySelector('button[data-control-name="accept_inmail"], .msg-inmail-accept-button');
    if (!btn) {
      btn = [...document.querySelectorAll('.msg-s-message-list-container button, .msg-thread button')].find((el) => {
        const label = (el.textContent || '').trim().toLowerCase();
        return INMAIL_ACCEPT_KEYWORDS.some((k) => label === k || label.startsWith(`${k} `));
      });
    }
    if (!btn || btn.disabled) return false;
    btn.click();
    await new Promise((r) => setTimeout(r, 500));
    return true;
  }

  /**
   * Inserts the reply into the open conversation's compose box, attaches any `attachments` ({name,
   * contentType, dataBase64}) via attachFilesToLinkedInCompose, and once LinkedIn's own Send button
   * enables itself (it starts disabled until the box has content or an attachment — the input event
   * insertLinkedInReply fires, or LinkedIn's own attachment handling, drives that, but its own React
   * state update lands a beat later), clicks it. This is the one place in the extension that actually
   * sends a LinkedIn message rather than leaving it for the candidate to send — only wired to the manual
   * "LinkedIn Assistant" panel's explicit "Approve & Send" button and chat_send_message, never to the
   * unattended Auto-Check draft list or the goal-directed browser agent.
   */
  async function insertAndSendLinkedInReply(text, attachments, replyTo) {
    // Armed before anything else lands in the form, and failing here leaves nothing behind to clean up.
    const replyInmailAccepted = replyTo ? await acceptLinkedInInmailIfPresent() : false;
    if (replyTo) {
      const armed = await armLinkedInReply(replyTo);
      if (!armed.ok) return { inserted: false, sent: false, error: armed.error, attachmentResults: [] };
    }
    const attachmentResults = attachments && attachments.length ? await attachFilesToLinkedInCompose(attachments) : [];
    const insert = text ? await prepareAndInsertLinkedInReply(text) : { ok: false, inmailAccepted: await acceptLinkedInInmailIfPresent() };
    const inmailAccepted = replyInmailAccepted || insert.inmailAccepted;
    if (!insert.ok && !attachmentResults.some((r) => r.ok)) {
      return { inserted: false, sent: false, error: insert.error || 'nothing was inserted', attachmentResults };
    }
    const waitForEnabledSendButton = () => waitUntil(() => {
      const candidate = findLinkedInSendButton();
      return candidate && !candidate.disabled ? candidate : null;
    }, 5000, 100);
    let btn = await waitForEnabledSendButton();
    if (!btn) return { inserted: true, sent: false, error: 'Send button disabled / InMail prompt not accepted', attachmentResults };
    // LinkedIn's button un-disables a beat before its React submit handler sees the new box content, so a
    // click fired the instant it enables is sometimes silently ignored (text stays in the box, nothing posts).
    await new Promise((r) => setTimeout(r, 400));
    btn.click();
    // Retry the click only while our own text is provably still sitting unsent in the compose box — never
    // after it left the box, so a slow-but-successful post can't be sent twice.
    const SEND_CLICK_RETRIES = 2;
    for (let attempt = 0; text && attempt < SEND_CLICK_RETRIES; attempt++) {
      const landed = await waitUntil(() => {
        const box = document.querySelector('.msg-form__contenteditable[contenteditable="true"], div[role="textbox"][contenteditable="true"]');
        return box && (box.textContent || '').replace(/\s+/g, ' ').trim() !== text.replace(/\s+/g, ' ').trim() ? true : null;
      }, 2500, 250);
      if (landed) break; // box changed/emptied — the click landed
      const retryBtn = await waitForEnabledSendButton();
      if (!retryBtn) break;
      btn = retryBtn;
      btn.click();
    }
    // Two-factor confirmation: the transcript can lag behind the actual send (websocket delay, DOM
    // formatting differences), so either signal counts — (A) the compose box emptied (LinkedIn's form
    // accepted and posted it), or (B) the message shows up in the transcript. Attachment-only sends have
    // no text to clear, so they rely on (B) alone.
    const verifiedBy = await waitUntil(() => {
      if (text) {
        const box = findLinkedInComposeBox();
        if (box && normalizeComposeText(box.textContent) === '') return SEND_VERIFIED_BY.COMPOSE_CLEARED;
      }
      return transcriptShowsSentMessage(text) ? SEND_VERIFIED_BY.TRANSCRIPT_MATCH : null;
    }, SEND_CONFIRM_TIMEOUT_MS, SEND_CONFIRM_POLL_MS);
    if (!verifiedBy) {
      const box = findLinkedInComposeBox();
      const stillInBox = text && box && normalizeComposeText(box.textContent).length > 0;
      return { inserted: true, sent: false, inmailAccepted, attachmentResults,
        error: stillInBox ? 'Send clicked but text remained in compose box (send blocked by LinkedIn)' : 'Send timed out without confirmation' };
    }
    return { inserted: true, sent: true, verifiedBy, inmailAccepted, attachmentResults };
  }

  const SEND_CONFIRM_TIMEOUT_MS = 4000;
  const SEND_CONFIRM_POLL_MS = 300;
  const SEND_TRANSCRIPT_SAMPLE_CHARS = 40;
  const SEND_TRANSCRIPT_TAIL_EVENTS = 3;
  const SEND_VERIFIED_BY = Object.freeze({ COMPOSE_CLEARED: 'compose_cleared', TRANSCRIPT_MATCH: 'transcript_match' });

  function findLinkedInComposeBox() {
    return document.querySelector('.msg-form__contenteditable[contenteditable="true"], div[role="textbox"][contenteditable="true"]');
  }

  /**
   * Loose transcript check: the last 'me' message (via scrapeLinkedInChat) or one of the last few raw
   * message-event nodes contains the first SEND_TRANSCRIPT_SAMPLE_CHARS of the text. Only the tail is
   * inspected so an older identical message can't produce a false positive. Attachment-only (no text):
   * the last 'me' message carries an attachment.
   */
  function transcriptShowsSentMessage(text) {
    const messages = scrapeLinkedInChat();
    const last = messages[messages.length - 1];
    if (!text) return !!(last && last.sender === 'me' && last.attachments && last.attachments.length);
    const sample = normalizeComposeText(text).slice(0, SEND_TRANSCRIPT_SAMPLE_CHARS);
    if (last && last.sender === 'me' && normalizeComposeText(last.text).includes(sample)) return true;
    const events = [...document.querySelectorAll('.msg-s-message-list__event, .msg-s-event-listitem')].slice(-SEND_TRANSCRIPT_TAIL_EVENTS);
    return events.some((el) => normalizeComposeText(el.innerText).includes(sample));
  }

  /**
   * Clicks the currently-open conversation's own Send button on whatever is sitting in the compose box
   * right now — never types anything itself, so a candidate's own edit (or clearing of the box) is
   * always respected. Shared by sendCurrentDraftInConversation below (which re-opens a specific
   * conversation first) and the side panel's own "current user" auto-send countdown
   * (SEND_LINKEDIN_REPLY), which never needs to re-open anything since it only ever fires against the
   * tab that's already showing the conversation it just drafted for.
   */
  async function sendLinkedInReply(expectedText, replyTo) {
    // The candidate may have already replied themselves (typed their own message and hit LinkedIn's own
    // Send button) in the time between the draft being inserted and this auto-send firing — the compose
    // box goes empty either way, so an empty-box check alone can't tell "already answered" apart from
    // "just not ready yet", and a caller that treats both the same keeps retrying forever, repeatedly
    // re-opening/switching this conversation. Checking the transcript's last message directly tells them
    // apart: if it's already 'me', the candidate answered — stop, don't retry.
    // An explicit reply target is exempt: quoting an older message after the candidate's own last one is
    // the point of it, and being reported as "already answered" would silently drop it.
    const messages = scrapeLinkedInChat();
    if (!replyTo && messages.length && messages[messages.length - 1].sender === 'me') {
      // The same unanswered message can occasionally get drafted twice (a race between two of the
      // background watches — see ARCHITECTURE.md's "Managed contacts" section): one draft's send already
      // landed as the real 'me' message above, but a second, differently-worded draft can still be
      // sitting unsent in the compose box. Left alone, that text sits there forever, reading as a hang.
      // Only clear it when it's provably that known-stale draft (exact text match) — never text the
      // candidate is actively composing themselves.
      const staleDraftCleared = expectedText ? clearLinkedInComposeBoxIfMatches(expectedText) : false;
      return { sent: false, alreadyAnswered: true, staleDraftCleared };
    }
    if (replyTo) {
      // The quote can be lost while the draft waits out its delay (e.g. the thread was switched away and back).
      const armed = await armLinkedInReply(replyTo);
      if (!armed.ok) return { sent: false, alreadyAnswered: false, error: armed.error };
    }
    const box = await waitUntil(() =>
      document.querySelector('.msg-form__contenteditable[contenteditable="true"], div[role="textbox"][contenteditable="true"]'));
    if (!box || !(box.textContent || '').trim()) return { sent: false, alreadyAnswered: false }; // no box, or candidate cleared it — nothing to send
    const btn = await waitUntil(() => {
      const candidate = findLinkedInSendButton();
      return candidate && !candidate.disabled ? candidate : null;
    }, 2000, 100);
    if (!btn) return { sent: false, alreadyAnswered: false };
    btn.click();
    return { sent: true, alreadyAnswered: false };
  }

  /**
   * Re-opens the given conversation and clicks its own Send button on whatever is currently sitting in
   * the compose box. Backs the LinkedIn Auto-Check "allow auto answers" timeout
   * (background.js#processLinkedinAutoSend): a confident draft that's sat untouched past the configured
   * timeout gets sent as-is via this, not by re-running insertAndSendLinkedInReply.
   */
  async function sendCurrentDraftInConversation(id, folder, expectedText, expectedName) {
    if (!(await openLinkedInThread(id, folder, expectedName))) return { sent: false, alreadyAnswered: false };
    return sendLinkedInReply(expectedText);
  }

  // ---- Facebook group post collector ---------------------------------------------------------------
  // MVP, storage-only: reads whatever Facebook page is currently open — either the aggregated
  // cross-group feed (facebook.com/groups/feed/, which shows posts from every group the account
  // belongs to, public or private, each tagged with its source group) or a single group's own feed —
  // into raw post rows. No relevance filtering happens here or server-side yet, see
  // chrome-extension/ARCHITECTURE.md. `[role="article"]` is used as the primary post selector rather
  // than any class name: Facebook's DOM uses hashed, frequently-rotated classes far more aggressively
  // than LinkedIn's, but this ARIA role has stayed stable for years. Expect this to need live
  // iteration via the `facebook_debug_scrape` MCP tool once tried against a real page, same as
  // LinkedIn's own selectors did (see scrapeLinkedInChat's history above).

  // Reserved first-path-segments under /groups/ that are Facebook's own pages, not a group id —
  // without this, e.g. /groups/feed/ (the aggregated cross-group feed) is misread as a single group
  // named "feed", which then overrides every post's real per-post group with the feed page itself.
  const FACEBOOK_GROUPS_RESERVED_SEGMENTS = new Set(['feed', 'discover', 'joins', 'create', 'notifications', 'moderation']);

  /** Guards every SCRAPE_FACEBOOK_ and FACEBOOK_SCROLL_LOAD_MORE handler below against running on a frame
   * that isn't actually facebook.com — manifest.json's `matches: ["<all_urls>"]` + `all_frames: true`
   * means this exact content.js also runs inside every ad/chat iframe on a Facebook tab (see the
   * frame-targeting fix in chrome-extension/ARCHITECTURE.md) and, in principle, inside any other page's
   * frames too if one of these message types were ever sent to the wrong tab. Callers already gate on
   * the tab's URL before sending (sidepanel.js's isFacebookUrl checks, FacebookCollectRun always
   * navigating its own tab to facebook.com first), so this is defense-in-depth, not the only guard —
   * same "don't trust the caller alone" posture as the Browser Agent's own risky-click keyword gate. */
  function isFacebookPage() {
    return /(^|\.)facebook\.com$/.test(location.hostname);
  }

  /** Group identity when the open page IS a single group's own feed (not the aggregated cross-group feed) — read once from the page itself since it isn't repeated per-post the way it is on the aggregated feed. */
  function currentFacebookGroupFromPage() {
    const match = location.pathname.match(/^\/groups\/([^/]+)\/?$/);
    if (!match || FACEBOOK_GROUPS_RESERVED_SEGMENTS.has(match[1])) return null;
    return {
      groupUrl: `${location.origin}/groups/${match[1]}/`,
      // document.title carries a leading "(N) " unread-notification-count badge (tab title, Chrome's
      // own convention) ahead of the actual group name, alongside the trailing "| Facebook" suffix.
      groupName: (document.title || '').replace(/^\(\d+\)\s*/, '').replace(/\s*\|\s*Facebook$/, '').trim()
    };
  }

  // Facebook truncates long post bodies behind an inline "See more"-style toggle (`[role="button"]`,
  // localized — Russian UI shows "Ещё"). Clicking it swaps in the full text in place, then relabels
  // itself to a "Hide"-style toggle appended right after the now-full text with no separating
  // whitespace — both label sets below, matched case-insensitively against the whole trimmed button text.
  const FACEBOOK_SEE_MORE_LABELS = new Set(['ещё', 'показать ещё', 'see more', 'show more']);
  const FACEBOOK_HIDE_LABELS = new Set(['скрыть', 'hide', 'see less', 'show less']);

  // First-three-letters-of-the-Russian-month lookup — deliberately keyed on a 3-letter prefix so it
  // matches both nominative ("август") and genitive ("августа") forms without needing two full lists.
  const FACEBOOK_RU_MONTH_PREFIXES = {
    'янв': 0, 'фев': 1, 'мар': 2, 'апр': 3, 'май': 4, 'июн': 5,
    'июл': 6, 'авг': 7, 'сен': 8, 'окт': 9, 'ноя': 10, 'дек': 11
  };

  /** Best-effort age of a post in hours from its raw postedAtText — a short relative label ("4 ч.", "12 мин.") or a full Russian date ("Воскресенье, 16 август 2026 г. в 02:08"). Returns null when unparseable, which callers treat as "keep" (don't risk dropping real content on an uncertain parse), not "reject". Used by both the manual scrape button and the "collect all groups" crawl to only keep posts within the /fbgroups page's "За последние, ч" window (see ExtensionApiController#facebookMaxAgeHours). */
  function facebookPostAgeHours(postedAtText) {
    const text = (postedAtText || '').trim();
    if (!text) return null;
    const relative = text.match(/^(\d+)\s*(мин|ч|д|нед|мес|г)/i);
    if (relative) {
      const hoursPerUnit = { 'мин': 1 / 60, 'ч': 1, 'д': 24, 'нед': 24 * 7, 'мес': 24 * 30, 'г': 24 * 365 };
      const perUnit = hoursPerUnit[relative[2].toLowerCase()];
      if (perUnit) return parseInt(relative[1], 10) * perUnit;
    }
    const full = text.match(/(\d{1,2})\s+([а-яё]+)\s+(\d{4})\s*г\.?\s*в\s*(\d{1,2}):(\d{2})/i);
    if (full) {
      const month = FACEBOOK_RU_MONTH_PREFIXES[full[2].toLowerCase().slice(0, 3)];
      if (month !== undefined) {
        const date = new Date(parseInt(full[3], 10), month, parseInt(full[1], 10), parseInt(full[4], 10), parseInt(full[5], 10));
        return (Date.now() - date.getTime()) / 3600000;
      }
    }
    // Same-year posts render with no year and no "г." marker at all ("3 август в 15:38") — distinct from
    // both the relative and full-date formats above. Assumes the current year; if that lands more than a
    // day in the future (the post is actually from Dec of last year and today is early January), steps
    // back one year.
    const noYear = text.match(/(\d{1,2})\s+([а-яё]+)\s+в\s+(\d{1,2}):(\d{2})/i);
    if (noYear) {
      const month = FACEBOOK_RU_MONTH_PREFIXES[noYear[2].toLowerCase().slice(0, 3)];
      if (month !== undefined) {
        const now = new Date();
        let date = new Date(now.getFullYear(), month, parseInt(noYear[1], 10), parseInt(noYear[3], 10), parseInt(noYear[4], 10));
        if (date.getTime() - now.getTime() > 24 * 3600000) date.setFullYear(date.getFullYear() - 1);
        return (Date.now() - date.getTime()) / 3600000;
      }
    }
    const parsed = Date.parse(text);
    return isNaN(parsed) ? null : (Date.now() - parsed) / 3600000;
  }

  function findFacebookToggleButton(container, labels) {
    if (!container) return null;
    for (const btn of container.querySelectorAll('[role="button"]')) {
      if (labels.has((btn.textContent || '').trim().toLowerCase())) return btn;
    }
    return null;
  }

  const FACEBOOK_LINK_REDIRECT_HOSTS = new Set(['l.facebook.com', 'lm.facebook.com']);

  /** Resolves a post-body anchor's true external target, unwrapping Facebook's l.facebook.com/lm.facebook.com
   * click-redirect wrapper (the real target sits url-encoded in its `u` query param). Returns null for anchors
   * that are internal Facebook links (hashtags, mentions, group/profile links) — those should keep their own
   * display text rather than being replaced with a raw href. */
  function resolveFacebookPostLinkUrl(a) {
    const href = a.getAttribute('href');
    if (!href) return null;
    let url;
    try {
      url = new URL(href, location.href);
    } catch {
      return null;
    }
    if (FACEBOOK_LINK_REDIRECT_HOSTS.has(url.hostname)) {
      const target = url.searchParams.get('u');
      if (!target) return null;
      try {
        url = new URL(target);
      } catch {
        return null;
      }
    }
    if (/(^|\.)facebook\.com$/.test(url.hostname) || /(^|\.)fb\.com$/.test(url.hostname)) return null;
    return url.href;
  }

  /** Rebuilds a post body's plain text while swapping any external link's visible text — often truncated by
   * Facebook itself, e.g. "example.com/.../post-title..." — for its real resolved URL, so the stored text
   * carries a usable full URL instead of Facebook's own display truncation. Internal links (hashtags,
   * mentions, "See more") are left as their own text since replacing them with a raw href would lose meaning. */
  function buildFacebookPostText(container) {
    let text = '';
    (function walk(node) {
      if (node.nodeType === Node.TEXT_NODE) {
        text += node.textContent;
        return;
      }
      if (node.nodeType !== Node.ELEMENT_NODE) return;
      if (node.tagName === 'A') {
        text += resolveFacebookPostLinkUrl(node) || node.textContent || '';
        return;
      }
      for (const child of node.childNodes) walk(child);
    })(container);
    return text.trim();
  }

  /** Best-effort single-post extraction from one `[role="article"]` node. Returns null if no identifiable/dedupable permalink id is found — such a post is skipped rather than stored under a synthetic, non-stable id. Async: expands a truncated post body's "See more" toggle first, since a scraped post is otherwise silently cut off mid-sentence. */
  async function extractFacebookPost(el, pageGroup) {
    const links = [...el.querySelectorAll('a[href]')];
    const permalinkLink = links.find((a) => /\/(posts|permalink)\/\d+|[?&](fbid|story_fbid)=\d+/.test(a.getAttribute('href') || ''));
    if (!permalinkLink) return null;
    const postUrl = new URL(permalinkLink.getAttribute('href'), location.href).href;
    const idMatch = postUrl.match(/\/(?:posts|permalink)\/(\d+)/) || postUrl.match(/[?&](?:fbid|story_fbid)=(\d+)/);
    const externalPostId = idMatch ? idMatch[1] : null;
    if (!externalPostId) return null;

    // Multiple links can point at the same group URL (a bare avatar link with no text, plus the actual
    // "posted in [Group Name]" text link) — prefer whichever has visible text over the first match.
    const groupLinks = links.filter((a) => /^\/groups\/[^/]+\/?$/.test(new URL(a.getAttribute('href'), location.href).pathname));
    const groupLink = groupLinks.find((a) => (a.textContent || '').trim()) || groupLinks[0];
    const group = pageGroup || (groupLink
      ? { groupUrl: new URL(groupLink.getAttribute('href'), location.href).href, groupName: (groupLink.textContent || '').trim() }
      : { groupUrl: '', groupName: '' });

    const authorLink = links.find((a) => a !== permalinkLink && a !== groupLink && (a.textContent || '').trim()
      && !/^\/groups\/[^/]+\/?$/.test(new URL(a.getAttribute('href'), location.href).pathname));
    const author = authorLink ? (authorLink.textContent || '').trim() : '';
    const authorUrl = authorLink ? new URL(authorLink.getAttribute('href'), location.href).href : '';

    const messageEl = el.querySelector('[data-ad-preview="message"]');
    const seeMoreButton = findFacebookToggleButton(messageEl || el, FACEBOOK_SEE_MORE_LABELS);
    if (seeMoreButton) {
      seeMoreButton.click();
      // Facebook swaps in the full text via a React re-render, not synchronously on click.
      await new Promise((resolve) => setTimeout(resolve, 300));
    }

    let text = messageEl ? buildFacebookPostText(messageEl) : '';
    if (!text) {
      // No dedicated message container found — fall back to the longest `dir="auto"` block in the
      // article, since Facebook wraps arbitrary text runs in these and the post body is reliably the
      // longest one (UI chrome like "Like"/"Comment"/"Share" is short).
      const candidates = [...el.querySelectorAll('div[dir="auto"]')].map((d) => buildFacebookPostText(d)).filter(Boolean);
      text = candidates.sort((a, b) => b.length - a.length)[0] || '';
    }
    if (seeMoreButton) {
      // The now-expanded text ends with the toggle's own relabeled "Hide" text glued on with no
      // separator — strip it back off so it isn't scraped as if it were part of the post body.
      for (const label of FACEBOOK_HIDE_LABELS) {
        if (text.toLowerCase().endsWith(label)) {
          text = text.slice(0, text.length - label.length).trim();
          break;
        }
      }
    }

    const timeEl = el.querySelector('a[aria-label] abbr, abbr[aria-label]');
    let postedAtText = timeEl ? (timeEl.getAttribute('aria-label') || timeEl.textContent || '').trim() : '';
    if (!postedAtText) {
      // Current Facebook markup has no <abbr> — the permalink link itself is usually the relative-time
      // label (e.g. "4 ч."), so fall back to its own text/aria-label when short enough to plausibly be one.
      const permalinkText = (permalinkLink.getAttribute('aria-label') || permalinkLink.textContent || '').trim();
      if (permalinkText && permalinkText.length <= 40) postedAtText = permalinkText;
    }

    return { externalPostId, groupName: group.groupName, groupUrl: group.groupUrl, author, authorUrl, text, postUrl, postedAtText };
  }

  /** `maxAgeHours`, when given, drops any post older than that (see facebookPostAgeHours) so a scrape only keeps/ingests posts as recent as the /fbgroups page's "За последние, ч" window — both the manual "Scrape posts on this page" button and the "collect all groups" crawl pass it in, fetched fresh from ExtensionApiController#facebookMaxAgeHours before each scrape. */
  async function scrapeFacebookPosts(maxAgeHours) {
    const pageGroup = currentFacebookGroupFromPage();
    const posts = [];
    const articles = [...document.querySelectorAll('[role="article"]')].filter((el) =>
      // Comments render as their own nested [role="article"] inside the post's article subtree, and
      // their permalink resolves to the parent post's id (with a ?comment_id= suffix) — without this
      // guard every comment gets scraped as if it were a duplicate/garbled top-level post.
      !(el.parentElement && el.parentElement.closest('[role="article"]')));
    // Sequential, not Promise.all: extractFacebookPost may click a "See more" toggle and wait for it
    // to render, and clicking every post's toggle at once risks tripping Facebook's bot heuristics.
    for (const el of articles) {
      try {
        const post = await extractFacebookPost(el, pageGroup);
        if (!post || !post.text) continue;
        if (maxAgeHours != null) {
          const age = facebookPostAgeHours(post.postedAtText);
          if (age !== null && age > maxAgeHours) continue;
        }
        posts.push(post);
      } catch (e) {
        // best-effort per post — a malformed/unexpected article shouldn't drop the whole scrape
      }
    }
    return posts;
  }

  /** Reads "your groups" (facebook.com/groups/joins/) into [{groupUrl, groupName}], deduped by URL — feeds the "collect all groups" batch crawl in background.js. Same reserved-segment guard as currentFacebookGroupFromPage, since that page also links to /groups/feed/, /groups/discover/, etc. alongside real groups. */
  function scrapeFacebookGroupList() {
    const seen = new Set();
    const groups = [];
    document.querySelectorAll('a[href]').forEach((a) => {
      let url;
      try {
        url = new URL(a.getAttribute('href'), location.href);
      } catch (e) {
        return;
      }
      const match = url.pathname.match(/^\/groups\/([^/]+)\/?$/);
      if (!match || FACEBOOK_GROUPS_RESERVED_SEGMENTS.has(match[1])) return;
      // On /groups/joins/ the anchor's own textContent concatenates the whole card with no separators
      // (unread badge + group name + latest-message preview + reaction counts) — the group name itself
      // is reliably the first non-empty span[dir="auto"] inside it, so prefer that over the raw blob.
      const nameSpan = [...a.querySelectorAll('span[dir="auto"]')].map((s) => (s.textContent || '').trim()).find(Boolean);
      const groupName = nameSpan || (a.textContent || '').trim();
      if (!groupName) return;
      const groupUrl = `${url.origin}${url.pathname}`;
      if (seen.has(groupUrl)) return;
      seen.add(groupUrl);
      groups.push({ groupUrl, groupName });
    });
    return groups;
  }

  /** Scrolls to the bottom `rounds` times with a random 3-10s "reading" pause between each — same range as background.js's FacebookCollectRun#pauseBeforeNextGroup, so a scroll-then-wait-then-scroll pattern doesn't read as a fixed-interval bot any more than the between-group navigation does — so Facebook's lazy-loaded feed (both a group's post list and the groups-you're-in list) actually renders enough content for scrapeFacebookPosts/scrapeFacebookGroupList to find beyond what's visible on initial load. Capped at 10 rounds regardless of what's requested — this runs unattended during the "collect all groups" crawl, not worth risking a runaway scroll loop on a malformed request. */
  async function scrollToLoadMorePosts(rounds) {
    const n = Math.max(1, Math.min(rounds || 3, 10));
    for (let i = 0; i < n; i++) {
      window.scrollTo(0, document.body.scrollHeight);
      const delayMs = 3000 + Math.floor(Math.random() * 7000);
      await new Promise((resolve) => setTimeout(resolve, delayMs));
    }
  }

  /** Diagnostic twin of scrapeFacebookPosts, same purpose as debugScrapeLinkedInChat above — reports raw article count and a per-post extraction sample (including failures) so a scraping gap can be diagnosed without separate browser automation. */
  async function debugScrapeFacebookPosts() {
    const pageGroup = currentFacebookGroupFromPage();
    const articles = document.querySelectorAll('[role="article"]');
    const topLevelArticles = [...articles].filter((el) => !(el.parentElement && el.parentElement.closest('[role="article"]')));
    const sample = [];
    for (const el of topLevelArticles.slice(0, 5)) {
      let extracted = null;
      let error = null;
      try {
        extracted = await extractFacebookPost(el, pageGroup);
      } catch (e) {
        error = e.message;
      }
      sample.push({ textPreview: (el.textContent || '').trim().slice(0, 150), extracted, error });
    }
    return {
      url: location.href,
      isFacebookGroupsFeedUrl: /\/groups\/feed\/?$/.test(location.pathname),
      isFacebookSingleGroupUrl: !!pageGroup,
      articleCount: articles.length,
      topLevelArticleCount: topLevelArticles.length,
      sample,
      scrapeFacebookPostsResult: await scrapeFacebookPosts()
    };
  }

  // ---- Browser agent action layer -----------------------------------------------------------------
  // Generic low-level actions (read/click/type/scroll/navigate) that a goal-directed agent can drive
  // this tab with, independent of any one site's markup — the LinkedIn-specific scraping above stays
  // as-is for the existing Auto-Check/Assistant features, this is a separate, site-agnostic layer for
  // background.js's AgentRun. Elements are (re)stamped with a `data-agent-id` on every
  // AGENT_READ_PAGE call, so an id is only ever valid until the next read — which is fine, since the
  // driving loop always reads again right after executing an action anyway.

  const AGENT_INTERACTIVE_SELECTOR = 'a[href], button, input, textarea, select, summary, ' +
      '[role="button"], [role="link"], [role="tab"], [role="checkbox"], [role="menuitem"], ' +
      '[contenteditable="true"], [tabindex]:not([tabindex="-1"])';
  const AGENT_MAX_ELEMENTS = 200;
  const AGENT_FORM_FIELD_SELECTOR = 'input:not([type="hidden"]), textarea, select';

  function agentElementVisible(el) {
    const rect = el.getBoundingClientRect();
    if (rect.width <= 0 || rect.height <= 0) return false;
    const style = getComputedStyle(el);
    return style.visibility !== 'hidden' && style.display !== 'none';
  }

  /** Prefers the element's own visible text; falls back to attributes that describe purpose without visible text (icon buttons, inputs). */
  function agentElementLabel(el) {
    const text = (el.innerText || el.textContent || '').trim().replace(/\s+/g, ' ').slice(0, 120);
    if (text) return text;
    const fallback = el.getAttribute('aria-label') || el.getAttribute('placeholder')
        || el.getAttribute('title') || el.value || '';
    return String(fallback).trim().slice(0, 120);
  }

  const AGENT_STYLED_INPUT_TYPES = new Set(['checkbox', 'radio']);
  const AGENT_FILE_INPUT_TYPE = 'file';

  /** True when an ancestor is not rendered at all (display:none / hidden attribute): an inactive wizard step. Memoized per read. */
  function isInInactiveContainer(el, cache) {
    const parent = el.parentElement;
    if (!parent || parent === document.body) return false;
    if (cache.has(parent)) return cache.get(parent);
    const inactive = parent.hidden || getComputedStyle(parent).display === 'none' || isInInactiveContainer(parent, cache);
    cache.set(parent, inactive);
    return inactive;
  }

  /** An invisible control still worth listing: a file input, or a styled-away checkbox/radio whose label/wrapper is visible, on the active step. */
  function isActiveStepStyledControl(el, cache) {
    if (isInInactiveContainer(el, cache)) return false;
    const type = (el.getAttribute('type') || '').toLowerCase();
    if (type === AGENT_FILE_INPUT_TYPE) return true;
    if (!AGENT_STYLED_INPUT_TYPES.has(type)) return false;
    const wrapper = el.labels?.[0] || el.closest('label') || el.parentElement;
    return !!wrapper && agentElementVisible(wrapper);
  }

  /** Serializes every visible interactive element (within `root`, the whole page by default) into a compact list an LLM can reason over, plus the page's own url/title for orientation. Capped at AGENT_MAX_ELEMENTS so a huge feed page doesn't blow up the prompt. Stamps from the previous read are cleared first so a scoped read can't leave two elements sharing one id. */
  function readAgentPage(root = document, { describeFields = false, includeHiddenFields = false } = {}) {
    document.querySelectorAll('[data-agent-id]').forEach((el) => el.removeAttribute('data-agent-id'));
    // describeFields also lists invisible form controls (flagged visible:false) so styled-away inputs can be told apart:
    // only those that matter on the active step unless includeHiddenFields asks for every one (honeypots, inactive wizard steps).
    const inactiveCache = new WeakMap();
    const keepHiddenField = (el) => el.matches(AGENT_FORM_FIELD_SELECTOR)
        && (includeHiddenFields || isActiveStepStyledControl(el, inactiveCache));
    const nodes = Array.from(root.querySelectorAll(AGENT_INTERACTIVE_SELECTOR))
        .filter((el) => agentElementVisible(el) || (describeFields && keepHiddenField(el)))
        .slice(0, AGENT_MAX_ELEMENTS);
    const elements = nodes.map((el, i) => {
      const id = `n${i}`;
      el.setAttribute('data-agent-id', id);
      return {
        id,
        tag: el.tagName.toLowerCase(),
        type: el.getAttribute('type') || undefined,
        role: el.getAttribute('role') || undefined,
        text: agentElementLabel(el),
        href: el.tagName === 'A' ? el.getAttribute('href') : undefined,
        editable: el.isContentEditable || el instanceof HTMLInputElement || el instanceof HTMLTextAreaElement,
        ...(describeFields ? describeBrowserField(el) : {})
      };
    });
    return { url: location.href, title: document.title, elements };
  }

  /** targetId (an id stamped by the most recent readAgentPage) is used when given; selector (an XPath computed by computeXPath at recording time) is the fallback a deterministic ApplyFlow replay uses instead, since a replay never calls readAgentPage first. */
  function findAgentElement(targetId, selector) {
    if (targetId) {
      const el = document.querySelector(`[data-agent-id="${CSS.escape(String(targetId))}"]`);
      if (el) return el;
    }
    if (selector) {
      try {
        return document.evaluate(selector, document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null).singleNodeValue;
      } catch (e) {
        return null;
      }
    }
    return null;
  }

  async function findAgentElementAsync(targetId, selector, maxWaitMs = 5000) {
    const start = Date.now();
    while (Date.now() - start < maxWaitMs) {
      const el = findAgentElement(targetId, selector);
      if (el) return el;
      await new Promise((r) => setTimeout(r, 250));
    }
    return null;
  }

  /** Writes text into either a plain input/textarea or a contenteditable box — same execCommand idiom as insertLinkedInReply above, since that's the only way to inject text that also fires the native input events a rich-text editor listens for. */
  function agentTypeInto(el, value) {
    el.scrollIntoView({ block: 'center' });
    el.focus();
    if (el.isContentEditable) {
      const range = document.createRange();
      range.selectNodeContents(el);
      const sel = window.getSelection();
      sel.removeAllRanges();
      sel.addRange(range);
      document.execCommand('insertText', false, value || '');
    } else {
      el.value = value || '';
      el.dispatchEvent(new Event('input', { bubbles: true }));
      el.dispatchEvent(new Event('change', { bubbles: true }));
    }
  }

  /**
   * Per-vendor captcha descriptors for the pre-submit gate (waitForCaptchaResolved). `widget` finds the
   * challenge on the page; `token` is the hidden field the vendor's own script fills once the challenge is
   * passed (by the human, or silently for invisible/low-risk variants). The checkbox's aria-checked lives
   * inside a cross-origin iframe the top frame can't read, so the token field is the only reliable signal.
   * Add a vendor by appending a row — nothing else changes.
   */
  const CAPTCHA_VENDORS = Object.freeze([
    { name: 'reCAPTCHA', widget: 'iframe[src*="google.com/recaptcha/api2/anchor"], iframe[src*="recaptcha.net/recaptcha"], .g-recaptcha', token: 'textarea[name="g-recaptcha-response"]' },
    { name: 'hCaptcha', widget: 'iframe[src*="hcaptcha.com"], .h-captcha', token: 'textarea[name="h-captcha-response"]' },
    { name: 'Turnstile', widget: 'iframe[src*="challenges.cloudflare.com"], .cf-turnstile', token: 'input[name="cf-turnstile-response"]' }
  ]);
  // Interstitials with no response-token field (DataDome) — their mere presence after submit means blocked.
  const TOKENLESS_CAPTCHA_SELECTORS = Object.freeze(['iframe[src*="captcha-delivery"]', '#ddv1-captcha-container']);
  const CAPTCHA_LOG_PREFIX = '[CaptchaGate]';
  const CAPTCHA_POLL_INTERVAL_MS = 500;
  const CAPTCHA_DEFAULT_TIMEOUT_MS = 15000;

  function safeQueryAll(selector) {
    try { return Array.from(document.querySelectorAll(selector)); } catch (e) { return []; }
  }

  /** Returns { present, solved, vendors } — `solved` is true only when every present vendor has a non-empty token. */
  function getCaptchaState() {
    const vendors = CAPTCHA_VENDORS
      .filter((v) => safeQueryAll(v.widget).length > 0)
      .map((v) => ({ name: v.name, solved: safeQueryAll(v.token).some((el) => (el.value || '').trim().length > 0) }));
    return { present: vendors.length > 0, solved: vendors.every((v) => v.solved), vendors };
  }

  /**
   * Resolves once no unsolved captcha remains on the page, or once `timeoutMs` elapses. A MutationObserver
   * catches widgets injected late; polling covers token fills (setting .value fires no mutation). Never
   * interacts with the widget — it only waits for the vendor's own script (or the human) to fill the token.
   */
  function waitForCaptchaResolved({ timeoutMs = CAPTCHA_DEFAULT_TIMEOUT_MS } = {}) {
    return new Promise((resolve) => {
      const startedAt = Date.now();
      let lastLogged = '';
      let observer = null;
      let poll = null;
      const finish = (result) => {
        if (observer) observer.disconnect();
        clearInterval(poll);
        console.log(CAPTCHA_LOG_PREFIX, result.resolved ? 'resolved' : 'timed out', result);
        resolve(result);
      };
      const check = () => {
        const state = getCaptchaState();
        const summary = state.vendors.map((v) => `${v.name}:${v.solved ? 'solved' : 'pending'}`).join(',');
        if (summary !== lastLogged) {
          console.log(CAPTCHA_LOG_PREFIX, state.present ? `detected ${summary}` : 'no captcha on page');
          lastLogged = summary;
        }
        const elapsedMs = Date.now() - startedAt;
        if (!state.present || state.solved) { finish({ resolved: true, elapsedMs, ...state }); return; }
        if (elapsedMs >= timeoutMs) finish({ resolved: false, timedOut: true, elapsedMs, ...state });
      };
      try {
        observer = new MutationObserver(check);
        observer.observe(document.documentElement, { childList: true, subtree: true });
      } catch (e) {
        console.warn(CAPTCHA_LOG_PREFIX, 'MutationObserver unavailable, polling only', e);
      }
      poll = setInterval(check, CAPTCHA_POLL_INTERVAL_MS);
      check();
    });
  }

  const APPLY_FLOW_SUCCESS_URL_RE = /\/(success|thank-?you|confirmation|applied)(\/|$|[?#])|[?&]step=success/i;

  const APPLY_FLOW_SUCCESS_PHRASES = [
    // EN
    'thank you for your application', 'application submitted successfully', 'your application has been received',
    // PL
    'dziękujemy za przesłanie aplikacji', 'twoja aplikacja została wysłana', 'dziękujemy za złożenie aplikacji'
  ];

  /**
   * Best-effort post-submission verification for the ApplyFlow replay engine (background.js's
   * ApplyFlowRun) — called once after the last recorded step executes, since a clicked "Submit" element
   * having been clickable is not evidence the ATS actually accepted the application (client-side
   * validation error, silent captcha block, etc). `confirmed` only reflects the DOM/text side; the caller
   * additionally checks the tab's URL against APPLY_FLOW_SUCCESS_URL_RE itself since background.js already
   * has that URL without asking the content script for it.
   */
  function checkApplySubmissionState() {
    // A token-bearing widget the human already solved is not a block; DataDome has no token field, so any
    // remaining presence of a non-token selector still counts.
    const tokenState = getCaptchaState();
    const captcha = (tokenState.present && !tokenState.solved)
      || TOKENLESS_CAPTCHA_SELECTORS.some((sel) => safeQueryAll(sel).length > 0);
    const bodyText = (document.body && document.body.innerText || '').toLowerCase();
    const confirmed = APPLY_FLOW_SUCCESS_PHRASES.some((phrase) => bodyText.includes(phrase));
    return { confirmed, captcha };
  }

  const AGENT_EVALUATE_TIMEOUT_MS = 20000;

  /**
   * Executes one decided action against this page. `navigate` only accepts http(s) URLs (never
   * javascript:/data: etc). Every other action targets an element found either by `targetId` (stamped
   * by the most recent readAgentPage() call — a live LLM-driven single-step decision) or `selector` (an
   * XPath computed by computeXPath at recording time — a deterministic ApplyFlow replay, which never
   * calls readAgentPage first). A successful click/type echoes back the acted-on element's own XPath as
   * `selector` so a caller that's currently recording (see ExtensionMcpConfig#applyFlowExecuteStepTool)
   * can persist it as that step's locator.
   */
  async function executeAgentAction(action) {
    const { type, targetId, selector, value } = action || {};
    if (type === 'navigate') {
      if (!/^https?:\/\//i.test(value || '')) return { ok: false, error: 'invalid url' };
      location.href = value;
      return { ok: true };
    }
    if (type === 'scroll') {
      window.scrollBy(0, value === 'up' ? -700 : 700);
      return { ok: true };
    }
    if (type === 'evaluate') {
      // eval here (ISOLATED world) is always blocked by MV3's extension CSP; background.js runs it in the
      // page's MAIN world instead, falling back to CDP when the page's own CSP lacks 'unsafe-eval'.
      try {
        const res = await chrome.runtime.sendMessage({ type: 'EVALUATE_IN_PAGE', script: value, timeoutMs: AGENT_EVALUATE_TIMEOUT_MS });
        if (!res || res.error) return { ok: false, error: res?.error || 'no response from background' };
        return { ok: true, value: JSON.stringify(res.result) };
      } catch (e) {
        return { ok: false, error: e.message };
      }
    }
    if (type === 'uploadFile') {
      const targetSelector = selector || '//input[@type="file"]';
      const start = Date.now();
      let ok = false;
      while (Date.now() - start < 6000) {
        ok = insertFile(targetSelector, value && value.base64, value && value.filename, value && value.mime);
        if (ok) break;
        await new Promise((r) => setTimeout(r, 250));
      }
      return ok ? { ok: true, selector: targetSelector } : { ok: false, error: 'file input not found at selector, or not a file input' };
    }
    const el = await findAgentElementAsync(targetId, selector, 6000);
    if (!el) return { ok: false, error: 'target not found (page likely changed since the last read)' };
    const resolvedSelector = selector || computeXPath(el);
    if (type === 'click') {
      el.scrollIntoView({ block: 'center' });
      el.click();
      return { ok: true, selector: resolvedSelector };
    }
    if (type === 'type') {
      agentTypeInto(el, value);
      return { ok: true, selector: resolvedSelector };
    }
    return { ok: false, error: 'unknown action type' };
  }

  // ---- Universal browser control (browser_* MCP tools) -----------------------------------------------
  // Site-agnostic handlers behind com.jobsearcher.mcp.UniversalBrowserMcpTools, relayed by sidepanel.js
  // to this tab's top frame only. Reuses the Browser Agent layer above (readAgentPage's data-agent-id
  // stamps, agentElementVisible/agentElementLabel, insertFile). Tab-level commands (tab info, navigate,
  // wait) are answered by sidepanel.js itself, since they must survive page navigations. There is
  // deliberately no arbitrary-JS command: every action is a narrow, named handler.

  const BROWSER_READ_MODES = { TEXT: 'text', INTERACTIVE: 'interactive', TABLES: 'tables', FULL: 'full' };
  const BROWSER_DEFAULT_MAX_LENGTH = 30000;
  const BROWSER_FIND_TIMEOUT_MS = 5000;
  const BROWSER_POLL_MS = 200;
  const BROWSER_OPTION_SELECTOR = '[role="option"], option, mat-option, .mat-mdc-option, .mat-option, ' +
      '.p-dropdown-item, .p-select-option, .p-autocomplete-item, .p-multiselect-item, li[data-value]';
  const BROWSER_CLICKABLE_EXTRA_SELECTOR = 'input[type="submit"], input[type="button"], label';

  const browserSleep = (ms) => new Promise((r) => setTimeout(r, ms));
  const browserNormalize = (s) => String(s || '').trim().replace(/\s+/g, ' ').toLowerCase();

  /** XPath when it starts with "/" or "(", otherwise CSS — falling back to open shadow roots, since custom UI libraries often keep inputs there. */
  function resolveBrowserSelector(selector, root = document) {
    if (!selector) return null;
    if (/^[/(]/.test(selector)) {
      try {
        return document.evaluate(selector, root, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null).singleNodeValue;
      } catch (e) {
        throw new Error(`invalid XPath: ${e.message}`);
      }
    }
    let el;
    try {
      el = JobSearcherSelectors.querySelectorLenient(root, selector);
    } catch (e) {
      throw new Error(`invalid CSS selector: ${e.message}`);
    }
    if (el) return el;
    for (const host of root.querySelectorAll('*')) {
      if (!host.shadowRoot) continue;
      const deep = JobSearcherSelectors.querySelectorLenient(host.shadowRoot, selector);
      if (deep) return deep;
    }
    return null;
  }

  /** Visible clickable element whose label equals `text` (case/whitespace-insensitive), else the first that contains it. */
  function findBrowserElementByText(text) {
    return browserTextMatches(text)[0] || null;
  }

  /** Every visible clickable whose label equals `text` (normalized); when none does, every one that contains it. Document order. */
  function browserTextMatches(text) {
    const wanted = browserNormalize(text);
    const candidates = Array.from(document.querySelectorAll(`${AGENT_INTERACTIVE_SELECTOR}, ${BROWSER_CLICKABLE_EXTRA_SELECTOR}`))
        .filter(agentElementVisible);
    const exact = candidates.filter((el) => browserNormalize(agentElementLabel(el)) === wanted);
    return exact.length ? exact : candidates.filter((el) => browserNormalize(agentElementLabel(el)).includes(wanted));
  }

  async function findBrowserTarget({ targetId, selector, text }) {
    const deadline = Date.now() + BROWSER_FIND_TIMEOUT_MS;
    do {
      const el = (targetId && document.querySelector(`[data-agent-id="${CSS.escape(String(targetId))}"]`))
          || (selector && resolveBrowserSelector(selector))
          || (text && findBrowserElementByText(text));
      if (el) return el;
      await browserSleep(BROWSER_POLL_MS);
    } while (Date.now() < deadline);
    throw new Error('element not found (page likely changed since the last browser_read_page)');
  }

  // Consent-management platforms, most specific first; buttons are tried in order inside the container (open shadow roots included).
  const COOKIE_BANNER_PROVIDERS = [
    { type: 'onetrust', container: '#onetrust-banner-sdk, #onetrust-consent-sdk',
      buttons: ['#onetrust-accept-btn-handler', '#accept-recommended-btn-handler', '#onetrust-reject-all-handler'] },
    { type: 'cookiebot', container: '#CybotCookiebotDialog',
      buttons: ['#CybotCookiebotDialogBodyLevelButtonLevelOptinAllowAll', '#CybotCookiebotDialogBodyButtonAccept',
        '#CybotCookiebotDialogBodyLevelButtonAccept'] },
    { type: 'didomi', container: '#didomi-notice, #didomi-popup, #didomi-host', buttons: ['#didomi-notice-agree-button'] },
    { type: 'axeptio', container: '#axeptio_overlay, .axeptio_widget', buttons: ['#axeptio_btn_acceptAll'] },
    { type: 'cookiescript', container: '#cookiescript_injected, #cookiescript_injected_wrapper', buttons: ['#cookiescript_accept'] },
    { type: 'termly', container: '#termly-code-snippet-support, [class*="termly-styles"]', buttons: ['[data-tid="banner-accept"]'] },
    { type: 'klaro', container: '.klaro .cookie-notice, .klaro .cookie-modal',
      buttons: ['.cm-btn-accept-all', '.cm-btn-success', '.cm-btn-accept'] },
    { type: 'usercentrics', container: '#usercentrics-root, #usercentrics-cmp-ui',
      buttons: ['[data-testid="uc-accept-all-button"]', '#accept'] }
  ];
  const COOKIE_BANNER_GENERIC_TYPE = 'generic';
  const COOKIE_CONSENT_CONTAINER_SELECTOR = '[id*="cookie" i], [class*="cookie" i], [id*="consent" i], ' +
      '[class*="consent" i], [id*="gdpr" i], [class*="gdpr" i], [aria-label*="cookie" i], [aria-label*="consent" i]';
  const COOKIE_BUTTON_SELECTOR = 'button, [role="button"], a, input[type="button"], input[type="submit"]';
  // Preference order: an explicit "accept all" beats a bare "accept"/"ok".
  const COOKIE_ACCEPT_LABELS = ['accept all', 'accept all cookies', 'allow all', 'allow all cookies', 'accept cookies',
    'zaakceptuj wszystkie', 'akceptuj wszystkie', 'akceptuję wszystkie', 'zgadzam się', 'zaakceptuj', 'akceptuję',
    'принять все', 'принять все cookie', 'принять', 'я согласен', 'согласен', 'alle akzeptieren', 'akzeptieren',
    'i agree', 'agree', 'accept', 'ok', 'got it'];
  const COOKIE_DISMISS_SETTLE_MS = 1500;
  const BROWSER_OVERLAY_TYPES = { COOKIE_BANNER: 'cookie-banner', MODAL: 'modal', OVERLAY: 'overlay' };
  const BROWSER_MODAL_SELECTOR = '[aria-modal="true"], dialog[open], [role="alertdialog"]';
  const BROWSER_OVERLAY_MIN_Z_INDEX = 1000;
  const BROWSER_OVERLAY_MIN_VIEWPORT_COVERAGE = 0.5;
  const BROWSER_OVERLAY_TEXT_LENGTH = 200;

  /** Closest consent-looking ancestor, ignoring <html>/<body> (sites often put a "cookie-banner-open" class there). */
  function cookieConsentContainer(el) {
    const container = el.closest(COOKIE_CONSENT_CONTAINER_SELECTOR);
    return container && container !== document.body && container !== document.documentElement ? container : null;
  }

  /** Visible consent banner as {type, container, button}; button is null when the banner's accept button isn't recognized. */
  function findCookieBanner() {
    for (const provider of COOKIE_BANNER_PROVIDERS) {
      const container = Array.from(document.querySelectorAll(provider.container)).find(agentElementVisible);
      if (!container) continue;
      const roots = [container, container.shadowRoot].filter(Boolean);
      const button = provider.buttons.flatMap((sel) => roots.map((root) => deepFind(root, sel, agentElementVisible)))
          .find(Boolean) || null;
      return { type: provider.type, container, button };
    }
    const candidates = Array.from(document.querySelectorAll(COOKIE_BUTTON_SELECTOR))
        .filter((el) => agentElementVisible(el) && cookieConsentContainer(el));
    for (const label of COOKIE_ACCEPT_LABELS) {
      const button = candidates.find((el) => browserNormalize(agentElementLabel(el)) === label);
      if (button) return { type: COOKIE_BANNER_GENERIC_TYPE, container: cookieConsentContainer(button), button };
    }
    return null;
  }

  function isInsideCookieBanner(el) {
    const banner = findCookieBanner();
    return !!banner && (banner.container.contains(el) || banner.container === el);
  }

  async function dismissCookieBanner() {
    const banner = findCookieBanner();
    if (!banner?.button) return { dismissed: false, bannerType: banner?.type ?? null };
    banner.button.click();
    const deadline = Date.now() + COOKIE_DISMISS_SETTLE_MS;
    while (Date.now() < deadline && banner.container.isConnected && agentElementVisible(banner.container)) {
      await browserSleep(BROWSER_POLL_MS);
    }
    return { dismissed: true, bannerType: banner.type };
  }

  /** Dismisses a banner unless the caller is targeting something inside it (e.g. its own "Settings" button). */
  async function dismissCookieBannerUnlessTargeted(el) {
    if (isInsideCookieBanner(el)) return null;
    const outcome = await dismissCookieBanner();
    return outcome.dismissed ? outcome.bannerType : null;
  }

  function describeOverlay(type, el, extra = {}) {
    return { type, selector: computeXPath(el), text: (el.innerText || '').trim().replace(/\s+/g, ' ').slice(0, BROWSER_OVERLAY_TEXT_LENGTH), ...extra };
  }

  /** Cookie banner, open modal dialog, or a high-z-index fixed layer covering most of the viewport at its centre — else null. */
  function detectBlockingOverlay() {
    const banner = findCookieBanner();
    if (banner) return describeOverlay(BROWSER_OVERLAY_TYPES.COOKIE_BANNER, banner.container, { bannerType: banner.type, dismissible: !!banner.button });
    const modal = Array.from(document.querySelectorAll(BROWSER_MODAL_SELECTOR)).find(agentElementVisible);
    if (modal) return describeOverlay(BROWSER_OVERLAY_TYPES.MODAL, modal);
    const viewportArea = window.innerWidth * window.innerHeight;
    for (let el = document.elementFromPoint(window.innerWidth / 2, window.innerHeight / 2); el && el !== document.body; el = el.parentElement) {
      const style = getComputedStyle(el);
      if (style.position !== 'fixed' || !(parseInt(style.zIndex, 10) >= BROWSER_OVERLAY_MIN_Z_INDEX)) continue;
      const rect = el.getBoundingClientRect();
      if (rect.width * rect.height >= viewportArea * BROWSER_OVERLAY_MIN_VIEWPORT_COVERAGE) {
        return describeOverlay(BROWSER_OVERLAY_TYPES.OVERLAY, el, { zIndex: parseInt(style.zIndex, 10) });
      }
    }
    return null;
  }

  function extractBrowserTables(root) {
    return Array.from(root.querySelectorAll('table')).map((table, index) => {
      const cells = (row) => Array.from(row.cells).map((c) => (c.innerText || '').trim().replace(/\s+/g, ' '));
      const rows = Array.from(table.rows);
      const headerRow = table.tHead?.rows[0] || rows.find((r) => r.cells.length && Array.from(r.cells).every((c) => c.tagName === 'TH'));
      const headers = headerRow ? cells(headerRow) : [];
      const body = rows.filter((r) => r !== headerRow).map(cells).filter((r) => r.some(Boolean));
      return {
        index,
        caption: (table.caption?.innerText || '').trim() || undefined,
        headers,
        rows: headers.length
          ? body.map((r) => Object.fromEntries(headers.map((h, i) => [h || `col${i}`, r[i] ?? ''])))
          : body
      };
    });
  }

  const BROWSER_FIELD_TEXT_LIMIT = 120;
  const BROWSER_FIELD_VALUE_LIMIT = 200;
  const BROWSER_FIELD_MAX_OPTIONS = 30;
  const BROWSER_FIELD_LABEL_ANCESTOR_DEPTH = 3;
  const BROWSER_FIELD_HEADING_SELECTOR = 'label, legend, [class*="label" i], [class*="title" i], h1, h2, h3, h4, h5, h6';
  const BROWSER_INPUT_TYPES = { FILE: 'file', PASSWORD: 'password' };
  const BROWSER_MASKED_VALUE = '***';

  const browserCleanText = (s, limit = BROWSER_FIELD_TEXT_LIMIT) => String(s || '').trim().replace(/\s+/g, ' ').slice(0, limit);
  const isBrowserFormField = (el) => el instanceof HTMLInputElement || el instanceof HTMLTextAreaElement || el instanceof HTMLSelectElement;

  /** <label for>/wrapping label → aria-labelledby → aria-label → the nearest label-like heading in the field's wrapper. */
  function browserFieldLabel(el) {
    const own = el.labels && el.labels[0];
    if (own) return browserCleanText(own.innerText || own.textContent) || undefined;
    const labelledBy = (el.getAttribute('aria-labelledby') || '').split(/\s+/).filter(Boolean)
        .map((id) => document.getElementById(id)).filter(Boolean)
        .map((ref) => ref.innerText || ref.textContent).join(' ');
    const aria = browserCleanText(labelledBy) || browserCleanText(el.getAttribute('aria-label'));
    if (aria) return aria;
    let ancestor = el.parentElement;
    for (let depth = 0; ancestor && depth < BROWSER_FIELD_LABEL_ANCESTOR_DEPTH; depth++, ancestor = ancestor.parentElement) {
      const heading = Array.from(ancestor.querySelectorAll(BROWSER_FIELD_HEADING_SELECTOR))
          .find((candidate) => candidate !== el && !candidate.contains(el) && browserCleanText(candidate.innerText || candidate.textContent));
      if (heading) return browserCleanText(heading.innerText || heading.textContent);
    }
    return undefined;
  }

  /** Current state of a control: checked for checkables, filesCount for file inputs, value (+ options) otherwise. */
  function browserFieldState(el) {
    if (isCheckableInput(el)) return { checked: el.checked, value: el.getAttribute('value') || undefined };
    if (el instanceof HTMLInputElement && el.type === BROWSER_INPUT_TYPES.FILE) return { filesCount: el.files ? el.files.length : 0 };
    if (el instanceof HTMLInputElement && el.type === BROWSER_INPUT_TYPES.PASSWORD) return { value: el.value ? BROWSER_MASKED_VALUE : '' };
    if (el instanceof HTMLSelectElement) {
      return {
        value: el.value,
        selectedLabel: browserCleanText(el.selectedOptions[0]?.label) || undefined,
        options: Array.from(el.options).slice(0, BROWSER_FIELD_MAX_OPTIONS).map((o) => browserCleanText(o.label)),
        optionsTruncated: el.options.length > BROWSER_FIELD_MAX_OPTIONS || undefined
      };
    }
    if (isBrowserFormField(el)) return { value: String(el.value || '').slice(0, BROWSER_FIELD_VALUE_LIMIT) };
    if (el.hasAttribute('aria-checked')) return { checked: el.getAttribute('aria-checked') === BROWSER_ARIA_TRUE };
    return {};
  }

  /**
   * Extra per-element facts for browser_read_page, so a form can be mapped without a follow-up evaluate.
   * visible:false on a text input usually means a honeypot; on checkbox/radio/file inputs it is normally
   * just a styled-away native control behind a custom label.
   */
  /** Shortest selector that resolves to exactly this element: #id when the id is unique, else an XPath (positional when id/name are shared). */
  function uniqueBrowserSelector(el) {
    if (el.id && document.querySelectorAll(`#${CSS.escape(el.id)}`).length === 1) return `#${CSS.escape(el.id)}`;
    const shortcut = computeXPath(el);
    try {
      const matches = document.evaluate(`count(${shortcut})`, document, null, XPathResult.NUMBER_TYPE, null).numberValue;
      if (matches === 1) return shortcut;
    } catch (e) {
      // fall through to the positional path
    }
    return computeXPath(el, true);
  }

  function describeBrowserField(el) {
    const described = {
      selector: uniqueBrowserSelector(el),
      domId: el.id || undefined,
      name: el.getAttribute('name') || undefined,
      visible: !browserIsVisuallyHidden(el)
    };
    if (!isBrowserFormField(el) && !el.isContentEditable && !el.hasAttribute('aria-checked')) return described;
    return {
      ...described,
      placeholder: el.getAttribute('placeholder') || undefined,
      label: browserFieldLabel(el),
      required: el.required === true || el.getAttribute('aria-required') === BROWSER_ARIA_TRUE || undefined,
      disabled: el.disabled === true || undefined,
      ...browserFieldState(el)
    };
  }

  const BROWSER_ERROR_MESSAGE_SELECTOR = '.error-message, .invalid-feedback, .text-danger, [role="alert"], mat-error, '
      + '.mat-mdc-form-field-error, .field-error, .form-error, .help-block.error, .errorlist li, [class*="error-message" i], '
      + '[class*="error_message" i], [class*="field-error" i], [class*="validation-error" i], [aria-live="assertive"]';
  const BROWSER_INVALID_FIELD_SELECTOR = 'input:invalid, select:invalid, textarea:invalid, [aria-invalid="true"], .is-invalid, '
      + '.ng-invalid:not(form):not(fieldset):not([formgroupname]):not([formarrayname]):not([ngmodelgroup])';
  const BROWSER_MAX_VALIDATION_ITEMS = 20;
  const BROWSER_ERROR_TEXT_LIMIT = 300;

  /** Why a submit click may have gone nowhere: visible error messages, invalid fields and an unsolved captcha. */
  function browserCollectFormErrors() {
    const seenTexts = new Set();
    const validationErrors = [];
    for (const el of safeQueryAll(BROWSER_ERROR_MESSAGE_SELECTOR)) {
      if (validationErrors.length >= BROWSER_MAX_VALIDATION_ITEMS) break;
      // Innermost message only: a wrapper matching too would repeat its children's text.
      if (!agentElementVisible(el) || el.querySelector(BROWSER_ERROR_MESSAGE_SELECTOR)) continue;
      const text = browserCleanText(el.innerText, BROWSER_ERROR_TEXT_LIMIT);
      if (!text || seenTexts.has(text)) continue;
      seenTexts.add(text);
      validationErrors.push({ text, selector: computeXPath(el) });
    }
    const invalidFields = safeQueryAll(BROWSER_INVALID_FIELD_SELECTOR).slice(0, BROWSER_MAX_VALIDATION_ITEMS).map((el) => ({
      selector: computeXPath(el),
      tag: el.tagName.toLowerCase(),
      domId: el.id || undefined,
      name: el.getAttribute('name') || undefined,
      label: browserFieldLabel(el),
      visible: !browserIsVisuallyHidden(el),
      validationMessage: el.validationMessage || undefined
    }));
    const captcha = getCaptchaState();
    return {
      validationErrors,
      invalidFields,
      ...(captcha.present && !captcha.solved ? { unsolvedCaptcha: captcha.vendors.filter((v) => !v.solved).map((v) => v.name) } : {})
    };
  }

  function browserReadPage({ mode = BROWSER_READ_MODES.TEXT, selector, maxLength = BROWSER_DEFAULT_MAX_LENGTH, includeHiddenFields = false }) {
    const root = selector ? resolveBrowserSelector(selector) : document.body;
    if (!root) throw new Error(`selector matched nothing: ${selector}`);
    const result = { url: location.href, title: document.title, mode };
    if (mode === BROWSER_READ_MODES.TEXT || mode === BROWSER_READ_MODES.FULL) {
      const text = root.innerText || root.textContent || '';
      result.text = text.slice(0, maxLength);
      result.truncated = text.length > maxLength;
    }
    if (mode === BROWSER_READ_MODES.INTERACTIVE || mode === BROWSER_READ_MODES.FULL) {
      result.elements = readAgentPage(root, { describeFields: true, includeHiddenFields }).elements;
    }
    if (mode === BROWSER_READ_MODES.TABLES || mode === BROWSER_READ_MODES.FULL) {
      result.tables = extractBrowserTables(root);
    }
    const overlay = detectBlockingOverlay();
    result.hasBlockingOverlay = !!overlay;
    if (overlay) result.blockingOverlay = overlay;
    const diagnostics = readPageDiagnostics(false);
    if (diagnostics?.errors.length) result.lastErrors = diagnostics.errors;
    if (diagnostics?.cspViolations.length) result.cspViolations = diagnostics.cspViolations;
    return result;
  }

  const PAGE_DIAGNOSTICS_REQUEST_EVENT = 'jobsearcher:page-diagnostics-request';
  const PAGE_DIAGNOSTICS_RESPONSE_EVENT = 'jobsearcher:page-diagnostics-response';
  const PAGE_DIAGNOSTICS_CLEAR_REQUEST = 'clear';

  /**
   * Synchronous round trip to page-diagnostics.js's MAIN-world ring buffers ({errors, cspViolations}).
   * Null when the recorder isn't on this page — e.g. a tab opened before the extension was reloaded.
   */
  function readPageDiagnostics(clear) {
    let snapshot = null;
    const onResponse = (e) => { snapshot = e.detail; };
    document.addEventListener(PAGE_DIAGNOSTICS_RESPONSE_EVENT, onResponse);
    try {
      document.dispatchEvent(new CustomEvent(PAGE_DIAGNOSTICS_REQUEST_EVENT,
        { detail: clear ? PAGE_DIAGNOSTICS_CLEAR_REQUEST : '' }));
    } finally {
      document.removeEventListener(PAGE_DIAGNOSTICS_RESPONSE_EVENT, onResponse);
    }
    return typeof snapshot === 'string' ? JSON.parse(snapshot) : null;
  }

  function browserGetConsoleErrors({ clear = false }) {
    const diagnostics = readPageDiagnostics(clear);
    return {
      url: location.href,
      recorderActive: !!diagnostics,
      errors: diagnostics?.errors ?? [],
      cspViolations: diagnostics?.cspViolations ?? [],
      cleared: !!diagnostics && clear
    };
  }

  /** Resolves the target, then (unless disabled or the target sits in the banner) clears a cookie banner and re-resolves if that re-rendered it. */
  async function findBrowserTargetClearingBanner(msg) {
    let el = await findBrowserTarget(msg);
    const bannerDismissed = msg.dismissCookieBannerFirst === false ? null : await dismissCookieBannerUnlessTargeted(el);
    if (!el.isConnected) el = await findBrowserTarget(msg);
    return { el, bannerDismissed };
  }

  const BROWSER_MAX_REPORTED_MATCHES = 5;

  /** When `text` alone picked the element and several visible controls matched it, say so and list their selectors so the caller can pin one. */
  function describeAmbiguousTextMatch({ text, targetId, selector }, el) {
    if (!text || targetId || selector) return {};
    const matches = browserTextMatches(text);
    if (matches.length < 2 || !matches.includes(el)) return {};
    return {
      ambiguous: true,
      matchCount: matches.length,
      matches: matches.slice(0, BROWSER_MAX_REPORTED_MATCHES).map((m) => uniqueBrowserSelector(m))
    };
  }

  async function browserClick(msg) {
    const { el, bannerDismissed } = await findBrowserTargetClearingBanner(msg);
    el.scrollIntoView({ block: 'center' });
    // Read before the click: a submit may detach the element or unload the page.
    const result = { ok: true, selector: computeXPath(el), text: agentElementLabel(el), bannerDismissed, submitLike: isSubmitControl(el),
      ...describeAmbiguousTextMatch(msg, el) };
    if (msg.deferClick) {
      // browser-bridge.js clicks at this point through CDP: real input events are a trusted gesture, so window.open() isn't popup-blocked.
      const rect = el.getBoundingClientRect();
      if (rect.width > 0 && rect.height > 0) {
        return { ...result, clickPoint: { x: Math.round(rect.left + rect.width / 2), y: Math.round(rect.top + rect.height / 2) } };
      }
    }
    el.click();
    return result;
  }

  const BROWSER_SUBMIT_CONTROL_SELECTOR = 'button, input[type="submit"], input[type="image"]';
  const BROWSER_SUBMIT_TYPE = 'submit';

  /** True for a control whose click submits a form; browser-bridge.js then reports the URL change or the validation errors. */
  function isSubmitControl(el) {
    const control = el.closest(BROWSER_SUBMIT_CONTROL_SELECTOR);
    if (!control) return false;
    if (control instanceof HTMLInputElement) return true;
    // <button> defaults to type=submit, which only means something inside a form.
    return control.type === BROWSER_SUBMIT_TYPE && (control.getAttribute('type') === BROWSER_SUBMIT_TYPE || !!control.form);
  }

  /**
   * Sets a form control's value through the prototype's native setter and resets React's _valueTracker
   * (visible only when this runs in the page's own world) so React/Angular/Vue all treat the following
   * input/change events as a real user edit.
   */
  function setNativeValue(el, value) {
    const proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype
      : el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
    const setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;
    const previous = el.value;
    if (setter) setter.call(el, value); else el.value = value;
    if (el._valueTracker) el._valueTracker.setValue(previous);
  }

  function fireBrowserInput(el) {
    el.dispatchEvent(new Event('input', { bubbles: true }));
  }

  function fireBrowserCommit(el) {
    el.dispatchEvent(new Event('change', { bubbles: true }));
    el.dispatchEvent(new Event('blur', { bubbles: true }));
    el.dispatchEvent(new FocusEvent('focusout', { bubbles: true }));
  }

  function fireBrowserInputEvents(el) {
    fireBrowserInput(el);
    fireBrowserCommit(el);
  }

  async function browserType(msg) {
    const { el, bannerDismissed } = await findBrowserTargetClearingBanner(msg);
    return { ...(await typeIntoField(el, { ...msg, clearFirst: msg.clearFirst !== false })), bannerDismissed };
  }

  // Key reported for a whole-value paste: handlers that only care "a key was pressed" still run.
  const BROWSER_UNIDENTIFIED_KEY = 'Unidentified';
  const BROWSER_TYPE_CHAR_DELAY_MS = 40;
  const BROWSER_AUTOCOMPLETE_SETTLE_MS = 150;
  const BROWSER_AUTOCOMPLETE_OPTION_SELECTOR = `${BROWSER_OPTION_SELECTOR}, .pac-item, .dropdown-item, `
      + '[class*="autocomplete" i] li, [class*="suggestion" i] li, [class*="typeahead" i] button, [role="listbox"] > *';
  const BROWSER_AUTOCOMPLETE_MAX_REPORTED_OPTIONS = 10;
  // Google Places and several typeahead libraries pick on mousedown, not click.
  const BROWSER_PRESS_EVENTS = ['pointerdown', 'mousedown', 'pointerup', 'mouseup'];

  function assertBrowserTypable(el) {
    if (el.isContentEditable) return;
    if (!(el instanceof HTMLInputElement || el instanceof HTMLTextAreaElement)) {
      throw new Error(`element is not editable: <${el.tagName.toLowerCase()}>`);
    }
    if (el.type === BROWSER_INPUT_TYPES.FILE) throw new Error('use browser_upload_file for file inputs');
  }

  const browserTypedValue = (el) => (el.isContentEditable ? el.innerText : el.value);

  function selectBrowserEditableContents(el, collapseToEnd) {
    const range = document.createRange();
    range.selectNodeContents(el);
    if (collapseToEnd) range.collapse(false);
    const sel = window.getSelection();
    sel.removeAllRanges();
    sel.addRange(range);
  }

  /** focus → keydown → React-safe value set (or insertText for contenteditable) → input → keyup → change/blur. */
  function typeIntoElement(el, value, clearFirst) {
    assertBrowserTypable(el);
    el.scrollIntoView({ block: 'center' });
    el.focus();
    dispatchBrowserKey(el, 'keydown', BROWSER_UNIDENTIFIED_KEY);
    if (el.isContentEditable) {
      selectBrowserEditableContents(el, !clearFirst);
      document.execCommand('insertText', false, value);
    } else {
      setNativeValue(el, clearFirst ? value : el.value + value);
    }
    fireBrowserInput(el);
    dispatchBrowserKey(el, 'keyup', BROWSER_UNIDENTIFIED_KEY);
    fireBrowserCommit(el);
    return { ok: true, selector: computeXPath(el), value: browserTypedValue(el) };
  }

  /** Real-keyboard emulation for autocompletes: one keydown/keypress/input/keyup per character, focus kept (no blur). */
  async function typeCharByChar(el, value, clearFirst) {
    assertBrowserTypable(el);
    el.scrollIntoView({ block: 'center' });
    el.focus();
    if (el.isContentEditable) {
      selectBrowserEditableContents(el, !clearFirst);
      if (clearFirst) document.execCommand('delete');
    } else if (clearFirst) {
      setNativeValue(el, '');
      el.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'deleteContentBackward' }));
    }
    for (const ch of value) {
      dispatchBrowserKey(el, 'keydown', ch);
      dispatchBrowserKey(el, 'keypress', ch);
      if (el.isContentEditable) {
        document.execCommand('insertText', false, ch);
      } else {
        setNativeValue(el, el.value + ch);
        el.dispatchEvent(new InputEvent('input', { bubbles: true, data: ch, inputType: 'insertText' }));
      }
      dispatchBrowserKey(el, 'keyup', ch);
      await browserSleep(BROWSER_TYPE_CHAR_DELAY_MS);
    }
  }

  /** Waits for a visible dropdown option whose text equals (else most tightly contains) `text`, then presses it like a mouse would. */
  async function clickAutocompleteOption(text) {
    const wanted = browserNormalize(text);
    const optionText = (o) => browserNormalize(o.innerText || o.textContent);
    const deadline = Date.now() + BROWSER_FIND_TIMEOUT_MS;
    let visible = [];
    do {
      visible = safeQueryAll(BROWSER_AUTOCOMPLETE_OPTION_SELECTOR).filter(agentElementVisible);
      const option = visible.find((o) => optionText(o) === wanted)
          || visible.filter((o) => optionText(o).includes(wanted)).sort((a, b) => optionText(a).length - optionText(b).length)[0];
      if (option) {
        const label = agentElementLabel(option);
        option.scrollIntoView({ block: 'nearest' });
        BROWSER_PRESS_EVENTS.forEach((type) => option.dispatchEvent(new MouseEvent(type, { bubbles: true, cancelable: true, view: window })));
        option.click();
        return label;
      }
      await browserSleep(BROWSER_POLL_MS);
    } while (Date.now() < deadline);
    const offered = visible.slice(0, BROWSER_AUTOCOMPLETE_MAX_REPORTED_OPTIONS).map((o) => agentElementLabel(o));
    throw new Error(`value typed, but no visible autocomplete option matching "${text}" appeared; visible options: ${JSON.stringify(offered)}`);
  }

  /**
   * Plain fields get the one-shot typeIntoElement. typeSlowly types per character and leaves the field
   * focused so its dropdown stays open; clickOptionText (implies typeSlowly) then picks the option and blurs.
   */
  async function typeIntoField(el, { value, clearFirst = true, typeSlowly = false, clickOptionText }) {
    const text = String(value ?? '');
    if (!typeSlowly && !clickOptionText) return typeIntoElement(el, text, clearFirst);
    await typeCharByChar(el, text, clearFirst);
    const selector = computeXPath(el);
    if (!clickOptionText) {
      el.dispatchEvent(new Event('change', { bubbles: true }));
      return { ok: true, selector, value: browserTypedValue(el), typedSlowly: true };
    }
    const optionClicked = await clickAutocompleteOption(clickOptionText);
    await browserSleep(BROWSER_AUTOCOMPLETE_SETTLE_MS);
    if (el.isConnected) {
      el.dispatchEvent(new Event('blur', { bubbles: true }));
      el.dispatchEvent(new FocusEvent('focusout', { bubbles: true }));
    }
    return { ok: true, selector, value: el.isConnected ? browserTypedValue(el) : text, typedSlowly: true, optionClicked };
  }

  function browserOptionMatches(option, value, label) {
    const optionValue = option.value ?? option.getAttribute('data-value') ?? option.getAttribute('value');
    if (value != null && optionValue != null && String(optionValue) === value) return true;
    const optionLabel = browserNormalize(option.label || option.innerText || option.textContent);
    return label != null && optionLabel === browserNormalize(label)
      || value != null && optionLabel === browserNormalize(value);
  }

  // TomSelect: hidden <select id=X> + wrapper .ts-wrapper holding input#X-ts-control; options render in #X-ts-dropdown.
  const TOMSELECT_WRAPPER_SELECTOR = '.ts-wrapper';
  const TOMSELECT_CONTROL_SUFFIX = '-ts-control';
  const TOMSELECT_DROPDOWN_SUFFIX = '-ts-dropdown';
  const TOMSELECT_OPTION_SELECTOR = '.option, .create';
  const TOMSELECT_CREATE_CLASS = 'create';
  const TOMSELECT_WAIT_MS = 3000;

  /** The TomSelect search input behind `el` (the hidden <select>, the control input, or anything inside the wrapper), or null. */
  function findTomSelectControl(el) {
    const wrapper = el.closest?.(TOMSELECT_WRAPPER_SELECTOR);
    if (wrapper) return wrapper.querySelector(`input[id$="${TOMSELECT_CONTROL_SUFFIX}"]`) || wrapper.querySelector('.ts-control input');
    if (el instanceof HTMLSelectElement && el.id) return document.getElementById(`${el.id}${TOMSELECT_CONTROL_SUFFIX}`);
    return null;
  }

  function tomSelectDropdown(control) {
    const baseId = control.id.endsWith(TOMSELECT_CONTROL_SUFFIX) ? control.id.slice(0, -TOMSELECT_CONTROL_SUFFIX.length) : '';
    return (baseId && document.getElementById(`${baseId}${TOMSELECT_DROPDOWN_SUFFIX}`))
        || control.closest(TOMSELECT_WRAPPER_SELECTOR)?.querySelector('.ts-dropdown') || null;
  }

  /** Types `wanted` into the control, waits for the dropdown, then clicks the exact (else containing) .option, else the creatable row. */
  async function selectTomSelectOption(control, { value, label }) {
    const wanted = label ?? value;
    const normalized = browserNormalize(wanted);
    control.closest(TOMSELECT_WRAPPER_SELECTOR)?.querySelector('.ts-control')?.click();
    await typeCharByChar(control, String(wanted), true);
    const deadline = Date.now() + TOMSELECT_WAIT_MS;
    let rows = [];
    do {
      await browserSleep(BROWSER_POLL_MS);
      const dropdown = tomSelectDropdown(control);
      rows = dropdown ? Array.from(dropdown.querySelectorAll(TOMSELECT_OPTION_SELECTOR)).filter(agentElementVisible) : [];
      const text = (o) => browserNormalize(o.innerText || o.textContent);
      const existing = rows.filter((o) => !o.classList.contains(TOMSELECT_CREATE_CLASS));
      const row = existing.find((o) => text(o) === normalized || o.getAttribute('data-value') === String(value ?? ''))
          || existing.find((o) => text(o).includes(normalized))
          || rows.find((o) => o.classList.contains(TOMSELECT_CREATE_CLASS));
      if (row) {
        const picked = agentElementLabel(row);
        BROWSER_PRESS_EVENTS.forEach((type) => row.dispatchEvent(new MouseEvent(type, { bubbles: true, cancelable: true, view: window })));
        row.click();
        return { ok: true, tomSelect: true, label: picked, created: row.classList.contains(TOMSELECT_CREATE_CLASS) };
      }
    } while (Date.now() < deadline);
    const offered = rows.slice(0, BROWSER_AUTOCOMPLETE_MAX_REPORTED_OPTIONS).map((o) => agentElementLabel(o));
    throw new Error(`TomSelect dropdown showed no option matching "${wanted}"; visible rows: ${JSON.stringify(offered)}`);
  }

  /** Native <select>: set + events. Anything else is treated as a custom dropdown: open it, then click the matching overlay option (overlays usually render under <body>, so the whole document is searched). */
  async function browserSelect({ targetId, selector, value, label }) {
    const el = await findBrowserTarget({ targetId, selector });
    const tomSelectControl = findTomSelectControl(el);
    if (tomSelectControl) return selectTomSelectOption(tomSelectControl, { value, label });
    if (el instanceof HTMLSelectElement) {
      const option = Array.from(el.options).find((o) => browserOptionMatches(o, value, label));
      if (!option) throw new Error(`no option matching ${label ?? value}`);
      setNativeValue(el, option.value);
      fireBrowserInputEvents(el);
      return { ok: true, value: option.value, label: option.label };
    }
    el.scrollIntoView({ block: 'center' });
    el.click();
    const deadline = Date.now() + BROWSER_FIND_TIMEOUT_MS;
    do {
      const option = Array.from(document.querySelectorAll(BROWSER_OPTION_SELECTOR))
          .find((o) => agentElementVisible(o) && browserOptionMatches(o, value, label));
      if (option) {
        option.scrollIntoView({ block: 'nearest' });
        option.click();
        return { ok: true, label: agentElementLabel(option) };
      }
      await browserSleep(BROWSER_POLL_MS);
    } while (Date.now() < deadline);
    throw new Error(`dropdown opened but no visible option matching ${label ?? value}`);
  }

  async function browserUploadFile({ selector, base64, filename, mime }) {
    const deadline = Date.now() + BROWSER_FIND_TIMEOUT_MS;
    do {
      const selectorMatched = !!fileInputAt(resolveXPathOrCss(selector));
      const input = attachFile(selector, base64, filename, mime);
      if (input) {
        const candidates = deepFindFileInputs(document).length;
        return {
          ok: input.files.length > 0,
          filename,
          // false: the selector found nothing (or no file input) and the page-wide fallback chose this input.
          selectorMatched,
          input: describeFileInput(input),
          candidates,
          // true: more than one input was eligible, so check `input` is the intended one (e.g. resume vs cover letter).
          ambiguous: candidates > 1
        };
      }
      await browserSleep(BROWSER_POLL_MS);
    } while (Date.now() < deadline);
    throw new Error(`no file input found for selector ${selector} in the top frame after ${BROWSER_FIND_TIMEOUT_MS}ms `
        + `(iframes on page: ${document.querySelectorAll('iframe').length}; a form embedded in an iframe is not reachable)`);
  }

  // CDP upload (cdp-file-uploader.js): this side only picks and tags the target, the debugger attaches the
  // real file. The attribute must match cdp-file-uploader.js's UPLOAD_TARGET_ATTR.
  const UPLOAD_TARGET_ATTR = 'data-job-searcher-upload-target';
  const UPLOAD_TARGET_KIND = { INPUT: 'input', DROPZONE: 'dropzone' };

  const uploadTargetSelector = (token) => `[${UPLOAD_TARGET_ATTR}="${CSS.escape(token)}"]`;
  // ATS forms (React dropzones, Greenhouse, Workday) consume the file in their change handler and then reset
  // input.value, so reading input.files after the attach falsely reports "nothing attached". A window-level
  // capturing listener runs before any page handler and records what the change event actually delivered.
  const UPLOAD_CHANGE_EVENTS = ['input', 'change'];
  const uploadCaptures = new Map();

  function watchUploadTarget(token, el) {
    const capture = { changeFired: false, file: null, stop: null };
    const listener = (event) => {
      if (event.target !== el) return;
      capture.changeFired = true;
      const file = el.files?.[0];
      if (file) capture.file = { name: file.name, size: file.size, type: file.type };
    };
    UPLOAD_CHANGE_EVENTS.forEach((type) => window.addEventListener(type, listener, true));
    capture.stop = () => UPLOAD_CHANGE_EVENTS.forEach((type) => window.removeEventListener(type, listener, true));
    uploadCaptures.get(token)?.stop();
    uploadCaptures.set(token, capture);
  }

  /** The selector's file input (or page-wide fallback); only when there is none, the element the selector names is used as a dropzone. */
  async function browserPrepareUpload({ selector, token }) {
    const deadline = Date.now() + BROWSER_FIND_TIMEOUT_MS;
    do {
      const target = resolveXPathOrCss(selector);
      const input = findFileInput(target);
      const el = input || (target instanceof Element ? target : null);
      if (el) {
        el.setAttribute(UPLOAD_TARGET_ATTR, token);
        if (input) watchUploadTarget(token, input);
        const candidates = deepFindFileInputs(document).length;
        return {
          kind: input ? UPLOAD_TARGET_KIND.INPUT : UPLOAD_TARGET_KIND.DROPZONE,
          selectorMatched: input ? !!fileInputAt(target) : true,
          input: input ? describeFileInput(input) : null,
          candidates,
          ambiguous: !!input && candidates > 1
        };
      }
      await browserSleep(BROWSER_POLL_MS);
    } while (Date.now() < deadline);
    throw new Error(`no file input or dropzone found for selector ${selector} in the top frame after ${BROWSER_FIND_TIMEOUT_MS}ms `
        + `(iframes on page: ${document.querySelectorAll('iframe').length}; a form embedded in an iframe is not reachable)`);
  }

  function browserVerifyUpload({ token }) {
    const el = deepFind(document, uploadTargetSelector(token));
    const input = el && fileInputAt(el);
    const current = input?.files?.[0];
    const capture = uploadCaptures.get(token);
    const file = current || capture?.file;
    return {
      found: !!el,
      input: input ? describeFileInput(input) : null,
      attachedSize: file ? file.size : null,
      attachedName: file ? file.name : null,
      attachedType: file ? file.type : null,
      changeFired: !!capture?.changeFired,
      // The page consumed the file and reset the input — an attach, not a failure.
      consumedByPage: !current && !!capture?.file
    };
  }

  function browserReleaseUpload({ token }) {
    uploadCaptures.get(token)?.stop();
    uploadCaptures.delete(token);
    deepFind(document, uploadTargetSelector(token))?.removeAttribute(UPLOAD_TARGET_ATTR);
    return { ok: true };
  }

  const BROWSER_SCROLL_DIRECTIONS = { UP: 'up', DOWN: 'down', TOP: 'top', BOTTOM: 'bottom' };
  const BROWSER_SCROLL_VIEWPORT_RATIO = 0.8;
  const BROWSER_KEYS = { ENTER: 'Enter', TAB: 'Tab' };
  const BROWSER_KEY_CODES = {
    Enter: 13, Tab: 9, Escape: 27, Backspace: 8, Delete: 46, ' ': 32,
    ArrowLeft: 37, ArrowUp: 38, ArrowRight: 39, ArrowDown: 40, Home: 36, End: 35, PageUp: 33, PageDown: 34
  };
  const BROWSER_FOCUSABLE_SELECTOR = 'a[href], button:not([disabled]), input:not([disabled]):not([type="hidden"]), ' +
      'select:not([disabled]), textarea:not([disabled]), [contenteditable="true"], [tabindex]:not([tabindex="-1"])';
  const BROWSER_CHECKABLE_ROLES = new Set(['checkbox', 'switch', 'radio', 'menuitemcheckbox']);
  const BROWSER_ARIA_TRUE = 'true';

  function browserIsScrollable(el) {
    const overflowY = getComputedStyle(el).overflowY;
    return el.scrollHeight > el.clientHeight && overflowY !== 'visible' && overflowY !== 'hidden';
  }

  function browserScrollState(scroller) {
    const isWindow = scroller === window;
    const top = isWindow ? window.scrollY : scroller.scrollTop;
    const height = isWindow ? document.documentElement.scrollHeight : scroller.scrollHeight;
    const viewport = isWindow ? window.innerHeight : scroller.clientHeight;
    return { scrollTop: Math.round(top), scrollHeight: height, viewportHeight: viewport, atBottom: top + viewport >= height - 2 };
  }

  /** Target only → scrollIntoView. Direction → scrolls the target when it is a scrollable container, else the window; repeated `times` with `pauseMs` between steps so lazy-loaded feeds get to render. */
  async function browserScroll({ targetId, selector, direction, pixels, times = 1, pauseMs = 0 }) {
    const target = (targetId || selector) ? await findBrowserTarget({ targetId, selector }) : null;
    if (target && !direction) {
      target.scrollIntoView({ block: 'center' });
      return { ok: true, ...browserScrollState(window) };
    }
    const scroller = target && browserIsScrollable(target) ? target : window;
    const viewport = scroller === window ? window.innerHeight : scroller.clientHeight;
    const step = pixels || Math.round(viewport * BROWSER_SCROLL_VIEWPORT_RATIO);
    const fullHeight = () => (scroller === window ? document.documentElement.scrollHeight : scroller.scrollHeight);
    for (let i = 0; i < times; i++) {
      if (i > 0 && pauseMs) await browserSleep(pauseMs);
      if (direction === BROWSER_SCROLL_DIRECTIONS.TOP) scroller.scrollTo(0, 0);
      else if (direction === BROWSER_SCROLL_DIRECTIONS.BOTTOM) scroller.scrollTo(0, fullHeight());
      else scroller.scrollBy(0, direction === BROWSER_SCROLL_DIRECTIONS.UP ? -step : step);
    }
    if (pauseMs) await browserSleep(pauseMs); // let the last step's lazy content render before reporting
    return { ok: true, container: scroller === window ? 'window' : computeXPath(scroller), ...browserScrollState(scroller) };
  }

  function dispatchBrowserKey(el, type, key) {
    const keyCode = BROWSER_KEY_CODES[key] ?? (key.length === 1 ? key.toUpperCase().charCodeAt(0) : 0);
    const code = key.length === 1 ? (/[a-z]/i.test(key) ? `Key${key.toUpperCase()}` : '') : key;
    return el.dispatchEvent(new KeyboardEvent(type, { key, code, keyCode, which: keyCode, bubbles: true, cancelable: true, composed: true }));
  }

  /** Moves focus to the next/previous visible focusable element in DOM order — what the browser's own Tab would do. */
  function browserMoveFocus(from, backwards) {
    const focusables = Array.from(document.querySelectorAll(BROWSER_FOCUSABLE_SELECTOR)).filter(agentElementVisible);
    const next = focusables[focusables.indexOf(from) + (backwards ? -1 : 1)];
    if (next) next.focus();
    return next || null;
  }

  /**
   * Script-dispatched keys never get the browser's default action, so the two that forms rely on are
   * emulated after an un-cancelled keydown: Enter submits the enclosing form (from a non-textarea input),
   * Tab moves focus.
   */
  async function browserPressKey({ targetId, selector, key }) {
    const el = (targetId || selector) ? await findBrowserTarget({ targetId, selector }) : (document.activeElement || document.body);
    if (el !== document.activeElement && typeof el.focus === 'function') el.focus();
    const notCancelled = dispatchBrowserKey(el, 'keydown', key);
    if (key.length === 1 || key === BROWSER_KEYS.ENTER) dispatchBrowserKey(el, 'keypress', key);
    let effect;
    if (notCancelled && key === BROWSER_KEYS.ENTER && el instanceof HTMLInputElement && el.form) {
      el.form.requestSubmit();
      effect = 'form submitted';
    } else if (notCancelled && key === BROWSER_KEYS.TAB) {
      const next = browserMoveFocus(el, false);
      effect = next ? `focus moved to ${computeXPath(next)}` : 'no next focusable element';
    }
    dispatchBrowserKey(el, 'keyup', key);
    return { ok: true, target: computeXPath(el), defaultPrevented: !notCancelled, effect };
  }

  async function browserHover({ targetId, selector }) {
    const el = await findBrowserTarget({ targetId, selector });
    dispatchHoverEvents(el);
    return { ok: true, selector: computeXPath(el), text: agentElementLabel(el) };
  }

  function dispatchHoverEvents(el) {
    el.scrollIntoView({ block: 'center' });
    const rect = el.getBoundingClientRect();
    const init = { bubbles: true, cancelable: true, composed: true, clientX: rect.left + rect.width / 2, clientY: rect.top + rect.height / 2 };
    el.dispatchEvent(new PointerEvent('pointerover', init));
    el.dispatchEvent(new PointerEvent('pointerenter', { ...init, bubbles: false }));
    el.dispatchEvent(new MouseEvent('mouseover', init));
    el.dispatchEvent(new MouseEvent('mouseenter', { ...init, bubbles: false }));
    el.dispatchEvent(new PointerEvent('pointermove', init));
    el.dispatchEvent(new MouseEvent('mousemove', init));
  }

  /** Only primitives are returned for the live property, so a DOM object/function never reaches the JSON response. */
  function browserPrimitive(value) {
    return value === null || ['string', 'number', 'boolean'].includes(typeof value) ? value : undefined;
  }

  async function browserGetAttribute({ targetId, selector, name }) {
    const el = await findBrowserTarget({ targetId, selector });
    if (name) {
      return { name, attribute: el.getAttribute(name), property: browserPrimitive(el[name]) };
    }
    return {
      tag: el.tagName.toLowerCase(),
      attributes: Object.fromEntries(Array.from(el.attributes).map((a) => [a.name, a.value])),
      value: browserPrimitive(el.value),
      checked: browserPrimitive(el.checked),
      disabled: browserPrimitive(el.disabled),
      text: agentElementLabel(el),
      visible: agentElementVisible(el)
    };
  }

  function browserIsChecked(el) {
    if (el instanceof HTMLInputElement) return el.checked;
    return el.getAttribute('aria-checked') === BROWSER_ARIA_TRUE;
  }

  const BROWSER_CHECKABLE_INPUT_TYPES = new Set(['checkbox', 'radio']);
  const BROWSER_CUSTOM_CHECKBOX_SELECTOR = '[aria-checked], .custom-checkbox, .checkmark';
  const BROWSER_CHECKBOX_GROUP_SELECTOR = '[role="group"], [role="radiogroup"], fieldset, [class*="checkbox-group" i], [class*="checkbox" i]';
  const BROWSER_CHECKABLE_INPUT_SELECTOR = 'input[type="checkbox"], input[type="radio"]';
  const BROWSER_CHECK_SETTLE_MS = 100;
  const BROWSER_CHECK_METHODS = { ALREADY: 'already', CLICK: 'click', FALLBACK: 'fallback' };
  const BROWSER_OPAQUE_THRESHOLD = 0.01;
  const BROWSER_SR_ONLY_MAX_PX = 1;

  const isCheckableInput = (el) => el instanceof HTMLInputElement && BROWSER_CHECKABLE_INPUT_TYPES.has(el.type);

  /** Styled-away inputs (display:none, opacity:0, off-screen) — a click on them never reaches the UI library's handler. */
  function browserIsVisuallyHidden(el) {
    if (!agentElementVisible(el)) return true;
    if (parseFloat(getComputedStyle(el).opacity) < BROWSER_OPAQUE_THRESHOLD) return true;
    const rect = el.getBoundingClientRect();
    // left:-9999px parking, or the sr-only 1px clip pattern
    return rect.right <= 0 || (rect.width <= BROWSER_SR_ONLY_MAX_PX && rect.height <= BROWSER_SR_ONLY_MAX_PX);
  }

  function labelFor(input) {
    return (input.id && document.querySelector(`label[for="${CSS.escape(input.id)}"]`)) || input.closest('label');
  }

  /**
   * Splits a target into {control} (whose state is read) and {clickTarget} (what a user would actually click):
   * a label → its input; a hidden input → its label; a custom box (.checkmark, aria-checked, or anything inside
   * a checkbox group) → the box itself, with any input it wraps as the control.
   */
  function resolveCheckable(el) {
    if (el instanceof HTMLLabelElement) {
      const control = el.control || el.querySelector(BROWSER_CHECKABLE_INPUT_SELECTOR);
      if (isCheckableInput(control)) return { control, clickTarget: el };
    }
    if (isCheckableInput(el)) {
      const label = browserIsVisuallyHidden(el) ? labelFor(el) : null;
      return { control: el, clickTarget: label && agentElementVisible(label) ? label : el };
    }
    if (BROWSER_CHECKABLE_ROLES.has(el.getAttribute('role')) || el.hasAttribute('aria-checked')) {
      return { control: el, clickTarget: el };
    }
    if (el.matches(BROWSER_CUSTOM_CHECKBOX_SELECTOR) || el.closest(BROWSER_CHECKBOX_GROUP_SELECTOR)) {
      const label = el.closest('label');
      const wrapped = el.querySelector(BROWSER_CHECKABLE_INPUT_SELECTOR)
          || label?.control
          || el.parentElement?.querySelector(BROWSER_CHECKABLE_INPUT_SELECTOR);
      if (isCheckableInput(wrapped)) return { control: wrapped, clickTarget: el };
      const ariaBox = el.closest('[aria-checked]') || el.querySelector('[aria-checked]');
      if (ariaBox) return { control: ariaBox, clickTarget: el };
    }
    throw new Error(`not a checkbox/radio/switch: <${el.tagName.toLowerCase()}>`);
  }

  /** Last resort for inputs a click didn't toggle: native checked setter + React tracker reset + the events frameworks listen to. */
  function forceCheckedState(input, checked) {
    const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'checked')?.set;
    const previous = input.checked;
    if (setter) setter.call(input, checked); else input.checked = checked;
    if (input._valueTracker) input._valueTracker.setValue(String(previous));
    // A plain Event (not MouseEvent) 'click' reaches React's checkbox onChange without re-running the toggle activation behaviour.
    for (const type of ['change', 'input', 'click']) input.dispatchEvent(new Event(type, { bubbles: true }));
  }

  /** Idempotent: acts only when the state differs; clicks what a user would click, then forces the state if the click didn't take. */
  async function browserCheck({ targetId, selector, checked = true }) {
    const target = await findBrowserTarget({ targetId, selector });
    const { control, clickTarget } = resolveCheckable(target);
    let method = BROWSER_CHECK_METHODS.ALREADY;
    if (browserIsChecked(control) !== checked) {
      method = BROWSER_CHECK_METHODS.CLICK;
      clickTarget.scrollIntoView({ block: 'center' });
      clickTarget.click();
      await browserSleep(BROWSER_CHECK_SETTLE_MS);
      if (browserIsChecked(control) !== checked && isCheckableInput(control)) {
        method = BROWSER_CHECK_METHODS.FALLBACK;
        forceCheckedState(control, checked);
        await browserSleep(BROWSER_CHECK_SETTLE_MS);
      }
    }
    const result = browserIsChecked(control);
    if (result !== checked) throw new Error(`state did not change (still ${result ? 'checked' : 'unchecked'})`);
    return { ok: true, checked: result, method, selector: computeXPath(control) };
  }

  // ---- Batch form fill (browser_fill_form) ----
  const BROWSER_FORM_FIELD_TYPES = { TEXT: 'text', CHECKBOX: 'checkbox', SELECT: 'select' };
  const BROWSER_TRUE_STRINGS = new Set(['true', '1', 'yes', 'on', 'checked']);

  const BROWSER_FORM_FIELD_FILLERS = {
    [BROWSER_FORM_FIELD_TYPES.TEXT]: async (field) => typeIntoField(await findBrowserTarget(field), field),
    [BROWSER_FORM_FIELD_TYPES.CHECKBOX]: (field) => browserCheck({ ...field,
      checked: typeof field.value === 'boolean' ? field.value : BROWSER_TRUE_STRINGS.has(browserNormalize(field.value)) }),
    [BROWSER_FORM_FIELD_TYPES.SELECT]: (field) => browserSelect({ ...field, value: String(field.value ?? ''), label: String(field.value ?? '') })
  };

  /** Fills every field in order in one round trip; a failing field is reported and the rest still run. */
  async function browserFillForm({ fields = [] }) {
    const bannerDismissed = (await dismissCookieBanner()).dismissed;
    const errors = [];
    let filledCount = 0;
    for (const [index, field] of fields.entries()) {
      const filler = BROWSER_FORM_FIELD_FILLERS[field.type || BROWSER_FORM_FIELD_TYPES.TEXT];
      try {
        if (!filler) throw new Error(`unknown field type: ${field.type}`);
        await filler(field);
        filledCount++;
      } catch (e) {
        errors.push({ index, selector: field.selector, targetId: field.targetId, type: field.type, error: e.message });
      }
    }
    return { success: errors.length === 0, filledCount, errors, bannerDismissed };
  }

  const BROWSER_HANDLERS = {
    BROWSER_READ_PAGE: browserReadPage,
    BROWSER_CLICK: browserClick,
    BROWSER_TYPE: browserType,
    BROWSER_SELECT: browserSelect,
    BROWSER_UPLOAD_FILE: browserUploadFile,
    BROWSER_PREPARE_UPLOAD: browserPrepareUpload,
    BROWSER_VERIFY_UPLOAD: browserVerifyUpload,
    BROWSER_RELEASE_UPLOAD: browserReleaseUpload,
    BROWSER_SCROLL: browserScroll,
    BROWSER_PRESS_KEY: browserPressKey,
    BROWSER_HOVER: browserHover,
    BROWSER_GET_ATTRIBUTE: browserGetAttribute,
    BROWSER_CHECK: browserCheck,
    BROWSER_DISMISS_COOKIE_BANNER: dismissCookieBanner,
    BROWSER_FILL_FORM: browserFillForm,
    BROWSER_GET_CONSOLE_ERRORS: browserGetConsoleErrors,
    BROWSER_COLLECT_FORM_ERRORS: browserCollectFormErrors,
    BROWSER_ELEMENT_EXISTS: ({ selector }) => ({ exists: !!resolveBrowserSelector(selector) })
  };

  // ---- Manual (user-driven) apply-flow recorder -----------------------------------------------------
  // Passively observes a human filling out a real application form themselves, reporting each action to
  // background.js as it happens — the manual counterpart to the Browser Agent layer above, which only
  // ever acts on explicit AGENT_EXECUTE_ACTION commands from an MCP-driving model. Gated by
  // applyFlowRecordingActive exactly like pickModeActive above: listeners are always registered, the
  // handler just no-ops when recording isn't active, so a fresh page load in a still-recording tab picks
  // back up the moment background.js re-sends SET_APPLY_FLOW_RECORDING after its own onUpdated check.
  let applyFlowRecordingActive = false;

  const APPLY_FLOW_CLICK_SELECTOR = 'button, a, input[type="checkbox"], input[type="radio"], ' +
      'input[type="submit"], input[type="button"], [role="button"], [role="checkbox"], ' +
      '[role="tab"], [role="menuitem"], summary';
  const APPLY_FLOW_TEXT_INPUT_TYPES = new Set(['text', 'email', 'tel', 'number', 'url', 'search', 'password', undefined, '']);

  function reportRecordedStep(action, el, recordedValue) {
    chrome.runtime.sendMessage({
      type: 'APPLY_FLOW_RECORDED_STEP',
      action,
      selectorPrimary: computeXPath(el),
      recordedValue: recordedValue == null ? undefined : recordedValue
    });
  }

  function handleApplyFlowClick(e) {
    if (!applyFlowRecordingActive) return;
    const path = e.composedPath ? e.composedPath() : [e.target];
    const el = path.find(n => n instanceof HTMLElement && n.matches && n.matches(APPLY_FLOW_CLICK_SELECTOR)) || (e.target instanceof HTMLElement ? e.target.closest(APPLY_FLOW_CLICK_SELECTOR) : null);
    if (!el) return;
    reportRecordedStep('CLICK', el);
  }

  function handleApplyFlowChange(e) {
    if (!applyFlowRecordingActive) return;
    const path = e.composedPath ? e.composedPath() : [e.target];
    const el = path.find(n => n instanceof HTMLElement && (n instanceof HTMLInputElement || n instanceof HTMLSelectElement || n instanceof HTMLTextAreaElement)) || (e.target instanceof HTMLElement ? e.target : null);
    if (!(el instanceof HTMLElement)) return;
    if (el instanceof HTMLInputElement && el.type === 'file') {
      reportRecordedStep('UPLOAD_FILE', el);
      return;
    }
    if (el instanceof HTMLInputElement && (el.type === 'checkbox' || el.type === 'radio')) {
      // Already recorded as a CLICK by handleApplyFlowClick — el.click() replays a toggle correctly,
      // there's no separate value semantics worth a second step here.
      return;
    }
    if (el instanceof HTMLSelectElement) {
      reportRecordedStep('TYPE', el, el.value);
      return;
    }
    if ((el instanceof HTMLInputElement && APPLY_FLOW_TEXT_INPUT_TYPES.has(el.type)) || el instanceof HTMLTextAreaElement) {
      reportRecordedStep('TYPE', el, el.value);
    }
  }

  // contenteditable rich-text boxes (some ATS "cover letter" fields) never fire 'change' — 'blur' (with
  // capture, since blur doesn't bubble) is the only reliable "user is done editing this" signal for them.
  function handleApplyFlowBlur(e) {
    if (!applyFlowRecordingActive) return;
    const path = e.composedPath ? e.composedPath() : [e.target];
    const el = path.find(n => n instanceof HTMLElement && (n instanceof HTMLInputElement || n instanceof HTMLTextAreaElement || n.isContentEditable)) || (e.target instanceof HTMLElement ? e.target : null);
    if (!el) return;
    if (el.isContentEditable) {
      reportRecordedStep('TYPE', el, (el.innerText || el.textContent || '').trim());
      return;
    }
    if ((el instanceof HTMLInputElement && APPLY_FLOW_TEXT_INPUT_TYPES.has(el.type)) || el instanceof HTMLTextAreaElement) {
      if (el.value) {
        reportRecordedStep('TYPE', el, el.value);
      }
    }
  }

  // A real <form> submit is a best-effort "the human just finished" signal for background.js's
  // auto-finish (see APPLY_FLOW_FORM_SUBMITTED there) — additive to the side panel's own manual
  // Finish/Cancel buttons, which stay the reliable fallback for SPA forms with no real submit event.
  function handleApplyFlowSubmit(e) {
    if (!applyFlowRecordingActive) return;
    chrome.runtime.sendMessage({ type: 'APPLY_FLOW_FORM_SUBMITTED' });
  }

  document.addEventListener('click', handleApplyFlowClick, true);
  document.addEventListener('change', handleApplyFlowChange, true);
  document.addEventListener('blur', handleApplyFlowBlur, true);
  document.addEventListener('submit', handleApplyFlowSubmit, true);

  // ---- Replay-failure human takeover: draw attention + detect the human taking over -----------------
  // Arms the moment a replay failure flags this tab (AWAIT_HUMAN_TAKEOVER, from background.js's
  // ApplyFlowRun) — a blinking window plus a title prefix, until the first real sign the candidate is
  // looking at this tab, at which point background.js is told once and auto-arms the recorder above from
  // the broken step onward (see APPLY_FLOW_HUMAN_TOOK_OVER there).
  let applyFlowOriginalTitle = null;

  function restoreApplyFlowTitle() {
    if (applyFlowOriginalTitle != null) {
      document.title = applyFlowOriginalTitle;
      applyFlowOriginalTitle = null;
    }
  }

  function handleApplyFlowHumanActivity() {
    document.removeEventListener('focus', handleApplyFlowHumanActivity, true);
    document.removeEventListener('pointerdown', handleApplyFlowHumanActivity, true);
    document.removeEventListener('keydown', handleApplyFlowHumanActivity, true);
    restoreApplyFlowTitle();
    chrome.runtime.sendMessage({ type: 'APPLY_FLOW_HUMAN_TOOK_OVER' });
  }

  // ---- LinkedIn post search / post details scraping (MCP tools linkedin_search_posts / linkedin_get_post_details) ----
  // LinkedIn's feed DOM uses obfuscated, frequently-changing class names, so cards are located through stable
  // anchors (activity urns in data-urn attributes / permalinks) and every field has a generic fallback.
  const LN_POST_URN_RE = /urn:li:(?:activity|ugcPost|share):(\d{10,})|(?:activity|ugcPost|share)[-:](\d{10,})/;
  const LN_POST_SCROLL_DELAY_MS = 900;
  const LN_POST_SCROLL_MAX_STEPS = 40;
  const LN_POST_SCROLL_MAX_STALLS = 4;
  const LN_POST_DEFAULT_LIMIT = 15;
  const LN_POST_WAIT_MS = 12000;
  const LN_POST_POLL_MS = 400;
  const LN_POST_MORE_COMMENTS_MAX_CLICKS = 30;
  const LN_POST_MORE_COMMENTS_WAIT_MS = 1100;
  const LN_POST_MIN_TEXT_CHARS = 20;
  const LN_POST_REAL_ID_MIN_DIGITS = 16;
  const LN_POST_COPIED_LINK_EVENT = 'jobsearcher:linkedin-copied-link';
  const LN_POST_MENU_BUTTON_RE = /control menu|more actions|more options|menu kontrolne|więcej opcji/i;
  const LN_POST_COPY_LINK_RE = /copy link to post|skopiuj link do posta|kopiuj link do posta/i;
  const LN_POST_MENU_ITEM_MAX_CHARS = 60;
  const LN_POST_MENU_WAIT_MS = 2500;
  const LN_POST_MENU_POLL_MS = 150;
  const LN_POST_LINK_RE = /^https?:\/\/(www\.)?(linkedin\.com|lnkd\.in)\//i;
  const LN_POST_HEADER_MAX_LINES = 14;
  const LN_POST_FOLLOW_RE = /^(follow|connect|obserwuj|nawiąż kontakt)$/i;
  const LN_POST_AUTHOR_LINK_SELECTOR = 'a[href*="/in/"], a[href*="/company/"], a[href*="/school/"]';
  const LN_POST_BODY_SELECTOR = '.update-components-text, .feed-shared-update-v2__description, [data-view-name="feed-commentary"], .feed-shared-inline-show-more-text, .break-words, .attributed-text-segment-list__content, span[dir="ltr"]';
  const LN_POST_SEE_MORE_RE = /^(…\s*)?(see more|show more|ещё|więcej|pokaż więcej|…więcej|\.\.\.more|…more)$/i;
  const LN_POST_LOAD_COMMENTS_RE = /(load|show|view|see)\s+(more|previous)\s+(comments|replies)|(more|previous)\s+(comments|replies)|(\d+\s+)?(replies|reply)$|załaduj więcej komentarzy|więcej komentarzy|poprzednie komentarze|odpowiedzi/i;
  const LN_POST_COMMENT_SELECTOR = 'article.comments-comment-entity, article.comments-comment-item, [data-id^="urn:li:comment"], div.comments-comment-item';

  function lnPostUrnId(text) {
    const m = (text || '').match(LN_POST_URN_RE);
    return m ? (m[1] || m[2]) : null;
  }

  function lnPostToUrn(id) {
    return id ? `urn:li:activity:${id}` : null;
  }

  function lnPostCount(text) {
    const m = (text || '').replace(/[, \s]/g, '').match(/(\d+(?:\.\d+)?)(k|tys)?/i);
    if (!m) return null;
    const n = parseFloat(m[1]);
    return m[2] ? Math.round(n * 1000) : Math.round(n);
  }

  /** The first line-like text of an element, deduping LinkedIn's visible + visually-hidden doubled spans. */
  function lnPostText(el) {
    if (!el) return '';
    return lnJobDedupeDoubled(el.innerText || el.textContent || '');
  }

  /** Author block: first profile/company link in `root` that carries text. */
  function lnPostAuthor(root) {
    const links = Array.from(root.querySelectorAll('a[href*="/in/"], a[href*="/company/"], a[href*="/school/"]'));
    for (const a of links) {
      const href = lnJobStripQuery(a.href);
      const nameEl = a.querySelector('.update-components-actor__title span[aria-hidden="true"], .comments-comment-meta__description-title, span[dir="ltr"], span[aria-hidden="true"]');
      const name = lnJobDedupeDoubled(((nameEl && nameEl.textContent.trim()) || a.innerText || '').trim().split('\n')[0]);
      if (name && !/^(follow|connect|obserwuj|nawiąż)/i.test(name)) return { el: a, name, url: href };
    }
    return { el: null, name: '', url: '' };
  }

  function lnPostHeadline(root) {
    return lnJobFirstText(root, [
      '.update-components-actor__description', '.update-components-actor__supplementary-actor-info',
      '.comments-comment-meta__description-subtitle', '.comments-post-meta__headline'
    ]);
  }

  function lnPostPostedAt(root) {
    const sub = root.querySelector('.update-components-actor__sub-description, .comments-comment-meta__data, time');
    if (sub) {
      const t = lnPostText(sub).split('•')[0].trim();
      if (t) return t;
    }
    const m = (root.innerText || '').match(/\b(\d+\s?(?:s|m|min|h|d|w|mo|yr|y|godz\.?|dni|tyg\.?|mies\.?)|\d+\s+(?:second|minute|hour|day|week|month|year)s?\s+ago)\b/i);
    return m ? m[0] : '';
  }

  /** Post body: the commentary block, falling back to the longest text-bearing descendant. */
  function lnPostBody(root) {
    // Longest candidate outside author links: the first span[dir=ltr] is usually the author's profile headline.
    let text = '';
    for (const el of root.querySelectorAll(LN_POST_BODY_SELECTOR)) {
      if (el.closest(LN_POST_AUTHOR_LINK_SELECTOR) || el.closest(LN_POST_COMMENT_SELECTOR)) continue;
      const t = (el.innerText || '').trim();
      if (t.length > text.length) text = t;
    }
    if (text.length >= LN_POST_MIN_TEXT_CHARS) return text;
    let best = '';
    for (const node of root.querySelectorAll('span, div, p')) {
      if (node.closest(LN_POST_COMMENT_SELECTOR) || node.closest(LN_POST_AUTHOR_LINK_SELECTOR)) continue;
      const t = (node.innerText || '').trim();
      if (t.length > best.length && t.length < 8000 && node.children.length < 40) best = t;
    }
    return lnPostStripCardHeader(best);
  }

  /** Drops the card header ("Feed post", author, headline, age, Follow) that precedes the commentary in a whole-card text. */
  function lnPostStripCardHeader(text) {
    const lines = text.split('\n');
    const followAt = lines.slice(0, LN_POST_HEADER_MAX_LINES).findIndex((l) => LN_POST_FOLLOW_RE.test(l.trim()));
    return followAt < 0 ? text : lines.slice(followAt + 1).join('\n').trim();
  }

  function lnPostCounts(root) {
    const reactionsEl = root.querySelector('.social-details-social-counts__reactions-count, [aria-label*="reaction" i], [aria-label*="reakcj" i]');
    const reactions = reactionsEl ? lnPostCount(reactionsEl.getAttribute('aria-label') || reactionsEl.textContent) : null;
    let comments = null;
    for (const el of root.querySelectorAll('button, a, span')) {
      const t = lnJobClean(el.getAttribute('aria-label') || el.textContent);
      const m = t.match(/^(\d[\d,.\s]*[k]?)\s+(comments?|komentarz\w*)/i);
      if (m) { comments = lnPostCount(m[1]); break; }
    }
    return { reactions, comments };
  }

  function lnPostExpandSeeMore(root) {
    for (const btn of root.querySelectorAll('button, span[role="button"]')) {
      if (btn.closest(LN_POST_COMMENT_SELECTOR)) continue;
      const t = lnJobClean(btn.textContent);
      if (LN_POST_SEE_MORE_RE.test(t) || /feed-shared-inline-show-more-text__see-more/.test(btn.className || '')) {
        try { btn.click(); } catch (e) { /* best-effort */ }
      }
    }
  }

  let lnPostCopiedLink = '';
  let lnPostCopiedAny = '';
  window.addEventListener(LN_POST_COPIED_LINK_EVENT, (e) => {
    lnPostCopiedAny = String(e.detail || '');
    if (LN_POST_LINK_RE.test(lnPostCopiedAny)) lnPostCopiedLink = lnPostCopiedAny;
  });

  async function lnPostWaitFor(probe, timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    for (;;) {
      const found = probe();
      if (found) return found;
      if (Date.now() >= deadline) return null;
      await lnJobSleep(LN_POST_MENU_POLL_MS);
    }
  }

  function lnPostMenuButton(root) {
    for (const btn of root.querySelectorAll('button, [role="button"]')) {
      if (btn.closest(LN_POST_COMMENT_SELECTOR)) continue;
      if (LN_POST_MENU_BUTTON_RE.test(btn.getAttribute('aria-label') || '')) return btn;
    }
    return null;
  }

  /** The innermost menu entry whose text says "copy link to post"; menus are often rendered outside the card. */
  function lnPostCopyLinkItem() {
    let best = null;
    for (const el of document.querySelectorAll('[role="menuitem"], li, button, div[role="button"], a')) {
      const t = lnJobClean(el.innerText || el.textContent);
      if (t.length > LN_POST_MENU_ITEM_MAX_CHARS || !LN_POST_COPY_LINK_RE.test(t)) continue;
      if (!best || best.contains(el)) best = el;
    }
    return best;
  }

  /** Real permalink of a post via its "..." menu -> "Copy link to post"; '' when LinkedIn's menu is not found. */
  async function lnPostCopyLink(root) {
    const btn = lnPostMenuButton(root);
    if (!btn) return '';
    root.scrollIntoView({ block: 'center' });
    lnPostCopiedLink = '';
    lnPostCopiedAny = '';
    btn.click();
    const item = await lnPostWaitFor(lnPostCopyLinkItem, LN_POST_MENU_WAIT_MS);
    if (item) {
      const target = item.closest('button, [role="menuitem"], [role="button"], li, a') || item;
      for (const type of ['pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click']) {
        target.dispatchEvent(new MouseEvent(type, { bubbles: true, cancelable: true, view: window }));
      }
      await lnPostWaitFor(() => lnPostCopiedLink, LN_POST_MENU_WAIT_MS);
    }
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, bubbles: true }));
    await lnJobSleep(LN_POST_MENU_POLL_MS);
    return lnJobStripQuery(lnPostCopiedLink);
  }

  /** Synthetic ids (see lnPostHashId) are 11 digits; real LinkedIn activity ids are 19 digits. */
  function lnPostIsSyntheticId(id) {
    return String(id).length < LN_POST_REAL_ID_MIN_DIGITS;
  }

  /** A real permalink for the post: the card's own anchor if present, else built from a real id, else ''. */
  function lnPostPermalink(root, urnId) {
    for (const a of root.querySelectorAll('a[href*="/feed/update/"], a[href*="/posts/"]')) {
      if (a.closest(LN_POST_COMMENT_SELECTOR)) continue;
      const href = lnJobStripQuery(a.href);
      if (/\d{16,}/.test(href)) return href;
    }
    return lnPostIsSyntheticId(urnId) ? '' : `https://www.linkedin.com/feed/update/${lnPostToUrn(urnId)}/`;
  }

  /** Parses one post container into a card; null when it is not a recognisable post. */
  function lnPostParse(root, urnId) {
    const author = lnPostAuthor(root);
    const text = lnPostBody(root);
    if (!urnId || (!text && !author.name)) return null;
    const counts = lnPostCounts(root);
    return {
      urn: lnPostToUrn(urnId),
      url: lnPostPermalink(root, urnId),
      author: author.name,
      authorUrl: author.url,
      authorHeadline: lnPostHeadline(root),
      text,
      postedAtText: lnPostPostedAt(root),
      reactions: counts.reactions,
      commentsCount: counts.comments
    };
  }

  /** Every post container on the page, keyed by activity id: data-urn holders first, then permalink anchors. */
  function lnPostContainers() {
    const found = new Map();
    for (const el of document.querySelectorAll('[data-urn*="activity"], [data-urn*="ugcPost"], [data-id*="activity"], [data-id*="ugcPost"]')) {
      if (el.matches('[data-id^="urn:li:comment"]') || el.closest(LN_POST_COMMENT_SELECTOR)) continue;
      const id = lnPostUrnId(el.getAttribute('data-urn') || el.getAttribute('data-id'));
      if (id && !found.has(id)) found.set(id, el);
    }
    if (found.size === 0) {
      for (const a of document.querySelectorAll('a[href*="activity"], a[href*="ugcPost"]')) {
        const id = lnPostUrnId(a.getAttribute('href'));
        if (!id || found.has(id)) continue;
        let el = a;
        for (let i = 0; i < 12 && el.parentElement; i++) {
          el = el.parentElement;
          if ((el.innerText || '').length > 150 && el.querySelectorAll('a[href*="activity"]').length <= 6) break;
        }
        found.set(id, el);
      }
    }
    if (found.size === 0) lnPostContainersByAuthor(found);
    return found;
  }

  const LN_POST_CONTAINER_SELECTOR = '.feed-shared-update-v2, [data-urn], [data-chameleon-result-urn], [data-view-name*="feed"], li.artdeco-list__item, div[data-view-component]';
  const LN_POST_PERMALINK_SELECTOR = 'a[href*="/feed/update/"], a[href*="/posts/"], a[href*="activity"]';
  const LN_POST_MIN_CONTAINER_CHARS = 80;
  const LN_POST_CARD_CLIMB_MAX = 15;

  /** Stable numeric hash so a post without an explicit URN keeps the same synthetic id across scrapes. */
  function lnPostHashId(text) {
    let h = 5381;
    for (let i = 0; i < text.length; i++) h = ((h * 33) ^ text.charCodeAt(i)) >>> 0;
    return `9${String(h).padStart(10, '0')}`;
  }

  function lnPostExplicitId(root) {
    for (const attr of ['data-chameleon-result-urn', 'data-urn', 'data-id']) {
      const own = lnPostUrnId(root.getAttribute(attr)) || lnPostUrnId((root.querySelector(`[${attr}]`) || {getAttribute: () => ''}).getAttribute(attr));
      if (own) return own;
    }
    for (const a of root.querySelectorAll(LN_POST_PERMALINK_SELECTOR)) {
      const id = lnPostUrnId(a.getAttribute('href'));
      if (id) return id;
      const m = (a.href || '').match(/(\d{10,})/);
      if (m) return m[1];
    }
    return null;
  }

  /** Largest ancestor of an author link that still holds a single author profile: the header, "..." menu and body of one card. */
  function lnPostCardRoot(link) {
    let best = null;
    let el = link.parentElement;
    for (let i = 0; el && el !== document.body && i < LN_POST_CARD_CLIMB_MAX; i++, el = el.parentElement) {
      const authors = new Set(Array.from(el.querySelectorAll(LN_POST_AUTHOR_LINK_SELECTOR)).map((a) => lnJobStripQuery(a.href)));
      if (authors.size > 1) break;
      best = el;
    }
    return best;
  }

  /** Search-result fallback: author links are the reliable anchor; each one resolves to its enclosing post container. */
  function lnPostContainersByAuthor(found) {
    const roots = [];
    for (const a of document.querySelectorAll('a[href*="/in/"], a[href*="/company/"]')) {
      if (a.closest(LN_POST_COMMENT_SELECTOR) || a.closest('header, nav, aside')) continue;
      // Search-result cards carry only hashed class names, so climb from the link to the whole card.
      const el = lnPostCardRoot(a);
      if (!el || (el.innerText || '').length < LN_POST_MIN_CONTAINER_CHARS || roots.includes(el)) continue;
      roots.push(el);
    }
    // Keep innermost containers only: an ancestor wrapping several posts is not itself a post.
    const posts = roots.filter((r) => !roots.some((o) => o !== r && r.contains(o)));
    for (const root of posts) {
      let id = lnPostExplicitId(root);
      if (!id) {
        const author = lnPostAuthor(root);
        const firstSentence = (lnPostBody(root) || '').split(/(?<=[.!?])\s|\n/)[0].slice(0, 200);
        if (!author.name && !firstSentence) continue;
        id = lnPostHashId(`${author.name}|${firstSentence}`);
      }
      if (!found.has(id)) found.set(id, root);
    }
  }

  function lnPostDiagnostics() {
    const roots = new Map();
    lnPostContainersByAuthor(roots);
    return `rootsCount=${roots.size} urnHolders=${document.querySelectorAll('[data-urn*="activity"]').length} activityLinks=${document.querySelectorAll('a[href*="activity"]').length} `
      + `profileLinks=${document.querySelectorAll('a[href*="/in/"]').length} comments=${document.querySelectorAll(LN_POST_COMMENT_SELECTOR).length} `
      + `bodyLen=${(document.body.innerText || '').length} url=${location.pathname}`;
  }

  // ---- LinkedIn people search / profile contact info / connection request (MCP tools linkedin_search_people,
  // linkedin_get_profile_contact_info, linkedin_send_connection_request). Same approach as the post scraper: stable
  // anchors (profile links, aria-labels, roles) plus text heuristics, since LinkedIn's class names are obfuscated.
  const LN_PEOPLE_WAIT_MS = 12000;
  const LN_PEOPLE_POLL_MS = 400;
  const LN_PEOPLE_SCROLL_DELAY_MS = 900;
  const LN_PEOPLE_SCROLL_MAX_STEPS = 12;
  const LN_PEOPLE_DEFAULT_LIMIT = 10;
  const LN_PEOPLE_DEGREE_RE = /(?:^|[\s·•])(1st|2nd|3rd\+?|1\.|2\.|3\.\+?)(?=$|[\s·•])/i;
  const LN_PEOPLE_NOISE_LINE_RE = /^(connect|message|follow|pending|view profile|nawiąż kontakt|wiadomość|obserwuj|•|·|\d+(st|nd|rd)\+?)$/i;
  const LN_PEOPLE_SLUG_RE = /\/in\/([^/?#]+)/;
  const LN_PROFILE_MODAL_SELECTOR = '[role="dialog"], .artdeco-modal';
  const LN_PROFILE_MODAL_WAIT_MS = 8000;
  const LN_PROFILE_ACTION_WAIT_MS = 5000;
  const LN_PROFILE_SETTLE_MS = 1200;
  const LN_CONNECT_NOTE_MAX_CHARS = 300;
  const LN_PROFILE_CONTACT_LINK_SELECTOR = 'a[href*="overlay/contact-info"], a[id*="top-card-text-details-contact-info"]';
  const LN_CONNECT_LABEL_RE = /^(connect|nawiąż kontakt|dodaj do sieci)$/i;
  const LN_MESSAGE_LABEL_RE = /^(message|wiadomość)$/i;
  const LN_PENDING_LABEL_RE = /^(pending|oczekuje|withdraw|wycofaj)/i;
  const LN_ADD_NOTE_RE = /add a note|dodaj notatkę/i;
  const LN_SEND_NOTE_RE = /^(send|wyślij)$/i;
  const LN_SEND_NO_NOTE_RE = /send without a note|wyślij bez notatki/i;
  const LN_MORE_ACTIONS_RE = /^(more|więcej)$|more actions|więcej działań/i;
  const LN_INMAIL_RE = /inmail/i;
  const LN_EMAIL_RE = /[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}/i;
  const LN_PHONE_RE = /\+?\d[\d\s().-]{6,}\d/;
  const LN_AVAILABILITY_FIRST = '1st connection';
  const LN_AVAILABILITY_OPEN = 'Open Profile';
  const LN_AVAILABILITY_INMAIL = 'InMail required';
  const LN_AVAILABILITY_UNKNOWN = 'unknown';

  function lnPeopleLines(el) {
    return (el.innerText || '').split('\n').map((l) => lnJobDedupeDoubled(l)).filter(Boolean);
  }

  /** One result card per distinct /in/<slug> profile link; the card root is the link's closest list item. */
  function lnPeopleContainers() {
    const found = new Map();
    for (const a of document.querySelectorAll('main a[href*="/in/"]')) {
      const m = a.href.match(LN_PEOPLE_SLUG_RE);
      if (!m || found.has(m[1])) continue;
      const root = a.closest('li') || a.closest('[data-view-name], [role="listitem"], .entity-result');
      if (root && lnPeopleLines(root).length > 1) found.set(m[1], { root, link: a });
    }
    return found;
  }

  function lnPeopleParse(root, link) {
    const lines = lnPeopleLines(root);
    const name = lnJobDedupeDoubled((link.querySelector('span[aria-hidden="true"]') || link).textContent.split('\n')[0]) || lines[0] || '';
    let degree = null;
    const rest = [];
    for (const line of lines) {
      if (line === name) continue;
      const d = line.match(LN_PEOPLE_DEGREE_RE);
      if (d && line.length <= 12) { degree = degree || d[1].replace('.', ''); continue; }
      if (LN_PEOPLE_NOISE_LINE_RE.test(line)) continue;
      rest.push(line.replace(/^[•·]\s*/, ''));
    }
    return {
      name, headline: rest[0] || '', location: rest[1] || '',
      profileUrl: lnJobStripQuery(link.href), connectionDegree: degree
    };
  }

  async function scrapeLinkedInPeopleSearch(maxResults) {
    const limit = Math.max(1, maxResults || LN_PEOPLE_DEFAULT_LIMIT);
    const waitUntil = Date.now() + LN_PEOPLE_WAIT_MS;
    while (lnPeopleContainers().size === 0 && Date.now() < waitUntil) await lnJobSleep(LN_PEOPLE_POLL_MS);
    const people = new Map();
    for (let step = 0; step < LN_PEOPLE_SCROLL_MAX_STEPS && people.size < limit; step++) {
      for (const [slug, { root, link }] of lnPeopleContainers()) {
        if (people.has(slug)) continue;
        const person = lnPeopleParse(root, link);
        if (person.name && !/^linkedin member$/i.test(person.name)) people.set(slug, person);
        if (people.size >= limit) break;
      }
      window.scrollBy(0, Math.round(window.innerHeight * 0.9));
      await lnJobSleep(LN_PEOPLE_SCROLL_DELAY_MS);
    }
    if (people.size === 0) return { people: [], error: `no people found (title: ${document.title})` };
    return { people: Array.from(people.values()).slice(0, limit) };
  }

  function lnProfileTopCard() {
    return document.querySelector('main section') || document.querySelector('main') || document.body;
  }

  /** Visible buttons/links inside the profile's top-card action row, keyed by trimmed label. */
  function lnProfileActions() {
    const scope = document.querySelector('main') || document.body;
    return Array.from(scope.querySelectorAll('button, a[role="button"], a[href*="/preload/custom-invite"], [role="menuitem"]'))
      .filter((el) => el.offsetParent !== null)
      .map((el) => ({ el, label: lnJobClean(el.getAttribute('aria-label') || el.innerText || el.textContent) }));
  }

  /** Aria-labels read "Invite <name> to connect", so match a prefix as well as the bare "Connect" label. */
  function lnFindConnectAction() {
    return lnProfileActions().find(({ el, label }) => LN_CONNECT_LABEL_RE.test(label)
      || /^invite .+ to connect$/i.test(label) || /\/preload\/custom-invite/.test(el.getAttribute('href') || ''));
  }

  function lnFindMessageAction() {
    return lnProfileActions().find(({ label }) => LN_MESSAGE_LABEL_RE.test(label) || /^message\b/i.test(label));
  }

  /** Clicks the top-card "More" overflow so Connect hidden inside it becomes findable. */
  async function lnOpenMoreActions() {
    const more = lnProfileActions().find(({ label }) => LN_MORE_ACTIONS_RE.test(label));
    if (!more) return false;
    more.el.click();
    await lnJobSleep(LN_PROFILE_SETTLE_MS);
    return true;
  }

  async function lnWaitFor(predicate, timeoutMs) {
    const until = Date.now() + timeoutMs;
    while (Date.now() < until) {
      const value = predicate();
      if (value) return value;
      await lnJobSleep(LN_PEOPLE_POLL_MS);
    }
    return null;
  }

  function lnProfileDegree() {
    const m = (lnProfileTopCard().innerText || '').match(/[·•]\s*(1st|2nd|3rd\+?)\b/i);
    return m ? m[1] : null;
  }

  /** Heuristic: 1st degree = direct message; a Message button on a non-1st profile = Open Profile; otherwise InMail. */
  function lnProfileAvailability(degree) {
    if (degree && /^1st/i.test(degree)) return LN_AVAILABILITY_FIRST;
    const message = lnFindMessageAction();
    if (message) return LN_INMAIL_RE.test(message.label) || /premium/i.test(message.el.innerText || '') ? LN_AVAILABILITY_INMAIL : LN_AVAILABILITY_OPEN;
    return degree ? LN_AVAILABILITY_INMAIL : LN_AVAILABILITY_UNKNOWN;
  }

  function lnCloseModal() {
    const dismiss = document.querySelector(`${LN_PROFILE_MODAL_SELECTOR} button[aria-label*="ismiss" i], ${LN_PROFILE_MODAL_SELECTOR} button[aria-label*="amknij" i]`);
    if (dismiss) dismiss.click();
  }

  function lnParseContactModal(modal) {
    const emails = new Set();
    const phones = new Set();
    const websites = new Set();
    for (const a of modal.querySelectorAll('a[href]')) {
      const href = a.getAttribute('href') || '';
      if (href.startsWith('mailto:')) emails.add(decodeURIComponent(href.slice('mailto:'.length)).split('?')[0].trim());
      else if (href.startsWith('tel:')) phones.add(href.slice('tel:'.length).trim());
      else if (/^https?:\/\//i.test(href) && !/linkedin\.com\/(in|overlay)\//i.test(href) && !/linkedin\.com\/help/i.test(href)) websites.add(lnJobStripQuery(a.href));
    }
    // Phones are plain text next to a "Phone" heading, not links.
    for (const section of modal.querySelectorAll('section, div.pv-contact-info__contact-type')) {
      const heading = lnJobClean((section.querySelector('h3, .pv-contact-info__header') || {}).textContent || '');
      if (!/phone|telefon/i.test(heading)) continue;
      const m = (section.innerText || '').replace(heading, '').match(LN_PHONE_RE);
      if (m) phones.add(lnJobClean(m[0]));
    }
    if (emails.size === 0) {
      const m = (modal.innerText || '').match(LN_EMAIL_RE);
      if (m) emails.add(m[0]);
    }
    return { emails: [...emails], phones: [...phones], websites: [...websites] };
  }

  async function scrapeLinkedInProfileContactInfo() {
    await lnWaitFor(() => document.querySelector('main h1'), LN_PEOPLE_WAIT_MS);
    await lnJobSleep(LN_PROFILE_SETTLE_MS);
    const name = lnJobDedupeDoubled((document.querySelector('main h1') || {}).textContent || '');
    if (!name) return { error: `profile did not load (title: ${document.title})` };
    const degree = lnProfileDegree();
    const availability = lnProfileAvailability(degree);
    const contactLink = document.querySelector(LN_PROFILE_CONTACT_LINK_SELECTOR);
    const base = { name, connectionDegree: degree, messageAvailability: availability, profileUrl: lnJobStripQuery(location.href) };
    if (!contactLink) return { ...base, emails: [], phones: [], websites: [], note: 'no Contact info link on this profile' };
    contactLink.click();
    const modal = await lnWaitFor(() => document.querySelector(LN_PROFILE_MODAL_SELECTOR), LN_PROFILE_MODAL_WAIT_MS);
    if (!modal) return { ...base, emails: [], phones: [], websites: [], note: 'Contact info modal did not open' };
    await lnJobSleep(LN_PROFILE_SETTLE_MS);
    const contact = lnParseContactModal(modal);
    lnCloseModal();
    return { ...base, ...contact };
  }

  async function lnClickModalButton(labelRe, timeoutMs) {
    const button = await lnWaitFor(() => Array.from(document.querySelectorAll(`${LN_PROFILE_MODAL_SELECTOR} button`))
      .find((b) => b.offsetParent !== null && !b.disabled && labelRe.test(lnJobClean(b.getAttribute('aria-label') || b.innerText))), timeoutMs);
    if (!button) return false;
    button.click();
    return true;
  }

  async function sendLinkedInConnectionRequest(note) {
    await lnWaitFor(() => document.querySelector('main h1'), LN_PEOPLE_WAIT_MS);
    await lnJobSleep(LN_PROFILE_SETTLE_MS);
    const trimmed = (note || '').trim();
    if (trimmed.length > LN_CONNECT_NOTE_MAX_CHARS) return { error: `note exceeds ${LN_CONNECT_NOTE_MAX_CHARS} characters` };
    const degree = lnProfileDegree();
    if (degree && /^1st/i.test(degree)) return { sent: false, status: 'already_connected' };
    if (lnProfileActions().some(({ label }) => LN_PENDING_LABEL_RE.test(label))) return { sent: false, status: 'already_pending' };

    let connect = lnFindConnectAction();
    if (!connect && await lnOpenMoreActions()) connect = lnFindConnectAction();
    if (!connect) return { sent: false, status: 'connect_unavailable', error: 'no Connect action on this profile (Follow-only or restricted)' };
    connect.el.click();

    const dialog = await lnWaitFor(() => document.querySelector(LN_PROFILE_MODAL_SELECTOR), LN_PROFILE_ACTION_WAIT_MS);
    if (!dialog) return { sent: false, status: 'dialog_missing', error: 'invite dialog did not open' };
    await lnJobSleep(LN_PROFILE_SETTLE_MS);
    if (trimmed) {
      if (!await lnClickModalButton(LN_ADD_NOTE_RE, LN_PROFILE_ACTION_WAIT_MS)) return { sent: false, status: 'note_unavailable', error: 'Add a note button not found (note quota reached?)' };
      const textarea = await lnWaitFor(() => document.querySelector(`${LN_PROFILE_MODAL_SELECTOR} textarea`), LN_PROFILE_ACTION_WAIT_MS);
      if (!textarea) return { sent: false, status: 'note_unavailable', error: 'note textarea not found' };
      textarea.focus();
      setNativeValue(textarea, trimmed);
      textarea.dispatchEvent(new Event('input', { bubbles: true }));
      await lnJobSleep(LN_PROFILE_SETTLE_MS);
      if (!await lnClickModalButton(LN_SEND_NOTE_RE, LN_PROFILE_ACTION_WAIT_MS)) return { sent: false, status: 'send_unavailable', error: 'Send button not found' };
    } else if (!await lnClickModalButton(LN_SEND_NO_NOTE_RE, LN_PROFILE_ACTION_WAIT_MS)
        && !await lnClickModalButton(LN_SEND_NOTE_RE, LN_PROFILE_ACTION_WAIT_MS)) {
      return { sent: false, status: 'send_unavailable', error: 'Send button not found' };
    }
    await lnJobSleep(LN_PROFILE_SETTLE_MS);
    const confirmed = lnProfileActions().some(({ label }) => LN_PENDING_LABEL_RE.test(label))
      || !document.querySelector(LN_PROFILE_MODAL_SELECTOR);
    return { sent: confirmed, status: confirmed ? 'sent' : 'unconfirmed', noteIncluded: !!trimmed };
  }

  async function scrapeLinkedInPostSearch(maxResults) {
    const limit = Math.max(1, maxResults || LN_POST_DEFAULT_LIMIT);
    const waitUntil = Date.now() + LN_POST_WAIT_MS;
    while (lnPostContainers().size === 0 && Date.now() < waitUntil) await lnJobSleep(LN_POST_POLL_MS);

    const posts = new Map();
    let stalls = 0;
    for (let step = 0; step < LN_POST_SCROLL_MAX_STEPS && posts.size < limit; step++) {
      const before = posts.size;
      for (const [id, root] of lnPostContainers()) {
        if (posts.has(id)) continue;
        lnPostExpandSeeMore(root);
        const card = lnPostParse(root, id);
        if (card) {
          const link = await lnPostCopyLink(root);
          if (link) {
            card.url = link;
            const realId = lnPostUrnId(link);
            if (realId && !lnPostIsSyntheticId(realId)) card.urn = lnPostToUrn(realId);
          }
          posts.set(id, card);
        }
        if (posts.size >= limit) break;
      }
      stalls = posts.size === before ? stalls + 1 : 0;
      if (stalls >= LN_POST_SCROLL_MAX_STALLS) break;
      window.scrollBy(0, Math.round(window.innerHeight * 0.9));
      await lnJobSleep(LN_POST_SCROLL_DELAY_MS);
    }
    if (posts.size === 0) return { posts: [], error: `no posts found (${lnPostDiagnostics()}, title: ${document.title})` };
    return { posts: Array.from(posts.values()).slice(0, limit) };
  }

  /** Clicks "load more comments" / "show replies" controls until nothing new appears or `max` comments are loaded. */
  async function lnPostLoadComments(max) {
    for (let i = 0; i < LN_POST_MORE_COMMENTS_MAX_CLICKS; i++) {
      if (document.querySelectorAll(LN_POST_COMMENT_SELECTOR).length >= max) return;
      const btn = Array.from(document.querySelectorAll('button')).find((b) => {
        if (b.disabled || !b.closest('.comments-comments-list, .comments-comment-list, .comments-replies-list, .comments-comment-entity, .comments-comment-item, [class*="comments"]')) return false;
        return LN_POST_LOAD_COMMENTS_RE.test(lnJobClean(b.getAttribute('aria-label') || b.textContent));
      });
      if (!btn) return;
      btn.scrollIntoView({ block: 'center' });
      try { btn.click(); } catch (e) { return; }
      await lnJobSleep(LN_POST_MORE_COMMENTS_WAIT_MS);
    }
  }

  function lnPostCommentId(el, index) {
    const raw = el.getAttribute('data-id') || el.id || '';
    return raw || `c${index}`;
  }

  function lnPostParseComments(max) {
    const nodes = Array.from(document.querySelectorAll(LN_POST_COMMENT_SELECTOR));
    const ids = new Map();
    const out = [];
    nodes.forEach((el, index) => {
      if (out.length >= max) return;
      // The outer wrapper and an inner article can both match; keep the outermost only.
      const outer = el.parentElement ? el.parentElement.closest(LN_POST_COMMENT_SELECTOR) : null;
      if (outer) {
        const replyList = el.closest('.comments-replies-list, [class*="replies-list"]');
        if (!replyList || !outer.contains(replyList)) return; // same comment matched twice, not a reply
      }
      const id = lnPostCommentId(el, index);
      ids.set(el, id);
      const author = lnPostAuthor(el);
      const bodyEl = el.querySelector('.comments-comment-item__main-content, .comments-comment-entity__content, .update-components-text, span[dir="ltr"]');
      const text = bodyEl ? (bodyEl.innerText || '').trim() : '';
      if (!text && !author.name) return;
      const likesEl = el.querySelector('.comments-comment-social-bar__reactions-count--cr, [class*="reactions-count"]');
      out.push({
        id,
        parentId: outer ? ids.get(outer) || lnPostCommentId(outer, -1) : null,
        author: author.name,
        authorUrl: author.url,
        authorHeadline: lnPostHeadline(el),
        text,
        postedAtText: lnPostPostedAt(el),
        likes: likesEl ? lnPostCount(likesEl.textContent) : null
      });
    });
    return out;
  }

  async function scrapeLinkedInPostDetails(urn, maxComments) {
    const max = Math.max(1, maxComments || 60);
    const wantedId = lnPostUrnId(urn);
    const waitUntil = Date.now() + LN_POST_WAIT_MS;
    let root = null;
    while (Date.now() < waitUntil) {
      const containers = lnPostContainers();
      root = (wantedId && containers.get(wantedId)) || containers.values().next().value || null;
      if (root && (root.innerText || '').length > LN_POST_MIN_TEXT_CHARS) break;
      await lnJobSleep(LN_POST_POLL_MS);
    }
    if (!root) return { post: {}, error: `post container not found (timed out) (${lnPostDiagnostics()}, title: ${document.title})` };

    lnPostExpandSeeMore(root);
    await lnJobSleep(LN_JOB_SHOW_MORE_WAIT_MS);
    const card = lnPostParse(root, wantedId || [...lnPostContainers().keys()][0]);
    if (!card) return { post: {}, error: `post could not be parsed (${lnPostDiagnostics()})` };

    await lnPostLoadComments(max);
    card.comments = lnPostParseComments(max);
    return { post: card };
  }

  // ---- LinkedIn job search / job details scraping (MCP tools linkedin_search_jobs / linkedin_get_job_details) ----
  const LN_JOB_LIST_SELECTORS = ['.jobs-search-results-list', '.scaffold-layout__list-detail-inner', 'ul.jobs-search__results-list'];
  const LN_JOB_CARD_SELECTOR = 'li[data-occludable-job-id], .job-card-container, .base-card';
  const LN_JOB_SCROLL_DELAY_MS = 250;
  const LN_JOB_SCROLL_MAX_STEPS = 60;
  const LN_JOB_SCROLL_MAX_STALLS = 5;
  const LN_JOB_DEFAULT_LIMIT = 25;
  const LN_JOB_DETAILS_WAIT_MS = 12000; // 2-pane view fetches the description asynchronously after the SPA redirect
  const LN_JOB_DETAILS_POLL_MS = 300;
  const LN_JOB_SHOW_MORE_WAIT_MS = 300;
  const LN_JOB_ID_PATTERN = /(\d{5,})/;
  const LN_JOB_DESCRIPTION_SELECTORS = [
    '#job-details', '.jobs-description-content__text', '.jobs-description__content', '.jobs-box__html-content',
    '.show-more-less-html__markup', 'div.description__text', 'section.show-more-less-html', '.jobs-description',
    '[data-job-id] .jobs-description__content', '.jobs-search__job-details--container',
    '.core-rail', '.decorated-job-posting__details', 'main#main-content', 'article'
  ];
  const LN_JOB_WORKPLACE_PATTERN = /\b(remote|hybrid|on-?site)\b/i;

  function lnJobSleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
  }

  function lnJobClean(text) {
    return (text || '').replace(/\s+/g, ' ').trim();
  }

  /** LinkedIn renders titles twice (visible + visually-hidden span), so "Dev Dev" collapses to "Dev". */
  function lnJobDedupeDoubled(text) {
    const t = lnJobClean(text);
    const half = Math.floor(t.length / 2);
    if (t.length > 2 && t.length % 2 === 1 && t[half] === ' ' && t.slice(0, half) === t.slice(half + 1)) return t.slice(0, half);
    return t;
  }

  function lnJobFirstText(root, selectors) {
    for (const sel of selectors) {
      const el = root.querySelector(sel);
      const text = el ? lnJobDedupeDoubled(el.textContent) : '';
      if (text) return text;
    }
    return '';
  }

  function lnJobStripQuery(url) {
    return (url || '').replace(/[?#].*$/, '');
  }

  function lnJobStripWorkplace(text) {
    return lnJobClean((text || '').replace(/\((remote|hybrid|on-?site)\)/i, ''));
  }

  function lnJobIsScrollable(el) {
    if (!el || el.scrollHeight <= el.clientHeight + 1) return false;
    const overflowY = getComputedStyle(el).overflowY;
    return overflowY === 'auto' || overflowY === 'scroll';
  }

  /** The element that actually scrolls the results (LinkedIn's list pane, not the page), or null for window scroll. */
  function lnJobFindScrollContainer() {
    const starts = LN_JOB_LIST_SELECTORS.map((sel) => document.querySelector(sel));
    const firstCard = document.querySelector(LN_JOB_CARD_SELECTOR);
    starts.push(firstCard && firstCard.parentElement);
    for (let el of starts) {
      while (el && el !== document.body) {
        if (lnJobIsScrollable(el)) return el;
        el = el.parentElement;
      }
    }
    return null;
  }

  function lnJobCardId(card) {
    const inner = card.querySelector('[data-job-id]');
    const attr = card.getAttribute('data-job-id') || card.getAttribute('data-occludable-job-id') || (inner && inner.getAttribute('data-job-id'));
    const fromAttr = attr && attr.match(LN_JOB_ID_PATTERN);
    if (fromAttr) return fromAttr[1];
    for (const a of card.querySelectorAll('a[href]')) {
      const m = a.href.match(/(?:jobs\/view\/(?:[^/?#]*?-)?|currentJobId=)(\d+)/);
      if (m) return m[1];
    }
    return '';
  }

  /** Scrolls the virtualized results list step by step until enough cards are rendered, the list ends, or progress stalls. */
  async function lnJobScrollResults(target) {
    const container = lnJobFindScrollContainer();
    let lastCount = -1;
    let stalls = 0;
    for (let step = 0; step < LN_JOB_SCROLL_MAX_STEPS; step++) {
      const cards = document.querySelectorAll(LN_JOB_CARD_SELECTOR);
      const count = new Set(Array.from(cards).map(lnJobCardId).filter(Boolean)).size;
      if (count >= target) break;
      stalls = count === lastCount ? stalls + 1 : 0;
      if (stalls >= LN_JOB_SCROLL_MAX_STALLS) break;
      lastCount = count;
      if (cards.length) cards[cards.length - 1].scrollIntoView({ block: 'end' });
      if (container) container.scrollBy(0, Math.max(container.clientHeight * 0.8, 300));
      else window.scrollBy(0, Math.max(window.innerHeight * 0.8, 300));
      await lnJobSleep(LN_JOB_SCROLL_DELAY_MS);
    }
  }

  function lnJobWorkplaceType(text) {
    const m = (text || '').match(LN_JOB_WORKPLACE_PATTERN);
    return m ? m[1].toLowerCase().replace('onsite', 'on-site') : '';
  }

  function lnJobParseCard(card) {
    const jobId = lnJobCardId(card);
    const title = lnJobFirstText(card, ['.job-card-list__title--link', '.job-card-list__title', '.base-search-card__title', 'a.job-card-container__link', 'a[href*="/jobs/view/"]']);
    if (!jobId || !title) return null; // virtualized placeholder not rendered yet
    const companyLink = card.querySelector('a[href*="/company/"]');
    const company = lnJobFirstText(card, ['.job-card-container__primary-description', '.artdeco-entity-lockup__subtitle', '.base-search-card__subtitle'])
      || lnJobClean(companyLink && companyLink.textContent);
    const locationRaw = lnJobFirstText(card, ['.job-card-container__metadata-item', '.artdeco-entity-lockup__caption', '.job-search-card__location']);
    const timeEl = card.querySelector('.job-card-container__listed-time, .job-search-card__listdate, time');
    const applyMethod = card.querySelector('.job-card-container__apply-method');
    return {
      jobId,
      title,
      company,
      companyUrl: companyLink ? lnJobStripQuery(companyLink.href) : '',
      location: lnJobStripWorkplace(locationRaw),
      workplaceType: lnJobWorkplaceType(locationRaw) || lnJobWorkplaceType(card.innerText),
      postedTimeAgo: timeEl ? (lnJobClean(timeEl.textContent) || timeEl.getAttribute('datetime') || '') : '',
      isEasyApply: /easy apply/i.test((applyMethod ? applyMethod.textContent : '') + ' ' + card.innerText),
      url: `https://www.linkedin.com/jobs/view/${jobId}/`
    };
  }

  async function scrapeLinkedInJobSearch(maxResults) {
    const limit = Math.max(1, maxResults || LN_JOB_DEFAULT_LIMIT);
    await lnJobScrollResults(limit);
    const jobs = [];
    const seen = new Set();
    for (const card of document.querySelectorAll(LN_JOB_CARD_SELECTOR)) {
      const job = lnJobParseCard(card);
      if (!job || seen.has(job.jobId)) continue;
      seen.add(job.jobId);
      jobs.push(job);
      if (jobs.length >= limit) break;
    }
    return { jobs };
  }

  function lnJobFindDescriptionEl() {
    for (const sel of LN_JOB_DESCRIPTION_SELECTORS) {
      const el = document.querySelector(sel);
      if (el && lnJobClean(el.textContent)) return el;
    }
    return lnJobFindDescriptionByHeading();
  }

  const LN_JOB_DESCRIPTION_HEADING_RE = /^(about the job|about this job|job description|o ofercie|opis oferty|opis stanowiska|informacje o ofercie)\b/i;
  const LN_JOB_DESCRIPTION_MIN_EXTRA_CHARS = 200;

  /** Fallback for obfuscated-class layouts: the smallest ancestor of the "About the job" heading that holds real body text. */
  function lnJobFindDescriptionByHeading() {
    const heading = Array.from(document.querySelectorAll('h1, h2, h3, h4, span, p'))
      .find((el) => el.children.length === 0 && LN_JOB_DESCRIPTION_HEADING_RE.test(lnJobClean(el.textContent)));
    if (!heading) return null;
    const headingLen = lnJobClean(heading.textContent).length;
    for (let node = heading.parentElement; node && node !== document.body; node = node.parentElement) {
      if (lnJobClean(node.innerText).length > headingLen + LN_JOB_DESCRIPTION_MIN_EXTRA_CHARS) return node;
    }
    return null;
  }

  /** Compact DOM hints for a failed description lookup, so the next selector fix needs no manual inspection. */
  function lnJobDescriptionDiagnostics() {
    const hints = Array.from(document.querySelectorAll('[id*="description" i], [class*="description" i], [class*="job-details" i]'))
      .slice(0, 8)
      .map((el) => `${el.tagName.toLowerCase()}#${el.id}.${String(el.className).split(/\s+/).slice(0, 3).join('.')}(${lnJobClean(el.textContent).length})`);
    const headings = Array.from(document.querySelectorAll('h1, h2, h3')).slice(0, 8).map((h) => lnJobClean(h.textContent).slice(0, 40));
    return `candidates=[${hints.join(' | ')}] headings=[${headings.join(' | ')}] bodyLen=${document.body.innerText.length}`;
  }

  async function lnJobWaitForDescription() {
    for (let waited = 0; waited < LN_JOB_DETAILS_WAIT_MS; waited += LN_JOB_DETAILS_POLL_MS) {
      const el = lnJobFindDescriptionEl();
      if (el) return el;
      // A small scroll nudges LinkedIn to hydrate the job block.
      if (waited === LN_JOB_DETAILS_POLL_MS * 3) window.scrollBy(0, 300);
      await lnJobSleep(LN_JOB_DETAILS_POLL_MS);
    }
    return null;
  }

  async function lnJobExpandDescription() {
    const specific = document.querySelector('.jobs-description__footer-button, button.show-more-less-html__button--more, [data-tracking-control-name="public_jobs_show-more-html-btn"]');
    const showMoreRe = /show more|pokaż więcej/i;
    const generic = Array.from(document.querySelectorAll('button'))
      .filter((b) => showMoreRe.test(b.getAttribute('aria-label') || '') || showMoreRe.test(b.textContent || ''))
      .find((b) => b.closest('.jobs-description, .jobs-description__container, .description__text, .show-more-less-html'));
    const btn = specific || generic;
    if (btn) {
      btn.click();
      await lnJobSleep(LN_JOB_SHOW_MORE_WAIT_MS);
    }
  }

  function lnJobCriteria() {
    const criteria = { seniorityLevel: '', employmentType: '', jobFunction: '', industries: '' };
    const byHeader = {
      'seniority level': 'seniorityLevel', 'employment type': 'employmentType', 'job function': 'jobFunction', industries: 'industries'
    };
    for (const li of document.querySelectorAll('.description__job-criteria-list li, .description__job-criteria-item')) {
      const header = li.querySelector('.description__job-criteria-subheader, h3');
      const value = li.querySelector('.description__job-criteria-text, span');
      const key = byHeader[lnJobClean(header && header.textContent).toLowerCase()];
      const text = lnJobClean(value && value.textContent);
      if (key && text) criteria[key] = text;
    }
    // Logged-in layout: free-text insight pills such as "Hybrid · Full-time · Mid-Senior level".
    const insightText = Array.from(document.querySelectorAll('.job-details-jobs-unified-top-card__job-insight, .job-details-fit-level-preferences button'))
      .map((el) => el.innerText).join('\n');
    for (const token of insightText.split(/[\n·]/).map(lnJobClean).filter(Boolean)) {
      if (/level|director|executive|associate|entry/i.test(token)) {
        if (!criteria.seniorityLevel) criteria.seniorityLevel = token;
      } else if (/full-time|part-time|contract|temporary|internship|volunteer/i.test(token)) {
        if (!criteria.employmentType) criteria.employmentType = token;
      }
    }
    return criteria;
  }

  function lnJobTopCardText() {
    const el = document.querySelector('.job-details-jobs-unified-top-card__primary-description-container, .jobs-unified-top-card__primary-description, .top-card-layout__entity-info, .jobs-details__main-content');
    return el ? el.innerText : '';
  }

  function lnJobApplicantCount() {
    const dedicated = document.querySelector('.num-applicants__caption, .jobs-unified-top-card__applicant-count, .job-details-jobs-unified-top-card__applicant-count');
    const haystack = (dedicated ? dedicated.innerText + '\n' : '') + lnJobTopCardText();
    const m = haystack.match(/(?:over\s+)?\d[\d,.]*\s+(?:applicants?|people clicked apply)/i);
    return m ? lnJobClean(m[0]) : '';
  }

  function lnJobRecruiter() {
    const anchor = document.querySelector('.hirer-card__hirer-information, .jobs-poster__name, .message-the-recruiter');
    if (!anchor) return null;
    const root = anchor.closest('.hirer-card__container, .jobs-poster, section, .jobs-module, .jobs-search__job-details') || anchor.parentElement || anchor;
    const link = root.querySelector('a[href*="/in/"]');
    const name = lnJobFirstText(root, ['.jobs-poster__name strong', '.jobs-poster__name', '.hirer-card__hirer-information a strong', '.hirer-card__hirer-information a'])
      || lnJobClean(link && link.textContent);
    if (!name) return null;
    return {
      name,
      title: lnJobFirstText(root, ['.hirer-card__hirer-job-title', '.jobs-poster__headline', '.hirer-card__hirer-information .text-body-small']),
      profileUrl: link ? lnJobStripQuery(link.href) : ''
    };
  }

  function lnJobTopCardFields() {
    let title = lnJobFirstText(document, ['h1.top-card-layout__title', 'h1.jobs-unified-top-card__job-title', '.job-details-jobs-unified-top-card__job-title h1', '.job-details-jobs-unified-top-card__job-title', '.jobs-search__job-details h1', '.jobs-details__main-content h1', '.top-card-layout__title', 'h1']);
    if (!title && document.title) {
      // Fallback: "Title | Company | LinkedIn" page title.
      const raw = document.title.split(/[|\-–]/)[0].trim();
      if (raw && !/search|linkedin/i.test(raw)) title = raw;
    }
    const company = lnJobFirstText(document, ['a.topcard__org-name-link', '.job-details-jobs-unified-top-card__company-name a', '.job-details-jobs-unified-top-card__company-name', '.jobs-search__job-details a[href*="/company/"]', '.jobs-unified-top-card__company-name', 'a[href*="/company/"]']);
    // Primary description reads "Company · Location · Posted · N applicants".
    const segments = lnJobTopCardText().split(/[·\n]/).map(lnJobClean).filter(Boolean);
    const location = lnJobFirstText(document, ['.topcard__flavor--bullet', '.job-details-jobs-unified-top-card__primary-description-container .tvm__text', '.job-details-jobs-unified-top-card__primary-description-container']) || (segments.length > 1 ? segments[1] : '');
    return { title, company, location: lnJobStripWorkplace(location) };
  }

  async function scrapeLinkedInJobDetails() {
    const errors = [];
    // Each section is extracted independently so one failing parser never drops the others.
    const safe = (label, fn, fallback) => {
      try { return fn(); } catch (e) { errors.push(`${label}: ${e.message}`); return fallback; }
    };
    const details = {};
    if (await lnJobWaitForDescription()) {
      await safe('expand', () => lnJobExpandDescription(), undefined);
      const descriptionEl = safe('description', () => lnJobFindDescriptionEl(), null);
      if (descriptionEl) {
        details.descriptionHtml = safe('descriptionHtml', () => descriptionEl.innerHTML, '');
        details.descriptionText = safe('descriptionText', () => descriptionEl.innerText.trim(), '');
      }
    } else {
      errors.push(`description container not found (timed out) at URL: ${location.href}, title: ${document.title}, ${lnJobDescriptionDiagnostics()}`);
    }
    Object.assign(details, safe('topCard', () => lnJobTopCardFields(), {}));
    Object.assign(details, safe('criteria', () => lnJobCriteria(), {}));
    details.applicantCount = safe('applicantCount', () => lnJobApplicantCount(), null);
    details.isEasyApply = safe('easyApply', () => {
      const applyBtn = document.querySelector('.jobs-apply-button, .jobs-s-apply button');
      return !!applyBtn && /easy apply/i.test(applyBtn.innerText + ' ' + (applyBtn.getAttribute('aria-label') || ''));
    }, false);
    details.recruiter = safe('recruiter', () => lnJobRecruiter(), null);
    return errors.length ? { details, error: errors.join('; ') } : { details };
  }

  chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
    if (msg.type === 'AWAIT_HUMAN_TAKEOVER') {
      if (applyFlowOriginalTitle == null) {
        applyFlowOriginalTitle = document.title;
        document.title = '🔴 [Needs help] ' + document.title;
      }
      document.addEventListener('focus', handleApplyFlowHumanActivity, true);
      document.addEventListener('pointerdown', handleApplyFlowHumanActivity, true);
      document.addEventListener('keydown', handleApplyFlowHumanActivity, true);
      return;
    }
    if (msg.type === 'SET_APPLY_FLOW_RECORDING') {
      applyFlowRecordingActive = !!msg.active;
      restoreApplyFlowTitle(); // safety net in case recording got armed without the activity listeners above ever firing
      return;
    }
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
    if (msg.type === 'CLICK_DOWNLOAD_ATTACHMENT') {
      const btn = document.querySelector('.msg-s-event-listitem__download-attachment-button, [class*="download-attachment-button"]');
      if (btn) {
        btn.click();
        sendResponse({ ok: true, text: btn.textContent.trim() });
      } else {
        sendResponse({ ok: false, error: 'no download button found' });
      }
      return;
    }
    if (msg.type === 'INSPECT_ATTACHMENT_DOM') {
      const links = Array.from(document.querySelectorAll('a[href]')).map(a => ({ href: a.href, text: a.textContent.trim().slice(0, 100), cls: a.className }));
      const svgs = Array.from(document.querySelectorAll('[data-test-icon], [data-view-name]')).map(el => ({ tag: el.tagName, attr: el.getAttribute('data-test-icon') || el.getAttribute('data-view-name'), text: el.textContent.trim().slice(0, 80) }));
      const docs = Array.from(document.querySelectorAll('[class*="doc"], [class*="file"], [class*="attachment"], [class*="media"], [class*="download"]')).map(el => ({ tag: el.tagName, cls: el.className, text: el.textContent.trim().slice(0, 100) }));
      sendResponse({ links: links.slice(0, 50), svgs: svgs.slice(0, 30), docs: docs.slice(0, 50) });
      return;
    }
    if (msg.type === 'SCRAPE_LINKEDIN_JOB_SEARCH') {
      scrapeLinkedInJobSearch(msg.maxResults).then(sendResponse).catch((e) => sendResponse({ jobs: [], error: e.message }));
      return true; // async - keep the message channel open for the sendResponse above
    }
    if (msg.type === 'SCRAPE_LINKEDIN_POST_SEARCH') {
      scrapeLinkedInPostSearch(msg.maxResults).then(sendResponse).catch((e) => sendResponse({ posts: [], error: e.message }));
      return true; // async - keep the message channel open for the sendResponse above
    }
    if (msg.type === 'SCRAPE_LINKEDIN_PEOPLE_SEARCH') {
      scrapeLinkedInPeopleSearch(msg.maxResults).then(sendResponse).catch((e) => sendResponse({ people: [], error: e.message }));
      return true; // async - keep the message channel open for the sendResponse above
    }
    if (msg.type === 'SCRAPE_LINKEDIN_PROFILE_CONTACT') {
      scrapeLinkedInProfileContactInfo().then(sendResponse).catch((e) => sendResponse({ error: e.message }));
      return true; // async - keep the message channel open for the sendResponse above
    }
    if (msg.type === 'SEND_LINKEDIN_CONNECTION_REQUEST') {
      sendLinkedInConnectionRequest(msg.note).then(sendResponse).catch((e) => sendResponse({ sent: false, error: e.message }));
      return true; // async - keep the message channel open for the sendResponse above
    }
    if (msg.type === 'SCRAPE_LINKEDIN_POST_DETAILS') {
      scrapeLinkedInPostDetails(msg.urn, msg.maxComments).then(sendResponse).catch((e) => sendResponse({ post: {}, error: e.message }));
      return true; // async - keep the message channel open for the sendResponse above
    }
    if (msg.type === 'SCRAPE_LINKEDIN_JOB_DETAILS') {
      scrapeLinkedInJobDetails().then(sendResponse).catch((e) => sendResponse({ details: {}, error: e.message }));
      return true; // async - keep the message channel open for the sendResponse above
    }
    if (msg.type === 'SCRAPE_LINKEDIN_CHAT') {
      sendResponse({ messages: scrapeLinkedInChat(), name: activeLinkedInConversationName() });
      return;
    }
    if (msg.type === 'DOWNLOAD_LINKEDIN_ATTACHMENT') {
      downloadLinkedInAttachment(msg.url).then(sendResponse);
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'DOWNLOAD_LINKEDIN_ATTACHMENT_VIA_BUTTON') {
      downloadLinkedInAttachmentViaButton(msg.buttonId).then(sendResponse);
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'DEBUG_SCRAPE_LINKEDIN_CHAT') {
      sendResponse(debugScrapeLinkedInChat());
      return;
    }
    if (msg.type === 'CLICK_PROFILE_MESSAGE') {
      const btns = Array.from(document.querySelectorAll('button, a'));
      const msgBtn = btns.find((b) => {
        const txt = (b.textContent || '').trim().toLowerCase();
        const aria = (b.getAttribute('aria-label') || '').toLowerCase();
        return (txt === 'message' || aria.includes('message') || aria.includes('wiadomość')) && !txt.includes('more');
      });
      if (msgBtn) {
        msgBtn.click();
        sendResponse({ ok: true, clicked: true, text: msgBtn.textContent.trim() });
      } else {
        sendResponse({ ok: false, error: 'Message button not found on page' });
      }
      return;
    }
    if (msg.type === 'DEBUG_FIND_SEND_BUTTON') {
      sendResponse(debugFindLinkedInSendButton());
      return;
    }
    if (msg.type === 'DEBUG_LINKEDIN_REPLY_CONTROLS') {
      debugLinkedInReplyControls().then(sendResponse);
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'SCRAPE_FACEBOOK_POSTS') {
      if (!isFacebookPage()) { sendResponse({ posts: [], error: 'not a facebook.com page' }); return; }
      scrapeFacebookPosts(msg.maxAgeHours).then((posts) => sendResponse({ posts }));
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'DEBUG_SCRAPE_FACEBOOK_POSTS') {
      if (!isFacebookPage()) { sendResponse({ error: 'not a facebook.com page', url: location.href }); return; }
      debugScrapeFacebookPosts().then(sendResponse);
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'SCRAPE_FACEBOOK_GROUP_LIST') {
      if (!isFacebookPage()) { sendResponse({ groups: [], error: 'not a facebook.com page' }); return; }
      sendResponse({ groups: scrapeFacebookGroupList() });
      return;
    }
    if (msg.type === 'FACEBOOK_SCROLL_LOAD_MORE') {
      if (!isFacebookPage()) { sendResponse({ done: false, error: 'not a facebook.com page' }); return; }
      scrollToLoadMorePosts(msg.rounds).then(() => sendResponse({ done: true }));
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'INSERT_LINKEDIN_REPLY') {
      prepareAndInsertLinkedInReply(msg.text, msg.replyTo).then(sendResponse);
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'INSERT_AND_SEND_LINKEDIN_REPLY') {
      insertAndSendLinkedInReply(msg.text, msg.attachments, msg.replyTo).then(sendResponse);
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'CHECK_LINKEDIN_MESSAGES') {
      // `includeUnanswered` is only ever set by the MCP LIST_UNREAD path; the periodic alarm omits it.
      const filter = msg.includeUnanswered ? LINKEDIN_ROW_FILTER.UNREAD_OR_NEEDS_REPLY : LINKEDIN_ROW_FILTER.UNREAD;
      scrapeLinkedInConversationsAcrossFolders(filter).then((conversations) => sendResponse({ conversations }));
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'LIST_ALL_LINKEDIN_CONVERSATIONS') {
      scrapeLinkedInConversationsAcrossFolders(LINKEDIN_ROW_FILTER.ALL).then((conversations) => sendResponse({ conversations }));
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'OPEN_LINKEDIN_CONVERSATION') {
      openLinkedInConversationAndScrape(msg.id, msg.folder, msg.name).then((messages) => sendResponse({ messages }));
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'INSERT_LINKEDIN_REPLY_INTO_CONVERSATION') {
      insertReplyIntoConversation(msg.id, msg.folder, msg.text, msg.name).then((ok) => sendResponse({ ok }));
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'SEND_CURRENT_DRAFT_IN_CONVERSATION') {
      sendCurrentDraftInConversation(msg.id, msg.folder, msg.text, msg.name).then((res) => sendResponse(res));
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'SEND_LINKEDIN_REPLY') {
      sendLinkedInReply(msg.text, msg.replyTo).then((res) => sendResponse(res));
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'WAIT_LINKEDIN_COMPOSE_READY') {
      waitForLinkedinComposeReady(msg.expectedName, msg.timeoutMs).then((ready) => sendResponse({ ready }));
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'WAIT_LINKEDIN_INBOX_READY') {
      waitForLinkedinInboxReady(msg.timeoutMs).then((ready) => sendResponse({ ready }));
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (Object.prototype.hasOwnProperty.call(BROWSER_HANDLERS, msg.type)) {
      Promise.resolve()
        .then(() => BROWSER_HANDLERS[msg.type](msg))
        .then(sendResponse, (e) => sendResponse({ error: e.message }));
      return true; // async
    }
    if (msg.type === 'AGENT_READ_PAGE') {
      if (window !== window.top) {
        const page = readAgentPage();
        if (page && page.elements && page.elements.length > 2) {
          sendResponse(page);
        }
        return;
      }
      sendResponse(readAgentPage());
      return;
    }
    if (msg.type === 'AGENT_EXECUTE_ACTION') {
      executeAgentAction(msg.action).then((res) => {
        if (!res.ok && window !== window.top) {
          return; // Let top frame or matching frame answer
        }
        sendResponse(res);
      });
      return true; // async
    }
    if (msg.type === 'APPLY_FLOW_CHECK_SUBMISSION') {
      sendResponse(checkApplySubmissionState());
      return;
    }
    if (msg.type === 'APPLY_FLOW_WAIT_CAPTCHA') {
      waitForCaptchaResolved({ timeoutMs: msg.timeoutMs })
        .then(sendResponse)
        .catch((e) => sendResponse({ resolved: false, error: String(e && e.message || e) }));
      return true; // async response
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

  // "Record"/"Repair" button (vacancies.html only) — same page-never-needs-to-know-the-extension-exists
  // bridge, for starting a manual (user-driven) apply-flow recording session on this vacancy instead.
  // resumeFromStepIndex (set only by the "Repair" variant, for a BROKEN platform) is forwarded as-is.
  document.addEventListener('job-searcher-apply-flow-record-start', (e) => {
    chrome.runtime.sendMessage({
      type: 'APPLY_FLOW_RECORD_START', jobId: e.detail.jobId, url: e.detail.url,
      resumeFromStepIndex: e.detail.resumeFromStepIndex
    });
  });

  // Relayed from background.js once a recording session started via the button above finishes and
  // saves successfully (see background.js's recordOriginPageTabs) — lets main.js refresh the table so
  // every vacancy on the (re)recorded platform picks up its updated Ready/Needs Repair badge live.
  chrome.runtime.onMessage.addListener((msg) => {
    if (msg.type === 'APPLY_FLOW_RECORDING_FINISHED_FOR_PAGE') {
      document.dispatchEvent(new CustomEvent('job-searcher-apply-flow-record-finished'));
    }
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

  // ---- Live message detection for an already-open, already-active LinkedIn thread ------------------
  // background.js's managed-continuation/current-user watches (see checkManagedContinuation,
  // checkCurrentUserConversation) only otherwise fire from a real tab-focus/navigation event
  // (chrome.tabs.onActivated/onUpdated) — a message that arrives while the candidate is just sitting on
  // an already-open, already-active conversation, with no tab switch and no LinkedIn SPA navigation in
  // between, would never be seen. A MutationObserver on the page catches that case: any mutation batch
  // that adds something matching the same event-listitem selector scrapeLinkedInChat itself uses is
  // treated as "a new message might have landed" and reported to background.js, debounced so a burst of
  // LinkedIn's own DOM churn (typing indicators, read receipts, etc.) collapses into one notification.
  // Gated to linkedin.com so every other page this content script runs on (matches: <all_urls>) pays
  // nothing for it; the location.pathname check inside the callback then narrows further to an actual
  // messaging thread, since LinkedIn's SPA navigation doesn't reload this script between pages.
  if (location.hostname.endsWith('linkedin.com')) {
    let mutationDebounce = null;
    function notifyThreadMutated() {
      if (!/\/messaging\//.test(location.pathname)) return;
      clearTimeout(mutationDebounce);
      mutationDebounce = setTimeout(() => {
        // After an extension reload this orphaned script's chrome.runtime is dead: sendMessage throws
        // synchronously ("Extension context invalidated"), so .catch alone is not enough. Stop observing.
        if (!chrome.runtime?.id) { messageObserver.disconnect(); return; }
        try {
          chrome.runtime.sendMessage({ type: 'LINKEDIN_THREAD_MUTATED' }).catch(() => {});
        } catch (_) {
          messageObserver.disconnect();
        }
      }, 800);
    }
    const messageObserver = new MutationObserver((mutations) => {
      if (!/\/messaging\//.test(location.pathname)) return;
      const touchedMessage = mutations.some((m) => [...m.addedNodes].some((n) =>
        n.nodeType === Node.ELEMENT_NODE &&
        (n.matches?.('.msg-s-event-listitem, [class*="event-listitem"]') ||
          n.querySelector?.('.msg-s-event-listitem, [class*="event-listitem"]'))));
      if (!touchedMessage) return;
      notifyThreadMutated();
    });
    messageObserver.observe(document.body, { childList: true, subtree: true });
    // Trigger an initial sync when page finishes loading on messaging
    setTimeout(notifyThreadMutated, 1500);
  }
})();
