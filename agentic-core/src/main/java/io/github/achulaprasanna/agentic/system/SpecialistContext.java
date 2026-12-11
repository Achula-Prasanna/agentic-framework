package io.github.achulaprasanna.agentic.system;

import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.context.UserContext;
import dev.langchain4j.agentic.scope.AgenticScope;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.invocation.LangChain4jManaged;
import dev.langchain4j.model.input.PromptTemplate;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * LangChain4j {@code systemMessageTransformer} for specialists: appends today's date, weekday, time zone and locale of
 * the current user (from the turn's {@link RequestContext}), so a specialist can resolve "last week" without
 * conversation memory. The wording is the {@code specialist-context} prompt file (variables {@code {{today}}},
 * {@code {{weekday}}}, {@code {{timeZone}}}, {@code {{locale}}}, and the ranges {@code {{thisWeek}}},
 * {@code {{lastWeek}}}, {@code {{thisMonth}}}, {@code {{nextMonth}}}). The ranges are plain calendar arithmetic
 * (ISO weeks, Monday to Sunday), given because small models often get it wrong; which range a question means is
 * still the model's call.
 */
public class SpecialistContext implements BiFunction<String, InvocationContext, String> {

    private final PromptTemplate template;
    private final Clock clock;

    public SpecialistContext(String template, Clock clock) {
        this.template = PromptTemplate.from(template);
        this.clock = clock;
    }

    @Override
    public String apply(String systemMessage, InvocationContext invocation) {
        RequestContext request = requestContext(invocation);
        if (request == null) {
            return systemMessage;
        }
        UserContext user = request.user();
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(user.timeZone()));
        LocalDate today = now.toLocalDate();
        LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        YearMonth month = YearMonth.from(today);
        String context = template.apply(Map.of(
                        "today", today.toString(),
                        "weekday", now.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH),
                        "timeZone", user.timeZone().getId(),
                        "locale", user.locale().toLanguageTag(),
                        "thisWeek", monday + " to " + monday.plusDays(6),
                        "lastWeek", monday.minusWeeks(1) + " to " + monday.minusDays(1),
                        "thisMonth", month.toString(),
                        "nextMonth", month.plusMonths(1).toString()))
                .text();
        return (systemMessage == null ? "" : systemMessage + "\n\n") + context;
    }

    private static RequestContext requestContext(InvocationContext invocation) {
        Object scope = invocation == null || invocation.managedParameters() == null
                ? null
                : invocation.managedParameters().get(AgenticScope.class);
        if (!(scope instanceof AgenticScope)) {
            scope = LangChain4jManaged.current(AgenticScope.class);
        }
        return scope instanceof AgenticScope s ? s.readState(RequestContext.SCOPE_KEY, null) : null;
    }
}
