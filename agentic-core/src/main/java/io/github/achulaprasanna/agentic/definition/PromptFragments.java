package io.github.achulaprasanna.agentic.definition;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;

/**
 * Finds prompt fragments ({@code {{include: name}}} and the framework's own prompts such as
 * {@code conversation-summary}) in an ordered list of folders; the first folder that has the file wins. The framework
 * uses: the override directory's {@code prompts/} (if configured), then the host's classpath prompts, then the
 * framework defaults in {@code META-INF/agentic/prompts/}. Every definition source shares one instance, so an edited
 * fragment on disk also changes classpath definitions that include it.
 */
public final class PromptFragments implements Function<String, Optional<String>> {

    static final String[] SUFFIXES = {"", ".md", ".txt"};
    /** Default prompt fragments shipped with the framework; a host fragment of the same name wins. */
    public static final String FRAMEWORK_PROMPTS = "META-INF/agentic/prompts/";

    private final ResourcePatternResolver resolver;
    private final Path directory;
    private final List<String> classpathFolders;

    /**
     * @param directory        file-system folder searched first, or {@code null}
     * @param classpathFolders classpath folders searched next, in order (e.g. {@code prompts/})
     */
    public PromptFragments(ResourcePatternResolver resolver, Path directory, List<String> classpathFolders) {
        this.resolver = resolver;
        this.directory = directory;
        this.classpathFolders = List.copyOf(classpathFolders);
    }

    /** Host classpath prompts, then the framework defaults. */
    public static PromptFragments classpath(String promptsLocation) {
        return of(null, promptsLocation);
    }

    /** {@code directory} (may be {@code null}), then the host classpath prompts, then the framework defaults. */
    public static PromptFragments of(Path directory, String promptsLocation) {
        List<String> folders = new ArrayList<>();
        folders.add(ClasspathDefinitionSource.folder(promptsLocation));
        folders.add(FRAMEWORK_PROMPTS);
        return new PromptFragments(new PathMatchingResourcePatternResolver(), directory, folders);
    }

    @Override
    public Optional<String> apply(String name) {
        if (name.contains("..") || name.startsWith("/")) {
            return Optional.empty(); // fragment names never leave their folder
        }
        if (directory != null) {
            for (String suffix : SUFFIXES) {
                Path file = directory.resolve(name + suffix);
                if (Files.isRegularFile(file)) {
                    try {
                        return Optional.of(Files.readString(file, StandardCharsets.UTF_8));
                    } catch (IOException e) {
                        throw new DefinitionException(file + ": cannot read file", new UncheckedIOException(e));
                    }
                }
            }
        }
        for (String folder : classpathFolders) {
            for (String suffix : SUFFIXES) {
                Resource r = resolver.getResource("classpath:" + folder + name + suffix);
                if (r.exists() && r.isReadable()) {
                    try {
                        return Optional.of(r.getContentAsString(StandardCharsets.UTF_8));
                    } catch (IOException e) {
                        throw new DefinitionException("classpath:/" + folder + name + suffix + ": cannot read file",
                                new UncheckedIOException(e));
                    }
                }
            }
        }
        return Optional.empty();
    }
}
