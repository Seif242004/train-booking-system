package com.trainbooking.assistant.tool.service;

import com.trainbooking.assistant.common.AssistantSettings;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class PassengerGatewayClient {
    private static final int MAX_BYTES = 512 * 1024;
    // The Gateway reserves HTTP upgrades for its WebSocket endpoint.
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final AssistantSettings settings;
    private final ObjectMapper json;

    public PassengerGatewayClient(AssistantSettings settings, ObjectMapper json) {
        this.settings = settings;
        this.json = json;
    }

    public JsonNode read(String path, String token) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(settings.gateway().resolve(path))
                .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + token)
                .header("Accept", "application/json").GET().build();
        // Complete the future only after the body finishes, including for a stalled response.
        var pending = http.sendAsync(request, info -> new java.net.http.HttpResponse.BodySubscriber<byte[]>() {
            private final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            private final java.util.concurrent.CompletableFuture<byte[]> result = new java.util.concurrent.CompletableFuture<>();
            private java.util.concurrent.Flow.Subscription subscription;

            @Override public java.util.concurrent.CompletionStage<byte[]> getBody() { return result; }
            @Override public void onSubscribe(java.util.concurrent.Flow.Subscription next) {
                subscription = next;
                next.request(1);
            }
            @Override public void onNext(java.util.List<java.nio.ByteBuffer> buffers) {
                for (var buffer : buffers) {
                    if (buffer.remaining() > MAX_BYTES - bytes.size()) {
                        subscription.cancel();
                        result.completeExceptionally(new IOException("gateway_body_limit"));
                        return;
                    }
                    byte[] chunk = new byte[buffer.remaining()];
                    buffer.get(chunk);
                    bytes.writeBytes(chunk);
                }
                subscription.request(1);
            }
            @Override public void onError(Throwable error) { result.completeExceptionally(error); }
            @Override public void onComplete() { result.complete(bytes.toByteArray()); }
        });
        try {
            var response = pending.get(5, TimeUnit.SECONDS);
            if (response.statusCode() != 200) throw new IOException("gateway_http_" + response.statusCode());
            return json.readTree(response.body());
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException error) {
            throw new IOException("gateway_unavailable");
        } finally {
            if (!pending.isDone()) pending.cancel(true);
        }
    }
}
