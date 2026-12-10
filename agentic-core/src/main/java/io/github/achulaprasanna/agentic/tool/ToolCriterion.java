package io.github.achulaprasanna.agentic.tool;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * One include or exclude rule of a {@link ToolSelection}. Every field that is set must match (AND):
 * {@code domain} equals the tool's {@code abc.domain}; {@code tags} shares at least one tag with the tool's
 * {@code abc.tags}; {@code name} matches the tool name, where {@code *} stands for any characters.
 *
 * @param domain a domain, or {@code null}
 * @param tags   tags, any of which may match; empty if not used
 * @param name   a tool name or {@code *} pattern, or {@code null}
 */
public record ToolCriterion(String domain, Set<String> tags, String name) {

    public ToolCriterion {
        domain = domain == null || domain.isBlank() ? null : domain.strip().toLowerCase(Locale.ROOT);
        tags = tags == null
                ? Set.of()
                : tags.stream().map(t -> t.strip().toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
        name = name == null || name.isBlank() ? null : name.strip();
        if (domain == null && tags.isEmpty() && name == null) {
            throw new IllegalArgumentException("a tool criterion needs at least one of 'domain', 'tags' or 'name'");
        }
    }

    public boolean matches(CatalogTool tool) {
        ToolMetadata m = tool.metadata();
        if (domain != null && !domain.equals(m.domain())) {
            return false;
        }
        if (!tags.isEmpty() && tags.stream().noneMatch(m.tags()::contains)) {
            return false;
        }
        return name == null || namePattern(name).matcher(tool.name()).matches();
    }

    /** {@code abc_get_*} → {@code \Qabc_get_\E.*}: only {@code *} is special. */
    static Pattern namePattern(String glob) {
        StringBuilder regex = new StringBuilder();
        String[] parts = glob.split("\\*", -1);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                regex.append(".*");
            }
            if (!parts[i].isEmpty()) {
                regex.append(Pattern.quote(parts[i]));
            }
        }
        return Pattern.compile(regex.toString());
    }
}
