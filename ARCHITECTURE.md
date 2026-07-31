# Job Searcher — Architecture

> **AI RULE:** Read ONLY the "AI Fast-Path" section below. Do NOT read the Detailed Documentation, Package Structure, Database Schema, or Infrastructure rules below the line unless explicitly debugging those specific subsystems.

---

## ⚡ AI Fast-Path: Core Architecture & Constraints

**1. Tech Stack**
- Backend: Java 21, Spring Boot 3.3.5, Spring Data JPA (Hibernate `ddl-auto: update`).
- Database: PostgreSQL 16.
- Frontend: Thymeleaf, Bootstrap 5.3, Vanilla JS (`src/main/resources/static/api.js` is the sole `fetch` wrapper).
- External APIs: Gemini & Ollama (LLM integrations), various job board scrapers.

**2. Architecture Layers & Rules**
- `model`: JPA Entities.
- `repository`: Spring Data interfaces.
- `manager`: `@Transactional` wrappers for repositories. **RULE:** Always use Manager classes for DB writes, never Repositories directly.
- `service`: Business logic. Scrapers fan-out to `staging_jobs_<key>`, then drain/dedupe (by title+company) into `job_postings`.
- `web`: Controllers (Thymeleaf) and REST APIs (`/api/**`).

**3. LLM Processing Queue**
- **RULE:** NEVER block request threads for LLM calls.
- All LLM requests (CV-match, CV-generate, Translate) MUST ride `RateLimiterService.enqueuePersisted(...)`. This uses the shared `llm_processing_queue` table and a dedicated worker thread with exponential backoff for 429s.

**4. Database & Entity Constraints**
- **RULE:** Do NOT alter existing column types in JPA Entities. `ddl-auto: update` cannot alter types, requiring manual DB drops.
- IDs: Use application-generated UUIDs or DB-assigned BIGINTs where specified.

**5. Android Sync API (Port 8765)**
- Delivery is flag-based: `android_synced_at IS NULL` determines the delta, not timestamp cursors.
- Merges: Bi-directional toggles (e.g., `marked`) use `updated_at` (newer wins). Unidirectional flags (`applied`, `dismissed`) are first-write-wins.
- **AI Assistant offline mode:** `SyncResponse` also carries `geminiApiKey`/`geminiModels` (mirrored from `LLMGeminiEngine`/`js_properties`) and `kbDialoguePrompt` (same resolution as `KnowledgeBankDialogueController.getDialogueSettings`), plus `knowledgeBankDrafts` — the full current `DRAFT` queue, wire-shaped via `KnowledgeBankEntryDto`. Android caches the key/models/prompt in `SyncPreferences` and mirrors the drafts into a `knowledge_bank_entries` Room table (`KnowledgeBankEntryEntity`/`Dao`), then runs the whole multi-turn dialogue **on-device** against Gemini's `generateContent` REST endpoint directly (`android/.../ai/GeminiDialogueEngine`, a straight port of `KnowledgeBankDialogueService`'s prompt-building/two-JSON-shape parsing/`MAX_TURNS` cap) — so the "AI Assistant" tab (`AiAssistantFragment`) works fully independent of the webapp being reachable, using the same Gemini key/model cascade configured on `/llm-config`. The terminal outcome (`CONFIRMED`+`aiAssistantResult`, or `SKIPPED`) is written locally with `pendingResolution=true` and pushed back via `SyncRequest.knowledgeBankResolutions` (`KnowledgeBankResolutionDto`), applied server-side by `KnowledgeBankManager.applyAndroidResolution` before the next response is built — same first-write-wins, resend-until-acked idiom as `vacancyStatusUpdates`. `SyncManager.applyKnowledgeBankDrafts` never overwrites a `pendingResolution` row or a row with local not-yet-pushed `dialogueTranscript` progress, so a periodic background sync tick can't wipe an in-progress on-device dialogue.

**6. CV-Generate Knowledge Bank**
- `knowledge_bank_entries` (`KnowledgeBankManager`) stores `(project, skill) -> description` facts — NOT raw Q&A. All entry points below now feed the same `DRAFT`→dialogue→`CONFIRMED` lifecycle and the same `aiAssistantResult` column; only the reactive CV-generation chat additionally files an immediately-confirmed row (see below).
- The "project select + free-text answer" capture UI itself is a single shared widget, `openKnowledgeBankInterviewDialog(skill, onSave)` in `knowledge-bank-dialog.js` (project dropdown backed by `/api/candidate-projects`, prefill via `suggestKnowledgeBankProject`) — every call site below just supplies the `onSave(project, projectId, description)` closure that decides which endpoint and `jobId` (if any) to save against.
- **Four entry points, all producing `DRAFT` rows for the AI-assistant dialogue:**
  - `/profile`'s Knowledge Bank tab form, the "Check skills" unmatched-skill pills on the manual CV-generate modal (`cv-generate-manual.js`), and `/profile`'s Skill Gap tab "Add skill" button (`profile.js`, `GET /api/skills/gap`'s missing-skill rows) all call the same `KnowledgeBankController.upsert` (`source=MANUAL`, no `jobId` to key an `interview` row by): upsert-by-`(project, skill, jobId=null)` case-insensitive (`KnowledgeBankManager.upsertDraft`) — re-saving the same pair overwrites in place (edit-in-place UX) but always resets the row to `DRAFT` and clears any previous `aiAssistantResult`/`dialogueTranscript`, since freshly-typed text needs a fresh dialogue. The manual-CV-generate "unmatched skills" come from `CvMatchService.enqueueManual`/`computeManual` — a stateless analogue of the per-job CV-match score (`POST /api/jobs/cv-match/manual` + `GET .../manual/poll/{id}`, same `RateLimiterService.enqueuePersisted` idiom as `CvGenerationService.enqueueManual`) that scores a pasted description against the CV key points and returns `{score, matches, differences, requiredSkills}` directly instead of persisting onto a `JobPosting` row; only `differences` (required-but-unmatched skills) drives the pill area.
  - The CV-match modal's "interview me about this skill" button (`cv-match.js` → `POST /api/knowledge-bank/interview`): always **inserts** a new `status=DRAFT` row (`KnowledgeBankManager.createDraft`, never upserts — re-interviewing an already-`CONFIRMED` pair leaves the old fact live while a fresh dialogue runs) and snapshots the vacancy's description into `vacancyText`.
  - The reactive CV-generation clarification chat (`CvGenerationService.answerClarifications`, when `CvGenerationService` can't confidently map a vacancy skill onto a MASTER CV project and returns a `clarifications` JSON `{project, skill, question}` instead of a CV, answered via `cv-generate.js`): writes **two** rows per answer — an immediately-confirmed one (`KnowledgeBankManager.upsert`, `source=DIALOGUE`, upsert-by-`(project, skill, jobId)`) so the CV regeneration that runs right after has the raw answer available without waiting on a dialogue, **and** a `DRAFT` row (`createDraft`) queued for the AI assistant to deepen for future generations of this project/skill. Two rows per answer is intentional, not a dedup bug.
- All `DRAFT` rows, regardless of origin, are walked the same way: the app-wide "AI assistant" corner widget (`ai-assistant.js`, imported on every page — no shared Thymeleaf layout exists, so it's wired into each template individually) polls the `DRAFT` queue (`GET /api/knowledge-bank/pending`) one entry at a time via `KnowledgeBankDialogueService` — the first genuine multi-turn LLM feature in the codebase. Each turn is its own `RateLimiterService.enqueuePersisted(RequestType.KB_DIALOGUE, ...)` round-trip (`KnowledgeBankDialogueController`: `POST .../dialogue/turn` → `202 {id}`, `GET .../dialogue/poll/{id}`, same idiom as CV-generate) since every `LLMAbstractEngine` call is stateless per request (Ollama hits `/api/generate`, never `/api/chat`) — the running transcript lives in `dialogueTranscript` (JSON array, same raw-blob-in-TEXT-column shape as `GeneratedCv.pendingClarifications`) and is resent in full each turn. `MANUAL`-origin drafts have no `vacancyText` (null-safe: the prompt just carries an empty vacancy block), so their dialogue is ungrounded but otherwise identical. A hard `MAX_TURNS=6` cap force-finalizes deterministically without a further LLM call; the model itself is instructed to finalize early on a candidate reply that means "stop now" (any phrasing) or a per-question `skipped` turn (the "не знаю / пропустить" quick-action, which skips just the current question — the dialogue continues or finalizes on what's left). Separately, `POST /api/knowledge-bank/dialogue/skip` (`KnowledgeBankManager.skip`) is a terminal, whole-entry "decline this interview" action ("Пропустить совсем" in the widget) that sets `status=SKIPPED` — distinct from the per-question skip, this ends the entry for good with no `aiAssistantResult`, dropping it out of both the `DRAFT` queue and the confirmed bank. However the dialogue ends, it only ever proposes a `summary` — `POST /api/knowledge-bank/dialogue/confirm` (`KnowledgeBankManager.finalizeDialogue`) is the other terminal, synchronous, no-LLM write, setting `aiAssistantResult` and flipping `status=CONFIRMED` on the candidate's explicit Save click.
- The confirmed bank (`KnowledgeBankManager.findAllConfirmed()`, backed by a **positive-inclusion** query: `status IS NULL` (legacy rows) or `status = 'CONFIRMED'` — deliberately not "anything that isn't `DRAFT`", so `SKIPPED` and any future status are excluded by construction rather than by remembering to list them) is injected into every CV-generate prompt (`CvGenerationService.knowledgeBankBlock()`) as authoritative ground truth — never ask about or fabricate a `(project, skill)` pair already in the bank. Each line prefers `aiAssistantResult` over `description` when a dialogue has finalized one.
- **Combine/revert** (`/profile` Knowledge Bank tab bulk action, row checkboxes only selectable on `CONFIRMED`/legacy-null rows): selecting 2+ rows (no longer required to share one `skill`) enables "Combine", which first opens a client-side dialog (`profile.js#openCombineSkillDialog`) asking for the resulting skill name — prefilled with the skill of whichever row was checked first (insertion order of the `kbSelectedIds` `Set`) — with "Подтвердить"/"Отмена" (Cancel does nothing); the input is rejected client- and server-side if blank or containing whitespace (would break the `&skill` Master CV autocomplete parser, which stops a mention at the first whitespace). On confirm, `KnowledgeBankController.combine` (body `{ids, skill}`, 400 on a blank/whitespace-containing skill) → `KnowledgeBankCombineService` (`RequestType.KB_COMBINE`, same enqueue/`POST .../combine` → `202 {id}`/poll `GET .../combine/poll/{id}` idiom as every other LLM call) asks the LLM to merge the selected descriptions (preferring `aiAssistantResult` over `description` per source, like the CV-generate prompt does) into one text under the candidate-typed skill, then `KnowledgeBankManager.combine` atomically inserts a new `CONFIRMED`/`source=COMBINED` row (named `resultSkill`, not the sources' original skill) and flips every source row to `status=DEPRECATED` — excluded from `findAllConfirmed()` by the same positive-inclusion query (line above) but kept, not deleted. `KnowledgeBankCombineService.renameSkillInMasterCv` then best-effort swaps any leftover `&oldSkill` mention or manual `**oldSkill**` bold in the Master CV text (`candidate_profile_text` in `js_properties`) over to the new name for every merged-away skill that differs from it, so combining doesn't orphan references already written into the CV. `POST /api/knowledge-bank/{id}/revert` (synchronous, no LLM) flips a single `DEPRECATED` row back to `CONFIRMED`; the "revert" icon only renders on `DEPRECATED` rows and disappears once reverted since the status no longer matches — a revert does **not** undo the Master CV rename.
- `KnowledgeBankEntry.project` stays free text (an optional `projectId` FK-by-convention to `candidate_projects.id` is stored as a best-effort hint alongside it — NOT stable, since `CandidateProjectManager.replaceAll` wholesale-replaces every row on each master-CV re-parse, so it must never be joined against). Both manual entry points (`/profile`'s form, the CV-match interview widget) offer the project as an explicit dropdown, not typing: `candidate_projects` (`CandidateProjectManager`) is a derived cache of every distinct project/work-experience block in the master CV, each one explicitly delimited by the candidate with a `<project name="...">...</project>` tag (see `candidate_profile_text` in `default-values.yml`). `CandidateProjectService.ensureParsed()` re-extracts the `name` attributes with a plain regex on every `GET /api/candidate-projects` call and only rewrites the DB catalog when the ordered label list actually changed — synchronous, no LLM call, no queue (response shape is `{projects: [{id, label}]}`). Both dropdowns keep a manual "Other" fallback input for projects missing a tag or with a blank name. `cv_generate_prompt` treats the tags themselves as boundary markers to strip from the output (like the citation-marker rule) and uses them to scope the `&skill` Knowledge Bank verbatim-insertion lookup (rule 9) to the enclosing project.

**7. User-editable LLM prompts**
- Every LLM prompt text in the app (there is no more "fixed internal plumbing" tier — all prompt TEXT is user-editable; only the code that parses each model's structured response, e.g. JSON-shape contracts, turn-taking caps, is fixed) follows one identical pattern: a `PROMPT_KEY` constant on the owning service, an override row in `js_properties` (edited via a `GET`/`PUT /api/xxx-settings` pair), a factory default in `default-values.yml` surfaced through `DefaultValuesConfig.getXxx()`, and a `GET /api/xxx-settings/default` endpoint (returns the yml text only, never touches `js_properties`) backing each field's "Сбросить к дефолту" button. Resolution at call time is always `jsPropertyManager.findById(KEY).map(JsProperty::getValue).filter(v -> !v.isBlank()).orElse(defaultValuesConfig.getXxx())`.
- The 7 keys: `candidate_profile_text` (master CV, not a prompt but same yml/reset mechanism — work-experience blocks are delimited by `<project name="...">...</project>` tags, see above), `cv_generate_prompt`, `cover_letter_generate_prompt`, `cv_match_prompt`, `cv_generate_reviewer_prompt` (optional drafter/reviewer second pass), `cv_generate_clarification_prompt` (the `{"clarifications":[...]}` contract — editing it must preserve that JSON shape, `CvGenerationService` hard-parses it), `kb_dialogue_prompt` (must keep instructing the model to reply with exactly `{"stage":"question",...}` or `{"stage":"sufficient",...}` — `KnowledgeBankDialogueService.parseTurn` hard-parses that shape).
- All editing UI lives on `/cv` (`cv.html`/`cv.js`) except the master CV text, which is `/profile`. `CvController` hosts every `/api/xxx-settings` triplet, including the Knowledge-Bank-dialogue one's controller-specific home on `KnowledgeBankDialogueController` (`/api/knowledge-bank/dialogue/settings`) since that's where its other endpoints already live.

---

## 🛑 Detailed Documentation (HUMAN ONLY)
> **AI RULE:** STOP READING. Do not parse below this line for standard implementation tasks.

## Overview
Spring Boot 3.3.5 / Java 21 application that scrapes multiple job boards, stores postings in PostgreSQL, and displays them via a Thymeleaf web UI with server-side filtering and Telegram notifications.

## Static Resources
JavaScript and CSS files are served from `src/main/resources/static/` by Spring Boot's static resource handler:

| File | Description |
|---|---|
| `api.js` | Exports `apiFetch(url, options)` — the sole entry point every frontend file uses instead of raw `fetch`...

## Tech Stack
| Layer | Technology |
|---|---|
| Framework | Spring Boot 3.3.5 |

## Package Structure
```text
com.jobsearcher
├── config/

Android App (android/)
Separate Android project in android/ subdirectory. Java, min SDK 26, targets API 35.

Database Schema

Data Flow

Scrapers

Sync API (port 8765)

Configuration

UI Features (vacancies.html)

Infrastructure
