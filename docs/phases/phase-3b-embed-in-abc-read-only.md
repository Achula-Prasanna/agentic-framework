# Phase 3b — Embed in ABC (read-only)

Read `CLAUDE.md`, `ARCHITECTURE.md` and the existing code first.

> **Order and scope (2026-12-10).** Built after Phases 3a, 5 and 4. Thread handling (bounded
> execution, caps, cancellation, timeouts) moved to Phase 3a; here the web layer only uses it (a
> client disconnect calls the turn's `cancel()`). Findings from planning:
> - **Generic vs host-specific.** The web API, SSE events, `UserContextResolver` and
>   `EntityLinkResolver` hooks, health endpoint and dev page are generic and belong in this
>   framework. Step 0 discovery, the classpath check against ABC's `WEB-INF/lib`, ABC's Spring
>   import point, ABC's implementations of those hooks, the ABC tool source and `ToolAccessPolicy`,
>   CSRF and config locations belong in the ABC codebase.
> - **SpringDoc 3.1.1 requires Spring Boot 4.1** (`spring-boot-starter`, `-autoconfigure`), which
>   the enforcer bans. The framework annotates its controllers with the Boot-free
>   `swagger-annotations-jakarta` only; the host's OpenAPI setup publishes them, so acceptance 6 is
>   checked in the host.
> - **No token streaming of the final answer**: the 1.24.1-beta34 supervisor has no streaming
>   model and writes its answer inside the planner's JSON `done` step. Stream progress events and
>   send the answer in one piece (3.3).

## Goal
Run the framework **inside ABC** for real logged-in users, with read-only access to real
ABC data for Project and Time. This phase tests the risky parts: classpath conflicts,
async request handling on Tomcat, user identity, and permissions. No writes to ABC.

## Step 0 — Discovery (STOP GATE)
Investigate, then write `docs/abc-integration-discovery.md`, and **stop for approval**:
1. **Spring bootstrapping in ABC:** how ABC's application context(s) and DispatcherServlet(s)
   are created (web.xml / `WebApplicationInitializer` / XML or Java config), and where our
   `@Configuration` can be imported with minimal changes.
2. **Classpath:** compare our dependency tree with ABC's `WEB-INF/lib`. List every
   overlap/conflict and decide `provided` vs bundled for each.
3. **Identity:** how to get the current ABC user from the request/session, how ABC checks
   access grants, licenses and entity-level security, and how CSRF is handled.
4. **Data access options for Project and Time reads:** (a) ABC's internal Java service layer
   in-process, (b) ABC REST APIs (as listed in ABC's Interactive REST API Help), (c) other.
   Give the pros and cons of each, and a recommendation.
5. **Mapping table:** each Phase 2 READ tool → the ABC API or service method → the access
   grant/license it requires → notes and gaps. Do not invent anything; mark unknowns.
6. **Config/secrets:** where ABC keeps server config, and where `models.yaml` and API keys
   should live.

## In scope (after approval)

### 3.1 Packaging & wiring
- Framework JARs deployed to ABC's `WEB-INF/lib`. One `@Import` (or the equivalent
  XML/Java config hook found in discovery) enables it. Feature flag `agentic.enabled`
  (default false).
- Enforcer and dependency checks run against ABC's actual library set.

### 3.2 Async chat API (on top of Phase 3a)
- Spring MVC controllers under a configurable base path (decide it in discovery; follow
  ABC's URL conventions):
  - `POST {base}/conversations/{conversationId}/messages`: body `{message, pageContext?}`,
    response is an SSE stream.
  - `GET {base}/health`: framework status, graph version, model profiles available.
- Use `SseEmitter` (Servlet async) over Phase 3a's asynchronous turn API, so LLM work never runs on
  Tomcat request threads. Phase 3a's caps and timeout apply; their rejections become HTTP errors
  (e.g. 429 for busy). A client disconnect calls the turn's `cancel()`.
- Document with SpringDoc 3.1.1 annotations.

### 3.3 Streaming and progress events
- SSE event types: `progress` (e.g. "Checking project schedule…"), `token`, `final`
  (full answer + entities with deep links + graph version), `error` (user-friendly),
  `done`.
- Progress events come from LangChain4j agent/tool listeners. Map tool names to friendly
  labels via config or a definition file, not code.
- Token streaming: check whether the 1.24.1-beta34 supervisor can stream its final answer
  (`StreamingChatModel` / `TokenStream`). If it can't, stream progress events and send the
  final answer in one piece. Document what you found.

### 3.4 Identity & permissions
- `UserContextResolver` builds `UserContext` from the ABC session (user id, name, locale,
  security groups). Unauthenticated → 401. CSRF follows ABC's mechanism.
- `AbcGateway` real implementation (in-process or REST, as approved), executing **as the
  current user**. ABC's own security decides what they can see. A permission denial becomes
  a structured tool result ("no access"), never an exception that leaks.
- No admin/service account, anywhere.

### 3.5 Page context
- The request carries `pageContext {entityType, entityId}` from the page the user is on.
  It's passed to the supervisor as data ("the user is currently viewing project 30123").
  The LLM decides whether it's relevant.

### 3.6 Real read-only tools
- Project and Time tools switch to the real gateway. Resource stays on the mock unless the
  approved mapping covers it. The gateway in use is selectable per module by config.
- Every result includes a deep link to the matching ABC page (URL pattern from discovery).

### 3.7 Dev test page
- A minimal HTML/JS page (behind flag `agentic.devPage.enabled`) inside ABC to send
  messages and render the SSE events. This is for testing only, not the production UI
  (that's Phase 8).

### 3.8 Models inside ABC
- `models.yaml` and definition directories load from the ABC server config location
  found in discovery. API keys come from env or ABC's secure config. LM Studio is still the
  dev default.

## Out of scope
Persistence (conversations live in memory and are lost on restart), write tools,
guardrails beyond ABC's own permissions, production UI.

## Acceptance criteria
1. ABC starts normally with the feature disabled, and with it enabled. No classpath errors.
2. User A asks about a project they can access and gets real data with deep links.
   User B, without access, gets a clear "you don't have access" answer, and no data leaks.
3. "Show my missing timesheets" returns the real result for the logged-in user.
4. A load test with 20+ concurrent conversations shows Tomcat request threads are not held
   during LLM calls (include thread-dump evidence). Caps and timeouts behave as configured.
5. Closing the browser mid-answer cancels the turn.
6. The OpenAPI docs show the new endpoints.
