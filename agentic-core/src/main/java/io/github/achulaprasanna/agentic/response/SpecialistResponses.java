package io.github.achulaprasanna.agentic.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.langchain4j.internal.JsonParsingUtils;
import dev.langchain4j.model.TokenCountEstimator;
import io.github.achulaprasanna.agentic.response.SpecialistResponse.EntityRef;
import io.github.achulaprasanna.agentic.response.SpecialistResponse.Status;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reading a specialist's reply into a {@link SpecialistResponse}. Lenient by design, because replies pass through
 * models and proxies that add text: the JSON object is found wherever it is in the reply, and only {@code status}
 * and {@code findings} are required. Nothing in the content is judged.
 */
public final class SpecialistResponses {

    private static final ObjectMapper JSON = JsonMapper.builder()
            .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(JsonInclude.Include.NON_EMPTY))
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private SpecialistResponses() {}

    /**
     * The outcome of {@link #read}.
     *
     * @param response what could be read: non-null when {@code status} and {@code findings} are usable, even if the
     *                 reply is over the size limit
     * @param problems what to send back to the model in a repair; empty when the reply is fine
     */
    public record Reading(SpecialistResponse response, List<String> problems) {
        public boolean isValid() {
            return problems.isEmpty();
        }
    }

    /**
     * Reads a reply: finds the JSON object in it (text or a code fence around it is ignored), requires a known
     * {@code status} and non-blank {@code findings}, drops entity entries with neither id nor name, and checks the
     * size against {@code maxTokens}.
     */
    public static Reading read(String text, int maxTokens, TokenCountEstimator estimator) {
        JsonNode node = findJsonObject(text == null ? "" : text);
        if (node == null) {
            return new Reading(null, List.of("the reply must contain one JSON object"));
        }
        SpecialistResponse parsed;
        try {
            parsed = JSON.treeToValue(node, SpecialistResponse.class);
        } catch (RuntimeException e) {
            return new Reading(null, List.of("the JSON object does not have the expected fields"));
        }
        String status = normalizeStatus(parsed.status());
        List<String> problems = new ArrayList<>();
        if (!Status.ALL.contains(status)) {
            problems.add("'status' must be one of " + Status.ALL + ", was " + quote(parsed.status()));
        }
        if (parsed.findings() == null || parsed.findings().isBlank()) {
            problems.add("'findings' is required");
        }
        if (!problems.isEmpty()) {
            return new Reading(null, List.copyOf(problems));
        }
        SpecialistResponse response = new SpecialistResponse(status, parsed.findings().strip(),
                usableEntities(parsed.entities()), parsed.evidence(), parsed.assumptions(), parsed.gaps());
        int tokens = estimator.estimateTokenCountInText(toJson(response));
        if (tokens > maxTokens) {
            return new Reading(response, List.of("the reply is about " + tokens + " tokens; the limit is "
                    + maxTokens + ". Keep every fact the brief asks for, but leave out raw data and repetition"));
        }
        return new Reading(response, List.of());
    }

    /**
     * The reply as plain findings, for a reply that stayed unreadable after its repair: the text reaches the
     * supervisor instead of being lost. It is marked as {@code complete}; the supervisor reads the text itself.
     */
    public static SpecialistResponse fromPlainText(String text) {
        String findings = text == null || text.isBlank() ? "(the specialist gave an empty reply)" : text.strip();
        return SpecialistResponse.of(Status.COMPLETE, findings);
    }

    static String toJson(SpecialistResponse response) {
        return JSON.writeValueAsString(response);
    }

    /** What a valid reply looks like, for the repair prompt. */
    static String example() {
        return JSON.writeValueAsString(Map.of(
                "status", String.join(" | ", Status.ALL),
                "findings", "...",
                "entities", List.of(Map.of("type", "project", "id", "30123", "name", "Apollo")),
                "evidence", List.of("abc_get_project_health(30123)"),
                "assumptions", List.of(),
                "gaps", List.of()));
    }

    /** The last JSON object in the text, or null. Uses LangChain4j's search for a JSON block inside text. */
    private static JsonNode findJsonObject(String text) {
        try {
            return JsonParsingUtils.extractAndParseJson(text, candidate -> {
                JsonNode node = JSON.readTree(candidate);
                if (node == null || !node.isObject()) {
                    throw new IllegalArgumentException("not a JSON object");
                }
                return node;
            }).value();
        } catch (Exception e) {
            return null;
        }
    }

    /** {@code "Needs info"} and {@code "needs-info"} mean {@code needs_info}. */
    private static String normalizeStatus(String status) {
        return status == null ? null : status.strip().toLowerCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
    }

    /** Entity entries are metadata for the entity list: one without id and name says nothing and is dropped. */
    private static List<EntityRef> usableEntities(List<EntityRef> entities) {
        return entities.stream().filter(e -> !blank(e.id()) || !blank(e.name())).toList();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String quote(String s) {
        return s == null ? "missing" : "'" + s + "'";
    }
}
