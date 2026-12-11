package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.service.tool.ToolExecutor;
import java.util.Objects;

/**
 * One tool in the {@link ToolCatalog}: LangChain4j's specification and executor, plus the source it came from and
 * the framework metadata read from the specification.
 */
public record CatalogTool(ToolSpecification specification, ToolExecutor executor, String source, ToolMetadata metadata) {

    public CatalogTool {
        Objects.requireNonNull(specification, "specification");
        Objects.requireNonNull(executor, "executor");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(metadata, "metadata");
    }

    public String name() {
        return specification.name();
    }

    /** It changes data (no {@code readOnlyHint: true}): the model may only propose it; it runs after confirmation. */
    public boolean changesData() {
        return !metadata.readOnly();
    }
}
