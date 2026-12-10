package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.agent.tool.ToolSpecification;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The framework's keys in a tool's LangChain4j metadata ({@code @Tool(metadata = "{...}")}, or an MCP tool's
 * {@code _meta}). LangChain4j does not send this metadata to the LLM unless a chat model is told to, so these keys
 * stay private to the framework.
 *
 * @param domain          {@code abc.domain}: the module the tool belongs to (e.g. {@code project}), or {@code null}
 * @param tags            {@code abc.tags}: finer topics
 * @param sideEffect      {@code abc.sideEffect}: {@code READ} or {@code WRITE}; a tool that doesn't say is WRITE
 * @param maxResultTokens {@code abc.maxResultTokens}: this tool's result cap, or {@code null} for the default
 */
public record ToolMetadata(String domain, Set<String> tags, ToolSideEffect sideEffect, Integer maxResultTokens) {

    public static final String DOMAIN = "abc.domain";
    public static final String TAGS = "abc.tags";
    public static final String SIDE_EFFECT = "abc.sideEffect";
    public static final String MAX_RESULT_TOKENS = "abc.maxResultTokens";

    public ToolMetadata {
        tags = Set.copyOf(tags);
    }

    /**
     * Reads the framework keys from a specification. Problems (wrong types, unknown side effect) are added to
     * {@code problems}, prefixed with the tool name and source; the returned value then uses safe defaults.
     */
    static ToolMetadata from(ToolSpecification spec, String source, List<String> problems) {
        Map<String, Object> m = spec.metadata() == null ? Map.of() : spec.metadata();
        String where = "tool '" + spec.name() + "' (" + source + "): ";

        String domain = null;
        Object d = m.get(DOMAIN);
        if (d instanceof String s && !s.isBlank()) {
            domain = s.strip().toLowerCase(Locale.ROOT);
        } else if (d != null) {
            problems.add(where + DOMAIN + " must be a non-blank string");
        }

        Set<String> tags = new LinkedHashSet<>();
        Object t = m.get(TAGS);
        if (t instanceof Collection<?> c) {
            for (Object tag : c) {
                if (tag instanceof String s && !s.isBlank()) {
                    tags.add(s.strip().toLowerCase(Locale.ROOT));
                } else {
                    problems.add(where + TAGS + " must be a list of non-blank strings");
                }
            }
        } else if (t != null) {
            problems.add(where + TAGS + " must be a list of strings");
        }

        ToolSideEffect sideEffect = ToolSideEffect.WRITE;
        Object se = m.get(SIDE_EFFECT);
        if (se instanceof String s) {
            try {
                sideEffect = ToolSideEffect.valueOf(s.strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                problems.add(where + SIDE_EFFECT + " must be READ or WRITE, was '" + s + "'");
            }
        } else if (se != null) {
            problems.add(where + SIDE_EFFECT + " must be READ or WRITE");
        }

        Integer maxResultTokens = null;
        Object mr = m.get(MAX_RESULT_TOKENS);
        if (mr instanceof Number n && n.intValue() > 0 && n.doubleValue() == n.intValue()) {
            maxResultTokens = n.intValue();
        } else if (mr != null) {
            problems.add(where + MAX_RESULT_TOKENS + " must be a positive integer");
        }
        return new ToolMetadata(domain, tags, sideEffect, maxResultTokens);
    }
}
