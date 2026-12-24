package com.trainbooking.assistant.tool.service;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PassengerToolsTest {
    private final ObjectMapper json = new ObjectMapper();
    private final PassengerGatewayClient gateway = mock(PassengerGatewayClient.class);
    private final PassengerTools tools = new PassengerTools(gateway, json);

    @Test
    void rejectsOtherOperationsAndMalformedArgumentsBeforeIo() {
        for (String bad : new String[]{"hold", "payment", "admin_bookings", "http_request"}) {
            assertThatThrownBy(() -> tools.read(bad, "{}", "test-bearer")).isInstanceOf(IllegalArgumentException.class);
        }
        for (String bad : new String[]{"{\"bookingId\":\"../admin\"}", "{\"bookingId\":\"1\"}",
                "{\"bookingId\":1,\"url\":\"/admin\"}", "{\"bookingId\":1,\"bookingId\":2}"}) {
            assertThatThrownBy(() -> tools.read("booking_details", bad, "test-bearer")).isInstanceOf(RuntimeException.class);
        }
        verifyNoInteractions(gateway);
    }

    @Test
    void ticketAndCalendarUseTheOwnerRouteAndStripPrivateFields() throws Exception {
        when(gateway.read("/bookings/41", "test-bearer")).thenReturn(json.readTree("""
                {"id":41,"status":"CONFIRMED","userName":"Private Passenger","trip":{"from":{"departureTime":"2027-01-01T12:00:00"},
                "to":{"arrivalTime":"2027-01-01T13:00:00"}}}
                """));
        var ticket = tools.read("ticket_link", "{\"bookingId\":41}", "test-bearer");
        assertThat(ticket.data().path("href").asString()).isEqualTo("/bookings/41/ticket");
        assertThat(ticket.evidence().toString()).doesNotContain("href", "Private");
        assertThat(tools.read("calendar_link", "{\"bookingId\":41}", "test-bearer").type()).isEqualTo("calendar");
        verify(gateway, times(2)).read("/bookings/41", "test-bearer");
        verifyNoMoreInteractions(gateway);
    }

    @Test
    void oneRequestReusesStationCatalogueAcrossLookupsAndSearch() throws Exception {
        when(gateway.read("/stations", "test-bearer")).thenReturn(json.readTree(
                "[{\"code\":\"CAI\",\"name\":\"Cairo\",\"city\":\"Cairo\"},{\"code\":\"ALX\",\"name\":\"Alexandria\",\"city\":\"Alexandria\"}]"));
        when(gateway.read("/trips?from=CAI&to=ALX&date=2027-01-01", "test-bearer"))
                .thenReturn(json.readTree("{\"trips\":[]}"));
        var request = tools.request("test-bearer");
        request.stationMentions("train from Cairo to Alexandria");
        request.read("search_stations", "{\"query\":\"Cairo\"}");
        request.read("search_stations", "{\"query\":\"Alexandria\"}");
        request.read("search_trips", "{\"from\":\"CAI\",\"to\":\"ALX\",\"date\":\"2027-01-01\"}");
        verify(gateway, times(1)).read("/stations", "test-bearer");
        verify(gateway, times(1)).read("/trips?from=CAI&to=ALX&date=2027-01-01", "test-bearer");
    }

    @Test
    void arabicStationNamesResolveToTheirCodes() throws Exception {
        when(gateway.read("/stations", "test-bearer")).thenReturn(json.readTree("""
                [{"code":"CAI","name":"Cairo (Ramses)","city":"Cairo"},{"code":"ASW","name":"Aswan","city":"Aswan"}]
                """));
        var request = tools.request("test-bearer");
        assertThat(request.stationMentions("قطارات من القاهرة إلى أسوان").evidence().toString())
                .isEqualTo("[{\"code\":\"CAI\"},{\"code\":\"ASW\"}]");
        assertThat(request.read("search_stations", "{\"query\":\"القاهرة\"}").evidence().toString())
                .isEqualTo("[{\"code\":\"CAI\"}]");
        // Prefixes joined to the name and other spellings of the same letters.
        assertThat(request.stationMentions("رحلة لاسوان من القاهره").evidence().toString()).isEqualTo("[{\"code\":\"ASW\"},{\"code\":\"CAI\"}]");
        assertThat(request.stationMentions("أريد أقصر رحلة").evidence()).isEmpty();
    }

    @Test
    void noTicketAdminFallbackWhenOwnershipFails() throws Exception {
        when(gateway.read("/bookings/41", "test-bearer")).thenThrow(new IOException("gateway_http_404"));
        assertThatThrownBy(() -> tools.read("ticket_link", "{\"bookingId\":41}", "test-bearer")).isInstanceOf(IOException.class);
        verify(gateway).read("/bookings/41", "test-bearer");
        verifyNoMoreInteractions(gateway);
    }

    @Test
    void fareAndHoldClockComeFromTheJourneyResponse() throws Exception {
        when(gateway.read("/trips/9/seat-map?from=0&to=2", "test-bearer")).thenReturn(json.readTree("""
                {"tripId":9,"journey":{"fromStop":0,"toStop":2},"fares":{"SECOND":70.25},
                "myHold":{"id":13,"status":"PENDING_PAYMENT","expiresAt":"2027-01-01T12:00:00Z"}}
                """));
        var quote = tools.read("fare_quote",
                "{\"tripId\":9,\"fromStop\":0,\"toStop\":2,\"class\":\"SECOND\",\"quantity\":2}", "test-bearer");
        assertThat(quote.data().path("total").decimalValue()).isEqualByComparingTo("140.50");
        var map = tools.read("seat_map", "{\"tripId\":9,\"fromStop\":0,\"toStop\":2}", "test-bearer");
        assertThat(map.data().path("myHold").path("holdSeconds").asInt()).isEqualTo(300);
    }
}
