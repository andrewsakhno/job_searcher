package com.jobsearcher.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Component
public class VacanciesSortConfig {

    private static final Logger log = LoggerFactory.getLogger(VacanciesSortConfig.class);

    private static final int DEFAULT_FRESH_AGE_DAYS = 2;
    private static final List<SortBlock> DEFAULT_BLOCKS = List.of(
            new SortBlock("marked",          List.of("marked")),
            new SortBlock("fresh-preferred", List.of("active", "fresh", "preferred")),
            new SortBlock("fresh",           List.of("active", "fresh")),
            new SortBlock("old-preferred",   List.of("active", "preferred")),
            new SortBlock("old-active",      List.of("active")),
            new SortBlock("done",            List.of())
    );

    private int freshAgeDays = DEFAULT_FRESH_AGE_DAYS;
    private List<SortBlock> blocks = new ArrayList<>(DEFAULT_BLOCKS);

    public VacanciesSortConfig() {
    }

    @SuppressWarnings("unchecked")
    public VacanciesSortConfig(@Value("classpath:vacancies-sort.yml") Resource resource) {
        try {
            if (!resource.exists()) {
                log.warn("vacancies-sort.yml not found, using default sort blocks");
                return;
            }
            Yaml yaml = new Yaml();
            Map<String, Object> root = yaml.load(resource.getInputStream());
            if (root == null || !root.containsKey("sort")) return;

            Map<String, Object> sort = (Map<String, Object>) root.get("sort");
            if (sort.containsKey("fresh-age-days")) {
                freshAgeDays = (Integer) sort.get("fresh-age-days");
            }
            if (sort.containsKey("blocks")) {
                List<Map<String, Object>> rawBlocks = (List<Map<String, Object>>) sort.get("blocks");
                blocks = new ArrayList<>();
                for (Map<String, Object> rb : rawBlocks) {
                    String name = (String) rb.get("name");
                    List<String> require = (List<String>) rb.getOrDefault("require", List.of());
                    blocks.add(new SortBlock(name, require));
                }
            }
            log.info("Loaded vacancies-sort.yml: freshAgeDays={}, blocks={}", freshAgeDays, blocks.size());
        } catch (Exception e) {
            log.error("Error loading vacancies-sort.yml, using defaults", e);
        }
    }

    public int getFreshAgeDays() {
        return freshAgeDays;
    }

    public List<SortBlock> getBlocks() {
        return blocks;
    }

    public static class SortBlock {
        private final String name;
        private final List<String> require;

        public SortBlock(String name, List<String> require) {
            this.name = name;
            this.require = require;
        }

        public String getName() {
            return name;
        }

        public List<String> getRequire() {
            return require;
        }

        @Override
        public String toString() {
            return name + require;
        }
    }
}
