package io.github.achulaprasanna.agentic.definition;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Parses one definition file ({@code .md} with YAML front matter, or {@code .json}) into an {@link AgentDefinition}.
 * Field-level checks (unknown keys, wrong types, bad {@code type}) happen here; cross-file checks are in
 * {@link DefinitionValidator}.
 */
public final class DefinitionParser {

    static final Set<String> FRONT_MATTER_KEYS = Set.of("id", "type", "description", "model", "outputKey", "handler");
    static final Set<String> JSON_KEYS = Set.of(
            "$schema", "id", "type", "description", "model", "outputKey", "handler", "systemPrompt");

    private final ObjectMapper json = JsonMapper.builder().build();
    private final ObjectMapper yaml = YAMLMapper.builder().build();
    private final PromptIncludes includes;

    public DefinitionParser(PromptIncludes includes) {
        this.includes = includes;
    }

    /**
     * @param fileName file name, used to pick the format ({@code .md} / {@code .json})
     * @param origin   full location, used in error messages
     */
    public AgentDefinition parse(String fileName, String content, String origin) {
        String lower = fileName.toLowerCase();
        if (lower.endsWith(".md")) {
            return parseMarkdown(content, origin);
        }
        if (lower.endsWith(".json")) {
            return parseJson(content, origin);
        }
        throw new DefinitionException(origin + ": unsupported file type (expected .md or .json)");
    }

    AgentDefinition parseMarkdown(String content, String origin) {
        String text = content.replace("\r\n", "\n");
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        if (!text.startsWith("---\n")) {
            throw new DefinitionException(origin + ": missing YAML front matter (file must start with '---')");
        }
        int end = text.indexOf("\n---", 3);
        if (end < 0) {
            throw new DefinitionException(origin + ": front matter is not closed with '---'");
        }
        String frontMatter = text.substring(4, end);
        int bodyStart = text.indexOf('\n', end + 1);
        String body = bodyStart < 0 ? "" : text.substring(bodyStart + 1);

        Map<String, Object> fields = readMap(yaml, frontMatter, origin, "front matter");
        checkKeys(fields, FRONT_MATTER_KEYS, origin);
        return toDefinition(fields, body, origin);
    }

    AgentDefinition parseJson(String content, String origin) {
        Map<String, Object> fields = readMap(json, content, origin, "JSON");
        checkKeys(fields, JSON_KEYS, origin);
        return toDefinition(fields, optionalString(fields, "systemPrompt", origin), origin);
    }

    private AgentDefinition toDefinition(Map<String, Object> f, String rawPrompt, String origin) {
        AgentType type;
        try {
            type = AgentType.parse(optionalString(f, "type", origin));
        } catch (IllegalArgumentException e) {
            throw new DefinitionException(origin + ": " + e.getMessage());
        }
        String prompt = rawPrompt == null ? "" : includes.resolve(rawPrompt, origin);
        return new AgentDefinition(
                optionalString(f, "id", origin),
                type,
                optionalString(f, "description", origin),
                optionalString(f, "model", origin),
                optionalString(f, "outputKey", origin),
                optionalString(f, "handler", origin),
                prompt,
                origin);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readMap(ObjectMapper mapper, String text, String origin, String what) {
        if (text.isBlank()) {
            throw new DefinitionException(origin + ": " + what + " is empty");
        }
        try {
            Object value = mapper.readValue(text, Object.class);
            if (!(value instanceof Map<?, ?> map)) {
                throw new DefinitionException(origin + ": " + what + " must be an object of key/value pairs");
            }
            return new LinkedHashMap<>((Map<String, Object>) map);
        } catch (JacksonException e) {
            throw new DefinitionException(origin + ": cannot parse " + what + ": " + e.getOriginalMessage(), e);
        }
    }

    private static void checkKeys(Map<String, Object> fields, Set<String> allowed, String origin) {
        Set<String> unknown = new TreeSet<>(fields.keySet());
        unknown.removeAll(allowed);
        if (!unknown.isEmpty()) {
            throw new DefinitionException(
                    origin + ": unknown field(s) " + unknown + " (allowed: " + new TreeSet<>(allowed) + ")");
        }
    }

    private static String optionalString(Map<String, Object> fields, String key, String origin) {
        Object value = fields.get(key);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String s)) {
            throw new DefinitionException(origin + ": field '" + key + "' must be a string");
        }
        return s.isBlank() ? null : s;
    }
}
