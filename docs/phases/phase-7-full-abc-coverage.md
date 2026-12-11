# Phase 7 — Full ABC Coverage (all specialists, Help RAG, MCP)

Read `CLAUDE.md`, `ARCHITECTURE.md` and the existing code first.


> **Scope (2026-12-11).** No Help RAG in release 1 (next release). Phase 7 is the remaining
> specialists and the MCP client.

## Goal
Cover all seven ABC core modules plus product help, and allow external tools via MCP.

## Step 0 — Discovery (STOP GATE)
Extend `docs/abc-integration-discovery.md` with READ (and any proposed WRITE) operations
for **Demand, Portfolio, Program and Financial Management**, in the same mapping-table
format. **Stop for approval.**

## In scope (after approval)

### 7.1 New specialists (definition files + skills + tools)
Each one gets a precise, non-overlapping `description` (the routing contract), a system
prompt, read tools, skills and eval cases:
- **demand-specialist:** requests of all types, workflows, the current workflow step, who
  it's waiting on, why a request is stuck, request search.
- **portfolio-specialist:** portfolios, proposals, assets, strategic alignment,
  portfolio composition and health, comparing proposals on value/cost/risk.
- **program-specialist:** programs and their projects/proposals/assets, rolled-up status,
  issues and risks, progress toward the program's business objective.
- **financial-specialist:** financial summaries, cost plans, forecast vs actual costs and
  benefits, approved budgets, explaining overruns.
Refine the existing **project**, **time** and **resource** specialists so the boundaries
stay clean (e.g. project cost questions go to financial; project staffing goes to resource).
Update the supervisor prompt with cross-module guidance. Keep this in the prompt, not in code.

### 7.2 Help specialist with RAG
- **abc-help-specialist** answers "how do I…" questions from the ABC 26.4 Help Center
  content only, with citations (topic title + URL).
- Offline ingestion job (CLI/admin task): load the downloadable Help Center package (HTML),
  then split, embed and store it, using LangChain4j document loaders, splitters,
  `EmbeddingModel` and `EmbeddingStore`.
- `EmbeddingStore` is selected by config (in-memory/file for the POC; a DB-backed option
  if ABC's database supports vectors; document the options). Embedding model profiles go
  in `models.yaml`.
- Retrieval via LangChain4j `ContentRetriever`/`RetrievalAugmentor`. If nothing relevant
  is retrieved, the agent says it doesn't know. It must not make up product behavior.

### 7.3 MCP client
- Use `langchain4j-mcp` (`McpToolProvider`, clients for the HTTP/SSE and stdio transports
  available in 1.24.1-beta34).
- MCP servers are declared in config files (name, transport, URL, auth reference,
  allowlisted tools). Agents reference MCP tools by `mcp:<server>/<tool>` in `tools:`.
- MCP tools go through the same permission filtering, data-residency rules, guardrails,
  budgets and (for writes) confirmation flow as native tools.
- Connect to our Spring AI MCP server as the first integration test.

### 7.4 Evals
- Add eval cases for each new specialist, plus cross-module cases:
  - "Why is Project Apollo over budget and is anyone on it overallocated?" → project + financial + resource
  - "Which proposals in my portfolio have no staffing yet?" → portfolio + resource
  - "What's blocking request 30412?" → demand
  - "How is the CRM Modernization program doing?" → program (+ project/financial)
  - "How do I set up a new request type?" → help

## Out of scope
Tracing, the eval runner UI/CI gate, and the production chat UI (Phase 8).

## Acceptance criteria
1. Each new specialist answers its module questions from real (permission-filtered) data,
   with deep links.
2. The cross-module cases give one coherent answer drawing on the right specialists.
3. Help answers cite Help Center topics. Questions outside the help content get "I don't know".
4. An MCP tool from our Spring AI MCP server is usable by an agent, and is blocked for users
   or models it isn't allowed for.
5. Adding a new specialist still requires no Java changes beyond tools.
