package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.agentic.scope.AgenticScope;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.invocation.LangChain4jManaged;
import io.github.achulaprasanna.agentic.context.RequestContext;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.service.tool.ToolProviderRequest;
import dev.langchain4j.service.tool.ToolProviderResult;

/**
 * The LangChain4j {@link ToolProvider} of one specialist. LangChain4j asks it for tools at the start of every agent
 * call (it is not {@linkplain #isDynamic() dynamic}, so it is not asked again inside the tool loop). Each time, it
 * takes the {@link ToolCatalog}'s tools in the agent's domains, lets the {@link ToolAccessPolicy}
 * beans narrow it for the current caller, and gives each remaining tool its executor, all sharing one call counter
 * (the agent's tool-call budget is per agent call): a {@link GuardedToolExecutor} for tools that only read, a
 * {@link ProposingToolExecutor} for tools that change data, which turns the call into a proposal for the user.
 */
public class AgentToolProvider implements ToolProvider {

    private static final Logger LOG = LoggerFactory.getLogger(AgentToolProvider.class);

    private final String agentId;
    private final ToolRuntime runtime;
    private final Set<String> domains;
    private final int maxToolCalls;
    private final List<ToolAccessPolicy> policies;

    /**
     * @param domains      the agent's domains
     * @param maxToolCalls the agent's tool-call budget per call
     */
    public AgentToolProvider(String agentId, ToolRuntime runtime, Set<String> domains, int maxToolCalls) {
        this.agentId = agentId;
        this.runtime = runtime;
        this.domains = Set.copyOf(domains);
        this.maxToolCalls = maxToolCalls;
        this.policies = List.copyOf(runtime.policies().get());
    }

    @Override
    public ToolProviderResult provideTools(ToolProviderRequest request) {
        // one budget and one page store per agent call, shared by all its tools
        ToolCallBudget budget = new ToolCallBudget(maxToolCalls);
        ResultPages pages = new ResultPages();
        ToolProviderResult.Builder result = ToolProviderResult.builder();
        boolean readsData = false;
        for (CatalogTool tool : permitted(runtime.catalog().select(domains), request)) {
            if (tool.changesData()) {
                // only ever proposed here; it runs after the user confirms
                result.add(tool.specification(), new ProposingToolExecutor(agentId, tool, runtime.proposals(), budget));
            } else {
                result.add(tool.specification(),
                        new GuardedToolExecutor(tool, pageTokens(tool), budget, pages, runtime.estimator()));
                readsData = true;
            }
        }
        if (readsData) {
            result.add(ResultPages.specification(), pages.executor(budget));
        }
        return result.build();
    }

    /**
     * The most tool calls one agent call can make before it must answer: its budget, plus the new changes it may
     * propose if it has tools that change data (those don't use the budget). Sizes LangChain4j's round-trip backstop.
     */
    public int maxToolCallsPerCall() {
        boolean proposes = runtime.catalog().select(domains).stream().anyMatch(CatalogTool::changesData);
        return maxToolCalls + (proposes ? runtime.proposals().maxChanges() : 0);
    }

    /** The tool's own page size from its metadata, or the default ({@code agentic.tools.max-result-tokens}). */
    int pageTokens(CatalogTool tool) {
        Integer own = tool.metadata().maxResultTokens();
        return own != null ? own : runtime.settings().maxResultTokens();
    }

    /** The agent's tools narrowed by every policy for this call's caller; fails closed (no tools) on any doubt. */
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

    public Set<String> domains() {
        return domains;
    }
}
