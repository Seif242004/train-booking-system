package com.trainbooking.assistant.chat.controller;

import com.trainbooking.assistant.chat.service.ChatService;
import com.trainbooking.assistant.common.AssistantLimits;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

@RestController
public class ChatController {
    private static final int BODY_LIMIT = 32 * 1024;
    private final ChatService chat;
    private final AssistantLimits limits;
    private final ObjectMapper json;
    private final java.util.concurrent.ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final java.util.concurrent.ScheduledExecutorService heartbeat = Executors.newScheduledThreadPool(1, Thread.ofVirtual().factory());

    public ChatController(ChatService chat, AssistantLimits limits, ObjectMapper json) {
        this.chat = chat;
        this.limits = limits;
        this.json = json;
    }

    @PreDestroy
    void close() {
        heartbeat.shutdownNow();
        workers.shutdownNow();
    }

    @GetMapping("/assistant/status")
    public ResponseEntity<?> status(@AuthenticationPrincipal Jwt user) {
        if (user.getSubject() == null || user.getSubject().isBlank()) return error(401, "invalid_subject", "Sign in to continue.");
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(Map.of("available", chat.available()));
    }

    @PostMapping(path = "/assistant/chat", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> chat(@AuthenticationPrincipal Jwt user, HttpServletRequest request) throws IOException {
        String subject = user.getSubject();
        if (subject == null || subject.isBlank()) return error(401, "invalid_subject", "Sign in to continue.");
        byte[] bytes = request.getInputStream().readNBytes(BODY_LIMIT + 1);
        if (bytes.length > BODY_LIMIT) return error(413, "input_limit", "The chat request is too long.");
        tools.jackson.databind.JsonNode body;
        try {
            body = json.readTree(bytes);
        } catch (RuntimeException invalid) {
            return error(400, "invalid_input", "Enter a message.");
        }
        if (body == null || !body.isObject() || !body.path("message").isString()
                || !java.util.Set.of("message", "history").containsAll(body.propertyNames())) {
            return error(400, "invalid_input", "Enter a message.");
        }
        String message = body.path("message").asString();
        if (message.isBlank() || message.codePointCount(0, message.length()) > 2_000) {
            return error(400, "invalid_input", "Enter a message up to 2,000 characters.");
        }
        List<String> history = new ArrayList<>();
        if (body.has("history")) {
            var array = body.path("history");
            if (!array.isArray() || array.size() > 6) return error(400, "invalid_history", "Chat history is invalid.");
            for (var item : array) {
                if (!item.isString()) return error(400, "invalid_history", "Chat history is invalid.");
                history.add(item.asString());
            }
        }
        if (!chat.available()) return error(503, "assistant_unavailable", "The assistant is unavailable right now.");
        if (!limits.start(subject)) {
            return ResponseEntity.status(429).header(HttpHeaders.RETRY_AFTER, "60").body(envelope("rate_limit", "Try again later."));
        }
        SseEmitter emitter = new SseEmitter(59_000L);
        AtomicReference<Thread> running = new AtomicReference<>();
        var pulse = heartbeat.scheduleWithFixedDelay(() -> {
            try { emitter.send(SseEmitter.event().comment("heartbeat")); }
            catch (IOException | IllegalStateException disconnected) {
                Thread worker = running.get();
                if (worker != null) worker.interrupt();
            }
        }, 5, 5, TimeUnit.SECONDS);
        Runnable stop = () -> {
            pulse.cancel(false);
            Thread worker = running.get();
            if (worker != null) worker.interrupt();
        };
        emitter.onCompletion(stop);
        emitter.onError(error -> stop.run());
        emitter.onTimeout(stop);
        workers.execute(() -> {
            running.set(Thread.currentThread());
            try {
                emit(emitter, "status", Map.of("state", "working"));
                chat.send(subject, user.getTokenValue(), message, history,
                        new String[]{user.getClaimAsString("name"), user.getClaimAsString("given_name"),
                                user.getClaimAsString("family_name"), user.getClaimAsString("preferred_username")},
                        (type, value) -> emit(emitter, type, value));
                emit(emitter, "done", Map.of());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException disconnected) {
                // The client may already have left. No request payload or exception is logged.
            } finally {
                running.set(null);
                pulse.cancel(false);
                limits.end(subject);
                emitter.complete();
            }
        });
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM)
                .header(HttpHeaders.CACHE_CONTROL, "no-store, no-transform").header("X-Accel-Buffering", "no").body(emitter);
    }

    private static void emit(SseEmitter emitter, String type, Object payload) throws IOException {
        emitter.send(SseEmitter.event().name(type).data(payload, MediaType.APPLICATION_JSON));
    }

    private static Map<String, Object> envelope(String code, String message) {
        return Map.of("error", Map.of("code", code, "message", message));
    }

    private static ResponseEntity<?> error(int status, String code, String message) {
        return ResponseEntity.status(status).body(envelope(code, message));
    }
}
