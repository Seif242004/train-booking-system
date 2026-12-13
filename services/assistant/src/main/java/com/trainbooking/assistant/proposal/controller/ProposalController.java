package com.trainbooking.assistant.proposal.controller;

import com.trainbooking.assistant.proposal.service.ProposalService;
import java.util.Map;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
public class ProposalController {
    private final ProposalService proposals;
    public ProposalController(ProposalService proposals) { this.proposals = proposals; }

    @PostMapping({"/assistant/proposals/confirm", "/assistant/proposals/dismiss"})
    public ResponseEntity<?> respond(@AuthenticationPrincipal Jwt user, @RequestBody JsonNode body,
                                     jakarta.servlet.http.HttpServletRequest request) {
        if (user.getSubject() == null || user.getSubject().isBlank()) return failure(401, "invalid_subject");
        if (!body.isObject() || !body.propertyNames().equals(Set.of("proposalId"))
                || !body.path("proposalId").isString()
                || !body.path("proposalId").asString().matches("[a-f0-9-]{36}")) return failure(400, "invalid_proposal");
        try {
            if (request.getRequestURI().endsWith("/dismiss")) {
                proposals.dismiss(user.getSubject(), body.path("proposalId").asString());
                return ResponseEntity.ok(Map.of("outcome", "dismissed"));
            }
            return ResponseEntity.ok(proposals.confirm(user.getSubject(), user.getTokenValue(), body.path("proposalId").asString()));
        } catch (ProposalService.Refused rejected) {
            return failure(rejected.status, rejected.code);
        } catch (com.trainbooking.assistant.tool.service.PassengerGatewayClient.Rejected rejected) {
            return failure(rejected.status, rejected.code);
        } catch (java.io.IOException unavailable) {
            return failure(503, "booking_unavailable");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return failure(503, "booking_unavailable");
        }
    }
    private static ResponseEntity<?> failure(int status, String code) {
        return ResponseEntity.status(status).body(Map.of("error", Map.of("code", code,
                "message", code.equals("cancel_at_desk") ? "Contact the support desk to cancel this booking."
                        : "Refresh your bookings and try again.")));
    }
}
