package io.github.achulaprasanna.agentic.definition;

import io.github.achulaprasanna.agentic.tool.ToolMetadata;
import java.util.List;
import java.util.Objects;

/**
 * Immutable, format-independent description of one agent, parsed from one {@code .md} or {@code .json} file.
 *
 * @param id           unique agent id; also the agent name the supervisor LLM sees
 * @param type         supervisor, specialist or custom
 * @param description  routing contract read by the supervisor LLM (required for specialist/custom)
 * @param model        name of the model profile in {@code models.yaml}; {@code null} for custom agents
 * @param outputKey    AgenticScope key the agent writes its result to (optional)
 * @param handler      Spring bean name of the {@code CustomAgent} implementation (custom agents only)
 * @param systemPrompt the prompt, with {@code {{include: ...}}} directives already resolved
 * @param origin       where the definition came from (e.g. {@code classpath:/agents/x.md}), for error messages
 * @param domains      the domains the agent serves ({@code domains:}), lower case: it gets every catalog tool whose
 *                     {@code domainHint} names one of them; empty for no tools
 * @param maxToolCalls the agent's tool-call budget per call ({@code limits.maxToolCalls}), or {@code null} for the
 *                     configured default
 * @param skills       names of the skills the agent may activate ({@code skills:}); empty for none
 * @param version      the author's version label ({@code version:}), or {@code null}
 * @param contentHash  short SHA-256 of the file's content, set by the parser; identifies exactly what was loaded
 * @param toolSearch   expose the agent's tools through LangChain4j tool search instead of all at once
 *                     ({@code toolSearch: true})
 */
public record AgentDefinition(
        String id,
        AgentType type,
        String description,
        String model,
        String outputKey,
        String handler,
        String systemPrompt,
        String origin,
        List<String> domains,
        Integer maxToolCalls,
        List<String> skills,
        String version,
        String contentHash,
        boolean toolSearch) {

    public AgentDefinition {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(origin, "origin");
        description = description == null ? null : description.strip();
        systemPrompt = systemPrompt == null ? "" : systemPrompt.strip();
        skills = skills == null ? List.of() : List.copyOf(skills);
        domains = domains == null ? List.of() : domains.stream().map(ToolMetadata::domain).distinct().toList();
    }

    /** A definition without version information. */
    public AgentDefinition(
            String id,
            AgentType type,
            String description,
            String model,
            String outputKey,
            String handler,
            String systemPrompt,
            String origin,
            List<String> domains,
            Integer maxToolCalls,
            List<String> skills) {
        this(id, type, description, model, outputKey, handler, systemPrompt, origin, domains, maxToolCalls, skills,
                null, null, false);
    }

    public AgentDefinition withContentHash(String hash) {
        return new AgentDefinition(id, type, description, model, outputKey, handler, systemPrompt, origin, domains,
                maxToolCalls, skills, version, hash, toolSearch);
    }

    /** The agent uses tools: it serves at least one domain. */
    public boolean hasTools() {
        return !domains.isEmpty();
    }

    /** A definition without skills. */
    public AgentDefinition(
            String id,
            AgentType type,
            String description,
            String model,
            String outputKey,
            String handler,
            String systemPrompt,
            String origin,
            List<String> domains,
            Integer maxToolCalls) {
        this(id, type, description, model, outputKey, handler, systemPrompt, origin, domains, maxToolCalls, null);
    }

    /** A definition without domains or limits (the Phase 1 fields only). */
    public AgentDefinition(
            String id,
            AgentType type,
            String description,
            String model,
            String outputKey,
            String handler,
            String systemPrompt,
            String origin) {
        this(id, type, description, model, outputKey, handler, systemPrompt, origin, null, null, null);
    }

    public boolean isSupervisor() {
        return type == AgentType.SUPERVISOR;
    }
}
