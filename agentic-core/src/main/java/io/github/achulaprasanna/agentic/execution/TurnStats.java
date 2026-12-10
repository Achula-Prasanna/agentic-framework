package io.github.achulaprasanna.agentic.execution;

import java.util.Map;

/**
 * A snapshot of turn execution, e.g. for a health endpoint.
 *
 * @param running        turns running now
 * @param runningPerUser turns running now, by user id (users with none are left out)
 * @param rejected       turns rejected since start, by reason
 * @param cancelled      turns cancelled since start
 * @param timedOut       turns stopped by the timeout since start
 * @param completed      turns answered since start
 * @param failed         turns that failed with an error since start
 */
public record TurnStats(
        int running,
        Map<String, Integer> runningPerUser,
        Map<TurnRejectedException.Reason, Long> rejected,
        long cancelled,
        long timedOut,
        long completed,
        long failed) {

    public TurnStats {
        runningPerUser = Map.copyOf(runningPerUser);
        rejected = Map.copyOf(rejected);
    }
}
