# Phase 3a — Thread handling

Read `CLAUDE.md`, `ARCHITECTURE.md` and the existing code first. Split out of the original Phase 3 on
2026-12-10 so the in-memory backend is complete before storage and the host integration. Everything
here is host-independent: it lives in `agentic-core` and is used through the Java API. Phase 3b puts
the web layer (HTTP + SSE) on top of it.

## Goal
A turn can take a minute. Running inside a host's servlet container, the framework must never hold a
caller's thread for that long, never let one user or a burst of users exhaust the server, and stop
work that nobody waits for any more.

## In scope

### 3a.1 Bounded execution
- Turns run on a **bounded** pool owned by the framework (replacing today's unbounded cached pool).
  Summaries run on their own small pool and never take a turn's slot.
- Caps, all configurable: concurrent turns per server, concurrent turns per user. Over a cap the
  turn is **rejected at once** with a clear, typed reason (server busy, user busy) — no unbounded
  queue.
- One turn at a time per conversation stays; a second message to a conversation with a turn in
  progress is rejected the same way (conversation busy), not queued behind it.
- Thread-bound host context still flows through the `agenticTaskDecorator` (Phase 2).

### 3a.2 Asynchronous turn API
- `AgenticAssistant` gets an asynchronous entry point that returns at once with a handle: the
  result as a future, the turn's state, and `cancel()`. The caller's thread is free immediately.
- The existing synchronous `chat(...)` stays, built on the asynchronous API.
- Turn events go to an optional listener (started, finished, failed, cancelled), so Phase 3b can
  map them to SSE without changing the core. Progress events (agent and tool started) are part of
  this listener where LangChain4j's `AgentListener` provides them.

### 3a.3 Cancellation and timeouts
- `cancel()` stops the turn: the worker is interrupted, the slot is freed, the conversation is
  unlocked, nothing is written to the transcript, and the recorder state is cleared.
- The turn timeout (`agentic.limits.timeout`) cancels the same way and reports a timeout.
- Verify and document what happens to an in-flight model HTTP request on interrupt with
  LangChain4j's JDK HTTP client (Phase 1 limitation 11).

### 3a.4 Visibility
- Counters for the health endpoint of Phase 3b: running turns (total and per user), rejected turns
  by reason, cancelled and timed-out turns.

## Out of scope
HTTP endpoints, SSE, identity resolution, page context from requests, real tools (all Phase 3b).

## Acceptance criteria
1. With the server cap at N, the N+1st concurrent turn is rejected with "server busy"; with the user
   cap at M, a user's M+1st is rejected with "user busy" while other users still get through.
2. A second message to a conversation with a turn in progress is rejected with "conversation busy".
3. `cancel()` and the timeout free the slot and the conversation within a second, record nothing
   in the transcript, and the next turn of that conversation works.
4. A load test with 20+ concurrent conversations on a slow scripted model shows the framework never
   runs more turns than the cap and the caller's threads return immediately.
5. Summaries keep working under full turn load (they don't compete for turn slots).
