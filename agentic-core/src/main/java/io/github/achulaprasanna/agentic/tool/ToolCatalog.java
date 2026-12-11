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
 *   <li>Tools without {@code readOnlyHint: true} change data. Agents can only propose them; their real executors
 *       are kept here and released only to the holder of the {@link WriteCapability}, which executes confirmed
 *       actions.</li>
 * </ul>
 * The first two fail startup, naming the tool and its source.
 */
public class ToolCatalog {

    private static final Logger LOG = LoggerFactory.getLogger(ToolCatalog.class);
    /** The tool-name rule of OpenAI-compatible APIs, the strictest of the providers we target. */
    static final Pattern NAME = Pattern.compile("[a-zA-Z0-9_-]{1,64}");

    private final Map<String, CatalogTool> tools;
    private final List<String> writeTools;
    /** Real executors of tools that change data; only the {@link WriteCapability} holder gets them. */
    private final Map<String, ToolExecutor> writeExecutors = new java.util.HashMap<>();
    private WriteCapability writeCapability;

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
                    // the real executor stays here; the catalog's entry can only refuse to run
                    writeExecutors.put(name, e.getValue());
                    tool = new CatalogTool(spec, refusing(name), source.name(), metadata);
                    excluded.add(name);
                }
                byName.put(name, tool);
            }
        }
        if (!problems.isEmpty()) {
            throw new DefinitionException(problems);
        }
        if (!excluded.isEmpty()) {
            LOG.info("Tools {} change data (no {}=true): agents can only propose them, and they run after the user"
                    + " confirms. Declare {}=true on tools that only read.",
                    excluded, ToolMetadata.READ_ONLY_HINT, ToolMetadata.READ_ONLY_HINT);
        }
        this.tools = java.util.Collections.unmodifiableMap(byName);
        this.writeTools = List.copyOf(excluded);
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

    /** Tools that change data (no {@code readOnlyHint: true}): proposed by agents, executed after confirmation. */
    public List<String> writeTools() {
        return writeTools;
    }

    /**
     * Issues the one {@link WriteCapability} of this catalog. Called once, at startup, by the component that executes
     * confirmed actions.
     *
     * @throws IllegalStateException on a second call
     */
    public synchronized WriteCapability grantWriteCapability() {
        if (writeCapability != null) {
            throw new IllegalStateException("the write capability of this tool catalog was already granted");
        }
        writeCapability = new WriteCapability(this);
        return writeCapability;
    }

    /**
     * The real executor of a tool that changes data, for the holder of the write capability only.
     *
     * @throws IllegalArgumentException if it isn't a write tool of this catalog
     * @throws SecurityException        if the capability wasn't issued by this catalog
     */
    public ToolExecutor writeExecutor(String toolName, WriteCapability capability) {
        if (capability == null || !capability.issuedBy(this) || capability != writeCapability) {
            throw new SecurityException("executing a tool that changes data needs this catalog's write capability");
        }
        ToolExecutor executor = writeExecutors.get(toolName);
        if (executor == null) {
            throw new IllegalArgumentException("'" + toolName + "' is not a tool that changes data");
        }
        return executor;
    }

    private static ToolExecutor refusing(String toolName) {
        return (request, memoryId) -> {
            throw new IllegalStateException("tool '" + toolName + "' changes data and runs only through a confirmed"
                    + " action");
        };
    }
}
