## Reading Code & Architecture

# ULTRA-STRICT TOKEN ECONOMY PROTOCOL
1. <assessment> You (the main agent) MUST execute all coding, refactoring, and file modifications directly. Do NOT delegate coding tasks.
2. <planning> Keep planning extremely brief (1-2 sentences maximum). Output inside <plan> tags.
3. <delegation> Spawn sub-agents ONLY for read-only mechanical tasks: searching code (grep), parsing logs, or reading docs.
- USE ONLY: "claude-3-5-haiku-latest". NEVER delegate to "sonnet" or "opus".
- Sub-agents must return ONLY raw data/lines with zero conversational filler.
4. <review> Integrate fetched data immediately and proceed with direct execution.

`ARCHITECTURE.md` in the project root is the authoritative structural guide.
1. Consult `ARCHITECTURE.md` ONLY when implementing new features, modifying structural boundaries (API, DB, core filters), or if you cannot deduce the project structure from the current file context. Do not read it for minor, localized edits.
2. If your code changes affect anything documented in `ARCHITECTURE.md` (endpoints, tables, data flow, new modules), update `ARCHITECTURE.md` immediately after finishing the code changes.
3. EXECUTE DIRECTLY: Do not pause to clarify your coding approach with the user unless the request is highly ambiguous or requires a destructive architectural shift.

## Database checks via MCP

Use the MCP postgres agent (`mcp__postgres__query` / `mcp__postgres__execute`) to verify DB state automatically.

- **Read-only queries (SELECT):** Run without asking confirmation.
  - STRICT RULE: Every SELECT query MUST include a "LIMIT 5" (or smaller) clause.
  - NEVER use "SELECT *". Select only the specific columns you need to verify.
- **Mutating operations (INSERT, UPDATE, DELETE, DROP, etc.):** You MUST show the exact SQL and ask for explicit user confirmation before executing.