package io.github.achulaprasanna.agentic.abc.tools;

import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.invalid;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.json;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.notFound;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.optional;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.page;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.pageRequest;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.required;
import static io.github.achulaprasanna.agentic.abc.tools.ToolSupport.user;

import io.github.achulaprasanna.agentic.abc.gateway.ProjectGateway;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agentic.scope.AgenticScope;
import java.util.Locale;
import java.util.Set;

/** Read tools for ABC projects. Every call runs as the current user, through the {@link ProjectGateway}. */
public class ProjectTools {

    private static final Set<String> STATUSES = Set.of("ACTIVE", "ON_HOLD", "COMPLETED", "CANCELLED");

    private final ProjectGateway gateway;

    public ProjectTools(ProjectGateway gateway) {
        this.gateway = gateway;
    }

    @Tool(name = "abc_search_projects", value = """
            Finds projects by name or id, optionally by status. Returns id, name, status, manager and overall \
            health per project. Use it to find a project's id when the user names a project; the other project \
            tools need the id. To find projects by health (e.g. every RED project), omit the text and read the \
            health of each project listed.""", metadata = """
            {"domainHint": "project", "readOnlyHint": true}""")
    public String searchProjects(
            @P(value = "part of the project name or id, e.g. 'Apollo'; omit to list all projects", required = false)
                    String text,
            @P(value = "project status: ACTIVE, ON_HOLD, COMPLETED or CANCELLED; omit for all", required = false)
                    String status,
            @P(value = "page size, 1-50, default 20", required = false) Integer limit,
            @P(value = "nextCursor from the previous result, to get the next page", required = false) String cursor,
            AgenticScope scope) {
        var query = new ProjectGateway.ProjectQuery(optional(text), projectStatus(status));
        return page(gateway.searchProjects(user(scope), query, pageRequest(limit, cursor)),
                "No project matches. Try a shorter part of the name.");
    }

    @Tool(name = "abc_get_project", value = """
            Returns one project: description, status, manager, start and finish dates, percent complete and \
            milestones with due dates and status.""", metadata = """
            {"domainHint": "project", "readOnlyHint": true}""")
    public String getProject(@P("the project id, e.g. '30123'") String projectId, AgenticScope scope) {
        String id = required("projectId", projectId);
        return json(gateway.getProject(user(scope), id).orElseThrow(() -> projectNotFound(id)));
    }

    @Tool(name = "abc_get_project_tasks", value = """
            Lists a project's tasks with status, assignee, dates and percent complete, optionally only tasks in \
            one status.""", metadata = """
            {"domainHint": "project", "readOnlyHint": true}""")
    public String getProjectTasks(
            @P("the project id, e.g. '30123'") String projectId,
            @P(value = "task status: NOT_STARTED, IN_PROGRESS or COMPLETED; omit for all", required = false)
                    String status,
            @P(value = "page size, 1-50, default 20", required = false) Integer limit,
            @P(value = "nextCursor from the previous result, to get the next page", required = false) String cursor,
            AgenticScope scope) {
        String id = required("projectId", projectId);
        return page(gateway.getProjectTasks(user(scope), id, optional(status), pageRequest(limit, cursor))
                        .orElseThrow(() -> projectNotFound(id)),
                "The project has no tasks with that status.");
    }

    @Tool(name = "abc_get_project_health", value = """
            Returns a project's health indicators (overall, schedule, cost, issues: GREEN, AMBER or RED), the \
            number of open issues and risks, the project manager's health comment and its date.""", metadata = """
            {"domainHint": "project", "readOnlyHint": true}""")
    public String getProjectHealth(@P("the project id, e.g. '30123'") String projectId, AgenticScope scope) {
        String id = required("projectId", projectId);
        return json(gateway.getProjectHealth(user(scope), id).orElseThrow(() -> projectNotFound(id)));
    }

    private static RuntimeException projectNotFound(String id) {
        return notFound("No project with id '" + id + "'. Use abc_search_projects to find a project's id by name.");
    }

    @Tool(name = "abc_update_task_progress", value = """
            Sets a project task's percent complete (100 completes it). Allowed for the task's assignee and the \
            project manager. Changes data: calling it only proposes the change; it is applied after the user \
            confirms.""", metadata = """
            {"domainHint": "project", "readOnlyHint": false, "destructiveHint": false, "idempotentHint": true}""")
    public String updateTaskProgress(
            @P("the project id, e.g. '30123'") String projectId,
            @P("the task id, e.g. 'T-3012305'") String taskId,
            @P("the new percent complete, 0 to 100") Integer percentComplete,
            AgenticScope scope) {
        if (percentComplete == null) {
            throw ToolSupport.invalid("'percentComplete' is required");
        }
        return json(gateway.updateTaskProgress(user(scope), required("projectId", projectId),
                required("taskId", taskId), percentComplete));
    }

    /** A status filter the model can act on when wrong: health values are the usual mix-up. */
    private static String projectStatus(String status) {
        String value = optional(status);
        if (value == null || STATUSES.contains(value.toUpperCase(Locale.ROOT))) {
            return value;
        }
        throw invalid("'" + value + "' is not a project status; use ACTIVE, ON_HOLD, COMPLETED or CANCELLED. "
                + "GREEN, AMBER and RED are health values: omit the status and read each project's health.");
    }
}
