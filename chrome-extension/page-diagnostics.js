// Page-diagnostics recorder, injected into the page's own JS realm (MAIN world) at document_start. It has
// to live there: Chrome dispatches a page script's uncaught error / unhandled rejection only to listeners in
// the realm that threw it, and console.error is a per-realm object, so content.js (ISOLATED world) never
// sees either. Keeps two small ring buffers (JS errors, CSP violations) and hands them to content.js over a
// synchronous DOM CustomEvent round trip — DOM events cross worlds, only string details survive the crossing.
(() => {
  const MAX_ENTRIES = 10;
  const MAX_MESSAGE_CHARS = 2000;
  const MAX_STACK_CHARS = 4000;
  const MAX_ARG_CHARS = 500;
  const REQUEST_EVENT = 'jobsearcher:page-diagnostics-request';
  const RESPONSE_EVENT = 'jobsearcher:page-diagnostics-response';
  const CLEAR_REQUEST = 'clear';
  const CSP_LOG_PREFIX = '[Extension CSP Alert]';
  const ERROR_KINDS = Object.freeze({
    ERROR: 'error',
    UNHANDLED_REJECTION: 'unhandledrejection'
  });

  const errors = [];
  const cspViolations = [];

  const clip = (value, max) => {
    const s = value == null ? '' : String(value);
    return s.length > max ? `${s.slice(0, max)}…` : s;
  };

  const describeArg = (arg) => {
    if (arg instanceof Error) return `${arg.name}: ${arg.message}`;
    if (typeof arg === 'string') return arg;
    try { return clip(JSON.stringify(arg), MAX_ARG_CHARS); } catch (e) { return clip(String(arg), MAX_ARG_CHARS); }
  };

  /** Appends to a ring buffer, folding an exact repeat of the newest entry into its count (React re-render loops). */
  function push(buffer, entry) {
    const last = buffer[buffer.length - 1];
    if (last && last.kind === entry.kind && last.message === entry.message && last.source === entry.source) {
      last.count++;
      last.at = entry.at;
      return;
    }
    buffer.push({ ...entry, count: 1 });
    if (buffer.length > MAX_ENTRIES) buffer.shift();
  }

  function recordError(kind, message, stack, source) {
    push(errors, {
      kind,
      message: clip(message, MAX_MESSAGE_CHARS),
      stack: stack ? clip(stack, MAX_STACK_CHARS) : null,
      source: source || null,
      at: new Date().toISOString()
    });
  }

  window.addEventListener('error', (e) => {
    // Resource load failures (<img>/<script> 404) also bubble here as plain Events with a target element.
    if (!(e instanceof ErrorEvent)) {
      const target = e.target;
      recordError(ERROR_KINDS.ERROR, `failed to load <${target?.tagName?.toLowerCase()}>`, null,
        target?.src || target?.href || null);
      return;
    }
    const source = e.filename ? `${e.filename}:${e.lineno}:${e.colno}` : null;
    recordError(ERROR_KINDS.ERROR, e.message || describeArg(e.error), e.error?.stack, source);
  }, true);

  window.addEventListener('unhandledrejection', (e) => {
    recordError(ERROR_KINDS.UNHANDLED_REJECTION, describeArg(e.reason), e.reason?.stack, null);
  });

  // console.error is deliberately NOT wrapped: Chrome attributes a console.error to the top stack frame, so a
  // wrapper living in this extension script made every page-owned console.error (e.g. LinkedIn's
  // "TypeError: network error") show up on chrome://extensions as an error of this extension.

  document.addEventListener('securitypolicyviolation', (e) => {
    console.warn(CSP_LOG_PREFIX, e.blockedURI, e.violatedDirective);
    push(cspViolations, {
      kind: e.disposition,
      message: `${e.effectiveDirective || e.violatedDirective} blocked ${e.blockedURI || '(inline)'}`,
      blockedURI: e.blockedURI || null,
      violatedDirective: e.violatedDirective,
      source: e.sourceFile ? `${e.sourceFile}:${e.lineNumber}:${e.columnNumber}` : null,
      sample: e.sample || null,
      at: new Date().toISOString()
    });
  }, true);

  document.addEventListener(REQUEST_EVENT, (e) => {
    const snapshot = JSON.stringify({ errors, cspViolations });
    if (e.detail === CLEAR_REQUEST) {
      errors.length = 0;
      cspViolations.length = 0;
    }
    document.dispatchEvent(new CustomEvent(RESPONSE_EVENT, { detail: snapshot }));
  });
})();
