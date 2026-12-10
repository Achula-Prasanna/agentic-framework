package io.github.achulaprasanna.agentic.definition;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Startup checks over the whole set of definitions. Collects every problem, then fails once with all of them,
 * each naming the offending file.
 */
public final class DefinitionValidator {

    /** Agent ids are shown to the supervisor LLM and used as scope keys: keep them simple. */
    private static final Pattern ID = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{0,63}");

    private DefinitionValidator() {}

    /** Validates definitions that use no skills (see the four-argument form). */
    public static void validate(
            List<AgentDefinition> definitions, Set<String> modelProfiles, Set<String> customHandlers) {
        validate(definitions, modelProfiles, customHandlers, Set.of());
    }

    /**
     * @param modelProfiles names of the model profiles that exist
     * @param customHandlers names of the {@code CustomAgent} beans that exist
     * @param skills names of the skills that exist
     */
    public static void validate(
            List<AgentDefinition> definitions,
            Set<String> modelProfiles,
            Set<String> customHandlers,
            Set<String> skills) {
        List<String> problems = new ArrayList<>();
        Map<String, String> seenIds = new HashMap<>();
        List<String> supervisors = new ArrayList<>();

        for (AgentDefinition d : definitions) {
            String o = d.origin();
            if (d.id() == null) {
                problems.add(o + ": missing required field 'id'");
            } else {
                if (!ID.matcher(d.id()).matches()) {
                    problems.add(o + ": id '" + d.id() + "' must match " + ID.pattern());
                }
                String previous = seenIds.putIfAbsent(d.id(), o);
                if (previous != null) {
                    problems.add(o + ": duplicate id '" + d.id() + "' (also defined in " + previous + ")");
                }
            }

            switch (d.type()) {
                case SUPERVISOR -> {
                    supervisors.add(o);
                    requireModel(d, modelProfiles, problems);
                    if (d.systemPrompt().isEmpty()) {
                        problems.add(o + ": supervisor needs a prompt (markdown body / 'systemPrompt'); it is passed"
                                + " to LangChain4j as the supervisor context");
                    }
                    if (d.handler() != null) {
                        problems.add(o + ": 'handler' is only allowed for type: custom");
                    }
                    rejectTools(d, problems);
                }
                case SPECIALIST -> {
                    requireDescription(d, problems);
                    requireModel(d, modelProfiles, problems);
                    for (String skill : d.skills()) {
                        if (!skills.contains(skill)) {
                            problems.add(o + ": unknown skill '" + skill + "' (known: " + new java.util.TreeSet<>(skills)
                                    + ")");
                        }
                    }
                    if (d.systemPrompt().isEmpty()) {
                        problems.add(o + ": specialist needs a system prompt (markdown body / 'systemPrompt')");
                    }
                    if (d.handler() != null) {
                        problems.add(o + ": 'handler' is only allowed for type: custom");
                    }
                    if (!d.hasTools() && (d.toolSearch() || d.maxToolCalls() != null)) {
                        problems.add(o + ": 'toolSearch' and 'limits' need 'domains' (the agent has no tools)");
                    }
                    if (d.systemPrompt().contains("{{")) {
                        problems.add(o + ": system prompt contains '{{' after includes were resolved; LangChain4j"
                                + " would treat it as a template variable (only {{include: name}} is supported)");
                    }
                }
                case CUSTOM -> {
                    requireDescription(d, problems);
                    if (d.handler() == null) {
                        problems.add(o + ": custom agent needs 'handler: <beanName>'");
                    } else if (!customHandlers.contains(d.handler())) {
                        problems.add(o + ": handler bean '" + d.handler() + "' not found (CustomAgent beans: "
                                + customHandlers + ")");
                    }
                    if (d.model() != null && !modelProfiles.contains(d.model())) {
                        problems.add(o + ": unknown model profile '" + d.model() + "' (known: " + modelProfiles + ")");
                    }
                    rejectTools(d, problems);
                }
            }
        }

        if (supervisors.isEmpty()) {
            problems.add("no definition with type: supervisor (exactly one is required)");
        } else if (supervisors.size() > 1) {
            problems.add("exactly one supervisor is allowed, found " + supervisors.size() + ": " + supervisors);
        }
        if (definitions.stream().noneMatch(d -> !d.isSupervisor())) {
            problems.add("the supervisor has no sub-agents (add at least one specialist or custom agent)");
        }

        if (!problems.isEmpty()) {
            throw new DefinitionException(problems);
        }
    }

    /** Only LLM specialists call tools and use skills; the supervisor delegates and a custom agent is Java. */
    private static void rejectTools(AgentDefinition d, List<String> problems) {
        if (d.hasTools() || d.toolSearch() || d.maxToolCalls() != null) {
            problems.add(d.origin() + ": 'domains', 'toolSearch' and 'limits' are only allowed for type: specialist");
        }
        if (!d.skills().isEmpty()) {
            problems.add(d.origin() + ": 'skills' is only allowed for type: specialist");
        }
    }

    private static void requireDescription(AgentDefinition d, List<String> problems) {
        if (d.description() == null) {
            problems.add(d.origin() + ": missing required field 'description' (the supervisor routes on it)");
        }
    }

    private static void requireModel(AgentDefinition d, Set<String> modelProfiles, List<String> problems) {
        if (d.model() == null) {
            problems.add(d.origin() + ": missing required field 'model'");
        } else if (!modelProfiles.contains(d.model())) {
            problems.add(d.origin() + ": unknown model profile '" + d.model() + "' (known: " + modelProfiles + ")");
        }
    }
}
