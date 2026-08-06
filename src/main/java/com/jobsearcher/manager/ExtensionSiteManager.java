package com.jobsearcher.manager;

import com.jobsearcher.model.ExtensionSite;
import com.jobsearcher.repository.ExtensionSiteRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Component
public class ExtensionSiteManager {

    private final ExtensionSiteRepository repository;

    public ExtensionSiteManager(ExtensionSiteRepository repository) {
        this.repository = repository;
    }

    /** Looks up a site by domain, creating it on first use — the extension only ever knows a domain, never a synthetic id. */
    @Transactional
    public ExtensionSite findOrCreate(String domain) {
        return repository.findByDomain(domain)
                .orElseGet(() -> repository.save(new ExtensionSite(domain)));
    }

    /** Every learned site, for the Profile page's "Fields mapping" tab (first table). */
    @Transactional(readOnly = true)
    public List<ExtensionSite> findAll() {
        return repository.findAll();
    }
}
