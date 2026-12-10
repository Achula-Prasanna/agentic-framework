package io.github.achulaprasanna.agentic.abc.mock;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.achulaprasanna.agentic.context.UserContext;
import io.github.achulaprasanna.agentic.abc.gateway.Page;
import io.github.achulaprasanna.agentic.abc.gateway.PageRequest;
import io.github.achulaprasanna.agentic.abc.gateway.ProjectGateway.ProjectQuery;
import io.github.achulaprasanna.agentic.abc.gateway.ProjectGateway.ProjectSummary;
import io.github.achulaprasanna.agentic.abc.gateway.ResourceGateway.OverallocatedResource;
import io.github.achulaprasanna.agentic.abc.gateway.ResourceGateway.ProjectAllocation;
import io.github.achulaprasanna.agentic.abc.gateway.ResourceGateway.ResourceQuery;
import io.github.achulaprasanna.agentic.abc.gateway.TimeGateway.MissingTimesheet;
import io.github.achulaprasanna.agentic.abc.gateway.TimeGateway.TimesheetQuery;
import io.github.achulaprasanna.agentic.abc.gateway.TimeGateway.TimesheetSummary;
import io.github.achulaprasanna.agentic.support.TestUsers;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.Locale;
import org.junit.jupiter.api.Test;

public class MockAbcGatewayTest {

    /** Thursday 2026-12-10: last week starts Monday 2026-11-30, next month is 2027-01. */
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-10T09:00:00Z"), ZoneId.of("UTC"));
    static final UserContext PAT = TestUsers.PAT;
    public static final UserContext DEMO = new UserContext("demo.user", "Demo User", Locale.US, ZoneId.of("UTC"));

    private final MockAbcGateway gateway = new MockAbcGateway(CLOCK);

    @Test
    void datesAreRelativeToTheClock() {
        var apollo = gateway.getProject(PAT, "30123").orElseThrow();
        assertThat(apollo.finishDate()).isEqualTo(LocalDate.of(2026, 12, 10).plusDays(60));
        assertThat(gateway.getProjectHealth(PAT, "30123").orElseThrow().asOf()).isEqualTo(LocalDate.of(2026, 12, 8));
        assertThat(new RelativeDates(LocalDate.of(2026, 12, 10)).date("week-1")).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThat(new RelativeDates(LocalDate.of(2026, 12, 10)).month("month+1")).isEqualTo(YearMonth.of(2027, 1));
        assertThat(new RelativeDates(LocalDate.of(2026, 12, 10)).date("2026-01-05")).isEqualTo(LocalDate.of(2026, 1, 5));
    }

    @Test
    void searchesProjectsByNameAndPages() {
        assertThat(gateway.searchProjects(PAT, new ProjectQuery("apo", null), PageRequest.first(20)).items())
                .extracting(ProjectSummary::name, ProjectSummary::overallHealth)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("Apollo", "RED"));

        Page<ProjectSummary> first = gateway.searchProjects(PAT, new ProjectQuery(null, null), PageRequest.first(3));
        assertThat(first.total()).isEqualTo(4);
        assertThat(first.items()).hasSize(3);
        assertThat(first.nextCursor()).isNotNull();
        Page<ProjectSummary> second =
                gateway.searchProjects(PAT, new ProjectQuery(null, null), PageRequest.of(3, first.nextCursor()));
        assertThat(second.items()).extracting(ProjectSummary::name).containsExactly("Delta Office Move");
        assertThat(second.nextCursor()).isNull();
    }

    @Test
    void unknownIdsAreEmpty() {
        assertThat(gateway.getProject(PAT, "999")).isEmpty();
        assertThat(gateway.getProjectTasks(PAT, "999", null, PageRequest.first(5))).isEmpty();
        assertThat(gateway.getTimesheet(PAT, "999")).isEmpty();
        assertThat(gateway.getResourceAllocation(PAT, "999", YearMonth.of(2027, 1), YearMonth.of(2027, 1))).isEmpty();
    }

    @Test
    void timesheetQueryWithoutResourceMeansTheUsersOwn() {
        var own = gateway.searchTimesheets(DEMO, new TimesheetQuery(null, null, null, null), PageRequest.first(20));
        assertThat(own.items()).extracting(TimesheetSummary::resourceName).containsOnly("Demo User");
        assertThat(own.items()).extracting(TimesheetSummary::periodStart, TimesheetSummary::status).containsExactly(
                org.assertj.core.groups.Tuple.tuple(LocalDate.of(2026, 11, 30), "DRAFT"),
                org.assertj.core.groups.Tuple.tuple(LocalDate.of(2026, 11, 23), "APPROVED"));
        var pats = gateway.searchTimesheets(PAT, new TimesheetQuery(null, LocalDate.of(2026, 11, 30), null, null),
                PageRequest.first(20));
        assertThat(pats.items()).extracting(TimesheetSummary::status).containsExactly("SUBMITTED");
    }

    @Test
    void missingTimesheetsAreNoneOrDraft() {
        var missing = gateway.getMissingTimesheets(PAT, LocalDate.of(2026, 12, 2), PageRequest.first(20));
        assertThat(missing.items())
                .extracting(MissingTimesheet::resourceName, MissingTimesheet::status, MissingTimesheet::weekStart)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("Demo User", "DRAFT", LocalDate.of(2026, 11, 30)),
                        org.assertj.core.groups.Tuple.tuple("Tom Okafor", "NONE", LocalDate.of(2026, 11, 30)));
        assertThat(gateway.getTimesheet(PAT, "50009").orElseThrow().rejectionReason()).contains("Offline sync");
    }

    @Test
    void overallocationNextMonthNamesTheProjects() {
        YearMonth next = YearMonth.of(2027, 1);
        var over = gateway.getOverallocatedResources(PAT, next, next, PageRequest.first(20));
        assertThat(over.items()).extracting(OverallocatedResource::resourceName)
                .containsExactly("Priya Sharma", "Marco Rossi", "Tom Okafor");
        assertThat(over.items().get(0).projects()).extracting(ProjectAllocation::projectName)
                .containsExactly("Apollo", "Cygnus");
        assertThat(over.items().get(0).allocatedHours()).isEqualTo(190);
        assertThat(gateway.getOverallocatedResources(PAT, YearMonth.of(2027, 2), YearMonth.of(2027, 2),
                        PageRequest.first(20)).total()).isZero();
    }

    @Test
    void searchesResourcesBySkill() {
        assertThat(gateway.searchResources(PAT, new ResourceQuery(null, null, "java"), PageRequest.first(20)).items())
                .extracting(r -> r.name())
                .containsExactly("Demo User", "Marco Rossi");
    }
}
