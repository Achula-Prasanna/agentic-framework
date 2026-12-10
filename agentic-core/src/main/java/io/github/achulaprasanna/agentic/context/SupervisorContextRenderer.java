package io.github.achulaprasanna.agentic.context;

import io.github.achulaprasanna.agentic.definition.DefinitionException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders the supervisor definition's body, a template, into this turn's supervisor context: each
 * {@code {{context: name}}} is replaced by the named {@link ContextContributor}'s block, wrapped as data. The result
 * is passed to LangChain4j as the {@code supervisorContext} variable, whose value LangChain4j inserts without
 * interpreting it.
 */
public class SupervisorContextRenderer {

    static final Pattern DIRECTIVE = Pattern.compile("\\{\\{\\s*context\\s*:\\s*([A-Za-z0-9_-]+)\\s*}}");
    static final String NONE = "(none)";

    private final Map<String, ContextContributor> contributors;

    public SupervisorContextRenderer(List<? extends ContextContributor> contributors) {
        Map<String, ContextContributor> byName = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        for (ContextContributor c : contributors) {
            if (!c.name().matches("[A-Za-z0-9_-]+")) {
                problems.add("context contributor " + c.getClass().getName() + ": invalid name '" + c.name() + "'");
            } else if (byName.putIfAbsent(c.name(), c) != null) {
                problems.add("two context contributors are named '" + c.name() + "': "
                        + byName.get(c.name()).getClass().getName() + " and " + c.getClass().getName());
            }
        }
        if (!problems.isEmpty()) {
            throw new DefinitionException(problems);
        }
        this.contributors = Map.copyOf(byName);
    }

    /**
     * Startup check of a supervisor template: every {@code {{context: name}}} must have a contributor, and no other
     * {@code {{...}}} may remain.
     */
    public List<String> problems(String template, String origin) {
        List<String> problems = new ArrayList<>();
        Matcher m = DIRECTIVE.matcher(template);
        while (m.find()) {
            if (!contributors.containsKey(m.group(1))) {
                problems.add(origin + ": unknown context block '" + m.group(1) + "' in {{context: " + m.group(1)
                        + "}} (known: " + new java.util.TreeSet<>(contributors.keySet()) + ")");
            }
        }
        if (DIRECTIVE.matcher(template).replaceAll("").contains("{{")) {
            problems.add(origin + ": the supervisor prompt contains '{{' other than {{include: name}} and"
                    + " {{context: name}}");
        }
        return problems;
    }

    public String render(String template, ConversationContext context) {
        Matcher m = DIRECTIVE.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String name = m.group(1);
            ContextContributor contributor = contributors.get(name);
            String content = contributor == null ? null : contributor.contribute(context);
            m.appendReplacement(out, Matcher.quoteReplacement(block(name, content)));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** {@code <data name="x">...</data>}; a closing tag inside the content is neutralised. */
    static String block(String name, String content) {
        String body = content == null || content.isBlank() ? NONE : content.strip().replace("</data", "<\\/data");
        return "<data name=\"" + name + "\">\n" + body + "\n</data>";
    }

    public java.util.Set<String> names() {
        return contributors.keySet();
    }
}
