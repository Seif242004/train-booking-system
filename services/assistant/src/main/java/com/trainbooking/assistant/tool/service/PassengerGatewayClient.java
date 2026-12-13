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

    public static class Rejected extends IOException {
        public final int status;
        public final String code;
        Rejected(int status, String code) { super(code); this.status = status; this.code = code; }
    }

    public JsonNode read(String path, String token) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(settings.gateway().resolve(path))
                .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + token)
                .header("Accept", "application/json").GET().build();
        return send(request);
    }

    public JsonNode execute(com.trainbooking.assistant.proposal.model.PassengerAction action,
                            tools.jackson.databind.node.ObjectNode arguments, String token) throws IOException, InterruptedException {
        long id = arguments.path("bookingId").asLong();
        String path = action.pick() ? "/bookings/pick" : "/bookings/" + id + switch (action) {
            case RELEASE_ALL -> "/hold";
            case RELEASE_SEAT, RELEASE_STANDING -> "/release";
            case CANCEL -> "/cancel";
            case EMAIL -> "/resend-ticket";
            default -> throw new IllegalArgumentException("invalid_action");
        };
        var body = arguments.deepCopy();
        body.remove("bookingId");
        var request = HttpRequest.newBuilder(settings.gateway().resolve(path))
                .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + token)
                .header("Accept", "application/json").header("Content-Type", "application/json")
                .method(action == com.trainbooking.assistant.proposal.model.PassengerAction.RELEASE_ALL ? "DELETE" : "POST",
                        HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
        return send(request);
    }

    private JsonNode send(HttpRequest request) throws IOException, InterruptedException {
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
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String code = "booking_rejected";
                try {
                    String provided = json.readTree(response.body()).path("error").path("code").asString("");
                    if (java.util.Set.of("cancel_at_desk", "hold_expired", "payment_in_progress", "already_paid",
                            "seats_unavailable", "trip_departed", "not_cancellable", "not_confirmed",
                            "hold_for_another_journey", "trip_closed", "not_found").contains(provided)) code = provided;
                } catch (RuntimeException invalid) { /* Only known error codes cross the boundary. */ }
                throw new Rejected(response.statusCode() >= 500 ? 503 : response.statusCode(), code);
            }
            return json.readTree(response.body());
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException error) {
            throw new IOException("gateway_unavailable");
        } finally {
            if (!pending.isDone()) pending.cancel(true);
        }
    }
}
