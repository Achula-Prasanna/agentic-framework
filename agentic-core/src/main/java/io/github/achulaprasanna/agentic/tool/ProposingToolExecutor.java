package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;

/**
 * What a specialist gets for a tool that changes data: calling it never executes the tool, it creates a proposal for
 * the user to confirm ({@link WriteProposals}).
 *
 * <p>A call that records a new change doesn't use the agent's tool-call budget: the number of changes is bounded by
 * the change-set size ({@code agentic.actions.max-changes}), and a request like "create these eight roles" must not
 * fail on a budget sized for lookups. A call that records nothing (refused, or a change already proposed) uses the
 * budget, so a model that keeps repeating itself is stopped.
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
        WriteProposals.Proposal proposal;
        try {
            proposal = proposals.propose(agentId, tool, request.arguments(), context);
        } catch (RuntimeException e) {
            ToolExecutionResult refused = budget.take(tool.name());
            if (refused != null) {
                return refused;
            }
            throw e;
        }
        if (!proposal.recorded()) {
            ToolExecutionResult refused = budget.take(tool.name());
            if (refused != null) {
                return refused;
            }
        }
        return ToolExecutionResult.builder().resultText(proposal.resultText()).build();
    }
}
