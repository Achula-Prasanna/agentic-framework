# ABC Agentic Framework — Phase 2 (agent capabilities)

A reusable Java framework for LLM agents, built on **LangChain4j 1.24.1 / langchain4j-agentic 1.24.1-beta34**
and **plain Spring 7.0.9** (no Spring Boot). It's meant to be embedded in ABC.

Agents are defined in `.md` or `.json` files. A LangChain4j **supervisor** LLM decides which agent(s) to call,
based on their descriptions. Specialists answer with read-only ABC tools (mock data in Phase 2), skills, and a
structured `specialist-response-v1` envelope; the supervisor keeps the conversation through memory layers
(transcript, recent turns, summary, entity register, recall agent). Java loads the files, builds the agents,
enforces limits and budgets, and hot-reloads edited files. See [ARCHITECTURE.md](ARCHITECTURE.md) for the design
and [docs/phase-2-report.md](docs/phase-2-report.md) for what Phase 2 delivered.

```
agentic-framework-parent   pom.xml – version pins, dependencyManagement, Maven Enforcer rules
├── agentic-core            the framework (definitions, models, tools, agentic system builder, facade, Spring config)
├── agentic-abc             ABC gateway SPI, the mock gateway (fixtures in mock-abc/) and the ten abc_ read tools
└── agentic-sample          sample ABC agents, EchoCustomAgent, OllamaModelProvider, console demo
```

## Requirements

- JDK **17 or newer** (17, 21 and 25 all work; bytecode targets Java 17 and the enforcer requires `[17,)`)
- Maven 3.9+
- For the demo: LM Studio (or any OpenAI-compatible server) with a model loaded and the server started

## Build

```bash
mvn verify            # compile, unit tests (scripted ChatModel, no LLM), enforcer rules
mvn verify -Pllm      # ONLY the @Tag("llm") tests (routing + Phase 2 acceptance), against the model in models.yaml
```

Real-model scenarios (hardening; slow: each scenario runs several times on fresh mock data):

```bash
LMSTUDIO_MODEL=qwen3-8b mvn verify -Pllm -pl agentic-sample -am -Dtest=ScenarioLlmTest -Dsurefire.failIfNoSpecifiedTests=false -Dscenario.runs=3
```

The report goes to `agentic-sample/target/hardening/scenario-results.md`; findings are kept in
`docs/hardening-results.md`.

## Run the demo (LM Studio)

```bash
export LMSTUDIO_BASE_URL=http://localhost:1234/v1     # default
export LMSTUDIO_MODEL=qwen2.5-7b-instruct             # the model id shown in LM Studio
mvn -q install -DskipTests
mvn -q -pl agentic-sample exec:java
```

Example (the wording depends on the model):

```
you> What's the health of project Apollo?
assistant> Apollo (30123) is RED: integration testing is three weeks behind because of the vendor's API ...
  [agents invoked: project-specialist; graph 1-3f9c2a1b]
  [project-specialist: complete, entities [project 30123]]
```

The data comes from the mock gateway (`agentic-abc/src/main/resources/mock-abc/`). Things to try: "Who is
overallocated next month and are they on Apollo?", "Did I submit last week's timesheet?", "Why was Lena's
timesheet rejected?", then "What about that project?" after asking about one.

`/new` starts a new conversation, `/page project 30123` simulates being on a ABC page (`/page` clears it),
`/reload` reloads the agent files and `/quit` exits. Phase 2 has no identity resolution, so the demo runs as a fixed test user (`demo.user`). To see the supervisor's routing decisions in the log, set
`org.slf4j.simpleLogger.log.dev.langchain4j.agentic.supervisor=info` in
`agentic-sample/src/main/resources/simplelogger.properties`.

Routing quality depends on the model. LangChain4j's supervisor asks the model for strict JSON on every step,
so very small local models may mis-route or fail to parse. A 7B+ instruct model is a sensible minimum.

## Embed in a host Spring 7 context

```java
@Configuration
@EnableAgenticFramework            // imports AgenticFrameworkConfiguration
@ComponentScan("com.example.myagents")
class HostConfig {}

AgenticAssistant assistant = ctx.getBean(AgenticAssistant.class);
UserContext user = new UserContext("pat", "Pat Example", Locale.US, ZoneId.of("Europe/Berlin"));
RequestContext request = RequestContext.of(conversationId, user)
        .withPage(new PageContext("project", "30123"));       // optional: the page the user is on
AssistantReply reply = assistant.chat(request, "Who is overallocated next month?");
reply.answer();             // the supervisor's final answer
reply.invokedAgents();      // e.g. [resource-specialist]
reply.specialistResults();  // each specialist's envelope (status, entities, evidence, ...)
reply.graphVersion();       // which loaded agent graph answered

// or without blocking: the turn runs on the framework's threads
TurnHandle turn = assistant.submit(request, "Who is overallocated next month?", listener);
turn.result().thenAccept(r -> ...);   // or turn.cancel() when the user goes away
```

In a host application:

- **Limits**: one turn at a time per conversation, and per-server and per-user limits
  (`agentic.execution.*`). Over a limit, `submit`/`chat` throw `TurnRejectedException` at once with the reason
  (`CONVERSATION_BUSY`, `SERVER_BUSY`, `USER_BUSY`); nothing is queued. A cancelled or timed-out turn ends with
  `TurnCancelledException` and leaves nothing in the conversation. `assistant.turnStats()` gives the counters.
- **Failures**: a turn that fails ends with `TurnFailedException` and leaves nothing in the conversation, which stays
  usable. Its `reason()` tells the host how to word it: `MODEL_UNAVAILABLE` (the model or AI proxy failed, timed
  out or rate-limited), `MODEL_REFUSED` (a content filter), `INVALID_MODEL_OUTPUT` (the supervisor's plan stayed
  invalid after `agentic.limits.plan-repairs` repairs), `INTERNAL` (a bug; logged with the stack trace). Retries and
  rate limits are the AI proxy's job, not the framework's.
- **Thread context**: the framework runs chats on its own threads. To carry request-bound state (security
  context, MDC, tenant) to agents and tools, register a Spring `TaskDecorator` bean named `agenticTaskDecorator`.
- **Ending conversations**: call `assistant.endConversation(conversationId)` when you know it is over (e.g. on
  session end); idle ones are released after `agentic.memory.idle-timeout`.
- **Bean types**: the framework publishes only framework-typed beans; replace `agenticRuntime` to change its clock
  or token counter.

For the ABC tools add `@Import(AbcToolsConfiguration.class)` (module `agentic-abc`). The `RequestContext` is
written to the turn's LangChain4j `AgenticScope` under the key `requestContext`, where tools and custom agents
read it (`RequestContext.from(scope)`). It reaches the supervisor's prompt through the `user` and `page` context
blocks.

Properties are all optional and read from the Spring `Environment`. `classpath:agentic.properties` is loaded if
it exists:

| Property | Default |
|---|---|
| `agentic.definitions.location` | `classpath:/agents/` |
| `agentic.prompts.location` | `classpath:/prompts/` |
| `agentic.models.location` | `classpath:/models.yaml` |
| `agentic.limits.max-iterations` | `6` (max sub-agent calls per message) |
| `agentic.limits.timeout` | `120s` (per turn; a longer turn is cancelled) |
| `agentic.execution.max-concurrent-turns` | `32` (per server) |
| `agentic.execution.max-concurrent-turns-per-user` | `3` |
| `agentic.execution.max-concurrent-summaries` | `2` (background summaries, separate from turns) |
| `agentic.definitions.directory` | none (folder with `agents/`, `prompts/`, `skills/` overriding the classpath) |
| `agentic.reload.enabled` | `true` (watch that folder and hot-reload) |
| `agentic.reload.debounce` | `500ms` |
| `agentic.context.max-tokens` | `3000` (supervisor context; trimmed in a fixed order when over) |
| `agentic.memory.recent-turns` | `6` (turns the supervisor sees verbatim; older ones are summarized) |
| `agentic.memory.summary-max-tokens` | `400` (size the rolling summary is asked to keep) |
| `agentic.memory.summary-model` | `default` (model profile that writes the summary) |
| `agentic.memory.planner-max-tokens` | `2000` (supervisor's planning memory, a token window) |
| `agentic.memory.idle-timeout` | `2h` (release a conversation after this long without a turn; `0` = only on `endConversation`) |
| `agentic.skills.location` | `classpath:/skills/` |
| `agentic.tools.max-result-tokens` | `2000` |
| `agentic.tools.max-calls` | `5` (per specialist call; `limits.maxToolCalls` per agent) |
| `agentic.tools.scan-beans` | `true` (`false`: tools only from `ToolSource` beans, plus the framework's own) |
| `agentic.envelope.max-tokens` | `800` |
| `agentic.envelope.repair-retries` | `2` |

**No token streaming.** The answer arrives in one piece at the end of the turn: the LangChain4j 1.24.1-beta34
supervisor writes its answer inside a JSON plan from a non-streaming call (ARCHITECTURE §14.1). Use the
`TurnListener` progress events (agent started, tool running, action proposed) to show activity meanwhile.

## Conversation memory and the supervisor context

The supervisor definition's body is a **template** rendered on every turn. `{{context: name}}` inserts a data
block; the template decides which blocks appear, in which order and how they are introduced:

| Block | Content |
|---|---|
| `user` | name, locale, time zone, today's date in the user's time zone |
| `page` | the ABC page the user is on, if known |
| `summary` | rolling summary of older turns (written by `prompts/conversation-summary.md`) |
| `entities` | ABC items named in specialist envelopes so far, most recent first |
| `recentTurns` | the turns after the summary, verbatim, newest last |

Add a block by registering a `ContextContributor` bean. Older details stay reachable through the
`conversation-history` agent (`conversation_search`, `conversation_get_turns`). Every turn is kept in the
`ConversationTranscript` (in memory in Phase 2; `AgenticAssistant.transcript()`). Specialists keep no conversation
memory; they get today's date, time zone and locale from `prompts/specialist-context.md` (framework default).

## Edit agents without a rebuild (override folder + hot reload)

Set `agentic.definitions.directory` to a folder with any of `agents/`, `prompts/` and `skills/`:

- a definition there replaces the classpath one with the same `id` (or adds a new agent);
- a prompt fragment there replaces the classpath one with the same name, also for classpath agents that include it;
- a skill folder there replaces the classpath skill with the same name.

With `agentic.reload.enabled=true` (the default when the folder is set) the folder is watched. After
`agentic.reload.debounce` (500ms) of quiet, everything is reloaded, validated and swapped in atomically:

- requests already running finish on the old graph;
- a broken edit keeps the last good graph and logs each problem with its file;
- conversations keep their transcript, summary and entity register (only the planner's scratch memory restarts).

Every reply carries `graphVersion` (`<reload count>-<hash of everything loaded>`); a definition may also declare
its own `version:`. Set `agentic.reload.enabled=false` to turn reloading off (changes then need a restart).

## Add an agent (file only, no Java)

Drop a file into `src/main/resources/agents/` and restart. The supervisor sees it right away.

```markdown
---
id: budget-specialist
type: specialist
description: >
  Answers questions about project budgets, costs and forecasts.
  Not for time sheets, schedules or resource capacity.
model: default
---
# Role
You are the Budget specialist ...
{{include: no-live-data}}
```

- `description` is the **routing contract**. The supervisor LLM reads only this to decide when to call the
  agent, so say what the agent handles *and* what it doesn't.
- The body is the system prompt. `{{include: name}}` inserts `prompts/name(.md|.txt)` as plain text, and
  includes can be nested. Any other `{{...}}` is rejected, because LangChain4j would treat it as a template
  variable.
- The JSON form has the same fields, with `systemPrompt` as a string. The schema is in
  `agentic-core/src/main/resources/META-INF/agentic/agent-definition.schema.json`.
- At startup the framework fails fast if a required field is missing, an id is duplicated, a model profile is
  unknown, there isn't exactly one supervisor, or a handler bean is missing. Every error message names the file.

Each specialist receives one argument, `task`, which the supervisor writes as a self-contained instruction, and
replies with a `specialist-response-v1` JSON envelope (`status`, `answer`, `entities`, `evidence`, `assumptions`,
`confidence`, `missingInfo`). The framework adds the envelope instructions to every specialist prompt, checks the
shape, sends an invalid or oversized envelope back for repair (`agentic.envelope.repair-retries`, default 2;
`agentic.envelope.max-tokens`, default 800), and gives the supervisor `status=error` if it stays invalid.
`AssistantReply.specialistResults()` returns the envelopes. Set `structuredOutput: true` on a model profile whose
server supports JSON-schema response formats; otherwise the JSON is requested in the prompt.

## ABC read tools and the mock gateway (Phase 2)

`agentic-abc` holds what is ABC-specific. A host adds it with `@Import(AbcToolsConfiguration.class)` next to
`@EnableAgenticFramework`, as the sample does.

| Domain | Tools |
|---|---|
| `project` | `abc_search_projects`, `abc_get_project`, `abc_get_project_tasks`, `abc_get_project_health` |
| `timesheet` | `abc_search_timesheets` (without `resourceId`: the current user's own), `abc_get_timesheet`, `abc_get_missing_timesheets` |
| `resource` | `abc_search_resources`, `abc_get_resource_allocation`, `abc_get_overallocated_resources` |

- Tools call only the gateway SPI (`ProjectGateway`, `TimeGateway`, `ResourceGateway`), passing the current
  `UserContext`. In Phase 2 all three are `MockAbcGateway`; Phase 3 brings the real gateway.
- The mock's fake data is in `agentic-abc/src/main/resources/mock-abc/`, with dates relative to today (see the
  README there): projects Apollo (red), Borealis, Cygnus and Delta Office Move; six people, three of them
  overallocated next month; last week's time sheets with a draft (Demo User, the console demo's user), a
  rejection and a missing one.
- Lists are paged: `limit` (default 20, max 50) and an opaque `cursor`. A result with more items says so with
  `"truncated": true`, `total`, `returned`, `nextCursor` and a `hint`.
- Unknown ids and bad arguments become `not_found` / `invalid_argument` errors the model can act on.

## Give an agent tools (no tool names in definitions)

Tools are LangChain4j `@Tool` methods on Spring beans, or tools from a `ToolSource` (e.g. an MCP server). Each tool
says which domain(s) it belongs to with `domainHint`, and whether it only reads with MCP's standard `readOnlyHint`:

```java
@Tool(name = "abc_get_resource_allocation", value = "Returns one person's allocation per month.", metadata = """
        {"domainHint": ["resource", "project"], "readOnlyHint": true}""")
public String getResourceAllocation(@P("the resource id") String resourceId, ..., AgenticScope scope) { ... }
```

Each specialist declares the domains it serves and gets every tool in any of them, so a new tool with a matching
domain reaches the right agents with no edit, and a tool with several domains reaches several agents:

```yaml
domains: [resource]            # a domain or a list of domains
toolSearch: false             # true: LangChain4j tool search instead of listing every tool
limits:
  maxToolCalls: 5             # default agentic.tools.max-calls
```

- Tools with `readOnlyHint: true` run when the agent calls them. Any other tool changes data (a missing hint counts
  as not read-only, as in the MCP specification): the agent's call only **proposes** it, see below.
- An MCP server can't send `domainHint` as an annotation (LangChain4j keeps only the standard ones): put it in the
  tool's `_meta`, which LangChain4j copies into the same metadata.
- Declare tool beans with their concrete type, or they are not found.
- A tool reads the current user with an `AgenticScope` parameter: `scope.readState(RequestContext.SCOPE_KEY, null)`.
- Throw `ToolFailure(code, message)` for errors the model may see ("project 999 does not exist"). Any other
  exception reaches the model only as `internal_error`.
- Results above `agentic.tools.max-result-tokens` (2000) are replaced by a `truncated` marker asking for narrower
  filters. Past `maxToolCalls` the model is told to answer with what it has.
- Startup logs which tools each agent gets, tools that reach no agent, and agents whose domains have no tool.

**Tools from elsewhere.** A host whose tools live in its own runtime (an internal tool catalog, an MCP server)
registers a `ToolSource` bean that lists them as LangChain4j `ToolSpecification`s, with `domainHint` and `readOnlyHint` in
their metadata, and executes them through that runtime. Set `agentic.tools.scan-beans=false` if the same tools also exist
as `@Tool` beans, so they are not catalogued twice. The framework's own recall tools are always there.

**Per-caller access.** A `ToolAccessPolicy` bean narrows each specialist's tools to what the current caller may use,
on every call (`permitted(agentId, selectedTools, requestContext)`). It can only remove tools, several policies
apply in `@Order`, and it fails closed: no caller or a failing policy means no tools for that call.

## Changes need the user's confirmation

A call to a tool that changes data creates a `PendingAction` and tells the model "awaiting confirmation"; nothing is
written. The reply carries it, and the UI shows a card with Confirm and Cancel:

```java
AssistantReply reply = assistant.chat(ctx, "Log 6 hours on the Apollo design task");
PendingAction card = reply.proposedActions().get(0);   // summary, entities, expiresAt
TurnHandle done = assistant.confirmAction(ctx, card.id(), listener);   // or cancelAction(...)
done.result().get().answer();   // "Done: 6 h added to time sheet 50002."
```

- Only the proposer can decide, only once (`ActionNotOpenException` otherwise), and only before
  `agentic.actions.ttl` (30m). A new proposal replaces the open one. The chat stays usable while one is open.
- On confirm the permission policies and the data version are checked again, then the tool runs once as the user,
  never retried. The supervisor explains the outcome; every step is in the `AuditStore`.
- Register an `ActionPreconditions` bean per tool family for the card's text, the user's rights at proposal time and
  the stale-data check (see `AbcActionPreconditions`).

## Add a skill

A skill is instructions an agent loads only when a task needs them. Add a folder under
`src/main/resources/skills/` and list it in the specialists that may use it:

```markdown
---
name: timesheet-policies
description: Time sheet rules ... Use for any question about whether a time sheet was submitted or approved.
---
# Time sheet rules
- A DRAFT time sheet has not been submitted ...
```

```yaml
skills: [abc-response-style, timesheet-policies]
```

- The agent's prompt lists only the names and descriptions of *its* skills. The model calls `activate_skill` to
  read one, so the `description` must say when to use it.
- Extra files in the folder (e.g. `references/indicators.md`) are read with `read_skill_resource`.
- Startup fails, naming the file, on an unknown skill or an invalid `SKILL.md`.
- How the agent is told to use skills is in the `skills-preamble` prompt; put a `prompts/skills-preamble.md` in
  your prompts folder to change the wording.
- Location: `agentic.skills.location` (default `classpath:/skills/`).

## Add a custom Java agent

1. Implement `CustomAgent` and register it as a Spring bean:

   ```java
   @Component("echoCustomAgent")
   public class EchoCustomAgent implements CustomAgent {
       public Object handle(String task, AgenticScope scope) { return "ECHO: " + task; }
   }
   ```

2. Add a definition file so the supervisor knows when to call it:

   ```markdown
   ---
   id: echo
   type: custom
   description: Returns the given text verbatim. Only when the user asks to echo something.
   handler: echoCustomAgent
   ---
   ```

The bean is wrapped with LangChain4j's own non-AI agent builder (`AgenticServices.nonAiAgentBuilder`), so to
the supervisor it looks exactly like an LLM specialist.

## Add a model profile

Edit `models.yaml`. Values may use `${ENV_VAR:default}` placeholders. API keys come **only** from the
environment variable named in `apiKeyEnv`, and an `apiKey:` field in the file is rejected.

```yaml
profiles:
  fast:
    provider: openai-compatible        # openai | openai-compatible | lmstudio | ollama (sample) | yours
    baseUrl: "${LMSTUDIO_BASE_URL:http://localhost:1234/v1}"
    modelName: qwen2.5-3b-instruct
    temperature: 0.2
    timeout: 60s                       # 60s, 500ms, 2m or ISO-8601 (PT60S)
    apiKeyEnv: LMSTUDIO_API_KEY        # optional
```

Then point any agent at it with `model: fast`. Each agent can use a different profile.

### Budgets

- `contextWindow` on a profile turns on the startup fit check for every agent that uses it; the error names the
  file and shows the sum (e.g. `tool results 5x2000 10000`). `maxOutputTokens` caps replies.
- The supervisor context is kept within `agentic.context.max-tokens`: older verbatim turns go first (the recall
  agent can still read them), then the least recently mentioned entities, then the summary is cut to
  `agentic.memory.summary-max-tokens`, then the newest turn. Policy, user, page and date are never cut.
- Every model call is logged with its profile, agent and token usage on logger `io.github.achulaprasanna.agentic.usage`
  (INFO), e.g. `profile=fast agent=project-specialist inputTokens=1134 outputTokens=96`.

## Add a model provider

Implement `ModelProvider` (`supports(providerName)` and `create(profile) → ChatModel`), then register it in
either of these ways:

- as a Spring bean in the host context, or
- with ServiceLoader: list the class in `META-INF/services/io.github.achulaprasanna.agentic.model.ModelProvider`.

`agentic-sample` registers `OllamaModelProvider` this way, from outside the framework module. Use the JDK HTTP
client (`new JdkHttpClientBuilder()`), and exclude any OkHttp/Netty transport the provider module pulls in. The
enforcer bans them anyway.
