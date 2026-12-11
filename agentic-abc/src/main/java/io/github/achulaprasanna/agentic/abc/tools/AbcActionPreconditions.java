package io.github.achulaprasanna.agentic.abc.tools;

import io.github.achulaprasanna.agentic.abc.gateway.PageRequest;
import io.github.achulaprasanna.agentic.abc.gateway.ProjectGateway;
import io.github.achulaprasanna.agentic.abc.gateway.ProjectGateway.ProjectTask;
import io.github.achulaprasanna.agentic.abc.gateway.TimeGateway;
import io.github.achulaprasanna.agentic.abc.gateway.TimeGateway.Timesheet;
import io.github.achulaprasanna.agentic.action.ActionPreconditions;
import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.response.SpecialistResponse.EntityRef;
import io.github.achulaprasanna.agentic.tool.ToolFailure;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * For the ABC tools that change data: refuses a proposal the user isn't allowed to make (the gateway's dry-run
 * checks, the same rules as the write), describes it for the confirmation card, and detects that the data changed
 * between proposal and confirmation (each time sheet and task carries a version). Everything runs as the caller.
 */
public class AbcActionPreconditions implements ActionPreconditions {

    static final String ADD_LINE = "abc_add_timesheet_line";
    static final String SUBMIT = "abc_submit_timesheet";
    static final String TASK_PROGRESS = "abc_update_task_progress";

    private final TimeGateway time;
    private final ProjectGateway projects;

    public AbcActionPreconditions(TimeGateway time, ProjectGateway projects) {
        this.time = time;
        this.projects = projects;
    }

    @Override
    public boolean appliesTo(String toolName) {
        return Set.of(ADD_LINE, SUBMIT, TASK_PROGRESS).contains(toolName);
    }

    @Override
    public Details describe(String toolName, Map<String, Object> args, RequestContext caller) {
        // the user's entity-level rights, checked now so a refused proposal never reaches a confirmation card
        if (toolName.equals(TASK_PROGRESS)) {
            projects.checkCanUpdateProgress(caller.user(), text(args, "projectId"), text(args, "taskId"));
        } else {
            time.checkCanChange(caller.user(), text(args, "timesheetId"));
        }
        if (toolName.equals(TASK_PROGRESS)) {
            ProjectTask task = task(caller, text(args, "projectId"), text(args, "taskId"));
            String project = projects.getProject(caller.user(), text(args, "projectId")).orElseThrow().name();
            return new Details("Set task '" + task.name() + "' (" + task.id() + ") on " + project + " ("
                    + text(args, "projectId") + ") to " + args.get("percentComplete") + "% complete (now "
                    + task.percentComplete() + "%)",
                    List.of(new EntityRef("task", task.id(), task.name()),
                            new EntityRef("project", text(args, "projectId"), project)),
                    "task:" + task.version());
        }
        Timesheet sheet = timesheet(caller, text(args, "timesheetId"));
        String week = "week of " + sheet.periodStart();
        if (toolName.equals(ADD_LINE)) {
            String project = projects.getProject(caller.user(), text(args, "projectId"))
                    .orElseThrow(() -> new ToolFailure("not_found", "No project with id '"
                            + text(args, "projectId") + "'."))
                    .name();
            return new Details("Add " + hours(args.get("hours")) + " h for '" + text(args, "taskName") + "' on "
                    + project + " (" + text(args, "projectId") + ") to time sheet " + sheet.id() + " (" + week + ")",
                    List.of(new EntityRef("timesheet", sheet.id(), week),
                            new EntityRef("project", text(args, "projectId"), project)),
                    "timesheet:" + sheet.version());
        }
        return new Details("Submit time sheet " + sheet.id() + " (" + week + ", " + hours(sheet.totalHours())
                + " h) for approval",
                List.of(new EntityRef("timesheet", sheet.id(), week)), "timesheet:" + sheet.version());
    }

    @Override
    public Optional<String> staleReason(String toolName, Map<String, Object> args, RequestContext caller,
            String versionAtProposal) {
        String now = toolName.equals(TASK_PROGRESS)
                ? "task:" + task(caller, text(args, "projectId"), text(args, "taskId")).version()
                : "timesheet:" + timesheet(caller, text(args, "timesheetId")).version();
        return now.equals(versionAtProposal)
                ? Optional.empty()
                : Optional.of("the data changed since the change was proposed (" + versionAtProposal + ", now "
                        + now + ")");
    }

    private Timesheet timesheet(RequestContext caller, String id) {
        return time.getTimesheet(caller.user(), id)
                .orElseThrow(() -> new ToolFailure("not_found", "No time sheet with id '" + id + "'."));
    }

    private ProjectTask task(RequestContext caller, String projectId, String taskId) {
        return projects.getProjectTasks(caller.user(), projectId, null, PageRequest.first(PageRequest.MAX_LIMIT))
                .orElseThrow(() -> new ToolFailure("not_found", "No project with id '" + projectId + "'."))
                .items().stream().filter(t -> t.id().equals(taskId)).findFirst()
                .orElseThrow(() -> new ToolFailure("not_found", "No task '" + taskId + "' in project " + projectId));
    }

    private static String text(Map<String, Object> args, String key) {
        Object v = args.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static String hours(Object value) {
        return value instanceof Number n
                ? new BigDecimal(n.toString()).stripTrailingZeros().toPlainString()
                : String.valueOf(value);
    }
}
