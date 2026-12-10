package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Wraps a catalog tool's executor for one agent call. It enforces the agent's tool-call budget and the tool's result
 * cap, and in both cases answers the model with an explanation instead of failing the call:
 * <ul>
 *   <li>past the budget, the tool is not run and the model is told to answer with what it has;</li>
 *   <li>a result above the cap is replaced by {@link ToolResponses#truncated} (never cut silently).</li>
 * </ul>
 */
final class GuardedToolExecutor implements ToolExecutor {

    private final CatalogTool tool;
    private final int maxResultTokens;
    private final AtomicInteger callsSoFar;
    private final int maxToolCalls;
    private final TokenCountEstimator estimator;

    GuardedToolExecutor(
            CatalogTool tool,
            int maxResultTokens,
            AtomicInteger callsSoFar,
            int maxToolCalls,
            TokenCountEstimator estimator) {
        this.tool = tool;
        this.maxResultTokens = maxResultTokens;
        this.callsSoFar = callsSoFar;
        this.maxToolCalls = maxToolCalls;
        this.estimator = estimator;
    }

    @Override
    public String execute(ToolExecutionRequest request, Object memoryId) {
        return executeWithContext(request, null).resultText();
    }

    @Override
    public ToolExecutionResult executeWithContext(ToolExecutionRequest request, InvocationContext context) {
        if (callsSoFar.incrementAndGet() > maxToolCalls) {
            return ToolExecutionResult.builder()
                    .isError(true)
                    .resultText(ToolResponses.error(
                            "tool_budget_exhausted",
                            tool.name(),
                            "The limit of " + maxToolCalls + " tool calls for this task has been reached, so the"
                                    + " tool was not run.",
                            "Answer now with the information already retrieved, and say what is missing."))
                    .build();
        }
        ToolExecutionResult result = tool.executor().executeWithContext(request, context);
        String text = result.resultText();
        if (text == null) {
            return result;
        }
        int tokens = estimator.estimateTokenCountInText(text);
        if (tokens <= maxResultTokens) {
            return result;
        }
        return ToolExecutionResult.builder()
                .resultText(ToolResponses.truncated(tool.name(), maxResultTokens, tokens))
                .build();
    }
}
