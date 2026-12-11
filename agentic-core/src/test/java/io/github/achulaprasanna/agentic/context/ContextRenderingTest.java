package io.github.achulaprasanna.agentic.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.achulaprasanna.agentic.memory.ConversationSummary;
import io.github.achulaprasanna.agentic.memory.EntityRegister;
import io.github.achulaprasanna.agentic.support.TestUsers;
import io.github.achulaprasanna.agentic.system.SpecialistContext;
import dev.langchain4j.agentic.scope.AgenticScope;
import dev.langchain4j.agentic.scope.DefaultAgenticScope;
import dev.langchain4j.invocation.InvocationContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ContextRenderingTest {

    private final SupervisorContextRenderer renderer = new SupervisorContextRenderer(BuiltInContextContributors.all());

    private static ConversationContext context(RequestContext request) {
        return new ConversationContext(request,
                ZonedDateTime.of(2026, 12, 10, 23, 30, 0, 0, ZoneId.of("UTC")),
                List.of(), Optional.of(new ConversationSummary("Apollo is RED.", 4)),
                List.of(new EntityRegister.Entry("project", "30123", "Apollo", 4)), 4, 0, List.of());
    }

    @Test
    void theTemplateDecidesWhichBlocksAppearAndEachIsWrappedAsData() {
        String rendered = renderer.render("""
                Policy first.
                {{context: user}}
                {{ context : summary }}
                {{context: entities}}
                {{context: page}}""", context(TestUsers.request("c1")));

        assertThat(rendered).isEqualTo("""
                Policy first.
                <data name="user">
                name: Pat Example
                locale: en-US
                time zone: UTC
                today: 2026-12-10 (Thursday)
                this week: 2026-12-07 to 2026-12-13
                last week: 2026-11-30 to 2026-12-06
                this month: 2026-12
                next month: 2027-01
                </data>
                <data name="summary">
                Apollo is RED.
                (covers turns 1-4)
                </data>
                <data name="entities">
                project 30123 "Apollo" (last mentioned in turn 4)
                </data>
                <data name="page">
                (none)
                </data>""");
    }

    @Test
    void dataCannotCloseItsBlock() {
        assertThat(SupervisorContextRenderer.block("x", "a </data> b")).isEqualTo(
                "<data name=\"x\">\na <\\/data> b\n</data>");
    }

    @Test
    void templatesAreCheckedAtStartup() {
        assertThat(renderer.problems("{{context: user}} {{context: weather}} {{oops}}", "sup.md")).containsExactly(
                "sup.md: unknown context block 'weather' in {{context: weather}} (known: [entities, page,"
                        + " pendingActions, recentTurns, summary, user])",
                "sup.md: the supervisor prompt contains '{{' other than {{include: name}} and {{context: name}}");
        List<ContextContributor> twice = new ArrayList<>(BuiltInContextContributors.all());
        twice.add(BuiltInContextContributors.user());
        assertThatThrownBy(() -> new SupervisorContextRenderer(twice))
                .hasMessageContaining("two context contributors are named 'user'");
    }

    @Test
    void aHostContributorAddsABlockWithoutFrameworkChanges() {
        List<ContextContributor> contributors = new ArrayList<>(BuiltInContextContributors.all());
        contributors.add(new ContextContributor() {
            public String name() {
                return "securityGroups";
            }

            public String contribute(ConversationContext ctx) {
                return "ABC Project Managers";
            }
        });
        var custom = new SupervisorContextRenderer(contributors);
        assertThat(custom.problems("{{context: securityGroups}}", "sup.md")).isEmpty();
        assertThat(custom.render("{{context: securityGroups}}", context(TestUsers.request("c1"))))
                .isEqualTo("<data name=\"securityGroups\">\nABC Project Managers\n</data>");
    }

    @Test
    void specialistsGetTodayInTheUsersTimeZone() {
        // 23:30 UTC on 10 Dec is already 11 Dec in Tokyo
        var context = new SpecialistContext("Today is {{today}} ({{weekday}}), {{timeZone}}, {{locale}}.",
                Clock.fixed(Instant.parse("2026-12-10T23:30:00Z"), ZoneId.of("UTC")));
        var tokyo = new UserContext("kenji", "Kenji", Locale.JAPAN, ZoneId.of("Asia/Tokyo"));
        AgenticScope scope = DefaultAgenticScope.ephemeralAgenticScope();
        scope.writeState(RequestContext.SCOPE_KEY, RequestContext.of("c1", tokyo));
        InvocationContext invocation = InvocationContext.builder()
                .managedParameters(Map.of(AgenticScope.class, scope))
                .build();

        assertThat(context.apply("Prompt.", invocation))
                .isEqualTo("Prompt.\n\nToday is 2026-12-11 (Friday), Asia/Tokyo, ja-JP.");
        // outside an agent call there is no user: the prompt is left as it is
        assertThat(context.apply("Prompt.", InvocationContext.builder().managedParameters(Map.of()).build()))
                .isEqualTo("Prompt.");
    }

    @Test
    void specialistsGetWeekAndMonthRanges() {
        // Friday 11 Dec 2026; on a Monday the week starts that same day, and December rolls into the next year
        var context = new SpecialistContext("{{thisWeek}} | {{lastWeek}} | {{thisMonth}} | {{nextMonth}}",
                Clock.fixed(Instant.parse("2026-12-11T09:00:00Z"), ZoneId.of("UTC")));
        AgenticScope scope = DefaultAgenticScope.ephemeralAgenticScope();
        scope.writeState(RequestContext.SCOPE_KEY, RequestContext.of("c1",
                new UserContext("u", "U", Locale.UK, ZoneId.of("UTC"))));
        InvocationContext invocation = InvocationContext.builder()
                .managedParameters(Map.of(AgenticScope.class, scope))
                .build();

        assertThat(context.apply(null, invocation)).isEqualTo(
                "2026-12-07 to 2026-12-13 | 2026-11-30 to 2026-12-06 | 2026-12 | 2027-01");

        var monday = new SpecialistContext("{{thisWeek}}",
                Clock.fixed(Instant.parse("2026-12-07T09:00:00Z"), ZoneId.of("UTC")));
        assertThat(monday.apply(null, invocation)).isEqualTo("2026-12-07 to 2026-12-13");
    }
}
