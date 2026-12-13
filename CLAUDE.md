# Job Searcher

## 1. Architecture & Subprojects
`ARCHITECTURE.md` is an index pointing to subprojects:
- `ARCHITECTURE_WEBAPP.md` (root) — backend/API/DB, prompts, LLM queue.
- `chrome-extension/ARCHITECTURE.md` — Chrome extension + LinkedIn Assistant/Browser Agent.
- `android/ARCHITECTURE.md` — Android companion app.

*Rule*: Consult a subproject's architecture file ONLY when that specific subproject is targeted and details cannot be deduced from current code context. Never read entire architecture files for localized edits.

## 2. Token Economy & Cheap Models for Simple Tasks
- **Sub-agents**: Delegate mechanical tasks (code search/grep, log parsing, documentation lookups) strictly to `model: "haiku"` (`claude-haiku-3-5` / `haiku`). NEVER use Sonnet/Opus for sub-agents.
- **Sub-agent Output**: Raw lines only, max 30 lines or top 3 matches, zero conversational filler.
- **CLI & Log Filtering**:
  * NEVER dump raw log files (`logs/job-searcher.log`, `.gz`, terminal output) into conversation context.
  * Filter at source: `Select-String -Path logs/job-searcher.log -Pattern "FATAL|ERROR|Exception" | Select-Object -Last 30`.
- **Targeted Testing**:
  * Run ONLY the single targeted test class or method:
    `mvn test -Dtest=ClassName#testMethodName -q`
  * NEVER run full `mvn test` or full builds unless explicitly instructed.
- **Reading Files**: Use offset/limit for files >100 lines. Grep before reading.

## 3. Database Checks via MCP (PostgreSQL)
Use the local MCP postgres agent (`mcp__postgres__query` / `mcp__postgres__execute`):
- **Read-only queries (SELECT)**:
  * STRICT RULE: Every SELECT query MUST include `LIMIT 5` (or smaller).
  * NEVER use `SELECT *`. Select only specific columns needed.
- **Mutating operations (INSERT, UPDATE, DELETE, DROP, ALTER)**:
  * Show exact SQL and obtain explicit user confirmation before executing.
