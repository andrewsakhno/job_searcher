# Job Searcher — Architecture

## Overview

Spring Boot 3.3.5 / Java 21 application that scrapes multiple job boards, stores postings in PostgreSQL, and displays them via a Thymeleaf web UI with server-side filtering and Telegram notifications.

## Static Resources

JavaScript and CSS files are served from `src/main/resources/static/` by Spring Boot's static resource handler:

| File | Description |
|---|---|
| `api.js` | Fetch wrappers for all REST endpoints; `refreshVacanciesTable` (AJAX table update + pagination rebuild); `refreshSingleJob(jobId, url)` — calls `POST /api/jobs/refresh`; caches last table render's preferred context in `lastRowContext` (exported via `getLastRowContext()`) for in-place row updates |
| `utils.js` | Shared helpers: `escapeHtml`, `escapeAttr`, `formatDiscoveredTime`, `getAgeDaysClass`, `renderJobRow`, `adaptPagination` |
| `filters.js` | Per-column filter UI: DB-backed pills for companies/locations/titles/skills/sources/actions; dispatches `filterChanged` custom event on change |
| `main.js` | Page init: recruiter inputs, apply/delete/refresh buttons, pagination adapt, `window.triggerSearch`; listens to `filterChanged` → calls `refreshVacanciesTable`; `initRefreshButtons()` — on successful refresh replaces the single `<tr>` in-place via `renderJobRow` (no page reload; row stays visible even if refreshed data would be filtered out) |
| `notes.js` | Notes panel: CRUD, pagination, translate prompt buttons |
| `temp-filters.js` | Temporary filters toggle (Vue.js): fetches all pages from `/api/vacancies/page`, highlights unmatched rows |
| `vacancies.css` | Styles for `/vacancies` page |
| `vacancy.css` | Styles for `/vacancy` page |
| `vacancy.js` | Scripts for `/vacancy` page; includes Refresh button handler (spinner → `POST /api/jobs/refresh` → `location.reload()`) |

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
│   ├── RestTemplateConfig      — RestTemplate bean
│   └── LoggingAspect           — AOP: controller handlers — WARN on exception only; success logged at DEBUG. Repo calls — WARN on exception only; normal calls are silent.
├── model/
│   ├── JobPosting              — entity → job_postings table
│   ├── ArchivedJobPosting      — entity → archived_vacancies table; copy of JobPosting fields; constructor(JobPosting) for archiving; toJobPosting() for view rendering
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
│   └── NoFluffJobsLocationMap  — entity → nofluffjobs_location_map table (NFJ url-slug → real location name)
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
│   └── NoFluffJobsLocationMapRepository — JpaRepository<NoFluffJobsLocationMap, String>
├── scraper/
│   ├── JobScraper              — interface: fetchJobs() + default getName(); default isRefreshAvailable() → false (override to true to show Refresh button); default fetchSingleJob(jobId, url) → Optional.empty() (override for single-job refresh support)
│   ├── JustJoinItScraperService
│   ├── LinkedInScraperService
│   ├── RocketJobsScraperService
│   ├── NoFluffJobsScraperService
│   ├── StartupJobsScraperService
│   ├── ItdsPolskaScraperService
│   ├── InhireScraperService
│   ├── BulldogJobScraperService
│   ├── SolidJobsScraperService
│   ├── InGameJobScraperService
│   ├── DouScraperService
│   ├── IndeedScraperService
│   └── PlaywrightCookieService  — acquires session cookies via a headed Chromium browser (interactive login); used by IndeedScraperService
│   ├── NoFluffJobsLocationMapInitializer — ApplicationRunner; seeds nofluffjobs_location_map with default entries on startup if table is empty
│   └── LocationParser          — utility: splits comma-separated location strings
├── manager/
│   ├── JobPostingManager       — @Transactional wrapper for JobPostingRepository + ArchivedJobPostingRepository; compact() archives matching records before deleting; findArchivedByJobId / findArchivedExistingIds for archive queries
│   ├── SearchRunManager        — @Transactional wrapper for SearchRunRepository (save/findTopByOrderByRunAtDesc)
│   ├── StagingJobManager       — @Transactional wrapper for StagingJobRepository (ensureTable/count/insertAll/readAll/truncate)
│   ├── NoteManager             — @Transactional wrapper for NoteRepository (CRUD + findAllByOrderByCreatedAtDesc)
│   ├── FilterStateManager      — @Transactional wrapper for FilterStateRepository (findById/save/deleteAll)
│   └── JsPropertyManager       — @Transactional wrapper for JsPropertyRepository (findById/save)
├── service/
│   ├── JobSearchAgentService   — orchestrates search cycle, saves SearchRun per scraper
│   ├── VacancySpecService      — builds JPA Specifications (keyword, since, column filters); `buildPreferredBoost` reads sort blocks from `VacanciesSortConfig` (vacancies-sort.yml) and generates the CASE WHEN ORDER BY dynamically; `buildExcludedOlderThan` builds a spec for compact: old vacancies matching non-preferred exclude filters
│   ├── LocationNormalizationService — normalizes scraper work-mode strings (e.g. "Hybrydowo" → "Hybrid") via `location-normalization` config; collects unrecognized values per run; drainUnknown() logs them and returns the set for API response
│   └── TelegramNotificationService
└── web/
    ├── VacanciesController     — GET /vacancies (Thymeleaf)
    ├── JobApiController        — REST /api/jobs/*
    ├── NoteApiController       — REST /api/notes/* (CRUD for user notes)
    ├── PropertyApiController   — REST /api/properties/* (per-column filter-state persistence); GET/PUT /kv/{key} allows keys with `filter_popup_` prefix or `search_divider_width`
    └── TranslateController     — REST /api/translate/* (Gemini-powered text translation)
```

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

### `archived_vacancies`

Same columns as `job_postings`. Populated by `POST /api/jobs/compact` — vacancies matching the compact criteria are moved here instead of deleted. Hibernate `ddl-auto: update` creates this table automatically on startup.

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
            │     - Block 0: fresh active (discovered ≤ 2 days) + matches preferred filter
            │     - Block 1: fresh active (discovered ≤ 2 days), no preferred match
            │     - Block 2: old active + matches preferred filter (company/location/title/skill)
            │     - Block 3: old active, doesn't match any preferred filter
            │     - Block 4: applied/dismissed items
            │     Within each block, secondary sort by discoveredAt DESC (newest first)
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
| `JustJoinItScraperService` | justjoin.it | Internal candidate API (`/api/candidate-api/offers`), cursor pagination, up to 1000 items, category=java. Skills and languages extracted with proficiency levels in format `skill:level` or `language:level` (e.g. `java:advanced, spring:intermediate, polish:b1, english:c1`); each item+level combo is treated as distinct for filtering. Location: if `workplaceType=remote` and city is present, stored as both `"Remote"` and `city` tokens; if no city, stored as `"Remote"` only; otherwise just the city name. **Single-job refresh** (`fetchSingleJob`): calls `/api/candidate-api/offers/{slug}` (slug extracted from URL), which returns the offer object at root level; result passed through `parseOffer()`. | `scrapers.justjoinit.enabled` |
| `LinkedInScraperService` | linkedin.com | Guest jobs API (no auth), URLs from config. Extracts `<time datetime="YYYY-MM-DD">` from each card; the element's text (e.g. `2 weeks ago`) is stored as `posted_at_label`. If `maxAgeDays > 0`, cards older than the threshold are skipped before the expensive per-job description fetch. **Single-job refresh** (`fetchSingleJob`): fetches the job detail page, extracts description (`div.show-more-less-html__markup` / `div.description__text`), posted label (`time[datetime]` text → `span[class*=posted-time-ago]` fallback), and title (`h1`). | `scrapers.linkedin.enabled`, `scrapers.linkedin.urls[]`, `scrapers.linkedin.max-age-days` (0 = disabled) |
| `RocketJobsScraperService` | rocketjobs.pl | Public Next.js proxy | `scrapers.rocketjobs.enabled` |
| `NoFluffJobsScraperService` | nofluffjobs.com | `POST /api/search/posting` with query params (`limit`, `salaryCurrency`, `salaryPeriod`, `region`) in the URL and a JSON body `{"page":N,"criteriaSearch":{...}}`. Config URL may include criteria params (`requirement`, `category`, `seniority`, `employment`, `keyword`) which are extracted from the URL, stripped from the query string, and placed into `criteriaSearch` in the body. Paginates by incrementing `page` in the body; stops when `postings` is empty or `page*limit >= totalCount`. Skills from `tiles.values[]`: `type=requirement` tiles → stored as-is; `type=nice_to_have` / `type=nice-to-have` tiles → stored with `:nth` suffix (e.g. `docker:nth`); `type=jobLanguage` tiles → language code mapped via `JOB_LANGUAGE_MAP` (e.g. `en` → `english`); `type=category` → ignored; other unknown types → WARN log. SSR page fallback (when tiles absent): `requirements.musts` → skills as-is; `requirements.nices` → `:nth` suffix; `requirements.languages` → language code mapped via `JOB_LANGUAGE_MAP`. Final fallback: `technology` field. **Location**: NFJ publishes each job once per location with a unique posting id and URL (e.g. `java-developer-company-masovian-3`). The location slug is extracted from the posting `id` by stripping the trailing numeric disambiguator and matching the longest known slug from `nofluffjobs_location_map`. Matching is diacritics-insensitive and case-insensitive (`Normalizer.NFD` + strip combining marks + lowercase) so that web-page-sourced ids (e.g. `krakow`) match map entries with diacritics (e.g. `Kraków`). Unknown slugs log a WARN. Company name from `name` field; URL slug from `url` field. **Single-job refresh** (`fetchSingleJob`): fetches the vacancy web page via Jsoup, parses the Angular Universal SSR transfer state from `<script id="serverApp-state">` (JSON, may be URL-encoded), locates the entry whose key starts with `/posting/`, unwraps the `body` field if present, and feeds the result to `parsePosting()`. | `scrapers.nofluffjobs.enabled`, `scrapers.nofluffjobs.urls[]` |
| `StartupJobsScraperService` | startup.jobs | URL-based, query derived from URL path | `scrapers.startupjobs.enabled`, `scrapers.startupjobs.urls[]` |
| `ItdsPolskaScraperService` | itds.pl | First page server-rendered (Jsoup); subsequent pages via `POST /wp-admin/admin-ajax.php?action=load_more_jobs&nonce=<from WP_DATA>&paged=N` returning JSON `{data.html}` with the same card markup. Company is always `"ITDS"` (agency name — end client not exposed in listings). | `scrapers.itds-polska.enabled` |
| `InhireScraperService` | inhire.io (inhire.pl) | Undocumented JSON API: `POST /getAllOffersNonAuth` with body `{page, salary, salary_currency, dont_show_offers_without_salary}`. Returns `{result:"ok", response:[...]}` with 50 offers per page. Stops when `response` is empty. Individual offer URL: `https://inhire.io/praca/{offerAdditionalFields.rp_url}`. Roles extracted from `roles` field (array of strings or comma-separated text); stored with `:role` suffix in `vacancy_skills` (e.g. `HR:role`). **Single-job refresh** (`fetchSingleJob`): InHire is a client-side Angular SPA (no SSR), so HTML parsing is not viable. Instead iterates `POST /getAllOffersNonAuth` pages until an offer with matching `recruitment_process_id` is found; passes it through `parseOffer()`. Returns `Optional.empty()` if the offer is no longer in active listings. | `scrapers.inhire.enabled` |
| `BulldogJobScraperService` | bulldogjob.pl | Jsoup HTML parsing. Configured URLs must end with `page,` — page number is appended (e.g. `page,1`). Job cards selected via `a[class*=JobListItem_item]` (Next.js CSS module class). Title from `<h3>`, company from `<img alt>`, salary detected by "PLN" in text, skills/location via partial CSS class matching (`location`, `city`, `skill`, `tag`, `tech`). Stops when no cards are found or IDs repeat. **Single-job refresh** (`fetchSingleJob`): fetches the vacancy detail page. Primary path: parses `<script id="__NEXT_DATA__">` (Next.js SSR data); walks `props.pageProps.{offer|job|posting|vacancy|data}` and one level deeper (e.g. `data.job`) to find the offer object. BulldogJob-specific field mapping: title ← `position`; company ← `company.name`; locations ← `locations[].location.cityPl` (two levels deep); skills ← `technologyTags[]` (string array), fallback to `roles[]` when empty; salary ← first non-null of `employmentSalary`/`b2bSalary`/`otherSalary` objects `{from, to, currency}`. HTML fallback (if no `__NEXT_DATA__` offer found): title from `<h1>`, company from first `<img[class*=logo][alt]>`, location from Tailwind label "Location" or "Lokalizacja" → sibling `<div>`, skills from labeled sections "Technologies"/"Skills"/"Requirements"/"Technologie"/"Wymagania"/"Wymagania techniczne"/"Umiejętności", salary from PLN+digit scan. Logs WARN when key data is missing. | `scrapers.bulldogjob.enabled`, `scrapers.bulldogjob.urls[]` |
| `RemotiveScraperService` | remotive.com | Public JSON API (`GET /api/remote-jobs`). Each configured URL is fetched once — the API returns all matching jobs in a single response (no pagination). Jobs deduplicated by numeric `id` across URLs. Field mapping: `id` → `jobId` suffix, `company_name` → company, `tags[]` → skills (CSV join), `candidate_required_location` → single location token (falls back to `"Remote"` when blank — all Remotive jobs are remote), `salary` → salary string (null when blank), `description` → HTML description stored as-is, `job_type` → `job_postings.job_type` mapped to `JobType` enum: `full_time` → `VACANCY`, `contract`/`freelance` → `TASK`. | `scrapers.remotive.enabled`, `scrapers.remotive.urls[]` |
| `DouScraperService` | dou.eu | Server-rendered HTML (Ruby on Rails + Hotwired Turbo): fetches `/jobs?page=N` with Jsoup, parses `article.job-card` cards. Title from `h2.card__title a`; company from `a[href*="/companies/"]`; skills = category tag texts (`div.tag_btn a[href*="categories"]`); location = `["Remote"]` if any tag `href*="remote"` is present, else empty. Numeric job ID extracted from `/jobs/{id}` href → jobId prefix `dou-`. Stops when no cards found or IDs repeat. **Single-job refresh** (`fetchSingleJob`): fetches the vacancy detail page; title from `h1.job--title`; locations from `div.company--sub-title` text (after stripping the location-pointer icon, comma-split). | `scrapers.dou.enabled`, `scrapers.dou.urls[]` |
| `IndeedScraperService` | indeed.com | Server-rendered HTML: fetches configured search URLs, paginates via `?start=N` offset (10 results/page, up to 5 pages). **Cookie lifecycle** (priority order): (1) `js_properties` key `scraper_cookie:indeed` — automatically persisted after Playwright login; (2) `scrapers.indeed.cookie` in `application.yml` — manual seed; (3) `PlaywrightCookieService` — opens headed Chromium for interactive login, stores captured cookies back in `js_properties`. Auth failure detection: checks final URL post-redirect for `secure.indeed.com`/`/auth`/`/login` patterns, and catches HTTP 403; also detects inline auth walls by scanning body text. On auth failure: clears stale cookie, re-acquires via Playwright, retries the page once; if second attempt also fails, stops that URL. Card selector: `div[data-jk]` (modern), fallback `div.job_seen_beacon, div.jobsearch-SerpJobCard` (older). Job key `jk` from `data-jk` attribute or regex `[?&]jk=...` from link href. Title from `h2.jobTitle span`; company from `[data-testid="company-name"]` → `.companyName`; location from `[data-testid="text-location"]` → `.companyLocation`; salary from `[class*=salary-snippet]`. Canonical URL: `https://www.indeed.com/viewjob?jk={jk}`. jobId prefix `indeed-`. | `scrapers.indeed.enabled`, `scrapers.indeed.cookie`, `scrapers.indeed.urls[]` |
| `InGameJobScraperService` | ingamejob.com | Server-rendered HTML (Laravel/PHP): fetches `/en/jobs?page=N` with Jsoup, parses `.employer-job-listing-single` cards. Title from `h5 a`, company from `p strong` (text node after building-icon), location from `la-map-marker` icon paragraph (comma-split via `LocationParser`), salary from `la-money` icon paragraph (`null` when "Negotiable"), skills = experience level (`la-area-chart`) + employment type (`la-briefcase`) joined as tags. Slug extracted from `/en/job/{slug}` href → jobId prefix `ingamejob-`. Stops when no cards found or IDs repeat across pages. | `scrapers.ingamejob.enabled`, `scrapers.ingamejob.urls[]` |
| `SolidJobsScraperService` | solid.jobs | Angular SSR HTML page: fetches each configured URL with Jsoup, parses `<script id="ng-state" type="application/json">` (Angular Universal transfer state), extracts the embedded offers array. Two page layouts supported: `/offers/{division}` (body `b` is a direct array of offers — all division offers in one page load, e.g. 1400+ for `it`); `/praca/{slug}` (body `b` is an object with an `offers` sub-array — category-specific, first 30 offers only). Offers deduplicated by `jobOfferKey` (UUID) across URLs. Field mapping: `jobOfferKey` → jobId suffix; `jobTitle` → title; `companyName` → company; location derived from `remotePossible` + `companyCity` via `LocationNormalizationService` (see `location-normalization` config): normalized "Remote" → ["Remote"] (city omitted); any other canonical key (e.g. "Hybrid") → [key, city]; unrecognized non-blank `remotePossible` values are tracked and reported (see below); blank `remotePossible` → [city]; salary formatted as `{lowerBound}–{upperBound} {currency}/{period} ({employmentType})`; `requiredSkills[].name` → skills (NiceToHave level → `:nth` suffix); URL = `https://solid.jobs/offer/{id}/{jobOfferUrl}`. **Single-job refresh** (`fetchSingleJob`): fetches the vacancy detail page at `/offer/{id}/{slug}`, parses ng-state, locates the entry whose `b` field is an object with `isFound`/`isExpired`/`jobOfferDetails`; extracts `jobOfferDetails` and passes it through `parseOffer()`. | `scrapers.solidjobs.enabled`, `scrapers.solidjobs.urls[]` |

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
| `POST` | `/api/jobs/compact?days=N` | Move job postings older than N days that are currently excluded by non-preferred (red) filter entries (companies, locations, titles, skills) into `archived_vacancies`. Saves `N` to `js_properties` under key `compact_days`. Returns `{archived: N}`. Archives nothing when no exclude filters are active. |
| `POST` | `/api/jobs/refresh?jobId=&url=` | Re-fetch a single vacancy by URL via `JobScraper.fetchSingleJob(jobId, url)` and UPDATE the existing record in-place. Updated fields: title, url (always); company/salary/skills/locations/description/postedAtLabel updated only if fresh value is non-null/non-empty (prevents clearing data when scraper returns partial results). Preserves: id, jobId, applied, dismissed, recruiter, discoveredAt, notified, duplicateOf. Returns the full updated `JobPosting` JSON; 404 if not found in DB; 501 if scraper doesn't support single-job fetch. Currently implemented for `JustJoinItScraperService` (API), `NoFluffJobsScraperService` (page scraping), `LinkedInScraperService` (page scraping), `SolidJobsScraperService` (page scraping), and `DouScraperService` (page scraping). |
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
| `POST` | `/api/translate` | Translate text via Gemini (body: `{text, promptKey}`) → `{result}` |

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
    - name: fresh-preferred  # priority 0
      require: [active, fresh, preferred]
    - name: fresh            # priority 1
      require: [active, fresh]
    - name: old-preferred    # priority 2
      require: [active, preferred]
    - name: old-active       # priority 3
      require: [active]
    - name: done             # priority 4 — fallback (applied / dismissed); require: [] means "otherwise"
      require: []
```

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
- Unprocessed-staging indicator (navbar, left of Search button): polls `/api/jobs/unprocessed` and `/api/jobs/last-run` on page load and after a search; renders `Scraper: N unprocessed · … · last: DD/MM-HH:MM`; visible whenever any staging rows exist OR a last-run timestamp is available
- Sticky table header + sticky last 2 columns (Discovered, Actions)
- Per-column filters:
  - **Company / Location / Title / Skills** — shown as 4 summary buttons in one row (e.g. `Skills: +10 | -20`). Clicking a button opens a draggable, resizable floating popup containing the pills for that filter. The popup has an `×` close button and a "Clear all" link. Pill colors: green = preferred/include, red = exclude. Removing a pill keeps the popup open but triggers an AJAX table refresh. State is DB-backed; URL stays clean. `initFilterPopups()` in `filters.js` wires button→popup toggle and header drag.
  - **Source** — Bootstrap dropdown with a search box and a checkbox list; DB-backed, persisted to `filter_sources` table after 2 s of inactivity in the dropdown
  - **Actions** — fixed 2-option checkbox list (`apply`, `delete`); URL-param based, persisted to DB. Unchecking BOTH writes `?actions=none` (sentinel).
  - Companies/Locations/Titles/Skills/Sources state lives in DB only; URL stays clean (only `keyword`, `actions`, `page`). Pagination links do NOT carry filter params — on page reload VacanciesController reads filters from DB as defaults.
  - Source dropdown is positioned with Popper `strategy: fixed` / `boundary: viewport` so it escapes the `.table-responsive` overflow clip
  - `VacancySpecService`: `companies` and `locations` use blacklist logic (NOT IN query). `titles` and `skills` params support `-` prefix for exclude; plain values are include (LIKE-based matching)
- Keyword filter: title LIKE search, value persisted in `js_properties`
- New vacancies indicator (💡 +N added): appears after search if new jobs found; disappears when active filter excludes all of them. State stored in `sessionStorage.lastSearch` (`{count, since: epoch_ms}`); checked via `GET /api/jobs/new-count` on each page load.
- Row states: normal / applied (`#cfe2ff` light-blue bg, class `row-applied`) / dismissed (grey, links disabled). Applied and dismissed rows always land in sort-block 4 (last) because the boost CASE WHEN requires active status; within each block secondary sort is `discoveredAt DESC`.
- **Loading panel**: appears over the table when data is being fetched during table refresh; displays a spinner and "Loading vacancies..." text with a semi-transparent white overlay. Shows when `refreshVacanciesTable()` starts; hidden when fetch completes (success or error).
- **Temporary filters toggle** (above filter rows, Vue.js managed): when enabled, fetches all vacancies from `/api/vacancies/page` (JSON API) without filters and re-renders table rows with Vue; non-matching rows displayed with 35% opacity and grey background (visual indication they don't meet selection criteria). Toggle off restores the original filtered view instantly without page reload. No data modifications; uses virtual DOM for efficient DOM updates
- Skill badge coloring: required skills — default (light grey); language skills (`:b2`, `:c1`, `:native` etc.) — yellow border; NoFluffJobs nice-to-have skills (`:nth` suffix) — yellow/amber background (`#fff3cd`), border `#ffc107`; InHire role skills (`:role` suffix) — blue border (`#6ea8fe`, 2 px); preferred (include filter match) — green; excluded filter match — red. The `:nth` and `:role` suffixes are stripped from the display text; clicking such a badge shows the base name in the filter modal but stores the full `skill:role` value in `filter_skills`.
- ID-column age coloring: the ID cell is tinted by `discoveredAt` age in calendar days vs today — 0=bright green, 1=dim green, 2=light yellow, 3=yellow, 4+=light pink. Computed server-side in Thymeleaf via `ChronoUnit.DAYS.between(discoveredAt.toLocalDate(), LocalDate.now())`. Suppressed for `row-applied` rows (their green bg uses `!important`).
- Title cell pill coloring: the title link is rendered as a pill (`skill-filter-pill title-pill`). Light green (`#d1e7dd`) if the job's title LIKE-matches any preferred title filter value (`preferredTitleMatchJobIds`); gray (`#e9ecef`) otherwise. Condition has no age constraint (unlike the Discovered-column highlight). AJAX-rendered rows use `preferredTitleJobIds` from the `/api/vacancies/page` JSON response.
- Multi-token location badges: the Location cell renders each token of `job.location` (split by `", "`) as a separate clickable pill. Clicking a pill opens the include/exclude modal for that specific token. Badge coloring: green (`preferred-badge`) if the token is in the preferred include list; light red (`excluded-location-badge`) if the token is in the excluded list but the vacancy is still shown (other tokens are not excluded); default otherwise. The location filter column excludes a vacancy only when ALL its tokens are in the excluded set.
- Discovered-column preferred highlight: the Discovered cell gets a light-green background (`discovered-preferred-highlight` CSS class) when the vacancy matches any preferred (include) filter value (company exact match, location exact match, title LIKE, or skill exact match in the comma-separated skills field) **and** `ageDays ≤ 3`. Computed server-side in `VacanciesController.computePreferredHighlightJobIds`; the set of matching job IDs is passed to the Thymeleaf model and included in the `/api/vacancies/page` JSON response (`preferredHighlightJobIds`) for AJAX-rendered rows.
- Discovered-column relative label: Discovered cell shows a relative label only (no date/time). For today (ageDays ≤ 0): `today just now` if ≤ 30 minutes elapsed, `today Xm ago` if < 60 min, `today Xh ago` or `today Xh Ym ago` if ≥ 60 min — computed with `ChronoUnit.MINUTES`. For older entries: `1 day ago` / `N days ago` — computed with `ChronoUnit.DAYS`.
- **Compact Vacancies** button (next to Refresh Table): moves to `archived_vacancies` vacancies older than N days that match any non-preferred (red) exclude filter (company / location / title / skill). N is set via an adjacent numeric input with +/− buttons (default 10, persisted to `compact_days` in `js_properties`). Shows archived count; refreshes table if anything was archived.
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
├── postgres            (postgres:16-alpine, port 5432, volume: postgres_data; always running)
├── lazytainer-app      (ghcr.io/vmorganp/lazytainer:master, port 8080; manages app lifecycle)
├── lazytainer-adminer  (ghcr.io/vmorganp/lazytainer:master, port 8888→8080; manages adminer lifecycle)
├── app                 (network_mode: service:lazytainer-app; lazytainer stops it after 2 h idle,
│                        starts it on incoming traffic; no direct port binding)
└── adminer             (network_mode: service:lazytainer-adminer; same idle/wake logic; no direct port binding)
```

**Lazytainer pattern**: each service (`app`, `adminer`) uses `network_mode: service:lazytainer-<name>` — it joins the corresponding lazytainer container's network namespace. Lazytainer monitors traffic on port 8080 of its own eth0; after `inactiveTimeout=7200 s` (2 h) of no traffic it calls `docker stop` on the managed container; on next incoming connection it calls `docker start` and shows a "loading" page until the container is up. Two separate lazytainer instances are required because both app and adminer listen on port 8080 internally — sharing one instance would cause a port conflict.

Docker runs inside **WSL (Debian)** on Windows 11. The PostgreSQL container is also running there; `localhost:5432` on the Windows host resolves to the WSL instance via WSL2 port forwarding.

Local dev uses `application-postgres.yml` profile with `localhost:5432`. Docker uses `application-prod.yml` profile (`SPRING_PROFILES_ACTIVE=prod`) with `postgres:5432` (Docker Compose service name).
