package io.github.achulaprasanna.agentic.definition;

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
 */
public record AgentDefinition(
        String id,
        AgentType type,
        String description,
        String model,
        String outputKey,
        String handler,
        String systemPrompt,
        String origin) {

    public AgentDefinition {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(origin, "origin");
        description = description == null ? null : description.strip();
        systemPrompt = systemPrompt == null ? "" : systemPrompt.strip();
    }

    public boolean isSupervisor() {
        return type == AgentType.SUPERVISOR;
    }
}
