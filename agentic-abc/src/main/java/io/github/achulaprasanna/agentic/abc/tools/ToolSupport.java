package io.github.achulaprasanna.agentic.abc.tools;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.context.UserContext;
import io.github.achulaprasanna.agentic.abc.gateway.Page;
import io.github.achulaprasanna.agentic.abc.gateway.PageRequest;
import io.github.achulaprasanna.agentic.tool.ToolFailure;
import dev.langchain4j.agentic.scope.AgenticScope;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the abc_ tools share: the current user, argument conversion (bad values become an {@code invalid_argument}
 * {@link ToolFailure} the model can fix) and the compact JSON result shapes. No business logic.
 */
final class ToolSupport {

    private static final ObjectMapper JSON = JsonMapper.builder()
            .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();

    private ToolSupport() {}

    static UserContext user(AgenticScope scope) {
        return RequestContext.from(scope).user();
    }

    static String json(Object value) {
        return JSON.writeValueAsString(value);
    }

    /**
     * A list result: {@code {"items": [...], "total": N, "returned": n}}, plus, when there is more,
     * {@code "truncated": true, "nextCursor": "...", "hint": "..."}. Never cut silently.
     */
    static String page(Page<?> page, String emptyMessage) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("items", page.items());
        m.put("total", page.total());
        m.put("returned", page.items().size());
        if (page.nextCursor() != null) {
            m.put("truncated", true);
            m.put("nextCursor", page.nextCursor());
            m.put("hint", "More results exist. Call again with the same arguments and cursor=nextCursor, or"
                    + " narrow the filters.");
        }
        if (page.total() == 0) {
            m.put("message", emptyMessage);
        }
        return json(m);
    }

    static PageRequest pageRequest(Integer limit, String cursor) {
        try {
            return PageRequest.of(limit, cursor);
        } catch (IllegalArgumentException e) {
            throw invalid(e.getMessage());
        }
    }

    static LocalDate date(String name, String value, boolean required) {
        if (value == null || value.isBlank()) {
            if (required) {
                throw invalid("'" + name + "' is required, as an ISO date (YYYY-MM-DD)");
            }
            return null;
        }
        try {
            return LocalDate.parse(value.strip());
        } catch (DateTimeParseException e) {
            throw invalid("'" + name + "' must be an ISO date (YYYY-MM-DD), was '" + value + "'");
        }
    }

    static YearMonth month(String name, String value) {
        if (value == null || value.isBlank()) {
            throw invalid("'" + name + "' is required, as a month (YYYY-MM)");
        }
        try {
            return YearMonth.parse(value.strip());
        } catch (DateTimeParseException e) {
            throw invalid("'" + name + "' must be a month (YYYY-MM), was '" + value + "'");
        }
    }

    static String required(String name, String value) {
        if (value == null || value.isBlank()) {
            throw invalid("'" + name + "' is required");
        }
        return value.strip();
    }

    static String optional(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    static ToolFailure invalid(String message) {
        return new ToolFailure("invalid_argument", message);
    }

    static ToolFailure notFound(String message) {
        return new ToolFailure("not_found", message);
    }
}
