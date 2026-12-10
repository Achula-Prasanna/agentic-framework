package io.github.achulaprasanna.agentic.execution;

/**
 * Limits on how many turns run at once. Over a limit a turn is rejected immediately, never queued.
 *
 * @param maxConcurrentTurns        turns running at once on this server ({@code agentic.execution.max-concurrent-turns})
 * @param maxConcurrentTurnsPerUser turns one user may run at once ({@code agentic.execution.max-concurrent-turns-per-user})
 * @param maxConcurrentSummaries    background summary updates at once ({@code agentic.execution.max-concurrent-summaries});
 *                                  they never take a turn's slot
 */
public record ExecutionSettings(int maxConcurrentTurns, int maxConcurrentTurnsPerUser, int maxConcurrentSummaries) {

    public static final ExecutionSettings DEFAULTS = new ExecutionSettings(32, 3, 2);

    public ExecutionSettings {
        if (maxConcurrentTurns < 1) {
            throw new IllegalArgumentException("agentic.execution.max-concurrent-turns must be >= 1");
        }
        if (maxConcurrentTurnsPerUser < 1) {
            throw new IllegalArgumentException("agentic.execution.max-concurrent-turns-per-user must be >= 1");
        }
        if (maxConcurrentSummaries < 1) {
            throw new IllegalArgumentException("agentic.execution.max-concurrent-summaries must be >= 1");
        }
    }
}
