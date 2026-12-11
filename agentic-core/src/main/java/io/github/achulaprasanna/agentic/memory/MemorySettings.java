package io.github.achulaprasanna.agentic.memory;

import java.time.Duration;

/**
 * @param recentTurns      turns shown verbatim to the supervisor ({@code agentic.memory.recent-turns}); older ones are
 *                         folded into the rolling summary
 * @param summaryMaxTokens size the summary is asked to stay within ({@code agentic.memory.summary-max-tokens})
 * @param plannerMaxTokens token window of the supervisor's own planning memory
 *                         ({@code agentic.memory.planner-max-tokens})
 * @param idleTimeout      a conversation without a turn for this long is released from memory
 *                         ({@code agentic.memory.idle-timeout}); {@link Duration#ZERO} keeps conversations until
 *                         {@code AgenticAssistant.endConversation} is called
 * @param summaryWait      how long a turn waits for the previous turn's summary update before going on with the
 *                         previous summary ({@code agentic.memory.summary-wait}); a slow summary model never eats
 *                         the turn's own time
 */
public record MemorySettings(
        int recentTurns, int summaryMaxTokens, int plannerMaxTokens, Duration idleTimeout, Duration summaryWait) {

    public static final Duration DEFAULT_IDLE_TIMEOUT = Duration.ofHours(2);
    public static final Duration DEFAULT_SUMMARY_WAIT = Duration.ofSeconds(10);
    public static final MemorySettings DEFAULTS =
            new MemorySettings(6, 400, 2000, DEFAULT_IDLE_TIMEOUT, DEFAULT_SUMMARY_WAIT);

    public MemorySettings(int recentTurns, int summaryMaxTokens, int plannerMaxTokens, Duration idleTimeout) {
        this(recentTurns, summaryMaxTokens, plannerMaxTokens, idleTimeout, DEFAULT_SUMMARY_WAIT);
    }

    /** With the default idle timeout. */
    public MemorySettings(int recentTurns, int summaryMaxTokens, int plannerMaxTokens) {
        this(recentTurns, summaryMaxTokens, plannerMaxTokens, DEFAULT_IDLE_TIMEOUT);
    }

    public MemorySettings {
        if (recentTurns < 1) {
            throw new IllegalArgumentException("agentic.memory.recent-turns must be >= 1");
        }
        if (summaryMaxTokens < 50) {
            throw new IllegalArgumentException("agentic.memory.summary-max-tokens must be >= 50");
        }
        if (plannerMaxTokens < 200) {
            throw new IllegalArgumentException("agentic.memory.planner-max-tokens must be >= 200");
        }
        if (summaryWait == null || summaryWait.isNegative()) {
            throw new IllegalArgumentException("agentic.memory.summary-wait must be >= 0");
        }
        if (idleTimeout == null || idleTimeout.isNegative()) {
            throw new IllegalArgumentException("agentic.memory.idle-timeout must be >= 0 (0 = never)");
        }
    }
}
