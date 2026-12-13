package com.jobsearcher.mcp;

import com.jobsearcher.service.ExtensionDebugCommandService;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

import static com.jobsearcher.mcp.McpToolSpecs.json;
import static com.jobsearcher.mcp.McpToolSpecs.spec;
import static com.jobsearcher.mcp.McpToolSpecs.str;

/**
 * Site-agnostic browser control tools ({@code browser_*}): read, click, type, select, check, hover, scroll,
 * press keys, upload, batch-fill forms, list/switch tabs, dismiss cookie banners, wait, evaluate JS and screenshot on the pinned working tab (the tab active on the first call — of a window with the side panel open, else the last-focused one — until it is closed or replaced via browser_navigate),
 * on any site, plus list the browser's recent downloads. Every tool is relayed
 * through {@link ExtensionDebugCommandService} as a {@code BROWSER_*} command; {@code browser-bridge.js} (polled by the
 * extension's service worker, so the side panel may be closed) answers tab-level commands itself and forwards page-level ones to the top frame's {@code content.js}.
 */
@Component
public class UniversalBrowserMcpTools {

    /** Wire names of the commands the extension's poll loop dispatches; must match {@code browser-bridge.js}'s BROWSER_COMMANDS. */
    enum BrowserCommand {
        GET_TAB_INFO("BROWSER_GET_TAB_INFO"),
        NAVIGATE("BROWSER_NAVIGATE"),
        READ_PAGE("BROWSER_READ_PAGE"),
        CLICK("BROWSER_CLICK"),
        TYPE("BROWSER_TYPE"),
        SELECT("BROWSER_SELECT"),
        UPLOAD_FILE("BROWSER_UPLOAD_FILE"),
        WAIT("BROWSER_WAIT"),
        SCROLL("BROWSER_SCROLL"),
        PRESS_KEY("BROWSER_PRESS_KEY"),
        HOVER("BROWSER_HOVER"),
        GET_ATTRIBUTE("BROWSER_GET_ATTRIBUTE"),
        CHECK("BROWSER_CHECK"),
        EVALUATE("BROWSER_EVALUATE"),
        SCREENSHOT("BROWSER_SCREENSHOT"),
        GET_DOWNLOADS("BROWSER_GET_DOWNLOADS"),
        DISMISS_COOKIE_BANNER("BROWSER_DISMISS_COOKIE_BANNER"),
        FILL_FORM("BROWSER_FILL_FORM"),
        GET_CONSOLE_ERRORS("BROWSER_GET_CONSOLE_ERRORS"),
        LIST_TABS("BROWSER_LIST_TABS"),
        SWITCH_TAB("BROWSER_SWITCH_TAB");

        final String wireName;

        BrowserCommand(String wireName) {
            this.wireName = wireName;
        }
    }

    enum ReadMode { text, interactive, tables, full }

    enum ScrollDirection { up, down, top, bottom }

    enum ImageFormat {
        png("image/png"), jpeg("image/jpeg");

        final String mimeType;

        ImageFormat(String mimeType) {
            this.mimeType = mimeType;
        }
    }

    /** browser_fill_form field kinds; must match {@code content.js}'s BROWSER_FORM_FIELD_TYPES. */
    enum FormFieldType { text, checkbox, select }

    /** chrome.downloads.DownloadItem.state values. */
    enum DownloadState { in_progress, interrupted, complete }

    private static final long DEFAULT_TIMEOUT_SECONDS = 30;
    private static final long NAVIGATE_TIMEOUT_SECONDS = 45;
    private static final int DEFAULT_MAX_LENGTH = 30_000;
    private static final int DEFAULT_WAIT_TIMEOUT_MS = 10_000;
    private static final int MAX_WAIT_TIMEOUT_MS = 120_000;
    /** Slack on top of a wait's own timeout so the extension's 1s poll + relay never makes a successful wait look like a bridge timeout. */
    private static final long WAIT_GRACE_SECONDS = 10;
    private static final long MAX_UPLOAD_BYTES = 25L * 1024 * 1024;
    private static final String DEFAULT_FILE_SELECTOR = "input[type=\"file\"]";
    private static final String FALLBACK_MIME = "application/octet-stream";
    private static final String DEFAULT_UPLOAD_MIME = "application/pdf";
    private static final String DEFAULT_UPLOAD_FILENAME = "Andrei Sakhno - CV.pdf";
    private static final String DISMISS_COOKIE_BANNER_FIRST = "dismissCookieBannerFirst";
    private static final int MAX_FORM_FIELDS = 100;
    private static final String TAB_ID = "tabId";
    private static final String INCLUDE_HIDDEN_FIELDS = "includeHiddenFields";
    private static final Map<String, Object> TAB_ID_PROPERTY = Map.of("type", "integer", "description",
            "Run on this exact tab (id from browser_list_tabs or a previous result's tabId) instead of the working tab. "
                    + "Never changes focus or the working tab, and fails if the tab is closed. Omit to use the working tab");
    private static final String TYPE_SLOWLY = "typeSlowly";
    private static final String CLICK_OPTION_TEXT = "clickOptionText";
    private static final String WAIT_FOR_NAVIGATION_MS = "waitForNavigationMs";
    private static final int MAX_WAIT_FOR_NAVIGATION_MS = 15_000;
    /** Extra per-field budget when a field is typed per character and then waits (up to 5s) for its dropdown option. */
    private static final long AUTOCOMPLETE_EXTRA_SECONDS = 10;
    private static final Map<String, Object> TYPE_SLOWLY_PROPERTY = Map.of("type", "boolean", "default", false,
            "description", "Type per character with keydown/keypress/input/keyup and keep the field focused (no blur), "
                    + "so an autocomplete/typeahead opens its dropdown and keeps it open");
    private static final Map<String, Object> CLICK_OPTION_TEXT_PROPERTY = Map.of("type", "string",
            "description", "Autocomplete fields (Angular/Material, Google Places): after typing (per character), wait for a "
                    + "visible dropdown option with this text (exact, else contains) and click it, e.g. 'Krak\u00f3w, Poland'. "
                    + "Fails listing the visible options when none matches");
    /** Per-field budget for browser_fill_form: covers content.js's 5s element lookup when a field is slow to appear. */
    private static final long FILL_FORM_SECONDS_PER_FIELD = 6;
    private static final String EXTENSION_DISCONNECTED_MESSAGE = "The Job Searcher extension has not polled the backend "
            + "recently. Is Chrome running with the extension enabled (reload it in chrome://extensions if it was updated)?";
    private static final String ERROR_KEY = "error";
    private static final int MAX_SCROLL_TIMES = 10;
    private static final int DEFAULT_SCROLL_PAUSE_MS = 1_000;
    private static final int MAX_SCROLL_PAUSE_MS = 5_000;
    private static final long SCROLL_GRACE_SECONDS = 10;
    private static final int DEFAULT_EVAL_TIMEOUT_MS = 20_000;
    private static final int MAX_EVAL_TIMEOUT_MS = 110_000;
    private static final long EVAL_GRACE_SECONDS = 10;
    private static final int DEFAULT_JPEG_QUALITY = 80;
    private static final int DEFAULT_DOWNLOADS_LIMIT = 5;
    private static final int MAX_DOWNLOADS_LIMIT = 100;
    private static final String DATA_URL_KEY = "dataUrl";
    private static final String DATA_URL_BASE64_MARKER = ";base64,";
    /** Ring-buffer size of {@code page-diagnostics.js}'s MAX_ENTRIES; only quoted in tool descriptions. */
    private static final int PAGE_DIAGNOSTICS_BUFFER_SIZE = 10;

    private static final Map<String, Object> STRING = Map.of("type", "string");
    private static final Map<String, Object> DISMISS_COOKIE_BANNER_PROPERTY = Map.of("type", "boolean", "default", true,
            "description", "First accept/close a cookie-consent banner (OneTrust, CookieBot, ...) that would intercept the action");
    private static final Map<String, Object> TARGETING = Map.of(
            "targetId", Map.of("type", "string", "description", "Element id from browser_read_page (mode interactive/full)"),
            "selector", Map.of("type", "string", "description", "CSS selector or XPath (starting with / or ( )"));

    private final ExtensionDebugCommandService commandService;
    private final HostPathResolver hostPathResolver;

    public UniversalBrowserMcpTools(ExtensionDebugCommandService commandService, HostPathResolver hostPathResolver) {
        this.commandService = commandService;
        this.hostPathResolver = hostPathResolver;
    }

    public List<McpServerFeatures.SyncToolSpecification> all() {
        return List.of(getActiveTabTool(), listTabsTool(), switchTabTool(), navigateTool(), readPageTool(), clickTool(), typeTool(),
                selectOptionTool(), uploadFileTool(), waitForTool(), scrollTool(), pressKeyTool(), hoverTool(),
                getAttributeTool(), checkTool(), evaluateTool(), screenshotTool(), getDownloadsTool(),
                dismissCookieBannerTool(), fillFormTool(), getConsoleErrorsTool());
    }

    private McpServerFeatures.SyncToolSpecification getConsoleErrorsTool() {
        return pageSpec("browser_get_console_errors",
                "Returns the active page's last " + PAGE_DIAGNOSTICS_BUFFER_SIZE + " JavaScript errors (uncaught errors, "
                        + "unhandled promise rejections, console.error calls, failed resource loads — each with message, "
                        + "stack, source, count, at) and last " + PAGE_DIAGNOSTICS_BUFFER_SIZE + " CSP violations "
                        + "(blockedURI, violatedDirective, source). Use it when a page shows a generic 'something went "
                        + "wrong' screen or an action silently does nothing. clear=true empties the buffers after "
                        + "reading, so the next call shows only new events. recorderActive=false means the tab was "
                        + "opened before the extension loaded — reload the page.",
                Map.of("clear", Map.of("type", "boolean", "default", false)),
                List.of(),
                args -> sendPage(args, BrowserCommand.GET_CONSOLE_ERRORS, Map.of("clear", Boolean.TRUE.equals(args.get("clear"))), DEFAULT_TIMEOUT_SECONDS));
    }

    private McpServerFeatures.SyncToolSpecification getActiveTabTool() {
        return spec("browser_get_active_tab",
                "Returns the working tab as activeTab {id, url, title, windowId} and all tabs {id, url, title, active}. "
                        + "The working tab is the tab that was active on the first browser_* call; every browser_* tool keeps "
                        + "targeting it even if the user switches tabs. If the user closes it, browser_* tools return an error "
                        + "until browser_navigate opens a new working tab. "
                        + "Requires Chrome running with the Job Searcher extension enabled (side panel may be closed).",
                Map.of(), List.of(),
                args -> send(BrowserCommand.GET_TAB_INFO, Map.of(), DEFAULT_TIMEOUT_SECONDS));
    }

    private McpServerFeatures.SyncToolSpecification listTabsTool() {
        return spec("browser_list_tabs",
                "Lists every open tab as {id, url, title, windowId, active, status, working} plus workingTabId. "
                        + "Unlike browser_get_active_tab it also works while the working tab is closed. Pass an id to "
                        + "browser_switch_tab to continue in a tab that is already open (e.g. a form waiting on a captcha).",
                Map.of(), List.of(),
                args -> send(BrowserCommand.LIST_TABS, Map.of(), DEFAULT_TIMEOUT_SECONDS));
    }

    private McpServerFeatures.SyncToolSpecification switchTabTool() {
        return spec("browser_switch_tab",
                "Activates an already-open tab (and focuses its window) WITHOUT reloading it and makes it the working "
                        + "tab for all following browser_* calls. Use it instead of browser_navigate to return to a tab "
                        + "whose state must survive: a filled form, a captcha the user just solved. tabId comes from "
                        + "browser_list_tabs.",
                Map.of(TAB_ID, Map.of("type", "integer", "description", "Tab id from browser_list_tabs")),
                List.of(TAB_ID),
                args -> {
                    if (!(args.get(TAB_ID) instanceof Number tabId)) throw new IllegalArgumentException(TAB_ID + " must be an integer");
                    return send(BrowserCommand.SWITCH_TAB, Map.of(TAB_ID, tabId.intValue()), DEFAULT_TIMEOUT_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification navigateTool() {
        return spec("browser_navigate",
                "Opens an http(s) URL in the working tab (or a new tab with newTab=true, which then becomes the working tab) "
                        + "and waits for it to load. If the working tab was closed, always opens a new tab and continues there.",
                Map.of("url", STRING, "newTab", Map.of("type", "boolean", "default", false)),
                List.of("url"),
                args -> {
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("url", require(args, "url"));
                    payload.put("newTab", Boolean.TRUE.equals(args.get("newTab")));
                    return send(BrowserCommand.NAVIGATE, payload, NAVIGATE_TIMEOUT_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification readPageTool() {
        return pageSpec("browser_read_page",
                "Reads the active page. mode: 'text' (innerText), 'interactive' (clickable/editable elements, each "
                        + "with id = the targetId for the other browser_* tools, valid until the next read; plus domId, "
                        + "name, visible, and for form controls label, placeholder, required, disabled and the current "
                        + "value / checked / filesCount / select options, enough to map a form without browser_evaluate. "
                        + "selector (a unique #id or XPath to pass straight to the other tools, e.g. to tell apart repeated "
                        + "'Save & Continue' buttons). Invisible form controls are listed only when relevant on the active "
                        + "step (file inputs, styled-away checkboxes/radios with a visible label); controls of inactive "
                        + "wizard steps and honeypots are left out unless " + INCLUDE_HIDDEN_FIELDS + "=true), 'tables' "
                        + "(every <table> as {headers, rows}), 'full' (all three). Optional selector (CSS/XPath) limits "
                        + "the read to one subtree; maxLength caps the text (default 30000). Always reports "
                        + "hasBlockingOverlay (+ blockingOverlay details) when a cookie banner or modal covers the page, "
                        + "and lastErrors / cspViolations when the page has logged any (see browser_get_console_errors).",
                Map.of("mode", Map.of("type", "string", "enum", names(ReadMode.values()),
                                "default", ReadMode.text.name()),
                        "selector", STRING,
                        "maxLength", Map.of("type", "integer", "default", DEFAULT_MAX_LENGTH),
                        INCLUDE_HIDDEN_FIELDS, Map.of("type", "boolean", "default", false, "description",
                                "Also list every invisible form control, including those of inactive wizard steps and honeypots")),
                List.of(),
                args -> {
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("mode", ReadMode.valueOf(orDefault(str(args, "mode"), ReadMode.text.name())).name());
                    putIfPresent(payload, "selector", str(args, "selector"));
                    payload.put("maxLength", args.get("maxLength") instanceof Number n ? n.intValue() : DEFAULT_MAX_LENGTH);
                    if (Boolean.TRUE.equals(args.get(INCLUDE_HIDDEN_FIELDS))) payload.put(INCLUDE_HIDDEN_FIELDS, true);
                    return sendPage(args, BrowserCommand.READ_PAGE, payload, DEFAULT_TIMEOUT_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification clickTool() {
        Map<String, Object> properties = new HashMap<>(TARGETING);
        properties.put("text", Map.of("type", "string", "description", "Visible text of a button/link, e.g. 'Dalej'"));
        properties.put(DISMISS_COOKIE_BANNER_FIRST, DISMISS_COOKIE_BANNER_PROPERTY);
        properties.put(WAIT_FOR_NAVIGATION_MS, Map.of("type", "integer", "description", "Watch the URL for this long after the "
                + "click (max " + MAX_WAIT_FOR_NAVIGATION_MS + "); default 1500 for submit buttons, 0 otherwise. 0 disables"));
        return pageSpec("browser_click",
                "Clicks one element on the active page, found by targetId, selector, or visible text (first match wins, in that order). "
                        + "After a click on a submit control (or with " + WAIT_FOR_NAVIGATION_MS + ") the result also reports "
                        + "urlChanged (+ url); when the URL did not change it carries validationErrors (visible error "
                        + "messages), invalidFields (:invalid / aria-invalid / ng-invalid controls with label and "
                        + "validationMessage) and unsolvedCaptcha, so a silently rejected submit needs no extra read. When text alone "
                        + "matched several visible controls, the result carries ambiguous=true, matchCount and the "
                        + "selectors of the matches: re-click with one of them.",
                properties, List.of(),
                args -> {
                    Map<String, Object> payload = targeting(args);
                    putIfPresent(payload, "text", str(args, "text"));
                    if (payload.isEmpty()) throw new IllegalArgumentException("targetId, selector or text is required");
                    payload.put(DISMISS_COOKIE_BANNER_FIRST, !Boolean.FALSE.equals(args.get(DISMISS_COOKIE_BANNER_FIRST)));
                    if (args.get(WAIT_FOR_NAVIGATION_MS) instanceof Number n) {
                        payload.put(WAIT_FOR_NAVIGATION_MS, Math.max(0, Math.min(MAX_WAIT_FOR_NAVIGATION_MS, n.intValue())));
                    }
                    return sendPage(args, BrowserCommand.CLICK, payload, DEFAULT_TIMEOUT_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification typeTool() {
        Map<String, Object> properties = new HashMap<>(TARGETING);
        properties.put("value", STRING);
        properties.put("clearFirst", Map.of("type", "boolean", "default", true));
        properties.put(DISMISS_COOKIE_BANNER_FIRST, DISMISS_COOKIE_BANNER_PROPERTY);
        properties.put(TYPE_SLOWLY, TYPE_SLOWLY_PROPERTY);
        properties.put(CLICK_OPTION_TEXT, CLICK_OPTION_TEXT_PROPERTY);
        return pageSpec("browser_type",
                "Types text into an input/textarea/contenteditable, firing focus/keydown/input/keyup/change/blur events "
                        + "so React, Angular and Vue forms register the value. Target by targetId or selector. For an "
                        + "autocomplete pass " + CLICK_OPTION_TEXT + " (types per character, then clicks that dropdown "
                        + "option) or " + TYPE_SLOWLY + " (types per character and leaves the dropdown open).",
                properties, List.of("value"),
                args -> {
                    Map<String, Object> payload = targeting(args);
                    if (payload.isEmpty()) throw new IllegalArgumentException("targetId or selector is required");
                    payload.put("value", args.get("value") == null ? "" : String.valueOf(args.get("value")));
                    payload.put("clearFirst", !Boolean.FALSE.equals(args.get("clearFirst")));
                    payload.put(DISMISS_COOKIE_BANNER_FIRST, !Boolean.FALSE.equals(args.get(DISMISS_COOKIE_BANNER_FIRST)));
                    putAutocompleteOptions(payload, args);
                    return sendPage(args, BrowserCommand.TYPE, payload, DEFAULT_TIMEOUT_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification selectOptionTool() {
        Map<String, Object> properties = new HashMap<>(TARGETING);
        properties.put("value", STRING);
        properties.put("label", STRING);
        return pageSpec("browser_select_option",
                "Selects an option in a native <select>, a TomSelect (give the hidden <select> or its *-ts-control input; "
                        + "types the value, clicks the matching option or the 'Add ...' create row) or a custom dropdown (PrimeNG, Material, ARIA listbox/combobox): "
                        + "opens it and clicks the option whose value or visible label matches. Target by targetId or selector.",
                properties, List.of(),
                args -> {
                    Map<String, Object> payload = requireTarget(args);
                    String value = str(args, "value");
                    String label = str(args, "label");
                    if (value == null && label == null) throw new IllegalArgumentException("value or label is required");
                    putIfPresent(payload, "value", value);
                    putIfPresent(payload, "label", label);
                    return sendPage(args, BrowserCommand.SELECT, payload, DEFAULT_TIMEOUT_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification uploadFileTool() {
        return pageSpec("browser_upload_file",
                "Attaches a file to a file input / dropzone on the active page's top frame (default selector "
                        + "input[type=\"file\"], hidden inputs, dropzones and shadow DOM included), so selector can be "
                        + "omitted when the page has one upload field. The result reports which input was used "
                        + "(input.id/name/accept/visible/filesAttached), selectorMatched and candidates; when ambiguous "
                        + "is true (e.g. resume + cover letter) the first input was used, so check it and pass selector "
                        + "if it is the wrong one. The file is attached natively via the DevTools protocol "
                        + "(DOM.setFileInputFiles, or a trusted drag-and-drop when selector names a dropzone without an "
                        + "input), so it works on forms that reject scripted DataTransfer; the result's via/method/source "
                        + "say how. Pass either filePath (absolute path on the BROWSER's machine, e.g. E:\\CV\\cv.pdf — "
                        + "it need not be visible to the Docker backend; fileName renames it browser-side, never pass "
                        + "Base64 for a local file) or fileContentBase64 (+ fileName, mime). Max 25 MB. consumedByPage=true "
                        + "means the site took the file and reset its input (success). On failure the error lists each "
                        + "attempted source with its exact reason (CDP error, 0 bytes read, no change event).",
                Map.of("filePath", STRING,
                        "fileContentBase64", Map.of("type", "string", "description", "File bytes as Base64; takes precedence over filePath"),
                        "fileName", Map.of("type", "string", "description", "Name the site sees, e.g. \"Andrei Sakhno CV - <Position>.pdf\"; overrides the on-disk name for filePath"),
                        "mime", Map.of("type", "string", "default", DEFAULT_UPLOAD_MIME),
                        "selector", STRING),
                List.of(),
                args -> {
                    Map<String, Object> payload = str(args, "fileContentBase64") != null
                            ? inlineUploadPayload(args)
                            : diskUploadPayload(require(args, "filePath"), args);
                    payload.put("selector", orDefault(str(args, "selector"), DEFAULT_FILE_SELECTOR));
                    return sendPage(args, BrowserCommand.UPLOAD_FILE, payload, DEFAULT_TIMEOUT_SECONDS);
                });
    }

    private static Map<String, Object> inlineUploadPayload(Map<String, Object> args) {
        String base64 = require(args, "fileContentBase64").replaceAll("\\s", "");
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("fileContentBase64 is not valid Base64: " + e.getMessage());
        }
        if (bytes.length > MAX_UPLOAD_BYTES) throw new IllegalArgumentException("File too large: " + bytes.length + " bytes");
        Map<String, Object> payload = new HashMap<>();
        payload.put("base64", base64);
        payload.put("filename", orDefault(str(args, "fileName"), DEFAULT_UPLOAD_FILENAME));
        payload.put("mime", orDefault(str(args, "mime"), DEFAULT_UPLOAD_MIME));
        return payload;
    }

    /**
     * The raw path always goes along as hostPath: the extension attaches it natively through CDP from the
     * browser's own disk, so a Windows path the Docker backend can't see still works. Bytes are added only
     * when the backend can read the file too, as the extension's fallback (or for a renamed upload).
     */
    private Map<String, Object> diskUploadPayload(String rawPath, Map<String, Object> args) throws Exception {
        Map<String, Object> payload = new HashMap<>();
        payload.put("hostPath", rawPath);
        String customName = str(args, "fileName");
        Optional<Path> resolved = hostPathResolver.resolve(rawPath);
        if (resolved.isEmpty()) {
            putIfPresent(payload, "filename", customName);
            return payload;
        }
        Path path = resolved.get();
        long size = Files.size(path);
        if (size > MAX_UPLOAD_BYTES) throw new IllegalArgumentException("File too large: " + size + " bytes");
        String mime = Files.probeContentType(path);
        payload.put("base64", Base64.getEncoder().encodeToString(Files.readAllBytes(path)));
        payload.put("filename", customName != null && !customName.isBlank() ? customName : path.getFileName().toString());
        payload.put("mime", mime == null ? FALLBACK_MIME : mime);
        return payload;
    }

    private McpServerFeatures.SyncToolSpecification dismissCookieBannerTool() {
        return pageSpec("browser_dismiss_cookie_banner",
                "Accepts/closes a cookie-consent banner on the active page (OneTrust, CookieBot, Didomi, Axeptio, "
                        + "CookieScript, Termly, Klaro, Usercentrics, or a consent container with an 'Accept all'-style "
                        + "button in EN/PL/RU/DE). Returns {dismissed, bannerType}.",
                Map.of(), List.of(),
                args -> sendPage(args, BrowserCommand.DISMISS_COOKIE_BANNER, Map.of(), DEFAULT_TIMEOUT_SECONDS));
    }

    private McpServerFeatures.SyncToolSpecification fillFormTool() {
        Map<String, Object> field = Map.of("type", "object",
                "properties", Map.of(
                        "targetId", TARGETING.get("targetId"),
                        "selector", TARGETING.get("selector"),
                        "type", Map.of("type", "string", "enum", names(FormFieldType.values()), "default", FormFieldType.text.name()),
                        "value", Map.of("description", "Text for text, true/false for checkbox, option value or label for select"),
                        TYPE_SLOWLY, TYPE_SLOWLY_PROPERTY,
                        CLICK_OPTION_TEXT, CLICK_OPTION_TEXT_PROPERTY));
        return pageSpec("browser_fill_form",
                "Fills many form fields in one pass on the active page (one round trip instead of one per field): "
                        + "each field is focused, set (React/Angular-safe), then blurred/changed, in order. A failing "
                        + "field doesn't stop the rest. Dismisses a cookie banner first. Returns {success, filledCount, errors}. "
                        + "Prefer this over sequential browser_type calls when filling 2+ fields. A text field that is an "
                        + "autocomplete takes " + CLICK_OPTION_TEXT + " (or " + TYPE_SLOWLY + "), see browser_type.",
                Map.of("fields", Map.of("type", "array", "items", field, "maxItems", MAX_FORM_FIELDS)),
                List.of("fields"),
                args -> {
                    if (!(args.get("fields") instanceof List<?> rawFields) || rawFields.isEmpty()) {
                        throw new IllegalArgumentException("fields must be a non-empty array");
                    }
                    if (rawFields.size() > MAX_FORM_FIELDS) throw new IllegalArgumentException("At most " + MAX_FORM_FIELDS + " fields");
                    List<Map<String, Object>> fields = new ArrayList<>();
                    for (Object raw : rawFields) {
                        if (!(raw instanceof Map<?, ?> rawField)) throw new IllegalArgumentException("each field must be an object");
                        fields.add(formField(rawField));
                    }
                    long slowFields = fields.stream()
                            .filter(f -> f.containsKey(TYPE_SLOWLY) || f.containsKey(CLICK_OPTION_TEXT)).count();
                    return sendPage(args, BrowserCommand.FILL_FORM, Map.of("fields", fields),
                            Math.max(DEFAULT_TIMEOUT_SECONDS, fields.size() * FILL_FORM_SECONDS_PER_FIELD)
                                    + slowFields * AUTOCOMPLETE_EXTRA_SECONDS);
                });
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> formField(Map<?, ?> rawField) {
        Map<String, Object> args = (Map<String, Object>) rawField;
        Map<String, Object> field = requireTarget(args);
        field.put("type", FormFieldType.valueOf(orDefault(str(args, "type"), FormFieldType.text.name())).name());
        Object value = args.get("value");
        field.put("value", value instanceof Boolean ? value : value == null ? "" : String.valueOf(value));
        putAutocompleteOptions(field, args);
        return field;
    }

    /** Copies the per-character typing options only when set, so plain fields keep the one-shot fast path. */
    private static void putAutocompleteOptions(Map<String, Object> payload, Map<String, Object> args) {
        if (Boolean.TRUE.equals(args.get(TYPE_SLOWLY))) payload.put(TYPE_SLOWLY, true);
        putIfPresent(payload, CLICK_OPTION_TEXT, str(args, CLICK_OPTION_TEXT));
    }


    private McpServerFeatures.SyncToolSpecification waitForTool() {
        return pageSpec("browser_wait_for",
                "Waits until an element (selector, CSS/XPath) appears and/or the URL contains urlContains — for SPA "
                        + "transitions. timeoutMs default 10000, max 120000.",
                Map.of("selector", STRING, "urlContains", STRING,
                        "timeoutMs", Map.of("type", "integer", "default", DEFAULT_WAIT_TIMEOUT_MS)),
                List.of(),
                args -> {
                    Map<String, Object> payload = new HashMap<>();
                    putIfPresent(payload, "selector", str(args, "selector"));
                    putIfPresent(payload, "urlContains", str(args, "urlContains"));
                    if (payload.isEmpty()) throw new IllegalArgumentException("selector or urlContains is required");
                    int timeoutMs = Math.min(MAX_WAIT_TIMEOUT_MS,
                            args.get("timeoutMs") instanceof Number n ? n.intValue() : DEFAULT_WAIT_TIMEOUT_MS);
                    payload.put("timeoutMs", timeoutMs);
                    return sendPage(args, BrowserCommand.WAIT, payload, timeoutMs / 1000 + WAIT_GRACE_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification scrollTool() {
        Map<String, Object> properties = new HashMap<>(TARGETING);
        properties.put("direction", Map.of("type", "string", "enum", names(ScrollDirection.values())));
        properties.put("pixels", Map.of("type", "integer", "description", "Step size for up/down (default: 80% of the viewport/container)"));
        properties.put("times", Map.of("type", "integer", "default", 1, "description", "Repeat count, max 10 (lazy-loaded feeds)"));
        properties.put("pauseMs", Map.of("type", "integer", "default", DEFAULT_SCROLL_PAUSE_MS, "description", "Pause between repeats, max 5000"));
        return pageSpec("browser_scroll",
                "Scrolls the page. With only targetId/selector: scrolls that element into view. With direction: scrolls "
                        + "the window, or the given element itself when it is a scrollable container. Returns the scroll "
                        + "position and whether the bottom was reached.",
                properties, List.of(),
                args -> {
                    Map<String, Object> payload = targeting(args);
                    String direction = str(args, "direction");
                    if (direction != null) payload.put("direction", ScrollDirection.valueOf(direction).name());
                    if (payload.isEmpty()) throw new IllegalArgumentException("direction, targetId or selector is required");
                    if (args.get("pixels") instanceof Number n) payload.put("pixels", n.intValue());
                    int times = Math.max(1, Math.min(MAX_SCROLL_TIMES, args.get("times") instanceof Number n ? n.intValue() : 1));
                    int pauseMs = Math.max(0, Math.min(MAX_SCROLL_PAUSE_MS,
                            args.get("pauseMs") instanceof Number n ? n.intValue() : DEFAULT_SCROLL_PAUSE_MS));
                    payload.put("times", times);
                    payload.put("pauseMs", pauseMs);
                    return sendPage(args, BrowserCommand.SCROLL, payload, (long) times * pauseMs / 1000 + SCROLL_GRACE_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification pressKeyTool() {
        Map<String, Object> properties = new HashMap<>(TARGETING);
        properties.put("key", Map.of("type", "string", "description", "KeyboardEvent.key, e.g. Enter, Escape, Tab, ArrowDown, a"));
        return pageSpec("browser_press_key",
                "Presses a key on the focused element (or on targetId/selector, focused first). Synthetic events: "
                        + "Enter additionally submits the enclosing form and Tab moves focus, since browsers don't do that "
                        + "for script-dispatched keys.",
                properties, List.of("key"),
                args -> {
                    Map<String, Object> payload = targeting(args);
                    payload.put("key", require(args, "key"));
                    return sendPage(args, BrowserCommand.PRESS_KEY, payload, DEFAULT_TIMEOUT_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification hoverTool() {
        return pageSpec("browser_hover",
                "Moves the (synthetic) mouse over an element — opens hover menus/tooltips. Target by targetId or selector.",
                new HashMap<>(TARGETING), List.of(),
                args -> sendPage(args, BrowserCommand.HOVER, requireTarget(args), DEFAULT_TIMEOUT_SECONDS));
    }

    private McpServerFeatures.SyncToolSpecification getAttributeTool() {
        Map<String, Object> properties = new HashMap<>(TARGETING);
        properties.put("name", Map.of("type", "string", "description", "Attribute/property, e.g. href, value, checked, data-id. Omit for a summary of all."));
        return pageSpec("browser_get_attribute",
                "Reads one attribute/property of an element (attribute and live DOM property both returned), or, "
                        + "without name, all its attributes plus value/checked/disabled/text.",
                properties, List.of(),
                args -> {
                    Map<String, Object> payload = requireTarget(args);
                    putIfPresent(payload, "name", str(args, "name"));
                    return sendPage(args, BrowserCommand.GET_ATTRIBUTE, payload, DEFAULT_TIMEOUT_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification checkTool() {
        Map<String, Object> properties = new HashMap<>(TARGETING);
        properties.put("checked", Map.of("type", "boolean", "default", true));
        return pageSpec("browser_check",
                "Sets a checkbox, radio, switch or role=checkbox element to checked (or unchecked with checked=false); "
                        + "clicks only when the state differs. Returns the resulting state.",
                properties, List.of(),
                args -> {
                    Map<String, Object> payload = requireTarget(args);
                    payload.put("checked", !Boolean.FALSE.equals(args.get("checked")));
                    return sendPage(args, BrowserCommand.CHECK, payload, DEFAULT_TIMEOUT_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification evaluateTool() {
        return pageSpec("browser_evaluate",
                "Runs JavaScript in the active tab's top frame and returns {result} as JSON (or an error). The script "
                        + "is evaluated like a DevTools console line (value of the last expression); if it contains a "
                        + "top-level 'return' it is wrapped in an async function body instead, so 'await' works there. "
                        + "Promises are awaited. Runs in the page's own JS realm (MAIN world) — framework internals "
                        + "(window.ng, React fiber props), hidden APIs. DOM nodes, functions and circular refs are "
                        + "serialized as descriptive placeholders. On pages whose CSP lacks 'unsafe-eval' it is retried via the "
                        + "DevTools protocol (result then carries via=debugger); 'await' and 'return' work there too.",
                Map.of("script", STRING,
                        "timeoutMs", Map.of("type", "integer", "default", DEFAULT_EVAL_TIMEOUT_MS,
                                "description", "Max wait for an async result, max " + MAX_EVAL_TIMEOUT_MS)),
                List.of("script"),
                args -> {
                    int timeoutMs = Math.max(1, Math.min(MAX_EVAL_TIMEOUT_MS,
                            args.get("timeoutMs") instanceof Number n ? n.intValue() : DEFAULT_EVAL_TIMEOUT_MS));
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("script", require(args, "script"));
                    payload.put("timeoutMs", timeoutMs);
                    return sendPage(args, BrowserCommand.EVALUATE, payload, timeoutMs / 1000 + EVAL_GRACE_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification screenshotTool() {
        return pageSpec("browser_take_screenshot",
                "Captures the visible area of the active tab (chrome.tabs.captureVisibleTab) and returns it as an image.",
                Map.of("format", Map.of("type", "string", "enum", names(ImageFormat.values()), "default", ImageFormat.png.name()),
                        "quality", Map.of("type", "integer", "default", DEFAULT_JPEG_QUALITY, "description", "JPEG quality 0-100")),
                List.of(),
                args -> {
                    ImageFormat format = ImageFormat.valueOf(orDefault(str(args, "format"), ImageFormat.png.name()));
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("format", format.name());
                    payload.put("quality", args.get("quality") instanceof Number n ? n.intValue() : DEFAULT_JPEG_QUALITY);
                    Map<String, Object> result = sendPage(args, BrowserCommand.SCREENSHOT, payload, DEFAULT_TIMEOUT_SECONDS);
                    String dataUrl = String.valueOf(result.get(DATA_URL_KEY));
                    int marker = dataUrl.indexOf(DATA_URL_BASE64_MARKER);
                    if (marker < 0) throw new IllegalStateException("Extension returned no image data");
                    Map<String, Object> meta = new HashMap<>(result);
                    meta.remove(DATA_URL_KEY);
                    return McpSchema.CallToolResult.builder()
                            .addContent(new McpSchema.ImageContent(null,
                                    dataUrl.substring(marker + DATA_URL_BASE64_MARKER.length()), format.mimeType))
                            .addTextContent(json(meta))
                            .build();
                });
    }

    private McpServerFeatures.SyncToolSpecification getDownloadsTool() {
        return spec("browser_get_downloads",
                "Lists the browser's most recent downloads (newest first) as {id, filename (absolute path), fileSize, "
                        + "mime, state, endTime}, so a just-downloaded file's exact path is known without scanning the "
                        + "Downloads folder. query matches the filename/URL; state filters (e.g. complete).",
                Map.of("limit", Map.of("type", "integer", "default", DEFAULT_DOWNLOADS_LIMIT, "description", "Max " + MAX_DOWNLOADS_LIMIT),
                        "query", STRING,
                        "state", Map.of("type", "string", "enum", names(DownloadState.values()))),
                List.of(),
                args -> {
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("limit", Math.max(1, Math.min(MAX_DOWNLOADS_LIMIT,
                            args.get("limit") instanceof Number n ? n.intValue() : DEFAULT_DOWNLOADS_LIMIT)));
                    putIfPresent(payload, "query", str(args, "query"));
                    String state = str(args, "state");
                    if (state != null) payload.put("state", DownloadState.valueOf(state).name());
                    return send(BrowserCommand.GET_DOWNLOADS, payload, DEFAULT_TIMEOUT_SECONDS);
                });
    }

    /** Page-level tool: the schema gains the optional tabId, which {@link #sendPage} forwards. */
    private static McpServerFeatures.SyncToolSpecification pageSpec(String name, String description,
                                                                    Map<String, Object> properties, List<String> required,
                                                                    McpToolSpecs.ToolBody body) {
        Map<String, Object> withTabId = new HashMap<>(properties);
        withTabId.put(TAB_ID, TAB_ID_PROPERTY);
        return spec(name, description, withTabId, required, body);
    }

    private Map<String, Object> sendPage(Map<String, Object> args, BrowserCommand command, Map<String, Object> payload,
                                         long timeoutSeconds) throws Exception {
        Map<String, Object> withTabId = new HashMap<>(payload);
        if (args.get(TAB_ID) instanceof Number tabId) withTabId.put(TAB_ID, tabId.intValue());
        return send(command, withTabId, timeoutSeconds);
    }

    private Map<String, Object> send(BrowserCommand command, Map<String, Object> payload, long timeoutSeconds) throws Exception {
        if (!commandService.isExtensionConnected()) throw new IllegalStateException(EXTENSION_DISCONNECTED_MESSAGE);
        Map<String, Object> result;
        try {
            result = commandService.enqueueAndWait(command.wireName, payload, timeoutSeconds).get();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof TimeoutException) {
                throw new IllegalStateException("No response from the extension within " + timeoutSeconds
                        + "s. Is Chrome running with the Job Searcher extension enabled?");
            }
            throw e;
        }
        if (result != null && result.get(ERROR_KEY) != null) {
            throw new IllegalStateException(String.valueOf(result.get(ERROR_KEY)));
        }
        return result == null ? Map.of() : result;
    }

    private static Map<String, Object> targeting(Map<String, Object> args) {
        Map<String, Object> payload = new HashMap<>();
        putIfPresent(payload, "targetId", str(args, "targetId"));
        putIfPresent(payload, "selector", str(args, "selector"));
        return payload;
    }

    private static Map<String, Object> requireTarget(Map<String, Object> args) {
        Map<String, Object> payload = targeting(args);
        if (payload.isEmpty()) throw new IllegalArgumentException("targetId or selector is required");
        return payload;
    }

    private static List<String> names(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).toList();
    }

    private static String require(Map<String, Object> args, String key) {
        String value = str(args, key);
        if (value == null) throw new IllegalArgumentException(key + " is required");
        return value;
    }

    private static String orDefault(String value, String fallback) {
        return value == null ? fallback : value;
    }

    private static void putIfPresent(Map<String, Object> payload, String key, String value) {
        if (value != null) payload.put(key, value);
    }
}
