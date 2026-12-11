package io.github.achulaprasanna.agentic.abc.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.abc.mock.MockAbcGateway;
import io.github.achulaprasanna.agentic.abc.mock.MockAbcGatewayTest;
import io.github.achulaprasanna.agentic.support.TestUsers;
import io.github.achulaprasanna.agentic.tool.BeanToolSource;
import io.github.achulaprasanna.agentic.tool.CatalogTool;
import io.github.achulaprasanna.agentic.tool.ToolCatalog;
import io.github.achulaprasanna.agentic.tool.ToolFailure;
import dev.langchain4j.agentic.scope.AgenticScope;
import dev.langchain4j.agentic.scope.DefaultAgenticScope;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class AbcToolsTest {

    private final MockAbcGateway gateway = new MockAbcGateway(
            Clock.fixed(Instant.parse("2026-12-10T09:00:00Z"), ZoneId.of("UTC")));
    private final ProjectTools projects = new ProjectTools(gateway);
    private final TimeTools time = new TimeTools(gateway);
    private final ResourceTools resources = new ResourceTools(gateway);
    private final AgenticScope scope = scopeFor(RequestContext.of("c1", TestUsers.PAT));

    static AgenticScope scopeFor(RequestContext context) {
        AgenticScope scope = DefaultAgenticScope.ephemeralAgenticScope();
        scope.writeState(RequestContext.SCOPE_KEY, context);
        return scope;
    }

    @Test
    void allToolsAreCataloguedWithTheirDomainAndOnlyTheThreeWriteToolsChangeData() {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("projectTools", projects);
        beans.addBean("timeTools", time);
        beans.addBean("resourceTools", resources);
        ToolCatalog catalog = new ToolCatalog(List.of(new BeanToolSource(beans)));

        Map<String, Set<String>> domains = catalog.tools().stream()
                .collect(Collectors.toMap(CatalogTool::name, t -> t.metadata().domains()));
        assertThat(domains).containsOnly(
                Map.entry("abc_search_projects", Set.of("project")),
                Map.entry("abc_get_project", Set.of("project")),
                Map.entry("abc_get_project_tasks", Set.of("project")),
                Map.entry("abc_get_project_health", Set.of("project")),
                Map.entry("abc_search_timesheets", Set.of("timesheet")),
                Map.entry("abc_get_timesheet", Set.of("timesheet")),
                Map.entry("abc_get_missing_timesheets", Set.of("timesheet")),
                Map.entry("abc_search_resources", Set.of("resource")),
                // one tool, two domains: both the resource and the project agent see it
                Map.entry("abc_get_resource_allocation", Set.of("resource", "project")),
                Map.entry("abc_get_overallocated_resources", Set.of("resource")),
                Map.entry("abc_add_timesheet_line", Set.of("timesheet")),
                Map.entry("abc_submit_timesheet", Set.of("timesheet")),
                Map.entry("abc_update_task_progress", Set.of("project")));
        assertThat(catalog.writeTools()).containsExactlyInAnyOrder("abc_add_timesheet_line", "abc_submit_timesheet",
                "abc_update_task_progress");
        assertThat(catalog.tools()).filteredOn(t -> !t.changesData()).hasSize(10).allSatisfy(t -> {
            assertThat(t.metadata().readOnly()).isTrue();
            // the scope is injected by LangChain4j, never an argument the model fills in
            assertThat(t.specification().parameters().properties()).doesNotContainKey("scope");
        });
    }

    @Test
    void resultsAreCompactJsonWithIsoDatesAndNoNulls() {
        String health = projects.getProjectHealth("30123", scope);
        assertThat(health)
                .startsWith("{\"projectId\":\"30123\",\"projectName\":\"Apollo\",\"overall\":\"RED\"")
                .contains("\"asOf\":\"2026-12-08\"");

        String draft = time.getTimesheet("50002", scope);
        assertThat(draft).contains("\"status\":\"DRAFT\"").doesNotContain("null").doesNotContain("submittedOn");
    }

    @Test
    void listsSayWhenThereIsMoreAndHowToGetIt() {
        String first = projects.searchProjects(null, null, 2, null, scope);
        assertThat(first).contains("\"total\":4", "\"returned\":2", "\"truncated\":true", "\"nextCursor\":",
                "cursor=nextCursor");
        String cursor = first.replaceAll(".*\"nextCursor\":\"([^\"]+)\".*", "$1");

        String second = projects.searchProjects(null, null, 2, cursor, scope);
        assertThat(second).contains("\"returned\":2").doesNotContain("truncated").contains("Delta Office Move");

        assertThat(projects.searchProjects("zzz", null, null, null, scope))
                .contains("\"total\":0", "\"message\":\"No project matches");
    }

    @Test
    void ownTimesheetsUseTheUserFromTheRequestContext() {
        String pats = time.searchTimesheets(null, "2026-11-30", null, null, null, null, scope);
        assertThat(pats).contains("\"resourceName\":\"Pat Example\"", "\"status\":\"SUBMITTED\"")
                .doesNotContain("Demo User");
        String demos = time.searchTimesheets(null, "2026-11-30", null, null, null, null,
                scopeFor(RequestContext.of("c2", MockAbcGatewayTest.DEMO)));
        assertThat(demos).contains("\"resourceName\":\"Demo User\"", "\"status\":\"DRAFT\"");
    }

    @Test
    void anEmptyStatusFilteredSearchDoesNotClaimTheWeekWasNeverStarted() {
        // seen with qwen3-8b: status=SUBMITTED found nothing, the answer said "not started" though a draft existed
        var demo = scopeFor(RequestContext.of("c2", MockAbcGatewayTest.DEMO));
        assertThat(time.searchTimesheets(null, "2026-11-30", "2026-12-06", "SUBMITTED", null, null, demo))
                .contains("\"total\":0", "search without status")
                .doesNotContain("has not been started");
        assertThat(time.searchTimesheets(null, "2026-11-30", "2026-12-06", null, null, null, demo))
                .contains("\"status\":\"DRAFT\"");
    }

    @Test
    void badArgumentsAndUnknownIdsAreToolFailuresTheModelCanAct() {
        assertThatThrownBy(() -> projects.getProject("999", scope))
                .isInstanceOfSatisfying(ToolFailure.class, f -> assertThat(f.code()).isEqualTo("not_found"))
                .hasMessageContaining("Use abc_search_projects");
        assertThatThrownBy(() -> time.getMissingTimesheets("last week", null, null, scope))
                .isInstanceOfSatisfying(ToolFailure.class, f -> assertThat(f.code()).isEqualTo("invalid_argument"))
                .hasMessageContaining("ISO date");
        assertThatThrownBy(() -> resources.getOverallocatedResources("2027-01", "2028-06", null, null, scope))
                .hasMessageContaining("at most 12 months");
        assertThatThrownBy(() -> projects.searchProjects(null, null, 500, null, scope))
                .hasMessageContaining("limit must be between 1 and 50");
        assertThatThrownBy(() -> projects.searchProjects(null, null, null, "not-a-cursor", scope))
                .hasMessageContaining("unknown cursor");
        assertThatThrownBy(() -> projects.searchProjects(null, "RED", null, null, scope))
                .isInstanceOfSatisfying(ToolFailure.class, f -> assertThat(f.code()).isEqualTo("invalid_argument"))
                .hasMessageContaining("health values");
    }

    @Test
    void aToolWithoutARequestContextRefusesToRun() {
        assertThatThrownBy(() -> projects.getProject("30123", DefaultAgenticScope.ephemeralAgenticScope()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No RequestContext");
    }
}
