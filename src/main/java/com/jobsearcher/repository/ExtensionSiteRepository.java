package com.jobsearcher.repository;

import com.jobsearcher.model.ExtensionSite;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ExtensionSiteRepository extends JpaRepository<ExtensionSite, Long> {

    Optional<ExtensionSite> findByDomain(String domain);
}
