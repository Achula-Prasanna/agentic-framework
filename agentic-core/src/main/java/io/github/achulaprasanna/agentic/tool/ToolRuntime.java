package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.model.TokenCountEstimator;
import java.util.List;
import java.util.function.Supplier;

/**
 * Everything a specialist's tools need at run time, in one place: the catalog, the limits, the token counter, the
 * per-caller {@link ToolAccessPolicy} beans and the handling of tools that change data ({@link WriteProposals}).
 *
 * @param policies the access policies, in order; read when an agent graph is built
 */
public record ToolRuntime(
        ToolCatalog catalog,
        ToolSettings settings,
        TokenCountEstimator estimator,
        Supplier<List<ToolAccessPolicy>> policies,
        WriteProposals proposals) {

    /** Read tools only: no access policies, and tools that change data are refused. */
    public static ToolRuntime readOnly(ToolCatalog catalog, ToolSettings settings, TokenCountEstimator estimator) {
        return new ToolRuntime(catalog, settings, estimator, List::of, WriteProposals.NONE);
    }
}
