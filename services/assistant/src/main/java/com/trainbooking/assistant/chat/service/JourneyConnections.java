package com.trainbooking.assistant.chat.service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

final class JourneyConnections {
    private JourneyConnections() {}

    static List<Map<String, JsonNode>> between(JsonNode first, JsonNode second) {
        if (!first.path("to").isString() || !first.path("to").equals(second.path("from"))
                || first.path("from").equals(second.path("to"))) return List.of();
        var connections = new ArrayList<Map<String, JsonNode>>();
        ZoneId railway = ZoneId.of("Africa/Cairo");
        for (JsonNode arrival : first.path("trips")) {
            for (JsonNode departure : second.path("trips")) {
                if (arrival.path("tripId").equals(departure.path("tripId"))) continue;
                try {
                    var in = LocalDateTime.parse(arrival.path("arrivalTime").asString()).atZone(railway);
                    var out = LocalDateTime.parse(departure.path("departureTime").asString()).atZone(railway);
                    if (in.toInstant().isBefore(out.toInstant())) {
                        connections.add(Map.of("first", arrival, "second", departure, "transfer", first.path("to")));
                    }
                } catch (java.time.DateTimeException ignored) {
                    // A timetable without both authoritative timestamps cannot establish a connection.
                }
            }
        }
        return connections.stream().sorted(Comparator.comparing(row -> row.get("second").path("arrivalTime").asString("")))
                .limit(3).toList();
    }
}
