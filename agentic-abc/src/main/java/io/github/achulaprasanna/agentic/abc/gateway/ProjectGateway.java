package io.github.achulaprasanna.agentic.abc.gateway;

import io.github.achulaprasanna.agentic.context.UserContext;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Read access to ABC projects. Every call runs as {@code user}: an implementation returns only what that user may
 * see in ABC (the mock ignores it; the Phase 3 implementation must not).
 */
public interface ProjectGateway {

    Page<ProjectSummary> searchProjects(UserContext user, ProjectQuery query, PageRequest page);

    Optional<Project> getProject(UserContext user, String projectId);

    /** Empty if the project doesn't exist (or isn't visible to the user). */
    Optional<Page<ProjectTask>> getProjectTasks(UserContext user, String projectId, String status, PageRequest page);

    Optional<ProjectHealth> getProjectHealth(UserContext user, String projectId);

    /**
     * Sets a task's percent complete. Changes data: agents only propose it; it runs after the user confirms. Allowed
     * for the task's assignee and the project's manager.
     *
     * @throws io.github.achulaprasanna.agentic.tool.ToolFailure {@code not_found}, {@code not_allowed} or
     *     {@code invalid_argument}
     */
    ProjectTask updateTaskProgress(UserContext user, String projectId, String taskId, int percentComplete);

    /**
     * Checks, without changing anything, that the user may update this task's progress (the rules of
     * {@link #updateTaskProgress}), so a proposal can be refused up front.
     *
     * @throws io.github.achulaprasanna.agentic.tool.ToolFailure as the write would
     */
    void checkCanUpdateProgress(UserContext user, String projectId, String taskId);

    /**
     * @param text   matched against project name and id, case-insensitive; {@code null} for all
     * @param status exact project status (e.g. {@code ACTIVE}); {@code null} for all
     */
    record ProjectQuery(String text, String status) {}

    record ProjectSummary(String id, String name, String status, String managerName, String overallHealth) {}

    record Project(
            String id,
            String name,
            String description,
            String status,
            String managerId,
            String managerName,
            LocalDate startDate,
            LocalDate finishDate,
            int percentComplete,
            List<Milestone> milestones) {}

    record Milestone(String name, LocalDate dueDate, String status) {}

    record ProjectTask(
            String id,
            String name,
            String status,
            String assigneeName,
            LocalDate startDate,
            LocalDate finishDate,
            int percentComplete,
            int version) {}

    /** Health indicators: {@code GREEN}, {@code AMBER} or {@code RED}. */
    record ProjectHealth(
            String projectId,
            String projectName,
            String overall,
            String schedule,
            String cost,
            String issues,
            int openIssues,
            int openRisks,
            String comment,
            LocalDate asOf) {}
}
