# Architecture — Phase 1

All LangChain4j APIs named here were checked against the `1.24.1` git tag of `langchain4j/langchain4j`, which
contains `langchain4j-agentic` at version `1.24.1-beta34`.

## 1. Who decides what

| Concern | Owner | Where |
|---|---|---|
| Understanding intent, choosing agent(s), ordering calls, writing each agent's `task` | **LLM** (LangChain4j supervisor) | `SupervisorPlanner` / `PlannerAgent` inside LangChain4j, steered by `abc-supervisor.md` |
| Answering small talk, asking one clarifying question, writing the final answer | **LLM** (supervisor) | `done` action + `response` argument, returned by `SupervisorResponseStrategy.SUMMARY` |
| Domain answers | **LLM** (specialists) | untyped LangChain4j agents built from the `.md`/`.json` files |
| Loading, parsing and validating definitions | Java | `ClasspathDefinitionSource`, `DefinitionParser`, `PromptIncludes`, `DefinitionValidator` |
| Building agents and wiring models | Java | `AgenticSystemBuilder`, `ModelRegistry`, `ModelProvider`s |
| Limits | Java config, enforced by LangChain4j + Java | `maxAgentsInvocations` (LangChain4j), wall-clock timeout (`AgenticAssistant`) |
| Reporting which agents ran | LangChain4j listener | `InvocationRecorder` (an `AgentListener`) |

There is no `if/else`, `switch`, keyword or regex intent logic anywhere in Java. The only regex parses the
`{{include: name}}` directive syntax. The only `switch` statements are on the *definition* type
(`supervisor`/`specialist`/`custom`), to choose which LangChain4j builder to call.

## 2. Request flow

```
AgenticAssistant.chat(RequestContext ctx, msg)
  └─ ConversationalSupervisor.chat(@MemoryId conversationId, @V("request") msg,
                                   @V("requestContext") ctx)                       ← LangChain4j proxy
       AgenticScope per conversationId (in memory)
       loop (≤ maxAgentsInvocations):
         PlannerAgent (supervisor model + chat memory) → {"agentName": X, "arguments": {"task": ...}}
         X == "done" → return arguments.response          (SUMMARY strategy)
         else invoke sub-agent X(task)                    (untyped LLM agent or non-AI custom agent)
  └─ InvocationRecorder.drain(conversationId) → invokedAgents
```

## 3. LangChain4j features used

| Feature (1.24.1-beta34) | Used for |
|---|---|
| `AgenticServices.agentBuilder()` → `UntypedAgentBuilder` | Specialists built from files, with **no Java interface per agent**. Name, description, `systemMessage`, `userMessage("{{task}}")`, `inputs(AgentArgument)` and `chatModel` all come from the file and its profile. Untyped agent support exists in this version, so no generic interface of our own was needed. |
| `AgenticServices.nonAiAgentBuilder(fn)` → `AgenticScopeFunction` | Custom Java agents. This is LangChain4j's own non-AI agent mechanism, and it accepts a name, description and inputs, so the file's description reaches the supervisor. |
| `AgenticServices.supervisorBuilder(Class)` | The supervisor: `subAgents`, `chatModel`, `chatMemoryProvider`, `supervisorContext`, `responseStrategy(SUMMARY)`, `maxAgentsInvocations`, `listener`. |
| `@MemoryId` on the supervisor interface | One AgenticScope and one planner chat memory per conversation. |
| `MessageWindowChatMemory` (in-memory store) | Conversation memory, as a message window per conversation id. |
| `AgentListener` with `inheritedBySubagents() = true` | Collects invoked agent names per conversation. |
| `AgentInstance.subagents()` on the built supervisor | Tests and the demo read the registered sub-agents back from LangChain4j. |
| `OpenAiChatModel` + `JdkHttpClientBuilder` | Models, on the JDK HTTP client. |
| `@Tool(metadata=…)`, `ToolSpecifications.toolSpecificationFrom`, `DefaultToolExecutor.builder()` | Tool specs and executors for `@Tool` beans, with our tags read from `ToolSpecification.metadata()`. |
| `ToolProvider` / `ToolProviderResult` on `UntypedAgentBuilder.toolProvider` | Per-specialist tool set, resolved at the start of every agent call. |
| `toolExecutionErrorHandler`, `toolArgumentsErrorHandler`, `hallucinatedToolNameStrategy`, `maxToolCallingRoundTrips` | Tool errors go back to the model as structured JSON; round trips are a backstop. |
| `SimpleToolSearchStrategy` | Specialists with `tools.search: true`. |
| `OpenAiTokenCountEstimator` | Measuring tool results against their cap. |
| `AgenticScope` as a `@Tool` parameter | Tools read the `RequestContext` (current user) from the scope; LangChain4j injects it and leaves it out of the spec. |
| `langchain4j-skills`: `ClassPathSkillLoader`, `FileSystemSkillLoader`, `Skills.from(subset)`, `formatAvailableSkills()`, `toolProvider()` | Skills (§10): loading `SKILL.md`, the per-agent list in the prompt, `activate_skill` / `read_skill_resource`. |
| `UntypedAgentBuilder.returnType(SpecialistResponse.class)`, `Capability.RESPONSE_FORMAT_JSON_SCHEMA` | Envelope (§11): JSON schema for models declaring structured output, LangChain4j's format instructions otherwise. |
| `OutputGuardrail` (`successWith(text, result)`, `reprompt`) + `OutputGuardrailsConfig.maxRetries` | Reading a specialist's reply, one repair, grounding (§11); the parsed record is handed back, so LangChain4j's parser isn't used. |
| `JsonParsingUtils.extractAndParseJson` (public class in an `internal` package: re-check on upgrade) | Finding the JSON object inside a reply with text around it (specialist replies and supervisor plans). |
| Supervisor `errorHandler` → `ErrorRecoveryResult.result(...)` | A specialist still ungrounded after its retries becomes `status=error` for the planner instead of failing the turn. |
| `@V("supervisorContext")` on the supervisor method, `supervisorBuilder.beforeCall`, `TokenWindowChatMemory.alwaysKeepSystemMessageFirst(true)` | Per-turn supervisor context, turn-key clearing, planner token window (§8.9). |
| `AgentBuilder.systemMessageTransformer(BiFunction<String, InvocationContext, String>)` | Today's date, time zone and locale appended to specialist prompts per call, read from the scope's `RequestContext`. |
| `PromptTemplate` | Rendering the summarizer and specialist-context prompt files. |
| `ChatModelListener` (via `ChatModel.listeners()`), `TokenUsage` | Per-call token usage log, attributed to the running agent. |
| `PlannerAgent`'s `@SystemMessage` (read by reflection) | Measuring LangChain4j's fixed planner prompt for the supervisor fit check. |
| `ChatMemoryAccess`, `AgenticScopeAccess` on `ConversationalSupervisor` | Tests read the planner memory and scope. |
| `ToolErrorVisibleToLlm` | `ToolFailure` implements it; the error handler shows the message of any such exception (e.g. `activate_skill` with an unknown name). |

Considered but not used:

- The **declarative API** (`@SupervisorAgent`, `@Agent` on interfaces, `createAgenticSystem`) needs one Java
  interface per agent, which contradicts "file only".
- **`langchain4j-skills`** for agent definitions: it loads `SKILL.md` *skills*, which are instructions for one
  agent, not agents. (It is used for skills since Phase 2, §10.)
- **`AgentsRegistry`** is a ServiceLoader SPI for discovering agents. It's a candidate for later phases.

## 4. Custom code and why it was needed

| Custom code | Why LangChain4j doesn't cover it |
|---|---|
| `AgentDefinition`, `DefinitionSource`, `ClasspathDefinitionSource`, `DefinitionParser` | LangChain4j has no file-based (md/json) agent definition format. |
| `PromptIncludes` | No prompt-fragment include mechanism. `PromptTemplate` substitutes variables but doesn't include files. |
| `DefinitionValidator` | Startup validation of *our* format: unique ids, profiles, exactly one supervisor, handlers. |
| `ModelProfiles`, `ModelProvider`, `ModelRegistry`, `OpenAiCompatibleModelProvider` | LangChain4j has a builder per provider, but no named-profile configuration or provider registry outside Spring Boot starters, and Boot is excluded. |
| `ConversationalSupervisor` (one small interface) | The built-in `SupervisorAgent` interface has no `@MemoryId`, so every call would get a new, ephemeral scope and no memory. |
| `CustomAgent` (one method) | A Spring-friendly contract for the bean. It's adapted to LangChain4j's `nonAiAgentBuilder`, so no custom agent runtime is involved. |
| `InvocationRecorder` | Thin `AgentListener` keyed by memory id. `AgentMonitor` exists but is aimed at HTML reports and whole executions; a per-turn list was simpler. |
| `TurnExecutor`, `TurnHandle`, `TurnListener`, `TurnStats`, `ExecutionSettings` (package `execution`) | LangChain4j runs an agentic system synchronously on the calling thread: no wall-clock limit for a whole run, no concurrency limits, no cancellation, no run-level events (§14). |
| `AgenticFrameworkConfiguration` (wiring), `AgenticSettingsConfiguration` (one settings bean per `agentic.*` group), `@EnableAgenticFramework` | No plain-Spring integration (only Boot starters, which are excluded). |
| `AgenticAssistant` (turn flow: submit, chat, confirm, cancel, end) with package-private `ConversationMemory` (summaries, activity, context data) and `ProposalTracker` (proposals per turn, withdrawal, reopening) | The facade the host calls; split by concern so each piece reads on its own. |
| `ToolSource`, `BeanToolSource` | LangChain4j scans tools only from objects handed to `AiServices.tools(...)`; there is no Spring bean scan and no common interface for "a supplier of specs + executors" that MCP could implement later. |
| `ToolCatalog`, `ToolMetadata` | LangChain4j has no domain-based tool selection. `McpToolProvider.filter` exists for MCP only; selection over all sources by our metadata keys is ours. |
| `AgentToolProvider` + `GuardedToolExecutor` (per-call tool budget, result cap) | `maxToolCallingRoundTrips` **throws** when exceeded, failing the whole turn. Our per-invocation counter answers the model with `tool_budget_exhausted` so it can still reply with what it has. LangChain4j has no tool-result size cap. |
| `agentic-abc`: `ProjectGateway`, `TimeGateway`, `ResourceGateway`, `Page`/`PageRequest`, `MockAbcGateway`, `ProjectTools`/`TimeTools`/`ResourceTools` | ABC-specific, not a LangChain4j concern. A separate module keeps `agentic-core` generic; the tools are plain LangChain4j `@Tool` beans. |
| `SkillLibrary` | LangChain4j loads skills but doesn't validate names/descriptions, check references from definitions, or read a location setting. Folders are loaded one by one (`loadSkill`) because `loadSkills` fails without naming the bad skill and reads only one classpath root. |
| `SpecialistResponse`, `SpecialistResponses`, `SpecialistResponseGuardrail`, `EnvelopeSettings` | The envelope format is ours. Validation is shape only. `toString()` is the compact JSON because LangChain4j's planner shows `output.toString()` to the LLM. |
| `ConversationTranscript` (+ in-memory), `Turn`, `ConversationSummary`, `EntityRegister`, `ConversationSummarizer`, `MemorySettings` | LangChain4j's `ChatMemory` stores messages for one model; it has no transcript of user-facing turns, no rolling summary of a multi-agent conversation and no entity register. |
| `ContextContributor`, `SupervisorContextRenderer`, `BuiltInContextContributors`, `ConversationContext` | No way to compose a supervisor context from named data blocks; `PromptTemplate` fills variables but has no pluggable contributors. |
| `SpecialistContext` | The transformer hook exists; reading the user from the scope and the wording file are ours. |
| `CalendarRanges` | This/last week and this/next month around a date, for the supervisor and specialist context. Plain `java.time` arithmetic; nothing in LangChain4j to reuse. |
| `ConversationHistoryTools` | Recall over our transcript; LangChain4j's `ContentRetriever` is for document RAG (Phase 7 may put one behind the same tools). |
| `FileSystemDefinitionSource`, `CompositeDefinitionSource`, `PromptFragments` | Our definition format, so our sources; one prompt lookup chain shared by all sources (disk → classpath → framework defaults). |
| `AgenticSystemFactory`, `AgenticSystemHolder`, `DefinitionWatcher` | LangChain4j's supervisor has fixed sub-agents (limitation 4); a new graph is built and swapped atomically. `WatchService` + debounce is plain JDK. |
| `ToolAccessPolicy`, `ObjectToolSource`, `agentic.tools.scan-beans` | LangChain4j's `ToolProvider` receives the call context but has no notion of caller permissions; a host needs to narrow tools per caller and to bring tools from its own runtime without bean scanning. |
| `AgenticRuntime`, `HotReload` (bean types) | A library must not publish beans of JDK/LangChain4j types (`Clock`, `TokenCountEstimator`, `AutoCloseable`): a host injecting such a type would fail with two candidates. |
| Idle-conversation sweeper, `endConversation`, `ConversationTranscript.release` | LangChain4j offers `evictAgenticScope` / `evictChatMemory` but no policy for when; ours ties them to the conversation lifecycle. |
| `ContextBudget` | No context-assembly budgeting in LangChain4j (`TokenWindowChatMemory` evicts whole messages of one memory; our context is one rendered system-prompt section). |
| `BudgetCheck` | No startup check that an agent's prompt, tools and loop fit a model's window. |
| `ObservedChatModel`, `CurrentAgent` | Providers take listeners only in their own builders; a wrapper adds the usage listener to every provider's model, host ones included. Agent attribution uses a thread-local the framework's `AgentListener` maintains. |
| `AgenticAssistant.userFacing` | At `maxAgentsInvocations` LangChain4j returns the last sub-agent output (a reply's JSON) as the answer; the user gets that reply's `findings` (exact match). |
| `ResultPages`, `read_result_page` | LangChain4j hands a tool result to the model whole. A result above its page size is kept for the agent call and read page by page, cut by size without parsing (§9.4). |
| `ToolCallBudget` | One tool-call budget per agent call shared by reads, page reads and refused or repeated proposals (new changes are bounded by the change-set size, §15.4); `maxSequentialToolsInvocations` counts round trips, not calls. |
| Framework default prompt fragments (`META-INF/agentic/prompts/`, e.g. `skills-preamble.md`) | Wording stays in files; a host fragment of the same name overrides it. |
| `PlanCheckingChatModel` + `plan-repair` prompt | The supervisor's planner fails the turn on an unparseable plan, an unknown or missing agent name, and returns an empty answer for `done` without a response. It has no guardrail or retry hook (`SupervisorAgentServiceImpl` offers none). The supervisor's model is wrapped: each plan is parsed exactly as LangChain4j parses it (`JsonParsingUtils.extractAndParseJson`, a public class in an `internal` package: re-check on upgrade) and sent back with what was wrong (§16). |
| `TurnFailedException` | LangChain4j surfaces provider failures as its own exceptions, wrapped in agent-invocation exceptions; a host needs one typed failure with a reason it can word for the user. |
| `TurnHandle.uninterruptibly` | A cancel or timeout interrupts the worker; a confirmed write must never be interrupted halfway (§16). |
| `ToolErrorHandlers`, `ToolFailure`, `ToolResponses` | LangChain4j's sync defaults rethrow argument errors and hallucinated tool names (failing the turn) and send raw exception messages to the model. Ours send structured JSON and never leak internal exception text. |

## 5. Extension points for later phases

| Interface | Phase 1 implementation | Later |
|---|---|---|
| `DefinitionSource` | `ClasspathDefinitionSource` | filesystem / DB sources; hot reload (rebuild the agentic system, see 6.4) |
| `ModelProvider` | `OpenAiCompatibleModelProvider` | Anthropic, Azure OpenAI, ABC-managed endpoints |
| `CustomAgent` | none shipped (core tests cover it) | Java agents that call an existing service |
| Memory | `chatMemoryProvider` → `MessageWindowChatMemory` (in-memory) | `MessageWindowChatMemory.builder().chatMemoryStore(...)` for persistence; `AgenticScopePersister.setStore(...)` for scopes |
| `ProjectGateway`, `TimeGateway`, `ResourceGateway` (`agentic-abc`) | `MockAbcGateway` (JSON fixtures) | Phase 3: real implementation running as the user, selectable per module |
| `ToolSource` | `BeanToolSource` (`@Tool` Spring beans); host `ToolSource` beans are added too | an MCP source adapting `McpToolProvider` (7.3) |
| Observability | `InvocationRecorder` | more `AgentListener`s; `AgentListener.forAiServiceListeners(...)` |

## 6. LangChain4j limitations and findings (not worked around silently)

1. **The supervisor's system prompt can't be replaced.** It's hard-coded in `PlannerAgent`. The builder only
   offers `supervisorContext(String)`, which is appended inside quotes after LangChain4j's own instructions. The
   body of `abc-supervisor.md` is therefore *supervisor context*, not a system prompt.
2. **The built-in prompt pulls against two of the requirements.** It says *"never … relying on your own
   knowledge … use the agents"* and describes `response` as *"a recap of all the performed actions"*. Small
   talk, the single clarifying question and the user-facing final answer are requested in our supervisor
   context: return `done` with `response` = the reply, shown verbatim. Whether the model obeys depends on the
   model; the `llm` tests check it. If it isn't reliable enough, the fix is a custom `Planner` (LangChain4j's
   `plannerBuilder()` SPI) with our own prompt. That would mean taking over the supervisor logic, so it wasn't
   done in Phase 1.
3. **When `maxAgentsInvocations` is reached**, LangChain4j returns the *last sub-agent's* raw response, not a
   supervisor-written answer (`SupervisorPlanner.nextAction`). A unit test covers this. Since step 5 that is an
   reply's JSON; `AgenticAssistant` shows its `findings` instead (exact match).
4. **Sub-agents are fixed at `build()`.** `SupervisorAgentService` has no way to add or remove sub-agents
   later. Adding an agent at runtime means building a new supervisor. AgenticScopes live in a registry owned by
   each built supervisor, so a rebuild also drops in-memory conversations unless memory and scopes are
   persisted. *Phase 2 step 8 rebuilds and swaps the whole graph on reload; conversations survive because the
   transcript, summary and entity register live outside it (§12). Only planner scratch and scopes restart.*
5. **The supervisor context is written with `writeStateIfAbsent`.** It's stored once per conversation scope, so
   a changed prompt only applies to new conversations, or after a restart. *Resolved in Phase 2 step 6: passed on every call
   through `@V("supervisorContext")` (§8.9).*
6. **Scopes and memories are never evicted** in Phase 1. One AgenticScope and one chat memory are kept per
   conversation id for the life of the process. `ConversationalSupervisor.evictAgenticScope(id)` exists for a
   later session-end hook. *Resolved: `AgenticAssistant.endConversation(id)` and `agentic.memory.idle-timeout`
   release the scope, planner memory and transcript (§13).*
7. **Scope state carries over between turns** in the same conversation (for example the previous `task`). The
   supervisor always passes a fresh `task`, so this is harmless today. *Resolved in Phase 2 step 6: a `beforeCall` hook
   clears `task` and every definition's `outputKey` (§8.9).*
8. **Memory window vs. delegation steps.** The planner's memory holds its own JSON steps. A turn with two
   delegations uses about six messages, so `max-messages=20` covers roughly the last three turns. *Resolved in Phase 2 step 6: the planner
   memory is a token window (`agentic.memory.planner-max-tokens`) and continuity comes from the memory layers.
   Revised 2026-12-12: the planner memory is cleared at the start of every turn. A host's AI log showed that once the
   window grew to 8,000 tokens, earlier turns' steps (old requests, old replies, old outcome messages) filled it on
   every call: about 5,000 tokens of stale copies per supervisor call, and requests that looked current to the model.
   The conversation reaches the planner only through the supervisor context.*
9. **System prompts go through LangChain4j's `PromptTemplate`**, so a literal `{{x}}` in an agent prompt would
   be read as a variable. The validator rejects leftover `{{` after includes are resolved.
10. **The LLM sees agent ids with a suffix** such as `project-specialist$0`, which LangChain4j assigns. It
    resolves either form (`findAgentByName` falls back to the plain name), and the listener reports plain names.
11. **Timeout.** On timeout the call is cancelled (thread interrupted), but an in-flight HTTP request may finish
    in the background. The per-request limit is the profile's `timeout`. *Resolved in Phase 3a: with LangChain4j's
    JDK HTTP client an interrupted model call ends at once and the JDK closes the connection
    (`InterruptedModelCallTest`, on a JDK 21 runtime; §14).*

12. **No repair for the supervisor's own plans** (found in hardening). An invalid plan fails the turn; `done`
    without `response` gives an empty answer. *Worked around with `PlanCheckingChatModel` (§16).*
13. **No token streaming from a supervisor** (§14.1).
14. **LangChain4j's human-in-the-loop pauses only between agents and freezes the conversation** (§15.1).

## 7. Dependency notes

- **Jackson.** LangChain4j 1.24.1 core and open-ai use **Jackson 2** (`com.fasterxml.jackson`, version
  `2.23.0` in `langchain4j-parent`), so Jackson 2 is required at runtime. The framework's own JSON/YAML uses
  **Jackson 3.3.0** (`tools.jackson`). LangChain4j also ships an opt-in `langchain4j-core-jackson3` module,
  which isn't used in Phase 1. Both Jackson BOMs manage `jackson-annotations` at `2.23`.
- **The LangChain4j BOM *does* manage `langchain4j-agentic`** (at `1.24.1-beta34`) in 1.24.1, unlike older
  versions. It's still pinned explicitly, as requested.
- **HTTP.** `langchain4j-open-ai` 1.24.1 depends on `langchain4j-http-client-jdk`, with
  no OkHttp or Netty. The enforcer bans OkHttp, the Apache client and any Netty other than `4.2.18.Final`.
- **Enforcer:** `dependencyConvergence`, `banDuplicatePomDependencyVersions`, Java `[17,)`, and banned
  `org.springframework.boot:*`, `javax.servlet:*`, and any `langchain4j-core` / `jackson-core` /
  `jackson-databind` / Netty that isn't at the pinned version.
- **Java 17 baseline.** The build targets `--release 17`, which is the baseline of Spring Framework 7, LangChain4j
  1.24.1, Jackson 3 and JUnit 6, so the framework runs on JDK 17, 21 and 25. No Java 21+ APIs are used (for
  example, `AgenticAssistant` uses a platform-thread pool rather than virtual threads). Builds compile with
  `-parameters`.

## 8. Conversation memory and supervisor context (design agreed 2026-12-10, built in Phase 2)

This section answers two questions: how a long conversation stays usable, and what the supervisor receives on each
request. Every LangChain4j behaviour named here was checked against the 1.24.1 / 1.24.1-beta34 sources, and the
behaviours marked *(spike)* were confirmed by a throwaway test with a scripted model.

### 8.1 What LangChain4j gives the supervisor

On every planning step `SupervisorPlanner` calls `PlannerAgent` with:

| Part | Source | Ours to change? |
|---|---|---|
| System prompt ("planner expert … rely only on the agents … return `done`") | fixed in `PlannerAgent` | no |
| `{{agents}}`: one card per sub-agent (id, description, arguments) | our definition files | yes, the descriptions are the routing contract |
| `{{supervisorContext}}`, appended to the system prompt inside LangChain4j's sentence *"Use the following supervisor context to better understand constraints, policies or preferences when creating the plan '…'"* | scope key `supervisorContext` | yes, per call |
| User message *"The user request is '…'. The last received response is '…'"* | scope key `request` + the last sub-agent output | `request` yes (`requestGenerator` exists, not needed) |
| Chat memory | `chatMemoryProvider` | yes |

Findings that drive the design:

- The planner's chat memory is **planning scratch, not a conversation log** *(spike)*. A turn with two delegations
  adds 6 messages (3 "request + last response" user messages, 3 JSON decisions). Each specialist output is copied
  into the next step, so one such turn with a 1.5 KB envelope costs about 1,050 tokens. The user-facing answer
  only exists inside the `done` JSON.
- `SupervisorContextStrategy.SUMMARIZATION` summarizes the *sub-agent invocations of the current scope* with an
  extra LLM call on every planning step. It does not summarize the user conversation, so it is not used.
- `supervisorBuilder.supervisorContext(...)` writes the context with `writeStateIfAbsent`, once per conversation
  (limitation 6.5). A `@V("supervisorContext")` parameter on `ConversationalSupervisor` instead sets it on every
  call, and `null` removes it *(spike)*.
- `MessageWindowChatMemory` replaces a changed system message instead of adding a second one, but by default puts
  the new one at the **end** of the memory *(spike)*. `alwaysKeepSystemMessageFirst(true)` keeps it first
  *(spike)*; some providers reject a system message that isn't first.
- Specialists built with `agentBuilder()` and no `chatMemoryProvider` receive exactly their system message and the
  current `task` *(spike)*.
- `beforeCall` on the supervisor builder runs after the call arguments are written to the scope, and
  `writeState(key, null)` removes a key *(spike)*.

### 8.2 Memory layers

| Layer | Holds | Written by | LLM cost |
|---|---|---|---|
| **L0 Transcript** (source of truth) | every turn: user message, final answer, agents invoked, entities and envelopes, timestamps | Java, after each turn | none |
| **L1 Recent turns** | the last N turns verbatim (user message + final answer, no planner scratch) | rendered from L0 | none |
| **L2 Rolling summary** | a short running summary of the turns older than L1 | the `default` model profile, after the turn has been answered, only when turns leave L1 | one call now and then |
| **L3 Entity register** | entities discussed: `{type, id, name, lastTurn}` | Java, copied from the `entities` field of specialist envelopes | none |
| **L4 Recall** | `conversation-history` sub-agent with `conversation_search(query)` and `conversation_get_turns(from, to)` over L0 | called when the **supervisor LLM** decides it needs an older detail | only when used |

- Raw history is never thrown away: research on conversational memory finds search over preserved turns recalls
  facts better than summaries alone, so L2 and L3 are indexes, and L0 stays searchable through L4.
- L4 is a sub-agent because the LangChain4j supervisor can only delegate to agents, not call tools.
  Search is lexical in Phase 2 and moves to an `EmbeddingStoreContentRetriever` in Phase 7 behind the same tools.
- The summarizer prompt (`prompts/conversation-summary.md`) and the recall agent's definition
  (`agents/conversation-history.md`) are files. Java never decides what is relevant.
- Phase 2 keeps L0 in memory behind an SPI. Phase 4 persists it (`ConversationStore`) together with L2.

### 8.3 Who sees what

The supervisor owns the conversation. Specialists get a need-to-know brief. This is the orchestrator-worker
pattern (Anthropic's multi-agent research system, OpenAI Agents SDK agents-as-tools, Google ADK
`include_contents='none'`), as opposed to a shared transcript (handoffs, group chat).

| Information | Supervisor | Specialists | `conversation-history` | Summarizer |
|---|---|---|---|---|
| L0 transcript | no | no | through its tools only | only the turns being compacted |
| L1 recent turns | yes | no | no | no |
| L2 summary | yes | no | no | yes (updates it) |
| L3 entity register | yes | no (the supervisor puts the needed ids in `task`) | no | no |
| User, locale, timezone, today's date | yes | date, locale, timezone in the prompt; identity reaches **tools** through `RequestContext` | yes | no |
| Page context | yes | no (the supervisor puts it in `task` when relevant) | no | no |
| Private chat memory | planning steps, small token window | none across calls; the tool loop lives inside one call | none | none |
| AgenticScope | read/write | `task` in, envelope out | same | n/a |

Why specialists keep no conversation memory: answers come only from the brief and tool results (CLAUDE.md
rule 9), a specialist never sees data from another module that the user's permissions or a residency rule
might not allow (Phase 6), and only one agent pays for conversation context. The cost is that the supervisor must
write complete briefs; `needs_info` in the envelope and the routing evals cover that.

The AgenticScope is per-turn scratch, not memory: a `beforeCall` hook clears the turn keys at the start of each
turn (`task` plus every definition's `outputKey`, taken from the definitions, not hard-coded), which removes
limitation 6.7.

### 8.4 What the supervisor receives on each request

| Slot | Content | Changes |
|---|---|---|
| Fixed system prompt | LangChain4j's planner prompt | never |
| Agent cards | descriptions from the definition files | on hot reload |
| `supervisorContext` | the supervisor definition's body, used as a **template**, rendered per turn with policy text and data blocks | every turn |
| `request` | the user's message, unchanged | every turn |
| Planner memory | this turn's steps only, cleared when the next turn starts; system message kept first | every step |
| Last response | the specialist's `specialist-response-v1` envelope | every step |

Data blocks, each labelled as data and never as instructions: user (name, locale, timezone, **today's date**, so
"last week" can be resolved), page context, L2 summary, L3 entity register, L1 recent turns, and a note that the
recall agent exists for older details.

Mechanism: a `ContextContributor` SPI. Each Spring bean contributes one named block (`user`, `page`,
`recentTurns`, `summary`, `entities`). The template decides which blocks appear, in which order and with which
wording, through a `{{context: name}}` directive resolved like `{{include: name}}`. A new kind of context (for
example security groups in Phase 3) is a new contributor bean, with no change to the builder. Layout follows
"Lost in the Middle": policy first, conversation data next, newest turn last, and the user's request comes last
as LangChain4j's user message.

Routing reliability rests on precise agent descriptions, the envelope `status` (re-route on `cannot_handle`,
ask on `needs_info`) and the `@Tag("llm")` routing tests, which grow into the Phase 8 evals. If the evals show the
fixed planner prompt is the limit, the next step is a custom `Planner` through LangChain4j's planner SPI with our
own prompt in a file, taken only with test evidence (limitation 6.2).

### 8.5 Budgets and large tool results

Raw tool results never reach the supervisor: tool calls happen inside the specialist's call and only the envelope
returns. The defenses, from source to supervisor:

1. **Tools return little.** Compact JSON, filters, `limit`/`cursor` pagination, an optional
   `detail: summary | full` argument, and `maxResultTokens` in each tool's metadata (framework default).
2. **No silent truncation.** A tool's own paging says so:
   `{"truncated": true, "total": 214, "returned": 25, "nextCursor": "…", "hint": "narrow with filters"}`. The LLM
   decides whether to page or narrow.
3. **Result pages (built).** A result above its tool's page size (`agentic.tools.max-result-tokens`, or
   `maxResultTokens` in the tool's metadata) is kept for the current agent call and returned as page 1 with a
   header; the model reads more with `read_result_page(resultId, page)`. This is the "restorable compression"
   pattern, scoped to one call.
4. **Bounded tool loop.** `limits.maxToolCalls` per specialist, through `maxSequentialToolsInvocations`. Clearing
   old tool results inside the loop (Anthropic context editing) isn't possible: `AgentBuilder` doesn't expose
   `chatRequestTransformer`, so the loop is bounded by `maxToolCalls` and the result caps.
5. **Findings, not data.** A specialist reply has a size limit (`agentic.envelope.max-tokens`, 1500) and carries the
   facts its brief asked for, with ids; never raw data. An oversized reply is sent back once to leave out raw data,
   then accepted; Java never truncates it.
6. **Lean transcript.** L0 stores answers and envelopes; tool payloads are reached again through the recall agent,
   never replayed into context.

Choosing the numbers. No paper gives a correct budget; the evidence (Chroma "Context Rot", Liu et al. "Lost in the
Middle", Anthropic's context-engineering guidance) says quality falls as context grows, even far below the model's
limit, so the rule is the smallest context that keeps quality:

1. **Fit by arithmetic.** Model profiles gain `contextWindow` and `maxOutputTokens`. At startup the validator
   checks that the budgets of every agent fit the profile it uses and fails fast with the file name. Supervisor on
   an 8k model: fixed prompt ~370 (measured) + 8 agent cards ~800 + context 3,000 + planner memory ~2,000 + one
   envelope ≤800 + output reserve ~500 ≈ 7.5k.
2. **Tune by measurement.** Token usage per call is logged through `ChatModelListener`; routing evals run at
   several budgets (e.g. 1.5k / 3k / 6k) and we keep the smallest one without an accuracy drop.
3. **Fixed trimming order inside the budget:** older verbatim turns first (the summary covers them), then the
   oldest entity-register entries, then the summary down to its cap. User, page, date and policy are never cut.

Token counts use LangChain4j's `TokenCountEstimator`; for models without a tokenizer a chars/4 estimate is enough
for budgeting.

### 8.6 Defaults (all configurable)

| Property | Default |
|---|---|
| `agentic.context.max-tokens` (supervisor context) | `3000` |
| `agentic.memory.recent-turns` | `6` (trimmed by the budget) |
| `agentic.memory.summary-max-tokens` | `400` |
| `agentic.memory.summary-model` | `default` |
| `agentic.memory.planner-max-tokens` | `8000`: the supervisor's memory within a turn, holding every reply of the turn (cleared when a turn starts) |
| `agentic.envelope.max-tokens` | `1500` |
| `agentic.tools.max-result-tokens` | `2000` (per tool, overridable in tool metadata) |
| `limits.maxToolCalls` (definition front matter) | `5` |

### 8.7 Decisions

| Decision | Choice |
|---|---|
| Recall as a sub-agent | accepted |
| Summarizer model | the `default` profile; no separate cheap profile in Phase 2 |
| Supervisor context budget | 3,000 tokens to start, tuned with evals |

### 8.8 Sources

- [Anthropic – Writing effective tools for agents](https://anthropic.com/engineering/writing-tools-for-agents)
- [Anthropic – Context management](https://www.anthropic.com/news/context-management) and
  [context editing docs](https://platform.claude.com/docs/en/build-with-claude/context-editing)
- [Anthropic – Multi-agent research system](https://www.anthropic.com/engineering/multi-agent-research-system)
- [Manus – Context engineering lessons](https://manus.im/blog/Context-Engineering-for-AI-Agents-Lessons-from-Building-Manus)
- [Chroma – Context Rot](https://trychroma.com/research/context-rot)
- [Liu et al. – Lost in the Middle](https://arxiv.org/abs/2307.03172)
- [MemGPT](https://arxiv.org/pdf/2310.08560), [SeCom](https://arxiv.org/pdf/2502.05589)
- [LangChain4j SupervisorAgentService javadoc](https://docs.langchain4j.dev/apidocs/dev/langchain4j/agentic/supervisor/SupervisorAgentService.html)

### 8.9 As built (Phase 2 step 6)

- `AgenticAssistant.chat`: wait for a pending summary of this conversation → build `ConversationContext` (user, now in
  the user's time zone, turns after the summary, summary, entity register) → render the supervisor definition with
  the contributors → `supervisor.chat(id, message, requestContext, supervisorContext)` → append the `Turn` (with
  envelopes) → if turns left the window, summarize in the background.
- **L1 = every turn after the summary**, not strictly the last N: if a summary is late or fails, the turns stay
  verbatim and nothing falls in a gap. Normally that is at most `agentic.memory.recent-turns` (6).
- **L2**: `ConversationSummarizer` on the profile `agentic.memory.summary-model` (default `default`), prompt
  `conversation-summary` (`{{summary}}`, `{{turns}}`, `{{maxTokens}}`). Runs off the user's path; the next turn of the
  same conversation waits for it (up to the chat timeout). A failure is logged and retried after the next turn. An
  over-cap summary is logged (enforcement: step 7).
- **L3**: `EntityRegister.of(turns)`, one entry per (type, id), latest name and turn, newest first. No LLM.
- **L4**: `conversation-history` agent (sample definition) selecting the `conversation` domain:
  `conversation_search(query, limit)` (word overlap, ranked) and `conversation_get_turns(from, to)` (≤10 turns), both
  limited to the conversation in the current `RequestContext`.
- **Blocks**: `user`, `page`, `summary`, `entities`, `recentTurns` (built-in) plus any `ContextContributor` bean.
  Each is rendered as `<data name="...">…</data>` (`(none)` when empty; `</data` inside content neutralised).
  Startup fails on an unknown `{{context: name}}` or any other `{{` in the supervisor template.
- **Specialists** stay without conversation memory; `specialist-context` (`{{today}}`, `{{weekday}}`,
  `{{timeZone}}`, `{{locale}}`, `{{thisWeek}}`, `{{lastWeek}}`, `{{thisMonth}}`, `{{nextMonth}}`) is appended per call. A repair (step 5) happens inside one call only.
- Tested: context changes per turn; one system message, first; turn keys cleared; entities from envelopes reach the
  next context; summary replaces folded turns while L0 keeps all; a specialist sees only its prompt and task; dates
  across time zones.
- `agentic.memory.max-messages` is gone (a warning is logged if it is still set).

### 8.10 As built (Phase 2 step 7)

- **Profiles**: `contextWindow`, `maxOutputTokens` (OpenAI-compatible → `maxTokens`).
- **Fit check** (`BudgetCheck`, at startup, only for profiles with `contextWindow`):
  supervisor = planner prompt (measured from LangChain4j, ~370) + agent cards + `agentic.context.max-tokens` +
  `agentic.memory.planner-max-tokens` + one envelope + request reserve 300 + reply (`maxOutputTokens` or 500);
  specialist = prompt with skills list and date context + task 300 + tool specs + `maxToolCalls` × the largest
  selected result cap + skill bodies + one repair (2 × envelope) + reply (≥ envelope cap). Deliberately worst-case,
  so an overrun is a startup **warning** (an estimate, and it depends on LangChain4j's internal planner prompt).
  Startup **fails** only when a specialist profile's `maxOutputTokens` is below the envelope cap (certain breakage).
- **Trimming** (`ContextBudget`): order as in §8.5; dropped turns are announced in the `recentTurns` block with a
  pointer to the recall agent; the summary cut keeps whole words and is marked `[summary shortened]`. If the
  context is still over budget, it is used with a warning (only the template or a custom block can cause that).
- **Usage log** (`io.github.achulaprasanna.agentic.usage`, INFO): profile, agent, reported input/output tokens, or an
  estimate (messages only, without tool specs) when the model reports none.
- Not covered by the fit check: the summarizer call (its input is one or a few turns plus a capped summary).

## 9. Tool binding (design agreed 2026-12-10, built in Phase 2)

Agents never list tools by name. A hard-coded list can't follow a tool set that grows outside our code (ABC's
embedded tools today, MCP servers later). Tools describe themselves; agents select by description.

### 9.1 Tools declare their domains; read-only comes from MCP's hint

*Revised 2026-12-10: the earlier `abc.domain` / `abc.tags` / `abc.sideEffect` / `abc.maxResultTokens` keys and the
include/exclude selectors were replaced by the two keys below.*

`@Tool(metadata = "{…json…}")` is parsed into `ToolSpecification.metadata()` (`ToolSpecifications.getMetadata`) and is
**not** sent to the LLM by default. LangChain4j's MCP client fills the same map from an MCP tool: the standard
annotations under their own names (`readOnlyHint`, `destructiveHint`, `idempotentHint`, `openWorldHint`,
`McpToolMetadataKeys`) and every `_meta` entry as is; unknown annotations are dropped. The framework reads two keys:

```java
@Tool(name = "abc_get_resource_allocation",
      value = "Returns one person's capacity and allocated hours per month…",
      metadata = """
        {"domainHint": ["resource", "project"], "readOnlyHint": true}""")
```

| Key | Meaning | Missing |
|---|---|---|
| `domainHint` | the domain, or list of domains, the tool belongs to (`project`, `resource`, …; case-insensitive). Not an MCP standard annotation: an MCP server puts it in `_meta`. | the tool reaches no agent (startup warning) |
| `readOnlyHint` | MCP's standard hint. `true`: the agent calls it directly. Anything else: it changes data, and the agent's call only proposes it (§15). | not read-only, as in the MCP specification: changes data |

`destructiveHint`, `idempotentHint` and `openWorldHint` pass through unused (a UI may use `destructiveHint` to style
the confirmation card). Every result is capped by `agentic.tools.max-result-tokens`; there is no per-tool cap.

### 9.2 Agents declare the domains they serve

```yaml
domains: [resource]   # a string or a list
toolSearch: false     # true: LangChain4j toolSearchStrategy instead of exposing every tool
limits:
  maxToolCalls: 5
```

- An agent gets every catalog tool whose `domainHint` shares a domain with its `domains`, so a tool with several
  domains reaches several agents. Resolved on every call, so a new tool with a matching domain reaches the agent with
  no definition change and no graph rebuild.
- Java only narrows the set (by domain, and per caller with `ToolAccessPolicy`, §9.6). The specialist's LLM chooses the
  tool and its arguments. Supervisor routing still uses agent descriptions; domains decide tools only.
- Startup logs (and `/health` reports from Phase 3) tools that reach no agent and agents whose domains have no tool,
  naming the definition file. These are warnings, not failures.
- Result caps, the truncation marker, structured errors and `maxToolCalls` apply to every tool through one executor
  wrapper.

### 9.3 Sources

| Source | Phase | Notes |
|---|---|---|
| `BeanToolSource`: `@Tool` beans in the Spring context | 2 | Our mock tools now; ABC's embedded tools in Phase 3, in-process, so they run as the logged-in user without an auth hop |
| MCP servers (`McpToolProvider` with `filter(...)`, `toolWrapper(...)`, `toolNameMapper(...)`) | later (7.3) | Not built: no current user (decided 2026-12-10). ABC's own MCP endpoint must not be added as a source while its tools are read in-process, or every tool would be listed twice. |

Names follow ABC's style (`abc_get_…`), valid for every LLM API (OpenAI-compatible APIs accept only
`[a-zA-Z0-9_-]{1,64}`). The catalog rejects a duplicate name and names both sources.

### 9.4 As built (Phase 2 step 2)

- Catalog build fails startup (naming tool and source) for: an invalid name, a duplicate name, malformed metadata
  (`domainHint` not a string or list of strings, `readOnlyHint` not a boolean). Tools without `readOnlyHint: true`
  are left out with one warning.
- `domains:`, `toolSearch:` and `limits:` are allowed on specialists only, and `toolSearch`/`limits` need `domains`
  (validator). A definition still using `tools:` fails with a message pointing to `domains:`.
- Tool problems reach the model as `{"error": {"code", "tool", "message", "hint"}}` with codes `not_found` etc. (from
  `ToolFailure`), `internal_error` (any other exception; details only in the log), `invalid_arguments`,
  `unknown_tool`, `tool_budget_exhausted`. An oversized result comes in pages (§8.5).
- **Finding:** `new DefaultToolExecutor(object, method, method)` does *not* propagate exceptions: it returns
  `e.getMessage()` as the tool result, which bypasses the error handlers and leaks internals. `BeanToolSource` uses
  `DefaultToolExecutor.builder()…propagateToolExecutionExceptions(true).wrapToolArgumentsExceptions(true)`, the same
  configuration `AiServices` uses for its own tools. A test guards this.
- **Limitation:** `BeanToolSource` doesn't initialize lazy or factory beans to inspect them, so a tool bean must be
  declared with its concrete type (a `@Bean` method returning `ProjectTools`, not `Object`).
- The token estimator is `OpenAiTokenCountEstimator("gpt-4o")` (o200k); exact for OpenAI, an estimate otherwise. A host
  can replace the `TokenCountEstimator` bean.
- `AgenticSystem.toolBinding()` holds the startup snapshot (tools per agent, unselected tools, empty selections) for
  the Phase 3 health endpoint.

### 9.5 The abc_ read tools (Phase 2 step 3)

- Ten read-only tools in `agentic-abc` (README lists them) with `domainHint` `project`, `timesheet` or `resource`;
  `abc_get_resource_allocation` has `["resource", "project"]`, so both specialists see it. Each specialist serves its
  domain; startup reports no tool without an agent.
- The tools take an `AgenticScope` parameter and read the user with `RequestContext.from(scope)`, which throws
  if there is no context: a tool never runs without a user.
- Tools only convert arguments, call the gateway and write compact JSON (ISO dates, nulls left out). Paging is
  the gateway's (`Page.of`); the cursor is opaque base64 of the offset.
- The mock interprets "no resource id" in a time sheet query as the user's own (via `userId` in the fixtures). It
  ignores the user for visibility; the real gateway must not.
- **Open for Phase 3:** these tools are named like ABC's embedded tools. If ABC's own `abc_…` beans become
  visible to `BeanToolSource`, the catalog fails on duplicate names, by design. Phase 3 must either use ABC's
  tools and drop ours, or keep ours on the real gateway and not expose ABC's beans. The decision belongs to the
  Phase 3 discovery.

Open for the Phase 3 discovery: whether our configuration, imported into ABC's context, can see ABC's `@Tool`
beans, and whether ABC's MCP server copies `@Tool(metadata)` into `_meta` (only relevant to external clients).

### 9.6 Tool sources and per-caller access

- **Sources.** The catalog is built from: the framework's own tools (`ObjectToolSource` "agentic-framework":
  conversation recall), `@Tool` beans (`BeanToolSource`, unless `agentic.tools.scan-beans=false`), and every
  `ToolSource` bean. A host whose tools run in its own runtime (with its own authorization, validation, rate
  limiting, audit) supplies a `ToolSource` that executes through that runtime and attaches the `domainHint` / `readOnlyHint` metadata, and
  turns bean scanning off so the same tools are not catalogued twice (duplicate names fail startup).
- **Access.** `ToolAccessPolicy` beans narrow the selection for the current caller in
  `AgentToolProvider.provideTools`, which LangChain4j calls at the start of every specialist call with the call's
  `InvocationContext` (from which the `RequestContext` is read). Policies apply in `@Order`, may only remove tools
  (additions are ignored with a warning) and fail closed (no `RequestContext` or an exception: no tools). A model
  calling a removed tool gets `unknown_tool`. Startup checks use the unfiltered selection, the upper bound.
- This is the "by user permissions" narrowing planned in §9.2; Java still never chooses a tool for the model.

## 10. Skills (Phase 2 step 4)

Skills are instructions an agent pulls in only when it needs them (Anthropic's Agent Skills format), built on
`langchain4j-skills` 1.24.1-beta34.

- Layout: `skills/<name>/SKILL.md` (front matter `name`, `description`; Markdown body) plus optional reference
  files in the folder. Location: `agentic.skills.location` (default `classpath:/agentic/skills/`; a directory path works).
- A specialist lists `skills: [...]`. Startup fails on an unknown skill (naming the definition file), on skills
  outside specialists, and on invalid skills (name not `[a-z0-9-]`, missing or over-long description, `{{` in a
  description, empty body, duplicate names, LangChain4j load errors naming the folder).
- Progressive disclosure: the system prompt gets the `skills-preamble` prompt fragment (framework default,
  overridable in the host's prompts folder) and LangChain4j's `<available_skills>` list for **that agent's skills
  only**. `activate_skill` returns a body only for those skills; any other name gets an error listing the agent's
  skills. `read_skill_resource` is offered only when one of the agent's skills has extra files.
- Skill tools are a second LangChain4j `ToolProvider` beside the catalog one. They don't count against
  `maxToolCalls`; `maxToolCallingRoundTrips` is raised by the number of skills so activations can't exhaust it.
- Sample skills: `executive-briefing` and `project-health-rules` (with `references/indicators.md`) for the project
  specialist, `timesheet-policies`, `write-actions`. The policies are sample wording, not ABC's rules. Presentation
  rules are not a skill: only the supervisor writes for the user, so they are its include `supervisor-answer-style`.
- Not used: skill-scoped tools (`Skill.toolProviders()`): tools are bound by domain (§9), not by skill. A catalog tool
  named `activate_skill` or `read_skill_resource` would clash; none exists.

## 11. Specialist replies: findings

Every specialist returns `specialist-response-v1` (`SpecialistResponse`). How the supervisor and the specialists
work together, and why, is in `docs/design-agent-communication.md` and §17.

| Field | |
|---|---|
| `status` | required: `complete`, `needs_info`, `needs_confirmation`, `cannot_handle`, `error` |
| `findings` | required: the facts the brief asked for, for the supervisor (never a message to the user) |
| `entities` | optional: `{type, id, name}`; an id or a name is enough |
| `evidence`, `assumptions`, `gaps` | optional |

The old names `answer` and `missingInfo` are still read (`@JsonAlias`).

- **Structured output.** `returnType(SpecialistResponse.class)`. A model profile with `structuredOutput: true`
  declares `RESPONSE_FORMAT_JSON_SCHEMA`, so LangChain4j sends the record's JSON schema; otherwise LangChain4j
  appends its JSON format instructions. The framework's `specialist-response` prompt (how to read a brief, what to
  keep, how to write findings) is appended to every specialist.
- **Reading a reply** (`SpecialistResponses.read`). The JSON object is found wherever it is in the reply, so text a
  model or an AI proxy adds around it needs no repair. Only `status` and `findings` are checked; the status is
  normalised (`"Needs info"` → `needs_info`).
- **Repair, then plain text** (`SpecialistResponseGuardrail`).
  - An unreadable reply is sent back once with the problems, the expected shape and the rejected reply.
  - If it is still unreadable, its text is used as the findings, so a correct answer in the wrong format is not lost.
  - An oversized reply is sent back once, then accepted.
  - The repair happens inside the same agent call; nothing reaches the conversation memory.
- **Grounding**, for specialists with data tools:
  - `complete` or `needs_confirmation`, or a `needs_info` naming records or citing evidence, without a data-tool
    call: sent back to look the data up.
  - A plain `needs_info` question without a data-tool call: one reminder to look it up first. If it asks again, the
    question stands.
- **Retries.** `agentic.envelope.repair-retries` (2) bounds how often one reply is sent back in total
  (`maxRetries = retries + 1`). A specialist still ungrounded after that becomes `status=error` through the
  supervisor's `errorHandler`; never invented data.
- **To the host.** `AssistantReply.specialistResults()` lists each specialist's reply in order; they feed the
  transcript and the entity list.

## 12. Override folder and hot reload (Phase 2 step 8)

- **Sources.** `ClasspathDefinitionSource` (defaults) and, when `agentic.definitions.directory` is set,
  `FileSystemDefinitionSource` over `<dir>/agents`, combined by `CompositeDefinitionSource` (later source wins by
  `id`, logged). `PromptFragments` resolves `{{include}}` and the framework prompts in the order `<dir>/prompts` →
  `agentic.prompts.location` → `META-INF/agentic/prompts/`, for every source. Skills: `agentic.skills.location`,
  then `<dir>/skills`, later wins by name. Fragment names containing `..` are refused.
- **Build.** `AgenticSystemFactory.build(n)` does everything startup did: load skills and definitions, validate,
  check supervisor templates and budgets, build the LangChain4j graph. It also reads `specialist-context` and
  `conversation-summary` per build, so prompt edits apply on reload. Models, tools and Spring settings are not
  reloaded (they need a restart).
- **Swap.** `AgenticSystemHolder` keeps the graph in an `AtomicReference`. `AgenticAssistant.chat` takes one snapshot
  per turn, so a request in flight finishes on its graph (tested with a blocking custom agent). A failed build logs
  every problem and keeps the last good graph; an identical build (same fingerprint) is not swapped.
- **Versions.** Definitions: optional `version:` plus `contentHash` (12 hex of the file's SHA-256). Graph:
  `<sequence>-<8 hex>` over definitions (hash and resolved prompt), skills (incl. resources) and framework prompts;
  returned as `AssistantReply.graphVersion`.
- **Watching.** `DefinitionWatcher` registers the folder tree with the JDK `WatchService` (new sub-folders too) and
  reloads after `agentic.reload.debounce` of quiet. `agentic.reload.enabled=false` turns it off.
- **What restarts on a swap:** the planner's scratch memory and AgenticScopes (owned by the old supervisor). The
  transcript, summary and entity register are framework beans and carry over (tested).
- **Spring beans.** `AgenticSystemHolder` replaces the former `AgenticSystem` and `SkillLibrary` beans (use
  `holder.current()`, `system.skills()`).

## 13. Running inside a host application

Three rules for any host that embeds the framework (verified by `FrameworkHostingTest`):

- **Thread context.** Chats and summaries run on the framework's own daemon threads, so thread-bound state of the
  caller (security context, logging MDC, tenant, locale) is not there by default. A host registers a Spring
  `TaskDecorator` bean named `agenticTaskDecorator`; every framework task is decorated on the caller's thread and run
  on the worker, exactly as Spring's `@Async` does. Agents, tools and LangChain4j run on that worker thread, so they
  see the caller's context. Looked up by name, so a host's other decorators are never picked up by accident.
- **Bean types.** Every framework bean has a framework type. The clock and token counter are one `AgenticRuntime`
  bean (replace it to use a fixed clock or a model-specific tokenizer); the watcher is a `HotReload` bean. A host's
  own `Clock`, `TokenCountEstimator` or `AutoCloseable` beans keep resolving by type.
- **Memory over time.** `AgenticAssistant.endConversation(id)` releases a conversation (scope and planner memory in
  the current graph, recorder state, pending summary, transcript via `ConversationTranscript.release`). Idle ones are
  released after `agentic.memory.idle-timeout` (default 2h; `0` = only on `endConversation`) by a sweeper that skips
  conversations with a turn in progress. With the in-memory transcript a released conversation is forgotten; a
  persistent store (Phase 4) keeps the data and only drops caches. A thread that waited on a lock removed by eviction
  retries with the conversation's new lock, so two turns of one conversation never run at once.

## 14. Turn execution (Phase 3a)

A turn can take a minute; inside a servlet container it must not hold the caller's thread, one user or a burst must
not exhaust the server, and abandoned work must stop. LangChain4j runs a supervisor synchronously on the calling
thread with no limits or cancellation, so `TurnExecutor` provides them around it.

- **Bounded and rejecting.** Turns run on a fixed pool of `agentic.execution.max-concurrent-turns` (32) threads.
  Admission, in this order: the conversation has no turn running (`CONVERSATION_BUSY`), the server is under its limit
  (`SERVER_BUSY`), the user is under `max-concurrent-turns-per-user` (3, `USER_BUSY`). Over a limit
  `TurnRejectedException` is thrown at once on the caller's thread; nothing is queued. Summaries run on their own pool
  (`max-concurrent-summaries`, 2) and never take a turn's slot.
- **One turn per conversation.** A second message while a turn runs is rejected, not queued (decided 2026-12-10).
  Idle eviction and `endConversation` reserve the conversation first; `endConversation` cancels a running turn.
- **API.** `AgenticAssistant.submit(context, message, listener)` returns a `TurnHandle` at once (`result()`,
  `state()`, `cancel()`); `chat(...)` waits on it. The whole turn (summary wait, context rendering, supervisor,
  transcript) runs on the worker.
- **Cancel and timeout.** `cancel()` or `agentic.limits.timeout` interrupts the worker and completes the result with
  `TurnCancelledException` (`CANCELLED` / `TIMED_OUT`). A turn records its answer only after `commit()` succeeds, so a
  turn is either recorded and completed or ends leaving nothing in the conversation; a cancel during recording has no
  effect. The slot and the conversation are freed when the worker exits. An interrupted model call ends at once and
  its HTTP connection is closed (verified with LangChain4j's JDK client on JDK 21).
- **Events.** `TurnListener`: `started`, `progress` (a sub-agent or a tool started, from LangChain4j's
  `AgentListener.beforeAgentInvocation` / `beforeAgentToolExecution`, matched to the turn by conversation id),
  then exactly one of `finished`, `failed`, `cancelled`, each before the result completes. Phase 3b maps them to SSE.
- **Counters.** `AgenticAssistant.turnStats()`: running (total and per user), rejected by reason, cancelled, timed
  out, completed, failed.
- **Threads.** Platform threads (the build targets Java 17; virtual threads need 21). The host's
  `agenticTaskDecorator` wraps every turn and summary task.
- Tested in `TurnExecutionTest` (limits, busy conversation, cancel, timeout, events, `endConversation`, 25 concurrent
  turns against a limit of 10: 10 run, 15 rejected at once, never more than 10 at a time) and `TurnExecutorTest`.

### 14.1 No token streaming (LangChain4j limitation)

The answer reaches the caller in one piece, at the end of the turn. LangChain4j 1.24.1-beta34 can't stream a
supervisor's answer, and this release doesn't work around it (decided 2026-12-11). Verified in the beta34 sources:
- The supervisor's answer is the `response` argument of the `done` step, a field inside the JSON that
  `PlannerAgent.plan(...)` returns as an `AgentInvocation`. That call is a non-streaming `ChatModel` structured-output
  call (`SupervisorPlanner.buildPlannerAgent`), so there are no tokens to stream.
- Agentic streaming exists (`TokenStream` output, `StreamingResponse`), but a planner forwards an agent's stream only
  when `PlannerExecutor.propagateStreaming()` is true, that is when the planner has already ended
  (`allowStreamingOutput && planner.terminated()`). A supervisor ends only on the planning call after the last agent,
  so a specialist's stream is always collected first. Our specialists also answer in the JSON envelope (§11), which
  isn't text for the user.

What callers get instead: `TurnListener` events as the turn progresses (an agent starts, a tool runs, an action is
proposed), enough for a "Looking up project health…" indicator.

If streaming is needed later, the least-bad option is an extra streaming call after the supervisor ends that writes
the final answer from the supervisor's draft and the specialists' results. That costs one more model call per turn
and adds latency before the first token. It belongs in the next release.

## 15. Write actions with human confirmation (Phase 5)

Agents never change data. A tool that changes data (no `readOnlyHint: true`) is offered to its agents like any
other, but calling it **proposes** the change; it runs only after the user confirms it with a button, once, as that
user, after permission and data version are checked again.

### 15.1 Why not LangChain4j's human-in-the-loop (gap)

LangChain4j 1.24.1-beta34 pauses an agentic system only *between agents*: an agent returns `SuspendedResponse`, the
planner throws `AgenticSystemSuspendedException`, and resuming means `scope.completePendingResponse(id, value)` and a
new root call. It does not fit:
- a write is a *tool call inside* a specialist, not an agent boundary, so the specialist would have to be split or
  the suspension faked;
- `SupervisorPlanner.nextAction` re-suspends while a suspended response is incomplete, so the conversation is frozen
  until the user answers. Users ask something else, come back later, or never answer;
- the confirmation must not depend on the model: a typed "yes" is something the model interprets.

So the pause is at the **conversation level**, not the agent level: the turn ends normally with the proposal in the
reply, the chat stays usable, and the decision is a separate API call that starts a new turn. Decided 2026-12-11:
confirmation only by a button, never by typed text; the chat is never blocked. Revised 2026-12-12 (change sets, §15.4):
the changes proposed in one turn are decided on together; a new turn's proposal supersedes the open set.

### 15.2 Structure

| Piece | Role |
|---|---|
| `ToolCatalog` | admits write tools, but their public executor refuses. The real executors are private and handed out only against the `WriteCapability`, issued **once** (`grantWriteCapability()`, a second call throws). |
| `ActionService` (`WriteProposals`) | the only holder of the capability. `propose` validates the arguments against the tool's schema, describes the change, adds it to the turn's change set (the set's first change supersedes the open set), stores and audits it, and returns `{"status":"awaiting_confirmation","executed":false,…}` to the model. `confirm` / `cancel` record a decision on a whole set exactly once (compare-and-set, undone if any change loses a race). `executeConfirmed` runs a confirmed set in order. |
| `ProposingToolExecutor` | what an agent gets for a write tool (`AgentToolProvider`); calls `propose`. A new change doesn't use `maxToolCalls` (bounded by `agentic.actions.max-changes`); a refused or repeated proposal does. |
| `PendingAction` / `ActionStatus` | the state machine: `PROPOSED` → `CONFIRMED` → `EXECUTING` → `EXECUTED` / `FAILED` / `DENIED`; `CONFIRMED` → `STALE` (checked before the set's first write) / `SKIPPED` (an earlier change in the set was not carried out); `PROPOSED` → `CANCELLED` / `EXPIRED` / `SUPERSEDED` / `WITHDRAWN`. `changeSetId` and `position` place it in its set. Expiry is applied lazily when read (no timer). |
| `PendingActionStore`, `AuditStore` | SPIs, in memory for now (Phase 4 persists them). Every transition is an `AuditEvent` with the arguments and the outcome. |
| `ActionPreconditions` | host SPI per tool: the human summary and entities for the card, the entity's rights checked **at proposal**, and a version token; `staleReason` compares it at execution. |
| `AgenticAssistant` | `confirmActions` / `cancelAction` record the decision synchronously and start a turn: execute the set (for confirm, each write shielded from cancellation by `TurnHandle.uninterruptibly`), then the supervisor gets the `action-outcome` prompt, filled with data only (one entry per change). `confirmAction` is `confirmActions` with one id. `actions(conversationId)` lists them for the UI. |

Guarantees:
- **No write without a confirmed action.** Nothing but `ActionService` can reach a write executor (tests:
  `ToolCatalogTest`, `ActionServiceTest`).
- **Exactly once.** Decide and execute are compare-and-set transitions; a double click gets
  `ActionNotOpenException(ALREADY_DECIDED)` and records nothing; a change that is not `CONFIRMED` never runs. Writes
  are never retried; an interrupted write is `FAILED` with "outcome unknown".
- **As the user, rechecked.** The `ToolAccessPolicy` chain runs again at execution (`DENIED`), then
  `staleReason` (`STALE`), then the tool runs with the confirming user's `RequestContext`. Only the proposer can
  decide, only in the action's conversation, only before expiry.
- **Busy conversation, cancel, timeout.** If the confirm turn can't start (`TurnRejectedException`), or ends before
  all its writes ran, the changes not yet run are `PROPOSED` again so the user can press Confirm again; a cancel takes
  effect between two writes, never inside one. A cancellation stands either way.
- **The model knows.** The `pendingActions` context block lists the conversation's latest actions and their state, so
  the supervisor can answer "did it go through?" and tell a user who types "yes" to press Confirm.

Behavior lives in files: the envelope prompt (`needs_confirmation`, "Changes"), the supervisor's rules, the
`action-outcome` prompt and the sample `write-actions` skill. Settings: `agentic.actions.ttl` (30m, per set),
`agentic.actions.context-actions` (10 changes), `agentic.actions.max-changes` (20 per set).
`AssistantReply.proposedActions` and `TurnListener.actionProposed` carry new proposals to the caller.

### 15.3 Limitations
- In memory: proposals and the audit trail are lost on restart (Phase 4 persists `PendingActionStore`, including
  `changeSetId` and `position`).
- No HTTP/SSE endpoints yet (Phase 3b); confirmation is a Java call.
- A change set is not a transaction: the changes that ran before a failure stay made. The framework stops after the
  failure and reports every change's result; undoing is a new request.
- The mock write tools (`abc_add_timesheet_line`, `abc_submit_timesheet`, `abc_update_task_progress`) stand in for
  the real ABC write set, which needs the discovery STOP GATE. None of them creates a record, so the "propose the
  next step after Confirm" flow is covered by a deterministic test only, not by a real-model scenario.

### 15.4 Change sets (2026-12-12)

Field use showed the one-open-proposal rule failing real requests: "create these four roles" became four rounds of
"next one", and a request whose later steps needed an id created by an earlier one stopped after the first Confirm.

**Unit of decision = the turn.** Every change proposed in one turn, by any specialist and any number of briefs, joins
one change set (`PendingAction.changeSetId`, `position`). The user decides once per set: `confirmActions(ids)` runs
the listed changes and cancels the set's other open ones (left out on the card); `cancelAction` cancels the set. The
decision is all-or-nothing. A new turn's first proposal supersedes the open set; proposals in the same turn never
supersede each other. The set shares one expiry.

**Why the turn and not the model's own grouping.** Java can't know which changes belong together, and asking the
model to declare groups adds a protocol it can get wrong. The turn is the user's request: what it proposed is what
the user asked for. No routing or interpretation in Java: it only groups, orders and bounds.

**Execution order and failure.** Confirmed changes run in proposal order (the prompts tell specialists to propose in
the order they must run). The data versions are checked for the whole set before the first write, so the set's own
writes don't make its later changes stale, and a set whose data someone else changed meanwhile runs not at all.
After a change that is not carried out, the rest are `SKIPPED`: a later change may rely on an earlier one (submit a
time sheet after adding its hours), and continuing could do harm. Permission is re-checked before every write.

**Guards in the turn.** The same change (same tool, same arguments) proposed twice in a turn, e.g. by a re-brief or a
repaired reply, is recorded once; the model is told it was already proposed. A set holds at most
`agentic.actions.max-changes`; beyond it the model is told to list the rest as gaps. New changes don't use the
agent's `maxToolCalls` (sized for lookups); refused or repeated proposals do, so a looping model is stopped. The
LangChain4j round-trip backstop is sized for both (`AgentToolProvider.maxToolCallsPerCall`).

**Dependent steps.** A step that needs an id that doesn't exist yet can't be in the same set. The specialist lists it
under `gaps` as "after confirmation"; the supervisor names it in the proposal; after Confirm, the `action-outcome`
prompt tells the supervisor to propose the next such step with the new ids under KNOWN, only steps the user asked
for, never after a Cancel or a failed prerequisite. This is prompt-driven: the outcome message carries each change's
result and details (new ids), the conversation data carries the request.

Tests: `ActionServiceTest` (sets, duplicates, limit, partial confirmation, all-or-nothing decisions, ordered run with
stop, cancel between writes) and `AbcActionsTest` (end to end with the mock gateway: confirm all, left-out changes,
stale data runs nothing, failure skips the rest, cancel the set, two briefs one set, the lookup budget, the next step
proposed in the confirmation turn, never left hanging under cancellation races).

## 16. Loop invariants and hardening (release 1)

Release 1 targets a supervisor-to-agents loop without flaws in the framework. That is made testable as invariants
that hold for every turn, whatever the model does:

1. Every turn ends exactly once: completed, failed, cancelled or timed out; the listener and the result agree and
   the conversation is freed.
2. A turn that doesn't complete leaves nothing in the conversation.
3. The caller gets an answer or a typed error (`TurnRejectedException`, `TurnCancelledException`,
   `TurnFailedException` with a reason: `MODEL_UNAVAILABLE`, `MODEL_REFUSED`, `INVALID_MODEL_OUTPUT`, `INTERNAL`);
   never a blank answer, raw JSON or an untyped exception.
4. No write without a confirmed action, executed at most once, never interrupted halfway; after its turn ends a
   confirmed action is final or open again, never `CONFIRMED` or `EXECUTING`, and its outcome is on record even if
   the model call after the write fails.
5. Every turn is bounded (turn timeout, delegation, tool-call and repair limits).
6. A specialist's malformed envelope is repaired or reported; a supervisor's malformed plan is repaired or the turn
   fails typed.
7. A specialist with data tools answers `complete` or `needs_confirmation` only after a tool call in that call
   (shape check, not a judgement of the content).

**Where the framework stops and the AI proxy starts.** Retries, rate limits, budgets, fallback models and content
filters belong to the AI proxy in front of the models (decided 2026-12-11). When the proxy refuses or fails, the
framework's job is invariant 1–4: the turn ends cleanly with `MODEL_UNAVAILABLE` or `MODEL_REFUSED`.

**What hardening changed** (each with a test in `LoopInvariantsTest` or `AbcActionsTest`):

| Flaw found | Fix |
|---|---|
| A failed model call reached the caller as whatever LangChain4j threw | `TurnFailedException` with a reason, classified from the cause chain; the original is the cause |
| An unparseable plan, an unknown or missing agent name, or `done` without a response failed the turn or gave an empty answer | `PlanCheckingChatModel`: the plan is sent back once with what was wrong (`plan-repair` prompt); if it stays invalid the turn fails `INVALID_MODEL_OUTPUT` |
| A turn waited for the previous summary for up to the whole turn timeout, so one slow summary call could time out the user's next turn | a turn waits at most a quarter of its timeout (10 s at most); the update finishes in the background |
| A cancel or timeout could interrupt a confirmed write halfway ("outcome unknown") | the write runs in `TurnHandle.uninterruptibly`: a cancel arriving meanwhile takes effect right after it |
| A confirm turn cancelled before its write left the action `CONFIRMED` for good | the action is open again (`PROPOSED`) when its turn ends before the write |
| An exception from the precondition check (e.g. the record deleted meanwhile) left the action `EXECUTING` for good | anything that goes wrong after `EXECUTING` ends the action `FAILED` |
| A turn that proposed a change and then failed or timed out left the proposal open: the user never saw it, but it could be confirmed and the supervisor was told it was waiting | proposals of a turn that doesn't complete become `WITHDRAWN` (final; shown to the supervisor as never delivered) |
| An entity entry without `type` or `id` rejected the whole envelope; with qwen3-8b this used up the repairs, turned correct answers into errors and pushed turns past the timeout | entity entries without type or id are dropped (logged); the answer stands |
| The envelope repair prompt listed the statuses without `needs_confirmation`, steering a proposing specialist away from it | the example lists every status from `SpecialistResponse.Status.ALL` |
| A turn interrupted by a cancel or timeout was logged as an internal error with a stack trace | logged once as cancelled/timed out; `INTERNAL` is reserved for real failures |
| Right after a timeout, the next message got a bare "already has a turn running" while the worker stopped | the rejection says the previous turn is still stopping; the conversation frees when the worker exits (milliseconds with the JDK HTTP client) |
| With a real model (qwen3-8b), a specialist sometimes answered `complete` without calling any tool, with invented data (Apollo "GREEN", a made-up manager) | the envelope guardrail checks grounding: a specialist that has data tools must have called one in this call before answering `complete` or `needs_confirmation`; otherwise it is sent back to look the data up (LangChain4j runs the tool calls of the repaired reply). If it never does, its result becomes `status=error`, never invented data |
| A specialist asked the user to choose between records it never looked up ("two projects called Apollo", one of them invented) | a `needs_info` reply that names entities or cites evidence must rest on a tool call as well; a plain question needs none |
| Specialists got only today's date and resolved "last week" wrongly (small models get calendar arithmetic wrong) | the specialist context also gives this week, last week, this month and next month as dates (ISO weeks); which one a question means is still the model's call |
| The supervisor resolved "last week" itself, without the ranges, and passed wrong dates in the task | the supervisor's `user` context block has the same ranges (`CalendarRanges`) |
| Specialists asked the user for ids they could have searched for | a `needs_info` reply with no data-tool call gets one reminder to look it up first; asked again, the question stands |

**Diagnosis.** Logger `io.github.achulaprasanna.agentic.trace` at DEBUG logs every model call in full (messages, the
tools offered, response format, reply); `dev.langchain4j.agentic.supervisor` at INFO logs each plan. Both are on in
the sample's test logging.

**Real-model scenarios.** `ScenarioLlmTest` (`@Tag("llm")`, `agentic-sample`) runs conversation scenarios against a
real model several times each, on fresh mock data: routing, two specialists, follow-ups, missing information,
off-topic, no data, propose → Confirm / Cancel, a typed "yes", a topic switch while a proposal waits, and hostile
text planted in tool data. Framework invariants are checked on every turn and fail the test; behavior checks are
reported as pass rates. Results and their classification: `docs/hardening-results.md`.

## 17. How the supervisor and specialists communicate

Design and reasoning: `docs/design-agent-communication.md`. In short:

- **One writer.** Only the supervisor writes for the user. Specialists return findings: facts for the supervisor.
  Presentation rules are the supervisor's (`supervisor-answer-style`); specialists don't include them.
- **Briefs.** The supervisor writes each `task` as `GOAL` / `YOUR PART` / `KNOWN` / `RETURN`. A specialist uses the
  goal to judge what in a large tool result matters, and its skills for what a kind of request needs
  (`executive-briefing`).
- **References, not retelling.** When one specialist needs another's result, the supervisor passes ids and values
  in `KNOWN`; the specialist looks up the details itself.
- **Completeness is stated.** Findings give totals, what was left out, what was not found and what was cut off;
  `gaps` lists what the brief asked for and could not be found.
- **The supervisor keeps every finding of a turn.** Its turn memory (`agentic.memory.planner-max-tokens`, 8000)
  holds at least three replies of the maximum size; `BudgetCheck` warns at startup if not.
- **Large results** come in pages (§8.5), and **long conversations** have an outline tool next to search and
  turns-by-number (`conversation_outline`).

None of this is orchestration in Java: who is briefed, in which order, what is kept and how the answer is written
are the models' decisions, guided by the prompt files. Java reads replies leniently, checks grounding, keeps pages
and budgets, and enforces confirmations.
