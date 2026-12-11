package io.github.achulaprasanna.agentic.response;

import com.fasterxml.jackson.annotation.JsonAlias;
import dev.langchain4j.model.output.structured.Description;
import java.util.List;
import java.util.Objects;

/**
 * {@code specialist-response-v1}: what every specialist returns to the supervisor. LangChain4j turns this record
 * into the JSON schema (models with structured output) or the format instructions (models without). The supervisor
 * receives {@link #toString()}, the compact JSON form, because LangChain4j's planner shows a sub-agent's output to
 * the model as {@code output.toString()}.
 *
 * <p>Only {@code status} and {@code findings} are required; Java checks nothing else ({@link SpecialistResponses}).
 * The old field names {@code answer} and {@code missingInfo} are still read.
 *
 * @param status      one of {@link Status#ALL}
 * @param findings    the facts the supervisor's brief asked for, for the supervisor (never a message to the user)
 * @param entities    optional: the items the findings are about, for the conversation's entity list
 * @param evidence    optional: the tool calls the findings rest on
 * @param assumptions optional: what was assumed instead of found
 * @param gaps        optional: what the brief asked for that could not be found, and why
 */
@Description("The specialist's findings for the supervisor")
public record SpecialistResponse(
        @Description("complete = found what the brief asked for (or that it doesn't exist); needs_info = only the "
                + "user can give a detail you need; needs_confirmation = you proposed a change that waits for the "
                + "user's confirmation (nothing is changed yet); cannot_handle = the brief belongs to another area; "
                + "error = your tools failed")
                String status,
        @JsonAlias("answer")
        @Description("your findings for the supervisor: every fact the brief asks for, with names, ids and the exact "
                + "values your tools returned; for needs_info the question; for cannot_handle or error the reason")
                String findings,
        @Description("the items the findings are about: type (project, task, timesheet, resource...), id and name")
                List<EntityRef> entities,
        @Description("the tool calls the findings rest on, e.g. 'abc_get_project_health(30123)'; never the raw data")
                List<String> evidence,
        @Description("anything assumed rather than found in the data, e.g. a date range picked for 'next month'")
                List<String> assumptions,
        @JsonAlias("missingInfo")
        @Description("what the brief asked for that you could not find, and why")
                List<String> gaps) {

    public static final String VERSION = "specialist-response-v1";

    public SpecialistResponse {
        entities = entities == null ? List.of() : entities.stream().filter(Objects::nonNull).toList();
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        assumptions = assumptions == null ? List.of() : List.copyOf(assumptions);
        gaps = gaps == null ? List.of() : List.copyOf(gaps);
    }

    /** An item the findings are about. An id or a name is enough: not every source has ids. */
    public record EntityRef(
            @Description("project, task, timesheet, resource, ...") String type,
            @Description("the id, e.g. '30123', if the data has one") String id,
            @Description("the display name") String name) {

        /** For prompts: {@code project 30123 "Apollo"}, or without the parts that are missing. */
        public String describe() {
            StringBuilder text = new StringBuilder(type == null || type.isBlank() ? "item" : type);
            if (id != null && !id.isBlank()) {
                text.append(' ').append(id);
            }
            if (name != null && !name.isBlank()) {
                text.append(" \"").append(name).append('"');
            }
            return text.toString();
        }
    }

    /** Findings with a status and nothing else. */
    public static SpecialistResponse of(String status, String findings) {
        return new SpecialistResponse(status, findings, null, null, null, null);
    }

    /** The response Java writes when a specialist's part failed. */
    public static SpecialistResponse error(String reason) {
        return of(Status.ERROR, reason);
    }

    /** Compact JSON (empty lists and nulls left out): the form the supervisor model reads. */
    @Override
    public String toString() {
        return SpecialistResponses.toJson(this);
    }

    /** The allowed {@link #status()} values. */
    public static final class Status {
        public static final String COMPLETE = "complete";
        public static final String NEEDS_INFO = "needs_info";
        /** A change was proposed (a tool that changes data was called) and waits for the user's confirmation. */
        public static final String NEEDS_CONFIRMATION = "needs_confirmation";
        public static final String CANNOT_HANDLE = "cannot_handle";
        public static final String ERROR = "error";
        public static final List<String> ALL = List.of(COMPLETE, NEEDS_INFO, NEEDS_CONFIRMATION, CANNOT_HANDLE, ERROR);

        private Status() {}
    }
}
