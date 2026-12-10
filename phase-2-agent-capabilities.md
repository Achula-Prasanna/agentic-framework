# Phase 2 — Agent Capabilities (tools, skills, structured hand-offs, hot reload)

Read `CLAUDE.md`, `ARCHITECTURE.md` and the Phase 1 code first. Post a short plan, then implement.

## Goal
Make specialists *able to do work*. They should call tools (against a mock ABC gateway),
load skills on demand, return structured results to the supervisor, and be editable
at runtime without a restart. Still no ABC, no storage, no HTTP API.

## In scope

### 2.1 Tool foundation
- Front matter gets `tools: [project.search, project.get, ...]`.
- `ToolRegistry`: resolves tool names to tool implementations. Prefer LangChain4j's own
  mechanisms: `@Tool` methods on Spring beans, `ToolSpecification`, and a `ToolProvider`
  that builds the tool set per agent (and later per user). Check the 1.24.1 APIs.
- Naming convention `<domain>.<action>` (e.g. `project.get`, `timesheet.search`). The
  registry rejects duplicate names. Startup validation fails if an agent references an
  unknown tool.
- Tool descriptions are written for the LLM: what it does, when to use it, what the
  arguments mean.
- Tool results are compact JSON (ids, names, statuses, key dates/amounts). Cap them with a
  configurable max result size; paginate lists. Details in 2.9 and `ARCHITECTURE.md` §8.5:
  `maxResultTokens` in tool metadata (default `agentic.tools.max-result-tokens=2000`),
  `limit`/`cursor` pagination, and an explicit truncation marker
  (`truncated`, `total`, `returned`, `nextCursor`, `hint`); never truncate silently.
- Tool errors go back to the LLM as a structured error, using LangChain4j's tool-error
  handling, so the agent can recover or explain. Never throw them at the user.
- Per-agent `limits.maxToolCalls` enforced (default 5), using LangChain4j's
  `maxSequentialToolsInvocations`.
- Every tool carries metadata `sideEffect: READ | WRITE`. In this phase only READ tools
  exist; the registry refuses to register WRITE tools until Phase 5.

### 2.2 ABC gateway SPI + mock
- `AbcGateway` interface split by module (e.g. `ProjectGateway`, `TimeGateway`,
  `ResourceGateway`), read-only methods only for now. Every method takes a `UserContext`
  first parameter (unused by the mock, required later for identity).
- `MockAbcGateway`: seeded fake data from JSON fixtures in `classpath:/mock-abc/`
  (several projects with tasks/milestones/health, time sheets incl. missing/rejected ones,
  resources with roles/skills/allocations, some overallocated).
- Tools call the gateway only. No data logic in tool classes beyond mapping to compact JSON.
- Initial READ tools (mock-backed): `project.search`, `project.get`, `project.tasks`,
  `project.health`, `timesheet.search`, `timesheet.get`, `timesheet.missing`,
  `resource.search`, `resource.allocation`, `resource.overallocated`.

### 2.3 Skills
- Layout: `skills/<name>/SKILL.md` with front matter `name` + `description` and a
  Markdown body of instructions. Optional extra reference files can sit in the same folder.
- Agents list `skills: [...]` in front matter. Validation fails on unknown skills.
- Progressive disclosure: the agent's system prompt contains only each listed skill's
  `name: description`. A `load_skill(name)` tool returns the full body, and only for
  skills listed for that agent.
- First check whether LangChain4j 1.24.1 has built-in skills support. If it does, use it
  and adapt the file format to it.
- Sample skills: `abc-response-style` (formatting, tables, units, periods, no made-up
  data), `project-health-rules` (how to read health indicators), `timesheet-policies`.

### 2.4 Structured specialist responses
- Specialists return `specialist-response-v1`: `status` (complete | needs_info |
  cannot_handle | error), `answer`, `entities` (type, id, name), `evidence`, `assumptions`,
  `confidence`, `missing_info`.
- Use LangChain4j structured output (POJO/record return type or JSON-schema response
  format) when the model supports it. Fall back to prompt instructions plus parsing for
  models that don't (declare this in the model profile capabilities).
- Java validates shape only. On invalid output, ask the model to repair it with bounded
  retries (configurable, default 2), then return `status=error`.
- Make sure the supervisor actually receives the envelope (check how the agentic module
  passes sub-agent output: `outputKey` / `AgenticScope`). Update the supervisor prompt so
  it uses `status`: re-route on `cannot_handle`, ask the user on `needs_info`, and never
  present `assumptions` as facts.
- The envelope has a token cap (`agentic.envelope.max-tokens=800`) because each one is copied
  into the planner's next step. It carries entity ids and evidence references, not raw tool
  data. An oversized envelope goes through the same repair loop (the model condenses it);
  Java never truncates it.

### 2.5 Filesystem definitions + hot reload
- `FileSystemDefinitionSource` (configurable directory) plus a `CompositeDefinitionSource`:
  classpath gives the defaults, and the filesystem overrides them by `id`.
- Hot reload with `WatchService`: debounce, reload all definitions, skills and prompts,
  validate, rebuild the full agent graph, and swap it in atomically (e.g. `AtomicReference`).
  In-flight requests finish on the old graph. If validation fails, keep the last good graph
  and log clear errors.
- Each definition gets a version (front matter `version`) plus a content hash. The
  facade's reply includes the graph version used.
- Make it possible to disable hot reload by config (for production).
- Conversation memory (2.8) lives outside the agent graph, so a graph swap keeps every
  conversation's transcript, summary and entity register. Only the planner's scratch memory
  starts fresh.

### 2.6 Request context plumbing
- `AgenticAssistant.chat(RequestContext ctx, String message)`, where `RequestContext`
  holds `conversationId`, `UserContext` (userId, displayName, locale), and an optional
  `PageContext` (entityType, entityId). Pass this through to tools. The page context goes
  into the supervisor's context as data (through the `page` contributor, 2.8). No identity
  resolution yet; the demo uses a fixed test user. `UserContext` also carries the timezone,
  so the context can state today's date.

### 2.7 Update the sample agents
- `project-`, `time-` and `resource-specialist` get their mock tools and skills. Their
  prompts now say to use the tools, cite entities, and never make up data.
- Keep `echo-custom` working.
- Add `conversation-history` (2.8) and `prompts/conversation-summary.md`.

### 2.8 Conversation memory and supervisor context
Design: `ARCHITECTURE.md` §8 (agreed 2026-12-10). Summary:
- **Transcript (L0):** a `ConversationTranscript` SPI with an in-memory implementation
  (persisted in Phase 4). Stores per turn: user message, final answer, agents invoked,
  envelopes/entities, timestamps.
- **Recent turns (L1):** last `agentic.memory.recent-turns=6` turns verbatim, trimmed by the
  context budget.
- **Rolling summary (L2):** updated by the `default` model profile after the turn is answered,
  only when turns leave L1, capped at `agentic.memory.summary-max-tokens=400`. The prompt is
  `prompts/conversation-summary.md`.
- **Entity register (L3):** built by Java from envelope `entities`; no LLM.
- **Recall (L4):** `conversation-history` sub-agent (definition file) with
  `conversation.search(query)` (lexical in this phase) and `conversation.getTurns(from, to)`.
  The supervisor LLM decides when to call it.
- **Per-turn supervisor context:** drop `supervisorBuilder.supervisorContext(...)`; declare
  `@V("supervisorContext")` on `ConversationalSupervisor` and pass the rendered context on
  every call.
- **Context template:** the supervisor definition's body is a template. A
  `ContextContributor` SPI (Spring beans) supplies named blocks (`user`, `page`,
  `recentTurns`, `summary`, `entities`), inserted with `{{context: name}}`, resolved like
  `{{include: name}}`. Every block is labelled as data. Order: policy, conversation data,
  newest turn last.
- **Planner memory:** token window (`agentic.memory.planner-max-tokens=2000`, replacing
  `agentic.memory.max-messages`) with `alwaysKeepSystemMessageFirst(true)`.
- **Scope hygiene:** a `beforeCall` hook clears `task` and every definition's `outputKey` at
  the start of each turn (key list derived from the definitions).
- **Specialists stay stateless:** no chat memory; they get their prompt, skills, date/locale,
  and the supervisor's `task`.

### 2.9 Context budgets
Design: `ARCHITECTURE.md` §8.5–8.6.
- Model profiles gain `contextWindow` and `maxOutputTokens`. Startup validation fails, naming
  the file, if an agent's budgets don't fit the profile it uses.
- `agentic.context.max-tokens=3000` for the supervisor context. When over budget, trim in a
  fixed order: older verbatim turns, oldest entity-register entries, then the summary down
  to its cap. User, page, date and policy are never cut.
- Token counting through LangChain4j's `TokenCountEstimator`; chars/4 where the model has no
  tokenizer.
- Log token usage per call through `ChatModelListener`, so budgets can be tuned with data.
- Optional: restorable offloading of over-cap tool results (`result://<id>` handle plus a
  generic `result.read(handle, cursor)` tool). Build only if 2.1–2.8 are done.

### Verify first (before coding 2.8–2.9)
- Does `chatRequestTransformer` run on every tool round trip of a specialist (needed to clear
  old tool results inside the loop)? If not, rely on `maxToolCalls` and result caps.
- Which `TokenCountEstimator` implementations ship in 1.24.1.
- User text containing `{{` inside rendered context data doesn't break LangChain4j's
  `PromptTemplate`.

## Out of scope
ABC integration, HTTP/SSE, storage (the transcript is in memory; persistence is Phase 4),
write tools, guardrails, MCP, UI, embedding-based recall (Phase 7), a separate cheap
summarizer profile.

## Acceptance criteria
1. "What's the health of project Apollo?" → project specialist calls `project.health`, and
   the answer matches the mock data.
2. "Who is overallocated next month and are they on Apollo?" → resource + project.
3. "Did I submit last week's timesheet?" uses the page/user context correctly.
4. Asking about data that doesn't exist gets "not found", not made-up data.
5. Editing a specialist's `.md` in the watched folder changes behavior with no restart. A
   broken edit keeps the previous graph working and logs the error.
6. An agent referencing an unknown tool or skill fails validation with the file name.
7. A model without native structured output still produces valid envelopes (fallback path tested).
8. Unit tests: registry, skills loading/restriction, envelope validation/repair, composite
   source override, reload swap. `@Tag("llm")` routing tests extended with tool cases.
9. After 10+ turns, asking about something from turn 2 is answered correctly, either from the
   summary/entity register or by the supervisor calling `conversation-history` (`@Tag("llm")`).
10. "What about that project?" right after discussing Apollo resolves to Apollo's id in the
    specialist's `task`.
11. The supervisor context changes every turn, the planner memory keeps exactly one system
    message in first position, and turn keys from the previous turn are gone (unit tests).
12. A specialist call contains only its system prompt and the current `task` (unit test).
13. The rendered supervisor context never exceeds `agentic.context.max-tokens`, and trimming
    follows the fixed order (unit test).
14. An over-cap tool result returns the truncation marker and the agent can page with
    `nextCursor` (unit test with the scripted model).
15. Startup fails with the file name when budgets don't fit a profile's `contextWindow`.
16. A hot-reload swap keeps the conversation's transcript, summary and entity register.
