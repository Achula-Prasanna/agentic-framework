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
 */
public record MemorySettings(int recentTurns, int summaryMaxTokens, int plannerMaxTokens, Duration idleTimeout) {

    public static final Duration DEFAULT_IDLE_TIMEOUT = Duration.ofHours(2);
    public static final MemorySettings DEFAULTS = new MemorySettings(6, 400, 2000, DEFAULT_IDLE_TIMEOUT);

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
        if (idleTimeout == null || idleTimeout.isNegative()) {
            throw new IllegalArgumentException("agentic.memory.idle-timeout must be >= 0 (0 = never)");
        }
    }
}
