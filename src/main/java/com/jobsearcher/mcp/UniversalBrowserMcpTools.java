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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

import static com.jobsearcher.mcp.McpToolSpecs.json;
import static com.jobsearcher.mcp.McpToolSpecs.spec;
import static com.jobsearcher.mcp.McpToolSpecs.str;

/**
 * Site-agnostic browser control tools ({@code browser_*}): read, click, type, select, check, hover, scroll,
 * press keys, upload, batch-fill forms, dismiss cookie banners, wait, evaluate JS and screenshot on whatever tab the extension's side panel currently has active,
 * on any site, plus list the browser's recent downloads. Every tool is relayed
 * through {@link ExtensionDebugCommandService} as a {@code BROWSER_*} command; {@code sidepanel.js} answers
 * tab-level commands itself and forwards page-level ones to the top frame's {@code content.js}.
 */
@Component
public class UniversalBrowserMcpTools {

    /** Wire names of the commands the side panel's poll loop dispatches; must match {@code sidepanel.js}'s BROWSER_COMMANDS. */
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
        FILL_FORM("BROWSER_FILL_FORM");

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
    /** Slack on top of a wait's own timeout so the side panel's 1s poll + relay never makes a successful wait look like a bridge timeout. */
    private static final long WAIT_GRACE_SECONDS = 10;
    private static final long MAX_UPLOAD_BYTES = 25L * 1024 * 1024;
    private static final String DEFAULT_FILE_SELECTOR = "input[type=\"file\"]";
    private static final String FALLBACK_MIME = "application/octet-stream";
    private static final String DEFAULT_UPLOAD_MIME = "application/pdf";
    private static final String DEFAULT_UPLOAD_FILENAME = "upload.pdf";
    private static final String DISMISS_COOKIE_BANNER_FIRST = "dismissCookieBannerFirst";
    private static final int MAX_FORM_FIELDS = 100;
    /** Per-field budget for browser_fill_form: covers content.js's 5s element lookup when a field is slow to appear. */
    private static final long FILL_FORM_SECONDS_PER_FIELD = 6;
    private static final String EXTENSION_DISCONNECTED_MESSAGE = "Extension side panel is not active or Chrome window "
            + "is minimized/throttled. Please open the Job Searcher side panel in Chrome.";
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
        return List.of(getActiveTabTool(), navigateTool(), readPageTool(), clickTool(), typeTool(),
                selectOptionTool(), uploadFileTool(), waitForTool(), scrollTool(), pressKeyTool(), hoverTool(),
                getAttributeTool(), checkTool(), evaluateTool(), screenshotTool(), getDownloadsTool(),
                dismissCookieBannerTool(), fillFormTool());
    }

    private McpServerFeatures.SyncToolSpecification getActiveTabTool() {
        return spec("browser_get_active_tab",
                "Returns the browser's active tab {id, url, title, windowId} and all tabs {id, url, title, active}. "
                        + "Requires the Job Searcher extension's side panel to be open in Chrome.",
                Map.of(), List.of(),
                args -> send(BrowserCommand.GET_TAB_INFO, Map.of(), DEFAULT_TIMEOUT_SECONDS));
    }

    private McpServerFeatures.SyncToolSpecification navigateTool() {
        return spec("browser_navigate",
                "Opens an http(s) URL in the active tab (or a new tab with newTab=true) and waits for it to load.",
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
        return spec("browser_read_page",
                "Reads the active page. mode: 'text' (innerText), 'interactive' (clickable/editable elements, each "
                        + "with a targetId for browser_click/browser_type; ids are valid until the next read), 'tables' "
                        + "(every <table> as {headers, rows}), 'full' (all three). Optional selector (CSS/XPath) limits "
                        + "the read to one subtree; maxLength caps the text (default 30000). Always reports "
                        + "hasBlockingOverlay (+ blockingOverlay details) when a cookie banner or modal covers the page.",
                Map.of("mode", Map.of("type", "string", "enum", names(ReadMode.values()),
                                "default", ReadMode.text.name()),
                        "selector", STRING,
                        "maxLength", Map.of("type", "integer", "default", DEFAULT_MAX_LENGTH)),
                List.of(),
                args -> {
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("mode", ReadMode.valueOf(orDefault(str(args, "mode"), ReadMode.text.name())).name());
                    putIfPresent(payload, "selector", str(args, "selector"));
                    payload.put("maxLength", args.get("maxLength") instanceof Number n ? n.intValue() : DEFAULT_MAX_LENGTH);
                    return send(BrowserCommand.READ_PAGE, payload, DEFAULT_TIMEOUT_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification clickTool() {
        Map<String, Object> properties = new HashMap<>(TARGETING);
        properties.put("text", Map.of("type", "string", "description", "Visible text of a button/link, e.g. 'Dalej'"));
        properties.put(DISMISS_COOKIE_BANNER_FIRST, DISMISS_COOKIE_BANNER_PROPERTY);
        return spec("browser_click",
                "Clicks one element on the active page, found by targetId, selector, or visible text (first match wins, in that order).",
                properties, List.of(),
                args -> {
                    Map<String, Object> payload = targeting(args);
                    putIfPresent(payload, "text", str(args, "text"));
                    if (payload.isEmpty()) throw new IllegalArgumentException("targetId, selector or text is required");
                    payload.put(DISMISS_COOKIE_BANNER_FIRST, !Boolean.FALSE.equals(args.get(DISMISS_COOKIE_BANNER_FIRST)));
                    return send(BrowserCommand.CLICK, payload, DEFAULT_TIMEOUT_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification typeTool() {
        Map<String, Object> properties = new HashMap<>(TARGETING);
        properties.put("value", STRING);
        properties.put("clearFirst", Map.of("type", "boolean", "default", true));
        properties.put(DISMISS_COOKIE_BANNER_FIRST, DISMISS_COOKIE_BANNER_PROPERTY);
        return spec("browser_type",
                "Types text into an input/textarea/contenteditable, firing input/change/blur events so React, Angular "
                        + "and Vue forms register the value. Target by targetId or selector.",
                properties, List.of("value"),
                args -> {
                    Map<String, Object> payload = targeting(args);
                    if (payload.isEmpty()) throw new IllegalArgumentException("targetId or selector is required");
                    payload.put("value", args.get("value") == null ? "" : String.valueOf(args.get("value")));
                    payload.put("clearFirst", !Boolean.FALSE.equals(args.get("clearFirst")));
                    payload.put(DISMISS_COOKIE_BANNER_FIRST, !Boolean.FALSE.equals(args.get(DISMISS_COOKIE_BANNER_FIRST)));
                    return send(BrowserCommand.TYPE, payload, DEFAULT_TIMEOUT_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification selectOptionTool() {
        return spec("browser_select_option",
                "Selects an option in a native <select> or a custom dropdown (PrimeNG, Material, ARIA listbox/combobox): "
                        + "opens it and clicks the option whose value or visible label matches.",
                Map.of("selector", STRING, "value", STRING, "label", STRING),
                List.of("selector"),
                args -> {
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("selector", require(args, "selector"));
                    putIfPresent(payload, "value", str(args, "value"));
                    putIfPresent(payload, "label", str(args, "label"));
                    if (payload.size() == 1) throw new IllegalArgumentException("value or label is required");
                    return send(BrowserCommand.SELECT, payload, DEFAULT_TIMEOUT_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification uploadFileTool() {
        return spec("browser_upload_file",
                "Attaches a file to a file input / dropzone on the active page (default selector input[type=\"file\"], "
                        + "dropzones and shadow DOM included). Pass either fileContentBase64 (+ fileName, mime; use this "
                        + "when the file lives on another machine than the backend, e.g. a Windows host vs a Docker/WSL "
                        + "backend) or filePath (absolute; Windows paths are also tried under /mnt/<drive>/). Max 25 MB.",
                Map.of("filePath", STRING,
                        "fileContentBase64", Map.of("type", "string", "description", "File bytes as Base64; takes precedence over filePath"),
                        "fileName", Map.of("type", "string", "description", "e.g. Andrei_Sakhno_CV.pdf (with fileContentBase64)"),
                        "mime", Map.of("type", "string", "default", DEFAULT_UPLOAD_MIME),
                        "selector", STRING),
                List.of(),
                args -> {
                    Map<String, Object> payload = str(args, "fileContentBase64") != null
                            ? inlineUploadPayload(args)
                            : diskUploadPayload(require(args, "filePath"));
                    payload.put("selector", orDefault(str(args, "selector"), DEFAULT_FILE_SELECTOR));
                    return send(BrowserCommand.UPLOAD_FILE, payload, DEFAULT_TIMEOUT_SECONDS);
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

    private Map<String, Object> diskUploadPayload(String rawPath) throws Exception {
        Path path = hostPathResolver.resolve(rawPath).orElseThrow(() -> new IllegalArgumentException(
                "File not found: " + rawPath + " (tried " + hostPathResolver.candidates(rawPath)
                        + "). If the file is on another machine than the backend, pass fileContentBase64 instead."));
        long size = Files.size(path);
        if (size > MAX_UPLOAD_BYTES) throw new IllegalArgumentException("File too large: " + size + " bytes");
        String mime = Files.probeContentType(path);
        Map<String, Object> payload = new HashMap<>();
        payload.put("base64", Base64.getEncoder().encodeToString(Files.readAllBytes(path)));
        payload.put("filename", path.getFileName().toString());
        payload.put("mime", mime == null ? FALLBACK_MIME : mime);
        return payload;
    }

    private McpServerFeatures.SyncToolSpecification dismissCookieBannerTool() {
        return spec("browser_dismiss_cookie_banner",
                "Accepts/closes a cookie-consent banner on the active page (OneTrust, CookieBot, Didomi, Axeptio, "
                        + "CookieScript, Termly, Klaro, Usercentrics, or a consent container with an 'Accept all'-style "
                        + "button in EN/PL/RU/DE). Returns {dismissed, bannerType}.",
                Map.of(), List.of(),
                args -> send(BrowserCommand.DISMISS_COOKIE_BANNER, Map.of(), DEFAULT_TIMEOUT_SECONDS));
    }

    private McpServerFeatures.SyncToolSpecification fillFormTool() {
        Map<String, Object> field = Map.of("type", "object",
                "properties", Map.of(
                        "targetId", TARGETING.get("targetId"),
                        "selector", TARGETING.get("selector"),
                        "type", Map.of("type", "string", "enum", names(FormFieldType.values()), "default", FormFieldType.text.name()),
                        "value", Map.of("description", "Text for text, true/false for checkbox, option value or label for select")));
        return spec("browser_fill_form",
                "Fills many form fields in one pass on the active page (one round trip instead of one per field): "
                        + "each field is focused, set (React/Angular-safe), then blurred/changed, in order. A failing "
                        + "field doesn't stop the rest. Dismisses a cookie banner first. Returns {success, filledCount, errors}.",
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
                    return send(BrowserCommand.FILL_FORM, Map.of("fields", fields),
                            Math.max(DEFAULT_TIMEOUT_SECONDS, fields.size() * FILL_FORM_SECONDS_PER_FIELD));
                });
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> formField(Map<?, ?> rawField) {
        Map<String, Object> args = (Map<String, Object>) rawField;
        Map<String, Object> field = requireTarget(args);
        field.put("type", FormFieldType.valueOf(orDefault(str(args, "type"), FormFieldType.text.name())).name());
        Object value = args.get("value");
        field.put("value", value instanceof Boolean ? value : value == null ? "" : String.valueOf(value));
        return field;
    }


    private McpServerFeatures.SyncToolSpecification waitForTool() {
        return spec("browser_wait_for",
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
                    return send(BrowserCommand.WAIT, payload, timeoutMs / 1000 + WAIT_GRACE_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification scrollTool() {
        Map<String, Object> properties = new HashMap<>(TARGETING);
        properties.put("direction", Map.of("type", "string", "enum", names(ScrollDirection.values())));
        properties.put("pixels", Map.of("type", "integer", "description", "Step size for up/down (default: 80% of the viewport/container)"));
        properties.put("times", Map.of("type", "integer", "default", 1, "description", "Repeat count, max 10 (lazy-loaded feeds)"));
        properties.put("pauseMs", Map.of("type", "integer", "default", DEFAULT_SCROLL_PAUSE_MS, "description", "Pause between repeats, max 5000"));
        return spec("browser_scroll",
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
                    return send(BrowserCommand.SCROLL, payload, (long) times * pauseMs / 1000 + SCROLL_GRACE_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification pressKeyTool() {
        Map<String, Object> properties = new HashMap<>(TARGETING);
        properties.put("key", Map.of("type", "string", "description", "KeyboardEvent.key, e.g. Enter, Escape, Tab, ArrowDown, a"));
        return spec("browser_press_key",
                "Presses a key on the focused element (or on targetId/selector, focused first). Synthetic events: "
                        + "Enter additionally submits the enclosing form and Tab moves focus, since browsers don't do that "
                        + "for script-dispatched keys.",
                properties, List.of("key"),
                args -> {
                    Map<String, Object> payload = targeting(args);
                    payload.put("key", require(args, "key"));
                    return send(BrowserCommand.PRESS_KEY, payload, DEFAULT_TIMEOUT_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification hoverTool() {
        return spec("browser_hover",
                "Moves the (synthetic) mouse over an element — opens hover menus/tooltips. Target by targetId or selector.",
                new HashMap<>(TARGETING), List.of(),
                args -> send(BrowserCommand.HOVER, requireTarget(args), DEFAULT_TIMEOUT_SECONDS));
    }

    private McpServerFeatures.SyncToolSpecification getAttributeTool() {
        Map<String, Object> properties = new HashMap<>(TARGETING);
        properties.put("name", Map.of("type", "string", "description", "Attribute/property, e.g. href, value, checked, data-id. Omit for a summary of all."));
        return spec("browser_get_attribute",
                "Reads one attribute/property of an element (attribute and live DOM property both returned), or, "
                        + "without name, all its attributes plus value/checked/disabled/text.",
                properties, List.of(),
                args -> {
                    Map<String, Object> payload = requireTarget(args);
                    putIfPresent(payload, "name", str(args, "name"));
                    return send(BrowserCommand.GET_ATTRIBUTE, payload, DEFAULT_TIMEOUT_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification checkTool() {
        Map<String, Object> properties = new HashMap<>(TARGETING);
        properties.put("checked", Map.of("type", "boolean", "default", true));
        return spec("browser_check",
                "Sets a checkbox, radio, switch or role=checkbox element to checked (or unchecked with checked=false); "
                        + "clicks only when the state differs. Returns the resulting state.",
                properties, List.of(),
                args -> {
                    Map<String, Object> payload = requireTarget(args);
                    payload.put("checked", !Boolean.FALSE.equals(args.get("checked")));
                    return send(BrowserCommand.CHECK, payload, DEFAULT_TIMEOUT_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification evaluateTool() {
        return spec("browser_evaluate",
                "Runs JavaScript in the active tab's top frame and returns {result} as JSON (or an error). The script "
                        + "is evaluated like a DevTools console line (value of the last expression); if it contains a "
                        + "top-level 'return' it is wrapped in an async function body instead, so 'await' works there. "
                        + "Promises are awaited. Runs in the page's own JS realm (MAIN world) — framework internals "
                        + "(window.ng, React fiber props), hidden APIs. DOM nodes, functions and circular refs are "
                        + "serialized as descriptive placeholders. Pages whose CSP lacks 'unsafe-eval' reject it with an EvalError.",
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
                    return send(BrowserCommand.EVALUATE, payload, timeoutMs / 1000 + EVAL_GRACE_SECONDS);
                });
    }

    private McpServerFeatures.SyncToolSpecification screenshotTool() {
        return spec("browser_take_screenshot",
                "Captures the visible area of the active tab (chrome.tabs.captureVisibleTab) and returns it as an image.",
                Map.of("format", Map.of("type", "string", "enum", names(ImageFormat.values()), "default", ImageFormat.png.name()),
                        "quality", Map.of("type", "integer", "default", DEFAULT_JPEG_QUALITY, "description", "JPEG quality 0-100")),
                List.of(),
                args -> {
                    ImageFormat format = ImageFormat.valueOf(orDefault(str(args, "format"), ImageFormat.png.name()));
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("format", format.name());
                    payload.put("quality", args.get("quality") instanceof Number n ? n.intValue() : DEFAULT_JPEG_QUALITY);
                    Map<String, Object> result = send(BrowserCommand.SCREENSHOT, payload, DEFAULT_TIMEOUT_SECONDS);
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

    private Map<String, Object> send(BrowserCommand command, Map<String, Object> payload, long timeoutSeconds) throws Exception {
        if (!commandService.isExtensionConnected()) throw new IllegalStateException(EXTENSION_DISCONNECTED_MESSAGE);
        Map<String, Object> result;
        try {
            result = commandService.enqueueAndWait(command.wireName, payload, timeoutSeconds).get();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof TimeoutException) {
                throw new IllegalStateException("No response from the extension within " + timeoutSeconds
                        + "s. Is the side panel open in Chrome?");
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
