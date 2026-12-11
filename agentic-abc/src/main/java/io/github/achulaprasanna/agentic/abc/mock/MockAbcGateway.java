package io.github.achulaprasanna.agentic.abc.mock;

import io.github.achulaprasanna.agentic.context.UserContext;
import io.github.achulaprasanna.agentic.tool.ToolFailure;
import io.github.achulaprasanna.agentic.abc.gateway.Page;
import io.github.achulaprasanna.agentic.abc.gateway.PageRequest;
import io.github.achulaprasanna.agentic.abc.gateway.ProjectGateway;
import io.github.achulaprasanna.agentic.abc.gateway.ResourceGateway;
import io.github.achulaprasanna.agentic.abc.gateway.TimeGateway;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Phase 2 stand-in for ABC: fake data from the JSON fixtures in {@code classpath:/mock-abc/}, with dates relative
 * to the clock (see {@code mock-abc/README.md}). Read-only and immutable after construction.
 *
 * <p>The {@link UserContext} is ignored for visibility (every user sees everything), and used only where the
 * question is about the user themself: a time sheet query without a resource id means "my time sheets".
 */
public class MockAbcGateway implements ProjectGateway, TimeGateway, ResourceGateway {

    private static final ObjectMapper JSON = JsonMapper.builder().build();
    private static final Set<String> SUBMITTED = Set.of("SUBMITTED", "APPROVED", "REJECTED");

    private final LocalDate today;
    private final Map<String, Project> projects = new LinkedHashMap<>();
    private final Map<String, ProjectHealth> health = new LinkedHashMap<>();
    private final Map<String, List<ProjectTask>> tasks = new LinkedHashMap<>();
    private final Map<String, MockResource> resources = new LinkedHashMap<>();
    private final Map<String, Timesheet> timesheets = new LinkedHashMap<>();

    /** Fixtures from {@code classpath:/mock-abc/}, dates relative to today in the clock's zone. */
    public MockAbcGateway(Clock clock) {
        this(clock, "mock-abc/");
    }

    /** @param fixtureDir classpath directory holding {@code projects.json}, {@code resources.json}, {@code timesheets.json} */
    public MockAbcGateway(Clock clock, String fixtureDir) {
        this.today = LocalDate.now(clock);
        RelativeDates dates = new RelativeDates(today);
        loadProjects(read(fixtureDir + "projects.json"), dates);
        loadResources(read(fixtureDir + "resources.json"), dates);
        loadTimesheets(read(fixtureDir + "timesheets.json"), dates);
    }

    // ---- projects ----

    @Override
    public synchronized Page<ProjectSummary> searchProjects(UserContext user, ProjectQuery query, PageRequest page) {
        List<ProjectSummary> matches = projects.values().stream()
                .filter(p -> contains(p.name(), query.text()) || contains(p.id(), query.text()))
                .filter(p -> equalsIgnoreCase(p.status(), query.status()))
                .sorted(Comparator.comparing(Project::name))
                .map(p -> new ProjectSummary(p.id(), p.name(), p.status(), p.managerName(),
                        health.get(p.id()).overall()))
                .toList();
        return Page.of(matches, page);
    }

    @Override
    public synchronized Optional<Project> getProject(UserContext user, String projectId) {
        return Optional.ofNullable(projects.get(projectId));
    }

    @Override
    public synchronized Optional<Page<ProjectTask>> getProjectTasks(UserContext user, String projectId, String status,
            PageRequest page) {
        List<ProjectTask> all = tasks.get(projectId);
        if (all == null) {
            return Optional.empty();
        }
        return Optional.of(Page.of(all.stream().filter(t -> equalsIgnoreCase(t.status(), status)).toList(), page));
    }

    @Override
    public synchronized Optional<ProjectHealth> getProjectHealth(UserContext user, String projectId) {
        return Optional.ofNullable(health.get(projectId));
    }

    // ---- time ----

    @Override
    public synchronized Page<TimesheetSummary> searchTimesheets(UserContext user, TimesheetQuery query, PageRequest page) {
        String resourceId = query.resourceId() != null ? query.resourceId() : ownResourceId(user);
        List<TimesheetSummary> matches = timesheets.values().stream()
                .filter(t -> t.resourceId().equals(resourceId))
                .filter(t -> query.from() == null || !t.periodStart().isBefore(query.from()))
                .filter(t -> query.to() == null || !t.periodStart().isAfter(query.to()))
                .filter(t -> equalsIgnoreCase(t.status(), query.status()))
                .sorted(Comparator.comparing(Timesheet::periodStart).reversed())
                .map(t -> new TimesheetSummary(t.id(), t.resourceId(), t.resourceName(), t.periodStart(),
                        t.periodEnd(), t.status(), t.totalHours(), t.submittedOn()))
                .toList();
        return Page.of(matches, page);
    }

    @Override
    public synchronized Optional<Timesheet> getTimesheet(UserContext user, String timesheetId) {
        return Optional.ofNullable(timesheets.get(timesheetId));
    }

    @Override
    public synchronized Page<MissingTimesheet> getMissingTimesheets(UserContext user, LocalDate weekStart, PageRequest page) {
        LocalDate monday = RelativeDates.monday(weekStart);
        List<MissingTimesheet> missing = new ArrayList<>();
        for (MockResource r : resources.values()) {
            List<Timesheet> week = timesheets.values().stream()
                    .filter(t -> t.resourceId().equals(r.id()) && t.periodStart().equals(monday))
                    .toList();
            if (week.stream().noneMatch(t -> SUBMITTED.contains(t.status()))) {
                missing.add(new MissingTimesheet(r.id(), r.name(), monday, week.isEmpty() ? "NONE" : "DRAFT",
                        r.managerName()));
            }
        }
        return Page.of(missing, page);
    }

    @Override
    public synchronized Timesheet addTimesheetLine(UserContext user, String timesheetId, String projectId,
            String taskName, double hours) {
        Timesheet t = ownDraft(user, timesheetId);
        if (!projects.containsKey(projectId)) {
            throw new ToolFailure("not_found", "No project with id '" + projectId + "'.");
        }
        if (hours <= 0 || hours > 24) {
            throw new ToolFailure("invalid_argument", "hours must be more than 0 and at most 24");
        }
        if (taskName == null || taskName.isBlank()) {
            throw new ToolFailure("invalid_argument", "taskName is required");
        }
        List<TimesheetLine> lines = new ArrayList<>(t.lines());
        lines.add(new TimesheetLine(projectId, projectName(projectId), taskName.strip(), hours));
        double total = lines.stream().mapToDouble(TimesheetLine::hours).sum();
        Timesheet updated = new Timesheet(t.id(), t.resourceId(), t.resourceName(), t.periodStart(), t.periodEnd(),
                t.status(), total, t.submittedOn(), t.approverName(), t.rejectionReason(), List.copyOf(lines),
                t.version() + 1);
        timesheets.put(t.id(), updated);
        return updated;
    }

    @Override
    public synchronized Timesheet submitTimesheet(UserContext user, String timesheetId) {
        Timesheet t = ownDraft(user, timesheetId);
        Timesheet updated = new Timesheet(t.id(), t.resourceId(), t.resourceName(), t.periodStart(), t.periodEnd(),
                "SUBMITTED", t.totalHours(), today, t.approverName(), null, t.lines(), t.version() + 1);
        timesheets.put(t.id(), updated);
        return updated;
    }

    /** For tests: the time sheet disappears, as if deleted in ABC meanwhile. */
    public synchronized void forgetTimesheet(String timesheetId) {
        timesheets.remove(timesheetId);
    }

    @Override
    public synchronized void checkCanChange(UserContext user, String timesheetId) {
        ownDraft(user, timesheetId);
    }

    private Timesheet ownDraft(UserContext user, String timesheetId) {
        Timesheet t = timesheets.get(timesheetId);
        if (t == null) {
            throw new ToolFailure("not_found", "No time sheet with id '" + timesheetId + "'.");
        }
        if (!t.resourceId().equals(ownResourceId(user))) {
            throw new ToolFailure("not_allowed", "Time sheet " + timesheetId + " is not yours.");
        }
        if (!"DRAFT".equals(t.status())) {
            throw new ToolFailure("invalid_state", "Time sheet " + timesheetId + " is " + t.status()
                    + "; only a draft can be changed.");
        }
        return t;
    }

    @Override
    public synchronized ProjectTask updateTaskProgress(UserContext user, String projectId, String taskId,
            int percentComplete) {
        Project project = projects.get(projectId);
        List<ProjectTask> projectTasks = tasks.get(projectId);
        if (project == null || projectTasks == null) {
            throw new ToolFailure("not_found", "No project with id '" + projectId + "'.");
        }
        if (percentComplete < 0 || percentComplete > 100) {
            throw new ToolFailure("invalid_argument", "percentComplete must be between 0 and 100");
        }
        ProjectTask task = progressUpdatable(user, project, projectTasks, projectId, taskId);
        String status = percentComplete == 100 ? "COMPLETED" : percentComplete > 0 ? "IN_PROGRESS" : "NOT_STARTED";
        ProjectTask updated = new ProjectTask(task.id(), task.name(), status, task.assigneeName(), task.startDate(),
                task.finishDate(), percentComplete, task.version() + 1);
        tasks.put(projectId, projectTasks.stream().map(t -> t.id().equals(taskId) ? updated : t).toList());
        return updated;
    }

    @Override
    public synchronized void checkCanUpdateProgress(UserContext user, String projectId, String taskId) {
        Project project = projects.get(projectId);
        List<ProjectTask> projectTasks = tasks.get(projectId);
        if (project == null || projectTasks == null) {
            throw new ToolFailure("not_found", "No project with id '" + projectId + "'.");
        }
        progressUpdatable(user, project, projectTasks, projectId, taskId);
    }

    private ProjectTask progressUpdatable(UserContext user, Project project, List<ProjectTask> projectTasks,
            String projectId, String taskId) {
        ProjectTask task = projectTasks.stream().filter(t -> t.id().equals(taskId)).findFirst()
                .orElseThrow(() -> new ToolFailure("not_found", "No task '" + taskId + "' in project " + projectId));
        MockResource me = resources.get(ownResourceId(user));
        boolean allowed = me != null
                && (me.name().equals(task.assigneeName()) || me.id().equals(project.managerId()));
        if (!allowed) {
            throw new ToolFailure("not_allowed",
                    "Only the task's assignee or the project manager can update task " + taskId + ".");
        }
        return task;
    }

    // ---- resources ----

    @Override
    public synchronized Page<ResourceSummary> searchResources(UserContext user, ResourceQuery query, PageRequest page) {
        List<ResourceSummary> matches = resources.values().stream()
                .filter(r -> contains(r.name(), query.text()) || contains(r.id(), query.text()))
                .filter(r -> equalsIgnoreCase(r.role(), query.role()))
                .filter(r -> query.skill() == null || r.skills().stream().anyMatch(s -> s.equalsIgnoreCase(query.skill())))
                .sorted(Comparator.comparing(MockResource::name))
                .map(r -> new ResourceSummary(r.id(), r.name(), r.role(), r.department(), r.skills()))
                .toList();
        return Page.of(matches, page);
    }

    @Override
    public synchronized Optional<ResourceAllocation> getResourceAllocation(UserContext user, String resourceId, YearMonth from,
            YearMonth to) {
        MockResource r = resources.get(resourceId);
        if (r == null) {
            return Optional.empty();
        }
        List<MonthlyAllocation> months = new ArrayList<>();
        for (YearMonth m = from; !m.isAfter(to); m = m.plusMonths(1)) {
            months.add(monthOf(r, m));
        }
        return Optional.of(new ResourceAllocation(r.id(), r.name(), months));
    }

    @Override
    public synchronized Page<OverallocatedResource> getOverallocatedResources(UserContext user, YearMonth from, YearMonth to,
            PageRequest page) {
        List<OverallocatedResource> over = new ArrayList<>();
        for (YearMonth m = from; !m.isAfter(to); m = m.plusMonths(1)) {
            for (MockResource r : resources.values()) {
                MonthlyAllocation a = monthOf(r, m);
                if (a.allocatedHours() > a.capacityHours()) {
                    over.add(new OverallocatedResource(r.id(), r.name(), m, a.capacityHours(), a.allocatedHours(),
                            a.projects()));
                }
            }
        }
        return Page.of(over, page);
    }

    private MonthlyAllocation monthOf(MockResource r, YearMonth month) {
        List<ProjectAllocation> projectsInMonth = r.allocations().stream()
                .filter(a -> a.month().equals(month))
                .map(a -> new ProjectAllocation(a.projectId(), projectName(a.projectId()), a.hours()))
                .toList();
        double allocated = projectsInMonth.stream().mapToDouble(ProjectAllocation::hours).sum();
        return new MonthlyAllocation(month, r.capacityHours(), allocated, projectsInMonth);
    }

    private String ownResourceId(UserContext user) {
        return resources.values().stream()
                .filter(r -> r.userId().equals(user.userId()))
                .map(MockResource::id)
                .findFirst()
                .orElse("(no resource for user " + user.userId() + ")");
    }

    private String projectName(String projectId) {
        Project p = projects.get(projectId);
        return p == null ? null : p.name();
    }

    // ---- fixtures ----

    private record MockResource(
            String id,
            String name,
            String userId,
            String role,
            String department,
            List<String> skills,
            String managerName,
            double capacityHours,
            List<MockAllocation> allocations) {}

    private record MockAllocation(YearMonth month, String projectId, double hours) {}

    private void loadProjects(JsonNode array, RelativeDates dates) {
        for (int i = 0; i < array.size(); i++) {
            JsonNode p = array.get(i);
            String id = text(p, "id");
            List<Milestone> milestones = new ArrayList<>();
            JsonNode ms = p.path("milestones");
            for (int j = 0; j < ms.size(); j++) {
                JsonNode m = ms.get(j);
                milestones.add(new Milestone(text(m, "name"), dates.date(text(m, "due")), text(m, "status")));
            }
            projects.put(id, new Project(id, text(p, "name"), text(p, "description"), text(p, "status"),
                    text(p, "managerId"), text(p, "managerName"), dates.date(text(p, "start")),
                    dates.date(text(p, "finish")), p.path("percentComplete").asInt(), milestones));
            JsonNode h = p.path("health");
            health.put(id, new ProjectHealth(id, text(p, "name"), text(h, "overall"), text(h, "schedule"),
                    text(h, "cost"), text(h, "issues"), h.path("openIssues").asInt(), h.path("openRisks").asInt(),
                    text(h, "comment"), dates.date(text(h, "asOf"))));
            List<ProjectTask> projectTasks = new ArrayList<>();
            JsonNode ts = p.path("tasks");
            for (int j = 0; j < ts.size(); j++) {
                JsonNode t = ts.get(j);
                projectTasks.add(new ProjectTask(text(t, "id"), text(t, "name"), text(t, "status"),
                        text(t, "assigneeName"), dates.date(text(t, "start")), dates.date(text(t, "finish")),
                        t.path("percentComplete").asInt(), 1));
            }
            tasks.put(id, List.copyOf(projectTasks));
        }
    }

    private void loadResources(JsonNode array, RelativeDates dates) {
        for (int i = 0; i < array.size(); i++) {
            JsonNode r = array.get(i);
            List<String> skills = new ArrayList<>();
            for (int j = 0; j < r.path("skills").size(); j++) {
                skills.add(r.path("skills").get(j).asString());
            }
            List<MockAllocation> allocations = new ArrayList<>();
            JsonNode as = r.path("allocations");
            for (int j = 0; j < as.size(); j++) {
                JsonNode a = as.get(j);
                allocations.add(new MockAllocation(dates.month(text(a, "month")), text(a, "projectId"),
                        a.path("hours").asDouble()));
            }
            resources.put(text(r, "id"), new MockResource(text(r, "id"), text(r, "name"), text(r, "userId"),
                    text(r, "role"), text(r, "department"), List.copyOf(skills), text(r, "managerName"),
                    r.path("capacityHours").asDouble(), List.copyOf(allocations)));
        }
    }

    private void loadTimesheets(JsonNode array, RelativeDates dates) {
        for (int i = 0; i < array.size(); i++) {
            JsonNode t = array.get(i);
            MockResource r = resources.get(text(t, "resourceId"));
            if (r == null) {
                throw new IllegalStateException("timesheets.json: unknown resource " + text(t, "resourceId"));
            }
            LocalDate start = RelativeDates.monday(dates.date(text(t, "week")));
            List<TimesheetLine> lines = new ArrayList<>();
            JsonNode ls = t.path("lines");
            for (int j = 0; j < ls.size(); j++) {
                JsonNode l = ls.get(j);
                lines.add(new TimesheetLine(text(l, "projectId"), projectName(text(l, "projectId")),
                        text(l, "taskName"), l.path("hours").asDouble()));
            }
            double total = lines.stream().mapToDouble(TimesheetLine::hours).sum();
            timesheets.put(text(t, "id"), new Timesheet(text(t, "id"), r.id(), r.name(), start, start.plusDays(6),
                    text(t, "status"), total, dates.date(text(t, "submittedOn")), text(t, "approverName"),
                    text(t, "rejectionReason"), List.copyOf(lines), 1));
        }
    }

    private static JsonNode read(String resource) {
        try (InputStream in = MockAbcGateway.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Mock ABC fixture not found on the classpath: " + resource);
            }
            return JSON.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }

    private static boolean contains(String value, String text) {
        return text == null || text.isBlank()
                || (value != null && value.toLowerCase(Locale.ROOT).contains(text.strip().toLowerCase(Locale.ROOT)));
    }

    private static boolean equalsIgnoreCase(String value, String wanted) {
        return wanted == null || wanted.isBlank() || wanted.strip().equalsIgnoreCase(value);
    }

    /** Today as the mock sees it. */
    public LocalDate today() {
        return today;
    }

}
