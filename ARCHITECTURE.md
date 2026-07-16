# Job Searcher — Architecture

## Overview

Spring Boot 3.3.5 / Java 21 application that scrapes multiple job boards, stores postings in PostgreSQL, and displays them via a Thymeleaf web UI with server-side filtering and Telegram notifications.

## Static Resources

## Architecture key points

JavaScript and CSS files are served from `src/main/resources/static/` by Spring Boot's static resource handler:

| File | Description |
|---|---|
| `api.js` | Fetch wrappers for all REST endpoints; `refreshVacanciesTable` (AJAX table update + pagination rebuild); `refreshSingleJob(jobId, url)` — calls `POST /api/jobs/refresh`; caches last table render's preferred context in `lastRowContext` (exported via `getLastRowContext()`) for in-place row updates; `pollGeminiRequest(statusUrl)` — generic helper that polls a `{status: PENDING\|DONE\|FAILED}` endpoint every second (2min timeout) until it settles, used by `translateText` (against `GET /api/translate/{id}`) and `llm-config.js`'s Gemini verify flow (against `GET /api/llm-config/GEMINI/verify/{id}`); `getActiveLlmProvider()`/`setActiveLlmProvider(provider)` — read/write the active CV-match engine (`GET /api/llm-config/status`'s `activeProvider`, `PUT /api/llm-config/active`), used by `cv-match.js`'s provider `<select>` on `/vacancies` |
| `utils.js` | Shared helpers: `escapeHtml`, `escapeAttr`, `formatDiscoveredTime`, `getAgeDaysClass`, `renderJobRow`, `adaptPagination` |
| `filters.js` | Per-column filter UI: DB-backed pills for companies/locations/titles/skills/sources/actions; dispatches `filterChanged` custom event on change |
| `main.js` | Page init: recruiter inputs, apply/delete/refresh buttons, pagination adapt, `window.triggerSearch`; listens to `filterChanged` → calls `refreshVacanciesTable`; `initRefreshButtons()` — on successful refresh replaces the single `<tr>` in-place via `renderJobRow` (no page reload; row stays visible even if refreshed data would be filtered out); `initHideAppliedDeletedToggle()` — "Hide applied & deleted" switch next to the Temporary filters toggle; on change, `PUT`s `js_properties` key `hide_applied_deleted` then dispatches `filterChanged` (picked up by main.js's own listener for a normal table refresh, or by `temp-filters.js`'s listener if Temporary filters is on) |
| `notes.js` | Notes panel: CRUD, pagination, translate prompt buttons |
| `temp-filters.js` | Temporary filters toggle (Vue.js): fetches all pages from `/api/vacancies/page`, highlights unmatched rows |
| `vacancies.css` | Styles for `/vacancies` page |
| `vacancy.css` | Styles for `/vacancy` page |
| `vacancy.js` | Scripts for `/vacancy` page; includes Refresh button handler (spinner → `POST /api/jobs/refresh` → `location.reload()`) |
| `profile.js` | Scripts for `/profile` page: loads/saves candidate profile, renders skill-gap table via `GET /api/skills/gap` |
| `analytics.js` | Scripts for `/analytics` page: 1-day/3-day toggle, renders skill-frequency table via `GET /api/analytics/skills?days=` |
| `cv.js` | Scripts for `/cv` page: loads/saves CV key points textarea via `GET/PUT /api/cv`; Save navigates back to `/vacancies`; also loads/saves the CV-match prompt + red/yellow/green thresholds via `GET/PUT /api/cv-match-settings` |
| `cv-match.js` | Per-row CV-match score button (Title column, next to the ▼ filter triangle): click delegation on `.cv-match-btn` — no score yet → `POST /api/jobs/cv-match` (queues scoring) and flips the button to a waiting/hourglass state; already scored → `GET /api/jobs/cv-match` then opens a dynamically-built Bootstrap modal (matches first, differences second, "Очистить результаты" button → `DELETE /api/jobs/cv-match`); `setInterval` every 3s polls `GET /api/jobs/cv-match/queue` and updates any row still shown as waiting whose job has left the queue — `setButtonState({queued, score, lastError})` shows an orange `score-error` warning-triangle icon (tooltip = `lastError`) when a job left the queue without a score and the backend recorded why (see `CvMatchService.lastErrors`), instead of silently reverting to the plain unscored `%` icon as if nothing had been attempted; clicking an error-state button re-queues it like any unscored row. `initLlmProviderSelect()` wires the `#llmProviderSelect` dropdown next to `#cvMatchQueueSummary` — loads the active engine via `getActiveLlmProvider()` on page load, `PUT`s the new one via `setActiveLlmProvider()` on change (see `RateLimiterService.setActiveProvider`) |
| `llm-config.js` | ES module (loaded `type="module"`). Scripts for `/llm-config` page — one tab per `LlmProvider` (`#tab-btn-GEMINI`/`#tab-btn-OLLAMA`), each editing that engine's own settings against `GET/PUT /api/llm-config/{provider}`: Gemini's "Verify" calls `POST /api/llm-config/GEMINI/verify` (persisted queue, polled via `api.js`'s `pollGeminiRequest`), Ollama's "Verify" calls `POST /api/llm-config/OLLAMA/verify` synchronously (no quota/rate-limit concern for a local instance) — both populate the same reorderable model-checkbox list (click order = cascade order, heaviest first); "Сохранить" `PUT`s the provider's key/URL + chosen models; "Сделать активной" `PUT /api/llm-config/active` switches which engine `CvMatchService` uses (same setting as the `/vacancies` dropdown — `#activeBadge` reflects whichever tab is currently active). Rate-limit card fields swap per tab (Gemini: interval/max-attempts/all-models-exhausted-hours via `PUT /api/llm-config/GEMINI/rate-limit`; Ollama: interval/max-attempts/timeout via `PUT /api/llm-config/OLLAMA/rate-limit`). Shared (not per-tab): `GET /api/llm-config/status` every 3s drives the queue-size/effective-interval/quota-exhausted banner and the *full* CV-match queue table (scrollable, sticky header); "Приостановить"/"Возобновить" toggles `PUT /api/jobs/cv-match/queue/paused`; "Остановить и очистить" calls `DELETE /api/jobs/cv-match/queue` |

Thymeleaf templates (HTML) remain in `src/main/resources/templates/`.

## Tech Stack

| Layer | Technology |
|---|---|
| Framework | Spring Boot 3.3.5 |
| Language | Java 21 |
| Persistence | Spring Data JPA + Hibernate (ddl-auto: update) |
| Database | PostgreSQL |
| Templating | Thymeleaf + Bootstrap 5.3 |
| HTTP client | RestTemplate |
| HTML parsing | Jsoup 1.17.2 |
| Scheduling | Spring `@Scheduled` |
| Config | `@ConfigurationProperties` (`application.yml`) |
| Infra | Docker Compose (app + postgres:16 + adminer:8888) |

## Package Structure

```
com.jobsearcher
├── config/
│   ├── JobSearcherProperties   — @ConfigurationProperties(prefix="job-searcher")
│   ├── VacanciesColumnsConfig  — Loads vacancies-columns.yml; exposes column visibility map
│   ├── VacanciesSortConfig     — Loads vacancies-sort.yml; exposes freshAgeDays + ordered SortBlock list (name + require conditions)
│   ├── RestTemplateConfig      — RestTemplate bean; 10s connect / 60s read timeout (via `RestTemplateBuilder`) — without these, a stalled connection to Gemini or a scraper site blocks its caller thread forever, which is fatal for `CvMatchService`'s single-threaded queue worker (one stuck HTTP call backs up the entire `cv_match_queue` until a manual restart)
│   └── LoggingAspect           — AOP: controller handlers — WARN on exception only; success logged at DEBUG. Repo calls — WARN on exception only; normal calls are silent.
├── model/
│   ├── JobPosting              — entity → job_postings table
│   ├── ArchivedJobPosting      — entity → archived_vacancies table; copy of JobPosting fields plus `archivedAt` (stamped `LocalDateTime.now()` in the `constructor(JobPosting)`, used by Android sync to detect compacted vacancies — see Sync API); toJobPosting() for view rendering
│   ├── JsProperty              — entity → js_properties table (key-value store)
│   ├── FilterState             — DTO (no @Entity); carries filterName/value/updatedAt between manager and controllers
│   ├── AbstractFilterState     — @MappedSuperclass; shared id/value/updatedAt for filter entities
│   ├── FilterTitles            — entity → filter_titles (singleton row, id=1)
│   ├── FilterSkills            — entity → filter_skills (singleton row, id=1)
│   ├── FilterLocations         — entity → filter_locations (singleton row, id=1)
│   ├── FilterCompanies         — entity → filter_companies (singleton row, id=1)
│   ├── FilterSources           — entity → filter_sources (singleton row, id=1)
│   ├── FilterActions           — entity → filter_actions (singleton row, id=1)
│   ├── Note                    — entity → notes table (user notes panel)
│   ├── SearchRun               — entity → search_runs table (per-scraper history)
│   ├── NoFluffJobsLocationMap  — entity → nofluffjobs_location_map table (NFJ url-slug → real location name)
│   ├── CvMatchQueueEntry       — entity → cv_match_queue table (PK job_id, requested_at) — one row per queued-but-unscored CV-match request; deleted once processed
│   └── GeminiRequestQueueEntry — entity → gemini_request_queue table (PK id, request_type, payload, requested_at) — durable backing store for `RateLimiterService`'s persisted translate/verify-key queue; row removed once the request finally finishes (kept alive through quota-exceeded backoff retries, see Database Schema)
├── repository/
│   ├── JobPostingRepository    — JpaRepository + JpaSpecificationExecutor + findPrimaryId (cross-source duplicate)
│   ├── ArchivedJobPostingRepository — JpaRepository<ArchivedJobPosting, Long>; findByJobId + findExistingIds
│   ├── JsPropertyRepository    — JpaRepository<JsProperty, String>
│   ├── FilterTitlesRepository   — JpaRepository<FilterTitles, Long>
│   ├── FilterSkillsRepository   — JpaRepository<FilterSkills, Long>
│   ├── FilterLocationsRepository — JpaRepository<FilterLocations, Long>
│   ├── FilterCompaniesRepository — JpaRepository<FilterCompanies, Long>
│   ├── FilterSourcesRepository  — JpaRepository<FilterSources, Long>
│   ├── FilterActionsRepository  — JpaRepository<FilterActions, Long>
│   ├── NoteRepository          — JpaRepository<Note, Long> + findAllByOrderByCreatedAtDesc
│   ├── SearchRunRepository     — JpaRepository<SearchRun, Long> + findTopByOrderByRunAtDesc
│   ├── StagingJobRepository    — JdbcTemplate access to per-scraper staging tables `staging_jobs_<key>` (ensureTable / insertAll / readAll / truncate / count)
│   ├── NoFluffJobsLocationMapRepository — JpaRepository<NoFluffJobsLocationMap, String>
│   ├── CvMatchQueueRepository  — JpaRepository<CvMatchQueueEntry, String> + findAllByOrderByRequestedAtAsc
│   └── GeminiRequestQueueRepository — JpaRepository<GeminiRequestQueueEntry, String> + findAllByOrderByRequestedAtAsc
├── scraper/
│   ├── JobScraper              — interface: fetchJobs() + default getName(); default isRefreshAvailable() → false (override to true to show Refresh button); default fetchSingleJob(jobId, url) → Optional.empty() (override for single-job refresh support)
│   ├── JustJoinItScraperService
│   ├── LinkedInScraperService
│   ├── RocketJobsScraperService
│   ├── NoFluffJobsScraperService
│   ├── StartupJobsScraperService — getName() overridden to "Startup.jobs" (matches the value already written via job.setSource(...); the JobScraper default derived from the class name, "StartupJobs", never matched, so the ↺ refresh button silently 400'd "No scraper for source" before this fix); getKey() pinned to the pre-existing "startupjobs" so the default derivation from the new getName() ("startup_jobs") doesn't orphan the already-existing staging_jobs_startupjobs table; fetchSingleJob supported — parses the detail page's schema.org JobPosting JSON-LD block for description/title/company/salary/location; fetchJobs() itself never populates description, so every Startup.jobs vacancy needs this refresh before it can be CV-match scored
│   ├── ItdsPolskaScraperService — fetchSingleJob supported — h1/salary/skills/locations selectors mirror parseCard's, scoped to the job's own <main> (the "Similar offers" sidebar sits outside it and reuses the same markup); description scraped from div.cms-job — fetchJobs() itself never populates description, so every ITDS vacancy needs this refresh (see CvMatchService) before it can be CV-match scored
│   ├── InhireScraperService — fetchSingleJob supported — the listing API (`getAllOffersNonAuth`, also used by fetchJobs) never returns a description (`job_offer_text` is always empty there, confirmed across a live sample), and the public `/praca/<slug>` detail page is a client-rendered SPA shell with no server HTML to scrape; the actual HTML description only comes from a separate `POST https://inhire.io/getOfferDetails` (body `{"recruitment_process_id": <id>}`) call, which fetchSingleJob makes after locating the job in the listing — fetchJobs() itself never populates description, so every InHire vacancy needs this refresh before it can be CV-match scored
│   ├── BulldogJobScraperService
│   ├── SolidJobsScraperService
│   ├── InGameJobScraperService
│   ├── DouScraperService
│   ├── IndeedScraperService — fetchSingleJob supported, reusing the same cookie/Playwright-auth-refresh flow as fetchAllPages; the /viewjob detail endpoint returned a Cloudflare challenge even with a valid session cookie in manual testing, so this may not reliably succeed — falls back to Optional.empty() (no worse than the prior always-unsupported state) rather than attempting to defeat the challenge; fetchJobs() itself never populates description
│   ├── JobBoardSpaceScraperService — fetchSingleJob supported by launching its own headless Playwright instance per call and navigating directly to the job URL; parses the rendered page's innerText with the same line-based heuristic as parseCard (no verified DOM selector exists for the description container on this SPA, so the text following the header block is stored as-is) — unverified against the live site (no rows exist while the scraper is disabled); fetchJobs() itself never populates description
│   ├── FreeHireScraperService — https://freehire.dev, a job-listing aggregator that itself ingests postings originally sourced from many other boards (jobnet, oracle, greenhouse, etc.), some overlapping with jobs this app already scrapes directly; REST API (`GET /api/v1/jobs/search` — faceted search; plain `GET /jobs` ignores facet filters entirely), Bearer-token auth (`job-searcher.scrapers.freehire.api-key`), `data[]`/`meta.total` envelope, pagination via `limit` (100)/`offset` (API caps `offset+limit` at 10000); the "location" field on worldwide-remote postings can list 50+ countries — capped to 10 tokens / 480 chars (`parseLocations`) since the whole staging insert batch aborts if one row overflows `staging_jobs_*.location` VARCHAR(500); `fetchSingleJob` supported — `/jobs/search`'s own `description` is truncated to ~1000 chars (verified live: 991 chars ending mid-sentence vs. 3898 from `GET /jobs/{slug}` for the same job), so `fetchJobs()` stores the truncated text as a fallback and every FreeHire vacancy needs the single-job refresh (same pattern as ITDS/StartupJobs/InHire) before its full text is available for CV-match scoring; `@Order(Ordered.LOWEST_PRECEDENCE)` makes it the last bean in the injected `List<JobScraper>`, so it drains last in `JobSearchAgentService.drainStaging` — since that method's cross-source dedup (title+company match) makes the first-saved row primary, draining last means an already-scraped duplicate from a more specific scraper wins as primary and this scraper's copy is the one recorded as `duplicate_of` it, not the other way round
│   └── PlaywrightCookieService  — acquires session cookies via a headed Chromium browser (interactive login); used by IndeedScraperService
│   ├── NoFluffJobsLocationMapInitializer — ApplicationRunner; seeds nofluffjobs_location_map with default entries on startup if table is empty
│   └── LocationParser          — utility: splits comma-separated location strings
├── manager/
│   ├── JobPostingManager       — @Transactional wrapper for JobPostingRepository + ArchivedJobPostingRepository; compact(spec) archives all matching records then deletes them; findArchivedByJobId / findArchivedExistingIds for archive queries; refreshJobInPlace(existing, fresh) merges a scraped JobPosting into a persisted one (field-by-field, skipping null/empty fresh values) — shared by `POST /api/jobs/refresh` and the CV-match refresh-before-score flow
│   ├── CvMatchQueueManager     — @Transactional wrapper for CvMatchQueueRepository (enqueue is a no-op if the jobId is already queued; findAllOrdered/findAllJobIds/isQueued/remove/clear — clear() wipes every row, backing the "Stop & Clear" button on `/llm-config`)
│   ├── GeminiRequestQueueManager — @Transactional wrapper for GeminiRequestQueueRepository (enqueue/findAllOrdered/remove) backing `RateLimiterService`'s persisted translate/verify-key queue
│   ├── SearchRunManager        — @Transactional wrapper for SearchRunRepository (save/findTopByOrderByRunAtDesc)
│   ├── StagingJobManager       — @Transactional wrapper for StagingJobRepository (ensureTable/count/insertAll/readAll/truncate)
│   ├── NoteManager             — @Transactional wrapper for NoteRepository (CRUD + findAllByOrderByCreatedAtDesc)
│   ├── FilterStateManager      — @Transactional wrapper for FilterStateRepository (findById/save/deleteAll)
│   └── JsPropertyManager       — @Transactional wrapper for JsPropertyRepository (findById/save)
├── service/
│   ├── JobSearchAgentService   — orchestrates search cycle, saves SearchRun per scraper; `runSearch`'s `SearchResult` includes `newlySavedJobs` (the `JobPosting` list actually persisted this cycle, collected in `drainStaging`) so callers can react to what's new without re-querying
│   ├── ArchivedVacancyBackfillRunner — `ApplicationRunner`; one-time (idempotent) startup backfill of `archived_vacancies.archived_at` for rows compacted before that column existed, so Android sync's `findJobIdsArchivedSince` can eventually report every archived vacancy, not just ones archived after the column was added
│   ├── VacancySpecService      — builds JPA Specifications (keyword, since, column filters); `buildPreferredBoost` reads sort blocks from `VacanciesSortConfig` (vacancies-sort.yml) and generates the CASE WHEN ORDER BY dynamically, now also taking an `anyMarked` flag (`JobPostingManager.existsMarked()`) so the boost engages even with no preferred filter selected as long as some vacancy is marked; `hideAppliedAndDismissed()` — standalone AND-only predicate (`appliedAt IS NULL` and `dismissed IS NULL OR FALSE`) backing the "Hide applied & deleted" toggle, independent of (and always additive to) the `selectedActions`/Actions-column filter
│   ├── LocationNormalizationService — normalizes scraper work-mode strings (e.g. "Hybrydowo" → "Hybrid") via `location-normalization` config; collects unrecognized values per run; drainUnknown() logs them and returns the set for API response
│   ├── TelegramNotificationService
│   ├── SkillGapService         — stateless; `frequency(skillTokens)` normalizes each skill token (strips everything after the last `:` — proficiency/type suffixes like `:nth`/`:advanced`/`:c1` — then lowercases) and returns skill→count pairs sorted by count desc; `compute(skillTokens, candidateSkillsCsv)` calls `frequency()` and splits the result into `missing`/`covered` vs. the candidate's skill set
│   ├── PreferredMatchService   — stateless; decides whether a `JobPosting` matches any preferred (Include) filter value. `matches(job, preferredCompanies, preferredLocations, preferredTitles, preferredSkills)` is the logic shared by `VacanciesController` (against currently-selected preferred filters, for the Discovered-column highlight) and `JobApiController` (against ALL stored preferred values via `matchesAnyPreferred(job, FilterStateManager.AllFilterStates)` — used to auto-trigger CV-match scoring on search, see below)
│   ├── RateLimiterService      — now carries only translate + verify-key calls, through a single FIFO `configLane` (private inner `Lane` class, its own daemon worker thread + `BlockingQueue<Runnable>` + `lastRunAt`/`effectiveIntervalSecs`): `enqueuePersisted(RequestType, Map<String,String> payload)` — used by `TranslateController`/`LlmConfigController` — durably records the request in the `gemini_request_queue` table (see Database Schema) before scheduling it, returns an id immediately (fire-and-forget; no caller ever blocks on the rate-limit wait), and the corresponding handler (registered per `RequestType` via `registerHandler`, one per controller, in its constructor) runs once dequeued. Results/errors land in an in-memory TTL-evicted cache (10 min) read via `pollResult(id)` — not persisted, since the HTTP request polling for it doesn't survive a restart either. On startup, `rehydrateOnStartup()` (`@EventListener(ApplicationReadyEvent.class)`, so it runs only after every controller has registered its handler) reloads any `gemini_request_queue` rows left over from an unclean shutdown back into `configLane`. `getIntervalSecs()` reads the configured base delay fresh from `js_properties` key `gemini_rate_limit_interval_secs` (default 60s — `DEFAULT_INTERVAL_SECS`); `getQueueSize()`/`getEffectiveIntervalSecs()` expose `configLane`'s depth/live interval. **Retryable-failure backoff**: every call made through `enqueuePersisted` goes through `configLane.callWithQuotaBackoff`, which on a retryable Gemini failure (`isRetryableGeminiError`: HTTP 429 "quota exceeded", HTTP 503 "model currently experiencing high demand", or a connect/read timeout) doubles the lane's in-memory `effectiveIntervalSecs` (capped at 5h, `MAX_BACKOFF_SECS`) and retries the *same* call in place — up to `getQuotaMaxAttempts()` total attempts (`js_properties` key `gemini_quota_max_attempts`, default 10) — before the exception propagates and the request is marked FAILED. Any other exception is not retried. On success, the effective interval shrinks 1.5x back toward the base. CV-match scoring no longer goes through this class at all — see `service/llm/` below — but `RateLimiterService` is also its **factory**: `getEngine()` returns whichever `LLMAbstractEngine` is active (`js_properties` key `llm_active_provider`, `ACTIVE_PROVIDER_KEY`, default `GEMINI` — see `getActiveProvider()`/`setActiveProvider(LlmProvider)`), `getEngine(LlmProvider)` returns a specific one regardless of which is active (used by `/llm-config` to show/edit every provider's own settings), and `isQuotaExhausted()`/`getQuotaExhaustedUntilMillis()` simply delegate to the active engine.
│   └── CvMatchService          — computes a 0–100 CV-match score for a vacancy against the candidate's `/cv` "Key Points from CV" text, via whichever engine `RateLimiterService.getEngine()` currently returns. `enqueue(jobId)` no-ops while `RateLimiterService.isQuotaExhausted()` (logged, not an error — the `/vacancies` red banner is the user-facing signal); otherwise inserts a row into the persisted `cv_match_queue` table (idempotent — a second enqueue while already queued is a no-op, so double-clicks/rapid re-clicks are harmless) and returns immediately; the request thread does no external I/O at all. A dedicated daemon worker thread (polling the DB every ~2s) drains the table oldest-first, skipping entirely (leaving rows queued, untouched) while paused or while `isQuotaExhausted()`. For each entry: `refreshBeforeScore(job)` first does the same best-effort single-job-refresh as the ↺ button (via the matching `JobScraper.fetchSingleJob(jobId, job.getUrl())`, then `JobPostingManager.refreshJobInPlace`) — this runs on the worker thread, not the request thread, specifically so a slow/flaky/rate-limited external fetch never surfaces as an HTTP error on the button click; any failure (unsupported scraper, network error, no description returned) just falls back to whatever `description` is already stored. It then builds a prompt (`js_properties` key `cv_match_prompt`, seeded with `DEFAULT_PROMPT` if unset) + the CV key points + the vacancy's `description`, and calls `engine.submit(fullPrompt)` — if `!engine.isConfigured()` (Gemini: no API key/model; Ollama: no base URL/model), scoring is skipped entirely (logged, no score written) rather than erroring. It parses the response as JSON `{"score", "matches": [...], "differences": [...]}` (stripping ```` ``` ```` code fences if present), and saves the result onto the `JobPosting` row; if `description` is still blank after the refresh attempt, scoring is also skipped. The queue row is always removed afterward (success, skip, or failure — including quota fully exhausted). On parse failure the raw response text is stored as `cvMatchDifferences` with `score` left `null` so the button stays gray rather than mis-colored. **`lastErrors`** (in-memory `Map<jobId, String>`, not persisted): records why the *last* attempt for a jobId was skipped or failed — cleared on a successful computation or an explicit `clear(jobId)`. Exposed via `getLastError(jobId)` and, from there, `CvMatchController`'s `GET` response (`lastError`), so the `/vacancies` score button can show *why* a job left the queue without a score (orange warning icon, tooltip = the message) instead of silently reverting to the same "not scored yet" look as a job that was never attempted. `getThresholds()` reads `cv_match_threshold_green`/`_yellow_low`/`_yellow_high` from `js_properties` (defaults 80/40/60) — green if `score > green`, yellow if `yellowLow < score < yellowHigh`, red otherwise. `clear(jobId)` nulls the score/matches/differences columns and removes any queue row, letting the user rerun scoring. `setPaused(true)`/`isPaused()` (in-memory `AtomicBoolean`, checked at the top of the poll loop) pause/resume the worker without touching queued rows — used by the "Приостановить"/"Возобновить" toggle button on `/llm-config`. `clearQueue()` wipes every pending row via `CvMatchQueueManager.clear()` (a computation already in flight finishes normally; only the backlog behind it is dropped) — used by the "Остановить и очистить" button. `queueSnapshot()`'s ETA uses the *active* engine's `getIntervalSecs()`.
├── service/llm/
│   ├── LlmProvider             — enum `{GEMINI, OLLAMA}`; the `js_properties` value for `llm_active_provider`, and the key `RateLimiterService` looks engines up by
│   ├── LLMAbstractEngine       — base class for one provider: owns its own FIFO `Lane` (same shape as `RateLimiterService.Lane` but generic — reads its base interval via the abstract `getIntervalSecs()` instead of a fixed Gemini setting) and `submit(prompt)`, which enqueues onto that lane and runs a provider-agnostic heavy→light cascade (`runCascade`): steps through `configuredModels()` (heaviest first), retrying/backing off on `isRetryable(e)` up to `getMaxAttemptsPerModel()` attempts before stepping down a level, and — once the lightest model's budget is also exhausted — makes one final probe back on the heaviest model before giving up and calling `onAllModelsExhausted(e)` (default: log only). Subclasses supply `callModel(model, prompt)` (the actual HTTP call), `extractText(response)`, `isRetryable(e)`, `configuredModels()`, `getIntervalSecs()`, `getMaxAttemptsPerModel()`, and `isConfigured()`; `isQuotaExhausted()`/`getQuotaExhaustedUntilMillis()` default to "never" and are overridden only where a real cooldown makes sense (Gemini)
│   ├── LLMGeminiEngine         — the engine `CvMatchService` used to call directly through `RateLimiterService`: builds the `generateContent` request/URL (`gemini_api_key`/`gemini_models` `js_properties`, model cascade heaviest-first, `models/` prefix stripped), retries on 429/503/timeout, and — once the full cascade + final probe fails on a genuine 429 — `onAllModelsExhausted` persists `gemini_quota_exhausted_until_millis` (now + `gemini_all_models_exhausted_wait_hours`, default 6) so `isQuotaExhausted()` holds until then; a 503/timeout deliberately does *not* record this cooldown (not a quota problem — see `LLMAbstractEngine`'s Javadoc). Shares `gemini_rate_limit_interval_secs`/`gemini_quota_max_attempts` with `RateLimiterService`'s translate/verify-key lane (one `js_properties` value governs the whole Gemini key regardless of which lane/engine is calling)
│   └── LLMOllamaEngine         — talks to a locally-running `ollama serve` (`POST {ollama_base_url}/api/generate`, default `http://localhost:11434`, `ollama_models` CSV cascade, `format: "json"` requested); no real "quota" exists for a local instance, so `isRetryable` only covers connection failures/timeouts and a 500 ("model loading"), and `onAllModelsExhausted` is left at the log-only default — a stuck local instance never blocks CV-match work for hours the way a real Gemini quota does. Builds its own per-call `RestTemplate` with a configurable timeout (`ollama_timeout_secs`, default 120s) instead of sharing the app's default `RestTemplate` (tuned for Gemini/scraper calls), since local inference — especially on CPU — can run far longer than a typical Gemini call
└── web/
    ├── VacanciesController     — GET /vacancies (Thymeleaf); GET /api/vacancies/page (JSON, AJAX table refresh — used by `refreshVacanciesTable`/`fetchVacanciesPage`); both read `js_properties` key `hide_applied_deleted` on every request (`isHideAppliedDeletedEnabled()`) and, if `"true"`, AND `VacancySpecService.hideAppliedAndDismissed()` onto the spec (`applyHideAppliedDeleted`) — applied in all three query paths (initial page load, normal AJAX refresh, and the Temporary-filters `noFilters=true` raw fetch), so the toggle always hides applied/dismissed rows regardless of other filters or Temporary-filters mode
    ├── JobApiController        — REST /api/jobs/*; `POST /api/jobs/search` also drives the "Parse score" auto-scoring: after `JobSearchAgentService.runSearch` returns its `newlySavedJobs`, if `js_properties` key `parse_score_enabled` is not `"false"` (default enabled), every newly-saved job matching `PreferredMatchService.matchesAnyPreferred(job, filterStateManager.loadAll())` is enqueued via `CvMatchService.enqueue(jobId)` — same queue as the manual per-row score button
    ├── NoteApiController       — REST /api/notes/* (CRUD for user notes)
    ├── PropertyApiController   — REST /api/properties/* (per-column filter-state persistence); GET/PUT /kv/{key} allows keys with `filter_popup_` prefix, `search_divider_width`, or `parse_score_enabled`
    ├── TranslateController     — REST /api/translate/* (Gemini-powered text translation), async: `POST` validates (text non-empty, known promptKey, apiKey configured) then calls `RateLimiterService.enqueuePersisted(TRANSLATE, ...)` and returns `202 {id}` without blocking; the registered handler (built in the constructor, run by `RateLimiterService`'s worker once dequeued) does the actual Gemini call; `GET /api/translate/{id}` polls `RateLimiterService.pollResult(id)` → `{status: PENDING|DONE|FAILED, result?, error?}`
    ├── ProfileController       — GET /profile (Thymeleaf); REST GET/PUT /api/profile (candidate profile text + skills, stored as `js_properties`); GET /api/skills/gap (skill-gap report via SkillGapService)
    ├── AnalyticsController     — GET /analytics (Thymeleaf); GET /api/analytics/skills?days= (skill-frequency report via SkillGapService.frequency(), scoped to vacancies discovered in the last N days)
    ├── CvController            — GET /cv (Thymeleaf); REST GET/PUT /api/cv (free-text "key points from CV", stored as `js_properties` key `cv_key_points`); REST GET/PUT /api/cv-match-settings (CV-match scoring prompt + red/yellow/green thresholds, see `CvMatchService`)
    ├── LlmConfigController     — GET /llm-config (Thymeleaf, tabbed Gemini/Ollama UI); GET /api/llm-config/status (provider-independent: active provider, its `queueSize`/`effectiveIntervalSecs`/`quotaExhausted`/`quotaExhaustedUntilMillis`, plus the *full* `CvMatchService.queueSnapshot()` as `cvMatchQueue`/`cvMatchQueueTotal`/`cvMatchQueuePaused` — polled by `llm-config.js` every 3s); PUT /api/llm-config/active (body `{provider}` → `RateLimiterService.setActiveProvider`, 204 or 400 on an unrecognized value — same endpoint the `/vacancies` dropdown uses); GET/PUT /api/llm-config/{provider} (that engine's own settings — Gemini: masked key + `models`/`allModelsExhaustedWaitHours`; Ollama: `baseUrl` + `models`/`timeoutSecs`; both: `rateLimitIntervalSecs`/`maxAttempts`/`effectiveIntervalSecs`/`isActive`); POST /api/llm-config/{provider}/verify — Gemini: validates then `RateLimiterService.enqueuePersisted(VERIFY_KEY, ...)`, returns `202 {id}`, the registered handler lists models via `GET https://generativelanguage.googleapis.com/v1beta/models` filtered to `generateContent`-capable (key never persisted beyond the transient `gemini_request_queue` row); Ollama: synchronous `GET {baseUrl}/api/tags` (no quota/rate-limit concern for a local instance) → `{status: 'DONE', models}` or `{status: 'FAILED', error}` inline, no polling; GET /api/llm-config/{provider}/verify/{id} polls the Gemini persisted-queue result → `{status, models?, error?}`; PUT /api/llm-config/{provider}/rate-limit (Gemini body `{intervalSecs, maxAttempts, allModelsExhaustedWaitHours}`; Ollama body `{intervalSecs, maxAttempts, timeoutSecs}`). Independent of `TranslateController`'s `application.yml`-sourced `translate.api-key`/`translate.model` — not wired together.
    └── CvMatchController       — REST `/api/jobs/cv-match/*`: `POST` (404 if the jobId doesn't exist, otherwise pure fire-and-forget `CvMatchService.enqueue`; no external I/O and no possibility of a 400 on this request — the refresh-before-score fetch happens later, asynchronously, in `CvMatchService`'s worker) / `GET` (single job's score+matches+differences+queued flag+`lastError` — see `CvMatchService.lastErrors`) / `DELETE` (clears a job's score, for rerun) / `GET /queue` (full `CvMatchService.queueSnapshot()` — `[{jobId, position, etaSeconds}, ...]`, oldest/next-to-run first; polled by the frontend both to know which rows are still queued and to build the hourglass tooltip "N job(s) ahead, ~Xs remaining") / `PUT /queue/paused` (body `{paused}` → `CvMatchService.setPaused`, 204) / `DELETE /queue` (→ `CvMatchService.clearQueue`, 204 — distinct path from the single-job `DELETE` above, which requires `?jobId=`) / `GET /rate-limit-status` (→ `{exhausted, untilEpochMillis}` from `RateLimiterService.isQuotaExhausted()`/`getQuotaExhaustedUntilMillis()`, polled by `/vacancies` for the red quota-exhausted banner)
```

## Android App (`android/`)

Separate Android project in `android/` subdirectory. Java, min SDK 26, targets API 35.

**Tech stack**: Room (SQLite), Retrofit2 + Gson, Material Design 3, BottomNavigationView, FlexboxLayout (`com.google.android.flexbox`, for wrapping colored pills inside each vacancy card).

**Build toolchain**: AGP `9.0.0` + Gradle `9.6` (wrapper), JDK 25. These must stay aligned: Java 25 requires Gradle 9.x, and Gradle 9.x requires AGP ≥ 9.0. AGP is pinned to `9.0.0` (not the newer 9.2.x) because that is the latest AGP the installed Android Studio / IntelliJ Android plugin supports — a newer AGP builds from CLI but the IDE refuses Gradle Sync. Using an older AGP (e.g. 8.3.2) on Gradle 9 silently mis-resolves the Kotlin-Multiplatform `androidx.lifecycle:2.8.x` artifacts to their `-desktop` (JVM) variants instead of `-android`, causing a runtime `NoSuchMethodError` in `ViewModelProvider` on first `FragmentActivity` creation. Do **not** add `resolutionStrategy.force` for lifecycle modules — the `androidx.lifecycle` group BOM-aligns on its own, and forcing bare KMP coordinates breaks `-android` variant selection.

**Local DB entities**: `VacancyEntity` (mirrors job_postings, plus `pending_applied_at/dismiss/recruiter` for offline queue; `cv_match_score`/`cv_match_matches`/`cv_match_differences`/`cv_match_computed_at` mirror the webapp's CV-match columns, matches/differences stored newline-joined like the webapp's `TEXT` columns — read-only on Android, only ever written by sync; `marked`/`marked_at` mirror the webapp's bidirectional pin flag, `pending_marked_at` non-null = a local toggle not yet synced, mirrors the `pending_applied_at` "non-null = pending" convention), `FilterEntryEntity` (all filter types in one table with `filter_type` column, plus `pending_add/remove`), `NoteEntity` (with `webapp_id`, `android_id` UUID, `pending_upsert/delete`). Room DB is at `version = 4` (`AppDatabase`); `MIGRATION_1_2` adds the three `cv_match_*` columns, `MIGRATION_2_3` adds `cv_match_computed_at`, `MIGRATION_3_4` adds `marked`/`marked_at`/`pending_marked_at`, all via `ALTER TABLE` so existing local pending state (unsynced apply/dismiss/filter/note/marked edits) survives the upgrade — no `fallbackToDestructiveMigration`.

**WiFi discovery** (`SubnetScanner`): on WiFi connect (`ConnectivityManager.NetworkCallback`), reads local IP from `WifiManager`, scans /24 subnet for port 8765 with 50 parallel threads (250ms timeout each), verifies by HTTP GET `/api/sync/ping`.

**SyncManager**: orchestrates scan → build `SyncRequest` from pending local changes → `POST /api/sync` → apply `SyncResponse` to Room DB → update `lastSyncAt` in SharedPreferences. Triggered automatically on WiFi connect, manually via toolbar button, and by the background scheduler. `syncNow()` runs synchronously and returns `true` only if the webapp was reached and the sync succeeded (used by `SyncWorker`); `startSync()` runs it on a background executor. Reports status via `SyncListener` interface. `applyResponse()` preserves any locally-added (`pendingAdd=true`) filter entries that were not included in the current sync's `filterAdds` — they are re-inserted after the atomic filter replace so they survive a concurrent periodic sync and are picked up by the next sync round.

**Background sync scheduler** (`SyncScheduler` + `SyncWorker`, WorkManager): a self-rescheduling one-time `SyncWorker` runs the adaptive backoff loop, surviving app backgrounding/restart (`SyncScheduler.ensureScheduled` is called in `MainActivity.onCreate` with `ExistingWorkPolicy.KEEP`; each tick reschedules the next with `REPLACE`). Each tick: if the phone is **not on WiFi** (mobile data or offline, checked via `ConnectivityManager`), the tick is skipped without changing the failure streak and the next tick is set at the base cadence (15 min). On WiFi, it calls `SyncManager.syncNow()` and updates the consecutive-failure streak in `SyncPreferences` (`failure_streak`): success → streak 0, next in 15 min; 1st–2nd failure → 30 min; 3rd+ failure → 60 min (hourly until reachable). Timings are approximate (WorkManager/Doze may defer). No hard network constraint is set on the work itself, so the worker always fires and can reschedule even when offline. WorkManager's default `androidx.startup` initializer is disabled in the manifest (`tools:node="remove"`), so it is initialized **on demand** by the `JobSearcherApp` `Application` (`android:name=".JobSearcherApp"`) which implements `Configuration.Provider` — without this, `WorkManager.getInstance()` throws `IllegalStateException: WorkManager is not initialized` and the app crashes on launch.

**UI tabs**: Vacancies (vertical RecyclerView of full-width cards, one per vacancy, with keyword search; each card's footer shows tappable "Apply | Dismiss" text that directly invokes `onApply`/`onDismiss` — same `ActionListener` callbacks used by the long-press menu; long-press a card → Apply/Dismiss/Open URL/Mark-Unmark; long-press a pill → Include/Exclude filter dialog), Filters (grouped chip list by filter type, FAB to add, close icon to remove), Notes (RecyclerView with inline edit, FAB to add).

**Vacancy card colored pills** (`item_vacancy_row.xml` + `VacancyAdapter`): each vacancy is a `MaterialCardView` spanning the full screen width (no horizontal scrolling); Title+score, Company+Source, Location, Skills and Salary are each a `FlexboxLayout` row (`flexWrap="wrap"`, `match_parent` width) stacked vertically inside the card, holding rounded pill `TextView`s built programmatically (`GradientDrawable`), mirroring the webapp `utils.js` `renderJobRow` / `vacancies.css` look. Pill `maxWidth` is computed per-bind from screen width (`cardContentWidthPx`) rather than a fixed dp, so pills wrap to fit any device width. Coloring precedence per pill: **preferred** (green `#D1E7DD`) > **excluded** (red `#FAE1E3`) > type. Skill type colors: nice-to-have (`:nth` → amber `#FFF3CD`), role (`:role` → blue 2dp border `#6EA8FE`), language (`:a1`–`:c2`/`:native` → yellow border `#FDE68A`), default (light grey `#F8F9FA`); the `:nth`/`:role` suffix is stripped and the label upper-cased. Location/Company default to neutral grey `#F0F0F0`; Title default `#E9ECEF`; Salary green `#198754`; Source grey `#6C757D`. Preferred/excluded sets are derived in `VacancyAdapter.FilterContext.from()` from the local `filter_entries` table (companies: preferred only; locations/skills: preferred-include + exclude; titles: substring-match patterns, include + exclude) — `VacanciesFragment` observes `filterEntryDao().allLive()` and pushes it into the adapter via `setFilters()`. Title pills keep the open-URL click; Discovered and Actions are plain `TextView`s in a row at the bottom of the card. **Long-press a pill** (Title / Company / Location / Skill) opens an Include/Exclude dialog (à la the webapp filter modal, `attachFilterLongPress` → `showFilterDialog`) and writes a `FilterEntryEntity` with `pending_add=true` (titles ← full title, companies ← company, locations ← token, skills ← raw token incl. `:nth`/`:role` suffix); the long-press is consumed so the card-level Apply/Dismiss/Open menu is not also shown. The filter takes effect locally immediately (Room LiveData → `recompute()`); it is pushed to the webapp at the next scheduled sync (WiFi-connect, periodic, or manual toolbar button).

**CV-match score pill** (Title cell, `VacancyAdapter.bind()`): when `VacancyEntity.cvMatchScore` is non-null (webapp-computed, arrives via sync — Android never triggers scoring itself), a second pill renders next to the title pill showing `NN%`, colored green (`#198754`, score > green threshold) / yellow (`#FFC107`, yellowLow < score < yellowHigh) / red (`#DC3545`, otherwise). The 3 thresholds are read from `SyncPreferences` (`getCvMatchThresholdGreen/YellowLow/YellowHigh`, defaults 80/40/60) at bind time — `SyncManager.applyResponse()` persists them from `SyncResponse.cvMatchThreshold*` on every successful sync, so Android mirrors whatever is configured on the webapp's `/cv` page rather than hardcoding the defaults. Tapping the pill opens an `AlertDialog` (`showCvMatchDialog`) listing matches (`✓`) then differences (`✗`), split from the newline-joined `cv_match_matches`/`cv_match_differences` columns.

**Vacancies list filtering & sorting** (`VacancyFilter` + `VacanciesFragment`): the Vacancies tab reproduces the webapp's WHERE-filtering and preferred-boost sorting (`VacancySpecService` + `VacanciesController.buildSpecWithPreferred`) **in-memory** over the local Room mirror — `VacancyDao.searchLive(keyword)` only applies the keyword (title/company LIKE); `VacancyFilter.apply(rawVacancies, FilterContext, hideAppliedDeleted)` then filters and orders the result. Per filter type, a **non-preferred** entry is a WHERE exclusion and a **preferred** entry is a sort boost only: companies → exclude matching company; locations → exclude a job only if **all** its location tokens are excluded; titles → exclude on case-insensitive substring; skills → exclude on exact token match; sources → include-only (keep only listed sources); actions → hide applied unless `apply` and dismissed unless `delete` (mirrors `VacancySpecService.resolveActions`, including the `none` sentinel). Sort mirrors `vacancies-sort.yml` (hardcoded on-device: fresh-age-days=2 + the six blocks `marked` → `active&fresh&preferred` → `active&fresh` → `active&preferred` → `active` → applied/dismissed, then `discoveredAt DESC`) — a marked vacancy always lands in block 0 regardless of applied/dismissed/preferred status. Block-based sort (`hasBoost`) activates whenever a preferred filter is set **or** any vacancy in the current list is marked; otherwise it falls back to plain `discoveredAt DESC`, mirroring the webapp's own `existsMarked()` gating. `FilterContext.from()` skips entries with `pending_remove=true` (locally removed, not yet synced). `VacanciesFragment` observes both `vacancyDao().searchLive(...)` and `filterEntryDao().allLive()` and calls `recompute()` whenever **either** changes, so adding/removing a filter (Filters tab FAB, or pill long-press) immediately re-filters and re-sorts the list.

**Marked (pinned) vacancies** (`VacancyAdapter` + `VacanciesFragment` + Sync API): long-press a card → "Mark"/"Unmark" (3rd context-menu option, label reflects current state) calls `VacancyDao.setMarked(jobId, marked, markedAt)`, writing both `marked` and `pending_marked_at` (the latter non-null = pending sync) — mirrors `onDismiss`'s reload-then-`recompute()` pattern. Marked cards get an amber (`#ffe69c`) background, same precedence as the webapp's `.row-marked` (wins over applied/dismissed tinting). Unlike apply/dismiss (one-way, first-write-wins), marked is freely toggleable from either side — `SyncManager` sends pending toggles as `MarkedUpdateDto{jobId, marked, markedAt}` in `SyncRequest.markedUpdates`, and the webapp's post-merge `marked`/`markedAt` comes back on every `VacancyDto` (Android adopts it as-is, same as CV-match fields — no local conflict resolution needed since the webapp already did the "newer wins" compare).

**"Hide applied & deleted" toggle** (`cb_hide_applied_deleted` in `fragment_vacancies.xml` + `VacanciesFragment` + `SyncPreferences`): mirrors the webapp's own toggle (`VacancySpecService.hideAppliedAndDismissed()`) — a standalone, always-additive exclusion independent of the `actions` filter above, checked first in `VacancyFilter.isExcluded`. Unlike the webapp's version (persisted server-side as the `hide_applied_deleted` js_property and synced across page loads), the Android toggle is **local-only**, persisted in `SyncPreferences` (`hide_applied_deleted` key in `sync_prefs` SharedPreferences) — it is not part of the sync protocol and each device remembers its own setting.

**Window insets** (`MainActivity.applyWindowInsets`): target API 35 forces edge-to-edge, so content would otherwise draw under the status bar (covering the notification panel) and navigation bar. A `ViewCompat.setOnApplyWindowInsetsListener` pads `toolbar_area` down by the `systemBars().top` inset (+8dp base) and the `bottom_navigation` up by `systemBars().bottom`; the inset is 0 on devices that don't draw edge-to-edge, so the original padding is preserved there.

**Vacancies pull-to-refresh** (`fragment_vacancies.xml` + `VacanciesFragment`): `rv_vacancies` is the direct child of a `SwipeRefreshLayout` (`swipe_refresh`, `androidx.swiperefreshlayout:swiperefreshlayout:1.1.0`). A pull-down gesture re-queries the local Room DB (`reloadWithKeyword` with the current search keyword) and immediately stops the spinner — it deliberately does **not** trigger a sync (sync is reserved for WiFi connect, the toolbar button, pill long-press, and the background scheduler). Pull-to-refresh also hides the "New vacancies found!" banner if it is visible. `setOnChildScrollUpCallback` delegates the "can scroll up" check to the `RecyclerView` (`rv.canScrollVertically(-1)`) so the gesture only fires when the list is already at the top. `setDistanceToTriggerSync` is set to `PULL_TO_REFRESH_TRIGGER_DISTANCE_DP` (150dp, well above the library default) so an accidental small downward drag while scrolling the list doesn't fire a reload — only a deliberate longer pull does.

**New-vacancies banner** (`fragment_vacancies.xml` + `VacanciesFragment` + `SyncManager`): when a sync brings in vacancies whose `job_id` is not yet in the local DB (and the DB was non-empty before the sync, i.e. not first sync), `SyncManager.applyResponse()` runs the newly-inserted rows through `VacancyFilter.countVisible(newEntities, filterEntities, hideAppliedDeleted)` — the same exclusion rules `VacanciesFragment` applies (excluded companies/locations/titles/skills, source include-list, hide-applied/deleted) — so the count reflects what the user will actually see rather than the raw sync delta, then calls `SyncListener.onNewVacanciesFound(count)` with that filtered count. `filterEntities` is the freshest filter state: parsed from `SyncResponse.filterEntries` when present (same sync), else the current DB state. `VacancyFilter` and its `FilterContext` are `ui.vacancies`-scoped, so `countVisible` is the one method exposed `public` for `SyncManager` to call across packages. `MainActivity` forwards this to `VacanciesFragment.showNewVacanciesBanner()`, which makes the green banner `tv_new_vacancies_banner` visible at the top of the fragment. The vacancies list is **not** automatically refreshed — new data is in the DB but `rawVacancies` (the in-memory snapshot) stays unchanged. The banner disappears and the list reloads on the next pull-to-refresh. `VacanciesFragment` uses a one-shot `VacancyDao.searchOnce()` (not a LiveData) for vacancy loading, so Room DB changes from sync do not trigger automatic adapter updates.

**New-vacancies system notification** (`NotificationHelper` + `SyncManager`): in the same `newVacanciesCount > 0` branch of `applyResponse()`, `SyncManager` also calls `NotificationHelper.notifyNewVacancies(context, count)` directly — independent of the `SyncListener` (which is only wired up while `MainActivity` is alive). This is what surfaces an alert for syncs driven by the background `SyncWorker` (WiFi-connect callback or the periodic `SyncScheduler` tick) when the app is not in the foreground. `NotificationHelper` posts to a single `NotificationChannel` (`new_vacancies`, `IMPORTANCE_DEFAULT`, created idempotently on every call) with a tap action that opens `MainActivity`. Requires the `POST_NOTIFICATIONS` runtime permission on API 33+ (targetSdk 35); `MainActivity.onCreate` requests it once via `ActivityResultContracts.RequestPermission` — if denied, `NotificationHelper` silently no-ops (the in-app banner above still works either way).

## Database Schema

### `job_postings`
| Column | Type | Notes |
|---|---|---|
| id | BIGINT PK (auto, sequence) | Surrogate numeric primary key; JPA `@Id @GeneratedValue(IDENTITY)` |
| job_id | VARCHAR (UNIQUE) | Business key, format: `<source>-<slug>` (e.g. `nofluffjobs-java-dev-company-warsaw`) |
| title | VARCHAR | |
| company | VARCHAR | |
| url | VARCHAR(1000) | |
| source | VARCHAR | JustJoinIt, LinkedIn, etc. |
| salary | VARCHAR | Formatted, e.g. `8000–12000 PLN (b2b)` |
| description | TEXT | |
| discovered_at | TIMESTAMP | |
| notified | BOOLEAN | Telegram sent |
| recruiter | VARCHAR | Manual user input |
| applied_at | TIMESTAMP | Datetime when user clicked Apply (null = not applied); replaces the old `applied` BOOLEAN column (orphaned, kept in DB) |
| dismissed | BOOLEAN | User marked as deleted |
| duplicate_of | VARCHAR | job_id of the primary vacancy (cross-source duplicate detection) |
| job_type | VARCHAR | Enum `JobType` stored as string: `VACANCY` (full-time employment) or `TASK` (contract/freelance); populated only by Remotive scraper; null for all other scrapers |
| posted_at_label | VARCHAR | Human-readable "posted time" label from the source site (e.g. `2 weeks ago`); currently populated only by LinkedIn (from the `<time>` element on search cards and on single-job refresh); null for all other scrapers |
| last_modified_at | TIMESTAMP | Set to `NOW()` on apply, dismiss, recruiter update, and refresh. NULL for rows predating sync. Used by `GET /api/sync` delta query to detect status changes since last sync. |
| cv_match_score | INTEGER | 0–100 CV-match percentage computed by `CvMatchService` via Gemini; NULL until scored (or after "Очистить результаты") |
| cv_match_matches | TEXT | Newline-separated bullet list of matching points from the last score computation; exposed in JSON as `cvMatchMatches: string[]` |
| cv_match_differences | TEXT | Newline-separated bullet list of gaps/mismatches from the last score computation (or the raw unparseable Gemini response, as a single entry, if JSON parsing failed); exposed in JSON as `cvMatchDifferences: string[]` |
| cv_match_computed_at | TIMESTAMP | Set whenever `CvMatchService` finishes a computation (success or Gemini-response-parse-failure); NULL until first computed, or after "Очистить результаты". Deliberately separate from `last_modified_at` (which apply/dismiss/recruiter/refresh bump) so a score-only change is independently detectable. Included in `JobPostingRepository.findSyncDelta`'s `OR` chain — without this, Android sync would never re-pull a vacancy whose *only* change since last sync was a new CV-match score, since `last_modified_at` isn't touched by scoring. |
| marked | BOOLEAN | Manual "pin" flag, toggleable from either the webapp (`PATCH /api/jobs/marked?jobId=&marked=`) or Android (long-press row → Mark/Unmark). Unlike `applied_at`/`dismissed` (monotonic, one-way Android→webapp), `marked` is freely toggleable both ways — see `marked_at` below and Sync API merge rules. Drives the top-priority `marked` sort block (see Data Flow → Vacancies Page) and the `.row-marked` amber row tint. |
| marked_at | TIMESTAMP | Timestamp of the last `marked` toggle from whichever side made it, used for bidirectional conflict resolution — mirrors `notes.updated_at`'s "newer wins" compare (`SyncService.applyMarkedChanges`), not the `dismissed`-style first-write-wins compare. Also bumps `last_modified_at`, so a marked-only change is already covered by `findSyncDelta` without any query changes. |

### `archived_vacancies`

Same columns as `job_postings`, plus `archived_at TIMESTAMP` (set to `NOW()` when the row is archived). Populated by `POST /api/jobs/compact` — vacancies matching the compact criteria are moved here instead of deleted. Hibernate `ddl-auto: update` creates this table automatically on startup. `archived_at` is queried by `ArchivedJobPostingRepository.findJobIdsArchivedSince` to tell Android sync which jobIds to delete from its local mirror (see Sync API). Rows archived before this column existed are backfilled to `NOW()` on startup by `ArchivedVacancyBackfillRunner` (`ApplicationRunner`, idempotent — only touches rows still NULL) — without it those pre-existing rows would never be reported to Android and would stay stuck there permanently.

Associated collection tables:
- `archived_vacancy_skills` — same structure as `vacancy_skills` but FK references `archived_vacancies.id`
- `archived_vacancy_locations` — same structure as `vacancy_locations` but FK references `archived_vacancies.id`

### `vacancy_skills` (one-to-many with `job_postings`)
| Column | Type | Notes |
|---|---|---|
| job_id | BIGINT (FK) | Foreign key → job_postings.id |
| skill | VARCHAR(500) | A single skill token (e.g. `java`, `spring`, `docker:nth`) |

Each job can have multiple skills stored as separate rows. `@ElementCollection(fetch = EAGER)` in `JobPosting` entity (field `skillList`); `@CollectionTable(name="vacancy_skills", joinColumns=@JoinColumn(name="job_id"))` — `job_id` here is BIGINT referencing `job_postings.id` (the surrogate PK). Skills may include a `:nth` suffix (NoFluffJobs nice-to-have tiles) — stripped for display, stored as-is for filtering. `JobPosting.getSkills()` returns a comma-joined string for backward-compatible JSON/Thymeleaf usage; `setSkills(String csv)` parses CSV into the list.

### `vacancy_locations` (one-to-many with `job_postings`)
| Column | Type | Notes |
|---|---|---|
| job_id | BIGINT (FK) | Foreign key → job_postings.id |
| location | VARCHAR(500) | A single location token (e.g. "Warsaw", "Remote") |

Each job can have multiple location tokens stored as separate rows. @ElementCollection(fetch = EAGER) in JobPosting entity. Managed automatically by Hibernate. Eager fetch is safe because locations collection is typically small (1–5 tokens per job).

### `js_properties`
| Column | Type | Notes |
|---|---|---|
| key | VARCHAR (PK) | |
| value | TEXT | |

**Known keys:**
- `active_vacancies_filter` — last keyword used in the /vacancies search box (persisted across sessions)
- `filter_popup_titles`, `filter_popup_skills`, `filter_popup_companies`, `filter_popup_locations` — JSON `{x,y,w,h}` geometry for each filter popup; written by `PUT /api/properties/kv/{key}`, read on page load
- `search_divider_width` — pixel width of the keyword search input group (draggable divider position); integer stored as string; written by `PUT /api/properties/kv/search_divider_width`, read on page load; default 200 px
- `compact_days` — last value used in the Compact Vacancies numeric input
- `scraper_cookie:<scraper_name>` — session cookie string for scrapers that require auth (e.g. `scraper_cookie:indeed`); written by `PlaywrightCookieService` after interactive Playwright login; read by the scraper on every run; cleared (empty value) on detected auth failure before re-acquisition; integer stored as string; written by `POST /api/jobs/compact`, read on page load via Thymeleaf model attribute `compactDays`; default 10
- `candidate_profile_text` — free-text candidate profile (experience, target role, preferences); written/read via `GET/PUT /api/profile`
- `candidate_skills` — comma-separated list of the candidate's own skills; written/read via `GET/PUT /api/profile`; compared against active-vacancy skill tokens by `SkillGapService` (`GET /api/skills/gap`)
- `cv_key_points` — free-text key points extracted from the candidate's CV; written/read via `GET/PUT /api/cv`
- `llm_active_provider` — which `LlmProvider` (`GEMINI`/`OLLAMA`) `RateLimiterService.getEngine()` returns for `CvMatchService` to call; written/read via `PUT/GET /api/llm-config/active` (the `/vacancies` dropdown and the "Сделать активной" button on each `/llm-config` tab both write this); defaults to `GEMINI` if absent/unrecognized
- `gemini_api_key` — Gemini API key; written/read via `GET/PUT /api/llm-config/GEMINI`; independent of the `translate.api-key`/`translate.model` used by `/api/translate`
- `gemini_models` — comma-separated ordered list of chosen Gemini models for CV-match, heaviest first / lightest last (set by check order on `/llm-config`); written/read via `GET/PUT /api/llm-config/GEMINI`; each entry may carry the `models/` prefix from Gemini's `models.list`, stripped by `LLMGeminiEngine.configuredModels()` before building the `generateContent` URL
- `gemini_all_models_exhausted_wait_hours` — hours `LLMGeminiEngine` blocks new CV-match work once every configured model (heaviest-to-lightest, then one final probe back on the heaviest) has hit `gemini_quota_max_attempts` on a 429 — see `gemini_quota_exhausted_until_millis`; written/read via `PUT/GET /api/llm-config/GEMINI/rate-limit`; defaults to 6 if absent/invalid
- `gemini_quota_exhausted_until_millis` — persisted *state*, not a user-editable setting: epoch millis until which `LLMGeminiEngine.isQuotaExhausted()` holds, set by `onAllModelsExhausted` when the heaviest-model final probe (after every model has separately been exhausted) still 429s. While it holds (and Gemini is the active provider), `CvMatchService.enqueue` refuses new work, its worker leaves queued rows untouched, and a red banner shows on `/vacancies` (`GET /api/jobs/cv-match/rate-limit-status`, which delegates through `RateLimiterService` to whichever engine is active). Survives a restart; absent/unparseable reads as 0 (never exhausted). Ollama has no equivalent — `LLMAbstractEngine`'s default `isQuotaExhausted()` always reports `false`
- `gemini_rate_limit_interval_secs` — seconds `LLMGeminiEngine` waits between consecutive Gemini calls, shared with `RateLimiterService`'s translate/verify-key `configLane` (one setting governs the whole Gemini key regardless of which lane/engine is calling); written/read via `PUT/GET /api/llm-config/GEMINI/rate-limit`; defaults to 60 if absent/invalid
- `gemini_quota_max_attempts` — on `RateLimiterService`'s persisted (translate/verify-key) lane: max attempts (initial call + retries) before giving up and marking the request FAILED. On `LLMGeminiEngine`'s CV-match cascade: max attempts on the *current* model before stepping down to the next lighter one (see `gemini_models`); the final heaviest-model probe after the lightest is exhausted is always exactly 1 attempt regardless of this setting. Written/read via `PUT/GET /api/llm-config/GEMINI/rate-limit`; defaults to 10 if absent/invalid
- `ollama_base_url` — base URL of the locally-running Ollama instance (e.g. `http://localhost:11434`); written/read via `GET/PUT /api/llm-config/OLLAMA`; defaults to `http://localhost:11434` if absent/blank
- `ollama_models` — comma-separated ordered list of chosen Ollama models for CV-match, heaviest first / lightest last (same cascade convention as `gemini_models`, though "heaviest" here just means "tried first"); written/read via `GET/PUT /api/llm-config/OLLAMA`
- `ollama_rate_limit_interval_secs` — seconds `LLMOllamaEngine` waits between consecutive calls to the local instance; written/read via `PUT/GET /api/llm-config/OLLAMA/rate-limit`; defaults to 2 if absent/invalid
- `ollama_max_attempts` — max attempts on the current model (connection failure/timeout/500 "model loading") before stepping down to the next configured one; written/read via `PUT/GET /api/llm-config/OLLAMA/rate-limit`; defaults to 3 if absent/invalid
- `ollama_timeout_secs` — connect/read timeout (seconds) for a single Ollama call — local inference, especially on CPU, can run far longer than a typical Gemini call; written/read via `PUT/GET /api/llm-config/OLLAMA/rate-limit`; defaults to 120 if absent/invalid
- `cv_match_prompt` — prompt template used by `CvMatchService` to ask Gemini for a CV-match score; written/read via `GET/PUT /api/cv-match-settings`; defaults to `CvMatchService.DEFAULT_PROMPT` if absent; editable on `/cv`, below the CV key points textarea
- `cv_match_threshold_green`, `cv_match_threshold_yellow_low`, `cv_match_threshold_yellow_high` — score-button color thresholds (defaults 80/40/60 — green if `score > green`, yellow if `yellowLow < score < yellowHigh`, red otherwise); written/read via `GET/PUT /api/cv-match-settings`; also mirrored to the Android app on every sync (see Sync API)
- `parse_score_enabled` — "Parse score" toggle state on `/vacancies` (navbar, left of "Search Vacancies"); `"false"` disables, anything else (including absent) is treated as enabled (default on); written/read via `GET/PUT /api/properties/kv/parse_score_enabled`; read by `JobApiController` on each `POST /api/jobs/search` to decide whether to auto-enqueue CV-match scoring for newly-found preferred-matching vacancies
- `hide_applied_deleted` — "Hide applied & deleted" toggle state on `/vacancies` (next to the Temporary filters toggle); `"true"` hides rows with `appliedAt` set or `dismissed = true` from the table, absent/anything else = off (default off); written/read via `GET/PUT /api/properties/kv/hide_applied_deleted`; read fresh by `VacanciesController` on every `/vacancies` and `/api/vacancies/page` request (see `VacancySpecService.hideAppliedAndDismissed()`)

### `cv_match_queue`
| Column | Type | Notes |
|---|---|---|
| job_id | VARCHAR PK | `job_postings.job_id` of a vacancy queued for CV-match scoring |
| requested_at | TIMESTAMP | When the row was enqueued; `CvMatchService`'s worker drains oldest-first |

One row per queued-but-unscored request; deleted once `CvMatchService` finishes processing it (success or failure). `GET /api/jobs/cv-match/queue` exposes the current set of queued jobIds, polled by the frontend to drive the hourglass icon on the score button.

### `gemini_request_queue`
| Column | Type | Notes |
|---|---|---|
| id | VARCHAR PK | Random UUID, generated on enqueue; returned to the caller as the poll id |
| request_type | VARCHAR | `TRANSLATE` or `VERIFY_KEY` (see `RateLimiterService.RequestType`) |
| payload | TEXT | JSON-serialized `Map<String,String>` of the request's inputs (e.g. `text`+`promptKey`, or `apiKey`) |
| requested_at | TIMESTAMP | When the row was enqueued; `RateLimiterService` drains oldest-first |

Durable backing store for `RateLimiterService`'s persisted request queue (translate + Gemini-key-verify; CV-match has its own separate `cv_match_queue` above). A row exists from enqueue until the request finally finishes — success or a non-quota-exceeded failure — mirroring `cv_match_queue`'s own remove-in-a-`finally`-block lifecycle; it is deliberately *not* removed at dequeue time, because a request that hits Gemini's quota-exceeded (429) response is retried in place with exponential backoff (see `RateLimiterService`'s quota-exceeded backoff, up to a 5h cap) and can stay "in progress" for hours. On startup, `RateLimiterService.rehydrateOnStartup()` (an `ApplicationReadyEvent` listener) reloads any rows left over from an unclean shutdown back into the in-memory FIFO — including ones that were mid-backoff-retry — so a request queued (or still retrying) right before a restart still eventually runs; the backoff itself restarts from the configured base interval, since it's tracked only in memory. The eventual result (or error) is kept only in an in-memory, TTL-evicted cache (`RateLimiterService.pollResult`) — not persisted, since the original HTTP request/browser tab waiting on it doesn't survive a restart either.

### `filter_titles`, `filter_skills`, `filter_locations`, `filter_companies`, `filter_sources`, `filter_actions`

Six dedicated tables (one per filter column), each storing one row per selected value:

| Column | Type | Notes |
|---|---|---|
| value | TEXT PK | a single selected filter value (e.g. one company name, one skill) |
| updated_at | TIMESTAMP | when this row was inserted |
| preferred | BOOLEAN | true if the value was added via the Include button in the modal |

Persists the current state of the per-column dropdown filters on the /vacancies page. Written by `POST /api/properties/filter-state/{name}` when a dropdown has been hidden for 2s without re-opening; writes are skipped if the new comma-joined value list equals the stored one. On page load, if a filter URL param is absent, `VacanciesController` reads the stored rows as defaults (all values joined with `,`). `FilterStateManager` routes reads/writes to the correct table by filter name. On save, rows removed from the selection are deleted; newly added rows are inserted with the provided `preferred` flag; existing rows are left untouched (preserving their own `preferred` flag).

> Note: the legacy `filter_states` table remains in the DB as an orphan after migration and can be dropped manually.

### `search_runs`
| Column | Type | Notes |
|---|---|---|
| id | BIGINT PK (auto) | |
| scraper_name | VARCHAR | e.g. "JustJoinIt", "LinkedIn" |
| run_at | TIMESTAMP | time the search cycle started |
| jobs_fetched | INT | raw jobs returned by this scraper |

### `nofluffjobs_location_map`
| Column | Type | Notes |
|---|---|---|
| url_location | VARCHAR(200) PK | NFJ location slug as it appears in posting ids (e.g. `holy-cross`, `masovian`, `Warszawa`, `Remote`) |
| real_location | VARCHAR(200) | Human-readable location name (e.g. `Świętokrzyskie`, `Mazowieckie`, `Warszawa`, `Remote`) |

Populated on startup by `NoFluffJobsLocationMapInitializer` if empty. Maps voivodeship English slugs to Polish voivodeship names; city slugs are identity mappings. `NoFluffJobsScraperService` loads this table at the start of each scrape, extracts the location slug from each posting's `id` field (stripping trailing numeric disambiguator, then matching the longest known slug), and stores the mapped real location. Unknown slugs trigger a `WARN` log with a prompt to add a row.

### `staging_jobs_<key>` (one per scraper, created at startup via `CREATE TABLE IF NOT EXISTS`)
`<key>` is `JobScraper.getKey()` — `getName()` lowercased with non-alphanumeric runs collapsed to `_` (e.g. `JustJoinIt` → `justjoinit`, `ITDS Polska` → `itds_polska`).

| Column | Type | Notes |
|---|---|---|
| job_id | VARCHAR(255) PK | |
| title, company, location, source, salary | VARCHAR | |
| url | VARCHAR(1000) | |
| skills | VARCHAR(2000) | |
| description | TEXT | |
| discovered_at | TIMESTAMP | |

Holds raw fetched rows between fan-out and drain. Conflict-on-PK uses Postgres `ON CONFLICT DO NOTHING` (so a re-run that re-fetches the same job_id is a no-op). Truncated after a successful drain; surviving rows surface in the `/api/jobs/unprocessed` indicator.

### `notes`
| Column | Type | Notes |
|---|---|---|
| id | BIGINT PK (auto) | |
| text | TEXT | note content |
| width | INT | last textarea width in px (nullable) |
| height | INT | last textarea height in px (nullable) |
| created_at | TIMESTAMP | creation time (used for ordering, newest first) |
| updated_at | TIMESTAMP | last modification time; set on create and update; used for sync conflict resolution (Android wins if its updatedAt is newer than webapp's) |
| android_id | VARCHAR(36) | UUID assigned by Android when a note is created on the device; used to deduplicate on first sync and to correlate Android-created notes with their webapp id |

## Data Flow

### Search Cycle (parallel scrapers → staging → drain)
```
POST /api/jobs/search  (manual)
  or @Scheduled(fixed-delay)  (legacy automatic)
  or autoCheckAndRunIfNeeded() (auto-check every 30 min, runs only if last run > 2 hours ago)
    └── JobSearchAgentService.runSearch()
            ├── FAN-OUT (parallel, ExecutorService, pool = #scrapers)
            │     for each scraper, in its own thread:
            │       ├── StagingJobRepository.count(key)        → log leftover rows from previous (crashed) cycle
            │       ├── scraper.fetchJobs()                     → raw List<JobPosting>
            │       ├── SearchRunRepository.save()              → log scraper_name, run_at, jobs_fetched
            │       └── StagingJobRepository.insertAll(key,…)   → INSERT … ON CONFLICT DO NOTHING into staging_jobs_<key>
            ├── CompletableFuture.allOf(…).join()  — wait for every scraper
            ├── DRAIN (sequential)
            │     for each scraper:
            │       ├── StagingJobRepository.readAll(key)       → List<JobPosting>
            │       ├── JobPostingRepository.findExistingIds() + ArchivedJobPostingRepository.findExistingIds()
            │       │                                               → combined dedup: skip job_id already in job_postings OR archived_vacancies
            │       ├── JobPostingRepository.findPrimaryId()     → cross-source dedup (title+company)
            │       ├── JobPostingRepository.save()              → persist new (with duplicateOf if detected)
            │       ├── TelegramNotificationService               → send HTML message
            │       └── StagingJobRepository.truncate(key)        → DELETE FROM staging_jobs_<key>
            └── CLEANUP (manual only, if cleanup.enabled=true)
                  JobPostingRepository.deleteOlderThan(NOW - retentionDays)
                    → CTE deletes vacancy_skills + vacancy_locations + job_postings atomically
```
Crash recovery: if the drain phase dies, rows stay in staging — the next cycle's fan-out logs the leftover count and the drain re-runs over them.

### Vacancies Page
```
GET /vacancies?keyword=java&page=0
              &actions=apply           # see actions-param rules below
    └── VacanciesController
            ├── keyword present → save to js_properties(active_vacancies_filter)
            ├── keyword absent  → load from js_properties, or ""
            ├── JPA Specification (keyword LIKE title)
            ├── JPA Specification (location filter): a vacancy is excluded only if ALL its location tokens are in the excluded set. Uses Criteria API subqueries on the `vacancy_locations` collection: shows job if it has no locations OR at least one location is NOT in the excluded set.
            ├── JPA Specification (company  NOT IN selectedCompanies)
            ├── JPA Specification (source   IN selectedSources)
            ├── JPA Specification (title LIKE %titleFilter% per included title — OR; NOT LIKE per excluded title — AND)
            ├── JPA Specification (skills column LIKE %,skill,% per selected skill — OR; preferred items excluded from WHERE)
            ├── JPA Specification (preferred boost): sorting via CASE statement:
            │     - Block 0: manually marked (pinned) — wins over everything else, including applied/dismissed
            │     - Block 1: fresh active (discovered ≤ 2 days) + matches preferred filter
            │     - Block 2: fresh active (discovered ≤ 2 days), no preferred match
            │     - Block 3: old active + matches preferred filter (company/location/title/skill)
            │     - Block 4: old active, doesn't match any preferred filter
            │     - Block 5: applied/dismissed items
            │     Within each block, secondary sort by discoveredAt DESC (newest first)
            │     Boost activates (`hasBoost`) whenever a preferred filter is selected OR at least
            │     one vacancy anywhere is marked (`JobPostingManager.existsMarked()`) — otherwise
            │     falls back to a flat `discoveredAt DESC` as before, so marking a single vacancy
            │     switches the whole table over to block-based ordering, same as selecting a
            │     preferred filter already does today.
            ├── JPA Specification (actions): if "apply" not in selectedActions → exclude applied=true;
            │     if "delete" not in selectedActions → exclude dismissed=true.
            │     Param parsing (VacancySpecService.resolveActions):
            │       missing param      → default {apply, delete} (all rows visible)
            │       actions=none        → empty selection (hide both applied AND dismissed → only "active" rows)
            │       actions=apply[&actions=delete] → listed values verbatim
            ├── Facet options (allLocations / allCompanies / allSources / allSkills): derived
            │   from the base spec (keyword only) so each dropdown's option
            │   list does NOT collapse when the user toggles another column's filter
            └── Page<JobPosting> → Thymeleaf → vacancies.html
```

## Scrapers

| Scraper | Source | Mechanism | Config |
|---|---|---|---|
| `JustJoinItScraperService` | justjoin.it | Internal candidate API (`/api/candidate-api/offers`), cursor pagination, up to 1000 items, category=java. Skills and languages extracted with proficiency levels in format `skill:level` or `language:level` (e.g. `java:advanced, spring:intermediate, polish:b1, english:c1`); each item+level combo is treated as distinct for filtering. Location: if `workplaceType=remote` and city is present, stored as both `"Remote"` and `city` tokens; if no city, stored as `"Remote"` only; otherwise just the city name. Description ← `body` field (HTML), set in the shared `parseOffer()` — populated both on initial scrape and on single-job refresh (until 2026-07-09 this field was never read, so every pre-existing JustJoinIt row had `description IS NULL`; those rows only get backfilled by a subsequent single-job refresh, not automatically). **Single-job refresh** (`fetchSingleJob`): calls `/api/candidate-api/offers/{slug}` (slug extracted from URL), which returns the offer object at root level; result passed through `parseOffer()`. | `scrapers.justjoinit.enabled` |
| `LinkedInScraperService` | linkedin.com | Guest jobs API (no auth), URLs from config. Extracts `<time datetime="YYYY-MM-DD">` from each card; the element's text (e.g. `2 weeks ago`) is stored as `posted_at_label`. If `maxAgeDays > 0`, cards older than the threshold are skipped before the expensive per-job description fetch. **Single-job refresh** (`fetchSingleJob`): fetches the job detail page, extracts description (`div.show-more-less-html__markup` / `div.description__text`), posted label (`time[datetime]` text → `span[class*=posted-time-ago]` fallback), and title (`h1`). | `scrapers.linkedin.enabled`, `scrapers.linkedin.urls[]`, `scrapers.linkedin.max-age-days` (0 = disabled) |
| `RocketJobsScraperService` | rocketjobs.pl | Public Next.js proxy (`/api/candidate-api/offers`, cursor pagination). The list endpoint does not include a description field, so `description` is always NULL on initial scrape — only populated via single-job refresh. **Single-job refresh** (`fetchSingleJob`): slug extracted from URL (`/oferta-pracy/{slug}`), calls `/api/candidate-api/offers/{slug}` (returns the offer object at root, keyed `id` instead of the list's `guid`), result passed through the shared `parseOffer()` which reads `body` as `description`. | `scrapers.rocketjobs.enabled` |
| `NoFluffJobsScraperService` | nofluffjobs.com | `POST /api/search/posting` with query params (`limit`, `salaryCurrency`, `salaryPeriod`, `region`) in the URL and a JSON body `{"page":N,"criteriaSearch":{...}}`. Config URL may include criteria params (`requirement`, `category`, `seniority`, `employment`, `keyword`) which are extracted from the URL, stripped from the query string, and placed into `criteriaSearch` in the body. Paginates by incrementing `page` in the body; stops when `postings` is empty or `page*limit >= totalCount`. Skills from `tiles.values[]`: `type=requirement` tiles → stored as-is; `type=nice_to_have` / `type=nice-to-have` tiles → stored with `:nth` suffix (e.g. `docker:nth`); `type=jobLanguage` tiles → language code mapped via `JOB_LANGUAGE_MAP` (e.g. `en` → `english`); `type=category` → ignored; other unknown types → WARN log. SSR page fallback (when tiles absent): `requirements.musts` → skills as-is; `requirements.nices` → `:nth` suffix; `requirements.languages` → language code mapped via `JOB_LANGUAGE_MAP`. Final fallback: `technology` field. Description ← `details.description` (offer intro/tasks HTML) + `specs.dailyTasks[]` (rendered as an inline `<ul>`) + `requirements.description` (requirements/nice-to-have HTML), concatenated in `parseDescription()`; none of these three fields are present on the batch listing payload (only `tiles`), so `description` is always NULL on initial scrape — only populated via single-job refresh (until 2026-07-10 `parsePosting()` didn't map a description at all, so every pre-existing NoFluffJobs row had `description IS NULL` even after refresh; those rows only get backfilled by a subsequent single-job refresh, not automatically). **Location**: NFJ publishes each job once per location with a unique posting id and URL (e.g. `java-developer-company-masovian-3`). The location slug is extracted from the posting `id` by stripping the trailing numeric disambiguator and matching the longest known slug from `nofluffjobs_location_map`. Matching is diacritics-insensitive and case-insensitive (`Normalizer.NFD` + strip combining marks + lowercase) so that web-page-sourced ids (e.g. `krakow`) match map entries with diacritics (e.g. `Kraków`). Unknown slugs log a WARN. Company name from `name` field; URL slug from `url` field. **Single-job refresh** (`fetchSingleJob`): fetches the vacancy web page via Jsoup, parses the Angular Universal SSR transfer state from `<script id="serverApp-state">` (JSON, may be URL-encoded), locates the entry whose key starts with `/posting/`, unwraps the `body` field if present, and feeds the result to `parsePosting()`. | `scrapers.nofluffjobs.enabled`, `scrapers.nofluffjobs.urls[]` |
| `StartupJobsScraperService` | startup.jobs | URL-based, query derived from URL path | `scrapers.startupjobs.enabled`, `scrapers.startupjobs.urls[]` |
| `ItdsPolskaScraperService` | itds.pl | First page server-rendered (Jsoup); subsequent pages via `POST /wp-admin/admin-ajax.php?action=load_more_jobs&nonce=<from WP_DATA>&paged=N` returning JSON `{data.html}` with the same card markup. Company is always `"ITDS"` (agency name — end client not exposed in listings). | `scrapers.itds-polska.enabled` |
| `InhireScraperService` | inhire.io (inhire.pl) | Undocumented JSON API: `POST /getAllOffersNonAuth` with body `{page, salary, salary_currency, dont_show_offers_without_salary}`. Returns `{result:"ok", response:[...]}` with 50 offers per page. Stops when `response` is empty. Individual offer URL: `https://inhire.io/praca/{offerAdditionalFields.rp_url}`. Roles extracted from `roles` field (array of strings or comma-separated text); stored with `:role` suffix in `vacancy_skills` (e.g. `HR:role`). **Single-job refresh** (`fetchSingleJob`): InHire is a client-side Angular SPA (no SSR), so HTML parsing is not viable. Instead iterates `POST /getAllOffersNonAuth` pages until an offer with matching `recruitment_process_id` is found; passes it through `parseOffer()`. Returns `Optional.empty()` if the offer is no longer in active listings. | `scrapers.inhire.enabled` |
| `BulldogJobScraperService` | bulldogjob.pl | Jsoup HTML parsing. Configured URLs must end with `page,` — page number is appended (e.g. `page,1`). Job cards selected via `a[class*=JobListItem_item]` (Next.js CSS module class). Title from `<h3>`, company from `<img alt>`, salary detected by "PLN" in text, skills/location via partial CSS class matching (`location`, `city`, `skill`, `tag`, `tech`). Stops when no cards are found or IDs repeat. **Single-job refresh** (`fetchSingleJob`): fetches the vacancy detail page. Primary path: parses `<script id="__NEXT_DATA__">` (Next.js SSR data); walks `props.pageProps.{offer|job|posting|vacancy|data}` and one level deeper (e.g. `data.job`) to find the offer object. BulldogJob-specific field mapping: title ← `position`; company ← `company.name`; locations ← `locations[].location.cityPl` (two levels deep); skills ← `technologyTags[]` (string array), fallback to `roles[]` when empty; salary ← first non-null of `employmentSalary`/`b2bSalary`/`otherSalary` objects `{from, to, currency}`. HTML fallback (if no `__NEXT_DATA__` offer found): title from `<h1>`, company from first `<img[class*=logo][alt]>`, location from Tailwind label "Location" or "Lokalizacja" → sibling `<div>`, skills from labeled sections "Technologies"/"Skills"/"Requirements"/"Technologie"/"Wymagania"/"Wymagania techniczne"/"Umiejętności", salary from PLN+digit scan. Logs WARN when key data is missing. | `scrapers.bulldogjob.enabled`, `scrapers.bulldogjob.urls[]` |
| `RemotiveScraperService` | remotive.com | Public JSON API (`GET /api/remote-jobs`). Each configured URL is fetched once — the API returns all matching jobs in a single response (no pagination). Jobs deduplicated by numeric `id` across URLs. Field mapping: `id` → `jobId` suffix, `company_name` → company, `tags[]` → skills (CSV join), `candidate_required_location` → single location token (falls back to `"Remote"` when blank — all Remotive jobs are remote), `salary` → salary string (null when blank), `description` → HTML description stored as-is, `job_type` → `job_postings.job_type` mapped to `JobType` enum: `full_time` → `VACANCY`, `contract`/`freelance` → `TASK`. | `scrapers.remotive.enabled`, `scrapers.remotive.urls[]` |
| `DouScraperService` | dou.eu | Server-rendered HTML (Ruby on Rails + Hotwired Turbo): fetches `/jobs?page=N` with Jsoup, parses `article.job-card` cards. Title from `h2.card__title a`; company from `a[href*="/companies/"]`; skills = category tag texts (`div.tag_btn a[href*="categories"]`); location = `["Remote"]` if any tag `href*="remote"` is present, else empty. Numeric job ID extracted from `/jobs/{id}` href → jobId prefix `dou-`. Stops when no cards found or IDs repeat. **Single-job refresh** (`fetchSingleJob`): fetches the vacancy detail page; title from `h1.job--title`; locations from `div.company--sub-title` text (after stripping the location-pointer icon, comma-split). | `scrapers.dou.enabled`, `scrapers.dou.urls[]` |
| `IndeedScraperService` | indeed.com | Server-rendered HTML: fetches configured search URLs, paginates via `?start=N` offset (10 results/page, up to 5 pages). **Cookie lifecycle** (priority order): (1) `js_properties` key `scraper_cookie:indeed` — automatically persisted after Playwright login; (2) `scrapers.indeed.cookie` in `application.yml` — manual seed; (3) `PlaywrightCookieService` — opens headed Chromium for interactive login, stores captured cookies back in `js_properties`. Auth failure detection: checks final URL post-redirect for `secure.indeed.com`/`/auth`/`/login` patterns, and catches HTTP 403; also detects inline auth walls by scanning body text. On auth failure: clears stale cookie, re-acquires via Playwright, retries the page once; if second attempt also fails, stops that URL. Card selector: `div[data-jk]` (modern), fallback `div.job_seen_beacon, div.jobsearch-SerpJobCard` (older). Job key `jk` from `data-jk` attribute or regex `[?&]jk=...` from link href. Title from `h2.jobTitle span`; company from `[data-testid="company-name"]` → `.companyName`; location from `[data-testid="text-location"]` → `.companyLocation`; salary from `[class*=salary-snippet]`. Canonical URL: `https://www.indeed.com/viewjob?jk={jk}`. jobId prefix `indeed-`. | `scrapers.indeed.enabled`, `scrapers.indeed.cookie`, `scrapers.indeed.urls[]` |
| `InGameJobScraperService` | ingamejob.com | Server-rendered HTML (Laravel/PHP): fetches `/en/jobs?page=N` with Jsoup, parses `.employer-job-listing-single` cards. Title from `h5 a`, company from `p strong` (text node after building-icon), location from `la-map-marker` icon paragraph (comma-split via `LocationParser`), salary from `la-money` icon paragraph (`null` when "Negotiable"), skills = experience level (`la-area-chart`) + employment type (`la-briefcase`) joined as tags. Slug extracted from `/en/job/{slug}` href → jobId prefix `ingamejob-`. Stops when no cards found or IDs repeat across pages. Listing cards carry no description, so `description` is always NULL on initial scrape — only populated via single-job refresh. **Single-job refresh** (`fetchSingleJob`): fetches the vacancy detail page; title from `h1.text-success`, company from `a.job-view-lead-position-box`, location/salary/level/employment-type via the same icon-paragraph pattern as listing cards; `description` built by concatenating every `.job-view-single-section` block inside `div.job-view-container` (heading + body text, sections joined with blank lines). | `scrapers.ingamejob.enabled`, `scrapers.ingamejob.urls[]` |
| `SolidJobsScraperService` | solid.jobs | Angular SSR HTML page: fetches each configured URL with Jsoup, parses `<script id="ng-state" type="application/json">` (Angular Universal transfer state), extracts the embedded offers array. Two page layouts supported: `/offers/{division}` (body `b` is a direct array of offers — all division offers in one page load, e.g. 1400+ for `it`); `/praca/{slug}` (body `b` is an object with an `offers` sub-array — category-specific, first 30 offers only). Offers deduplicated by `jobOfferKey` (UUID) across URLs. Field mapping: `jobOfferKey` → jobId suffix; `jobTitle` → title; `companyName` → company; location derived from `remotePossible` + `companyCity` via `LocationNormalizationService` (see `location-normalization` config): normalized "Remote" → ["Remote"] (city omitted); any other canonical key (e.g. "Hybrid") → [key, city]; unrecognized non-blank `remotePossible` values are tracked and reported (see below); blank `remotePossible` → [city]; salary formatted as `{lowerBound}–{upperBound} {currency}/{period} ({employmentType})`; `requiredSkills[].name` → skills (NiceToHave level → `:nth` suffix); URL = `https://solid.jobs/offer/{id}/{jobOfferUrl}`. **Single-job refresh** (`fetchSingleJob`): fetches the vacancy detail page at `/offer/{id}/{slug}`, parses ng-state, locates the entry whose `b` field is an object with `isFound`/`isExpired`/`jobOfferDetails`; extracts `jobOfferDetails` and passes it through `parseOffer()`. | `scrapers.solidjobs.enabled`, `scrapers.solidjobs.urls[]` |
| `JobBoardSpaceScraperService` | jobboard.space | **Playwright headless** (Vite React SPA backed by Firebase Firestore — no SSR content): launches headless Chromium, navigates to the configured `/jobs` URL, waits up to 35 s for Firebase to load and React to render job cards (`a[href*="/jobs/oferta/"]`). After load, scrolls to the bottom 5× (800 ms each) to trigger any infinite-scroll. Extracts all job data via `page.evaluate()`: walks the DOM, finds card containers anchored by the job link, collects text nodes. Subtitle format from the React component: `"{companyName} - {city} - {workMode}"` (workMode mapped to "Remote"/"Hybrid"/"Office" in English or Polish equivalents). Salary parsed by regex `\d+\s*[–-]\s*\d+\s*(PLN\|EUR\|USD)`. Short text fragments not matching known badge labels (contract type, experience level, action buttons) are stored as skills/tags. Job UUID extracted from the `/jobs/oferta/{UUID}/{slug}` href → jobId prefix `jobboardspace-`. Multiple configured URLs are scraped in sequence; jobs are deduplicated by jobId across URLs. | `scrapers.jobboardspace.enabled`, `scrapers.jobboardspace.urls[]` |

## Sync API (port 8765)

Android app communicates on a dedicated secondary Tomcat connector running on port 8765 (configurable via `job-searcher.sync.port`). The `SyncPortFilter` (`OncePerRequestFilter`) blocks requests to `/api/sync/*` arriving on the main port 8080, ensuring sync traffic uses only the dedicated port. The Android app scans the local WiFi /24 subnet for port 8765 to discover the webapp automatically.

**Tailscale fallback** (phone away from home, on mobile data): if the subnet scan finds nothing, `SyncManager.syncNow()` falls back to `SyncPreferences.getTailscaleHost()` — a user-entered address (Tailscale IP or MagicDNS hostname), set via a long-press on the sync status text in `MainActivity`, never auto-cleared on failure. Requires Tailscale installed on both the phone and the Docker host running `job_searcher` (port 8765 is already bound to `0.0.0.0`, so it's reachable over the `tailscale0` interface with no docker-compose changes). `SyncWorker` only skips ticks on non-WiFi networks when no Tailscale host is configured — otherwise it attempts sync on mobile data too.

| Method | Path | Description |
|---|---|---|
| `GET` | `/api/sync/ping` | Discovery endpoint — returns `{"service":"job-searcher"}`. Android verifies this after TCP connect. |
| `POST` | `/api/sync` | Main sync endpoint. Accepts `SyncRequest` (delta from Android), applies changes, returns `SyncResponse` (delta for Android). |

**`SyncRequest` fields**: `lastSyncAt` (ISO datetime, null for first sync), `vacancyStatusUpdates` (apply/dismiss/recruiter from Android), `filterAdds`, `filterRemoves`, `noteUpserts`, `noteDeletes`, `markedUpdates` (bidirectional marked/unmarked toggles from Android — see Merge rules below).

**`SyncResponse` fields**: `syncedAt` (ISO datetime), `vacancies` (delta: new since lastSyncAt + any with lastModifiedAt > lastSyncAt; full list if lastSyncAt null), `removedJobIds` (jobIds compacted into `archived_vacancies` — see "Compact Vacancies" — since lastSyncAt; empty on first sync, since Android has nothing local yet to prune), `filterEntries` (full current state, webapp authoritative), `notes` (full current list, webapp authoritative), `cvMatchThresholdGreen`/`cvMatchThresholdYellowLow`/`cvMatchThresholdYellowHigh` (webapp's current CV-match color thresholds, from `CvMatchService.getThresholds()` — sent on every sync, not just deltas, so Android always has the latest values even if unchanged).

**Merge rules**:
- Vacancies: new entries always from webapp; status updates (apply/dismiss/recruiter) from Android applied if webapp field not yet set.
- Removed vacancies: `SyncService.buildRemovedJobIds` queries `ArchivedJobPostingRepository.findJobIdsArchivedSince(lastSyncAt)` (backed by `ArchivedJobPosting.archivedAt`, stamped `LocalDateTime.now()` in its constructor when `JobPostingManager.compact()` archives a row); `SyncManager.applyResponse()` on Android runs `vacancyDao().deleteByJobIds(removedJobIds)` to prune them from the local Room mirror. Only covers the "Compact Vacancies" deletion path — the separate `JobSearchAgentService` retention cleanup (`repository.deleteOlderThan`) hard-deletes without archiving, so those rows are **not** currently pruned from Android.
- Filters: same value → webapp wins; Android-only → added to webapp; webapp-only → sent to Android.
- Notes: Android-created (webappId=null) → created in webapp, returned with real id; updates compared by `updatedAt` (Android wins if newer); deletes from Android applied immediately.
- **Marked** (`SyncService.applyMarkedChanges`): unlike apply/dismiss (monotonic, first-write-wins), `marked` is freely toggleable from either side, so it uses the same "newer wins" `updatedAt`-style compare as Notes — each incoming `MarkedUpdateDto.markedAt` is only applied if it's after the webapp row's own `marked_at`. The merged, authoritative `marked`/`markedAt` is then sent back to Android on every sync via `VacancyDto` (same as every other vacancy field), so Android adopts the post-merge value rather than doing its own conflict resolution — mirrors how Notes' merge happens server-side and Android just accepts the resulting list.

### New components for sync
| Component | Location |
|---|---|
| `TomcatSyncConnectorConfig` | `config/` — adds secondary Tomcat connector on sync port |
| `SyncPortFilter` | `config/` — `OncePerRequestFilter`, blocks `/api/sync/*` on port 8080 |
| `SyncController` | `web/` — `/api/sync/ping` + `POST /api/sync` |
| `SyncService` | `service/` — sync business logic (apply deltas, build response) |
| `SyncRequest/Response/VacancyDto/FilterEntryDto/NoteDto/VacancyStatusUpdateDto/MarkedUpdateDto` | `web/sync/` — DTOs. `VacancyDto` carries `cvMatchScore`/`cvMatchMatches`/`cvMatchDifferences`/`cvMatchComputedAt` (read-only from Android's perspective; `SyncService.toVacancyDto` populates them straight from `JobPosting`, no corresponding field exists on `VacancyStatusUpdateDto` — Android cannot push score changes back) plus `marked`/`markedAt` (bidirectional — see Merge rules above). `MarkedUpdateDto` (`jobId`, `marked`, `markedAt`) is the Android→webapp half of the marked toggle, analogous to `NoteDto` rather than `VacancyStatusUpdateDto`. `SyncResponse` also carries `removedJobIds` (`List<String>`, see Merge rules above) and the 3 CV-match threshold ints (read-only, webapp-authoritative — see below). |
| `SyncScheduler` + `SyncWorker` | Android `network/` — WorkManager-based adaptive background sync loop (15 min on WiFi → sync; 30/30/60 min backoff on failure; skips ticks on mobile data unless a Tailscale fallback host is configured — see Tailscale fallback above) |

## REST API

| Method | Path | Description |
|---|---|---|
| `GET` | `/vacancy?id=` | Single vacancy view (used from duplicate links); searches `job_postings` first, then `archived_vacancies` — so duplicate links work for archived vacancies too |
| `POST` | `/api/jobs/search` | Trigger search cycle manually. Returns `{newJobs: N, deletedJobs: N, unknownLocations: [...]}` — `unknownLocations` lists work-mode values not covered by `location-normalization` config; the frontend shows a Bootstrap modal if the list is non-empty. After the scrape, physically deletes all `job_postings` (+ their `vacancy_skills`/`vacancy_locations` rows) older than `job-searcher.cleanup.retention-days` days (if `cleanup.enabled: true`). |
| `GET` | `/api/jobs/unprocessed` | Per-scraper count of rows currently sitting in `staging_jobs_<key>` (non-empty entries only) — used by the UI indicator |
| `GET` | `/api/jobs/last-run` | Timestamp of the most recent `search_runs` entry formatted as `DD/MM-HH:MM`; returns `{}` if no runs recorded yet — used by the UI indicator |
| `GET` | `/api/vacancies/page?page=<int>&keyword=&locations=&companies=&titles=&skills=&sources=&actions=&noFilters=` | Get paginated vacancies as JSON; accepts same filter params as GET /vacancies. `noFilters=true` bypasses all column filters and filter_states DB reads (only keyword applied) — used by `temp-filters.js` to fetch all vacancies for the temporary-filters overlay. Returns `{jobs: {content, number, size, totalElements, totalPages}, facets: {locations:[], companies:[], skills:[], sources:[]}, preferredHighlightJobIds: [...], preferredTitleJobIds: [...], excludedLocationNames: [...]}`. `facets` is always empty (facet queries are skipped — the JS client does not use them; dropdown option lists are populated server-side on full page load only). `preferredHighlightJobIds` is an array of job IDs that match an include filter AND `ageDays ≤ 3`; empty array when `noFilters=true`. `preferredTitleJobIds` is an array of job IDs whose title LIKE-matches any preferred title filter (no age constraint) — used to color the title pill light green; empty array when `noFilters=true`. `excludedLocationNames` lists the non-preferred excluded location tokens (used by JS to render partially-excluded compound locations in light red). |
| `GET` | `/api/jobs/new-count?since=<ms>&keyword=&locations=&companies=&skills=&sources=&actions=` | Count new jobs (discoveredAt ≥ since) matching current filter (`actions` follows the same parsing rules as the /vacancies page) |
| `PATCH` | `/api/jobs/recruiter?jobId=` | Update recruiter field |
| `PATCH` | `/api/jobs/apply?jobId=` | Mark job as applied — sets `applied_at = NOW()` |
| `POST` | `/api/jobs/dismiss?jobId=` | Mark job as dismissed |
| `PATCH` | `/api/jobs/marked?jobId=&marked=` | Toggle the manual "pin" flag — sets `marked` + stamps `marked_at`/`last_modified_at`. Unlike apply/dismiss, freely reversible from either the webapp or Android; see `job_postings.marked` and Sync API merge rules |
| `POST` | `/api/jobs/compact?days=N` | Move all job postings with `discovered_at` older than N days into `archived_vacancies`. Saves `N` to `js_properties` under key `compact_days`. Returns `{archived: N}`. |
| `POST` | `/api/jobs/refresh?jobId=&url=` | Re-fetch a single vacancy by URL via `JobScraper.fetchSingleJob(jobId, url)` and UPDATE the existing record in-place. Updated fields: title, url (always); company/salary/skills/locations/description/postedAtLabel updated only if fresh value is non-null/non-empty (prevents clearing data when scraper returns partial results). Preserves: id, jobId, applied, dismissed, recruiter, discoveredAt, notified, duplicateOf. Returns the full updated `JobPosting` JSON; 404 if not found in DB; 501 if scraper doesn't support single-job fetch. Currently implemented for `JustJoinItScraperService` (API), `NoFluffJobsScraperService` (page scraping), `LinkedInScraperService` (page scraping), `SolidJobsScraperService` (page scraping), `DouScraperService` (page scraping), and `RocketJobsScraperService` (API). |
| `GET` | `/api/properties/kv/{key}` | Get a raw `js_properties` entry as `{value}`; key must start with `filter_popup_` |
| `PUT` | `/api/properties/kv/{key}` | Upsert a raw `js_properties` entry (body `{value}`); key must start with `filter_popup_` |
| `GET` | `/api/properties/filter-state/{name}` | Get stored filter values for a column as `[{value, preferred}]` (name ∈ `companies`/`locations`/`sources`/`titles`/`skills`/`actions`) |
| `POST` | `/api/properties/filter-state/{name}` | Upsert a single filter value (body `{value, preferred}`); empty value clears all rows for that filter |
| `DELETE` | `/api/properties/filter-state/{name}/{value}` | Delete a single filter value row |
| `DELETE` | `/api/properties/filter-states` | Delete all filter rows across all filter types. (The "Сбросить фильтры" button that previously called this endpoint has been removed from the UI.) |
| `GET` | `/api/notes` | Get all notes (newest first) |
| `POST` | `/api/notes` | Create note (body: `{text, width, height}`) |
| `PUT` | `/api/notes/{id}` | Update note text and dimensions |
| `DELETE` | `/api/notes/{id}` | Delete note |
| `GET` | `/api/translate/prompts` | List available translation prompts `[{key, label}]` |
| `POST` | `/api/translate` | Validates then enqueues a translation via `RateLimiterService.enqueuePersisted` (body: `{text, promptKey}`) → `202 {id}`, or `400`/`500` on validation errors (empty text, unknown promptKey, no API key configured). Does not block on the Gemini call. |
| `GET` | `/api/translate/{id}` | Poll a translate request → `{status: 'PENDING'\|'DONE'\|'FAILED', result?, error?}` |
| `GET` | `/profile` | Candidate profile page (Thymeleaf) — profile text + skills editor, skill-gap table |
| `GET` | `/api/profile` | Get candidate profile → `{profileText, skills}` (from `js_properties`) |
| `PUT` | `/api/profile` | Save candidate profile (body: `{profileText, skills}`), 204 |
| `GET` | `/api/skills/gap` | Skill-gap report → `{missing: [{skill, count}], covered: [{skill, count}]}` — skill demand across non-dismissed `job_postings`, normalized (suffix-stripped, lowercased) and diffed against `candidate_skills`, sorted by count desc via `SkillGapService` |
| `GET` | `/analytics` | Analytics page (Thymeleaf) — skill-frequency table with a 1-day/3-day toggle |
| `GET` | `/api/analytics/skills?days=` | Skill-frequency report → `{skills: [{skill, count}], days}` — skill demand across ALL `job_postings` (regardless of applied/dismissed) with `discovered_at >= now - days`, normalized (suffix-stripped, lowercased) via `SkillGapService.frequency()`, sorted by count desc; `days` defaults to 1 |
| `GET` | `/cv` | Key Points from CV page (Thymeleaf) — CV key points textarea + Save; below it, the CV-match prompt textarea + red/yellow/green threshold inputs + Save |
| `GET` | `/api/cv` | Get CV key points → `{text}` (from `js_properties` key `cv_key_points`) |
| `PUT` | `/api/cv` | Save CV key points (body: `{text}`), 204 |
| `GET` | `/api/cv-match-settings` | Get CV-match scoring settings → `{prompt, thresholdGreen, thresholdYellowLow, thresholdYellowHigh}` |
| `PUT` | `/api/cv-match-settings` | Save CV-match scoring settings (body: same shape), 204 |
| `POST` | `/api/jobs/cv-match?jobId=` | Fire-and-forget: enqueues a CV-match scoring request (`CvMatchService.enqueue`) → `{queued: true}`; 404 only if jobId doesn't exist. The refresh-before-score fetch (same scraper mechanism as `/api/jobs/refresh`) happens later, asynchronously, inside `CvMatchService`'s queue worker — never on this request thread, so a flaky/slow external fetch or a vacancy with no scrapable text never surfaces as an error here; it just results in the job staying unscored |
| `GET` | `/api/jobs/cv-match/queue` | All currently-queued CV-match requests, oldest/next-to-run first → `[{jobId, position, etaSeconds}, ...]` — polled by the frontend to update the hourglass icon and its tooltip |
| `PUT` | `/api/jobs/cv-match/queue/paused` | Body `{paused}` → `CvMatchService.setPaused`, 204. Pausing leaves queued rows untouched; nothing is dequeued/processed until resumed |
| `DELETE` | `/api/jobs/cv-match/queue` | Wipes every pending row via `CvMatchService.clearQueue()`, 204. A computation already in flight finishes normally — only the backlog behind it is dropped. Distinct from `DELETE /api/jobs/cv-match?jobId=` (single-job score clear) |
| `GET` | `/api/jobs/cv-match?jobId=` | One job's CV-match state → `{score, matches: [...], differences: [...], queued}` |
| `DELETE` | `/api/jobs/cv-match?jobId=` | Clears a job's CV-match score/matches/differences (and any pending queue row) so it can be rescored, 204 |
| `GET` | `/api/jobs/cv-match/rate-limit-status` | `{exhausted, untilEpochMillis}` — `RateLimiterService.isQuotaExhausted()`/`getQuotaExhaustedUntilMillis()`, which delegate to whichever `LLMAbstractEngine` is active; `untilEpochMillis` is 0 when not exhausted (always the case for Ollama). Polled every 3s by `cv-match.js` on `/vacancies` to show/hide the red `#geminiQuotaExhaustedBanner` alert at the top of the page |
| `GET` | `/llm-config` | LLM config page (Thymeleaf) — one tab per `LlmProvider` (Gemini/Ollama), each with its own API key or base URL input + "Verify" (lists models) + a checkbox per model (check order = cascade order, heaviest first, shown as a numbered badge) + Save, plus a "Сделать активной" button/badge |
| `GET` | `/api/llm-config/status` | Provider-independent status → `{activeProvider, queueSize, effectiveIntervalSecs, quotaExhausted, quotaExhaustedUntilMillis, cvMatchQueue, cvMatchQueueTotal, cvMatchQueuePaused}` — `queueSize`/`effectiveIntervalSecs`/`quotaExhausted`/`quotaExhaustedUntilMillis` are the *active* engine's (`RateLimiterService.getEngine()`); `cvMatchQueue` is the full `CvMatchService.queueSnapshot()`, `cvMatchQueuePaused` is `CvMatchService.isPaused()`; polled every 3s by `llm-config.js` |
| `PUT` | `/api/llm-config/active` | Body `{provider: 'GEMINI'\|'OLLAMA'}` → `RateLimiterService.setActiveProvider`, 204, or `400` on an unrecognized value. Used by both the `/vacancies` dropdown and `/llm-config`'s "Сделать активной" button |
| `GET` | `/api/llm-config/{provider}` | That engine's own config → Gemini: `{hasApiKey, apiKeyMasked, models, allModelsExhaustedWaitHours, ...}`; Ollama: `{baseUrl, models, timeoutSecs, ...}`; both also include `rateLimitIntervalSecs, maxAttempts, effectiveIntervalSecs, isActive` |
| `POST` | `/api/llm-config/{provider}/verify` | Gemini: validates then enqueues via `RateLimiterService.enqueuePersisted` (body: `{apiKey}`) → `202 {id}`, or `400` if the key is empty; does not block. Ollama: body `{baseUrl}`, calls `GET {baseUrl}/api/tags` synchronously (no quota/rate-limit concern for a local instance) → `{status: 'DONE', models}` inline, or `{status: 'FAILED', error}` |
| `GET` | `/api/llm-config/{provider}/verify/{id}` | Poll a Gemini verify request → `{status: 'PENDING'\|'DONE'\|'FAILED', models?, error?}`. The underlying handler calls Gemini `GET /v1beta/models` with the pasted key, filtered to models supporting `generateContent`; the key itself is never persisted beyond the transient `gemini_request_queue` row. (Ollama's verify is synchronous — see above — so this is never polled for it.) |
| `PUT` | `/api/llm-config/{provider}` | Gemini body `{apiKey, models: [...]}` → saves `gemini_api_key`/`gemini_models`; Ollama body `{baseUrl, models: [...]}` → saves `ollama_base_url`/`ollama_models` (CSV preserving list order — heaviest model first); 204, or `400` if a required field is blank or `models` is empty |
| `PUT` | `/api/llm-config/{provider}/rate-limit` | Gemini body `{intervalSecs, maxAttempts, allModelsExhaustedWaitHours}` → saves `gemini_rate_limit_interval_secs`/`gemini_quota_max_attempts`/`gemini_all_models_exhausted_wait_hours`; Ollama body `{intervalSecs, maxAttempts, timeoutSecs}` → saves `ollama_rate_limit_interval_secs`/`ollama_max_attempts`/`ollama_timeout_secs`; both validated as positive integers, 204 |

## Configuration (`application.properties`)

Datasource + JPA are configured in `application.properties`. The same file also raises Tomcat's max request header size from the 8 KiB default to 64 KiB (`server.max-http-request-header-size=65536`) — necessary because the `/vacancies` page stores all selected dropdown filters as multi-value URL query params, and the browser echoes that long URL back as the `Referer` header on every subsequent request (page reload, `/api/properties/filter-state/*` POST, etc.).

## Configuration (`application.yml`)

```yaml
job-searcher:
  location-normalization:
    Remote:           # canonical location token
      - "W całości"   # aliases (case-insensitive) that map to this key
    Hybrid:
      - Hybrydowo
  telegram:
    token: ${TELEGRAM_BOT_TOKEN:}
    chat-id: ${TELEGRAM_CHAT_ID:}
  schedule:
    enabled: false
    fixed-delay: 3600000           # ms — delay between fixed-delay scheduled cycles
    auto-check-interval: 1800000   # ms — interval for auto-check (default: 30 minutes)
    last-run-threshold: 7200000    # ms — min time since last run before auto-triggering (default: 2 hours)
  scrapers:
    justjoinit:  { enabled: true }
    linkedin:    { enabled: true, urls: [...] }
    rocketjobs:  { enabled: true }
    nofluffjobs: { enabled: false, urls: [...] }
    startupjobs: { enabled: false, urls: [...] }
    itds-polska: { enabled: true }
    inhire:      { enabled: true }
    bulldogjob:  { enabled: true, urls: [...] }
    remotive:    { enabled: true, urls: [...] }
    solidjobs:   { enabled: true, urls: [...] }
    ingamejob:   { enabled: true, urls: [...] }
    dou:         { enabled: true, urls: [...] }
    indeed:      { enabled: true, urls: [...] }
    jobboardspace: { enabled: true, urls: [...] }
  cleanup:
    enabled: true
    retention-days: 30  # days to keep job_postings; older rows are physically deleted on manual search
  translate:
    api-key: ${GEMINI_API_KEY:}
    model: gemini-2.5-flash
    prompts:
      fix-grammar:  { label: "Fix typos & grammar",  text: "..." }
      to-english:   { label: "Translate to English", text: "..." }
      to-polish:    { label: "Translate to Polish",  text: "..." }
```

## Configuration (`vacancies-sort.yml`)

Located at `src/main/resources/vacancies-sort.yml`, defines the sort block order and freshness threshold for the `/vacancies` page. Loaded by `VacanciesSortConfig`; if the file is absent, hardcoded defaults are used (identical to the YAML below).

```yaml
sort:
  fresh-age-days: 2         # age threshold (calendar days) for the "fresh" condition
  blocks:
    - name: marked           # priority 0 — manually pinned, wins over everything else
      require: [marked]
    - name: fresh-preferred  # priority 1
      require: [active, fresh, preferred]
    - name: fresh            # priority 2
      require: [active, fresh]
    - name: old-preferred    # priority 3
      require: [active, preferred]
    - name: old-active       # priority 4
      require: [active]
    - name: done             # priority 5 — fallback (applied / dismissed); require: [] means "otherwise"
      require: []
```

`marked` is a recognized condition string (alongside `active`/`fresh`/`preferred`) in `VacancySpecService.buildBlockCondition`, backed by `job_postings.marked`. `VacanciesSortConfig.DEFAULT_BLOCKS` mirrors this exact list for the no-YAML fallback case.

Each block's `require` list is an AND of named conditions: `active` (not applied and not dismissed), `fresh` (discoveredAt ≥ now − fresh-age-days), `preferred` (matches any preferred include filter). The last block (or any block with `require: []`) acts as the CASE WHEN `otherwise`. Unknown condition strings are logged as WARN and skipped.

## Configuration (`vacancies-columns.yml`)

Located at `src/main/resources/vacancies-columns.yml`, defines which columns are visible on the `/vacancies` table:

```yaml
columns:
  - title: Title
    visible: true
  - title: Company
    visible: true
  - title: Location
    visible: true
  - title: Salary
    visible: true
  - title: Source
    visible: true
  - title: Skills
    visible: true
  - title: Duplicate
    visible: true
  - title: Recruiter
    visible: false
  - title: Discovered
    visible: true
  - title: Actions
    visible: true
```

Loaded by `VacanciesColumnsConfig` component and passed to Thymeleaf model (`columnVisibility` map) and `/api/vacancies/page` JSON response. The `renderJobRow` JavaScript function respects visibility settings for AJAX-rendered rows.

## UI Features (`vacancies.html`)

- Bootstrap 5.3 dark-navbar layout
- **"Parse score" toggle** (navbar, left of "Search Vacancies"): Bootstrap switch, `#parseScoreToggle`, DB-backed via `GET/PUT /api/properties/kv/parse_score_enabled` (default checked/enabled when the key is absent). When enabled, every `POST /api/jobs/search` auto-enqueues CV-match scoring for newly-found vacancies that match at least one preferred (Include) filter — see `JobApiController`/`PreferredMatchService`. Purely a server-side flag; the toggle itself has no client-side effect beyond persisting the setting.
- Unprocessed-staging indicator (navbar, left of Search button): polls `/api/jobs/unprocessed` and `/api/jobs/last-run` on page load and after a search; renders `Scraper: N unprocessed · … · last: DD/MM-HH:MM`; visible whenever any staging rows exist OR a last-run timestamp is available
- Sticky table header + sticky last 2 columns (Discovered, Actions)
- Per-column filters:
  - **Company / Location / Title / Skills** — shown as 4 summary buttons in one row (e.g. `Skills: +10 | -20`). Clicking a button opens a draggable, resizable floating popup containing the pills for that filter. The popup has an `×` close button and a "Clear all" link. Pill colors: green = preferred/include, red = exclude. Removing a pill keeps the popup open but triggers an AJAX table refresh. State is DB-backed; URL stays clean. `initFilterPopups()` in `filters.js` wires button→popup toggle and header drag.
  - **Source** — Bootstrap dropdown with a search box and a checkbox list; DB-backed, persisted to `filter_sources` table after 2 s of inactivity in the dropdown
  - **Actions** — fixed 2-option checkbox list (`apply`, `delete`); URL-param based, persisted to DB. Unchecking BOTH writes `?actions=none` (sentinel).
  - Companies/Locations/Titles/Skills/Sources state lives in DB only; URL stays clean (only `keyword`, `actions`, `page`). Pagination links do NOT carry filter params — on page reload VacanciesController reads filters from DB as defaults.
  - Source dropdown is positioned with Popper `strategy: fixed` / `boundary: viewport` so it escapes the `.table-responsive` overflow clip
  - `VacancySpecService`: `companies` and `locations` use blacklist logic (NOT IN query). `titles` and `skills` params support `-` prefix for exclude; plain values are include (LIKE-based matching)
  - **Analytics** link — plain button alongside the filter-summary buttons in `filterBarRow`; navigates to `/analytics`
  - **Key points from CV** link — plain button alongside the filter-summary buttons in `filterBarRow`; navigates to `/cv`
- Keyword filter: title LIKE search, value persisted in `js_properties`
- New vacancies indicator (💡 +N added): appears after search if new jobs found; disappears when active filter excludes all of them. State stored in `sessionStorage.lastSearch` (`{count, since: epoch_ms}`); checked via `GET /api/jobs/new-count` on each page load.
- Row states: normal / applied (`#cfe2ff` light-blue bg, class `row-applied`) / dismissed (grey, links disabled) / **marked** (`#ffe69c` amber bg, class `row-marked`, takes precedence over applied/dismissed tinting — same 3-way precedence in both `vacancies.html`/`vacancy.html`'s row-class ternary and `utils.js`'s `renderJobRow`). Applied and dismissed (non-marked) rows always land in the last sort block because the boost CASE WHEN requires active status; marked rows always land in block 0 regardless of applied/dismissed; within each block secondary sort is `discoveredAt DESC`.
- **Mark/Unmark button** (Actions column, `.mark-btn`, next to Delete): toggles `job_postings.marked` via `PATCH /api/jobs/marked?jobId=&marked=`; unlike Apply/Delete, never disabled (reversible from either applied or dismissed state). `main.js`'s `initMarkButtons()` (delegated click) flips the row's `row-marked` class and the button's own label in place; `vacancy.js` has an equivalent inline handler for the single-vacancy page.
- **Loading panel**: appears over the table when data is being fetched during table refresh; displays a spinner and "Loading vacancies..." text with a semi-transparent white overlay. Shows when `refreshVacanciesTable()` starts; hidden when fetch completes (success or error).
- **Temporary filters toggle** (above filter rows, Vue.js managed): when enabled, fetches all vacancies from `/api/vacancies/page` (JSON API) without filters and re-renders table rows with Vue; non-matching rows displayed with 35% opacity and grey background (visual indication they don't meet selection criteria). Toggle off restores the original filtered view instantly without page reload. No data modifications; uses virtual DOM for efficient DOM updates
- **CV-match score queue summary** (`#cvMatchQueueSummary`, right of the Temporary filters toggle): `cv-match.js`'s existing 3s poll of `GET /api/jobs/cv-match/queue` also updates this span — hidden when the queue is empty, otherwise `Score queue: N · ~ETA remaining` where N is the queue length and ETA is the last item's `etaSeconds` (i.e. approximate time for the whole queue to drain). Reflects both manually-queued and auto-enqueued ("Parse score") requests.
- **Gemini quota-exhausted banner** (`#geminiQuotaExhaustedBanner`, red Bootstrap alert at the very top of `.container-fluid`, above everything else including the saved-filters warning): hidden by default; `cv-match.js` polls `GET /api/jobs/cv-match/rate-limit-status` every 3s (separately from the queue-summary poll) and shows it with a "CV-match приостановлен, повтор через ~Xh Ym" message whenever `exhausted` is true — i.e. every configured Gemini model in `gemini_models` has hit its quota (see `RateLimiterService`'s heavy→light cascade). New CV-match enqueues are silently refused server-side for the same duration; this banner is the only user-facing signal of that.
- Skill badge coloring: required skills — default (light grey); language skills (`:b2`, `:c1`, `:native` etc.) — yellow border; NoFluffJobs nice-to-have skills (`:nth` suffix) — yellow/amber background (`#fff3cd`), border `#ffc107`; InHire role skills (`:role` suffix) — blue border (`#6ea8fe`, 2 px); preferred (include filter match) — green; excluded filter match — red. The `:nth` and `:role` suffixes are stripped from the display text; clicking such a badge shows the base name in the filter modal but stores the full `skill:role` value in `filter_skills`.
- ID-column age coloring: the ID cell is tinted by `discoveredAt` age in calendar days vs today — 0=bright green, 1=dim green, 2=light yellow, 3=yellow, 4+=light pink. Computed server-side in Thymeleaf via `ChronoUnit.DAYS.between(discoveredAt.toLocalDate(), LocalDate.now())`. Suppressed for `row-applied` rows (their green bg uses `!important`).
- Title cell pill coloring: the title link is rendered as a pill (`skill-filter-pill title-pill`). Light green (`#d1e7dd`) if the job's title LIKE-matches any preferred title filter value (`preferredTitleMatchJobIds`); gray (`#e9ecef`) otherwise. Condition has no age constraint (unlike the Discovered-column highlight). AJAX-rendered rows use `preferredTitleJobIds` from the `/api/vacancies/page` JSON response.
- **CV-match score button** (`.cv-match-btn`, next to the ▼ "add to filter" triangle under the title): gray by default. First click (`cv-match.js`) POSTs `/api/jobs/cv-match` — a pure fire-and-forget enqueue, no external I/O on the request — then immediately shows an hourglass icon while queued (state persisted server-side in `cv_match_queue`, polled every 3s via `GET /api/jobs/cv-match/queue`). The actual vacancy-text refresh and Gemini scoring both happen later, asynchronously, in `CvMatchService`'s queue worker — so repeated/rapid clicks on the same row are harmless (enqueue is idempotent) and a slow/flaky/rate-limited refresh never surfaces as a browser error. Hovering the hourglass shows a tooltip with its queue position and ETA ("N job(s) ahead, ~Xs remaining" — server-rendered on first paint from `cvMatchQueueTooltips`, refreshed client-side on each poll tick). Once scored, the button shows `NN%` colored green/yellow/red per the `/cv`-page-configurable thresholds (`CvMatchService.getThresholds()`, injected into both the server-rendered rows and `window._cvMatchThresholds` for AJAX-rendered ones). Clicking a scored button opens a Bootstrap modal (built dynamically, same pattern as `showUnknownLocationsModal` in `api.js`) listing matches first, then differences, with a "Очистить результаты" button (`DELETE /api/jobs/cv-match`) that resets the row to gray and lets scoring be rerun. Rendering is mirrored between the initial Thymeleaf `vacancies.html` row markup and `utils.js`'s `renderJobRow` (AJAX-refreshed rows), same as the existing `title-filter-btn`/`refresh-btn` pattern.
- **CV-match queue table** (`/llm-config` page, below the rate-limiting card, shared across tabs): shows the *full* queue (`job ID` + remaining time, from `GET /api/llm-config/status`'s `cvMatchQueue`, in a `max-height` scrollable container with a sticky header) and the total pending count (`cvMatchQueueTotal`) below the table; refreshed on the same 3s poll as the active-engine queue-size indicator.
- Multi-token location badges: the Location cell renders each token of `job.location` (split by `", "`) as a separate clickable pill. Clicking a pill opens the include/exclude modal for that specific token. Badge coloring: green (`preferred-badge`) if the token is in the preferred include list; light red (`excluded-location-badge`) if the token is in the excluded list but the vacancy is still shown (other tokens are not excluded); default otherwise. The location filter column excludes a vacancy only when ALL its tokens are in the excluded set.
- Discovered-column preferred highlight: the Discovered cell gets a light-green background (`discovered-preferred-highlight` CSS class) when the vacancy matches any preferred (include) filter value (company exact match, location exact match, title LIKE, or skill exact match in the comma-separated skills field) **and** `ageDays ≤ 3`. Computed server-side in `VacanciesController.computePreferredHighlightJobIds`; the set of matching job IDs is passed to the Thymeleaf model and included in the `/api/vacancies/page` JSON response (`preferredHighlightJobIds`) for AJAX-rendered rows.
- Discovered-column relative label: Discovered cell shows a relative label only (no date/time). For today (ageDays ≤ 0): `today just now` if ≤ 30 minutes elapsed, `today Xm ago` if < 60 min, `today Xh ago` or `today Xh Ym ago` if ≥ 60 min — computed with `ChronoUnit.MINUTES`. For older entries: `1 day ago` / `N days ago` — computed with `ChronoUnit.DAYS`.
- **Compact Vacancies** button (next to Refresh Table): moves to `archived_vacancies` all vacancies older than N days. N is set via an adjacent numeric input with +/− buttons (default 10, persisted to `compact_days` in `js_properties`). Shows archived count; refreshes table if anything was archived.
- Inline recruiter field: saves on blur via PATCH
- Apply button: opens vacancy URL in new tab + sets `applied_at`; disabled when `applied` or `dismissed`; on click immediately renders the apply datetime (`DD.MM.YYYY HH:MM`) below the buttons in the Actions cell without page reload
- Delete button: marks dismissed (soft delete); disabled when `applied` or `dismissed`
- **Refresh button** (↺ icon, Bootstrap Icons): calls `POST /api/jobs/refresh` for the row's `jobId` + `url`; on success replaces the `<tr>` in-place using `renderJobRow` with the cached preferred context — no page reload, row stays visible even if refreshed skills/locations now match excluded filters. Shows spinner while in-flight; restores icon on error.
- Responsive pagination with ellipsis
- Notes panel toggle (sidebar icon button): slides in a 300 px left panel, shrinks the table area
  - "добавить заметку" button: inserts a new resizable textarea at the top (shifts others down)
  - Each note has OK (green, saves text+size to DB), translate (blue, calls Gemini API), and del (red, deletes from DB and UI)
  - Clicking "translate" expands a row of prompt option buttons; selecting one calls `POST /api/translate` and replaces textarea content
  - Pagination arrows `<` / `>` appear at the top of the panel when notes exceed 4 per page

## Infrastructure

```
docker-compose.yml
├── postgres   (postgres:16-alpine, port 5432, volume: postgres_data; restart: unless-stopped)
├── app        (built from Dockerfile; ports 8080:8080 + 8765:8765; restart: unless-stopped;
│               depends_on postgres healthy; SPRING_PROFILES_ACTIVE=prod)
└── adminer    (adminer:4-standalone, port 8888:8080; restart: unless-stopped)
```

All services join the default Compose network and bind their ports directly to the host (`0.0.0.0`). The app is **always-on** (`restart: unless-stopped`) so the Android subnet scan always finds port 8765.

> Lazytainer (idle-stop reverse proxy) was removed. It was incompatible with the Android sync discovery model: lazytainer stopped the app after 2 h idle, but the Android `SubnetScanner` probes port 8765 with a 250 ms timeout — a cold app could never boot fast enough to answer the probe that was meant to wake it. It also crash-looped because its `ports` label only accepts comma-separated ports (`8080,8765`), not space-separated, and the app's `network_mode: service:lazytainer-app` then broke `postgres` DNS resolution.

Docker runs inside **WSL (Debian)** on Windows 11. The PostgreSQL container is also running there; `localhost:5432` on the Windows host resolves to the WSL instance.

**LAN reachability for Android sync** (`.wslconfig` on the Windows host): WSL2 defaults to NAT, which binds container ports only to the WSL VM's internal interface (`172.x`) — unreachable from other devices on the WiFi `192.168.x` subnet, so the Android subnet scan never finds port 8765. Fixed by `networkingMode=mirrored` under `[wsl2]`, which makes WSL share the host's network interfaces (the WSL VM picks up the host LAN IP, e.g. `192.168.1.62`). Inbound from the LAN additionally requires firewall allow rules for TCP 8765: a standard Windows Defender Firewall inbound rule **and** a `New-NetFirewallHyperVRule` for the WSL VMCreatorId `{40E0AC32-46A5-438A-A0B2-2B479E8F2E90}` (mirrored mode filters WSL inbound traffic through the Hyper-V firewall). Changing `.wslconfig` requires `wsl --shutdown` to take effect.

Local dev uses `application-postgres.yml` profile with `localhost:5432`. Docker uses `application-prod.yml` profile (`SPRING_PROFILES_ACTIVE=prod`) with `postgres:5432` (Docker Compose service name).
