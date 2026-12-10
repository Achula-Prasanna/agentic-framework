package io.github.achulaprasanna.agentic.tool;

import io.github.achulaprasanna.agentic.definition.DefinitionException;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.service.tool.ToolExecutor;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * All tools the framework may expose, from every {@link ToolSource}, with their metadata. Agents never name tools:
 * each declares the {@code domains} it serves and gets every tool whose {@code domainHint} shares one of them, so a
 * tool with several domains reaches several agents. Java only narrows the set; the specialist's LLM chooses which
 * tool to call.
 *
 * <p>Rules applied when the catalog is built:
 * <ul>
 *   <li>Tool names must be valid for every LLM API ({@code [a-zA-Z0-9_-]{1,64}}) and unique across sources.</li>
 *   <li>Framework metadata must be well-formed ({@link ToolMetadata}).</li>
 *   <li>Tools without {@code readOnlyHint: true} are left out until Phase 5 (confirmed write actions), with a
 *       warning.</li>
 * </ul>
 * The first two fail startup, naming the tool and its source.
 */
public class ToolCatalog {

    private static final Logger LOG = LoggerFactory.getLogger(ToolCatalog.class);
    /** The tool-name rule of OpenAI-compatible APIs, the strictest of the providers we target. */
    static final Pattern NAME = Pattern.compile("[a-zA-Z0-9_-]{1,64}");

    private final Map<String, CatalogTool> tools;
    private final List<String> notReadOnlyTools;

    public ToolCatalog(List<? extends ToolSource> sources) {
        List<String> problems = new ArrayList<>();
        Map<String, CatalogTool> byName = new LinkedHashMap<>();
        List<String> excluded = new ArrayList<>();
        for (ToolSource source : sources) {
            for (Map.Entry<ToolSpecification, ToolExecutor> e : source.tools().entrySet()) {
                ToolSpecification spec = e.getKey();
                String name = spec.name();
                if (name == null || !NAME.matcher(name).matches()) {
                    problems.add("tool '" + name + "' (" + source.name() + "): name must match " + NAME.pattern()
                            + ", the rule of OpenAI-compatible APIs");
                    continue;
                }
                ToolMetadata metadata = ToolMetadata.from(spec, source.name(), problems);
                CatalogTool tool = new CatalogTool(spec, e.getValue(), source.name(), metadata);
                CatalogTool previous = byName.get(name);
                if (previous != null) {
                    problems.add("tool '" + name + "' is defined twice: by " + previous.source() + " and by "
                            + source.name());
                    continue;
                }
                if (!metadata.readOnly()) {
                    excluded.add(name);
                    continue;
                }
                byName.put(name, tool);
            }
        }
        if (!problems.isEmpty()) {
            throw new DefinitionException(problems);
        }
        if (!excluded.isEmpty()) {
            LOG.warn("Tools {} are not available to agents: they don't declare {}=true, and tools that change data"
                    + " need user confirmation, which arrives in Phase 5. Declare {}=true on tools that only read.",
                    excluded, ToolMetadata.READ_ONLY_HINT, ToolMetadata.READ_ONLY_HINT);
        }
        this.tools = java.util.Collections.unmodifiableMap(byName);
        this.notReadOnlyTools = List.copyOf(excluded);
        LOG.info("Tool catalog: {} tool(s) {}", tools.size(), byName.keySet());
    }

    /** Every tool agents may be given, in catalog order. */
    public Collection<CatalogTool> tools() {
        return tools.values();
    }

    /** The tools in any of these domains (case-insensitive), sorted by name. */
    public List<CatalogTool> select(Collection<String> domains) {
        Set<String> wanted = domains.stream().map(ToolMetadata::domain).collect(java.util.stream.Collectors.toSet());
        return tools.values().stream()
                .filter(t -> t.metadata().domains().stream().anyMatch(wanted::contains))
                .sorted(java.util.Comparator.comparing(CatalogTool::name))
                .toList();
    }

    /** Tools left out because they don't declare {@code readOnlyHint: true}. */
    public List<String> notReadOnlyTools() {
        return notReadOnlyTools;
    }
}
