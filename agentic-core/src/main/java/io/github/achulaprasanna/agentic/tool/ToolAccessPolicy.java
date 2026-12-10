package io.github.achulaprasanna.agentic.tool;

import io.github.achulaprasanna.agentic.context.RequestContext;
import java.util.List;

/**
 * Narrows a specialist's tools to what the current caller may use, on every agent call. Register it as a Spring bean;
 * several beans apply in turn ({@code @Order} decides the order), each seeing what the previous ones left.
 *
 * <p>The host decides what "may use" means (its grants, roles, licences, workflow stage); the framework only applies
 * the result:
 * <ul>
 *   <li>A policy can only remove tools. Tools it returns that it was not given are ignored, with a warning.</li>
 *   <li>It fails closed: if a policy is registered but the call has no {@link RequestContext}, or a policy throws, the
 *       specialist gets no tools for that call.</li>
 *   <li>A removed tool is not shown to the model; a call to it anyway is answered as an unknown tool.</li>
 * </ul>
 * Startup checks (budget fit, binding report) use the full selection, the upper bound of what a caller can get.
 */
@FunctionalInterface
public interface ToolAccessPolicy {

    /**
     * @param agentId  the specialist about to run
     * @param selected the tools its selector chose from the catalog (READ tools only), in catalog order
     * @param caller   who is asking, from which page; never {@code null}
     * @return the tools this caller may use: a subset of {@code selected}
     */
    List<CatalogTool> permitted(String agentId, List<CatalogTool> selected, RequestContext caller);
}
