package com.trainbooking.assistant.proposal.service;

import com.trainbooking.assistant.proposal.model.PassengerAction;
import com.trainbooking.assistant.tool.service.PassengerGatewayClient;
import com.trainbooking.assistant.tool.service.PassengerTools;
import java.io.IOException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.*;
import tools.jackson.databind.node.ObjectNode;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProposalServiceTest {
    private final ObjectMapper json = new ObjectMapper();
    private final PassengerGatewayClient gateway = mock(PassengerGatewayClient.class);
    private final PassengerTools tools = new PassengerTools(gateway, json);
    private final TestClock clock = new TestClock();
    private final ProposalService service = new ProposalService(gateway, tools, json, clock);
    private static class TestClock extends Clock {
        Instant now = Instant.parse("2027-01-01T10:00:00Z");
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return now; }
    }
    private JsonNode booking(String status, String method) {
        return json.readTree("""
                {"id":41,"status":"%s","paymentMethod":"%s","amount":100,"currency":"EGP",
                "expiresAt":"2027-01-01T10:05:00Z","serverTime":"2027-01-01T10:00:00Z",
                "items":[{"type":"SEAT","seatId":7,"coachId":3,"qty":1}],
                "trip":{"from":{"departureTime":"2027-01-02T10:00:00Z"},"to":{"arrivalTime":"2027-01-02T12:00:00Z"}}}
                """.formatted(status, method));
    }
    private String prepare(String action) throws Exception {
        when(gateway.read("/bookings/41", "bearer")).thenReturn(booking("CONFIRMED", "CARD"));
        return service.prepare("owner", "bearer", action, "{\"bookingId\":41}").path("proposalId").asString();
    }
    @Test void proposalAloneMakesNoWrite() throws Exception {
        prepare("propose_cancel");
        verify(gateway).read("/bookings/41", "bearer");
        verifyNoMoreInteractions(gateway);
    }
    @Test void wrongUserCannotConsumeTheProposal() throws Exception {
        String id = prepare("propose_cancel");
        assertThatThrownBy(() -> service.confirm("other", "other-token", id)).isInstanceOf(ProposalService.Refused.class)
                .satisfies(e -> assertThat(((ProposalService.Refused)e).status).isEqualTo(404));
        when(gateway.execute(eq(PassengerAction.CANCEL), any(), eq("bearer"))).thenReturn(booking("CANCELLED", "CARD"));
        assertThat(service.confirm("owner", "bearer", id).path("outcome").asString()).isEqualTo("completed");
    }
    @Test void expiresAtExactBoundary() throws Exception {
        String id = prepare("propose_cancel");
        clock.now = clock.now.plusSeconds(120);
        assertThatThrownBy(() -> service.confirm("owner", "bearer", id)).isInstanceOf(ProposalService.Refused.class)
                .satisfies(e -> assertThat(((ProposalService.Refused)e).status).isEqualTo(410));
        verify(gateway, never()).execute(any(), any(), any());
    }
    @Test void dismissalAndConfirmationAreSingleUse() throws Exception {
        String id = prepare("propose_cancel");
        service.dismiss("owner", id);
        assertThatThrownBy(() -> service.confirm("owner", "bearer", id)).hasMessage("proposal_used");
        verify(gateway, never()).execute(any(), any(), any());
    }
    @Test void concurrentConfirmationsDispatchAtMostOnce() throws Exception {
        String id = prepare("propose_cancel");
        when(gateway.execute(eq(PassengerAction.CANCEL), any(), eq("bearer"))).thenReturn(booking("CANCELLED", "CARD"));
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) results.add(pool.submit(() -> {
                try { service.confirm("owner", "bearer", id); }
                catch (ProposalService.Refused used) { assertThat(used.code).isEqualTo("proposal_used"); }
                catch (Exception failure) { throw new RuntimeException(failure); }
            }));
            for (var result : results) result.get();
        }
        verify(gateway, times(1)).execute(eq(PassengerAction.CANCEL), any(), eq("bearer"));
    }
    @Test void uncertainWriteCannotBeReplayed() throws Exception {
        String id = prepare("propose_cancel");
        when(gateway.execute(any(), any(), any())).thenThrow(new IOException("timeout"));
        assertThat(service.confirm("owner", "bearer", id).path("outcome").asString()).isEqualTo("unknown");
        assertThatThrownBy(() -> service.confirm("owner", "bearer", id)).hasMessage("proposal_used");
        verify(gateway, times(1)).execute(any(), any(), any());
    }
    @Test void changedAmountConsumesProposalWithoutWrite() throws Exception {
        String id = prepare("propose_cancel");
        var changed = (ObjectNode) booking("CONFIRMED", "CARD");
        changed.put("amount", 200);
        when(gateway.read("/bookings/41", "bearer")).thenReturn(changed);
        assertThatThrownBy(() -> service.confirm("owner", "bearer", id)).hasMessage("proposal_changed");
        verify(gateway, never()).execute(any(), any(), any());
    }
    @Test void deskBookingsAreRefusedBeforeProposal() throws Exception {
        for (String method : List.of("COUNTER", "COMPLIMENTARY")) {
            when(gateway.read("/bookings/41", "bearer")).thenReturn(booking("CONFIRMED", method));
            assertThatThrownBy(() -> service.prepare("owner", "bearer", "propose_cancel", "{\"bookingId\":41}"))
                    .hasMessage("cancel_at_desk");
        }
        verify(gateway, never()).execute(any(), any(), any());
    }
    @Test void emailReportsQueueStateWithoutClaimingDelivery() throws Exception {
        String id = prepare("propose_email_ticket");
        when(gateway.execute(eq(PassengerAction.EMAIL), any(), eq("bearer"))).thenReturn(json.readTree("{\"queued\":false}"));
        assertThat(service.confirm("owner", "bearer", id).path("outcome").asString()).isEqualTo("already_waiting");
    }
    @Test void releaseUsesTheExistingHoldAndKeepsExpiry() throws Exception {
        when(gateway.read("/bookings/41", "bearer")).thenReturn(booking("PENDING_PAYMENT", "CARD"));
        var proposal = service.prepare("owner", "bearer", "propose_release_seat", "{\"bookingId\":41,\"seatId\":7}");
        assertThat(proposal.path("booking").path("holdSeconds").asInt()).isEqualTo(300);
        when(gateway.execute(eq(PassengerAction.RELEASE_SEAT), any(), eq("bearer"))).thenReturn(booking("ABANDONED", "CARD"));
        assertThat(service.confirm("owner", "bearer", proposal.path("proposalId").asString()).path("booking").path("status").asString())
                .isEqualTo("ABANDONED");
    }
    @Test void invalidArgumentsAndPaymentCannotBecomeProposals() {
        for (String args : List.of("{\"bookingId\":41,\"url\":\"/admin\"}", "{\"bookingId\":\"41\"}", "{\"bookingId\":41,\"bookingId\":42}")) {
            assertThatThrownBy(() -> service.prepare("owner", "bearer", "propose_cancel", args)).isInstanceOf(RuntimeException.class);
        }
        assertThatThrownBy(() -> service.prepare("owner", "bearer", "payment", "{}")).hasMessage("unknown_action");
        verifyNoInteractions(gateway);
    }
    @Test void restartRejectsOldCapabilities() throws Exception {
        String id = prepare("propose_cancel");
        var restarted = new ProposalService(gateway, tools, json, clock);
        assertThatThrownBy(() -> restarted.confirm("owner", "bearer", id)).hasMessage("proposal_not_found");
    }
    @Test void expiredHoldAndDepartureCutoffCannotBeBypassed() throws Exception {
        when(gateway.read("/bookings/41", "bearer")).thenReturn(booking("PENDING_PAYMENT", "CARD"));
        clock.now = clock.now.plusSeconds(300);
        assertThatThrownBy(() -> service.prepare("owner", "bearer", "propose_release", "{\"bookingId\":41}")).hasMessage("hold_expired");
        when(gateway.read("/bookings/41", "bearer")).thenReturn(booking("CONFIRMED", "CARD"));
        clock.now = Instant.parse("2027-01-02T10:00:00Z");
        assertThatThrownBy(() -> service.prepare("owner", "bearer", "propose_cancel", "{\"bookingId\":41}")).hasMessage("trip_departed");
    }
    @Test void pickRechecksPriceAndSeatBeforeDispatch() throws Exception {
        String path = "/trips/9/seat-map?from=0&to=2";
        String template = """
                {"tripId":9,"status":"ACTIVE","tripStatus":"OPEN",
                "journey":{"fromStop":0,"toStop":2,"departureTime":"2027-01-02T10:00:00Z"},
                "fares":{"SECOND":%s},"coaches":[{"id":3,"class":"SECOND","seats":[{"id":7,"state":"AVAILABLE"}]}]}
                """;
        when(gateway.read(path, "bearer")).thenReturn(json.readTree(template.formatted(100)));
        var proposal = service.prepare("owner", "bearer", "propose_pick", "{\"tripId\":9,\"fromStop\":0,\"toStop\":2,\"seatId\":7}");
        assertThat(proposal.path("holdSeconds").asInt()).isEqualTo(300);
        when(gateway.read(path, "bearer")).thenReturn(json.readTree(template.formatted(101)));
        assertThatThrownBy(() -> service.confirm("owner", "bearer", proposal.path("proposalId").asString())).hasMessage("proposal_changed");
        verify(gateway, never()).execute(any(), any(), any());
    }

}
