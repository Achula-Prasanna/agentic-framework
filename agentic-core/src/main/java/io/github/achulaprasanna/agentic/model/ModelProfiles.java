package io.github.achulaprasanna.agentic.model;

import io.github.achulaprasanna.agentic.definition.DefinitionException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import tools.jackson.core.JacksonException;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Reads {@code models.yaml}:
 *
 * <pre>
 * profiles:
 *   default:
 *     provider: openai-compatible
 *     modelName: ${LMSTUDIO_MODEL:qwen2.5-7b-instruct}
 *     baseUrl: ${LMSTUDIO_BASE_URL:http://localhost:1234/v1}
 *     temperature: 0.2
 *     timeout: 60s
 *     apiKeyEnv: LMSTUDIO_API_KEY      # name of an env var, never the key itself
 * </pre>
 *
 * String values may contain {@code ${NAME:default}} placeholders, resolved by the supplied resolver (the Spring
 * {@code Environment} in the framework configuration).
 */
public final class ModelProfiles {

    private static final Set<String> KEYS =
            Set.of("provider", "modelName", "baseUrl", "temperature", "timeout", "apiKeyEnv", "structuredOutput", "contextWindow",
                    "maxOutputTokens");

    private ModelProfiles() {}

    /**
     * @param placeholders resolves {@code ${...}} placeholders in string values
     * @param env          looks up an environment variable by name (for {@code apiKeyEnv})
     */
    @SuppressWarnings("unchecked")
    public static Map<String, ModelProfile> parse(
            String yaml, String origin, UnaryOperator<String> placeholders, UnaryOperator<String> env) {
        Object root;
        try {
            root = YAMLMapper.builder().build().readValue(yaml, Object.class);
        } catch (JacksonException e) {
            throw new DefinitionException(origin + ": cannot parse: " + e.getOriginalMessage(), e);
        }
        if (!(root instanceof Map<?, ?> rootMap) || !(rootMap.get("profiles") instanceof Map<?, ?> profiles)) {
            throw new DefinitionException(origin + ": expected a top-level 'profiles:' map");
        }
        Map<String, ModelProfile> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : profiles.entrySet()) {
            String name = String.valueOf(e.getKey());
            String where = origin + " profile '" + name + "'";
            if (!(e.getValue() instanceof Map<?, ?> raw)) {
                throw new DefinitionException(where + ": must be a map");
            }
            Map<String, Object> p = (Map<String, Object>) raw;
            Set<String> unknown = new TreeSet<>(p.keySet());
            unknown.removeAll(KEYS);
            if (!unknown.isEmpty()) {
                throw new DefinitionException(where + ": unknown field(s) " + unknown + " (allowed: "
                        + new TreeSet<>(KEYS) + "). API keys must come from an env var via 'apiKeyEnv'.");
            }
            String provider = str(p, "provider", placeholders);
            if (provider == null) {
                throw new DefinitionException(where + ": missing 'provider'");
            }
            String apiKeyEnv = str(p, "apiKeyEnv", placeholders);
            String apiKey = apiKeyEnv == null ? null : blankToNull(env.apply(apiKeyEnv));
            result.put(name, new ModelProfile(
                    name,
                    provider,
                    str(p, "modelName", placeholders),
                    str(p, "baseUrl", placeholders),
                    number(p, "temperature", where, placeholders),
                    duration(str(p, "timeout", placeholders), where),
                    apiKeyEnv,
                    apiKey,
                    bool(p, "structuredOutput", where, placeholders),
                    positiveInt(p, "contextWindow", where, placeholders),
                    positiveInt(p, "maxOutputTokens", where, placeholders)));
        }
        if (result.isEmpty()) {
            throw new DefinitionException(origin + ": no profiles defined");
        }
        return Map.copyOf(result);
    }

    private static String str(Map<String, Object> p, String key, UnaryOperator<String> placeholders) {
        Object v = p.get(key);
        return v == null ? null : blankToNull(placeholders.apply(String.valueOf(v)));
    }

    /** A whole number > 0, also as a (placeholder) string; {@code null} when absent. */
    private static Integer positiveInt(Map<String, Object> p, String key, String where, UnaryOperator<String> ph) {
        Object v = p.get(key);
        if (v == null) {
            return null;
        }
        String s = v instanceof Number n ? String.valueOf(n) : ph.apply(String.valueOf(v)).strip();
        try {
            int i = Integer.parseInt(s);
            if (i > 0) {
                return i;
            }
        } catch (NumberFormatException e) {
            // reported below
        }
        throw new DefinitionException(where + ": '" + key + "' must be a whole number > 0, was '" + s + "'");
    }

    /** {@code true}/{@code false}, also as a (placeholder) string, e.g. {@code "${STRUCTURED:false}"}. */
    private static boolean bool(Map<String, Object> p, String key, String where, UnaryOperator<String> ph) {
        Object v = p.get(key);
        if (v == null) {
            return false;
        }
        if (v instanceof Boolean b) {
            return b;
        }
        String s = ph.apply(String.valueOf(v)).strip();
        if (s.equalsIgnoreCase("true") || s.equalsIgnoreCase("false")) {
            return Boolean.parseBoolean(s);
        }
        throw new DefinitionException(where + ": '" + key + "' must be true or false, was '" + s + "'");
    }

    private static Double number(Map<String, Object> p, String key, String where, UnaryOperator<String> ph) {
        Object v = p.get(key);
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return Double.parseDouble(ph.apply(String.valueOf(v)));
        } catch (NumberFormatException e) {
            throw new DefinitionException(where + ": '" + key + "' must be a number");
        }
    }

    /** Accepts ISO-8601 ({@code PT60S}) or simple forms: {@code 500ms}, {@code 60s}, {@code 2m}, {@code 60}. */
    public static Duration duration(String value, String where) {
        if (value == null) {
            return null;
        }
        String v = value.trim().toLowerCase();
        try {
            if (v.startsWith("p")) {
                return Duration.parse(v.toUpperCase());
            }
            if (v.endsWith("ms")) {
                return Duration.ofMillis(Long.parseLong(v.substring(0, v.length() - 2).trim()));
            }
            if (v.endsWith("s")) {
                return Duration.ofSeconds(Long.parseLong(v.substring(0, v.length() - 1).trim()));
            }
            if (v.endsWith("m")) {
                return Duration.ofMinutes(Long.parseLong(v.substring(0, v.length() - 1).trim()));
            }
            return Duration.ofSeconds(Long.parseLong(v));
        } catch (RuntimeException e) {
            throw new DefinitionException(where + ": invalid duration '" + value + "' (use e.g. 60s, 500ms, PT1M)");
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
