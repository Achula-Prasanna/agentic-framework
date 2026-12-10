package io.github.achulaprasanna.agentic.definition;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Plain-text include of shared prompt fragments: {@code {{include: name}}} is replaced by the content of fragment
 * {@code name}. Fragments may include other fragments; cycles and unknown names fail fast. No templating engine.
 *
 * <p>Note: this only parses the include <em>directive syntax</em>; it is not intent or routing logic.
 */
public final class PromptIncludes {

    private static final Pattern INCLUDE = Pattern.compile("\\{\\{\\s*include\\s*:\\s*([A-Za-z0-9_./-]+)\\s*}}");
    private static final int MAX_DEPTH = 10;

    private final Function<String, Optional<String>> fragmentLoader;

    /** @param fragmentLoader returns the fragment text for a name, or empty if there is none */
    public PromptIncludes(Function<String, Optional<String>> fragmentLoader) {
        this.fragmentLoader = fragmentLoader;
    }

    public String resolve(String text, String origin) {
        return resolve(text, origin, new ArrayDeque<>());
    }

    private String resolve(String text, String origin, Deque<String> stack) {
        Matcher m = INCLUDE.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String name = m.group(1);
            if (stack.contains(name)) {
                throw new DefinitionException(
                        origin + ": include cycle " + String.join(" -> ", stack) + " -> " + name);
            }
            if (stack.size() >= MAX_DEPTH) {
                throw new DefinitionException(origin + ": includes nested deeper than " + MAX_DEPTH);
            }
            String fragment = fragmentLoader
                    .apply(name)
                    .orElseThrow(() -> new DefinitionException(
                            origin + ": unknown prompt fragment '" + name + "' in {{include: " + name + "}}"));
            stack.push(name);
            String expanded = resolve(fragment.strip(), origin, stack);
            stack.pop();
            m.appendReplacement(out, Matcher.quoteReplacement(expanded));
        }
        m.appendTail(out);
        return out.toString();
    }
}
