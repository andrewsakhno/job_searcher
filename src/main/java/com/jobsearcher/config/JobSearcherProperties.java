package com.jobsearcher.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;


@ConfigurationProperties(prefix = "job-searcher")
public class JobSearcherProperties {

    private Telegram telegram = new Telegram();
    private Search search = new Search();
    private Schedule schedule = new Schedule();
    private Scrapers scrapers = new Scrapers();
    private Translate translate = new Translate();

    public Telegram getTelegram() { return telegram; }
    public void setTelegram(Telegram telegram) { this.telegram = telegram; }

    public Search getSearch() { return search; }
    public void setSearch(Search search) { this.search = search; }

    public Schedule getSchedule() { return schedule; }
    public void setSchedule(Schedule schedule) { this.schedule = schedule; }

    public Scrapers getScrapers() { return scrapers; }
    public void setScrapers(Scrapers scrapers) { this.scrapers = scrapers; }

    public Translate getTranslate() { return translate; }
    public void setTranslate(Translate translate) { this.translate = translate; }

    public static class Telegram {
        private String token = "";
        private String chatId = "";

        public String getToken() { return token; }
        public void setToken(String token) { this.token = token; }

        public String getChatId() { return chatId; }
        public void setChatId(String chatId) { this.chatId = chatId; }
    }

    public static class Search {
        /** Filter: comma-separated words to search in job description. Example: "spring, hibernate, kafka" */
        private String filter = "";
        private List<String> locations = new ArrayList<>();
        private List<String> skills = new ArrayList<>();
        private boolean grabAll = true;

        public String getFilter() { return filter; }
        public void setFilter(String filter) { this.filter = filter; }

        public List<String> getLocations() { return locations; }
        public void setLocations(List<String> locations) { this.locations = locations; }

        public List<String> getSkills() { return skills; }
        public void setSkills(List<String> skills) { this.skills = skills; }

        public boolean isGrabAll() { return grabAll; }
        public void setGrabAll(boolean grabAll) { this.grabAll = grabAll; }
    }

    public static class Schedule {
        private boolean enabled = false;
        private long fixedDelay = 3_600_000L;
        private long autoCheckInterval = 1_800_000L;
        private long lastRunThreshold = 7_200_000L;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public long getFixedDelay() { return fixedDelay; }
        public void setFixedDelay(long fixedDelay) { this.fixedDelay = fixedDelay; }

        public long getAutoCheckInterval() { return autoCheckInterval; }
        public void setAutoCheckInterval(long autoCheckInterval) { this.autoCheckInterval = autoCheckInterval; }

        public long getLastRunThreshold() { return lastRunThreshold; }
        public void setLastRunThreshold(long lastRunThreshold) { this.lastRunThreshold = lastRunThreshold; }
    }

    public static class Scrapers {
        private ScraperConfig justjoinit = new ScraperConfig();
        private ScraperConfig linkedin = new ScraperConfig();
        private ScraperConfig nofluffjobs = new ScraperConfig();
        private ScraperConfig rocketjobs = new ScraperConfig();

        public ScraperConfig getJustjoinit() { return justjoinit; }
        public void setJustjoinit(ScraperConfig justjoinit) { this.justjoinit = justjoinit; }

        public ScraperConfig getLinkedin() { return linkedin; }
        public void setLinkedin(ScraperConfig linkedin) { this.linkedin = linkedin; }

        public ScraperConfig getNofluffjobs() { return nofluffjobs; }
        public void setNofluffjobs(ScraperConfig nofluffjobs) { this.nofluffjobs = nofluffjobs; }

        public ScraperConfig getRocketjobs() { return rocketjobs; }
        public void setRocketjobs(ScraperConfig rocketjobs) { this.rocketjobs = rocketjobs; }

        private ScraperConfig startupjobs = new ScraperConfig();

        public ScraperConfig getStartupjobs() { return startupjobs; }
        public void setStartupjobs(ScraperConfig startupjobs) { this.startupjobs = startupjobs; }

        private ScraperConfig itdsPolska = new ScraperConfig();

        public ScraperConfig getItdsPolska() { return itdsPolska; }
        public void setItdsPolska(ScraperConfig itdsPolska) { this.itdsPolska = itdsPolska; }

        private ScraperConfig inhire = new ScraperConfig();

        public ScraperConfig getInhire() { return inhire; }
        public void setInhire(ScraperConfig inhire) { this.inhire = inhire; }

        private ScraperConfig bulldogjob = new ScraperConfig();

        public ScraperConfig getBulldogjob() { return bulldogjob; }
        public void setBulldogjob(ScraperConfig bulldogjob) { this.bulldogjob = bulldogjob; }
    }

    public static class ScraperConfig {
        private boolean enabled = false;
        private List<String> urls = new ArrayList<>();

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public List<String> getUrls() { return urls; }
        public void setUrls(List<String> urls) { this.urls = urls; }
    }

    public static class Translate {
        private String apiKey = "";
        private String model = "gemini-2.5-flash";
        private Map<String, PromptConfig> prompts = new LinkedHashMap<>();

        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }

        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }

        public Map<String, PromptConfig> getPrompts() { return prompts; }
        public void setPrompts(Map<String, PromptConfig> prompts) { this.prompts = prompts; }
    }

    public static class PromptConfig {
        private String label = "";
        private String text = "";

        public String getLabel() { return label; }
        public void setLabel(String label) { this.label = label; }

        public String getText() { return text; }
        public void setText(String text) { this.text = text; }
    }
}
