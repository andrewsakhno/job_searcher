package com.jobsearcher.manager;

import com.jobsearcher.model.ExtensionFieldSelector;
import com.jobsearcher.model.Markup;
import com.jobsearcher.repository.MarkupRepository;
import com.jobsearcher.service.MarkupMacroService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

@Component
public class MarkupManager {

    private static final String DATA_KEY_PREFIX = "markup.";

    private final MarkupRepository repository;
    private final ExtensionFieldSelectorManager selectorManager;
    private final MarkupMacroService macroService;

    public MarkupManager(MarkupRepository repository, ExtensionFieldSelectorManager selectorManager,
                          MarkupMacroService macroService) {
        this.repository = repository;
        this.selectorManager = selectorManager;
        this.macroService = macroService;
    }

    @Transactional(readOnly = true)
    public List<Markup> findAll() {
        return repository.findAllByOrderByNameAsc();
    }

    /** Markups mapped to at least one field selector on the given domain (dataKey "markup.&lt;id&gt;"). */
    @Transactional(readOnly = true)
    public List<Markup> findAllByDomain(String domain) {
        List<Long> markupIds = selectorManager.findByDomain(domain).stream()
                .map(ExtensionFieldSelector::getDataKey)
                .filter(key -> key != null && key.startsWith(DATA_KEY_PREFIX))
                .map(this::parseMarkupId)
                .filter(Objects::nonNull)
                .toList();
        return repository.findAllById(markupIds);
    }

    private Long parseMarkupId(String dataKey) {
        try {
            return Long.valueOf(dataKey.substring(DATA_KEY_PREFIX.length()));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Transactional(readOnly = true)
    public Optional<Markup> findById(Long id) {
        return repository.findById(id);
    }

    @Transactional
    public Markup create(String name, String text) {
        return repository.save(new Markup(name, text));
    }

    /** Only {@code text}/{@code macro} are editable from the Profile page's Fields mapping table — {@code name} is set once when the markup is created via the extension's pick flow. {@code macro} blank/null clears it (plain text, no transform). */
    @Transactional
    public Markup update(Long id, String text, String macro) {
        Markup markup = repository.findById(id).orElseThrow();
        markup.setText(text);
        markup.setMacro(macro == null || macro.isBlank() ? null : macro);
        markup.setUpdatedAt(LocalDateTime.now());
        return repository.save(markup);
    }

    @Transactional
    public void delete(Long id) {
        repository.deleteById(id);
    }

    /** A single Markup's resolved text — the one place that decides what a Markup "is" as a value. Runs {@link #macroService} against {@link Markup#getText()} when a macro is set, falling back to the raw text on any macro failure. */
    public String resolveMarkup(Markup markup) {
        return macroService.apply(markup.getMacro(), markup.getText());
    }

    /** Multiple markups resolved and joined into one text block, in the given order. */
    public String resolveMarkup(Collection<Markup> markups) {
        return markups.stream()
                .map(this::resolveMarkup)
                .collect(Collectors.joining("\n"));
    }
}
