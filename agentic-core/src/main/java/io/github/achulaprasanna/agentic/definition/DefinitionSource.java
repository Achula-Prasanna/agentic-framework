package io.github.achulaprasanna.agentic.definition;

import java.util.List;
import java.util.Optional;

/**
 * Supplies agent definitions. Phase 1 has one implementation ({@link ClasspathDefinitionSource}); filesystem or
 * database sources, and hot reload, can implement this later without touching the agentic system builder.
 */
public interface DefinitionSource {

    /**
     * Loads all definitions this source knows about, with includes resolved. Implementations parse but do not
     * cross-validate; {@link DefinitionValidator} does that over the whole set.
     *
     * @throws DefinitionException if a file cannot be read or parsed (the message names the file)
     */
    List<AgentDefinition> load();

    /**
     * A prompt file by name (e.g. {@code conversation-summary}), for prompts the framework uses outside agent
     * definitions. Empty if this source has none; the framework then uses its default.
     */
    default Optional<String> promptFragment(String name) {
        return Optional.empty();
    }
}
