package com.jobsearcher.web;

import com.jobsearcher.manager.ExtensionFieldSelectorManager;
import com.jobsearcher.manager.ExtensionSiteManager;
import com.jobsearcher.manager.MarkupManager;
import com.jobsearcher.model.ExtensionFieldSelector;
import com.jobsearcher.model.ExtensionSite;
import com.jobsearcher.model.Markup;
import com.jobsearcher.service.ExtensionDataService;
import com.jobsearcher.service.MarkupMacroService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * CRUD for candidate-authored {@link Markup} snippets (Profile page's "Fields mapping" tab) — the
 * free-text counterpart to {@link ExtensionDataService}'s fixed vacancy/CV blocks, for mapping page
 * fields the built-in blocks don't cover (e.g. a "phone / LinkedIn / Facebook" contact field). Markups
 * are only ever created via the Chrome extension's pick flow (name + xpath come from the page being
 * mapped); the Profile table is read-only on name/xpath and only lets the candidate edit {@code text}
 * and {@code macro} (see {@link MarkupMacroService}).
 */
@RestController
@RequestMapping("/api/markup")
public class MarkupApiController {

    private static final String DATA_KEY_PREFIX = "markup.";

    private final MarkupManager markupManager;
    private final ExtensionFieldSelectorManager selectorManager;
    private final ExtensionSiteManager siteManager;
    private final MarkupMacroService macroService;

    public MarkupApiController(MarkupManager markupManager,
                                ExtensionFieldSelectorManager selectorManager,
                                ExtensionSiteManager siteManager,
                                MarkupMacroService macroService) {
        this.markupManager = markupManager;
        this.selectorManager = selectorManager;
        this.siteManager = siteManager;
        this.macroService = macroService;
    }

    public record MarkupView(Long id, String name, String text, String macro, String site, String xpath) {}

    @GetMapping
    public List<MarkupView> list() {
        Map<Long, String> domainBySiteId = new HashMap<>();
        for (ExtensionSite site : siteManager.findAll()) {
            domainBySiteId.put(site.getId(), site.getDomain());
        }
        Map<String, String> siteByDataKey = new HashMap<>();
        Map<String, String> xpathByDataKey = new HashMap<>();
        for (ExtensionFieldSelector selector : selectorManager.findByDataKeyPrefix(DATA_KEY_PREFIX)) {
            String domain = domainBySiteId.get(selector.getSiteId());
            if (domain != null) {
                siteByDataKey.merge(selector.getDataKey(), domain, (a, b) -> a.equals(b) ? a : a + "; " + b);
            }
            xpathByDataKey.merge(selector.getDataKey(), selector.getXpath(), (a, b) -> a + "; " + b);
        }
        return markupManager.findAll().stream()
                .map(m -> new MarkupView(m.getId(), m.getName(), m.getText(), m.getMacro(),
                        siteByDataKey.get(DATA_KEY_PREFIX + m.getId()), xpathByDataKey.get(DATA_KEY_PREFIX + m.getId())))
                .toList();
    }

    /** Macro names available to assign to a Markup (Profile page's Fields mapping "Macro" dropdown) — see {@link MarkupMacroService}. */
    @GetMapping("/macros")
    public List<String> macros() {
        return macroService.listMacroNames();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Markup create(@RequestBody Map<String, String> body) {
        String name = body.get("name");
        String text = body.get("text");
        if (name == null || name.isBlank() || text == null || text.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "name and text are required");
        }
        return markupManager.create(name.trim(), text);
    }

    /** Only {@code text}/{@code macro} are accepted — name/xpath are fixed at creation time by the extension's pick flow. */
    @PutMapping("/{id}")
    public Markup update(@PathVariable Long id, @RequestBody Map<String, String> body) {
        String text = body.get("text");
        if (text == null || text.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "text is required");
        }
        return markupManager.update(id, text, body.get("macro"));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        markupManager.delete(id);
    }
}
