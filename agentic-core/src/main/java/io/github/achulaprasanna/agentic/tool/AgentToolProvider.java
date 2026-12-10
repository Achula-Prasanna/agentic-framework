package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.service.tool.ToolProviderRequest;
import dev.langchain4j.service.tool.ToolProviderResult;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The LangChain4j {@link ToolProvider} of one specialist. LangChain4j asks it for tools at the start of every agent
 * call (it is not {@linkplain #isDynamic() dynamic}, so it is not asked again inside the tool loop). Each time, it
 * resolves the agent's {@link ToolSelection} against the {@link ToolCatalog} and wraps every tool in a
 * {@link GuardedToolExecutor} that shares one call counter: the agent's tool-call budget is per agent call.
 */
public class AgentToolProvider implements ToolProvider {

    private final String agentId;
    private final ToolCatalog catalog;
    private final ToolSelection selection;
    private final ToolSettings settings;
    private final int maxToolCalls;
    private final TokenCountEstimator estimator;

    public AgentToolProvider(
            String agentId,
            ToolCatalog catalog,
            ToolSelection selection,
            ToolSettings settings,
            int maxToolCalls,
            TokenCountEstimator estimator) {
        this.agentId = agentId;
        this.catalog = catalog;
        this.selection = selection;
        this.settings = settings;
        this.maxToolCalls = maxToolCalls;
        this.estimator = estimator;
    }

    @Override
    public ToolProviderResult provideTools(ToolProviderRequest request) {
        AtomicInteger calls = new AtomicInteger();
        ToolProviderResult.Builder result = ToolProviderResult.builder();
        for (CatalogTool tool : catalog.select(selection)) {
            Integer own = tool.metadata().maxResultTokens();
            int cap = own != null ? own : settings.maxResultTokens();
            result.add(tool.specification(), new GuardedToolExecutor(tool, cap, calls, maxToolCalls, estimator));
        }
        return result.build();
    }

    public String agentId() {
        return agentId;
    }

    public ToolSelection selection() {
        return selection;
    }
}
