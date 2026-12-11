# Phase 8 — Observability, Evals and Production Chat UI

Read `CLAUDE.md`, `ARCHITECTURE.md` and the existing code first.


> **Order (2026-12-11).** After Hardening and Phase 4. The Hardening phase's scenario runner
> (repeated runs, pass rates) is the starting point for the evals here. Tracing is the
> framework's job: the AI proxy sees model calls but not turns, agents or tools.

## Goal
Make the assistant observable, measurable and pleasant to use: tracing, a quality gate
for prompt/definition changes, and a production chat experience inside ABC.

## In scope

### 8.1 Tracing and metrics
- OpenTelemetry: one trace per turn, with spans for supervisor decisions, each delegation,
  each tool call, each model call (via LangChain4j `ChatModelListener` and agentic
  listeners), guardrail actions and confirmations.
- Attributes: user (pseudonymized), conversation, graph/definition versions, model
  profile, tokens, latency, outcome. Never prompt content unless debug capture is
  explicitly enabled.
- Metrics: turns, latency percentiles, tokens/cost per model, tool error rates, guardrail
  blocks, routing distribution per agent.
- Exporter configurable. Make sure it doesn't conflict with anything ABC already uses for
  monitoring (check first).

### 8.2 Admin debug view
- Admin-only page showing a turn's decision tree: supervisor steps → delegations → tool
  calls (arguments/results truncated) → final answer, with timings and tokens.

### 8.3 Eval runner and quality gate
- `evals/*.md|json`: user message, optional page context and test user, expected agents
  (set, order-insensitive), expected tools (optional), answer rubric.
- The runner executes against the mock gateway (deterministic) or a seeded dev ABC.
  It scores routing accuracy, tool selection, and answer quality (LLM-as-judge with a
  rubric, using a separate judge model profile).
- Report (Markdown/HTML) with per-case results and diffs from the last run. A CLI command
  and a Maven profile. Fail the build if a configurable threshold is missed.
- Thumbs-down feedback from users can be exported as candidate eval cases.

### 8.4 Production chat panel in ABC
- Opens from the ABC masthead on every page; sends page context automatically.
- Conversation list (new, rename, delete, search), streaming Markdown answers, progress
  events, entity chips/deep links, confirmation cards (from Phase 5), stop, regenerate,
  edit-and-resend, copy, thumbs up/down with an optional comment, suggested follow-ups.
- Follows ABC's look and feel, keyboard-accessible (WCAG 2.1 AA), localized using ABC's i18n
  approach. Works in the browsers ABC supports.
- Graceful states: assistant disabled, no access, budget exhausted, model unavailable.

### 8.5 Documentation
- Agent author guide (writing definitions, descriptions that route well, skills, evals).
- Admin guide (enablement, permissions, models, data residency, budgets, audit).
- Operations runbook (deploy, config, monitoring, common failures).

## Acceptance criteria
1. Any turn can be traced end to end in the configured backend and in the admin debug view.
2. The eval suite runs from the CLI and Maven, and a deliberately broken agent description
   fails the gate.
3. The chat panel supports the full flow, including a write confirmation, on a dev ABC
   instance, with keyboard-only operation.
4. All docs written and linked from `README.md`.
