package io.github.achulaprasanna.agentic.context;

import io.github.achulaprasanna.agentic.action.PendingAction;
import io.github.achulaprasanna.agentic.memory.EntityRegister;
import io.github.achulaprasanna.agentic.memory.TurnFormat;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The framework's context blocks: {@code user}, {@code page}, {@code summary}, {@code entities} and
 * {@code recentTurns}. Each states facts only; how they are introduced is up to the supervisor template.
 */
public final class BuiltInContextContributors {

    private BuiltInContextContributors() {}

    public static List<ContextContributor> all() {
        return List.of(user(), page(), summary(), entities(), recentTurns(), pendingActions());
    }

    /**
     * Name, locale, time zone, today's date in the user's time zone and the {@link CalendarRanges} around it, so
     * "last week" can be resolved.
     */
    public static ContextContributor user() {
        return named("user", ctx -> {
            UserContext u = ctx.request().user();
            CalendarRanges ranges = CalendarRanges.around(ctx.now().toLocalDate());
            return "name: " + u.displayName() + "\n"
                    + "locale: " + u.locale().toLanguageTag() + "\n"
                    + "time zone: " + u.timeZone().getId() + "\n"
                    + "today: " + ctx.now().toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE) + " ("
                    + ctx.now().getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + ")\n"
                    + "this week: " + ranges.thisWeek() + "\n"
                    + "last week: " + ranges.lastWeek() + "\n"
                    + "this month: " + ranges.thisMonth() + "\n"
                    + "next month: " + ranges.nextMonth();
        });
    }

    /** The ABC page the user is on, if known. */
    public static ContextContributor page() {
        return named("page", ctx -> ctx.request().pageContext()
                .map(p -> "entity type: " + p.entityType() + "\nentity id: " + p.entityId())
                .orElse(null));
    }

    public static ContextContributor summary() {
        return named("summary", ctx -> ctx.summary()
                .map(s -> s.text() + "\n(covers turns 1-" + s.throughTurn() + ")")
                .orElse(null));
    }

    /** One line per entity: type, id, name, last turn that mentioned it. */
    public static ContextContributor entities() {
        return named("entities", ctx -> ctx.entities().isEmpty()
                ? null
                : ctx.entities().stream()
                        .map(BuiltInContextContributors::entity)
                        .collect(Collectors.joining("\n")));
    }

    /**
     * The turns not yet in the summary, oldest first, so the newest turn is last. If the budget left older ones out,
     * a line says so (they are still reachable through the recall tools).
     */
    public static ContextContributor recentTurns() {
        return named("recentTurns", ctx -> {
            String omitted = ctx.omittedTurns() == 0 ? "" : "(" + ctx.omittedTurns()
                    + " older turn(s) left out for space; the conversation-history agent can read them)\n\n";
            return ctx.recentTurns().isEmpty() && omitted.isEmpty()
                    ? null
                    : (omitted + TurnFormat.format(ctx.recentTurns())).strip();
        });
    }

    /**
     * The conversation's latest proposed changes and what became of them, one group per change set, newest set first,
     * so the supervisor knows what was done and whether a confirmation is still open. A change is confirmed only with
     * the confirmation button, never in chat.
     */
    public static ContextContributor pendingActions() {
        return named("pendingActions", ctx -> ctx.actions().isEmpty() ? null : changeSets(ctx));
    }

    static String changeSets(ConversationContext ctx) {
        Map<String, List<PendingAction>> bySet = ctx.actions().stream().collect(
                Collectors.groupingBy(PendingAction::changeSetId, LinkedHashMap::new, Collectors.toList()));
        return bySet.values().stream()
                .map(changes -> {
                    List<PendingAction> ordered = changes.stream()
                            .sorted(Comparator.comparingInt(PendingAction::position)).toList();
                    String proposedAt = ordered.get(0).proposedAt().atZone(ctx.now().getZone()).toLocalTime()
                            .withSecond(0).withNano(0).toString();
                    return "Proposed together at " + proposedAt + ":\n" + ordered.stream()
                            .map(a -> "  " + a.position() + ". action " + a.id() + ": " + a.summary()
                                    + " (" + state(a, ctx) + ")")
                            .collect(Collectors.joining("\n"));
                })
                .collect(Collectors.joining("\n"));
    }

    static String state(PendingAction a, ConversationContext ctx) {
        return switch (a.status()) {
            case PROPOSED -> "waiting for the user's confirmation until "
                    + a.expiresAt().atZone(ctx.now().getZone()).toLocalTime().withNano(0);
            case CONFIRMED, EXECUTING -> "confirmed, being carried out";
            case EXECUTED -> "done" + detail(a);
            case FAILED, DENIED, STALE -> "not carried out, " + a.status().name().toLowerCase(Locale.ROOT) + detail(a);
            case CANCELLED -> "cancelled by the user";
            case EXPIRED -> "expired without confirmation";
            case SUPERSEDED -> "replaced by a newer proposal";
            case SKIPPED -> "not run" + detail(a);
            case WITHDRAWN -> "withdrawn: the reply proposing it never reached the user";
        };
    }

    private static String detail(PendingAction a) {
        if (a.outcome() == null || a.outcome().isBlank()) {
            return "";
        }
        String o = a.outcome().strip();
        return ": " + (o.length() > 200 ? o.substring(0, 200) + "…" : o);
    }

    static String entity(EntityRegister.Entry e) {
        return e.describe() + " (last mentioned in turn " + e.lastTurn() + ")";
    }

    private static ContextContributor named(String name, java.util.function.Function<ConversationContext, String> f) {
        return new ContextContributor() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String contribute(ConversationContext context) {
                return f.apply(context);
            }

            @Override
            public String toString() {
                return "built-in context block '" + name + "'";
            }
        };
    }
}
