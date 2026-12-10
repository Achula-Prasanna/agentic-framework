package io.github.achulaprasanna.agentic.definition;

import java.util.List;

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
}
