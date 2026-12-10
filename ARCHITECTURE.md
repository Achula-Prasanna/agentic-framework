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
AgenticAssistant.chat(conversationId, msg)
  └─ ConversationalSupervisor.chat(@MemoryId conversationId, @V("request") msg)   ← LangChain4j proxy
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
| `OpenAiChatModel`, `OllamaChatModel` + `JdkHttpClientBuilder` | Models, on the JDK HTTP client. |

Considered but not used:

- The **declarative API** (`@SupervisorAgent`, `@Agent` on interfaces, `createAgenticSystem`) needs one Java
  interface per agent, which contradicts "file only".
- **`langchain4j-skills`** loads `SKILL.md` *skills*, which are tools for one agent, not agent definitions.
  Skills are also out of scope.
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
| `AgenticAssistant` timeout | LangChain4j has no wall-clock limit for a whole supervisor run, only per-HTTP-request model timeouts. |
| `AgenticFrameworkConfiguration`, `@EnableAgenticFramework` | No plain-Spring integration (only Boot starters, which are excluded). |

## 5. Extension points for later phases

| Interface | Phase 1 implementation | Later |
|---|---|---|
| `DefinitionSource` | `ClasspathDefinitionSource` | filesystem / DB sources; hot reload (rebuild the agentic system, see 6.4) |
| `ModelProvider` | `OpenAiCompatibleModelProvider` (+ `OllamaModelProvider` in the sample) | Anthropic, Azure OpenAI, ABC-managed endpoints |
| `CustomAgent` | `EchoCustomAgent` (sample) | ABC-integrated Java agents |
| Memory | `chatMemoryProvider` → `MessageWindowChatMemory` (in-memory) | `MessageWindowChatMemory.builder().chatMemoryStore(...)` for persistence; `AgenticScopePersister.setStore(...)` for scopes |
| Tools / MCP | not built | `AgentBuilder.tools(...)` / `toolProvider(...)` per specialist; `langchain4j-agentic-mcp` |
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
   supervisor-written answer (`SupervisorPlanner.nextAction`). A unit test covers this.
4. **Sub-agents are fixed at `build()`.** `SupervisorAgentService` has no way to add or remove sub-agents
   later. Adding an agent at runtime means building a new supervisor. AgenticScopes live in a registry owned by
   each built supervisor, so a rebuild also drops in-memory conversations unless memory and scopes are
   persisted.
5. **The supervisor context is written with `writeStateIfAbsent`.** It's stored once per conversation scope, so
   a changed prompt only applies to new conversations, or after a restart.
6. **Scopes and memories are never evicted** in Phase 1. One AgenticScope and one chat memory are kept per
   conversation id for the life of the process. `ConversationalSupervisor.evictAgenticScope(id)` exists for a
   later session-end hook.
7. **Scope state carries over between turns** in the same conversation (for example the previous `task`). The
   supervisor always passes a fresh `task`, so this is harmless today.
8. **Memory window vs. delegation steps.** The planner's memory holds its own JSON steps. A turn with two
   delegations uses about six messages, so `max-messages=20` covers roughly the last three turns.
9. **System prompts go through LangChain4j's `PromptTemplate`**, so a literal `{{x}}` in an agent prompt would
   be read as a variable. The validator rejects leftover `{{` after includes are resolved.
10. **The LLM sees agent ids with a suffix** such as `project-specialist$0`, which LangChain4j assigns. It
    resolves either form (`findAgentByName` falls back to the plain name), and the listener reports plain names.
11. **Timeout.** On timeout the call is cancelled (thread interrupted), but an in-flight HTTP request may finish
    in the background. The per-request limit is the profile's `timeout`.

## 7. Dependency notes

- **Jackson.** LangChain4j 1.24.1 core, open-ai and ollama use **Jackson 2** (`com.fasterxml.jackson`, version
  `2.23.0` in `langchain4j-parent`), so Jackson 2 is required at runtime. The framework's own JSON/YAML uses
  **Jackson 3.3.0** (`tools.jackson`). LangChain4j also ships an opt-in `langchain4j-core-jackson3` module,
  which isn't used in Phase 1. Both Jackson BOMs manage `jackson-annotations` at `2.23`.
- **The LangChain4j BOM *does* manage `langchain4j-agentic`** (at `1.24.1-beta34`) in 1.24.1, unlike older
  versions. It's still pinned explicitly, as requested.
- **HTTP.** `langchain4j-open-ai` and `langchain4j-ollama` 1.24.1 depend on `langchain4j-http-client-jdk`, with
  no OkHttp or Netty. The enforcer bans OkHttp, the Apache client and any Netty other than `4.2.18.Final`.
- **Enforcer:** `dependencyConvergence`, `banDuplicatePomDependencyVersions`, Java `[17,)`, and banned
  `org.springframework.boot:*`, `javax.servlet:*`, and any `langchain4j-core` / `jackson-core` /
  `jackson-databind` / Netty that isn't at the pinned version.
- **Java 17 baseline.** The build targets `--release 17`, which is the baseline of Spring Framework 7, LangChain4j
  1.24.1, Jackson 3 and JUnit 6, so the framework runs on JDK 17, 21 and 25. No Java 21+ APIs are used (for
  example, `AgenticAssistant` uses a platform-thread pool rather than virtual threads). Builds compile with
  `-parameters`.
