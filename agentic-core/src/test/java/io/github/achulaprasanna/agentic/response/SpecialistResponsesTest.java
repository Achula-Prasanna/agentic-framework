package io.github.achulaprasanna.agentic.response;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.achulaprasanna.agentic.response.SpecialistResponse.EntityRef;
import io.github.achulaprasanna.agentic.response.SpecialistResponses.Validation;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.guardrail.OutputGuardrailResult;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import java.util.List;
import org.junit.jupiter.api.Test;

class SpecialistResponsesTest {

    private static final OpenAiTokenCountEstimator TOKENS = new OpenAiTokenCountEstimator("gpt-4o");

    private static Validation validate(String text) {
        return SpecialistResponses.validate(text, 800, TOKENS);
    }

    @Test
    void acceptsAFullEnvelopeAndIgnoresUnknownFields() {
        Validation v = validate("""
                {"status": "complete", "answer": "Apollo (30123) is RED.",
                 "entities": [{"type": "project", "id": "30123", "name": "Apollo"}],
                 "evidence": ["abc_get_project_health(30123)"], "assumptions": [], "confidence": "high",
                 "missingInfo": [], "extra": 1}""");

        assertThat(v.problems()).isEmpty();
        assertThat(v.response().entities()).containsExactly(new EntityRef("project", "30123", "Apollo"));
    }

    @Test
    void toleratesACodeFence() {
        assertThat(validate("```json\n{\"status\": \"complete\", \"answer\": \"ok\"}\n```").isValid()).isTrue();
    }

    @Test
    void reportsEveryShapeProblem() {
        assertThat(validate("Apollo is red.").problems()).singleElement().asString()
                .startsWith("the reply is not valid JSON");
        assertThat(validate("[1, 2]").problems()).containsExactly(
                "the reply must be one JSON object, with no text before or after it");
        assertThat(validate("""
                {"status": "done", "answer": " ", "entities": [{"type": "project"}], "confidence": "sure"}""")
                .problems())
                .containsExactly(
                        "'status' must be one of [complete, needs_info, needs_confirmation, cannot_handle, error], was 'done'",
                        "'answer' is required",
                        "'confidence' must be high, medium or low, was 'sure'");
        assertThat(validate("{\"answer\": \"x\", \"entities\": \"Apollo\"}").problems()).singleElement().asString()
                .startsWith("the reply is not valid JSON for the envelope");
    }

    @Test
    void entityEntriesWithoutTypeOrIdAreDroppedNotAReasonToReject() {
        Validation v = validate("""
                {"status": "complete", "answer": "Apollo is red.",
                 "entities": [{"type": "project", "id": "30123", "name": "Apollo"}, {"name": "Priya"}, null,
                              {"type": "timesheet"}]}""");

        assertThat(v.isValid()).isTrue();
        assertThat(v.response().entities()).extracting(e -> e.id()).containsExactly("30123");
    }

    @Test
    void anOversizedEnvelopeMustBeCondensedNotTruncated() {
        String big = "{\"status\": \"complete\", \"answer\": \"" + "very long answer ".repeat(100) + "\"}";

        Validation v = SpecialistResponses.validate(big, 100, TOKENS);

        assertThat(v.isValid()).isFalse();
        assertThat(v.problems()).singleElement().asString()
                .contains("the limit is 100").contains("Condense 'answer' and 'evidence' (keep the entity ids)");
    }

    @Test
    void theSupervisorReadsCompactJson() {
        var r = new SpecialistResponse("complete", "ok", List.of(new EntityRef("project", "1", "A")), List.of(),
                null, null, null);
        assertThat(r.toString()).isEqualTo(
                "{\"status\":\"complete\",\"answer\":\"ok\",\"entities\":[{\"type\":\"project\",\"id\":\"1\",\"name\":\"A\"}]}");
        assertThat(SpecialistResponse.error("x").toString()).isEqualTo("{\"status\":\"error\",\"answer\":\"x\"}");
    }

    @Test
    void theGuardrailHandsOverTheParsedEnvelopeOrASelfContainedRepairPrompt() {
        var guardrail = new SpecialistResponseGuardrail(800, TOKENS);

        OutputGuardrailResult ok = guardrail.validate(AiMessage.from("{\"status\": \"complete\", \"answer\": \"ok\"}"));
        assertThat(ok.isSuccess()).isTrue();
        assertThat(ok.successfulResult()).isEqualTo(new SpecialistResponse("complete", "ok", null, null, null, null,
                null));

        OutputGuardrailResult bad = guardrail.validate(AiMessage.from("Apollo is red."));
        assertThat(bad.isRetry()).isTrue();
        assertThat(bad.getReprompt()).get().asString()
                .contains("cannot be accepted: the reply is not valid JSON")
                .contains("\"status\":\"complete | needs_info | needs_confirmation | cannot_handle | error\"")
                .contains("don't call tools again")
                .endsWith("Your previous reply was:\nApollo is red.");
    }

    @Test
    void theRepairExampleOffersEveryStatus() {
        assertThat(SpecialistResponses.example()).contains(String.join(" | ", SpecialistResponse.Status.ALL));
    }
}

