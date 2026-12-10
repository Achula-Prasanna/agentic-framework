package io.github.achulaprasanna.agentic.tool;

import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The JSON the framework itself sends to the model in place of a tool result: errors and the truncation marker.
 * Every message says what happened and what the model can do next, so it can recover or explain instead of failing.
 */
public final class ToolResponses {

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private ToolResponses() {}

    /** {@code {"error": {"code": ..., "tool": ..., "message": ..., "hint": ...}}} */
    public static String error(String code, String tool, String message, String hint) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("tool", tool);
        error.put("message", message);
        if (hint != null) {
            error.put("hint", hint);
        }
        return toJson(Map.of("error", error));
    }

    /** Sent instead of a result that exceeds the tool's token cap. Never a silently cut result. */
    public static String truncated(String tool, int limitTokens, int resultTokens) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("truncated", true);
        m.put("tool", tool);
        m.put("message", "The result (about " + resultTokens + " tokens) exceeds this tool's limit of "
                + limitTokens + " tokens, so it was not returned.");
        m.put("hint", "Call the tool again with narrower filters or a smaller 'limit', or page through the results.");
        return toJson(m);
    }

    static String toJson(Object value) {
        return JSON.writeValueAsString(value);
    }
}
