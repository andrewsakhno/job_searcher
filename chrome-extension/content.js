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
      const bodyEl = el.querySelector('.msg-s-event-listitem__body, [class*="event-listitem__body"]') || el;
      const text = (bodyEl.textContent || '').trim();
      if (!text) return;
      // LinkedIn currently marks the other party's messages with a `--other` modifier directly on the
      // event-listitem itself — confirmed live via linkedin_debug_scrape's ancestor dump, which showed
      // no `.msg-s-message-group` ancestor exists any more at all (own vs. other used to be a modifier
      // on that wrapping group), so the old `.closest(...)` lookup always came back null and every
      // message was silently misreported as 'them', including the extension's own past replies —
      // corrupting the transcript handed to the LLM. Also checking the nearest group ancestor (if any
      // markup variant still has one) for resilience, but the item's own class is the confirmed signal.
      const group = el.closest('.msg-s-message-group, [class*="message-group"]');
      const isOther = /--other\b/.test(el.className) || !!(group && /--other\b/.test(group.className));
      messages.push({ sender: isOther ? 'them' : 'me', text });
    });
    return messages;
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
    const sampleItems = [...items].slice(0, 5).map((el) => {
      const bodyEl = el.querySelector('.msg-s-event-listitem__body, [class*="event-listitem__body"]');
      const group = el.closest('.msg-s-message-group, [class*="message-group"]');
      const ancestors = [];
      let node = el;
      for (let i = 0; i < 6 && node; i++) {
        ancestors.push({ tag: node.tagName, className: node.className || null, ariaLabel: node.getAttribute?.('aria-label') || null });
        node = node.parentElement;
      }
      return {
        className: el.className,
        textPreview: (el.textContent || '').trim().slice(0, 120),
        hasBodyEl: !!bodyEl,
        bodyTextPreview: bodyEl ? (bodyEl.textContent || '').trim().slice(0, 120) : null,
        groupClassName: group ? group.className : null,
        ancestors
      };
    });
    return {
      url: location.href,
      isLinkedinConversationUrl: /\/messaging\//.test(location.pathname),
      itemsRealSelectorCount: itemsReal.length,
      itemsFallbackSelectorCount: itemsFallback.length,
      headingsRealSelectorCount: headingsReal.length,
      headingsFallbackSelectorCount: headingsFallback.length,
      sampleItems,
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
    return { name, snippet, isUnread, id: `${name}::${snippet}` };
  }

  /**
   * Every conversation in the messaging inbox's left-hand list currently marked unread, tagged with
   * whichever folder is active when called ('focused' or 'requests' — see switchLinkedInFolder).
   */
  function scrapeUnreadLinkedInConversations(folder = 'focused') {
    const conversations = [];
    findLinkedInConversationRows().forEach((row) => {
      const info = linkedInConversationRowInfo(row);
      if (!info.isUnread || !info.snippet) return;
      conversations.push({ id: info.id, name: info.name, snippet: info.snippet, folder });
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
   * Scans unread items across both the main inbox and, if the account has one, the separate
   * "Message requests" folder (pending conversations from people not yet connected) — LinkedIn keeps
   * these behind a different folder tab, so a plain listitem scrape only ever sees whichever folder
   * is currently active. Deliberately leaves the requests folder open if it switched into one — the
   * next step (openLinkedInConversationAndScrape) is about to click into a conversation there anyway.
   */
  async function scrapeAllUnreadLinkedInConversations() {
    const focused = scrapeUnreadLinkedInConversations('focused');
    const switchedToRequests = await switchLinkedInFolder(REQUESTS_FOLDER_KEYWORDS);
    const requests = switchedToRequests ? scrapeUnreadLinkedInConversations('requests') : [];
    return [...focused, ...requests];
  }

  function findConversationRowById(id) {
    for (const row of findLinkedInConversationRows()) {
      if (linkedInConversationRowInfo(row).id === id) return row;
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

  /** Switches into the conversation's own folder if needed, then clicks its list entry — this is the "switch to the persona" step, so failing to find it (list re-rendered, snippet moved on to a newer message, account has no such item any more) is reported back as false rather than silently doing nothing. */
  async function openLinkedInThread(id, folder) {
    await switchLinkedInFolder(folder === 'requests' ? REQUESTS_FOLDER_KEYWORDS : FOCUSED_FOLDER_KEYWORDS);
    const row = findConversationRowById(id);
    if (!row) return false;
    row.click();
    return true;
  }

  /** Opens the given unread conversation (see openLinkedInThread) and scrapes its full thread the same way the manual "Suggest reply" panel does, grounding the auto-drafted reply in the real transcript instead of just the inbox preview snippet. */
  async function openLinkedInConversationAndScrape(id, folder) {
    if (!(await openLinkedInThread(id, folder))) return [];
    const loaded = await waitUntil(() => {
      const messages = scrapeLinkedInChat();
      return messages.length ? messages : null;
    });
    return loaded || [];
  }

  /** Re-opens a specific conversation — this can run minutes after the reply was first drafted, once the LLM lane resolves it, so it may not be the thread currently on screen — and types the drafted reply into its compose box. Never sends it; the candidate still reviews and hits Send themselves. */
  async function insertReplyIntoConversation(id, folder, text) {
    if (!(await openLinkedInThread(id, folder))) return false;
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
    return true;
  }

  const SEND_BUTTON_KEYWORDS = ['send', 'отправить'];

  /** Locates the compose form's own Send button by real markup first, then by visible text/aria-label (same "real class, then generic fallback" idiom as the rest of the LinkedIn helpers above) — scoped to the form the compose box lives in so a same-labelled button elsewhere on the page is never picked by mistake. */
  function findLinkedInSendButton() {
    const box = document.querySelector('.msg-form__contenteditable[contenteditable="true"], div[role="textbox"][contenteditable="true"]');
    const scope = (box && box.closest('form, .msg-form')) || document;
    const direct = scope.querySelector('.msg-form__send-button, button[type="submit"]');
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
   * scrapeAllUnreadLinkedInConversations), so a `document`-wide `querySelector('button[type="submit"]')`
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

  /**
   * Inserts the reply into the open conversation's compose box and, once LinkedIn's own Send button
   * enables itself (it starts disabled until the box has content — the input event insertLinkedInReply
   * fires drives that, but its own React state update lands a beat later), clicks it. This is the one
   * place in the extension that actually sends a LinkedIn message rather than leaving it for the
   * candidate to send — only wired to the manual "LinkedIn Assistant" panel's explicit "Approve & Send"
   * button, never to the unattended Auto-Check draft list or the goal-directed browser agent.
   */
  async function insertAndSendLinkedInReply(text) {
    if (!insertLinkedInReply(text)) return { inserted: false, sent: false };
    const btn = await waitUntil(() => {
      const candidate = findLinkedInSendButton();
      return candidate && !candidate.disabled ? candidate : null;
    }, 2000, 100);
    if (!btn) return { inserted: true, sent: false };
    btn.click();
    return { inserted: true, sent: true };
  }

  /**
   * Clicks the currently-open conversation's own Send button on whatever is sitting in the compose box
   * right now — never types anything itself, so a candidate's own edit (or clearing of the box) is
   * always respected. Shared by sendCurrentDraftInConversation below (which re-opens a specific
   * conversation first) and the side panel's own "current user" auto-send countdown
   * (SEND_LINKEDIN_REPLY), which never needs to re-open anything since it only ever fires against the
   * tab that's already showing the conversation it just drafted for.
   */
  async function sendLinkedInReply() {
    // The candidate may have already replied themselves (typed their own message and hit LinkedIn's own
    // Send button) in the time between the draft being inserted and this auto-send firing — the compose
    // box goes empty either way, so an empty-box check alone can't tell "already answered" apart from
    // "just not ready yet", and a caller that treats both the same keeps retrying forever, repeatedly
    // re-opening/switching this conversation. Checking the transcript's last message directly tells them
    // apart: if it's already 'me', the candidate answered — stop, don't retry.
    const messages = scrapeLinkedInChat();
    if (messages.length && messages[messages.length - 1].sender === 'me') {
      return { sent: false, alreadyAnswered: true };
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
  async function sendCurrentDraftInConversation(id, folder) {
    if (!(await openLinkedInThread(id, folder))) return { sent: false, alreadyAnswered: false };
    return sendLinkedInReply();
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

  /** Serializes every visible interactive element into a compact list an LLM can reason over, plus the page's own url/title for orientation. Capped at AGENT_MAX_ELEMENTS so a huge feed page doesn't blow up the prompt. */
  function readAgentPage() {
    const nodes = Array.from(document.querySelectorAll(AGENT_INTERACTIVE_SELECTOR))
        .filter(agentElementVisible)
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
        editable: el.isContentEditable || el instanceof HTMLInputElement || el instanceof HTMLTextAreaElement
      };
    });
    return { url: location.href, title: document.title, elements };
  }

  function findAgentElement(targetId) {
    return document.querySelector(`[data-agent-id="${CSS.escape(String(targetId))}"]`);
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

  /** Executes one decided action against this page. `navigate` only accepts http(s) URLs (never javascript:/data: etc). Every other action targets an element stamped by the most recent readAgentPage() call. */
  function executeAgentAction(action) {
    const { type, targetId, value } = action || {};
    if (type === 'navigate') {
      if (!/^https?:\/\//i.test(value || '')) return { ok: false, error: 'invalid url' };
      location.href = value;
      return { ok: true };
    }
    if (type === 'scroll') {
      window.scrollBy(0, value === 'up' ? -700 : 700);
      return { ok: true };
    }
    if (type === 'wait') return { ok: true };
    const el = findAgentElement(targetId);
    if (!el) return { ok: false, error: 'target not found (page likely changed since the last read)' };
    if (type === 'click') {
      el.scrollIntoView({ block: 'center' });
      el.click();
      return { ok: true };
    }
    if (type === 'type') {
      agentTypeInto(el, value);
      return { ok: true };
    }
    return { ok: false, error: 'unknown action type' };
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
    if (msg.type === 'SCRAPE_LINKEDIN_CHAT') {
      sendResponse({ messages: scrapeLinkedInChat(), name: activeLinkedInConversationName() });
      return;
    }
    if (msg.type === 'DEBUG_SCRAPE_LINKEDIN_CHAT') {
      sendResponse(debugScrapeLinkedInChat());
      return;
    }
    if (msg.type === 'DEBUG_FIND_SEND_BUTTON') {
      sendResponse(debugFindLinkedInSendButton());
      return;
    }
    if (msg.type === 'INSERT_LINKEDIN_REPLY') {
      sendResponse({ ok: insertLinkedInReply(msg.text) });
      return;
    }
    if (msg.type === 'INSERT_AND_SEND_LINKEDIN_REPLY') {
      insertAndSendLinkedInReply(msg.text).then(sendResponse);
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'CHECK_LINKEDIN_MESSAGES') {
      scrapeAllUnreadLinkedInConversations().then((conversations) => sendResponse({ conversations }));
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'OPEN_LINKEDIN_CONVERSATION') {
      openLinkedInConversationAndScrape(msg.id, msg.folder).then((messages) => sendResponse({ messages }));
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'INSERT_LINKEDIN_REPLY_INTO_CONVERSATION') {
      insertReplyIntoConversation(msg.id, msg.folder, msg.text).then((ok) => sendResponse({ ok }));
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'SEND_CURRENT_DRAFT_IN_CONVERSATION') {
      sendCurrentDraftInConversation(msg.id, msg.folder).then((res) => sendResponse(res));
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'SEND_LINKEDIN_REPLY') {
      sendLinkedInReply().then((res) => sendResponse(res));
      return true; // async — keep the message channel open for the sendResponse above
    }
    if (msg.type === 'AGENT_READ_PAGE') {
      sendResponse(readAgentPage());
      return;
    }
    if (msg.type === 'AGENT_EXECUTE_ACTION') {
      sendResponse(executeAgentAction(msg.action));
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
    const messageObserver = new MutationObserver((mutations) => {
      if (!/\/messaging\/thread\//.test(location.pathname)) return;
      const touchedMessage = mutations.some((m) => [...m.addedNodes].some((n) =>
        n.nodeType === Node.ELEMENT_NODE &&
        (n.matches?.('.msg-s-event-listitem, [class*="event-listitem"]') ||
          n.querySelector?.('.msg-s-event-listitem, [class*="event-listitem"]'))));
      if (!touchedMessage) return;
      clearTimeout(mutationDebounce);
      mutationDebounce = setTimeout(() => {
        chrome.runtime.sendMessage({ type: 'LINKEDIN_THREAD_MUTATED' }).catch(() => {});
      }, 800);
    });
    messageObserver.observe(document.body, { childList: true, subtree: true });
  }
})();
