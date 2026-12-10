package io.github.achulaprasanna.agentic.tool;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.service.tool.ToolExecutor;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The {@code @Tool} methods of given objects, whether or not they are Spring beans. The framework registers its own
 * tools (conversation recall) this way, so they are in the catalog even when bean scanning is off.
 */
public class ObjectToolSource implements ToolSource {

    private final String name;
    private final Map<ToolSpecification, ToolExecutor> tools;

    public ObjectToolSource(String name, List<?> toolObjects) {
        this.name = name;
        Map<ToolSpecification, ToolExecutor> found = new LinkedHashMap<>();
        toolObjects.forEach(o -> found.putAll(BeanToolSource.toolsOf(o)));
        this.tools = Collections.unmodifiableMap(found);
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Map<ToolSpecification, ToolExecutor> tools() {
        return tools;
    }
}
