package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

class ProviderChatStreamTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void forwardsOnlyVisibleTextAndRetainsProviderUsage() throws Exception {
        String stream = """
                : keepalive

                data: {"choices":[{"delta":{"role":"assistant","reasoning_content":"private","content":"你好，"}}]}

                data: {"choices":[{"delta":{"content":"🌱"},
                data: "finish_reason":"stop"}]}

                data: {"choices":[],"usage":{"prompt_tokens":6,"completion_tokens":4,"total_tokens":10}}

                data: [DONE]

                """;
        var parts = new ArrayList<String>();
        var result = ProviderChatStream.read(json, input(stream), parts::add);
        assertThat(parts).containsExactly("你好，", "🌱");
        assertThat(result.at("/choices/0/message/content").asText()).isEqualTo("你好，🌱");
        assertThat(result.at("/usage/total_tokens").asInt()).isEqualTo(10);
    }

    @Test
    void doesNotFinalizeAnInterruptedOrBrokenStream() {
        assertThatThrownBy(() -> ProviderChatStream.read(json,
                input("data: {\"choices\":[{\"delta\":{\"content\":\"未完成\"}}]}\n\n"), delta -> {}))
                .isInstanceOf(ApiException.class).hasMessageContaining("中断");
    }

    private static ByteArrayInputStream input(String stream) {
        return new ByteArrayInputStream(stream.getBytes(StandardCharsets.UTF_8));
    }
}
