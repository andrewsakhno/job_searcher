package com.jobsearcher.web;

import com.jobsearcher.manager.ExtensionFieldSelectorManager;
import com.jobsearcher.manager.ExtensionSiteManager;
import com.jobsearcher.manager.MarkupManager;
import com.jobsearcher.model.ExtensionFieldSelector;
import com.jobsearcher.model.ExtensionSite;
import com.jobsearcher.model.Markup;
import com.jobsearcher.service.ExtensionDataService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Backs the Chrome extension side panel ({@code chrome-extension/}): read-only vacancy data for the
 * panel to display, plus a small site/xpath selector store the panel writes to while the candidate
 * manually maps page fields to data blocks. Deliberately dumb — no fill logic lives here, see
 * {@link com.jobsearcher.model.ExtensionFieldSelector}.
 */
@RestController
public class ExtensionApiController {

    private static final String MARKUP_DATA_KEY_PREFIX = "markup.";

    private final ExtensionDataService extensionDataService;
    private final ExtensionFieldSelectorManager selectorManager;
    private final ExtensionSiteManager siteManager;
    private final MarkupManager markupManager;

    public ExtensionApiController(ExtensionDataService extensionDataService,
                                   ExtensionFieldSelectorManager selectorManager,
                                   ExtensionSiteManager siteManager,
                                   MarkupManager markupManager) {
        this.extensionDataService = extensionDataService;
        this.selectorManager = selectorManager;
        this.siteManager = siteManager;
        this.markupManager = markupManager;
    }

    public record MarkupFieldView(String xpath, String label, String value) {}

    /**
     * Fields on this domain mapped to a candidate Markup, resolved to their current text — backs the
     * side panel's auto-shown "Page markups" list (independent of any jobId): open a page you've
     * already mapped Markup fields on and the panel offers to fill them straight away.
     */
    @GetMapping("/api/extension/markup-fields")
    public ResponseEntity<List<MarkupFieldView>> markupFields(@RequestParam String domain) {
        Map<Long, Markup> markupsById = markupManager.findAllByDomain(domain).stream()
                .collect(Collectors.toMap(Markup::getId, m -> m));
        List<MarkupFieldView> fields = selectorManager.findByDomain(domain).stream()
                .filter(s -> s.getDataKey() != null && s.getDataKey().startsWith(MARKUP_DATA_KEY_PREFIX))
                .flatMap(s -> {
                    Long markupId;
                    try {
                        markupId = Long.valueOf(s.getDataKey().substring(MARKUP_DATA_KEY_PREFIX.length()));
                    } catch (NumberFormatException e) {
                        return Stream.empty();
                    }
                    Markup markup = markupsById.get(markupId);
                    if (markup == null) {
                        return Stream.empty();
                    }
                    return Stream.of(new MarkupFieldView(s.getXpath(), s.getLabel(), markupManager.resolveMarkup(markup)));
                })
                .toList();
        return ResponseEntity.ok(fields);
    }

    /** All learned sites — first table of the Profile page's "Fields mapping" tab. */
    @GetMapping("/api/extension/sites")
    public ResponseEntity<List<ExtensionSite>> sites() {
        return ResponseEntity.ok(siteManager.findAll());
    }

    @GetMapping("/api/extension/vacancy-data")
    public ResponseEntity<Map<String, Object>> vacancyData(@RequestParam String jobId) {
        List<ExtensionDataService.DataBlock> blocks = extensionDataService.buildBlocks(jobId);
        return ResponseEntity.ok(Map.of("jobId", jobId, "blocks", blocks));
    }

    @GetMapping("/api/extension/selectors")
    public ResponseEntity<List<ExtensionFieldSelector>> selectors(@RequestParam String domain) {
        return ResponseEntity.ok(selectorManager.findByDomain(domain));
    }

    @PostMapping("/api/extension/selectors")
    public ResponseEntity<ExtensionFieldSelector> saveSelector(@RequestBody Map<String, String> body) {
        String domain = body.get("domain");
        String xpath = body.get("xpath");
        String dataKey = body.get("dataKey");
        if (domain == null || domain.isBlank() || xpath == null || xpath.isBlank()
                || dataKey == null || dataKey.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        ExtensionFieldSelector saved = selectorManager.upsert(domain, xpath, dataKey,
                body.get("label"), body.get("elementHint"));
        return ResponseEntity.ok(saved);
    }

    @DeleteMapping("/api/extension/selectors/{id}")
    public ResponseEntity<Void> deleteSelector(@PathVariable Long id) {
        selectorManager.delete(id);
        return ResponseEntity.status(HttpStatus.NO_CONTENT).build();
    }

    /** Renames a mapping's label from the Profile page's "Fields mapping" table (xpath/dataKey stay put). */
    @PatchMapping("/api/extension/selectors/{id}")
    public ResponseEntity<ExtensionFieldSelector> renameSelector(@PathVariable Long id, @RequestBody Map<String, String> body) {
        String label = body.get("label");
        if (label == null || label.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(selectorManager.updateLabel(id, label));
    }
}
