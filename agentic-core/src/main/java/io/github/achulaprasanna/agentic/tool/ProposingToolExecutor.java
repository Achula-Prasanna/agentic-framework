package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * What a specialist gets for a tool that changes data: calling it never executes the tool, it creates a proposal for
 * the user to confirm ({@link WriteProposals}). Counts against the agent's tool-call budget like any call.
 */
final class ProposingToolExecutor implements ToolExecutor {

    private final String agentId;
    private final CatalogTool tool;
    private final WriteProposals proposals;
    private final AtomicInteger callsSoFar;
    private final int maxToolCalls;

    ProposingToolExecutor(String agentId, CatalogTool tool, WriteProposals proposals, AtomicInteger callsSoFar,
            int maxToolCalls) {
        this.agentId = agentId;
        this.tool = tool;
        this.proposals = proposals;
        this.callsSoFar = callsSoFar;
        this.maxToolCalls = maxToolCalls;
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
                    .resultText(ToolResponses.error("tool_budget_exhausted", tool.name(),
                            "The limit of " + maxToolCalls + " tool calls for this task has been reached.",
                            "Answer now with the information already retrieved, and say what is missing."))
                    .build();
        }
        return ToolExecutionResult.builder()
                .resultText(proposals.propose(agentId, tool, request.arguments(), context))
                .build();
    }
}
