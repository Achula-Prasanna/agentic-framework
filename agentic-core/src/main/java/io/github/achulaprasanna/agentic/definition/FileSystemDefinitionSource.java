package io.github.achulaprasanna.agentic.definition;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Agent definitions ({@code *.md}, {@code *.json}) from a directory on disk, e.g. one a ABC administrator edits. A
 * missing directory means no definitions. Origins are the files' absolute paths, so error messages name them.
 */
public class FileSystemDefinitionSource implements DefinitionSource {

    private final Path agentsDirectory;
    private final Function<String, Optional<String>> fragments;

    /** @param fragments where {@code {{include: name}}} fragments are looked up (shared with other sources) */
    public FileSystemDefinitionSource(Path agentsDirectory, Function<String, Optional<String>> fragments) {
        this.agentsDirectory = agentsDirectory;
        this.fragments = fragments;
    }

    @Override
    public List<AgentDefinition> load() {
        if (!Files.isDirectory(agentsDirectory)) {
            return List.of();
        }
        DefinitionParser parser = new DefinitionParser(new PromptIncludes(fragments));
        List<AgentDefinition> result = new ArrayList<>();
        for (Path file : files()) {
            String origin = file.toAbsolutePath().toString();
            String content;
            try {
                content = Files.readString(file, StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new DefinitionException(origin + ": cannot read file", e);
            }
            result.add(parser.parse(file.getFileName().toString(), content, origin));
        }
        return List.copyOf(result);
    }

    private List<Path> files() {
        try (Stream<Path> entries = Files.list(agentsDirectory)) {
            return entries.filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase();
                        return (n.endsWith(".md") || n.endsWith(".json")) && !n.startsWith(".");
                    })
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new DefinitionException(agentsDirectory + ": cannot list agent definitions", e);
        }
    }

    @Override
    public Optional<String> promptFragment(String name) {
        return fragments.apply(name);
    }

    public Path directory() {
        return agentsDirectory;
    }
}
