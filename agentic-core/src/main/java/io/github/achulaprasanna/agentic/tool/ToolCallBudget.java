package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.service.tool.ToolExecutionResult;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The tool-call budget of one agent call ({@code limits.maxToolCalls} or {@code agentic.tools.max-calls}), shared by
 * all its tools, including page reads. A proposal that records a new change doesn't use it (see
 * {@code ProposingToolExecutor}). Past the budget a tool is not run, and the model is told to
 * answer with what it has.
 */
final class ToolCallBudget {

    private final AtomicInteger calls = new AtomicInteger();
    private final int max;

    ToolCallBudget(int max) {
        this.max = max;
    }

    /** Counts one call. Returns the result to send instead of running the tool, or null if the call may run. */
    ToolExecutionResult take(String toolName) {
        if (calls.incrementAndGet() <= max) {
            return null;
        }
        return ToolExecutionResult.builder()
                .isError(true)
                .resultText(ToolResponses.error("tool_budget_exhausted", toolName,
                        "The limit of " + max + " tool calls for this task has been reached, so the tool was not run.",
                        "Answer now with the information already retrieved, and say what is missing."))
                .build();
    }
}
