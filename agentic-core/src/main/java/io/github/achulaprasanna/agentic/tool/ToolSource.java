package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.service.tool.ToolExecutor;
import java.util.Map;

/**
 * Supplies tools to the {@link ToolCatalog}, in LangChain4j's own form: a {@link ToolSpecification} (name,
 * description, parameters and metadata) with its {@link ToolExecutor}. Phase 2 has one implementation,
 * {@link BeanToolSource}. An MCP source can be added later by adapting LangChain4j's {@code McpToolProvider}, whose
 * specifications carry the server's {@code _meta} entries in the same metadata map.
 */
public interface ToolSource {

    /** Short name used in log and error messages (e.g. {@code spring-beans}). */
    String name();

    /** The tools this source currently offers, in a stable order. */
    Map<ToolSpecification, ToolExecutor> tools();
}
