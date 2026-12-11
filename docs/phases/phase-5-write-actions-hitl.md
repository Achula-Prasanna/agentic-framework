# Phase 5 — Write Actions with Human Confirmation

Read `CLAUDE.md`, `ARCHITECTURE.md` and the existing code first.

> **Order (2026-12-10).** Built right after Phase 3a, before storage (Phase 4) and the host
> integration (Phase 3b). What that changes here:
> - PendingActions, the audit record and suspended runs sit behind SPIs with **in-memory**
>   implementations; they are lost on restart until Phase 4 persists them ("even across a
>   restart" below is a Phase 4 acceptance criterion).
> - There is no ABC data to write to yet: Step 0 and the real write tools move to the ABC
>   integration. Here the mock gateway gets a few **mock write operations** so propose → confirm
>   → execute, cancel, expiry and stale-version checks can be tested end to end.
> - The SSE event and HTTP endpoints (5.2) arrive with Phase 3b; until then confirmation and
>   cancellation are Java API calls (`AgenticAssistant`), used by tests and the console demo.

> **As built (2026-12-11, in memory).** See ARCHITECTURE §15. LangChain4j's suspension pauses only between
> agents and freezes the conversation, so the pause is at the conversation level: the turn ends with the proposal,
> the decision is a separate `confirmAction`/`cancelAction` call, the chat is never blocked, and typed "yes" never
> confirms. Acceptance criteria 1, 2, 4, 5 (the action ends `STALE`; the user asks again for a fresh proposal), 6 and
> 7 are covered by `AbcActionsTest`, `ActionServiceTest` and `ToolCatalogTest` with mock write tools. Criterion 3
> (restart) and the endpoints/SSE wait for Phases 4 and 3b; Step 0 waits for the ABC integration.

## Goal
Let agents *propose* changes to ABC. They execute only after the user explicitly confirms
in the UI. Runs pause while waiting and resume afterwards, even across a restart.

## Step 0 — Discovery (STOP GATE)
Extend the mapping table in `docs/abc-integration-discovery.md` with candidate WRITE
operations (e.g. add a time sheet line, submit a time sheet, update task % complete,
add a note to a request). For each one: the ABC API/service, the required grant, whether
it is reversible, its validation rules, and how to detect that the entity has changed since
it was proposed (version/last-updated). **Stop for approval** of the initial write set.

## In scope (after approval)

### 5.1 Write tools never execute directly
- Tools without `readOnlyHint: true` (MCP's hint; `destructiveHint` raises the confirmation level) return a **PendingAction** instead of executing: id,
  conversation, user, tool name, validated arguments, a human-readable summary/diff
  ("Add 6h to task 'Design' on Apollo for 2026-12-09"), entity links, an entity version
  snapshot, and an expiry time.
- PendingActions are persisted (Phase 4 storage). The specialist returns
  `status=needs_confirmation` with the proposed action. The supervisor presents it to the user.
- Enforce this structurally: the write path executes only through the confirmation
  service. Add a test proving a WRITE tool cannot execute without a confirmed action.

### 5.2 Pause and resume
- Use LangChain4j agentic's human-in-the-loop support plus the AgenticScope persistence
  from Phase 4, if they fit. Otherwise document the gap and implement the minimal
  equivalent.
- New SSE event `confirmation_required` (action id, summary, entity links, expiry).
- Endpoints: `POST {base}/actions/{actionId}/confirm` and `/cancel`, both streaming the
  resumed turn over SSE.
- On confirm, Java: re-checks the user's permission → re-checks the entity version (if it
  changed, don't execute; the agent re-proposes) → executes as the user once (idempotency
  key; a double confirm never writes twice) → returns the result to the agent, which
  explains it to the user.
- On cancel or expiry, the agent is told, and it acknowledges to the user.
- Write failures go back to the agent with the ABC error. **No automatic retries of writes.**

### 5.3 Audit
- Every proposal, decision (confirm/cancel/expire), execution and result goes into
  `AuditStore` with the arguments and the outcome.

### 5.4 Initial write tools
- Implement only the approved write set (expected: `timesheet.addLine`,
  `timesheet.submit`, `task.updateProgress`, `request.addNote`). Update the agent
  definitions and skills to describe when proposing them is appropriate.

## Out of scope
Bulk writes and multi-action approvals (design for them, but don't build them), and the
guardrail/budget work in Phase 6.

## Acceptance criteria
1. "Log 6 hours on the Apollo design task for yesterday" → a confirmation card → confirm →
   the ABC time sheet shows the line, and the audit log has the full trail.
2. Cancel → nothing is written; the assistant acknowledges.
3. Restarting ABC between proposal and confirmation → confirming still works (or cleanly
   reports expiry).
4. Confirming twice → exactly one write.
5. The entity changed in ABC after the proposal → no write; the assistant re-proposes with
   fresh data.
6. A user without the grant gets "no permission" at proposal time AND at execution time
   (permissions are re-checked).
7. The test proves no code path executes a WRITE tool without a confirmed PendingAction.
