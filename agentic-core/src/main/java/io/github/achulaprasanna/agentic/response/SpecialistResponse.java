package io.github.achulaprasanna.agentic.response;

import dev.langchain4j.model.output.structured.Description;
import java.util.List;

/**
 * {@code specialist-response-v1}: what every specialist returns to the supervisor. LangChain4j turns this record
 * into the JSON schema (models with structured output) or the format instructions (models without). The supervisor
 * receives {@link #toString()}, which is the compact JSON form: LangChain4j's planner shows a sub-agent's output to
 * the LLM as {@code output.toString()}.
 *
 * <p>Java checks the shape only ({@link SpecialistResponses#validate}); the content is the model's.
 */
@Description("The specialist's answer to the supervisor")
public record SpecialistResponse(
        @Description("complete = answered; needs_info = a question for the user is needed (put it in answer); "
                + "needs_confirmation = you proposed a change that waits for the user's confirmation (nothing is "
                + "changed yet); "
                + "cannot_handle = the task is not for this specialist (say why in answer); error = the data could "
                + "not be retrieved")
                String status,
        @Description("the answer for the user, short and factual, based only on tool results; for needs_info the "
                + "question to ask; for cannot_handle or error the reason")
                String answer,
        @Description("every ABC item the answer is about: type (project, task, timesheet, resource...), id and name")
                List<EntityRef> entities,
        @Description("where the answer comes from: tool calls with their key arguments, e.g. "
                + "'abc_get_project_health(30123)'; never the raw data")
                List<String> evidence,
        @Description("anything assumed rather than found in the data, e.g. a date range picked for 'next month'")
                List<String> assumptions,
        @Description("high, medium or low") String confidence,
        @Description("what would be needed to answer fully, if anything") List<String> missingInfo) {

    public static final String VERSION = "specialist-response-v1";

    public SpecialistResponse {
        entities = entities == null ? List.of() : entities.stream().filter(java.util.Objects::nonNull).toList();
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        assumptions = assumptions == null ? List.of() : List.copyOf(assumptions);
        missingInfo = missingInfo == null ? List.of() : List.copyOf(missingInfo);
    }

    /** A ABC item the answer is about. */
    public record EntityRef(
            @Description("project, task, timesheet, resource, ...") String type,
            @Description("the ABC id, e.g. '30123'") String id,
            @Description("the display name") String name) {}

    /** The envelope Java writes when a specialist could not produce a valid one. */
    public static SpecialistResponse error(String reason) {
        return new SpecialistResponse(Status.ERROR, reason, null, null, null, null, null);
    }

    /** Compact JSON (empty lists and nulls left out): the form the supervisor LLM reads. */
    @Override
    public String toString() {
        return SpecialistResponses.toJson(this);
    }

    /** The allowed {@link #status()} values. */
    public static final class Status {
        public static final String COMPLETE = "complete";
        public static final String NEEDS_INFO = "needs_info";
        public static final String CANNOT_HANDLE = "cannot_handle";
        public static final String ERROR = "error";
        /** A change was proposed (a tool that changes data was called) and waits for the user's confirmation. */
        public static final String NEEDS_CONFIRMATION = "needs_confirmation";
        public static final List<String> ALL = List.of(COMPLETE, NEEDS_INFO, NEEDS_CONFIRMATION, CANNOT_HANDLE, ERROR);

        private Status() {}
    }
}
