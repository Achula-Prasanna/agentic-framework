package io.github.achulaprasanna.agentic.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.achulaprasanna.agentic.response.SpecialistResponse.EntityRef;
import io.github.achulaprasanna.agentic.response.SpecialistResponse.Status;
import dev.langchain4j.model.TokenCountEstimator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Parsing and shape validation of {@link SpecialistResponse}. No judgement of content. */
public final class SpecialistResponses {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(SpecialistResponses.class);

    private static final ObjectMapper JSON = JsonMapper.builder()
            .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(JsonInclude.Include.NON_EMPTY))
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();
    static final Set<String> CONFIDENCE = Set.of("high", "medium", "low");

    private SpecialistResponses() {}

    /** The outcome of {@link #validate}: the parsed envelope, or the problems to send back to the model. */
    public record Validation(SpecialistResponse response, List<String> problems) {
        public boolean isValid() {
            return problems.isEmpty();
        }
    }

    /**
     * Parses the model's reply and checks its shape: a JSON object (a Markdown code fence around it is tolerated),
     * a known {@code status}, a non-blank {@code answer}, a known confidence, and a size within {@code maxTokens}.
     * Entity entries without type or id are dropped (logged), not rejected.
     */
    public static Validation validate(String text, int maxTokens, TokenCountEstimator estimator) {
        String json = stripCodeFence(text == null ? "" : text.strip());
        SpecialistResponse response;
        try {
            JsonNode node = JSON.readTree(json);
            if (node == null || !node.isObject()) {
                return invalid("the reply must be one JSON object, with no text before or after it");
            }
            response = JSON.treeToValue(node, SpecialistResponse.class);
        } catch (JacksonException e) {
            return invalid("the reply is not valid JSON for the envelope: " + firstLine(e.getOriginalMessage()));
        }
        List<String> problems = new ArrayList<>();
        if (response.status() == null || !Status.ALL.contains(response.status())) {
            problems.add("'status' must be one of " + Status.ALL + ", was " + quote(response.status()));
        }
        if (response.answer() == null || response.answer().isBlank()) {
            problems.add("'answer' is required");
        }
        // entities are metadata for the entity register: an entry without type or id is dropped, never a reason to
        // reject a correct answer (a rejection costs repair calls and can end the specialist's part as an error)
        List<EntityRef> usable = response.entities().stream()
                .filter(e -> e != null && !blank(e.type()) && !blank(e.id()))
                .toList();
        if (usable.size() < response.entities().size()) {
            LOG.debug("dropped {} entity entries without type or id", response.entities().size() - usable.size());
            response = new SpecialistResponse(response.status(), response.answer(), usable, response.evidence(),
                    response.assumptions(), response.confidence(), response.missingInfo());
        }
        if (response.confidence() != null && !CONFIDENCE.contains(response.confidence())) {
            problems.add("'confidence' must be high, medium or low, was " + quote(response.confidence()));
        }
        if (problems.isEmpty()) {
            int tokens = estimator.estimateTokenCountInText(toJson(response));
            if (tokens > maxTokens) {
                problems.add("the envelope is about " + tokens + " tokens; the limit is " + maxTokens + ". Condense "
                        + "'answer' and 'evidence' (keep the entity ids), and leave raw data out");
            }
        }
        return new Validation(problems.isEmpty() ? response : null, List.copyOf(problems));
    }

    static String toJson(SpecialistResponse response) {
        return JSON.writeValueAsString(response);
    }

    /** The envelope's fields, for the repair prompt: what a valid reply looks like. */
    static String example() {
        return JSON.writeValueAsString(Map.of(
                "status", String.join(" | ", SpecialistResponse.Status.ALL),
                "answer", "...",
                "entities", List.of(Map.of("type", "project", "id", "30123", "name", "Apollo")),
                "evidence", List.of("abc_get_project_health(30123)"),
                "assumptions", List.of(),
                "confidence", "high | medium | low",
                "missingInfo", List.of()));
    }

    private static Validation invalid(String problem) {
        return new Validation(null, List.of(problem));
    }

    private static String stripCodeFence(String text) {
        if (text.startsWith("```")) {
            int firstNewline = text.indexOf('\n');
            int closing = text.lastIndexOf("```");
            if (firstNewline > 0 && closing > firstNewline) {
                return text.substring(firstNewline + 1, closing).strip();
            }
        }
        return text;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String quote(String s) {
        return s == null ? "missing" : "'" + s + "'";
    }

    private static String firstLine(String message) {
        String line = message == null ? "" : message.lines().findFirst().orElse("");
        return line.length() > 200 ? line.substring(0, 200) : line;
    }
}
