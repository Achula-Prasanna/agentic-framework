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

    public AgentDefinition withContentHash(String hash) {
        return new AgentDefinition(id, type, description, model, outputKey, handler, systemPrompt, origin, domains,
                maxToolCalls, skills, version, hash, toolSearch);
    }

    /** The agent uses tools: it serves at least one domain. */
    public boolean hasTools() {
        return !domains.isEmpty();
    }

    /** A definition built field by field (tests, hosts building definitions in code); unset fields are empty. */
    public static Builder builder(String id, AgentType type, String origin) {
        return new Builder(id, type, origin);
    }

    public static final class Builder {
        private final String id;
        private final AgentType type;
        private final String origin;
        private String description;
        private String model;
        private String outputKey;
        private String handler;
        private String systemPrompt;
        private List<String> domains;
        private Integer maxToolCalls;
        private List<String> skills;
        private String version;
        private boolean toolSearch;

        private Builder(String id, AgentType type, String origin) {
            this.id = id;
            this.type = type;
            this.origin = origin;
        }

        public Builder description(String description) {
            this.description = description;
            return this;
        }

        public Builder model(String model) {
            this.model = model;
            return this;
        }

        public Builder outputKey(String outputKey) {
            this.outputKey = outputKey;
            return this;
        }

        public Builder handler(String handler) {
            this.handler = handler;
            return this;
        }

        public Builder systemPrompt(String systemPrompt) {
            this.systemPrompt = systemPrompt;
            return this;
        }

        public Builder domains(List<String> domains) {
            this.domains = domains;
            return this;
        }

        public Builder maxToolCalls(Integer maxToolCalls) {
            this.maxToolCalls = maxToolCalls;
            return this;
        }

        public Builder skills(List<String> skills) {
            this.skills = skills;
            return this;
        }

        public Builder version(String version) {
            this.version = version;
            return this;
        }

        public Builder toolSearch(boolean toolSearch) {
            this.toolSearch = toolSearch;
            return this;
        }

        public AgentDefinition build() {
            return new AgentDefinition(id, type, description, model, outputKey, handler, systemPrompt, origin, domains,
                    maxToolCalls, skills, version, null, toolSearch);
        }
    }

    public boolean isSupervisor() {
        return type == AgentType.SUPERVISOR;
    }
}
