package com.jobsearcher.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;


@ConfigurationProperties(prefix = "job-searcher")
public class JobSearcherProperties {

    private Telegram telegram = new Telegram();
    private Schedule schedule = new Schedule();
    private Cleanup cleanup = new Cleanup();
    private Scrapers scrapers = new Scrapers();
    private Translate translate = new Translate();
    private Sync sync = new Sync();
    private LinkCheck linkCheck = new LinkCheck();
    private VectorMatchRescore vectorMatchRescore = new VectorMatchRescore();
    private VectorMatchBackfill vectorMatchBackfill = new VectorMatchBackfill();
    private DescriptionBackfill descriptionBackfill = new DescriptionBackfill();
    private IntegrityCheck integrityCheck = new IntegrityCheck();
    private VacancyMaintenance vacancyMaintenance = new VacancyMaintenance();
    private Map<String, List<String>> locationNormalization = new LinkedHashMap<>();

    public Telegram getTelegram() { return telegram; }
    public void setTelegram(Telegram telegram) { this.telegram = telegram; }

    public Schedule getSchedule() { return schedule; }
    public void setSchedule(Schedule schedule) { this.schedule = schedule; }

    public Cleanup getCleanup() { return cleanup; }
    public void setCleanup(Cleanup cleanup) { this.cleanup = cleanup; }

    public Scrapers getScrapers() { return scrapers; }
    public void setScrapers(Scrapers scrapers) { this.scrapers = scrapers; }

    public Translate getTranslate() { return translate; }
    public void setTranslate(Translate translate) { this.translate = translate; }

    public Sync getSync() { return sync; }
    public void setSync(Sync sync) { this.sync = sync; }

    public LinkCheck getLinkCheck() { return linkCheck; }
    public void setLinkCheck(LinkCheck linkCheck) { this.linkCheck = linkCheck; }

    public VectorMatchRescore getVectorMatchRescore() { return vectorMatchRescore; }
    public void setVectorMatchRescore(VectorMatchRescore vectorMatchRescore) { this.vectorMatchRescore = vectorMatchRescore; }

    public VectorMatchBackfill getVectorMatchBackfill() { return vectorMatchBackfill; }
    public void setVectorMatchBackfill(VectorMatchBackfill vectorMatchBackfill) { this.vectorMatchBackfill = vectorMatchBackfill; }

    public DescriptionBackfill getDescriptionBackfill() { return descriptionBackfill; }
    public void setDescriptionBackfill(DescriptionBackfill descriptionBackfill) { this.descriptionBackfill = descriptionBackfill; }

    public IntegrityCheck getIntegrityCheck() { return integrityCheck; }
    public void setIntegrityCheck(IntegrityCheck integrityCheck) { this.integrityCheck = integrityCheck; }

    public VacancyMaintenance getVacancyMaintenance() { return vacancyMaintenance; }
    public void setVacancyMaintenance(VacancyMaintenance vacancyMaintenance) { this.vacancyMaintenance = vacancyMaintenance; }

    public Map<String, List<String>> getLocationNormalization() { return locationNormalization; }
    public void setLocationNormalization(Map<String, List<String>> m) { this.locationNormalization = m; }

    public static class Telegram {
        private String token = "";
        private String chatId = "";

        public String getToken() { return token; }
        public void setToken(String token) { this.token = token; }

        public String getChatId() { return chatId; }
        public void setChatId(String chatId) { this.chatId = chatId; }
    }

    public static class Cleanup {
        private boolean enabled = true;
        private int retentionDays = 30;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public int getRetentionDays() { return retentionDays; }
        public void setRetentionDays(int retentionDays) { this.retentionDays = retentionDays; }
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

        private ScraperConfig remotive = new ScraperConfig();

        public ScraperConfig getRemotive() { return remotive; }
        public void setRemotive(ScraperConfig remotive) { this.remotive = remotive; }

        private ScraperConfig solidjobs = new ScraperConfig();

        public ScraperConfig getSolidjobs() { return solidjobs; }
        public void setSolidjobs(ScraperConfig solidjobs) { this.solidjobs = solidjobs; }

        private ScraperConfig ingamejob = new ScraperConfig();

        public ScraperConfig getIngamejob() { return ingamejob; }
        public void setIngamejob(ScraperConfig ingamejob) { this.ingamejob = ingamejob; }

        private ScraperConfig dou = new ScraperConfig();

        public ScraperConfig getDou() { return dou; }
        public void setDou(ScraperConfig dou) { this.dou = dou; }

        private ScraperConfig indeed = new ScraperConfig();

        public ScraperConfig getIndeed() { return indeed; }
        public void setIndeed(ScraperConfig indeed) { this.indeed = indeed; }

        private ScraperConfig jobboardspace = new ScraperConfig();

        public ScraperConfig getJobboardspace() { return jobboardspace; }
        public void setJobboardspace(ScraperConfig jobboardspace) { this.jobboardspace = jobboardspace; }

        private ScraperConfig freehire = new ScraperConfig();

        public ScraperConfig getFreehire() { return freehire; }
        public void setFreehire(ScraperConfig freehire) { this.freehire = freehire; }

        private ScraperConfig avito = new ScraperConfig();

        public ScraperConfig getAvito() { return avito; }
        public void setAvito(ScraperConfig avito) { this.avito = avito; }

        private ScraperConfig theProtocolIt = new ScraperConfig();

        public ScraperConfig getTheProtocolIt() { return theProtocolIt; }
        public void setTheProtocolIt(ScraperConfig theProtocolIt) { this.theProtocolIt = theProtocolIt; }

        private ScraperConfig remoteok = new ScraperConfig();

        public ScraperConfig getRemoteok() { return remoteok; }
        public void setRemoteok(ScraperConfig remoteok) { this.remoteok = remoteok; }

        private ScraperConfig weworkremotely = new ScraperConfig();

        public ScraperConfig getWeworkremotely() { return weworkremotely; }
        public void setWeworkremotely(ScraperConfig weworkremotely) { this.weworkremotely = weworkremotely; }

        private ScraperConfig himalayas = new ScraperConfig();

        public ScraperConfig getHimalayas() { return himalayas; }
        public void setHimalayas(ScraperConfig himalayas) { this.himalayas = himalayas; }

        private ScraperConfig pracuj = new ScraperConfig();

        public ScraperConfig getPracuj() { return pracuj; }
        public void setPracuj(ScraperConfig pracuj) { this.pracuj = pracuj; }

        private ScraperConfig olx = new ScraperConfig();

        public ScraperConfig getOlx() { return olx; }
        public void setOlx(ScraperConfig olx) { this.olx = olx; }

        private ScraperConfig dynamitejobs = new ScraperConfig();

        public ScraperConfig getDynamitejobs() { return dynamitejobs; }
        public void setDynamitejobs(ScraperConfig dynamitejobs) { this.dynamitejobs = dynamitejobs; }

        private ScraperConfig flexa = new ScraperConfig();

        public ScraperConfig getFlexa() { return flexa; }
        public void setFlexa(ScraperConfig flexa) { this.flexa = flexa; }

        private ScraperConfig euremotejobs = new ScraperConfig();

        public ScraperConfig getEuremotejobs() { return euremotejobs; }
        public void setEuremotejobs(ScraperConfig euremotejobs) { this.euremotejobs = euremotejobs; }

        private ScraperConfig jobspresso = new ScraperConfig();

        public ScraperConfig getJobspresso() { return jobspresso; }
        public void setJobspresso(ScraperConfig jobspresso) { this.jobspresso = jobspresso; }

        private ScraperConfig nodesk = new ScraperConfig();

        public ScraperConfig getNodesk() { return nodesk; }
        public void setNodesk(ScraperConfig nodesk) { this.nodesk = nodesk; }

        private ScraperConfig habrcareer = new ScraperConfig();

        public ScraperConfig getHabrcareer() { return habrcareer; }
        public void setHabrcareer(ScraperConfig habrcareer) { this.habrcareer = habrcareer; }

        private ScraperConfig getmatch = new ScraperConfig();

        public ScraperConfig getGetmatch() { return getmatch; }
        public void setGetmatch(ScraperConfig getmatch) { this.getmatch = getmatch; }

        private ScraperConfig hirehi = new ScraperConfig();

        public ScraperConfig getHirehi() { return hirehi; }
        public void setHirehi(ScraperConfig hirehi) { this.hirehi = hirehi; }

        private ScraperConfig geekjob = new ScraperConfig();

        public ScraperConfig getGeekjob() { return geekjob; }
        public void setGeekjob(ScraperConfig geekjob) { this.geekjob = geekjob; }

        private ScraperConfig remocate = new ScraperConfig();

        public ScraperConfig getRemocate() { return remocate; }
        public void setRemocate(ScraperConfig remocate) { this.remocate = remocate; }
    }

    public static class ScraperConfig {
        private boolean enabled = false;
        private List<String> urls = new ArrayList<>();
        private int maxAgeDays = 0;
        private String cookie = "";
        private String apiKey = "";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public List<String> getUrls() { return urls; }
        public void setUrls(List<String> urls) { this.urls = urls; }

        public int getMaxAgeDays() { return maxAgeDays; }
        public void setMaxAgeDays(int maxAgeDays) { this.maxAgeDays = maxAgeDays; }

        public String getCookie() { return cookie; }
        public void setCookie(String cookie) { this.cookie = cookie; }

        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
    }

    public static class Translate {
        private Map<String, PromptConfig> prompts = new LinkedHashMap<>();

        public Map<String, PromptConfig> getPrompts() { return prompts; }
        public void setPrompts(Map<String, PromptConfig> prompts) { this.prompts = prompts; }
    }

    public static class Sync {
        private int port = 8765;

        public int getPort() { return port; }
        public void setPort(int port) { this.port = port; }
    }

    public static class LinkCheck {
        private boolean enabled = true;
        /** How often {@code LinkCheckerService} runs a batch, in milliseconds (default: 5 minutes). */
        private long interval = 300_000L;
        /** A row is re-checked once its last check is older than this, in milliseconds (default: 1 hour). */
        private long staleAfter = 3_600_000L;
        /** Max rows checked per scheduled run — bounds outbound request burst size. */
        private int batchSize = 40;
        /** Per-request timeout in milliseconds. */
        private int timeoutMs = 10_000;
        /** Max checks actually in flight at once within a batch — the batch still fires one virtual thread per row (cheap), but this caps how many may hold an open outbound connection simultaneously, so a large batch doesn't burst the whole batch size onto the network at once. */
        private int maxConcurrency = 8;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public long getInterval() { return interval; }
        public void setInterval(long interval) { this.interval = interval; }

        public long getStaleAfter() { return staleAfter; }
        public void setStaleAfter(long staleAfter) { this.staleAfter = staleAfter; }

        public int getBatchSize() { return batchSize; }
        public void setBatchSize(int batchSize) { this.batchSize = batchSize; }

        public int getTimeoutMs() { return timeoutMs; }
        public void setTimeoutMs(int timeoutMs) { this.timeoutMs = timeoutMs; }

        public int getMaxConcurrency() { return maxConcurrency; }
        public void setMaxConcurrency(int maxConcurrency) { this.maxConcurrency = maxConcurrency; }
    }

    /** {@code VectorMatchRescoreScheduler}'s periodic sweep that refreshes {@code cv_match_vector_*} rows scored under an older {@code VectorMatchService.ALGO_VERSION}. */
    public static class VectorMatchRescore {
        private boolean enabled = true;
        /** How often the scheduler runs a batch, in milliseconds (default: 5 minutes). */
        private long interval = 300_000L;
        /** Max rows rescored per run — bounds burst embedding-lookup/DB load. */
        private int batchSize = 40;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public long getInterval() { return interval; }
        public void setInterval(long interval) { this.interval = interval; }

        public int getBatchSize() { return batchSize; }
        public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
    }

    /**
     * {@code VacancyMaintenanceScheduler}'s daily cron mirror of the "Compact vacancies" / "Purge
     * archive" buttons on the vacancies page — the day thresholds themselves come from the
     * {@code compact_days}/{@code purge_archive_days} {@code JsProperty} rows the UI reads/writes,
     * not from this config.
     */
    public static class VacancyMaintenance {
        private boolean enabled = true;
        /** Cron expression (default: 03:00 every day). */
        private String cron = "0 0 3 * * *";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public String getCron() { return cron; }
        public void setCron(String cron) { this.cron = cron; }
    }

    /**
     * {@code VectorMatchBackfillScheduler}'s idle-priority sweep that scores every vacancy never
     * vector-matched yet (score still {@code null}) — one job per tick, on a dedicated
     * {@link Thread#MIN_PRIORITY} thread, so it never contends with request-handling or other LLM/embed
     * traffic. Also gated at runtime by the {@code parse_score_enabled} JS property (same switch
     * {@code JobApiController} checks before auto-scoring newly discovered jobs).
     */
    public static class VectorMatchBackfill {
        private boolean enabled = true;
        /** Delay between scoring one job and picking up the next, in milliseconds (default: 10s — deliberately slow, this is a background trickle, not a burst sweep). */
        private long interval = 10_000L;
        /** How long to wait before retrying a job whose last attempt ended in {@code NotComputable} (default: 24h) — avoids busy-looping a permanently uncomputable row (or a global misconfiguration) every tick. */
        private long retryAfter = 86_400_000L;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public long getInterval() { return interval; }
        public void setInterval(long interval) { this.interval = interval; }

        public long getRetryAfter() { return retryAfter; }
        public void setRetryAfter(long retryAfter) { this.retryAfter = retryAfter; }
    }

    /** {@code DescriptionBackfillScheduler}'s idle-priority trickle that fetches missing vacancy descriptions. */
    public static class DescriptionBackfill {
        private boolean enabled = true;
        /** Delay between fetching one job's description and the next, in milliseconds (default: 15s — keeps source sites well under rate limits). */
        private long interval = 15_000L;
        /** How long to wait before retrying a job whose last attempt yielded no description (default: 24h). */
        private long retryAfter = 86_400_000L;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public long getInterval() { return interval; }
        public void setInterval(long interval) { this.interval = interval; }

        public long getRetryAfter() { return retryAfter; }
        public void setRetryAfter(long retryAfter) { this.retryAfter = retryAfter; }
    }

    /** {@code DatabaseIntegrityCheckService}'s periodic {@code amcheck} btree-corruption sweep. */
    public static class IntegrityCheck {
        private boolean enabled = true;
        /** How often the sweep runs, in milliseconds (default: weekly). */
        private long interval = 604_800_000L;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public long getInterval() { return interval; }
        public void setInterval(long interval) { this.interval = interval; }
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
