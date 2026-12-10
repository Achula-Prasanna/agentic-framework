# Phase 2 report: agent capabilities

Phase 2 made the specialists able to do work and the supervisor able to hold a conversation. Built in nine steps on
`main` (commits `d160161` … step 9), `mvn verify` green at every step. Design rationale: `ARCHITECTURE.md` §8–§12.

## What was built

| Step | Delivered |
|---|---|
| 1 | `RequestContext` (conversation, `UserContext` with locale and time zone, optional `PageContext`) passed into the AgenticScope every turn |
| 2 | Tool foundation: `ToolSource` SPI, `BeanToolSource` (`@Tool` beans), `ToolCatalog`; agents get tools by domain (`domainHint` in the tool's metadata, `domains:` in the agent), never by name; tools without MCP's `readOnlyHint: true` refused; result caps with an explicit truncation marker; graceful per-call tool budget; structured tool errors |
| 3 | Module `agentic-abc`: `ProjectGateway`/`TimeGateway`/`ResourceGateway` SPI, `MockAbcGateway` on relative-date JSON fixtures, the ten `abc_` read tools with paging |
| 4 | Skills with `langchain4j-skills` (`SKILL.md`, `activate_skill`, `read_skill_resource`), per-agent subsets, startup validation |
| 5 | `specialist-response-v1` envelope: JSON schema or prompt fallback per model profile, guardrail repair, `status=error` after exhausted repairs, envelopes returned to the host |
| 6 | Memory layers (transcript, recent turns, rolling summary, entity register, `conversation-history` recall agent), `ContextContributor` SPI and per-turn supervisor context template, planner token window, scope hygiene, date/locale for specialists |
| 7 | Budgets: `contextWindow`/`maxOutputTokens` on profiles, supervisor-context trimming in a fixed order, startup fit check, per-call token usage log |
| 8 | Override folder on disk (agents, prompts, skills), hot reload with atomic graph swap, last-good-graph on errors, definition and graph versions |
| 9 | Sample polish (demo `/reload`, graph version, envelope summary), acceptance tests, this report |

Tests: 120 in `agentic-core`, 16 in `agentic-abc`, 2 in `agentic-sample` (scripted `ChatModel`, no LLM), plus
`@Tag("llm")` tests (`RoutingLlmTest`, `PhaseTwoLlmTest`) run with `mvn verify -Pllm`.

## Acceptance criteria

| # | Criterion | Status |
|---|---|---|
| 1 | Apollo health via `abc_get_project_health`, matches mock data | Scripted: `AbcToolsAgentTest`. Real model: `PhaseTwoLlmTest` (**not run yet**) |
| 2 | Overallocated next month and on Apollo → resource + project | `PhaseTwoLlmTest` (**not run yet**); data verified in `MockAbcGatewayTest` |
| 3 | "Did I submit last week's timesheet?" uses user context | Tools read the user from the scope (`AbcToolsTest`); dates reach specialists (`ContextRenderingTest`); end to end: `PhaseTwoLlmTest` (**not run yet**) |
| 4 | Missing data → "not found", nothing made up | `not_found` reaches the model (`AbcToolsAgentTest`); wording: `PhaseTwoLlmTest` |
| 5 | Edit in watched folder changes behaviour without restart; broken edit keeps previous graph | `HotReloadTest` |
| 6 | Unknown skill fails naming the file; agent whose domains have no tool warns naming the file; new tool with a matching domain reaches the agent | `AgenticSystemTest` |
| 7 | Model without structured output still produces valid envelopes | `AgenticSystemTest` (fallback and schema paths) |
| 8 | Unit tests for registry, skills, envelope, composite override, reload swap; LLM routing tests with tool cases | Done; LLM cases added, **not run yet** |
| 9 | Turn-2 fact recalled after 10+ turns | `PhaseTwoLlmTest` (**not run yet**); summary and recall tools unit-tested |
| 10 | "That project" resolves to Apollo's id in the task | Entity register in context: `AgenticSystemTest`; in the task: `PhaseTwoLlmTest` (**not run yet**) |
| 11 | Context changes each turn, one system message first, previous turn keys gone | `AgenticSystemTest` |
| 12 | Specialist call has only its prompt and task | `AgenticSystemTest` |
| 13 | Context never exceeds the budget; fixed trimming order | `ContextBudgetTest` |
| 14 | Over-cap result → marker; paging with `nextCursor` | `AgentToolProviderTest`, `AbcToolsAgentTest` |
| 15 | Startup fails naming the file when budgets don't fit | `BudgetCheckTest` |
| 16 | Hot-reload swap keeps transcript, summary, entities | `HotReloadTest` |

**The `@Tag("llm")` tests have not been run**: no model server was reachable from the build machine. Run
`mvn verify -Pllm` with LM Studio (or set the `openai` profile) before signing Phase 2 off; failures there are
findings about the model, the agent descriptions or the prompts, not about Java.

## Decisions and why

- **Tools are bound by domain**: a tool's `domainHint` (one or several domains) against an agent's `domains`, never
  listed by name, so tools added to ABC (or an MCP server) reach the right agents without editing files. Only tools
  with MCP's standard `readOnlyHint: true` are admitted; a missing hint counts as not read-only.
- **ABC-specific code lives in `agentic-abc`**, keeping `agentic-core` a generic framework.
- **Specialists stay stateless**; the supervisor owns the conversation (orchestrator-worker). Continuity comes from
  memory layers outside the agent graph, which is also why hot reload keeps conversations.
- **The supervisor definition is a template** filled by `ContextContributor` beans; wording stays in files.
- **Budgets are checked by worst-case arithmetic** at startup and enforced by trimming the supervisor context;
  tool results are capped, never silently cut; envelopes are repaired, never truncated.
- **Hot reload rebuilds the whole graph** (LangChain4j's supervisor can't change sub-agents) and swaps it
  atomically; each request uses one snapshot.

## LangChain4j gaps and findings

Recorded in `ARCHITECTURE.md` §4/§6; the main ones:

1. `maxToolCallingRoundTrips` throws when exceeded → our graceful per-call budget.
2. Sync defaults rethrow argument errors and hallucinated tool names → structured error handlers.
3. `new DefaultToolExecutor(object, method, method)` returns raw exception messages to the model (leaks
   internals) → executors built like `AiServices` does (`propagateToolExecutionExceptions(true)`).
4. `ClassPathSkillLoader.loadSkills` fails without naming the bad skill and reads one classpath root → per-folder
   loading.
5. The planner shows sub-agent output as `toString()` → the envelope's `toString()` is its JSON.
6. At `maxAgentsInvocations` the last sub-agent output becomes the answer → we show the envelope's `answer`.
7. Listeners are not notified of results returned by an error handler → the handler records the envelope itself.
8. `supervisorContext(...)` is written once per scope → passed per call through `@V("supervisorContext")`.
9. Sub-agents are fixed at `build()` → whole-graph rebuild on reload.
10. `AgentBuilder` doesn't expose `chatRequestTransformer` → old tool results can't be cleared inside a specialist's
    loop; bounded by `maxToolCalls` and result caps instead.

## Known limitations

- Mock data only; `UserContext` is not used for visibility by the mock (Phase 3 must).
- Transcript and summaries are in memory (Phase 4 persists them); a released conversation (ended or idle past
  `agentic.memory.idle-timeout`) is forgotten.
- The chat thread pool is not bounded; concurrency is limited only by the host's callers. *Resolved in Phase 3a.*
- Recall search is lexical (Phase 7: embeddings behind the same tools).
- The fit check is deliberately pessimistic (`maxToolCalls` × result cap); small local context windows need lower
  limits. The summarizer call is not part of the check.
- Hot reload does not reload `models.yaml`, tools or Spring properties. On macOS the JDK `WatchService` may poll,
  so a reload can start a few seconds after the edit.
- No restorable offloading of over-cap tool results (deferred, decided 2026-12-10).
- The LLM sees no tool-call count in its context; it learns about the budget only when a call is refused.

## Open questions for Phase 3

1. Can our configuration, imported into ABC's Spring context, see ABC's embedded `@Tool` beans? If yes, our mock
   `abc_…` tools and ABC's must not both be active: the catalog fails on duplicate names by design. Use ABC's
   tools, or keep ours on a real gateway — to be decided in the Phase 3 discovery (`docs/abc-integration-discovery.md`).
2. Do ABC's embedded tools carry `readOnlyHint` (and can they carry `domainHint`), or must the ABC tool source add them?
3. Does ABC's MCP server copy `@Tool(metadata)` into `_meta` (only relevant for external clients)?
4. Should hot reload be on in production ABC, and who may write the override folder?
5. Which model and context window will ABC use? The budgets (3000 context, 2000 per tool result, 5 calls) should be
   tuned with the usage log and the routing evals on that model.
