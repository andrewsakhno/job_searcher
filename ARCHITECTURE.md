# Job Searcher — Architecture

## Overview

Spring Boot 3.3.5 / Java 21 application that scrapes multiple job boards, stores postings in PostgreSQL, and displays them via a Thymeleaf web UI with server-side filtering and Telegram notifications.

## Tech Stack

| Layer | Technology |
|---|---|
| Framework | Spring Boot 3.3.5 |
| Language | Java 21 |
| Persistence | Spring Data JPA + Hibernate (ddl-auto: update) |
| Database | PostgreSQL (default), H2 (fallback profile) |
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
│   └── RestTemplateConfig      — RestTemplate bean
├── model/
│   ├── JobPosting              — entity → job_postings table
│   ├── JsProperty              — entity → js_properties table (key-value store)
│   ├── Note                    — entity → notes table (user notes panel)
│   └── SearchRun               — entity → search_runs table (per-scraper history)
├── repository/
│   ├── JobPostingRepository    — JpaRepository + JpaSpecificationExecutor + findPrimaryId (cross-source duplicate)
│   ├── JsPropertyRepository    — JpaRepository<JsProperty, String>
│   ├── NoteRepository          — JpaRepository<Note, Long> + findAllByOrderByCreatedAtDesc
│   └── SearchRunRepository     — JpaRepository<SearchRun, Long>
├── scraper/
│   ├── JobScraper              — interface: fetchJobs() + default getName()
│   ├── JustJoinItScraperService
│   ├── LinkedInScraperService
│   ├── RocketJobsScraperService
│   ├── NoFluffJobsScraperService
│   └── StartupJobsScraperService
├── service/
│   ├── JobSearchAgentService   — orchestrates search cycle, saves SearchRun per scraper
│   ├── JobFilterService        — applies config-based include/exclude rules
│   ├── VacancySpecService      — builds JPA Specifications (keyword, smartFilter, since)
│   └── TelegramNotificationService
└── web/
    ├── VacanciesController     — GET /vacancies (Thymeleaf)
    ├── JobApiController        — REST /api/jobs/*
    ├── NoteApiController       — REST /api/notes/* (CRUD for user notes)
    └── TranslateController     — REST /api/translate/* (Gemini-powered text translation)
```

## Database Schema

### `job_postings`
| Column | Type | Notes |
|---|---|---|
| job_id | VARCHAR (PK) | Format: `<source>-<slug>` |
| title | VARCHAR | |
| company | VARCHAR | |
| location | VARCHAR | |
| url | VARCHAR(1000) | |
| source | VARCHAR | JustJoinIt, LinkedIn, etc. |
| salary | VARCHAR | Formatted, e.g. `8000–12000 PLN (b2b)` |
| skills | VARCHAR(2000) | Comma-separated |
| description | TEXT | |
| discovered_at | TIMESTAMP | |
| notified | BOOLEAN | Telegram sent |
| recruiter | VARCHAR | Manual user input |
| applied | BOOLEAN | User marked as applied |
| dismissed | BOOLEAN | User marked as deleted |
| duplicate_of | VARCHAR | jobId of the primary vacancy (cross-source duplicate detection) |

### `js_properties`
| Column | Type | Notes |
|---|---|---|
| key | VARCHAR (PK) | |
| value | TEXT | |

**Known keys:**
- `active_vacancies_filter` — last keyword used in the /vacancies search box (persisted across sessions)

### `search_runs`
| Column | Type | Notes |
|---|---|---|
| id | BIGINT PK (auto) | |
| scraper_name | VARCHAR | e.g. "JustJoinIt", "LinkedIn" |
| run_at | TIMESTAMP | time the search cycle started |
| jobs_fetched | INT | raw jobs returned by this scraper |

### `notes`
| Column | Type | Notes |
|---|---|---|
| id | BIGINT PK (auto) | |
| text | TEXT | note content |
| width | INT | last textarea width in px (nullable) |
| height | INT | last textarea height in px (nullable) |
| created_at | TIMESTAMP | creation time (used for ordering, newest first) |

## Data Flow

### Search Cycle
```
POST /api/jobs/search  (or @Scheduled)
    └── JobSearchAgentService.runSearch()
            ├── for each enabled scraper:
            │     ├── scraper.fetchJobs()             → raw List<JobPosting>
            │     └── SearchRunRepository.save()      → log scraper_name, run_at, jobs_fetched
            ├── JobFilterService.shouldInclude()      → filter by config rules
            ├── JobPostingRepository.existsById()     → same-source deduplicate
            ├── JobPostingRepository.findPrimaryId()  → cross-source duplicate detection (title+company match)
            ├── JobPostingRepository.save()           → persist new (with duplicateOf if detected)
            └── TelegramNotificationService           → send HTML message
```

### Filter rules (config-based, applied at scrape time)
- `job-searcher.search.filter` — comma-separated keywords; `-word` excludes, plain word includes (OR logic). Applied over `title + company + skills + location`.
- `job-searcher.search.locations` — same +/- syntax, applied to `location` field.
- `job-searcher.search.skills` — same +/- syntax, applied to `skills` field (AND logic for includes).

### Vacancies Page
```
GET /vacancies?keyword=java&smartFilter=true&page=0
    └── VacanciesController
            ├── keyword present → save to js_properties(active_vacancies_filter)
            ├── keyword absent  → load from js_properties, or ""
            ├── JPA Specification (keyword LIKE title)
            ├── JPA Specification (smart filter: same +/- logic as scrape filter)
            └── Page<JobPosting> → Thymeleaf → vacancies.html
```

## Scrapers

| Scraper | Source | Mechanism | Config |
|---|---|---|---|
| `JustJoinItScraperService` | justjoin.it | Internal candidate API (`/api/candidate-api/offers`), cursor pagination, up to 1000 items, category=java | `scrapers.justjoinit.enabled` |
| `LinkedInScraperService` | linkedin.com | Guest jobs API (no auth), URLs from config | `scrapers.linkedin.enabled`, `scrapers.linkedin.urls[]` |
| `RocketJobsScraperService` | rocketjobs.pl | Public Next.js proxy | `scrapers.rocketjobs.enabled` |
| `NoFluffJobsScraperService` | nofluffjobs.com | Algolia-backed JSON API, URLs from config | `scrapers.nofluffjobs.enabled`, `scrapers.nofluffjobs.urls[]` |
| `StartupJobsScraperService` | startup.jobs | URL-based, query derived from URL path | `scrapers.startupjobs.enabled`, `scrapers.startupjobs.urls[]` |

## REST API

| Method | Path | Description |
|---|---|---|
| `GET` | `/vacancy?id=` | Single vacancy view (used from duplicate links) |
| `POST` | `/api/jobs/search` | Trigger search cycle manually |
| `GET` | `/api/jobs/new-count?since=<ms>&keyword=&smartFilter=` | Count new jobs (discoveredAt ≥ since) matching current filter |
| `PATCH` | `/api/jobs/recruiter?jobId=` | Update recruiter field |
| `PATCH` | `/api/jobs/apply?jobId=` | Mark job as applied |
| `POST` | `/api/jobs/dismiss?jobId=` | Mark job as dismissed |
| `GET` | `/api/notes` | Get all notes (newest first) |
| `POST` | `/api/notes` | Create note (body: `{text, width, height}`) |
| `PUT` | `/api/notes/{id}` | Update note text and dimensions |
| `DELETE` | `/api/notes/{id}` | Delete note |
| `GET` | `/api/translate/prompts` | List available translation prompts `[{key, label}]` |
| `POST` | `/api/translate` | Translate text via Gemini (body: `{text, promptKey}`) → `{result}` |

## Configuration (`application.yml`)

```yaml
job-searcher:
  telegram:
    token: ${TELEGRAM_BOT_TOKEN:}
    chat-id: ${TELEGRAM_CHAT_ID:}
  search:
    filter: "java, spring, developer, ai, -quality, -german"
    locations: ["-warsaw", "-Lisbon"]
    skills: []
  schedule:
    enabled: false
    fixed-delay: 3600000   # ms
  scrapers:
    justjoinit:  { enabled: true }
    linkedin:    { enabled: true, urls: [...] }
    rocketjobs:  { enabled: true }
    nofluffjobs: { enabled: false, urls: [...] }
    startupjobs: { enabled: false, urls: [...] }
  translate:
    api-key: ${GEMINI_API_KEY:}
    model: gemini-2.5-flash
    prompts:
      fix-grammar:  { label: "Fix typos & grammar",  text: "..." }
      to-english:   { label: "Translate to English", text: "..." }
      to-polish:    { label: "Translate to Polish",  text: "..." }
```

## UI Features (`vacancies.html`)

- Bootstrap 5.3 dark-navbar layout
- Sticky table header + sticky last 2 columns (Discovered, Actions)
- Keyword filter: title LIKE search, value persisted in `js_properties`
- Smart filter toggle: applies `search.filter` config as JPA Specification
- New vacancies indicator (💡 +N added): appears after search if new jobs found; disappears when active filter excludes all of them. State stored in `sessionStorage.lastSearch` (`{count, since: epoch_ms}`); checked via `GET /api/jobs/new-count` on each page load.
- Row states: normal / applied (green bg) / dismissed (grey, links disabled)
- Inline recruiter field: saves on blur via PATCH
- Apply button: opens vacancy URL in new tab + marks applied; disabled when `applied` or `dismissed`
- Delete button: marks dismissed (soft delete); disabled when `applied` or `dismissed`
- Responsive pagination with ellipsis
- Notes panel toggle (sidebar icon button): slides in a 300 px left panel, shrinks the table area
  - "добавить заметку" button: inserts a new resizable textarea at the top (shifts others down)
  - Each note has OK (green, saves text+size to DB), translate (blue, calls Gemini API), and del (red, deletes from DB and UI)
  - Clicking "translate" expands a row of prompt option buttons; selecting one calls `POST /api/translate` and replaces textarea content
  - Pagination arrows `<` / `>` appear at the top of the panel when notes exceed 4 per page

## Infrastructure

```
docker-compose.yml
├── postgres (postgres:16-alpine, port 5432, volume: postgres_data)
├── adminer  (port 8888, admin UI for the DB)
└── app      (profile: app, depends on postgres, port 8080)
               env: SPRING_JPA_HIBERNATE_DDL_AUTO=update
```

Local dev uses `application-postgres.yml` profile with `localhost:5432`.
