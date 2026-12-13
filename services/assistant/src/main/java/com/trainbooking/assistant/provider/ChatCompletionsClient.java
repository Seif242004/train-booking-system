package com.trainbooking.assistant.provider;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import tools.jackson.databind.node.ArrayNode;

public interface ChatCompletionsClient {
    record Call(String id, String name, String arguments) {}
    record Result(String content, List<Call> calls, String reasoning, int inputTokens, int outputTokens) {}
    Result complete(ArrayNode messages, ArrayNode tools, Instant deadline) throws IOException, InterruptedException;
    default boolean available() { return true; }
}
