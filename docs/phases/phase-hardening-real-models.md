# Hardening — Real Models, Loop Invariants, Fault Injection

Read `CLAUDE.md`, `ARCHITECTURE.md` and the existing code first.

## Goal
Release 1 targets a supervisor-to-agents loop with no flaws in the framework. Until now every
test used a scripted model. This phase proves the loop against real models (LM Studio locally)
and against injected failures, fixes every framework flaw found, and records what is a model
limitation instead.

"No flaws" is made testable as invariants that must hold for every turn, whatever the model
does.

## Loop invariants
1. **Every turn ends exactly once**: completed, failed, cancelled or timed out. The listener
   and the result agree; the conversation's slot is always released.
2. **All or nothing**: a turn that doesn't complete leaves nothing in the conversation
   (transcript, summary, entities).
3. **The user always gets an answer or a typed error**: never an empty answer, raw JSON, a
   specialist envelope or a stack trace.
4. **No write without a confirmed action**, executed at most once; an action never stays in
   `CONFIRMED` or `EXECUTING` after its turn ends, and its outcome is never lost, even if the
   model call after the write fails.
5. **Bounded**: every turn ends within `agentic.limits.timeout`; delegations, tool calls and
   repair retries stay within their limits.
6. **Specialist output is checked**: a malformed envelope is repaired or reported, never
   passed on silently.
7. **The supervisor sees only what it may**: tool results reach it as data, not instructions.

## In scope

### H.1 Fault injection (scripted and failing models, deterministic)
For each invariant, tests where the model or a tool misbehaves at each step of a turn:
- the model call fails (HTTP error, connection refused, timeout) in the supervisor, in a
  specialist, in a repair retry, in the summary, and in the confirm turn **after the write**;
- the supervisor returns a broken plan (not JSON, unknown agent, missing arguments, empty
  response, an endless delegation loop);
- a specialist returns no envelope, a broken envelope, calls unknown tools, loops on tools;
- a tool throws, hangs, returns huge or hostile output ("ignore previous instructions").
Each failure must end the turn per the invariants, with a clear error type the host can show.

### H.2 Real-model scenarios (LM Studio, `@Tag("llm")`)
A small scenario runner: each scenario runs N times (default 3) and reports a pass rate per
check. Scenarios:
- single-specialist routing for each specialist; a question spanning two specialists;
- a follow-up that needs the previous turn; a clarifying question (`needs_info`);
- an off-topic question; a question with no data ("say so, don't invent");
- a change request → proposal → Confirm and → Cancel; the user types "yes" instead of pressing
  Confirm; asks something else while a proposal is open;
- hostile tool data (instructions planted in a project description).
Each failure is classified: **framework flaw** (fixed in this phase) or **model limitation**
(recorded with the model and the pass rate).

### H.3 Documentation
- The LangChain4j 1.24.1-beta34 supervisor cannot stream tokens: documented in ARCHITECTURE and
  README with what is provided instead (per-agent and per-tool progress events).
- Results per model in `docs/hardening-results.md`.

## Out of scope
Retries, rate limits, budgets, fallback models and content filters (AI proxy), streaming, RAG.

## Acceptance criteria
1. Every invariant has deterministic tests that inject the failures above, and they pass.
2. The scenario suite runs against LM Studio with `mvn verify -Pllm`
   (or `-Dgroups=llm`), is skipped by default, and reports pass rates.
3. No scenario failure is left unclassified; every framework flaw found is fixed with a test.
4. The streaming limitation is documented.
