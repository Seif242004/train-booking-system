package com.trainbooking.assistant.provider;

import com.trainbooking.assistant.common.AssistantLimits;
import com.trainbooking.assistant.common.AssistantSettings;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Component
public class HttpChatCompletionsClient implements ChatCompletionsClient {
    private static final int MAX_WIRE_BYTES = 256 * 1024;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final AssistantSettings settings;
    private final AssistantLimits limits;
    private final ObjectMapper json;
    private final java.util.concurrent.ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory());
    private final java.util.concurrent.atomic.AtomicLong cooldown = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicInteger failures = new java.util.concurrent.atomic.AtomicInteger();

    public HttpChatCompletionsClient(AssistantSettings settings, AssistantLimits limits, ObjectMapper json) {
        this.settings = settings;
        this.limits = limits;
        this.json = json;
    }

    @jakarta.annotation.PreDestroy
    void close() { timer.shutdownNow(); }

    @Override
    public boolean available() { return settings.available() && System.currentTimeMillis() >= cooldown.get(); }

    @Override
    public Result complete(ArrayNode messages, ArrayNode tools, Instant deadline) throws IOException, InterruptedException {
        if (!available()) throw new IOException("provider_unavailable");
        ObjectNode body = json.createObjectNode();
        body.put("model", settings.model()).put("stream", true);
        body.set("messages", messages);
        if (!tools.isEmpty()) {
            body.set("tools", tools);
            body.put("tool_choice", "auto");
        }
        if (settings.nvidia()) NvidiaOptions.apply(body, settings);
        else {
            body.put("max_completion_tokens", 768);
            body.putObject("stream_options").put("include_usage", true);
        }
        byte[] bytes = json.writeValueAsBytes(body);
        // Boolean-only egress ledger verifies screening without retaining any prompt or contact value.
        String wire = new String(bytes, StandardCharsets.UTF_8);
        boolean emailDetected = java.util.regex.Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+").matcher(wire).find();
        boolean phoneDetected = java.util.regex.Pattern.compile("(?<![0-9])(?:[0-9][ ()+-]*){10,15}(?![0-9])").matcher(wire).find();
        LoggerFactory.getLogger(getClass()).atInfo().addKeyValue("emailDetected", emailDetected)
                .addKeyValue("phoneDetected", phoneDetected).log("assistant_egress");
        if (bytes.length > 12 * 1024) throw new IOException("provider_input_limit");
        int reserved = bytes.length + 896;
        long day = limits.reserve(reserved);
        if (day < 0) throw new IOException("provider_budget");
        long start = System.nanoTime();
        int status = 0;
        int prompt = 0;
        int output = 0;
        try {
            long remaining = Duration.between(Instant.now(), deadline).toMillis();
            if (remaining <= 0) throw new IOException("deadline");
            HttpRequest request = HttpRequest.newBuilder(URI.create(settings.base() + "/chat/completions"))
                    .timeout(Duration.ofMillis(Math.min(20_000, remaining)))
                    .header("Authorization", "Bearer " + settings.key())
                    .header("Content-Type", "application/json")
                    .header("Accept", "text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(bytes)).build();
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            status = response.statusCode();
            try (InputStream stream = response.body()) {
                if (status == 429) {
                    long delay = response.headers().firstValueAsLong("Retry-After").orElse(15);
                    cooldown.set(System.currentTimeMillis() + 1000 * Math.clamp(delay, 1, 60));
                }
                if (status != 200) throw new IOException("provider_http_" + status);
                remaining = Duration.between(Instant.now(), deadline).toMillis();
                if (remaining <= 0) throw new IOException("deadline");
                var abort = timer.schedule(() -> abort(stream), Math.min(20_000, remaining), TimeUnit.MILLISECONDS);
                try {
                    Result result = read(stream);
                    prompt = result.inputTokens();
                    output = result.outputTokens();
                    if (prompt > 0 && output > 0) limits.reconcile(day, reserved, prompt + output);
                    failures.set(0);
                    return result;
                } finally {
                    abort.cancel(false);
                }
            }
        } catch (IOException | RuntimeException error) {
            if (failures.incrementAndGet() >= 3 && status != 429) {
                cooldown.set(System.currentTimeMillis() + 15_000);
            }
            throw error;
        } finally {
            LoggerFactory.getLogger(getClass()).atInfo().addKeyValue("model", settings.model())
                    .addKeyValue("status", status).addKeyValue("promptTokens", prompt)
                    .addKeyValue("completionTokens", output).addKeyValue("ms", (System.nanoTime() - start) / 1_000_000)
                    .log("assistant_provider");
        }
    }

    private static void abort(InputStream stream) {
        try { stream.close(); } catch (IOException ignored) { /* The reader observes cancellation. */ }
    }

    Result read(InputStream stream) throws IOException {
        // Limit the transport before readLine can allocate space for an oversized event.
        InputStream bounded = new java.io.FilterInputStream(stream) {
            int remaining = MAX_WIRE_BYTES;
            @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                if (remaining <= 0) throw new IOException("provider_wire_limit");
                int count = super.read(buffer, offset, Math.min(length, remaining));
                if (count > 0) remaining -= count;
                return count;
            }
        };
        var reader = new BufferedReader(new InputStreamReader(bounded, StandardCharsets.UTF_8));
        Map<Integer, CallParts> calls = new TreeMap<>();
        StringBuilder content = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        int input = 0;
        int output = 0;
        String finish = "";
        for (String line; (line = reader.readLine()) != null;) {
            if (!line.startsWith("data:")) continue;
            String data = line.substring(5).strip();
            if (data.equals("[DONE]")) {
                if (!finish.equals(calls.isEmpty() ? "stop" : "tool_calls")) throw new IOException("provider_finish");
                var completed = new ArrayList<Call>();
                for (CallParts c : calls.values()) {
                    if (c.id.isEmpty() || c.name.isEmpty() || c.args.isEmpty()) throw new IOException("provider_tool_delta");
                    completed.add(new Call(c.id.toString(), c.name.toString(), c.args.toString()));
                }
                return new Result(content.toString(), completed, reasoning.toString(), input, output);
            }
            JsonNode event = json.readTree(data);
            if (event.hasNonNull("error")) throw new IOException("provider_stream_error");
            if (event.hasNonNull("usage")) {
                input = event.path("usage").path("prompt_tokens").asInt(0);
                output = event.path("usage").path("completion_tokens").asInt(0);
            }
            for (JsonNode choice : event.path("choices")) {
                if (choice.path("finish_reason").isString()) finish = choice.path("finish_reason").asString();
                JsonNode delta = choice.path("delta");
                append(content, delta.path("content").asString(""), 2_000);
                append(reasoning, delta.path("reasoning_content").asString(""), 4_096);
                for (JsonNode tool : delta.path("tool_calls")) {
                    int index = tool.path("index").asInt(-1);
                    if (index < 0 || index >= 2) throw new IOException("provider_tool_limit");
                    CallParts c = calls.computeIfAbsent(index, ignored -> new CallParts());
                    append(c.id, tool.path("id").asString(""), 128);
                    append(c.name, tool.path("function").path("name").asString(""), 80);
                    append(c.args, tool.path("function").path("arguments").asString(""), 2_048);
                }
            }
        }
        throw new IOException("provider_incomplete_stream");
    }

    private static void append(StringBuilder destination, String source, int max) throws IOException {
        if (destination.length() + source.length() > max) throw new IOException("provider_output_limit");
        destination.append(source);
    }

    private static class CallParts {
        final StringBuilder id = new StringBuilder();
        final StringBuilder name = new StringBuilder();
        final StringBuilder args = new StringBuilder();
    }
}
