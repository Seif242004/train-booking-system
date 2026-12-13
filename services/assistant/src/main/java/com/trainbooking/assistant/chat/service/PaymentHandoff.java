package com.trainbooking.assistant.chat.service;

import java.time.Instant;
import java.time.OffsetDateTime;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

public final class PaymentHandoff {
    private PaymentHandoff() {}

    public static ObjectNode card(JsonNode booking, ObjectMapper json, String refusal) {
        if (!booking.path("status").asString("").equals("PENDING_PAYMENT")) throw new IllegalArgumentException("hold_expired");
        try {
            if (!OffsetDateTime.parse(booking.path("expiresAt").asString()).toInstant().isAfter(Instant.now())) {
                throw new IllegalArgumentException("hold_expired");
            }
        } catch (java.time.DateTimeException invalid) { throw new IllegalArgumentException("hold_expired"); }
        ObjectNode card = json.createObjectNode().put("bookingId", booking.path("id").asLong())
                .put("href", "/bookings/" + booking.path("id").asLong() + "/pay")
                .put("refusal", refusal).put("holdSeconds", 300);
        card.set("expiresAt", booking.path("expiresAt"));
        card.set("serverTime", booking.path("serverTime"));
        return card;
    }
}
