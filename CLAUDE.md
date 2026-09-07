## Reading Code & Architecture

`ARCHITECTURE.md` in the project root is a thin index only — it is split by subproject:
- `ARCHITECTURE_WEBAPP.md` (root) — backend/API/DB, prompts, LLM queue.
- `chrome-extension/ARCHITECTURE.md` — the extension + the LinkedIn Assistant/Browser Agent feature end-to-end.
- `android/ARCHITECTURE.md` — the Android app, sync API client.

1. Consult a subproject's `ARCHITECTURE.md` ONLY when that specific subproject is explicitly the target — named by the user, or the task is implementing new features/modifying structural boundaries (API, DB, core filters) within that subproject — or if you cannot deduce the project structure from the current file context. Do not read it for minor, localized edits, and do not load a subproject file the task doesn't touch.
2. If your code changes affect anything documented in a subproject's `ARCHITECTURE.md` (endpoints, tables, data flow, new modules), update that subproject's file immediately after finishing the code changes.
3. EXECUTE DIRECTLY: Do not pause to clarify your coding approach with the user unless the request is highly ambiguous or requires a destructive architectural shift.

## Database checks via MCP

Use the MCP postgres agent (`mcp__postgres__query` / `mcp__postgres__execute`) to verify DB state automatically.

- **Read-only queries (SELECT):** Run without asking confirmation.
  - STRICT RULE: Every SELECT query MUST include a "LIMIT 5" (or smaller) clause.
  - NEVER use "SELECT *". Select only the specific columns you need to verify.
- **Mutating operations (INSERT, UPDATE, DELETE, DROP, etc.):** You MUST show the exact SQL and ask for explicit user confirmation before executing.