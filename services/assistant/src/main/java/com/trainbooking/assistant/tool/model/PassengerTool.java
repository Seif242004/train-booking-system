package com.trainbooking.assistant.tool.model;

import java.util.Arrays;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

public enum PassengerTool {
    SEARCH_STATIONS("Find station codes by station or city", "query"),
    SEARCH_TRIPS("Find trains by station codes and local ISO date", "from", "to", "date"),
    TRIP_DETAILS("Find stops and times for a trip and journey", "tripId", "fromStop", "toStop"),
    SEAT_MAP("Find seats and standing availability for a journey", "tripId", "fromStop", "toStop"),
    FARE_QUOTE("Quote a class and number of passengers for a journey", "tripId", "fromStop", "toStop", "class", "quantity"),
    MY_BOOKINGS("List my recent bookings"),
    BOOKING_DETAILS("Read one of my bookings", "bookingId"),
    TICKET_LINK("Show the ticket for my confirmed booking", "bookingId"),
    CALENDAR_LINK("Show calendar download for my confirmed booking", "bookingId");

    private static final Set<String> TEXT = Set.of("query", "from", "to", "date", "class");
    private final String description;
    private final String[] fields;

    PassengerTool(String description, String... fields) {
        this.description = description;
        this.fields = fields;
    }

    public String wireName() { return name().toLowerCase(java.util.Locale.ROOT); }
    public Set<String> argumentNames() { return Set.of(fields); }

    public static PassengerTool fromWire(String name) {
        return Arrays.stream(values()).filter(tool -> tool.wireName().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown_tool"));
    }

    public static ArrayNode definitions(ObjectMapper json) {
        ArrayNode tools = json.createArrayNode();
        for (PassengerTool tool : values()) {
            var function = tools.addObject().put("type", "function").putObject("function");
            function.put("name", tool.wireName()).put("description", tool.description);
            var schema = function.putObject("parameters").put("type", "object").put("additionalProperties", false);
            var properties = schema.putObject("properties");
            var required = schema.putArray("required");
            for (String field : tool.fields) {
                var property = properties.putObject(field).put("type", TEXT.contains(field) ? "string" : "integer");
                if (field.equals("class")) property.putArray("enum").add("FIRST").add("SECOND").add("THIRD");
                required.add(field);
            }
        }
        return tools;
    }
}
