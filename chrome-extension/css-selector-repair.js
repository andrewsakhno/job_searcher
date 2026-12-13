// Content-script helper, loaded before content.js (manifest.json) into the same isolated world; also
// require()-able from node tests. ATS forms generate ids that start with a digit (Recruitify: id="6checkbox0"),
// for which the natural "#6checkbox0" is not a valid CSS selector - querySelector throws a SyntaxError.
(() => {
  // "#" followed by an identifier that CSS forbids unescaped: a leading digit, or a hyphen then a digit.
  const INVALID_ID_TOKEN = /#(-?\d[\w\u00a0-\uffff-]*)/g;
  const PLAIN_CSS_IDENTIFIER = /^-?[A-Za-z_\u00a0-\uffff][\w\u00a0-\uffff-]*$/;

  const escapeAttributeValue = (value) => String(value).replace(/\\/g, '\\\\').replace(/"/g, '\\"');

  /** Selector matching exactly this id, valid for any id value (unlike `#${id}`). */
  function idSelector(id) {
    return PLAIN_CSS_IDENTIFIER.test(id) ? `#${id}` : `[id="${escapeAttributeValue(id)}"]`;
  }

  /** Rewrites every "#<digit-leading id>" token as [id="..."]; other selectors come back unchanged. */
  function repairCssSelector(selector) {
    return String(selector).replace(INVALID_ID_TOKEN, (_, id) => `[id="${escapeAttributeValue(id)}"]`);
  }

  /**
   * querySelector that retries a selector the engine rejected with its digit-leading ids repaired. The
   * repair only runs after a SyntaxError, so valid selectors (e.g. [href="#1"]) are never rewritten.
   */
  function querySelectorLenient(root, selector) {
    try {
      return root.querySelector(selector);
    } catch (e) {
      const repaired = repairCssSelector(selector);
      if (repaired === selector) throw e;
      return root.querySelector(repaired);
    }
  }

  const api = Object.freeze({ idSelector, repairCssSelector, querySelectorLenient });
  globalThis.JobSearcherSelectors = api;
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
})();
