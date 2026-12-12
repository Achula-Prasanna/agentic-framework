# ABC Agentic Framework

A reusable Java framework for LLM agents that runs inside a host web application. It is built on
**LangChain4j 1.24.1 / langchain4j-agentic 1.24.1-beta34** and **plain Spring 7.0.9** (no Spring Boot).

A **supervisor** model talks to the user and plans each request. **Specialist** agents look things up with the
host's tools and report what they found. Agents, prompts and skills are files; Java loads them, runs the turn
safely (limits, timeouts, permissions, confirmations) and keeps the conversation. The sample assistant (ABC, a
project management system on mock data) shows a complete setup. The design is in [ARCHITECTURE.md](ARCHITECTURE.md).

## How a turn works

```
user message
   │
   ▼
supervisor ──brief──▶ specialist ──tool calls──▶ host tools (as the current user)
   ▲                      │
   └──────findings────────┘        (repeated for each part of the request)
   │
   ▼
answer (written by the supervisor only)
```

1. The supervisor reads the message with the conversation data (user, page, summary, items discussed, recent turns).
2. For each part of the request it sends a specialist a **brief**: `GOAL`, `YOUR PART`, `KNOWN`, `RETURN`.
3. The specialist calls its tools and replies with its **findings**: JSON with `status` and `findings`, plus
   optional `entities`, `evidence`, `assumptions` and `gaps`.
4. When one specialist needs another's result, the supervisor passes the ids and values on in the next brief.
5. The supervisor writes the one answer the user sees.

Changes to data are only proposed; they run after the user presses Confirm.

## Repository layout

```
pom.xml                       version pins, dependency management, Maven Enforcer rules
agentic-core/                 the framework
agentic-abc/                  the ABC integration: gateway interfaces, mock gateway and data, abc_ tools
agentic-sample/               a host application: Spring configuration, console demo, real-model tests
docs/                         design notes, hardening results, phase prompts (docs/phases/)
```

What an application writes lives in one resource folder, `src/main/resources/agentic/`:

```
agentic/
  agents/          one file per agent: the supervisor and the specialists
  prompts/         text fragments that agents include with {{include: name}}
  skills/          one folder per skill, each with a SKILL.md
  models.yaml      model profiles (which server and model each agent uses)
```

In the sample:

| File | What it is |
|---|---|
| `agents/abc-supervisor.md` | how the supervisor plans, briefs, reads findings and writes the answer |
| `agents/project-specialist.md`, `time-specialist.md`, `resource-specialist.md` | one per ABC area |
| `agents/conversation-history.md` | looks up earlier turns of the conversation |
| `prompts/specialist-data-access.md` | rules all specialists share for using the data tools |
| `prompts/supervisor-answer-style.md` | how the supervisor presents the answer |
| `skills/executive-briefing/` | what a project briefing contains and which tool gives each part |
| `skills/project-health-rules/` | how to read health indicators |
| `skills/timesheet-policies/` | what each time sheet status means |
| `skills/write-actions/` | when and how to propose a change |

The framework's own prompts (the specialist reply contract, the summary prompt and others) are in
`agentic-core/src/main/resources/META-INF/agentic/prompts/`. An application overrides one by putting a file with
the same name in its `prompts/` folder.

## Build and run

Requirements:
- JDK 17 or newer;
- Maven 3.9+;
- for the demo and the real-model tests, LM Studio (or any OpenAI-compatible server) with a model loaded.

```bash
mvn verify        # build, unit tests with a scripted model (no LLM), enforcer rules
```

Console demo against LM Studio:

```bash
export LMSTUDIO_MODEL=qwen3-8b          # the model id shown in LM Studio
mvn -q install -DskipTests
mvn -q -pl agentic-sample exec:java
```

Things to try:
- "What's the health of project Apollo?"
- "Give me an executive briefing on Apollo."
- "Who working on my RED projects is overallocated next month?"
- "Did I submit last week's timesheet?"
- "Log 6 hours on Data migration in my draft time sheet."

Commands: `/new` starts a new conversation, `/page project 30123` simulates being on a page, `/reload` reloads the
files, `/quit` exits. The demo runs as a fixed test user.

Real-model scenarios. These are slow: each scenario runs several times on fresh mock data.

```bash
LMSTUDIO_MODEL=qwen3-8b mvn verify -Pllm -pl agentic-sample -am -Dtest=ScenarioLlmTest -Dsurefire.failIfNoSpecifiedTests=false -Dscenario.runs=3
```

Add `-Dscenario.only=<regex>` to run some scenarios only. The report is written to
`agentic-sample/target/hardening/scenario-results.md`; results are recorded in `docs/hardening-results.md`.

## Embed in a host application

```java
@Configuration
@EnableAgenticFramework
@Import(MyToolsConfiguration.class)      // your @Tool beans
class HostConfig {}

AgenticAssistant assistant = ctx.getBean(AgenticAssistant.class);
UserContext user = new UserContext("pat", "Pat Example", Locale.US, ZoneId.of("Europe/Berlin"));
RequestContext request = RequestContext.of(conversationId, user)
        .withPage(new PageContext("project", "30123"));       // optional: the page the user is on

AssistantReply reply = assistant.chat(request, "Who is overallocated next month?");
reply.answer();             // the supervisor's answer
reply.invokedAgents();      // e.g. [resource-specialist]
reply.specialistResults();  // each specialist's findings
reply.proposedActions();    // the change set waiting for Confirm

// or without blocking; the turn runs on the framework's threads
TurnHandle turn = assistant.submit(request, "Who is overallocated next month?", listener);
turn.result().thenAccept(r -> ...);      // or turn.cancel()
```

- **Limits.** One turn at a time per conversation, plus per-server and per-user limits (`agentic.execution.*`).
  - Over a limit, `chat` and `submit` throw `TurnRejectedException` (`CONVERSATION_BUSY`, `SERVER_BUSY` or
    `USER_BUSY`). Nothing is queued.
  - A cancelled or timed-out turn ends with `TurnCancelledException` and leaves nothing behind.
- **Failures.** A failed turn ends with `TurnFailedException` and leaves nothing behind; the conversation stays
  usable. `reason()` is one of:
  - `MODEL_UNAVAILABLE`: the model or proxy failed, timed out or rate-limited;
  - `MODEL_REFUSED`: a content filter;
  - `INVALID_MODEL_OUTPUT`: the supervisor's plan stayed invalid after one repair;
  - `INTERNAL`: a bug.

  Retries, rate limits and content filtering are the AI proxy's job.
- **The current user.** The `RequestContext` is in the turn's LangChain4j `AgenticScope`; tools read it with
  `RequestContext.from(scope)`. Every tool call runs as that user.
- **Thread context.** To carry request-bound state (security context, MDC, tenant) to tools, register a Spring
  `TaskDecorator` bean named `agenticTaskDecorator`.
- **Ending conversations.** Call `assistant.endConversation(id)` when one ends. Idle ones are released after
  `agentic.memory.idle-timeout`.
- **No token streaming.** The answer arrives in one piece. The LangChain4j supervisor writes it inside a JSON plan
  from a non-streaming call (ARCHITECTURE §14.1). `TurnListener` events (agent started, tool running, change
  proposed) can show progress meanwhile.

## Configuration

All properties are optional. They are read from the Spring `Environment`; `classpath:agentic.properties` is loaded
if it exists.

| Property | Default | Meaning |
|---|---|---|
| `agentic.definitions.location` | `classpath:/agentic/agents/` | agent files |
| `agentic.prompts.location` | `classpath:/agentic/prompts/` | include fragments and prompt overrides |
| `agentic.skills.location` | `classpath:/agentic/skills/` | skill folders |
| `agentic.models.location` | `classpath:/agentic/models.yaml` | model profiles |
| `agentic.limits.max-iterations` | `6` | specialist calls per message |
| `agentic.limits.timeout` | `120s` | per turn; a longer turn is cancelled |
| `agentic.execution.max-concurrent-turns` | `32` | per server |
| `agentic.execution.max-concurrent-turns-per-user` | `3` | |
| `agentic.execution.max-concurrent-summaries` | `2` | background summaries |
| `agentic.context.max-tokens` | `3000` | supervisor's conversation data, trimmed when over |
| `agentic.memory.recent-turns` | `6` | turns the supervisor sees word for word |
| `agentic.memory.summary-max-tokens` | `400` | size of the running summary of older turns |
| `agentic.memory.summary-model` | `default` | model profile that writes the summary |
| `agentic.memory.planner-max-tokens` | `8000` | the supervisor's memory within one turn (all findings of the turn; cleared when the next turn starts) |
| `agentic.memory.idle-timeout` | `2h` | release an idle conversation; `0` = only on `endConversation` |
| `agentic.envelope.max-tokens` | `1500` | size limit of one specialist reply |
| `agentic.envelope.repair-retries` | `2` | times one reply may be sent back (repair, grounding, look-up reminder) |
| `agentic.tools.max-result-tokens` | `2000` | page size of a tool result (a tool can set its own) |
| `agentic.tools.max-calls` | `5` | tool calls per specialist call (`limits.maxToolCalls` per agent) |
| `agentic.tools.scan-beans` | `true` | `false`: tools only from `ToolSource` beans |
| `agentic.actions.ttl` | `30m` | how long a change set can be confirmed |
| `agentic.actions.max-changes` | `20` | changes one change set may hold (new changes don't use `max-calls`) |
| `agentic.actions.context-actions` | `10` | latest changes the supervisor sees in its context |
| `agentic.definitions.directory` | none | a folder with `agents/`, `prompts/`, `skills/` that overrides the classpath |
| `agentic.reload.enabled` | `true` | watch that folder and hot-reload |

## Add an agent (a file, no Java)

```markdown
---
id: budget-specialist
type: specialist
description: >
  Finds facts about project budgets, costs and forecasts. Not for time sheets, schedules or resource capacity.
model: default
domains: [budget]
skills: [budget-rules]
---
# Role
You are the Budget specialist. You find facts about project budgets, costs and forecasts.

{{include: specialist-data-access}}
```

- `description` is what the supervisor reads to decide when to brief the agent. Say what it covers and what it doesn't.
- The body is the system prompt. `{{include: name}}` inserts `prompts/name.md` (or `.txt`).
- The framework appends the specialist reply contract (`specialist-response.md`) and today's date, week and month
  ranges (`specialist-context.md`).
- Startup fails, naming the file, on a missing field, a duplicate id, an unknown model profile or skill, or not
  exactly one supervisor. The JSON schema is in `agentic-core/src/main/resources/META-INF/agentic/agent-definition.schema.json`.

## Give agents tools

Tools are LangChain4j `@Tool` methods on Spring beans, or tools from a `ToolSource` bean (for example an MCP
client). A tool says which domains it belongs to and whether it only reads; a specialist gets every tool in its
`domains`:

```java
@Tool(name = "abc_get_resource_allocation", value = "Returns one person's allocation per month.", metadata = """
        {"domainHint": ["resource", "project"], "readOnlyHint": true}""")
public String getResourceAllocation(@P("the resource id") String resourceId, AgenticScope scope) { ... }
```

- **Reads and writes.** `readOnlyHint: true` tools run when called. Any other tool changes data: calling it only
  proposes the change (see below).
- **Errors.** Throw `ToolFailure(code, message)` for errors the model may see ("project 999 does not exist");
  other exceptions reach the model only as `internal_error`.
- **Large results.** A result larger than the page size is not cut. The specialist gets page 1 with a header and
  reads more pages with `read_result_page`. Set `maxResultTokens` in a tool's metadata for a larger page.
  - Tools that can return a lot should still offer filters and pages: smaller results are faster and cheaper.
- **Per-user access.** A `ToolAccessPolicy` bean narrows each specialist's tools to what the current user may use.
  It fails closed.
- **Tools from elsewhere.** A host whose tools live in another runtime registers a `ToolSource` bean that lists
  them with `domainHint` and `readOnlyHint` in their metadata.

## Changes need the user's confirmation

A call to a tool that changes data creates a `PendingAction`; nothing is written. All the changes proposed in one
turn form one **change set**, and the UI shows them as one card with Confirm and Cancel:

```java
List<PendingAction> card = reply.proposedActions();        // one change set, in order: summary, entities, expiresAt
TurnHandle done = assistant.confirmActions(request, idsTheUserKept, listener);  // Confirm
TurnHandle none = assistant.cancelAction(request, card.get(0).id(), listener);  // Cancel: the whole set
```

- "Create these four roles" is one card with four changes, not four rounds of "next one". The user can untick some
  before confirming; those are cancelled.
- Only the proposer can decide, once, for the whole set, and only before `agentic.actions.ttl`.
- On Confirm, the data the changes are based on is checked once for the whole set, before the first write. Then the
  changes run in the order they were proposed, each as the user with their rights checked again. If one is not
  carried out, the ones after it are skipped (a later change may rely on it).
- A step that needs the result of a change, such as the id of a record it creates, is proposed after the
  confirmation: the supervisor gets the outcome and proposes that step in the same turn.
- A new turn's proposal replaces a set that is still open. The same change proposed twice in a turn is recorded once.
- Every step is recorded in the `AuditStore`.
- An `ActionPreconditions` bean per tool family supplies the card text and the checks (see `AbcActionPreconditions`).

## Add a skill

A skill is instructions an agent reads only when a task needs them. Add a folder under `agentic/skills/` and list
it in the agents that may use it (`skills: [timesheet-policies]`):

```markdown
---
name: timesheet-policies
description: Time sheet rules ... Use for any question about whether a time sheet was submitted or approved.
---
# Time sheet rules
- A DRAFT time sheet has not been submitted ...
```

- The agent sees each skill's name and description, and calls `activate_skill` to read one. The description must
  therefore say when to use it.
- Extra files in the folder are read with `read_skill_resource`.

## Long conversations

What the supervisor gets on every turn:
- the last `recent-turns` turns, word for word;
- a running summary of older turns, with turn numbers;
- the list of items discussed so far.

For anything older it briefs the `conversation-history` agent. That agent has three tools:
- `conversation_outline`: one line per turn;
- `conversation_search`: matching words;
- `conversation_get_turns`: whole turns by number.

The full transcript is kept in memory for now (`ConversationTranscript`); Phase 4 stores it persistently.

## Add a custom Java agent

For a part best done in code, implement `CustomAgent` as a Spring bean and add a definition with `type: custom` and
`handler: <bean name>`. LangChain4j wraps it as an agent, so the supervisor briefs it like any specialist.

## Models

`models.yaml` holds named profiles; an agent picks one with `model:`. Values may use `${ENV_VAR:default}`. API keys
come only from the environment variable named in `apiKeyEnv`.

```yaml
profiles:
  fast:
    provider: openai-compatible        # openai | openai-compatible | lmstudio | your own ModelProvider
    baseUrl: "${LMSTUDIO_BASE_URL:http://localhost:1234/v1}"
    modelName: qwen3-8b
    temperature: 0.2
    timeout: 60s
    contextWindow: 32768               # optional: startup checks that every agent fits
```

- **Your own provider.** Implement `ModelProvider` and register it as a bean or through ServiceLoader. Use the JDK
  HTTP client; the enforcer bans OkHttp and Netty transports.
- **Usage logging.** Every model call is logged with its profile, agent and token usage on the logger
  `io.github.achulaprasanna.agentic.usage`.

## Edit agents without a rebuild

Set `agentic.definitions.directory` to a folder with any of `agents/`, `prompts/` and `skills/`. Its files replace
the classpath ones with the same id or name.

With `agentic.reload.enabled=true`, the folder is watched and the whole set is reloaded and validated together:
- turns already running finish on the old set;
- a broken edit keeps the last good set and logs the problem with its file.
