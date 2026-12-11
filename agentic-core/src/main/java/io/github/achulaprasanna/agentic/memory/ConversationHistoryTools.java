package io.github.achulaprasanna.agentic.memory;

import io.github.achulaprasanna.agentic.context.RequestContext;
import io.github.achulaprasanna.agentic.tool.ToolFailure;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agentic.scope.AgenticScope;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Recall (L4): read access to the current conversation's transcript, for the {@code conversation-history} agent the
 * supervisor calls when it needs a detail older than its context. Only the conversation of the current turn is
 * reachable. Three tools: an outline of every turn (to find a topic described in other words), a word search, and
 * whole turns by number. The search matches words; meaning-based search is planned with RAG, behind the same tools.
 */
public class ConversationHistoryTools {

    static final int MAX_TURNS_PER_CALL = 10;
    /** Characters of each user message shown in the outline. */
    static final int OUTLINE_MESSAGE_CHARS = 120;

    private final ConversationTranscript transcript;

    public ConversationHistoryTools(ConversationTranscript transcript) {
        this.transcript = transcript;
    }

    @Tool(name = "conversation_outline", value = """
            Lists every turn of this conversation so far, one line each: the turn number and the start of what the \
            user wrote. Use it to find the turns about a topic, then read them with conversation_get_turns.""",
            metadata = """
            {"domainHint": "conversation", "readOnlyHint": true}""")
    public String outline(AgenticScope scope) {
        List<Turn> turns = transcript.turns(conversationId(scope));
        if (turns.isEmpty()) {
            return "This conversation has no earlier turns.";
        }
        return turns.stream()
                .map(t -> "Turn " + t.number() + ": " + shorten(t.userMessage()))
                .collect(Collectors.joining("\n"));
    }

    @Tool(name = "conversation_search", value = """
            Searches the earlier turns of this conversation (what the user asked, what the assistant answered and \
            which ABC items were named) for words of the query. Returns the best matching turns, most relevant \
            first, each with its turn number.""", metadata = """
            {"domainHint": "conversation", "readOnlyHint": true}""")
    public String search(
            @P("words to look for, e.g. a project name, an id or a topic") String query,
            @P(value = "how many turns to return, 1-10, default 5", required = false) Integer limit,
            AgenticScope scope) {
        Set<String> words = words(query);
        if (words.isEmpty()) {
            throw new ToolFailure("invalid_argument", "'query' needs at least one word of two or more characters");
        }
        int max = limit == null ? 5 : Math.max(1, Math.min(MAX_TURNS_PER_CALL, limit));
        List<Turn> turns = transcript.turns(conversationId(scope));
        Map<Turn, Long> scores = new LinkedHashMap<>();
        for (Turn turn : turns) {
            Set<String> turnWords = words(TurnFormat.format(turn));
            long score = words.stream().filter(turnWords::contains).count();
            if (score > 0) {
                scores.put(turn, score);
            }
        }
        List<Turn> best = scores.entrySet().stream()
                .sorted(Map.Entry.<Turn, Long>comparingByValue().reversed()
                        .thenComparing(e -> e.getKey().number(), Comparator.reverseOrder()))
                .limit(max)
                .map(Map.Entry::getKey)
                .toList();
        if (best.isEmpty()) {
            return "No earlier turn of this conversation (" + turns.size() + " turns) mentions: " + String.join(", ",
                    words);
        }
        return TurnFormat.format(best);
    }

    @Tool(name = "conversation_get_turns", value = """
            Returns turns of this conversation by number, from 'from' to 'to' inclusive (at most 10). Turn 1 is \
            the first message of the conversation.""", metadata = """
            {"domainHint": "conversation", "readOnlyHint": true}""")
    public String getTurns(
            @P("first turn number, from 1") Integer from,
            @P("last turn number, inclusive") Integer to,
            AgenticScope scope) {
        List<Turn> turns = transcript.turns(conversationId(scope));
        if (from == null || to == null || from < 1 || to < from) {
            throw new ToolFailure("invalid_argument", "'from' and 'to' must be turn numbers with 1 <= from <= to");
        }
        if (to - from + 1 > MAX_TURNS_PER_CALL) {
            throw new ToolFailure("invalid_argument", "at most " + MAX_TURNS_PER_CALL + " turns per call");
        }
        List<Turn> range = turns.stream().filter(t -> t.number() >= from && t.number() <= to).toList();
        if (range.isEmpty()) {
            throw new ToolFailure("not_found", "this conversation has " + turns.size() + " turns");
        }
        return TurnFormat.format(range);
    }

    private static String shorten(String message) {
        String oneLine = message == null ? "" : message.strip().replaceAll("\\s+", " ");
        return oneLine.length() <= OUTLINE_MESSAGE_CHARS ? oneLine : oneLine.substring(0, OUTLINE_MESSAGE_CHARS) + "...";
    }

    private static String conversationId(AgenticScope scope) {
        return RequestContext.from(scope).conversationId();
    }

    static Set<String> words(String text) {
        if (text == null) {
            return Set.of();
        }
        return Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+"))
                .filter(w -> w.length() >= 2)
                .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
    }
}
