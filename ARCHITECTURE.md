# Job Searcher — Architecture Index

This repo has three subprojects, each with its own `ARCHITECTURE.md`:

| Subproject | Location | File | What it covers |
|---|---|---|---|
| webapp | repo root (`src/`, `pom.xml`) | `ARCHITECTURE_WEBAPP.md` | Java/Spring Boot backend, PostgreSQL, Thymeleaf frontend, REST APIs, LLM queue, Knowledge Bank, prompts |
| chrome-extension | `chrome-extension/` | `chrome-extension/ARCHITECTURE.md` | Manifest V3 side panel/content script, LinkedIn Assistant & Browser Agent feature end-to-end, Facebook group post collector |
| android | `android/` | `android/ARCHITECTURE.md` | Native Android app, sync API client, offline AI Assistant, LinkedIn Notifications |

> **AI RULE:** This index has no subsystem detail — do not stop here. Load exactly the subproject file(s) relevant to the current task:
> - Task explicitly names or is scoped to one subproject (e.g. "in the Android app...", editing a file under `chrome-extension/` or `android/`, a webapp API/DB/prompt change) → load only that subproject's `ARCHITECTURE.md`.
> - Task is genuinely cross-cutting (e.g. changing the sync API contract, or the LinkedIn feature's backend+extension+Android integration) → load the specific files that touch, not all three by default.
> - No subproject is implied and the task is a minor, localized edit → don't load any of them; deduce structure from the current file context, per the project's `CLAUDE.md`.
