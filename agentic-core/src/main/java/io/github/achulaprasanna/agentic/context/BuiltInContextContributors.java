package io.github.achulaprasanna.agentic.context;

import io.github.achulaprasanna.agentic.memory.EntityRegister;
import io.github.achulaprasanna.agentic.memory.TurnFormat;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * The framework's context blocks: {@code user}, {@code page}, {@code summary}, {@code entities} and
 * {@code recentTurns}. Each states facts only; how they are introduced is up to the supervisor template.
 */
public final class BuiltInContextContributors {

    private BuiltInContextContributors() {}

    public static List<ContextContributor> all() {
        return List.of(user(), page(), summary(), entities(), recentTurns());
    }

    /** Name, locale, time zone and today's date in the user's time zone, so "last week" can be resolved. */
    public static ContextContributor user() {
        return named("user", ctx -> {
            UserContext u = ctx.request().user();
            return "name: " + u.displayName() + "\n"
                    + "locale: " + u.locale().toLanguageTag() + "\n"
                    + "time zone: " + u.timeZone().getId() + "\n"
                    + "today: " + ctx.now().toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE) + " ("
                    + ctx.now().getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + ")";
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

    static String entity(EntityRegister.Entry e) {
        return e.type() + " " + e.id() + (e.name() == null ? "" : " \"" + e.name() + "\"") + " (last mentioned in turn "
                + e.lastTurn() + ")";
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
