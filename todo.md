# TODO

## LLM fit-score per vacancy (deferred)

Score a single job against the candidate profile (`candidate_profile_text`/`candidate_skills`, added by the skill-gap feature) via Gemini, on demand from the vacancy page.

Open design questions to resolve before building:
- Extract a shared `GeminiService` out of `TranslateController`'s inline `RestTemplate` call (currently brittle — unchecked casts, no null-safety on empty `candidates`), reused by both translate and fit-score.
- Response format: plain two-line text (score + summary), consistent with this codebase's lack of JSON-mode usage — or worth revisiting.
- New nullable `fitScore`/`fitSummary` columns on `JobPosting` — must be mirrored onto `ArchivedJobPosting` (constructor + `toJobPosting()`) or the score silently disappears when a job is archived via `POST /api/jobs/compact`.
- New endpoint `POST /api/jobs/fit-score?jobId=`, same shape as the existing `POST /api/jobs/refresh?jobId=&url=`.
- Out of scope even when built: sortable fit-score column on `/vacancies`, staleness/cache tracking, bulk scoring.
- Separate pre-existing issue, not part of this feature: `job-searcher.translate.api-key` is currently a literal secret hardcoded in `application.yml` rather than `${GEMINI_API_KEY:}` — worth fixing given fit-score would increase call volume against that key, but a deploy/secrets change, not bundled here.
