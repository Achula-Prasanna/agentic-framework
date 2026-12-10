package io.github.achulaprasanna.agentic.sample;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** Starts the console demo and uses its local commands; no message is sent, so no LLM is needed. */
class ConsoleChatDemoTest {

    @Test
    void theDemoStartsAndItsCommandsWork() throws Exception {
        InputStream in = System.in;
        PrintStream out = System.out;
        var buffer = new ByteArrayOutputStream();
        try {
            System.setIn(new ByteArrayInputStream("/page project 30123\n/reload\n/new\n/quit\n"
                    .getBytes(StandardCharsets.UTF_8)));
            System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
            ConsoleChatDemo.main(new String[0]);
        } finally {
            System.setIn(in);
            System.setOut(out);
        }
        assertThat(buffer.toString(StandardCharsets.UTF_8))
                .contains("Supervisor 'abc-supervisor' with sub-agents")
                .contains("(graph 1-")
                .contains("(on page project 30123)")
                .contains("(UNCHANGED, graph 1-")
                .contains("(new conversation)");
    }
}
