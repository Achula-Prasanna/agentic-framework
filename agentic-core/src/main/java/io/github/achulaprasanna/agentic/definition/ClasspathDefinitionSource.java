package io.github.achulaprasanna.agentic.definition;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;

/**
 * Loads every {@code *.md} and {@code *.json} file directly under a classpath folder (default
 * {@code classpath:/agents/}), one file = one agent. Shared fragments for {@code {{include: name}}} are read from
 * {@code classpath:/prompts/} as {@code name}, {@code name.md} or {@code name.txt}.
 */
public class ClasspathDefinitionSource implements DefinitionSource {

    private static final String[] FRAGMENT_SUFFIXES = {"", ".md", ".txt"};
    /** Default prompt fragments shipped with the framework; a host fragment of the same name wins. */
    static final String FRAMEWORK_PROMPTS = "META-INF/agentic/prompts/";

    private final ResourcePatternResolver resolver;
    private final String agentsLocation;
    private final String promptsLocation;

    public ClasspathDefinitionSource(String agentsLocation, String promptsLocation) {
        this(new PathMatchingResourcePatternResolver(), agentsLocation, promptsLocation);
    }

    public ClasspathDefinitionSource(ResourcePatternResolver resolver, String agentsLocation, String promptsLocation) {
        this.resolver = resolver;
        this.agentsLocation = folder(agentsLocation);
        this.promptsLocation = folder(promptsLocation);
    }

    @Override
    public List<AgentDefinition> load() {
        DefinitionParser parser = new DefinitionParser(new PromptIncludes(this::loadFragment));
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
        return loadFragment(name);
    }

    /** The host's prompt fragment, else the framework's default of the same name (e.g. {@code skills-preamble}). */
    private Optional<String> loadFragment(String name) {
        for (String folder : List.of(promptsLocation, FRAMEWORK_PROMPTS)) {
            for (String suffix : FRAGMENT_SUFFIXES) {
                Resource r = resolver.getResource("classpath:" + folder + name + suffix);
                if (r.exists() && r.isReadable()) {
                    return Optional.of(read(r, "classpath:/" + folder + name + suffix));
                }
            }
        }
        return Optional.empty();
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
