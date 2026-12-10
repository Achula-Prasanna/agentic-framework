package io.github.achulaprasanna.agentic.memory;

import io.github.achulaprasanna.agentic.response.SpecialistResponse.EntityRef;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The entity register (L3): every ABC item the specialists named in a conversation, built by Java from the envelopes'
 * {@code entities}. No LLM involved. It lets the supervisor resolve "that project" to an id.
 */
public final class EntityRegister {

    /**
     * @param lastTurn the latest turn that mentioned it
     */
    public record Entry(String type, String id, String name, int lastTurn) {}

    private EntityRegister() {}

    /** One entry per (type, id), with the latest name; the most recently mentioned first. */
    public static List<Entry> of(List<Turn> turns) {
        Map<String, Entry> byKey = new LinkedHashMap<>();
        for (Turn turn : turns) {
            for (EntityRef e : turn.entities()) {
                String key = e.type().toLowerCase(Locale.ROOT) + "\u0000" + e.id();
                Entry previous = byKey.get(key);
                String name = e.name() != null && !e.name().isBlank() ? e.name()
                        : previous == null ? null : previous.name();
                byKey.put(key, new Entry(e.type(), e.id(), name, turn.number()));
            }
        }
        return byKey.values().stream()
                .sorted(Comparator.comparingInt(Entry::lastTurn).reversed())
                .toList();
    }
}
