package io.github.achulaprasanna.agentic.skill;

import io.github.achulaprasanna.agentic.definition.DefinitionException;
import dev.langchain4j.skills.ClassPathSkillLoader;
import dev.langchain4j.skills.FileSystemSkillLoader;
import dev.langchain4j.skills.Skill;
import dev.langchain4j.skills.Skills;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * All skills agents may list in {@code skills:}: one folder per skill holding a {@code SKILL.md} (front matter
 * {@code name} and {@code description}, Markdown instructions) and optional reference files. Loading and the
 * {@code activate_skill} / {@code read_skill_resource} tools are LangChain4j's ({@code langchain4j-skills}); this
 * class adds the location setting, startup checks and the per-agent subset.
 */
public class SkillLibrary {

    private static final Logger LOG = LoggerFactory.getLogger(SkillLibrary.class);
    /** The Agent Skills naming rule: lowercase letters, digits and single hyphens, at most 64 characters. */
    static final Pattern NAME = Pattern.compile("(?=.{1,64}$)[a-z0-9]+(-[a-z0-9]+)*");
    static final int MAX_DESCRIPTION = 1024;

    private final Map<String, Skill> skills;

    /** @param skills already loaded skills, e.g. in tests */
    public SkillLibrary(Collection<? extends Skill> skills, String location) {
        List<String> problems = new ArrayList<>();
        Map<String, Skill> byName = new LinkedHashMap<>();
        for (Skill skill : skills) {
            String where = location + " skill '" + skill.name() + "': ";
            if (skill.name() == null || !NAME.matcher(skill.name()).matches()) {
                problems.add(where + "'name' must be lowercase letters, digits and hyphens (at most 64)");
                continue;
            }
            if (skill.description() == null || skill.description().isBlank()) {
                problems.add(where + "'description' is required: it is how the agent decides to activate the skill");
            } else if (skill.description().length() > MAX_DESCRIPTION) {
                problems.add(where + "'description' must be at most " + MAX_DESCRIPTION + " characters");
            } else if (skill.description().contains("{{")) {
                // descriptions go into the system prompt, which LangChain4j renders as a template
                problems.add(where + "'description' must not contain '{{'");
            }
            if (skill.content() == null || skill.content().isBlank()) {
                problems.add(where + "SKILL.md has no instructions after the front matter");
            }
            if (byName.putIfAbsent(skill.name(), skill) != null) {
                problems.add(where + "defined twice");
            }
        }
        if (!problems.isEmpty()) {
            throw new DefinitionException(problems);
        }
        this.skills = Map.copyOf(byName);
        LOG.info("Skills from {}: {}", location, byName.keySet());
    }

    /**
     * Loads every {@code <name>/SKILL.md} under {@code location}: {@code classpath:/agentic/skills/} (all classpath roots,
     * so skills can come from several jars) or a file-system directory ({@code file:/...} or a plain path). A
     * location that doesn't exist gives an empty library: agents then may not list skills. Each folder is loaded
     * on its own with LangChain4j's loader, so an error names the skill folder.
     */
    public static SkillLibrary load(String location, ClassLoader classLoader) {
        return load(List.of(location), classLoader);
    }

    /**
     * Skills from several locations, lowest priority first: a skill in a later location replaces the one of the
     * same name in an earlier location (e.g. an edited skill on disk over the classpath default).
     */
    public static SkillLibrary load(List<String> locations, ClassLoader classLoader) {
        Map<String, Skill> byName = new LinkedHashMap<>();
        List<Skill> unnamed = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (String location : locations) {
            for (Skill skill : loadFrom(location, classLoader, problems)) {
                if (skill.name() == null) {
                    unnamed.add(skill);
                } else {
                    byName.put(skill.name(), skill);
                }
            }
        }
        if (!problems.isEmpty()) {
            throw new DefinitionException(problems);
        }
        List<Skill> all = new ArrayList<>(byName.values());
        all.addAll(unnamed);
        return new SkillLibrary(all, String.join(", ", locations));
    }

    private static List<Skill> loadFrom(String location, ClassLoader classLoader, List<String> problems) {
        String l = location.strip();
        List<Skill> loaded = new ArrayList<>();
        if (l.startsWith("classpath:") || l.startsWith("classpath*:")) {
            String dir = trimSlashes(l.substring(l.indexOf(':') + 1));
            for (String folder : classpathSkillFolders(dir, classLoader, location)) {
                try {
                    loaded.add(ClassPathSkillLoader.loadSkill(dir + "/" + folder, classLoader));
                } catch (RuntimeException e) {
                    problems.add("classpath:/" + dir + "/" + folder + "/SKILL.md: " + e.getMessage());
                }
            }
        } else {
            Path dir = Path.of(l.startsWith("file:") ? URI.create(l).getPath() : l);
            if (Files.isDirectory(dir)) {
                try (Stream<Path> folders = Files.list(dir)) {
                    for (Path folder : folders.filter(f -> Files.isRegularFile(f.resolve("SKILL.md"))).sorted().toList()) {
                        try {
                            loaded.add(FileSystemSkillLoader.loadSkill(folder));
                        } catch (RuntimeException e) {
                            problems.add(folder.resolve("SKILL.md") + ": " + e.getMessage());
                        }
                    }
                } catch (IOException e) {
                    throw new DefinitionException(location + ": cannot list skills", e);
                }
            }
        }
        return loaded;
    }

    private static List<String> classpathSkillFolders(String dir, ClassLoader classLoader, String location) {
        try {
            Set<String> folders = new TreeSet<>();
            for (Resource r : new PathMatchingResourcePatternResolver(classLoader)
                    .getResources("classpath*:" + dir + "/*/SKILL.md")) {
                String path = r.getURL().toString();
                String parent = path.substring(0, path.length() - "/SKILL.md".length());
                folders.add(parent.substring(parent.lastIndexOf('/') + 1));
            }
            return List.copyOf(folders);
        } catch (IOException e) {
            throw new DefinitionException(location + ": cannot list skills", e);
        }
    }

    public java.util.Optional<Skill> skill(String name) {
        return java.util.Optional.ofNullable(skills.get(name));
    }

    public Set<String> names() {
        return skills.keySet();
    }

    /**
     * LangChain4j's {@link Skills} for one agent: only the listed skills are offered and can be activated.
     *
     * @throws IllegalArgumentException for an unknown name (the validator reports those first, naming the file)
     */
    public Skills forAgent(List<String> names) {
        List<Skill> subset = new ArrayList<>();
        for (String name : names) {
            Skill skill = skills.get(name);
            if (skill == null) {
                throw new IllegalArgumentException("unknown skill '" + name + "'");
            }
            subset.add(skill);
        }
        return Skills.from(subset);
    }

    private static String trimSlashes(String path) {
        String p = path.strip();
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }
}
