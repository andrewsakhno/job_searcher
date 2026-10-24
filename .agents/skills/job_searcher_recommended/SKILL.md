---
name: job_searcher_recommended
description: >-
  Automation workflows and operational runbooks for the Job Searcher platform.
  Use this skill when the user asks to review new or existing job vacancies,
  filter roles matching the candidate's profile, mark positions as recommended,
  attach matching tailored or master CVs (from tailored/ or master), sync CV PDFs
  to the Android phone app, or manage applications via the job-searcher MCP tools.
---

# Job Searcher Operational Skill & Runbook

This skill provides step-by-step procedures and templates for managing job vacancies, evaluating profile relevance, setting preferred/recommended flags, generating and attaching tailored CVs (HTML + PDF), and syncing with the Android mobile client using the `job-searcher` MCP tools.

---

## 1. Candidate Profile & Targeting Matrix

* **Candidate Name:** Andrei Sakhno
* **Location:** Krakow, Poland (Remote / Hybrid Krakow & Warsaw)
* **Contacts:** `a.sakhno2@gmail.com` | `linkedin.com/in/andrei-sakhno`
* **Cooperation Model:** B2B (Polish JDG + VAT, NIP `6783235218`)
* **Notice Period:** Immediate
* **Call Availability:** Strictly from **17:00 CEST onwards** (working onsite until 17:00 CEST)
* **Target Rates:** From **130 PLN / hour net + VAT** (or ~1050–1200+ PLN / day Gross B2B)

### Primary Specialization Domains
1. **Senior / Lead Java Backend Engineer:**
   - Core Stack: Java 17/21, Spring Boot 3.x, Spring Cloud, Hibernate/JPA, Microservices Architecture, Domain-Driven Design (DDD), JUnit 5 / Testcontainers.
2. **Agentic AI & LLM Systems Engineer:**
   - Core Stack: Multi-Agent Systems, Autonomous Agent Orchestration, Tool-Calling, RAG, OpenAI API, Gemini API, Claude API, Python 3.12, Prompt Engineering.
3. **Cloud, Platform & Infrastructure Architect:**
   - Core Stack: GCP (GKE, Pub/Sub, Cloud SQL), AWS (EKS, RDS, S3), Azure, Kubernetes, Docker, Terraform, Helm, CI/CD (GitHub Actions, GitLab CI), Zero Trust Security, OAuth2/OIDC.
4. **Data & Real-Time Streaming Architect:**
   - Core Stack: Apache Kafka, Kafka Streams, PostgreSQL, Redis, Elasticsearch, Event-Driven Architecture (EDA), Schema Registry.

---

## 2. Available MCP Tools

* **`database_query` / `database_execute`**: Read-only SQL queries (`SELECT`/`WITH`) and data writes against PostgreSQL (`job_postings`, `generated_cvs`, `js_properties`, etc.).
* **`vacancies_list`**: Paginated listing of vacancies with smart-filter rules, scores, and status flags.
* **`vacancy_get_details`**: Full vacancy details and raw HTML descriptions.
* **`vacancy_set_recommended`**: Flags vacancies as `preferred` (`recommended = true`) or unmarks them (`recommended = false`). Takes `jobIds: string[]`.
* **`cv_attach_to_vacancy`**: Attaches a tailored CV document to `targetJobId`. Can either copy an existing CV from `sourceJobId` (with automatic `vacancy_title` patching) or store a direct `contentJson` string. Renders and stores HTML and PDF automatically.
* **`cv_generate_for_vacancy`**: Enqueues LLM-based tailored CV generation for a vacancy based on the Master CV in `/profile`.
* **`cv_get_for_vacancy`**: Retrieves stored CV status (`OK`/`ERROR`/`NEEDS_INPUT`), `contentJson`, and PDF readiness.
* **`vacancies_find_similar`**: Discovers matching vacancies with ready-to-attach CVs (`readyToAttach = true`).

---

## 3. Standard Tailored CV Templates (`CvDocument` Schema)

The `contentJson` format follows the `CvDocument` schema:

```json
{
  "name": "ANDREI SAKHNO",
  "title": "<Targeted Title>",
  "contacts": "Krakow, Poland | a.sakhno2@gmail.com | linkedin.com/in/andrei-sakhno",
  "summary": "<2-4 sentences tailored to the role>",
  "experience_and_roles": [
    "<Highlight 1>",
    "<Highlight 2>",
    "<Highlight 3>"
  ],
  "skills": [
    {"category": "Category Name", "items": "Comma-separated skills"}
  ],
  "experience": [
    {
      "period": "2021 - Present",
      "company": "Senior / Lead Consultant",
      "customer": "Enterprise Banking & Cloud Solutions",
      "role": "Lead Architect / Backend Engineer",
      "bullets": ["Bullet 1", "Bullet 2", "Bullet 3"],
      "tools": "Java 21, Spring Boot 3, Kafka, Kubernetes, GCP, PostgreSQL"
    }
  ],
  "education": ["Master of Science in Computer Science / Information Technology"],
  "vacancy_title": "<Exact Job Title>"
}
```

### Pre-defined Profile Variants

#### Variant A: Java Backend & Microservices Architect
* **Title:** `Senior Java Backend Engineer & Microservices Architect`
* **Focus:** High-throughput microservices, Java 21, Spring Boot 3, Apache Kafka, DDD, PostgreSQL query optimization, banking/fintech reliability.

#### Variant B: Agentic AI & LLM Systems Engineer
* **Title:** `Senior Agentic AI & Backend Engineer`
* **Focus:** Multi-agent autonomous workflows, tool-calling state machines, RAG knowledge retrieval, OpenAI/Gemini/Claude APIs, Python/Java hybrid backend.

#### Variant C: Cloud & Platform Architect
* **Title:** `Senior Cloud & Platform Architect`
* **Focus:** Multi-cloud (GCP/AWS/Azure), Kubernetes (GKE/EKS), Infrastructure as Code (Terraform, Helm), Zero Trust Security, GitOps, CI/CD automation.

#### Variant D: Data & Streaming Architect
* **Title:** `Principal Data & Streaming Systems Architect`
* **Focus:** Apache Kafka, Kafka Streams, real-time event streaming, PostgreSQL clustering, distributed data modeling, low-latency architectures.

---

## 4. Operational Runbook: Processing & Tailoring Vacancies

When the user asks to review, filter, or process vacancies:

### Step 1: Query Recent Unprocessed Vacancies
```sql
SELECT p.id, p.job_id, p.title, p.company, p.salary, p.source, p.url, p.description
FROM job_postings p
LEFT JOIN generated_cvs c ON p.job_id = c.job_id
WHERE p.discovered_at >= CURRENT_DATE
  AND p.dismissed = false
  AND p.applied = false
ORDER BY p.discovered_at DESC;
```

### Step 2: Filter Matching Vacancies
Filter matching roles by keywords (Java, Spring, Backend, Cloud, Kubernetes, Security, AI, GenAI, Data Engineer) while excluding negative matches (e.g. required fluent German, Junior/Intern roles, SAP/Salesforce functional consultants).

### Step 3: Set Recommended / Preferred Flag
Invoke `vacancy_set_recommended`:
```json
{
  "jobIds": ["job-id-1", "job-id-2"],
  "recommended": true
}
```

### Step 4: Attach or Generate Matching CV (PDF + Content)
For each vacancy to be marked as `recommended`:
1. **Choose Matching CV**:
   - Check `G:\My Drive\documents\HR comminication\tailored` for an existing tailored PDF matching the target role (e.g. `ANDREI SAKHNO - CV (Senior Java Developer - emagine tailored).pdf`, `ANDREI SAKHNO - CV (Senior Java Engineer - Streaming & High Concurrency).pdf`, `ANDREI SAKHNO - CV (Senior Java & AI Engineer - ITRex).pdf`).
   - If no specific tailored file exists, use the Master/Primary CV (`ANDREI SAKHNO - CV (Senior Java Developer).pdf` or `ANDREI SAKHNO - CV (Senior Java & Cloud Backend Engineer).pdf`).
2. **Attach to Vacancy via MCP**:
   - Call `cv_attach_to_vacancy` specifying `targetJobId`. Provide either `sourceJobId` (copying from an existing vacancy with matching profile, e.g. `nofluffjobs-java-developer-itfs-Remote-12`) or a tailored `contentJson`.
   - The backend `CvGenerationService.attachCv` parses the content, overrides `vacancy_title` with the target vacancy's title, renders HTML and PDF binary (`pdf_bytes`), and persists them into `generated_cvs`.
   - Alternatively, write directly or backfill `pdf_bytes` if an exact custom PDF binary is supplied.

### Step 5: Android Sync & PDF Delivery
* **Automatic Phone Sync**: On the next sync cycle (`POST /api/sync`), `GeneratedCvSyncBuilder` checks `findSyncableStamps()`. If a row in `generated_cvs` has non-null `pdf_bytes` and status `OK`, it transmits the base64-encoded PDF and timestamp to the Android phone (up to `MAX_CVS_PER_SYNC = 8` per request).
* **Android Cache**: The Android app stores the PDF in its local `CvFileCache` (`<cacheDir>/cv/<jobId>@<stamp>@<candidateName>.pdf`) and turns on the blue `[CV]` pill on the vacancy card.
* **Direct In-App Download / Viewing**:
  - Tapping `[CV]` in the app opens HTML preview (`GET /cv-generate/html?jobId=...`).
  - Tapping "Download PDF" calls `GET /cv-generate/pdf?jobId=...` which serves the stored `pdf_bytes` with content-disposition attachment.

---

## 5. Android Mobile App Integration

* **Sync Protocol (`POST /api/sync`):** The server returns `generatedCvJobIds: string[]` and `generatedCvs: GeneratedCvDto[]`. The Android app marks `hasGeneratedCv = true` in local Room DB and writes the PDF bytes into `CvFileCache`.
* **In-App Preview (`WebView`):** Tapping `[CV]` loads `GET /cv-generate/html?jobId=...`.
* **Download PDF:** Tapping **"Download PDF"** in the app calls `GET /cv-generate/pdf?jobId=...`, persists the binary bytes into `vacancy_pdfs` (SQLite Room) for offline access, and writes the PDF into the Android device's public `Downloads` folder.

---

## 6. Application Code Modification Policy (Claude Prompting)

* **Strict Prohibition:** Do NOT directly edit or rewrite the code of the `job_searcher` application repository (Spring Boot backend, Chrome extension, web dashboard, database schema, or related infrastructure).
* **Action Directive:** Whenever a code change, bug fix, or new feature is identified as necessary for `job_searcher`, generate a clear, comprehensive, and ready-to-run prompt for **Claude** (including the problem statement, affected files/components, root cause diagnosis, and exact proposed implementation/logic), so that Claude can perform the code modifications.

