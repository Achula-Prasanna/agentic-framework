package io.github.achulaprasanna.agentic.abc.tools;

import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.date;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.json;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.notFound;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.optional;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.page;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.pageRequest;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.required;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.user;

import io.github.achulaprasanna.agentic.abc.gateway.TimeGateway;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agentic.scope.AgenticScope;

/** Read tools for ABC time sheets. Every call runs as the current user, through the {@link TimeGateway}. */
public class TimeTools {

    private final TimeGateway gateway;

    public TimeTools(TimeGateway gateway) {
        this.gateway = gateway;
    }

    @Tool(name = "abc_search_timesheets", value = """
            Finds weekly time sheets, newest first: period, status (DRAFT, SUBMITTED, APPROVED, REJECTED), total \
            hours and submission date. Without resourceId it returns the current user's own time sheets, so use \
            it for questions like 'did I submit my time sheet' (search without status, so a DRAFT shows up). A DRAFT \
            time sheet has not been submitted.""",
            metadata = """
            {"domainHint": "timesheet", "readOnlyHint": true}""")
    public String searchTimesheets(
            @P(value = "resource id of the person; omit for the current user's own time sheets", required = false)
                    String resourceId,
            @P(value = "only periods starting on or after this date (YYYY-MM-DD)", required = false) String from,
            @P(value = "only periods starting on or before this date (YYYY-MM-DD)", required = false) String to,
            @P(value = "status: DRAFT, SUBMITTED, APPROVED or REJECTED; omit for all", required = false)
                    String status,
            @P(value = "page size, 1-50, default 20", required = false) Integer limit,
            @P(value = "nextCursor from the previous result, to get the next page", required = false) String cursor,
            AgenticScope scope) {
        var query = new TimeGateway.TimesheetQuery(optional(resourceId), date("from", from, false),
                date("to", to, false), optional(status));
        return page(gateway.searchTimesheets(user(scope), query, pageRequest(limit, cursor)), status == null
                || status.isBlank()
                        ? "No time sheet matches. A week without a time sheet has not been started."
                        : "No time sheet with status " + status + " matches. Time sheets in other statuses may "
                                + "exist: search without status to see them.");
    }

    @Tool(name = "abc_get_timesheet", value = """
            Returns one time sheet with its lines (project, task, hours), the approver and, if rejected, the \
            rejection reason.""", metadata = """
            {"domainHint": "timesheet", "readOnlyHint": true}""")
    public String getTimesheet(@P("the time sheet id, e.g. '50002'") String timesheetId, AgenticScope scope) {
        String id = required("timesheetId", timesheetId);
        return json(gateway.getTimesheet(user(scope), id).orElseThrow(() -> notFound(
                "No time sheet with id '" + id + "'. Use abc_search_timesheets to find time sheet ids.")));
    }

    @Tool(name = "abc_get_missing_timesheets", value = """
            Lists the people whose time sheet for one week has not been submitted: status NONE (no time sheet) or \
            DRAFT (started, not submitted), with their manager.""", metadata = """
            {"domainHint": "timesheet", "readOnlyHint": true}""")
    public String getMissingTimesheets(
            @P("any date in the week to check (YYYY-MM-DD); weeks start on Monday") String weekStart,
            @P(value = "page size, 1-50, default 20", required = false) Integer limit,
            @P(value = "nextCursor from the previous result, to get the next page", required = false) String cursor,
            AgenticScope scope) {
        return page(gateway.getMissingTimesheets(user(scope), date("weekStart", weekStart, true),
                        pageRequest(limit, cursor)),
                "Everyone has submitted a time sheet for that week.");
    }

    @Tool(name = "abc_add_timesheet_line", value = """
            Adds hours for a task to one of the current user's draft time sheets. Changes data: calling it only \
            proposes the change; it is applied after the user confirms.""", metadata = """
            {"domainHint": "timesheet", "readOnlyHint": false, "destructiveHint": false, "idempotentHint": false}""")
    public String addTimesheetLine(
            @P("the time sheet id, e.g. '50002'; it must be the user's own draft") String timesheetId,
            @P("the project id, e.g. '30123'") String projectId,
            @P("the task name, e.g. 'Data migration'") String taskName,
            @P("hours to add, more than 0 and at most 24") Double hours,
            AgenticScope scope) {
        if (hours == null) {
            throw ToolSupport.invalid("'hours' is required");
        }
        return json(gateway.addTimesheetLine(user(scope), required("timesheetId", timesheetId),
                required("projectId", projectId), required("taskName", taskName), hours));
    }

    @Tool(name = "abc_submit_timesheet", value = """
            Submits one of the current user's draft time sheets for approval. Changes data: calling it only proposes \
            the change; it is applied after the user confirms.""", metadata = """
            {"domainHint": "timesheet", "readOnlyHint": false, "destructiveHint": false, "idempotentHint": true}""")
    public String submitTimesheet(@P("the time sheet id, e.g. '50002'") String timesheetId, AgenticScope scope) {
        return json(gateway.submitTimesheet(user(scope), required("timesheetId", timesheetId)));
    }
}
