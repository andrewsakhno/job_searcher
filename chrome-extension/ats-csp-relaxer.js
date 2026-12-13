// Loaded into background.js via importScripts. Greenhouse loads reCAPTCHA Enterprise from www.recaptcha.net
// while its own connect-src omits that host, so reCAPTCHA's /clr call is refused by the page's CSP. Strips the
// CSP response header on known ATS hosts, only in tabs this extension drives itself. A declarativeNetRequest
// session rule is used rather than CDP Page.setBypassCSP/Fetch.enable: those last only while the debugger stays
// attached (with Chrome's "started debugging" bar), whereas a session rule also survives service worker eviction.
(() => {
  const CSP_RELAXED_ATS_DOMAINS = Object.freeze(['greenhouse.io', 'ashbyhq.com']);
  const CSP_HEADER = 'content-security-policy';
  const DOCUMENT_RESOURCE_TYPES = Object.freeze(['main_frame', 'sub_frame']);
  const RULE_PRIORITY = 1;
  const BLANK_URL = 'about:blank';
  const NAVIGATION_COMMIT_POLL_MS = 50;
  const NAVIGATION_COMMIT_TIMEOUT_MS = 5000;

  const delay = (ms) => new Promise((r) => setTimeout(r, ms));

  function createAtsCspRelaxer() {
    /** Best-effort: a failed rule must never stop the navigation itself. The tab id doubles as the rule id. */
    async function relaxForTab(tabId) {
      await chrome.declarativeNetRequest.updateSessionRules({
        removeRuleIds: [tabId],
        addRules: [{
          id: tabId,
          priority: RULE_PRIORITY,
          action: { type: 'modifyHeaders', responseHeaders: [{ header: CSP_HEADER, operation: 'remove' }] },
          condition: {
            requestDomains: [...CSP_RELAXED_ATS_DOMAINS],
            resourceTypes: [...DOCUMENT_RESOURCE_TYPES],
            tabIds: [tabId]
          }
        }]
      }).catch((e) => console.warn('[atsCspRelaxer] could not add rule:', e));
    }

    /**
     * chrome.tabs.create({url}) would start loading before a tab-scoped rule can exist, so the tab opens blank
     * first. Returns once the real navigation has committed, so a caller's status:'complete' wait can't be
     * satisfied by the blank page instead.
     */
    async function openTab({ url, ...createProperties }) {
      const { id } = await chrome.tabs.create({ ...createProperties, url: BLANK_URL });
      await relaxForTab(id);
      await chrome.tabs.update(id, { url });
      const deadline = Date.now() + NAVIGATION_COMMIT_TIMEOUT_MS;
      let tab = await chrome.tabs.get(id);
      while (tab.url === BLANK_URL && Date.now() < deadline) {
        await delay(NAVIGATION_COMMIT_POLL_MS);
        tab = await chrome.tabs.get(id);
      }
      return tab;
    }

    function restoreForTab(tabId) {
      return chrome.declarativeNetRequest.updateSessionRules({ removeRuleIds: [tabId] }).catch(() => {});
    }

    return { relaxForTab, openTab, restoreForTab };
  }

  self.createAtsCspRelaxer = createAtsCspRelaxer;
})();
