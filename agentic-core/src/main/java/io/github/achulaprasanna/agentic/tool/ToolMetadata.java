package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.agent.tool.ToolSpecification;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What the framework reads from a tool's LangChain4j metadata ({@code @Tool(metadata = "{...}")}, or an MCP tool's
 * annotations and {@code _meta}, which LangChain4j's MCP client copies into the same map). LangChain4j doesn't send
 * this metadata to the LLM.
 *
 * <p>Three keys matter:
 * <ul>
 *   <li>{@value #DOMAIN_HINT}: the domain, or list of domains, the tool belongs to. Every agent whose
 *       {@code domains} share one of them sees the tool. Not an MCP standard annotation, so an MCP server puts it in
 *       the tool's {@code _meta}.</li>
 *   <li>{@value #READ_ONLY_HINT}: MCP's standard hint. Only tools with {@code true} are admitted until write actions
 *       with user confirmation exist; a missing hint counts as {@code false}, as in the MCP specification.</li>
 *   <li>{@value #MAX_RESULT_TOKENS}: a page size for this tool's results, for a tool known to return large results.
 *       Without it, {@code agentic.tools.max-result-tokens} applies. A result larger than the page size is split
 *       into pages ({@link ResultPages}).</li>
 * </ul>
 * MCP's other hints ({@code destructiveHint}, {@code idempotentHint}, {@code openWorldHint}) pass through unused.
 *
 * @param domains  the tool's domains, lower case; empty if it declares none
 * @param readOnly        {@code readOnlyHint} is {@code true}
 * @param maxResultTokens the tool's own page size, or null for the default
 */
public record ToolMetadata(Set<String> domains, boolean readOnly, Integer maxResultTokens) {

    public static final String DOMAIN_HINT = "domainHint";
    public static final String READ_ONLY_HINT = "readOnlyHint";
    public static final String MAX_RESULT_TOKENS = "maxResultTokens";

    public ToolMetadata {
        domains = Set.copyOf(domains);
    }

    /**
     * Reads the keys from a specification. Problems (wrong types) are added to {@code problems}, prefixed with
     * the tool name and source; the returned value then uses safe defaults (no domain, not read-only).
     */
    static ToolMetadata from(ToolSpecification spec, String source, List<String> problems) {
        Map<String, Object> m = spec.metadata() == null ? Map.of() : spec.metadata();
        String where = "tool '" + spec.name() + "' (" + source + "): ";

        Set<String> domains = new LinkedHashSet<>();
        Object d = m.get(DOMAIN_HINT);
        if (d instanceof String s && !s.isBlank()) {
            domains.add(domain(s));
        } else if (d instanceof Collection<?> c && !c.isEmpty()
                && c.stream().allMatch(x -> x instanceof String s && !s.isBlank())) {
            c.forEach(x -> domains.add(domain((String) x)));
        } else if (d != null) {
            problems.add(where + DOMAIN_HINT + " must be a domain or a list of domains");
        }

        boolean readOnly = false;
        Object r = m.get(READ_ONLY_HINT);
        if (r instanceof Boolean b) {
            readOnly = b;
        } else if (r != null) {
            problems.add(where + READ_ONLY_HINT + " must be true or false");
        }
        Integer maxResultTokens = null;
        Object t = m.get(MAX_RESULT_TOKENS);
        if (t instanceof Number n && n.intValue() > 0 && n.doubleValue() == n.intValue()) {
            maxResultTokens = n.intValue();
        } else if (t != null) {
            problems.add(where + MAX_RESULT_TOKENS + " must be a positive whole number");
        }
        return new ToolMetadata(domains, readOnly, maxResultTokens);
    }

    /** Domains compare case-insensitively. */
    public static String domain(String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }
}
