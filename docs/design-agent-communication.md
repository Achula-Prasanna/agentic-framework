# Design proposal: how the supervisor and specialists communicate

Status: **implemented** (2026-12-11). The tool for reading result pages is named `read_result_page`. Still to do: the real-model runs of the new scenarios (section 8, step 4).

## 1. The problem

The user asked whether data gets lost between the tools, the specialists and the supervisor. It does, and for
more reasons than the "double summary":

| # | Where data is lost today | Cause |
|---|---|---|
| L1 | Specialist | The specialist is told to write "the answer for the user, short and factual", and it includes `house-style` ("Be concise") and the `abc-response-style` skill ("Lead with the direct answer"). It shapes a user answer when its job is to report facts. |
| L2 | Specialist | The task is one free-text sentence. The specialist doesn't know the user's overall goal, so it can't judge what in a large tool result matters. |
| L3 | Supervisor | The supervisor rewrites the findings into the final answer. It was told to "combine" them, but not what it must keep, and it has none of the presentation rules. |
| L4 | Supervisor, inside a turn | Its planning memory holds about 2,000 tokens. One specialist reply can be up to 800, so with two or three specialists the first findings can be pushed out before the final answer is written. |
| L5 | Between specialists | When specialist B needs specialist A's results, the supervisor retells them in B's task, in its own words. |
| L6 | Tool | A tool result over 2,000 tokens is not returned at all, only a "narrow your query" note. A tool with no filters (for example one that returns a whole project) can never deliver its data. |

## 2. What the sources say

- **Anthropic, multi-agent research system:** a subagent needs an *objective, an output format, guidance on tools
  and clear task boundaries*. Vague one-line tasks made subagents duplicate work or miss parts. Subagents return
  findings and the lead agent synthesizes them. To avoid a "game of telephone", agents pass *lightweight references*
  instead of copying content. Effort should scale with the complexity of the request.
  https://www.anthropic.com/engineering/multi-agent-research-system
- **Anthropic, writing tools for agents:** large results need pagination, filtering, range selection or a
  concise/detailed switch. Results should keep the ids that later calls need.
  https://www.anthropic.com/engineering/writing-tools-for-agents
- **LangChain4j 1.24.1-beta34** (checked in the source, `SupervisorPlanner`):
  - Each step, the supervisor model gets the agent list, the request and the last response.
  - Its chat memory keeps every earlier step of the turn, so it sees all specialists' findings.
  - Arguments it passes are written to the `AgenticScope` and read by the specialist.
  - `SUMMARY` returns the supervisor's own `done` text (no extra call); `LAST` returns the last specialist's raw
    reply; `SCORED` adds a model call to pick one of the two.
  - https://docs.langchain4j.dev/tutorials/agents/

Options considered and rejected:
- **`LAST` response strategy.** It returns one specialist's raw JSON reply and drops the others.
- **`SCORED` response strategy.** It costs an extra model call and picks one of two texts; it doesn't stop loss.
- **Goal-oriented or peer-to-peer planners.** They need fixed input and output keys per agent, which is a hard-coded
  flow. That breaks "the LLM decides".
- **Passing findings through scope keys.** It would change the agents' Java signatures. Ids in the brief do the same
  job (see P3).

## 3. Principles

- **P1. One writer.** Only the supervisor writes for the user. Specialists return **findings**: facts for the
  supervisor, never a user answer. Presentation rules move from the specialists to the supervisor.
- **P2. The brief decides what is kept.** The supervisor sends a structured **brief**: the user's goal, this
  specialist's part, what is already known, and what to return. The specialist is the only agent that sees the raw
  tool data, so it makes the keep-or-drop call, guided by the brief and by its skills.
- **P3. Pass references, not retold data.** Between specialists the supervisor passes ids, dates and values. The
  next specialist looks up what it needs with its own tools. ABC ids are the "lightweight references".
- **P4. Completeness is stated, never implied.** Findings give totals, say what was not found, say what was left
  out ("12 more tasks not listed") and what was truncated. Nothing disappears silently.
- **P5. The supervisor checks coverage before answering.** It compares the findings with every part of the request.
  For a gap a specialist could fill, it briefs that specialist again. The iteration limit bounds this.
- **P6. Java guards; it doesn't orchestrate.** Java checks the shape (`status` and findings), grounding, budgets and
  confirmations. Every decision about who does what, in which order, and what is kept is the model's, guided by
  prompt files and skills.

## 4. Scenarios the design must handle

| # | Scenario | Example | How it flows |
|---|---|---|---|
| S1 | Simple lookup | "Health of Apollo?" | one brief, one specialist, short answer |
| S2 | Broad, one area | "Executive briefing for Apollo" | brief names the briefing sections; the specialist uses its skill (which sections, which tools) and extracts from large results per section |
| S3 | Several areas, independent | "How is Apollo, and do I have draft time sheets?" | one brief per specialist; supervisor answers each part |
| S4 | Dependent chain | "Who on my RED projects is overallocated?" | project specialist returns the RED project ids; resource brief gets them under KNOWN |
| S5 | One area, many items | "Health of each of my projects" | one brief returning a list (the specialist pages through it), or one brief per item if the tool needs ids |
| S6 | Large sets, comparison | "Which projects are late?" | findings give a total, the matching items, and "N more" if cut |
| S7 | Follow-up | "Which of its tasks are not started?" | supervisor resolves "its" from conversation data and puts the id in KNOWN |
| S8 | Specialist needs a detail | "I need the week" | supervisor first answers from conversation data or another specialist; asks the user only if only the user can say |
| S9 | Wrong specialist or error | status `cannot_handle` / `error` | re-brief the right specialist, or say that part couldn't be answered |
| S10 | Gap in findings | RETURN item missing | one sharper re-brief, otherwise report the gap |
| S11 | Change request | "Log 6 h on Data migration" | unchanged (proposal, Confirm, outcome) |
| S12 | Very large tool result | a tool returns a whole project | per-tool size limit (section 6); the specialist extracts per brief; truncation is reported |
| S13 | Small talk, out of scope, ambiguous | "Capital of France?" | unchanged, no specialist |
| S14 | Conflicting facts | two specialists disagree | the answer gives both, with their sources; nothing is resolved by guessing |

## 5. The two contracts

### 5.1 Brief (supervisor to specialist)

Still the one `task` argument, so the Java signature is unchanged. The prompt gives it four labelled parts:

```
GOAL: <the user's request in their words, with references resolved>
YOUR PART: <what this specialist must find>
KNOWN: <ids, dates and values already established; "none" if nothing>
RETURN: <the facts the supervisor needs back, as a list>
```

### 5.2 Findings (specialist to supervisor)

This is the JSON reply. Only `status` and `findings` are validated (the user's decision). The other fields are
optional and never cause a rejection.

| Field | Meaning |
|---|---|
| `status` | `complete`, `needs_info`, `needs_confirmation`, `cannot_handle`, `error` |
| `findings` | the facts the brief asked for, grouped by RETURN item, each with name, id and the exact values the tools gave; totals, what wasn't found, and what was left out |
| `entities` | optional; items mentioned, as `{type, id?, name?}` (an id or a name is enough) |
| `evidence` | optional; the tool calls used |
| `assumptions` | optional; what was assumed (for example a date range) |
| `gaps` | optional; RETURN items that couldn't be answered, and why |

`answer` is renamed `findings`. The field name is part of the prompt: a model told "`answer` is not an answer for
the user" gets a mixed message. The rename is mechanical (record, prompt, tests). Replies that still use `answer` can
be accepted as an alias for one release.

## 6. Java changes (small, and all guards)

| # | Change | Why | Size |
|---|---|---|---|
| J1 | Find the JSON object anywhere in a specialist reply, with the LangChain4j helper the supervisor plan already uses | your decision (2) | replaces our code-fence handling |
| J2 | Validate only `status` and `findings` | your decision (3) | removes checks |
| J3 | If no usable JSON after one repair, use the reply text as `findings` (low confidence, marked unstructured) | your decision (4) | a few lines in the existing failure path |
| J4 | Rename `answer` to `findings`, and `missingInfo` to `gaps` (accepting the old names for now) | prompt clarity | mechanical |
| J5 | Defaults: supervisor turn memory 2,000 to 8,000 tokens; envelope cap 800 to 1,500. Startup warning when turn memory can't hold three envelopes | L4; an executive briefing needs room | defaults plus one warning in `BudgetCheck` |
| J6 | Optional per-tool result limit in the tool's metadata (`maxResultTokens`), for tools known to return large results; `BudgetCheck` already verifies it fits the model | L6 | one metadata field |

No new orchestration code. Supervisor flow, ordering, what is kept and how the answer is written all stay in prompt
files and skills.

Tests (your item 6):
- **Deterministic, scripted model.** J1: JSON with text around it. J2: missing optional fields. J3: the plain-text
  fallback. J4: the old field names. J5: the warning. J6: the per-tool limit. Plus a check that writes still happen
  only through Confirm.
- **Real-model scenarios** for S2, S4 and S5, each checking that facts from every specialist reach the final answer.

## 7. Prompt drafts

Prompt-engineering rules used:
- one name per concept (*brief*, *findings*, *answer*);
- say why a rule exists;
- sections in the order the model works;
- positive instructions, with hard rules marked;
- one short worked example where the format matters;
- data blocks fenced as data;
- no duplicated rules between files.

### 7.1 `specialist-response.md` (framework, appended to every specialist)

```markdown
## How you work in this team
You are one specialist in a team. A supervisor talks to the user; you never do. The supervisor sends you a
brief, you look up what it asks for with your tools, and you send back your findings. The supervisor combines
your findings with other specialists' findings and writes the answer the user sees.

The supervisor cannot see your tool results. Any fact you leave out of your findings is lost to the user.

## Reading the brief
A brief has up to four parts:
- GOAL: what the user wants overall. Use it to judge what matters.
- YOUR PART: what you must find. Stay within it; other specialists cover other areas.
- KNOWN: facts already established (ids, dates, values). Use them instead of asking for them.
- RETURN: the facts the supervisor needs back. Cover every item.
If the brief is a single sentence, treat it as both GOAL and YOUR PART.

## Deciding what to keep
Tool results often contain far more than the brief needs. Keep a fact when:
- it answers YOUR PART or a RETURN item, or
- the GOAL would be misleading without it (for example a RED health indicator when you were asked about the
  schedule).
Leave out everything else. If one of your skills describes what a kind of request needs (for example an executive
briefing), follow it.

## Writing your findings
Findings are notes for the supervisor, not a message to the user. Write them as short labelled lines or bullets,
grouped by RETURN item.
- Name every item with its name and id: `Apollo (30123)`.
- Copy values exactly as the tools gave them: `RED`, `DRAFT`, `2026-12-06`, `24.0 h`. Don't round or rephrase them.
- For lists, give the total, then the items the brief needs. If you list only some, say how many you left out and
  why (for example "12 more tasks, all COMPLETED, not listed").
- Say what you looked for and didn't find, and whether any result was truncated or only partly read.
- Leave out greetings, advice and next steps unless the brief asks for them.

## Reply format
Reply with one JSON object and nothing else:
{
  "status": "complete | needs_info | needs_confirmation | cannot_handle | error",
  "findings": "your findings, as described above",
  "entities": [{"type": "project", "id": "30123", "name": "Apollo"}],
  "evidence": ["abc_get_project_health(30123)"],
  "assumptions": ["'last week' read as 2026-11-30 to 2026-12-06"],
  "gaps": ["budget: no tool for project finances"]
}
- `status`:
  - `complete`: you found what the brief asked for, or established that it doesn't exist.
  - `needs_info`: only the user can give a detail you need. Look things up before you ask.
  - `needs_confirmation`: you proposed a change (see below).
  - `cannot_handle`: the brief belongs to another area.
  - `error`: your tools failed.
- `status` and `findings` are required. Use the other fields when they apply.

Example
Brief:
  GOAL: Is Apollo on track for go-live?
  YOUR PART: schedule and health of Apollo
  KNOWN: Apollo is project 30123
  RETURN: overall health; milestones at risk or overdue; manager's comment
Reply:
{"status": "complete",
 "findings": "Overall health: RED (as of 2026-12-09); schedule RED, cost AMBER.\nMilestones: 'Integration testing complete' AT_RISK, due 2026-12-21; 'Go-live' PLANNED, due 2027-02-09.\nManager's comment: 'Integration testing is three weeks behind because of delays in the vendor's API.'",
 "entities": [{"type": "project", "id": "30123", "name": "Apollo"}],
 "evidence": ["abc_get_project_health(30123)", "abc_get_project(30123)"]}

## Changes
Tools that change data never run when you call them. They return `"status": "awaiting_confirmation"`, an action id
and a summary. Reply with status `needs_confirmation`, and put in your findings exactly what you proposed. Nothing
has changed yet, so never write that it is done. Propose one change at a time.
```
(The "Changes" part was later replaced by change sets: all the changes of a turn are proposed together. See
ARCHITECTURE §15.4.)

### 7.2 `use-tools.md` (sample include; small changes only)

- Keep it as it is, but replace "Cite what you found" with "Put name and id of each item in your findings".
- Add: "If a tool returns more than you need, keep reading only what the brief needs; don't call extra tools for
  completeness' sake."

### 7.3 Supervisor (`abc-supervisor.md`): new structure

```markdown
# Role
You are the supervisor of the ABC assistant. You are the only one who talks to the user. Specialists look things up
in ABC for you. They see only the brief you send them: not the user, not the conversation, not each other.

# How a turn works
At each step you choose one action: brief a specialist, or finish with "done" and your answer. You see the
findings of every specialist you briefed in this turn.

## 1. Understand the request
- Resolve "it", "that project", "last week" with the conversation data below.
- Split the request into parts, and decide which specialist can supply the facts for each part.
- Match the effort to the request: a single fact needs one specialist; a briefing or a comparison may need several.

## 2. Brief a specialist
Write the "task" argument as a brief with these four parts:
  GOAL: the user's request in their words, with references resolved
  YOUR PART: what this specialist must find
  KNOWN: ids, dates and values already established; "none" if nothing
  RETURN: the facts you need back, as a list
The specialist knows only what is in the brief, so put everything it needs there.
- Independent parts: brief each specialist in turn.
- A part that depends on another's result: brief the first specialist, then copy the ids and values the next one
  needs from those findings into its KNOWN. Pass ids and values, not retold findings; the specialist looks up the
  details itself.
- Brief the same specialist again only for something new (another item, or a gap).

Example. User: "Who working on my RED projects is overallocated next month?"
  Step 1, project specialist:
    GOAL: who working on my RED projects is overallocated next month
    YOUR PART: find my projects with overall health RED
    KNOWN: none
    RETURN: name and id of each RED project
  Step 2, resource specialist:
    GOAL: who working on my RED projects is overallocated next month
    YOUR PART: overallocation in 2027-01 of people allocated to these projects
    KNOWN: RED projects: Apollo (30123)
    RETURN: each overallocated person (name, id), their capacity and allocated hours, and their hours on Apollo

## 3. Read the findings
- "complete": check them against your RETURN list.
  - Missing item a specialist could find: brief again once, more precisely.
  - Missing item it can't find: report the gap.
- "needs_info": first try to answer it yourself from the conversation data or another specialist, then brief
  again. Ask the user only when only the user can say.
- "cannot_handle": brief the specialist that fits, if one exists.
- "error": that part can't be answered now; don't guess it.
- "needs_confirmation": a change is proposed and nothing has changed (see "Changes" below).
Finish when every part of the request is covered or known to be unanswerable.

## 4. Write the answer
Your "done" response is shown to the user word for word. It is the only answer they get.
- Answer every part of the request, using every finding that bears on it. Keep the names, ids, values, dates and
  totals the specialists gave. Leave out only what doesn't answer the request.
- Use only facts from the findings. Say plainly what couldn't be found, and mark anything that rests on an
  assumption.
- If specialists disagree, give both statements and say where each came from.
- Let the request set the length: a yes/no question gets a sentence; a briefing gets a heading for each part.
{{include: response-style}}

# Other cases
<small talk, unclear request, not supported, changes awaiting confirmation: as today, unchanged>

# Conversation data
<the context blocks, as today>
```

### 7.4 Moving the presentation rules

- `abc-response-style` (today a specialist skill) becomes the `response-style` include of the **supervisor**.
- Specialists stop including `house-style`. Their output follows `specialist-response.md`.

### 7.5 Domain knowledge in skills (example: `executive-briefing`, project specialist)

```markdown
---
name: executive-briefing
description: What an executive briefing on a project contains and where each part comes from. Use when the brief
  asks for an executive briefing, a status report or an overview of a project.
---
# Executive briefing: project part
Return these sections. One or two lines each unless the brief asks for more.
1. Overall health and date of the assessment; every component that is not GREEN, with the manager's comment
   (abc_get_project_health).
2. Milestones: the next two, plus any AT_RISK or overdue (abc_get_project).
3. Progress: percent complete; tasks overdue or at risk, as a count plus the three most important
   (abc_get_project_tasks, paged).
4. Open issues and risks: counts.
Finances and staffing belong to other specialists. Don't report them; list them in `gaps` if the brief asks.
```

The supervisor learns how to split a briefing from the specialists' descriptions. An application that wants a fixed
split can add a supervisor include such as "an executive briefing needs: project, financial and resource findings".
That is still a file, not Java.

## 8. Rollout

1. J1–J4 with their tests, and the prompt changes in 7.1, 7.2 and 7.4. Then `mvn verify`.
2. J5–J9 with tests (limits, per-tool limit, result pages, conversation outline).
3. The supervisor rewrite (7.3) and the `executive-briefing` sample skill (7.5).
4. Real-model scenarios: the existing 13, plus:
   - S2 (briefing), S4 (dependent chain) and S5 (many items), each checking that facts from every specialist
     reach the answer;
   - a tool result far over the limit;
   - the long-conversation scenario (G5). Record the results in `docs/hardening-results.md`.

## 9. Very large tool results

### Today
A result over the tool limit (2,000 tokens by default, `agentic.tools.max-result-tokens`) is **not returned at all**.
The specialist gets only "too large; narrow your filters or page through the results". That works for tools with
filters or pages. For a tool without them, the data can never be read, and the specialist can only report a gap.

(The 1,500 tokens in section 6 is the size of a specialist's *findings*, not of a tool result.)

### The hard limit
No framework can put 50,000 tokens into a model that holds 32,000. Every design has to work within the specialist
model's context window, so the answer is layered:

| Size of the result | What happens |
|---|---|
| Within the tool's limit | Returned as it is. |
| Above the limit | **Result pages.** The framework keeps the full result for this agent call only and returns page 1 (the first N tokens of the text), plus a note: "This result is about 48,000 tokens; you see part 1 of 24. Call `read_result_page` with this result's id and a page number for more, or call the tool again with filters." The specialist reads the pages its brief needs and notes what matters from each. The text is cut by size without being parsed, so tool results stay unchecked. |
| More than one specialist call can read | The specialist reads what fits and states in its findings and `gaps` which pages it didn't read. The supervisor can split the work: one brief per section ("milestones", "tasks"). Every specialist call starts with an empty context, so several calls can read far more than one. |

### Supporting pieces
- **Per-tool limit (J6).** Allows a larger page for a tool known to return big results, up to what the specialist's
  model can hold. `BudgetCheck` already checks this at startup.
- **Tool design guidance for host applications** (documented, not enforced). Large tools should offer filters,
  sections or a summary/detail switch, and pages with totals, as Anthropic recommends. Result pages are the safety
  net for tools that don't.

### Java
- **J7.** Keep oversized results for the current agent call, in memory, for the current user only. Discard them when
  the call ends.
- **J8.** One read-only tool, `read_result_page(resultId, page)`, offered only when a result was split into pages.

Both are generic, never look inside a result, and replace today's "not returned" behaviour.

## 10. Continuity in long conversations

### What the framework already has

| Layer | What it holds | Cost per turn |
|---|---|---|
| Transcript | Every turn: user message, answer, specialists' findings | not in the prompt |
| Recent turns | The last 6 turns, word for word, in the supervisor's context | about 1–2k tokens |
| Running summary | Older turns folded into a summary (400 tokens) with turn numbers, e.g. "Apollo (30123) is RED (turn 3)" | 400 tokens |
| Entity list | Every item mentioned in the conversation, with the turn it was last mentioned in | small |
| Conversation-history agent | Searches the transcript (`conversation_search`) and fetches turns by number (`conversation_get_turns`). The supervisor is told to call it instead of guessing | only when needed |

So when the user refers to turn 2 in turn 40:
1. The supervisor sees the item in the entity list or the summary.
2. If it needs more, it calls the history agent.
3. That agent searches the full transcript and returns the exact turn.

The summary is an index; the transcript holds the facts.

### Gaps

| # | Gap | Fix |
|---|---|---|
| G1 | The transcript is in memory. A restart, or 2 hours idle (`idleTimeout`), drops it, and continuity is lost | **Phase 4** (storage) persists the transcript, summary, entities and actions. Already planned; this makes it a must-have of Phase 4 |
| G2 | Search matches words, not meaning: "the budget problem" won't find "cost AMBER" | **Outline tool**: `conversation_outline` returns one line per turn (turn number and the user's question), about 2k tokens for 100 turns, so the history agent can scan the whole conversation and fetch the right turns. Its prompt also tells it to try several search words. Meaning-based search comes with RAG in the next release |
| G3 | Old findings are only in the summary, as one line | none needed: the history agent fetches the full turn, findings included, by number |
| G4 | The supervisor must notice that the user means something from long ago | prompt (already there) plus the entity list; tested by G5 |
| G5 | Never tested on a long conversation with a real model | new scenario: 25 turns across several projects, then questions about turn 2 ("what did you tell me about the first project's milestones?") and a paraphrase ("the vendor delay") |

### Java
- **J9.** The `conversation_outline` tool: a few lines, next to the existing two history tools.
- Persistence is Phase 4.
