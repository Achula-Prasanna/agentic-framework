package io.github.achulaprasanna.agentic.tool;

import java.util.List;

/**
 * Which catalog tools an agent may use, from its definition's {@code tools:} section. A tool is selected when it
 * matches at least one {@code include} criterion and no {@code exclude} criterion. Selections are resolved on every
 * agent call, so a new tool that matches reaches the agent without editing the definition.
 *
 * <pre>
 * tools:
 *   include:
 *     - domain: project
 *     - tags: [timesheet]
 *   exclude:
 *     - name: "abc_get_project_audit*"
 *   search: false
 * </pre>
 *
 * @param include criteria that select tools (at least one)
 * @param exclude criteria that remove selected tools
 * @param search  {@code true}: expose the tools through LangChain4j tool search instead of all at once
 */
public record ToolSelection(List<ToolCriterion> include, List<ToolCriterion> exclude, boolean search) {

    public ToolSelection {
        include = List.copyOf(include);
        exclude = exclude == null ? List.of() : List.copyOf(exclude);
        if (include.isEmpty()) {
            throw new IllegalArgumentException("'tools.include' needs at least one criterion");
        }
    }

    public boolean matches(CatalogTool tool) {
        return include.stream().anyMatch(c -> c.matches(tool)) && exclude.stream().noneMatch(c -> c.matches(tool));
    }
}
