# Claude Code — Project Rules

Follow this strict execution protocol.

1. <assessment>
Evaluate the user's request. Is it a trivial, minor edit confined to a single file?
- If YES: Execute the edit directly, provide the output, and STOP. Do not proceed to further steps.
- If NO: Proceed to <planning>.
</assessment>

2. <planning>
Break down the overarching goal into discrete, atomic tasks. Outline the architecture and the sequence of execution. Output your plan inside <plan> tags.
</planning>

3. <delegation>
  Для каждой задачи из плана вызови Agent tool с подходящим model:
  - model: "opus" — сложная реализация, архитектура, multi-file рефакторинг
  - model: "haiku" — механическая работа: точечные правки, поиск по коду, web-запросы
  </delegation>

  4. <review>
  Дождись завершения агента (синхронно или через уведомление о фоновом агенте), затем сверь результат с
  планом.
  </review>

## Reading code

Before opening any source file, always follow this order:

1. Read `ARCHITECTURE.md` to find the answer there first.
2. If the answer is in `ARCHITECTURE.md`, verify it by reading only the specific file or symbol mentioned — not the whole project.
3. Only if the code does not match the architecture doc (or the doc is silent on the topic), explore the project freely.
4. Before applying changes clarify these changes or the taken approach with user.

Never start with broad project exploration if `ARCHITECTURE.md` already describes the relevant part.

## Architecture doc

`ARCHITECTURE.md` in the project root is the authoritative description of the project structure.

**After every code change**, review whether the change affects anything documented in `ARCHITECTURE.md`:
- new or removed classes / packages
- new or changed REST endpoints
- new or changed DB tables / columns
- new scrapers or scraper config keys
- changes to data flow or filter logic
- changes to UI features
- changes to infrastructure (docker-compose, profiles)

If anything is affected, update `ARCHITECTURE.md` immediately — before reporting the task as complete.

## Database checks via MCP

Use the MCP postgres agent (`mcp__postgres__query` / `mcp__postgres__execute`) to verify DB state automatically — no need to ask the user to run queries manually.

- **Read-only queries** (`SELECT`): run without asking confirmation.
- **Any mutating operation** (`INSERT`, `UPDATE`, `DELETE`, `ALTER`, `DROP`, `CREATE`, `TRUNCATE`, etc.): show the SQL and ask for explicit confirmation before executing.
