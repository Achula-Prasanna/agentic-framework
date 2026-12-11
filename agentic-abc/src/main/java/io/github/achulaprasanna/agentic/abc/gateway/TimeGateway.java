package io.github.achulaprasanna.agentic.abc.gateway;

import io.github.achulaprasanna.agentic.context.UserContext;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** Read access to ABC time sheets. Every call runs as {@code user} (see {@link ProjectGateway}). */
public interface TimeGateway {

    Page<TimesheetSummary> searchTimesheets(UserContext user, TimesheetQuery query, PageRequest page);

    Optional<Timesheet> getTimesheet(UserContext user, String timesheetId);

    /**
     * Resources visible to the user whose time sheet for the week starting {@code weekStart} (a Monday) has not
     * been submitted: there is none, or it is still a draft.
     */
    /**
     * Adds a line to the user's own draft time sheet. Changes data: agents only propose it; it runs after the user
     * confirms.
     *
     * @throws io.github.achulaprasanna.agentic.tool.ToolFailure {@code not_found}, {@code not_allowed} (not the user's
     *     time sheet), {@code invalid_state} (not a draft) or {@code invalid_argument}
     */
    Timesheet addTimesheetLine(UserContext user, String timesheetId, String projectId, String taskName, double hours);

    /**
     * Checks, without changing anything, that the user may change this time sheet (the rules of
     * {@link #addTimesheetLine} and {@link #submitTimesheet}), so a proposal can be refused up front.
     *
     * @throws io.github.achulaprasanna.agentic.tool.ToolFailure as the write would
     */
    void checkCanChange(UserContext user, String timesheetId);

    /** Submits the user's own draft time sheet for approval (changes data, as {@link #addTimesheetLine}). */
    Timesheet submitTimesheet(UserContext user, String timesheetId);

    Page<MissingTimesheet> getMissingTimesheets(UserContext user, LocalDate weekStart, PageRequest page);

    /**
     * @param resourceId whose time sheets; {@code null} for the user's own
     * @param from       periods starting on or after this date; {@code null} for no lower bound
     * @param to         periods starting on or before this date; {@code null} for no upper bound
     * @param status     exact status ({@code DRAFT}, {@code SUBMITTED}, {@code APPROVED}, {@code REJECTED}); {@code
     *                   null} for all
     */
    record TimesheetQuery(String resourceId, LocalDate from, LocalDate to, String status) {}

    record TimesheetSummary(
            String id,
            String resourceId,
            String resourceName,
            LocalDate periodStart,
            LocalDate periodEnd,
            String status,
            double totalHours,
            LocalDate submittedOn) {}

    record Timesheet(
            String id,
            String resourceId,
            String resourceName,
            LocalDate periodStart,
            LocalDate periodEnd,
            String status,
            double totalHours,
            LocalDate submittedOn,
            String approverName,
            String rejectionReason,
            List<TimesheetLine> lines,
            int version) {}

    record TimesheetLine(String projectId, String projectName, String taskName, double hours) {}

    record MissingTimesheet(String resourceId, String resourceName, LocalDate weekStart, String status,
            String managerName) {}
}
