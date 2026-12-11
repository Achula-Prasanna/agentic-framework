package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;

/**
 * What a specialist gets for a tool that changes data: calling it never executes the tool, it creates a proposal for
 * the user to confirm ({@link WriteProposals}). Counts against the agent's tool-call budget like any call.
 */
final class ProposingToolExecutor implements ToolExecutor {

    private final String agentId;
    private final CatalogTool tool;
    private final WriteProposals proposals;
    private final ToolCallBudget budget;

    ProposingToolExecutor(String agentId, CatalogTool tool, WriteProposals proposals, ToolCallBudget budget) {
        this.agentId = agentId;
        this.tool = tool;
        this.proposals = proposals;
        this.budget = budget;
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
        return ToolExecutionResult.builder()
                .resultText(proposals.propose(agentId, tool, request.arguments(), context))
                .build();
    }
}
