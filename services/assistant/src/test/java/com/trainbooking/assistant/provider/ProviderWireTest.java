package com.trainbooking.assistant.provider;

import com.trainbooking.assistant.common.AssistantLimits;
import com.trainbooking.assistant.common.AssistantSettings;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

class ProviderWireTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AssistantSettings settings = new AssistantSettings(new MockEnvironment());
    private final HttpChatCompletionsClient client = new HttpChatCompletionsClient(settings, new AssistantLimits(settings), json);

    @Test
    void joinsToolDeltasAndRetainsUsageSeparatelyFromReasoning() throws Exception {
        var result = client.read(stream("""
                data: {"choices":[{"delta":{"reasoning_content":"private","tool_calls":[{"index":0,"id":"call","function":{"name":"my_","arguments":"{"}}]}}]}

                data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"bookings","arguments":"}"}}]},"finish_reason":"tool_calls"}]}

                data: {"choices":[],"usage":{"prompt_tokens":12,"completion_tokens":4}}

                data: [DONE]
                """));
        assertThat(result.calls()).containsExactly(new ChatCompletionsClient.Call("call", "my_bookings", "{}"));
        assertThat(result.content()).isEmpty();
        assertThat(result.reasoning()).isEqualTo("private");
        assertThat(result.inputTokens()).isEqualTo(12);
    }

    @Test
    void incompleteToolStreamCannotDispatch() {
        assertThatThrownBy(() -> client.read(stream("data: {\"choices\":[]}\n")))
                .isInstanceOf(java.io.IOException.class).hasMessage("provider_incomplete_stream");
    }

    @Test
    void nvidiaSettingsStayBounded() {
        var body = json.createObjectNode();
        var configured = new AssistantSettings(new MockEnvironment().withProperty("ASSISTANT_NVIDIA_THINKING", "false")
                .withProperty("ASSISTANT_NVIDIA_REASONING_BUDGET", "16384"));
        NvidiaOptions.apply(body, configured);
        assertThat(body.path("max_tokens").asInt()).isEqualTo(768);
        assertThat(body.path("reasoning_budget").asInt()).isEqualTo(512);
        // Without reported usage every call keeps its worst-case reservation and the daily budget ends after about 29 calls.
        assertThat(body.path("stream_options").path("include_usage").asBoolean(false)).isTrue();
        assertThat(body.path("chat_template_kwargs").path("enable_thinking").asBoolean()).isFalse();
    }

    private static ByteArrayInputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }
}
