package io.github.achulaprasanna.agentic.definition;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Several sources as one: a later source overrides an earlier one by agent {@code id} (e.g. the file system over the
 * classpath defaults). Duplicate ids inside one source are left for the validator to report.
 */
public class CompositeDefinitionSource implements DefinitionSource {

    private static final Logger LOG = LoggerFactory.getLogger(CompositeDefinitionSource.class);

    private final List<DefinitionSource> sources;

    /** @param sources lowest priority first */
    public CompositeDefinitionSource(List<? extends DefinitionSource> sources) {
        this.sources = List.copyOf(sources);
    }

    @Override
    public List<AgentDefinition> load() {
        Map<String, AgentDefinition> byId = new LinkedHashMap<>();
        List<AgentDefinition> withoutId = new java.util.ArrayList<>();
        for (DefinitionSource source : sources) {
            Map<String, AgentDefinition> fromThisSource = new LinkedHashMap<>();
            for (AgentDefinition d : source.load()) {
                if (d.id() == null || fromThisSource.containsKey(d.id())) {
                    withoutId.add(d); // the validator reports it, naming the file
                    continue;
                }
                fromThisSource.put(d.id(), d);
            }
            fromThisSource.forEach((id, d) -> {
                AgentDefinition previous = byId.put(id, d);
                if (previous != null) {
                    LOG.info("Agent '{}': {} overrides {}", id, d.origin(), previous.origin());
                }
            });
        }
        List<AgentDefinition> all = new java.util.ArrayList<>(byId.values());
        all.addAll(withoutId);
        return List.copyOf(all);
    }

    /** The highest-priority source that has the fragment. */
    @Override
    public Optional<String> promptFragment(String name) {
        for (int i = sources.size() - 1; i >= 0; i--) {
            Optional<String> f = sources.get(i).promptFragment(name);
            if (f.isPresent()) {
                return f;
            }
        }
        return Optional.empty();
    }
}
