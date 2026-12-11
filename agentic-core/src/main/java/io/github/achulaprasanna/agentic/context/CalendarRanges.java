package io.github.achulaprasanna.agentic.context;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.TemporalAdjusters;

/**
 * This week, last week, this month and next month around a date, as plain text (ISO weeks, Monday to Sunday). Given
 * to the supervisor and the specialists next to today's date because small models often get calendar arithmetic
 * wrong; which range a question means stays the model's call.
 */
public record CalendarRanges(String thisWeek, String lastWeek, String thisMonth, String nextMonth) {

    public static CalendarRanges around(LocalDate today) {
        LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        YearMonth month = YearMonth.from(today);
        return new CalendarRanges(monday + " to " + monday.plusDays(6),
                monday.minusWeeks(1) + " to " + monday.minusDays(1),
                month.toString(), month.plusMonths(1).toString());
    }
}
