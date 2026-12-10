package io.github.achulaprasanna.agentic.memory;

/**
 * @param recentTurns      turns shown verbatim to the supervisor ({@code agentic.memory.recent-turns}); older ones are
 *                         folded into the rolling summary
 * @param summaryMaxTokens size the summary is asked to stay within ({@code agentic.memory.summary-max-tokens})
 * @param plannerMaxTokens token window of the supervisor's own planning memory
 *                         ({@code agentic.memory.planner-max-tokens})
 */
public record MemorySettings(int recentTurns, int summaryMaxTokens, int plannerMaxTokens) {

    public static final MemorySettings DEFAULTS = new MemorySettings(6, 400, 2000);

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
    }
}
