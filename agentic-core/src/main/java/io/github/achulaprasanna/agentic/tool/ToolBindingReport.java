package io.github.achulaprasanna.agentic.tool;

import java.util.List;
import java.util.Map;

/**
 * Which catalog tools each agent's selection matched when the agent graph was built. Selections are resolved again
 * on every agent call, so this is a snapshot for logging and health reporting, not the live binding.
 *
 * @param toolsByAgent     agent id → names of the tools its selection matches
 * @param unselectedTools  catalog tools no agent selects (missing or unexpected tags)
 * @param emptySelections  definition files whose selection matches no tool
 */
public record ToolBindingReport(
        Map<String, List<String>> toolsByAgent, List<String> unselectedTools, List<String> emptySelections) {

    public static final ToolBindingReport EMPTY = new ToolBindingReport(Map.of(), List.of(), List.of());

    public ToolBindingReport {
        toolsByAgent = Map.copyOf(toolsByAgent);
        unselectedTools = List.copyOf(unselectedTools);
        emptySelections = List.copyOf(emptySelections);
    }
}
