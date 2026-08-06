package com.jobsearcher.manager;

import com.jobsearcher.model.ExtensionFieldSelector;
import com.jobsearcher.model.ExtensionSite;
import com.jobsearcher.repository.ExtensionFieldSelectorRepository;
import com.jobsearcher.repository.ExtensionSiteRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Component
public class ExtensionFieldSelectorManager {

    private final ExtensionFieldSelectorRepository repository;
    private final ExtensionSiteRepository siteRepository;
    private final ExtensionSiteManager siteManager;

    public ExtensionFieldSelectorManager(ExtensionFieldSelectorRepository repository,
                                          ExtensionSiteRepository siteRepository,
                                          ExtensionSiteManager siteManager) {
        this.repository = repository;
        this.siteRepository = siteRepository;
        this.siteManager = siteManager;
    }

    /** Upsert-by-(site,xpath): re-picking the same page element just repoints it at a different data key. */
    @Transactional
    public ExtensionFieldSelector upsert(String domain, String xpath, String dataKey, String label, String elementHint) {
        ExtensionSite site = siteManager.findOrCreate(domain);
        ExtensionFieldSelector selector = repository.findBySiteIdAndXpath(site.getId(), xpath)
                .map(existing -> {
                    existing.setDataKey(dataKey);
                    existing.setLabel(label);
                    existing.setElementHint(elementHint);
                    existing.setUpdatedAt(LocalDateTime.now());
                    return existing;
                })
                .orElseGet(() -> new ExtensionFieldSelector(site.getId(), xpath, dataKey, label, elementHint));
        return repository.save(selector);
    }

    /** Read-only: a domain with no selectors yet simply has no {@link ExtensionSite} row — never created just to look it up. */
    @Transactional(readOnly = true)
    public List<ExtensionFieldSelector> findByDomain(String domain) {
        return siteRepository.findByDomain(domain)
                .map(site -> repository.findBySiteId(site.getId()))
                .orElseGet(List::of);
    }

    /** All selectors whose dataKey starts with the given prefix — used by the Markup tab to look up each markup's mapped xpath(s). */
    @Transactional(readOnly = true)
    public List<ExtensionFieldSelector> findByDataKeyPrefix(String dataKeyPrefix) {
        return repository.findByDataKeyStartingWith(dataKeyPrefix);
    }

    @Transactional
    public void delete(Long id) {
        repository.deleteById(id);
    }

    /** Renames a mapping's display label from the Profile page's "Fields mapping" table — leaves xpath/dataKey untouched. */
    @Transactional
    public ExtensionFieldSelector updateLabel(Long id, String label) {
        ExtensionFieldSelector selector = repository.findById(id).orElseThrow();
        selector.setLabel(label);
        selector.setUpdatedAt(LocalDateTime.now());
        return repository.save(selector);
    }
}
