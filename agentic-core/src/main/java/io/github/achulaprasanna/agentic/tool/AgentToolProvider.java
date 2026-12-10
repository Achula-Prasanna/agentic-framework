package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.agentic.scope.AgenticScope;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.invocation.LangChain4jManaged;
import dev.langchain4j.model.TokenCountEstimator;
import io.github.achulaprasanna.agentic.context.RequestContext;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.service.tool.ToolProviderRequest;
import dev.langchain4j.service.tool.ToolProviderResult;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The LangChain4j {@link ToolProvider} of one specialist. LangChain4j asks it for tools at the start of every agent
 * call (it is not {@linkplain #isDynamic() dynamic}, so it is not asked again inside the tool loop). Each time, it
 * resolves the agent's {@link ToolSelection} against the {@link ToolCatalog}, lets the {@link ToolAccessPolicy}
 * beans narrow it for the current caller, and wraps every remaining tool in a {@link GuardedToolExecutor} that shares
 * one call counter: the agent's tool-call budget is per agent call.
 */
public class AgentToolProvider implements ToolProvider {

    private static final Logger LOG = LoggerFactory.getLogger(AgentToolProvider.class);

    private final String agentId;
    private final ToolCatalog catalog;
    private final ToolSelection selection;
    private final ToolSettings settings;
    private final int maxToolCalls;
    private final TokenCountEstimator estimator;
    private final List<ToolAccessPolicy> policies;

    public AgentToolProvider(
            String agentId,
            ToolCatalog catalog,
            ToolSelection selection,
            ToolSettings settings,
            int maxToolCalls,
            TokenCountEstimator estimator) {
        this(agentId, catalog, selection, settings, maxToolCalls, estimator, List.of());
    }

    /** @param policies applied in order on every call; empty = every selected tool */
    public AgentToolProvider(
            String agentId,
            ToolCatalog catalog,
            ToolSelection selection,
            ToolSettings settings,
            int maxToolCalls,
            TokenCountEstimator estimator,
            List<ToolAccessPolicy> policies) {
        this.policies = List.copyOf(policies);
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
        for (CatalogTool tool : permitted(catalog.select(selection), request)) {
            Integer own = tool.metadata().maxResultTokens();
            int cap = own != null ? own : settings.maxResultTokens();
            result.add(tool.specification(), new GuardedToolExecutor(tool, cap, calls, maxToolCalls, estimator));
        }
        return result.build();
    }

    /** The selection narrowed by every policy for this call's caller; fails closed (no tools) on any doubt. */
    List<CatalogTool> permitted(List<CatalogTool> selected, ToolProviderRequest request) {
        if (policies.isEmpty() || selected.isEmpty()) {
            return selected;
        }
        RequestContext caller = caller(request);
        if (caller == null) {
            LOG.warn("Agent '{}': no RequestContext in this call, so no tools are offered (a ToolAccessPolicy is"
                    + " registered and access cannot be checked)", agentId);
            return List.of();
        }
        List<CatalogTool> current = selected;
        for (ToolAccessPolicy policy : policies) {
            List<CatalogTool> returned;
            try {
                returned = policy.permitted(agentId, current, caller);
            } catch (RuntimeException e) {
                LOG.error("Agent '{}': ToolAccessPolicy {} failed, so no tools are offered for this call", agentId,
                        policy.getClass().getName(), e);
                return List.of();
            }
            Set<String> allowed = new HashSet<>();
            for (CatalogTool t : returned == null ? List.<CatalogTool>of() : returned) {
                if (current.contains(t)) {
                    allowed.add(t.name());
                } else {
                    LOG.warn("Agent '{}': ToolAccessPolicy {} returned tool '{}', which it was not given; ignored",
                            agentId, policy.getClass().getName(), t.name());
                }
            }
            current = current.stream().filter(t -> allowed.contains(t.name())).toList();
        }
        return current;
    }

    private static RequestContext caller(ToolProviderRequest request) {
        InvocationContext invocation = request == null ? null : request.invocationContext();
        Object scope = invocation == null || invocation.managedParameters() == null
                ? null
                : invocation.managedParameters().get(AgenticScope.class);
        if (!(scope instanceof AgenticScope)) {
            scope = LangChain4jManaged.current(AgenticScope.class);
        }
        return scope instanceof AgenticScope s ? s.readState(RequestContext.SCOPE_KEY, null) : null;
    }

    public String agentId() {
        return agentId;
    }

    public ToolSelection selection() {
        return selection;
    }
}
