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
  configurable max result size; paginate lists.
- Tool errors go back to the LLM as a structured error, using LangChain4j's tool-error
  handling, so the agent can recover or explain. Never throw them at the user.
- Per-agent `limits.maxToolCalls` enforced, using LangChain4j's sequential tool invocation
  limit if available.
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

### 2.6 Request context plumbing
- `AgenticAssistant.chat(RequestContext ctx, String message)`, where `RequestContext`
  holds `conversationId`, `UserContext` (userId, displayName, locale), and an optional
  `PageContext` (entityType, entityId). Pass this through to tools. The page context goes
  into the supervisor's context as data. No identity resolution yet; the demo uses a fixed
  test user.

### 2.7 Update the sample agents
- `project-`, `time-` and `resource-specialist` get their mock tools and skills. Their
  prompts now say to use the tools, cite entities, and never make up data.
- Keep `echo-custom` working.

## Out of scope
ABC integration, HTTP/SSE, storage, write tools, guardrails, MCP, UI.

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
