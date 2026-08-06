package com.jobsearcher.repository;

import com.jobsearcher.model.ExtensionFieldSelector;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ExtensionFieldSelectorRepository extends JpaRepository<ExtensionFieldSelector, Long> {

    List<ExtensionFieldSelector> findBySiteId(Long siteId);

    Optional<ExtensionFieldSelector> findBySiteIdAndXpath(Long siteId, String xpath);

    List<ExtensionFieldSelector> findByDataKeyStartingWith(String dataKeyPrefix);
}
