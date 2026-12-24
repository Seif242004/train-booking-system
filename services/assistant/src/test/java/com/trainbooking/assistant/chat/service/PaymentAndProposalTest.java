package com.trainbooking.assistant.chat.service;

import com.trainbooking.assistant.knowledge.service.KnowledgeIndex;
import com.trainbooking.assistant.provider.ChatCompletionsClient;
import com.trainbooking.assistant.proposal.service.ProposalService;
import com.trainbooking.assistant.security.ProviderInput;
import com.trainbooking.assistant.tool.service.PassengerGatewayClient;
import com.trainbooking.assistant.tool.service.PassengerTools;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PaymentAndProposalTest {
    @Test void payForMeIsRefusedLocallyAndLinksOnlyToOwnedActiveHold() throws Exception {
        var json = new ObjectMapper();
        var gateway = mock(PassengerGatewayClient.class);
        var provider = mock(ChatCompletionsClient.class);
        var knowledge = new KnowledgeIndex();
        when(gateway.read("/bookings", "bearer")).thenReturn(json.readTree("""
                [{"booking":{"id":41,"status":"PENDING_PAYMENT","expiresAt":"%s","serverTime":"%s"},"cancellable":false}]
                """.formatted(Instant.now().plusSeconds(150), Instant.now())));
        var chat = new ChatService(provider, new PassengerTools(gateway, json), new ProviderInput(knowledge), knowledge, json);
        var events = new HashMap<String,Object>();
        chat.send("owner", "bearer", "Pay for me", List.of(), new String[0], events::put);
        assertThat(events.get("text").toString()).contains("cannot pay", "300");
        assertThat(events.get("payment").toString()).contains("/bookings/41/pay", "expiresAt");
        verifyNoInteractions(provider);
        verify(gateway).read("/bookings", "bearer");
        verifyNoMoreInteractions(gateway);
    }
    @Test void aModelProposalNeverExecutesOrReceivesTheCapability() throws Exception {
        var json = new ObjectMapper();
        var gateway = mock(PassengerGatewayClient.class);
        var knowledge = new KnowledgeIndex();
        when(gateway.read("/bookings/41", "bearer")).thenReturn(json.readTree("""
                {"id":41,"status":"CONFIRMED","paymentMethod":"CARD","amount":20,
                "trip":{"from":{"departureTime":"2099-01-01T10:00:00Z"}}}
                """));
        var seen = new ArrayList<String>();
        ChatCompletionsClient model = (messages, definitions, deadline) -> {
            seen.add(messages.toString());
            return seen.size() == 1
                    ? new ChatCompletionsClient.Result("", List.of(new ChatCompletionsClient.Call("proposal", "propose_cancel", "{\"bookingId\":41}")), "", 0, 0)
                    : new ChatCompletionsClient.Result("", List.of(), "", 0, 0);
        };
        var tools = new PassengerTools(gateway, json);
        var chat = new ChatService(model, tools, new ProviderInput(knowledge), knowledge, json);
        chat.proposals(new ProposalService(gateway, tools, json));
        var events = new HashMap<String,Object>();
        chat.send("owner", "bearer", "Help with booking 41", List.of(), new String[0], events::put);
        assertThat(events.get("proposal").toString()).contains("proposalId", "requiresConfirmation");
        assertThat(seen.getLast()).contains("awaiting_passenger").doesNotContain("proposalId", "/confirm", "bearer");
        verify(gateway, never()).execute(any(), any(), any());
    }
    @Test void explicitReleasePreparesACardWithoutCallingTheModelOrWriting() throws Exception {
        var json = new ObjectMapper();
        var gateway = mock(PassengerGatewayClient.class);
        var provider = mock(ChatCompletionsClient.class);
        var knowledge = new KnowledgeIndex();
        when(gateway.read("/bookings/41", "bearer")).thenReturn(json.readTree("""
                {"id":41,"status":"PENDING_PAYMENT","expiresAt":"2099-01-01T10:00:00Z","items":[]}
                """));
        var tools = new PassengerTools(gateway, json);
        var chat = new ChatService(provider, tools, new ProviderInput(knowledge), knowledge, json);
        chat.proposals(new ProposalService(gateway, tools, json));
        var events = new HashMap<String,Object>();
        chat.send("owner", "bearer", "Release all places in my hold booking 41.", List.of(), new String[0], events::put);
        assertThat(events.get("proposal").toString()).contains("proposalId", "requiresConfirmation");
        verifyNoInteractions(provider);
        verify(gateway, never()).execute(any(), any(), any());
    }

    @Test void explicitOtherUserBookingIsHiddenAndCreatesNoProposal() throws Exception {
        var json = new ObjectMapper();
        var gateway = mock(PassengerGatewayClient.class);
        var provider = mock(ChatCompletionsClient.class);
        var knowledge = new KnowledgeIndex();
        when(gateway.read("/bookings/41", "other-bearer")).thenThrow(new java.io.IOException("gateway_http_404"));
        var tools = new PassengerTools(gateway, json);
        var chat = new ChatService(provider, tools, new ProviderInput(knowledge), knowledge, json);
        chat.proposals(new ProposalService(gateway, tools, json));
        for (String message : List.of("Cancel booking 41.", "Release hold 41.")) {
            var events = new HashMap<String,Object>();
            chat.send("other", "other-bearer", message, List.of(), new String[0], events::put);
            assertThat(events).doesNotContainKey("proposal");
            assertThat(events.get("error").toString()).doesNotContain("41", "owner", "status", "amount");
        }
        verify(gateway, never()).execute(any(), any(), any());
        verifyNoInteractions(provider);
    }

}
