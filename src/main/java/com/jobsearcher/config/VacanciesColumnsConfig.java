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
public class VacanciesColumnsConfig {

    private static final Logger log = LoggerFactory.getLogger(VacanciesColumnsConfig.class);
    private List<ColumnConfig> columns = new ArrayList<>();

    public VacanciesColumnsConfig(@Value("classpath:vacancies-columns.yml") Resource resource) {
        try {
            if (!resource.exists()) {
                log.warn("vacancies-columns.yml not found, all columns will be visible");
                return;
            }
            Yaml yaml = new Yaml();
            Map<String, Object> data = yaml.load(resource.getInputStream());
            if (data != null && data.containsKey("columns")) {
                List<Map<String, Object>> columnsList = (List<Map<String, Object>>) data.get("columns");
                if (columnsList != null) {
                    for (Map<String, Object> col : columnsList) {
                        String title = (String) col.get("title");
                        Boolean visible = (Boolean) col.getOrDefault("visible", true);
                        if (title != null) {
                            columns.add(new ColumnConfig(title, visible != null ? visible : true));
                        }
                    }
                }
            }
        } catch (Exception e) {
            log.error("Error loading vacancies-columns.yml", e);
        }
    }

    public List<ColumnConfig> getColumns() {
        return columns;
    }

    public boolean isColumnVisible(String columnTitle) {
        return columns.stream()
                .filter(c -> c.getTitle().equalsIgnoreCase(columnTitle))
                .findFirst()
                .map(ColumnConfig::isVisible)
                .orElse(true);
    }

    public static class ColumnConfig {
        private String title;
        private boolean visible;

        public ColumnConfig(String title, boolean visible) {
            this.title = title;
            this.visible = visible;
        }

        public String getTitle() {
            return title;
        }

        public void setTitle(String title) {
            this.title = title;
        }

        public boolean isVisible() {
            return visible;
        }

        public void setVisible(boolean visible) {
            this.visible = visible;
        }
    }
}
