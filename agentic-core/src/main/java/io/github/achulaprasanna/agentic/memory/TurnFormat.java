package io.github.achulaprasanna.agentic.memory;

import io.github.achulaprasanna.agentic.response.SpecialistResponse.EntityRef;
import java.util.List;
import java.util.stream.Collectors;

/** Plain-text form of turns, shared by the recent-turns block, the summarizer and the recall tools. */
public final class TurnFormat {

    private TurnFormat() {}

    public static String format(Turn turn) {
        StringBuilder sb = new StringBuilder()
                .append("Turn ").append(turn.number()).append(" (").append(turn.at()).append(")\n")
                .append("User: ").append(turn.userMessage().strip()).append('\n')
                .append("Assistant: ").append(turn.answer().strip());
        List<EntityRef> entities = turn.entities();
        if (!entities.isEmpty()) {
            sb.append("\nEntities: ").append(entities(entities));
        }
        return sb.toString();
    }

    public static String format(List<Turn> turns) {
        return turns.stream().map(TurnFormat::format).collect(Collectors.joining("\n\n"));
    }

    static String entities(List<EntityRef> entities) {
        return entities.stream()
                .map(e -> e.type() + " " + e.id() + (e.name() == null || e.name().isBlank() ? "" : " (" + e.name() + ")"))
                .distinct()
                .collect(Collectors.joining(", "));
    }
}
