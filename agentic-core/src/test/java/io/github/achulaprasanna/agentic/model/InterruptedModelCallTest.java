package io.github.achulaprasanna.agentic.model;

import static org.assertj.core.api.Assertions.assertThat;

import dev.langchain4j.model.chat.ChatModel;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * What happens to a model call when its thread is interrupted (cancel / timeout of a turn), with LangChain4j's JDK
 * HTTP client: the call ends at once, and the HTTP connection is closed, so the model server can stop working.
 */
class InterruptedModelCallTest {

    @Test
    void interruptingAModelCallEndsItAndClosesTheConnection() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            CountDownLatch requestReceived = new CountDownLatch(1);
            CountDownLatch connectionClosed = new CountDownLatch(1);
            Thread serverThread = new Thread(() -> {
                try (Socket socket = server.accept(); InputStream in = socket.getInputStream()) {
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = in.read(buffer)) >= 0) { // never answers; reads until the client hangs up
                        if (n > 0) {
                            requestReceived.countDown();
                        }
                    }
                    connectionClosed.countDown();
                } catch (Exception e) {
                    connectionClosed.countDown(); // a reset also means the client went away
                }
            }, "slow-model-server");
            serverThread.setDaemon(true);
            serverThread.start();

            ChatModel model = new OpenAiCompatibleModelProvider().create(new ModelProfile("slow",
                    "openai-compatible", "slow-model", "http://127.0.0.1:" + server.getLocalPort() + "/v1", null,
                    Duration.ofSeconds(60), null, null, false, null, null));
            AtomicReference<Throwable> outcome = new AtomicReference<>();
            CountDownLatch callEnded = new CountDownLatch(1);
            Thread caller = new Thread(() -> {
                try {
                    model.chat("hello");
                } catch (Throwable t) {
                    outcome.set(t);
                } finally {
                    callEnded.countDown();
                }
            }, "model-caller");
            caller.start();
            assertThat(requestReceived.await(10, TimeUnit.SECONDS)).as("request reached the server").isTrue();

            caller.interrupt();

            assertThat(callEnded.await(2, TimeUnit.SECONDS)).as("the call ends promptly").isTrue();
            assertThat(outcome.get()).isNotNull();
            assertThat(connectionClosed.await(5, TimeUnit.SECONDS)).as("the HTTP connection is closed").isTrue();
        }
    }
}
