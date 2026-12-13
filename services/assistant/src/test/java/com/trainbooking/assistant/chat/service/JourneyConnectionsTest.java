package com.trainbooking.assistant.chat.service;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;

class JourneyConnectionsTest {
    @Test
    void keepsOnlyChronologicalConnectionsAtTheSameStation() {
        var json = new ObjectMapper();
        var first = json.readTree("""
                {"from":"A1","to":"B1","trips":[{"tripId":9,"arrivalTime":"2027-01-02T00:10:00"}]}
                """);
        var second = json.readTree("""
                {"from":"B1","to":"C1","trips":[
                  {"tripId":10,"departureTime":"2027-01-02T00:09:00","arrivalTime":"2027-01-02T02:00:00"},
                  {"tripId":11,"departureTime":"2027-01-02T00:10:00","arrivalTime":"2027-01-02T02:00:00"},
                  {"tripId":12,"departureTime":"2027-01-02T00:15:00","arrivalTime":"2027-01-02T02:00:00"}
                ]}
                """);
        assertThat(JourneyConnections.between(first, second)).singleElement()
                .satisfies(row -> assertThat(row.get("second").path("tripId").asInt()).isEqualTo(12));
        assertThat(JourneyConnections.between(second, first)).isEmpty();
    }
}
