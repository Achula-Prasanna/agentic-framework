package io.github.achulaprasanna.agentic.definition;

import io.github.achulaprasanna.agentic.tool.ToolCriterion;
import io.github.achulaprasanna.agentic.tool.ToolSelection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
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

    static final Set<String> FRONT_MATTER_KEYS =
            Set.of("id", "type", "description", "model", "outputKey", "handler", "tools", "limits", "skills",
                    "version");
    static final Set<String> JSON_KEYS = Set.of(
            "$schema", "id", "type", "description", "model", "outputKey", "handler", "systemPrompt", "tools",
            "limits", "skills", "version");
    /** Prompt fragment appended to the prompt of an agent with skills, before LangChain4j's list of them. */
    static final String SKILLS_PREAMBLE = "skills-preamble";
    /** Prompt fragment appended to every specialist's prompt: how to write the {@code specialist-response-v1}. */
    static final String SPECIALIST_RESPONSE = "specialist-response";
    static final Set<String> TOOLS_KEYS = Set.of("include", "exclude", "search");
    static final Set<String> CRITERION_KEYS = Set.of("domain", "tags", "name");
    static final Set<String> LIMITS_KEYS = Set.of("maxToolCalls");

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
        AgentDefinition d;
        if (lower.endsWith(".md")) {
            d = parseMarkdown(content, origin);
        } else if (lower.endsWith(".json")) {
            d = parseJson(content, origin);
        } else {
            throw new DefinitionException(origin + ": unsupported file type (expected .md or .json)");
        }
        return d.withContentHash(hash(content));
    }

    /** The first 12 hex digits of the SHA-256 of the file's content. */
    static String hash(String content) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest).substring(0, 12);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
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
        List<String> skills = skills(f.get("skills"), origin);
        if (type == AgentType.SPECIALIST) {
            // the envelope's wording is in a prompt file (framework default, host may override)
            prompt = prompt.strip() + "\n\n" + includes.resolve("{{include: " + SPECIALIST_RESPONSE + "}}", origin);
        }
        if (!skills.isEmpty()) {
            // how to use skills is wording, so it lives in a prompt file (framework default, host may override)
            prompt = prompt.strip() + "\n\n" + includes.resolve("{{include: " + SKILLS_PREAMBLE + "}}", origin);
        }
        return new AgentDefinition(
                optionalString(f, "id", origin),
                type,
                optionalString(f, "description", origin),
                optionalString(f, "model", origin),
                optionalString(f, "outputKey", origin),
                optionalString(f, "handler", origin),
                prompt,
                origin,
                toolSelection(f.get("tools"), origin),
                maxToolCalls(f.get("limits"), origin),
                skills,
                version(f.get("version"), origin),
                null);
    }

    private static String version(Object value, String origin) {
        if (value == null) {
            return null;
        }
        if (value instanceof String || value instanceof Number) {
            String v = String.valueOf(value).strip();
            if (!v.isEmpty()) {
                return v;
            }
        }
        throw new DefinitionException(origin + ": 'version' must be a non-blank text or number");
    }

    private static List<String> skills(Object value, String origin) {
        if (value == null) {
            return List.of();
        }
        if (value instanceof String s && !s.isBlank()) {
            return List.of(s.strip());
        }
        if (value instanceof List<?> list && list.stream().allMatch(t -> t instanceof String s && !s.isBlank())) {
            return list.stream().map(t -> ((String) t).strip()).distinct().toList();
        }
        throw new DefinitionException(origin + ": 'skills' must be a skill name or a list of skill names");
    }

    private static ToolSelection toolSelection(Object value, String origin) {
        if (value == null) {
            return null;
        }
        Map<String, Object> tools = section(value, "tools", TOOLS_KEYS, origin);
        Object search = tools.get("search");
        if (search != null && !(search instanceof Boolean)) {
            throw new DefinitionException(origin + ": 'tools.search' must be true or false");
        }
        try {
            return new ToolSelection(
                    criteria(tools.get("include"), "tools.include", origin),
                    criteria(tools.get("exclude"), "tools.exclude", origin),
                    Boolean.TRUE.equals(search));
        } catch (IllegalArgumentException e) {
            throw new DefinitionException(origin + ": " + e.getMessage());
        }
    }

    private static List<ToolCriterion> criteria(Object value, String what, String origin) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            throw new DefinitionException(origin + ": '" + what + "' must be a list of criteria such as"
                    + " '- domain: project'");
        }
        List<ToolCriterion> result = new ArrayList<>();
        for (Object item : list) {
            Map<String, Object> c = section(item, what + " entry", CRITERION_KEYS, origin);
            try {
                result.add(new ToolCriterion(
                        optionalString(c, "domain", origin), tags(c.get("tags"), origin), optionalString(c, "name",
                        origin)));
            } catch (IllegalArgumentException e) {
                throw new DefinitionException(origin + ": '" + what + "': " + e.getMessage());
            }
        }
        return result;
    }

    private static Set<String> tags(Object value, String origin) {
        if (value == null) {
            return Set.of();
        }
        if (value instanceof String s && !s.isBlank()) {
            return Set.of(s);
        }
        if (value instanceof List<?> list && list.stream().allMatch(t -> t instanceof String s && !s.isBlank())) {
            Set<String> tags = new LinkedHashSet<>();
            list.forEach(t -> tags.add((String) t));
            return tags;
        }
        throw new DefinitionException(origin + ": 'tags' must be a tag or a list of tags");
    }

    private static Integer maxToolCalls(Object value, String origin) {
        if (value == null) {
            return null;
        }
        Object n = section(value, "limits", LIMITS_KEYS, origin).get("maxToolCalls");
        if (n == null) {
            return null;
        }
        if (n instanceof Integer i && i >= 1) {
            return i;
        }
        throw new DefinitionException(origin + ": 'limits.maxToolCalls' must be a whole number >= 1");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Object value, String what, Set<String> allowed, String origin) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new DefinitionException(origin + ": '" + what + "' must be an object of key/value pairs");
        }
        Map<String, Object> fields = new LinkedHashMap<>((Map<String, Object>) map);
        Set<String> unknown = new TreeSet<>(fields.keySet());
        unknown.removeAll(allowed);
        if (!unknown.isEmpty()) {
            throw new DefinitionException(origin + ": unknown field(s) " + unknown + " in '" + what + "' (allowed: "
                    + new TreeSet<>(allowed) + ")");
        }
        return fields;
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
