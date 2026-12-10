package io.github.achulaprasanna.agentic.abc.mock;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.TemporalAdjusters;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dates in the mock fixtures, relative to "today" so the fake data always looks current: {@code today},
 * {@code today-90d}, {@code week-1} (Monday of last week), {@code month+1} (next month), or absolute ISO values.
 */
final class RelativeDates {

    private static final Pattern RELATIVE = Pattern.compile("(today|week|month)(?:([+-]\\d+)(d?))?");

    private final LocalDate today;

    RelativeDates(LocalDate today) {
        this.today = today;
    }

    LocalDate date(String value) {
        if (value == null) {
            return null;
        }
        Matcher m = RELATIVE.matcher(value.strip());
        if (!m.matches()) {
            return LocalDate.parse(value.strip());
        }
        int n = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
        return switch (m.group(1)) {
            case "today" -> today.plusDays(n);
            case "week" -> monday(today).plusWeeks(n);
            default -> month(value).atDay(1);
        };
    }

    YearMonth month(String value) {
        Matcher m = RELATIVE.matcher(value.strip());
        if (m.matches() && m.group(1).equals("month")) {
            return YearMonth.from(today).plusMonths(m.group(2) == null ? 0 : Integer.parseInt(m.group(2)));
        }
        if (m.matches()) {
            return YearMonth.from(date(value));
        }
        return YearMonth.parse(value.strip());
    }

    static LocalDate monday(LocalDate date) {
        return date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }
}
