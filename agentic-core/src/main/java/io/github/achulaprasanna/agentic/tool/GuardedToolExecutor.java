package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;

/**
 * Wraps a read tool's executor for one agent call: counts the call against the agent's {@link ToolCallBudget}, and
 * hands a result larger than the tool's page size to {@link ResultPages}, so the model gets the first page and can
 * read the rest. A result is never cut silently.
 */
final class GuardedToolExecutor implements ToolExecutor {

    private final CatalogTool tool;
    private final int pageTokens;
    private final ToolCallBudget budget;
    private final ResultPages pages;
    private final TokenCountEstimator estimator;

    GuardedToolExecutor(CatalogTool tool, int pageTokens, ToolCallBudget budget, ResultPages pages,
            TokenCountEstimator estimator) {
        this.tool = tool;
        this.pageTokens = pageTokens;
        this.budget = budget;
        this.pages = pages;
        this.estimator = estimator;
    }

    @Override
    public String execute(ToolExecutionRequest request, Object memoryId) {
        return executeWithContext(request, null).resultText();
    }

    @Override
    public ToolExecutionResult executeWithContext(ToolExecutionRequest request, InvocationContext context) {
        ToolExecutionResult refused = budget.take(tool.name());
        if (refused != null) {
            return refused;
        }
        ToolExecutionResult result = tool.executor().executeWithContext(request, context);
        String text = result.resultText();
        if (text == null || result.isError()) {
            return result;
        }
        int tokens = estimator.estimateTokenCountInText(text);
        if (tokens <= pageTokens) {
            return result;
        }
        return ToolExecutionResult.builder()
                .resultText(pages.firstPage(tool.name(), text, tokens, pageTokens))
                .build();
    }
}
