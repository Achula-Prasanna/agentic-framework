package io.github.achulaprasanna.agentic.definition;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;

/**
 * Loads every {@code *.md} and {@code *.json} file directly under a classpath folder (default
 * {@code classpath:/agentic/agents/}), one file = one agent. Shared fragments for {@code {{include: name}}} are read from
 * {@code classpath:/agentic/prompts/} as {@code name}, {@code name.md} or {@code name.txt}.
 */
public class ClasspathDefinitionSource implements DefinitionSource {


    private final ResourcePatternResolver resolver;
    private final String agentsLocation;
    private final Function<String, Optional<String>> fragments;

    public ClasspathDefinitionSource(String agentsLocation, String promptsLocation) {
        this(new PathMatchingResourcePatternResolver(), agentsLocation, PromptFragments.classpath(promptsLocation));
    }

    /** @param fragments where {@code {{include: name}}} fragments are looked up (shared with other sources) */
    public ClasspathDefinitionSource(
            ResourcePatternResolver resolver, String agentsLocation, Function<String, Optional<String>> fragments) {
        this.resolver = resolver;
        this.agentsLocation = folder(agentsLocation);
        this.fragments = fragments;
    }

    @Override
    public List<AgentDefinition> load() {
        DefinitionParser parser = new DefinitionParser(new PromptIncludes(fragments));
        List<AgentDefinition> result = new ArrayList<>();
        for (Resource resource : agentFiles()) {
            String origin = "classpath:/" + agentsLocation + resource.getFilename();
            result.add(parser.parse(resource.getFilename(), read(resource, origin), origin));
        }
        return List.copyOf(result);
    }

    private List<Resource> agentFiles() {
        try {
            List<Resource> files = new ArrayList<>();
            for (String ext : List.of("md", "json")) {
                for (Resource r : resolver.getResources("classpath*:" + agentsLocation + "*." + ext)) {
                    if (r.isReadable() && r.getFilename() != null) {
                        files.add(r);
                    }
                }
            }
            files.sort(Comparator.comparing(Resource::getFilename));
            return files;
        } catch (IOException e) {
            throw new DefinitionException("cannot list agent definitions in classpath:/" + agentsLocation, e);
        }
    }

    @Override
    public Optional<String> promptFragment(String name) {
        return fragments.apply(name);
    }

    private static String read(Resource resource, String origin) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new DefinitionException(origin + ": cannot read file", new UncheckedIOException(e));
        }
    }

    /** Normalises "classpath:/agents", "/agents/", "agents" to "agents/". */
    static String folder(String location) {
        String l = location.trim();
        if (l.startsWith("classpath*:")) {
            l = l.substring("classpath*:".length());
        } else if (l.startsWith("classpath:")) {
            l = l.substring("classpath:".length());
        }
        while (l.startsWith("/")) {
            l = l.substring(1);
        }
        if (!l.isEmpty() && !l.endsWith("/")) {
            l = l + "/";
        }
        return l;
    }
}
