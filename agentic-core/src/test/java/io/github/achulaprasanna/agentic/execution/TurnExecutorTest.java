package io.github.achulaprasanna.agentic.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.achulaprasanna.agentic.AssistantReply;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class TurnExecutorTest {

    @Test
    void summariesRunWhileEveryTurnSlotIsTaken() throws Exception {
        try (var executor = new TurnExecutor(new ExecutionSettings(1, 1, 1), null, Clock.systemUTC())) {
            CountDownLatch hold = new CountDownLatch(1);
            TurnHandle turn = executor.start("c1", "pat", Duration.ofSeconds(10), null, t -> {
                try {
                    hold.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return new AssistantReply("ok", List.of(), List.of(), "1-x", List.of());
            });
            assertThatThrownBy(() -> executor.start("c2", "kim", Duration.ofSeconds(10), null, t -> null))
                    .isInstanceOf(TurnRejectedException.class); // the only turn slot is taken

            CountDownLatch summarized = new CountDownLatch(1);
            executor.submitSummary(summarized::countDown);

            assertThat(summarized.await(2, TimeUnit.SECONDS)).as("summary ran").isTrue();
            hold.countDown();
            assertThat(turn.result().get(5, TimeUnit.SECONDS).answer()).isEqualTo("ok");
        }
    }

    @Test
    void aReservedConversationTakesNoTurnUntilReleased() throws Exception {
        try (var executor = new TurnExecutor(ExecutionSettings.DEFAULTS, null, Clock.systemUTC())) {
            assertThat(executor.reserve("c1")).isTrue();
            assertThatThrownBy(() -> executor.start("c1", "pat", Duration.ofSeconds(5), null, t -> null))
                    .isInstanceOfSatisfying(TurnRejectedException.class,
                            e -> assertThat(e.reason()).isEqualTo(TurnRejectedException.Reason.CONVERSATION_BUSY));
            executor.unreserve("c1");
            assertThat(executor.start("c1", "pat", Duration.ofSeconds(5), null,
                    t -> new AssistantReply("ok", List.of(), List.of(), "1-x", List.of())).result().get(5, TimeUnit.SECONDS)
                    .answer()).isEqualTo("ok");
        }
    }
}
