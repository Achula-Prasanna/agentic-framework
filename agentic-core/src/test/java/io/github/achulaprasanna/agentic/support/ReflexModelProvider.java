package io.github.achulaprasanna.agentic.support;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import io.github.achulaprasanna.agentic.model.ModelProfile;
import io.github.achulaprasanna.agentic.model.ModelProvider;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code provider: reflex}: a stateless test model, safe for many concurrent turns (unlike a script). The planner
 * calls the {@code echo} agent with the user's message, then answers {@code done: <echo's answer>}; specialists
 * answer with an envelope; the summarizer answers "summary".
 */
public class ReflexModelProvider implements ModelProvider {

    private static final ObjectMapper JSON = JsonMapper.builder().build();
    private static final Pattern PLANNER_INPUT =
            Pattern.compile("The user request is: '(.*)'\\.\\s*The last received response is: '(.*)'\\.", Pattern.DOTALL);

    @Override
    public boolean supports(String providerName) {
        return "reflex".equals(providerName);
    }

    @Override
    public ChatModel create(ModelProfile profile) {
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                return ChatResponse.builder().aiMessage(AiMessage.from(reply(request))).build();
            }
        };
    }

    static String reply(ChatRequest request) {
        String system = request.messages().stream().filter(SystemMessage.class::isInstance)
                .map(m -> ((SystemMessage) m).text()).findFirst().orElse("");
        String user = request.messages().stream().filter(UserMessage.class::isInstance)
                .map(m -> ((UserMessage) m).singleText()).reduce((a, b) -> b).orElse("");
        if (user.startsWith(ScriptedChatModel.SUMMARIZER_MARKER)) {
            return "summary";
        }
        if (!system.contains(ScriptedChatModel.PLANNER_MARKER)) {
            return JSON.writeValueAsString(Map.of("status", "complete", "findings", "ok"));
        }
        Matcher m = PLANNER_INPUT.matcher(user);
        boolean found = m.find();
        String userRequest = found ? m.group(1) : user;
        String last = found ? m.group(2) : "";
        if (last.isEmpty()) {
            return JSON.writeValueAsString(Map.of("agentName", "echo", "arguments", Map.of("task", userRequest)));
        }
        return JSON.writeValueAsString(Map.of("agentName", "done", "arguments", Map.of("response", "done: " + last)));
    }
}
