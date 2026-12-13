package com.trainbooking.assistant.proposal.service;

import com.trainbooking.assistant.proposal.model.PassengerAction;
import com.trainbooking.assistant.tool.service.PassengerGatewayClient;
import com.trainbooking.assistant.tool.service.PassengerTools;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.node.ObjectNode;

@Service
public class ProposalService {
    public static class Refused extends RuntimeException {
        public final int status;
        public final String code;
        public Refused(int status, String code) { super(code); this.status = status; this.code = code; }
    }
    private static final class Proposal {
        final String owner;
        final PassengerAction action;
        final ObjectNode arguments;
        final JsonNode snapshot;
        final Instant expires;
        boolean used;
        Proposal(String owner, PassengerAction action, ObjectNode arguments, JsonNode snapshot, Instant expires) {
            this.owner = owner; this.action = action; this.arguments = arguments; this.snapshot = snapshot; this.expires = expires;
        }
    }
    private final Map<String, Proposal> proposals = new HashMap<>();
    private final Map<String, ArrayDeque<Instant>> attempts = new HashMap<>();
    private final PassengerGatewayClient gateway;
    private final PassengerTools tools;
    private final ObjectMapper json;
    private final Clock clock;
    private final ObjectMapper parser = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    @org.springframework.beans.factory.annotation.Autowired
    public ProposalService(PassengerGatewayClient gateway, PassengerTools tools, ObjectMapper json) {
        this(gateway, tools, json, Clock.systemUTC());
    }
    public ProposalService(PassengerGatewayClient gateway, PassengerTools tools, ObjectMapper json, Clock clock) {
        this.gateway = gateway; this.tools = tools; this.json = json; this.clock = clock;
    }

    public ObjectNode prepare(String owner, String token, String name, String arguments) throws IOException, InterruptedException {
        PassengerAction action = PassengerAction.of(name);
        if (arguments.length() > 2048) throw new Refused(400, "invalid_arguments");
        JsonNode parsed = parser.readTree(arguments);
        if (!parsed.isObject() || !parsed.propertyNames().equals(action.fields())) throw new Refused(400, "invalid_arguments");
        ObjectNode args = (ObjectNode) parsed;
        for (String field : action.fields()) {
            JsonNode value = args.path(field);
            long min = field.endsWith("Stop") ? 0 : 1;
            long max = field.equals("qty") ? 20 : 999_999_999_999L;
            if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < min || value.asLong() > max) {
                throw new Refused(400, "invalid_arguments");
            }
        }
        if (action.pick() && args.path("fromStop").asLong() >= args.path("toStop").asLong()) throw new Refused(400, "invalid_journey");
        JsonNode snapshot = inspect(action, args, token);
        ObjectNode summary = args.deepCopy().put("action", action.tool());
        if (action.pick()) {
            summary.set("terms", snapshot);
            summary.put("holdSeconds", 300);
        } else {
            summary.set("booking", tools.projectBooking(snapshot));
            if (action == PassengerAction.CANCEL) summary.put("fullRefund", true);
            if (action == PassengerAction.EMAIL) summary.put("recipient", "on_file");
        }
        summary.put("summary", switch (action) {
            case PICK_SEAT -> "Hold seat " + args.path("seatId").asLong() + " on trip " + args.path("tripId").asLong()
                    + ". The first pick starts exactly 300 seconds. Further picks never extend the hold.";
            case PICK_STANDING -> "Hold " + args.path("qty").asLong() + " standing places in coach " + args.path("coachId").asLong()
                    + ". The first pick starts exactly 300 seconds. Further picks never extend the hold.";
            case RELEASE_ALL -> "Release every place in booking " + args.path("bookingId").asLong() + " and end its hold.";
            case RELEASE_SEAT -> "Release seat " + args.path("seatId").asLong() + " from booking " + args.path("bookingId").asLong() + ".";
            case RELEASE_STANDING -> "Release " + args.path("qty").asLong() + " standing places from booking " + args.path("bookingId").asLong() + ".";
            case CANCEL -> "Cancel the whole booking " + args.path("bookingId").asLong() + ". A full card refund will be requested and its status is tracked separately.";
            case EMAIL -> "Queue the ticket email for booking " + args.path("bookingId").asLong() + " to the address on file.";
        });
        String id = UUID.randomUUID().toString();
        Instant expiry = clock.instant().plusSeconds(120);
        synchronized (this) {
            purge();
            long owned = proposals.values().stream().filter(p -> p.owner.equals(owner) && !p.used).count();
            if (owned >= 8 || proposals.size() >= 2000) throw new Refused(429, "proposal_limit");
            proposals.put(id, new Proposal(owner, action, args.deepCopy(), snapshot.deepCopy(), expiry));
        }
        return summary.put("proposalId", id).put("expiresAt", expiry.toString())
                .put("summaryKey", action.tool()).put("requiresConfirmation", true);
    }

    public ObjectNode confirm(String owner, String token, String id) throws IOException, InterruptedException {
        Proposal proposal = claim(owner, id);
        JsonNode current = inspect(proposal.action, proposal.arguments, token);
        if (!stable(proposal.snapshot).equals(stable(current))) throw new Refused(409, "proposal_changed");
        JsonNode reply;
        try {
            reply = gateway.execute(proposal.action, proposal.arguments, token);
        } catch (PassengerGatewayClient.Rejected rejected) {
            throw new Refused(rejected.status, rejected.code);
        } catch (IOException unknown) {
            return json.createObjectNode().put("outcome", "unknown").put("code", "refresh_booking")
                    .put("href", "/bookings");
        }
        if (proposal.action == PassengerAction.EMAIL) {
            if (!reply.path("queued").isBoolean()) return json.createObjectNode().put("outcome", "unknown");
            return json.createObjectNode().put("outcome", reply.path("queued").asBoolean() ? "queued" : "already_waiting");
        }
        if (!reply.path("id").isIntegralNumber()) return json.createObjectNode().put("outcome", "unknown");
        return json.createObjectNode().put("outcome", "completed").set("booking", tools.projectBooking(reply));
    }

    public void dismiss(String owner, String id) { claim(owner, id); }

    private synchronized Proposal claim(String owner, String id) {
        throttle(owner);
        Proposal proposal = proposals.get(id);
        if (proposal == null || !proposal.owner.equals(owner)) throw new Refused(404, "proposal_not_found");
        if (!clock.instant().isBefore(proposal.expires)) {
            proposals.remove(id);
            throw new Refused(410, "proposal_expired");
        }
        if (proposal.used) throw new Refused(409, "proposal_used");
        // Consume before any network I/O, including reads. An uncertain write can never be replayed.
        proposal.used = true;
        org.slf4j.LoggerFactory.getLogger(getClass()).atInfo().addKeyValue("userId", owner)
                .addKeyValue("tool", proposal.action.tool()).log("assistant_proposal_consumed");
        return proposal;
    }

    private void throttle(String owner) {
        Instant cutoff = clock.instant().minusSeconds(60);
        attempts.values().forEach(queue -> { while (!queue.isEmpty() && !queue.peek().isAfter(cutoff)) queue.remove(); });
        attempts.values().removeIf(ArrayDeque::isEmpty);
        if (!attempts.containsKey(owner) && attempts.size() >= 2000) throw new Refused(429, "confirmation_limit");
        var queue = attempts.computeIfAbsent(owner, ignored -> new ArrayDeque<>());
        if (queue.size() >= 10) throw new Refused(429, "confirmation_limit");
        queue.add(clock.instant());
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 10000)
    synchronized void purge() { proposals.values().removeIf(p -> !clock.instant().isBefore(p.expires)); }

    private JsonNode inspect(PassengerAction action, ObjectNode args, String token) throws IOException, InterruptedException {
        if (action.pick()) return pickTerms(action, args, token);
        long id = args.path("bookingId").asLong();
        JsonNode booking = gateway.read("/bookings/" + id, token);
        if (booking.path("id").asLong(-1) != id) throw new Refused(404, "booking_not_found");
        String status = booking.path("status").asString("");
        if (action == PassengerAction.CANCEL || action == PassengerAction.EMAIL) {
            if (!status.equals("CONFIRMED")) throw new Refused(409, "not_confirmed");
            if (action == PassengerAction.CANCEL) {
                String method = booking.path("paymentMethod").asString("CARD");
                if (!method.equals("CARD")) throw new Refused(409, "cancel_at_desk");
                if (!future(booking.path("trip").path("from").path("departureTime").asString(""))) {
                    throw new Refused(409, "trip_departed");
                }
            }
        } else {
            if (!status.equals("PENDING_PAYMENT") || !future(booking.path("expiresAt").asString(""))) throw new Refused(410, "hold_expired");
            if (action != PassengerAction.RELEASE_ALL) {
                boolean found = false;
                for (JsonNode item : booking.path("items")) {
                    if (action == PassengerAction.RELEASE_SEAT && item.path("seatId").equals(args.path("seatId"))) found = true;
                    if (action == PassengerAction.RELEASE_STANDING && item.path("type").asString("").equals("STANDING")
                            && item.path("coachId").equals(args.path("coachId")) && item.path("qty").asLong() >= args.path("qty").asLong()) found = true;
                }
                if (!found) throw new Refused(409, "item_not_held");
            }
        }
        return tools.projectBooking(booking);
    }

    private JsonNode pickTerms(PassengerAction action, ObjectNode args, String token) throws IOException, InterruptedException {
        long trip = args.path("tripId").asLong(), from = args.path("fromStop").asLong(), to = args.path("toStop").asLong();
        JsonNode map = gateway.read("/trips/" + trip + "/seat-map?from=" + from + "&to=" + to, token);
        if (map.path("tripId").asLong(-1) != trip || map.path("journey").path("fromStop").asLong(-1) != from
                || map.path("journey").path("toStop").asLong(-1) != to) throw new Refused(400, "invalid_journey");
        if (!map.path("status").asString("").equals("ACTIVE") || !map.path("tripStatus").asString("").equals("OPEN")
                || !future(map.path("journey").path("departureTime").asString(""))) throw new Refused(409, "trip_closed");
        JsonNode hold = map.path("myHold");
        if (hold.isObject() && (hold.path("fromStop").asLong() != from || hold.path("toStop").asLong() != to
                || !future(hold.path("expiresAt").asString("")))) throw new Refused(409, "hold_changed");
        for (JsonNode coach : map.path("coaches")) {
            String cls = coach.path("class").asString("");
            JsonNode fare = map.path("fares").path(cls);
            if (!fare.isNumber() || fare.decimalValue().signum() < 0) continue;
            ObjectNode terms = args.deepCopy().put("class", cls).put("currency", "EGP")
                    .put("unitPrice", fare.decimalValue());
            // Preserve only code-owned journey fields, never arbitrary catalogue labels or user data.
            terms.set("journey", json.createObjectNode().put("fromStop", from).put("toStop", to)
                    .put("departureTime", map.path("journey").path("departureTime").asString(""))
                    .put("arrivalTime", map.path("journey").path("arrivalTime").asString("")));
            if (hold.isObject()) terms.set("myHold", tools.projectBooking(hold));
            if (action == PassengerAction.PICK_STANDING && coach.path("id").equals(args.path("coachId"))
                    && coach.path("standing").path("remaining").asLong() >= args.path("qty").asLong()) {
                return terms.put("total", fare.decimalValue().multiply(java.math.BigDecimal.valueOf(args.path("qty").asLong())));
            }
            if (action == PassengerAction.PICK_SEAT) {
                for (JsonNode seat : coach.path("seats")) {
                    if (seat.path("id").equals(args.path("seatId")) && seat.path("state").asString("").equals("AVAILABLE")) {
                        return terms.put("total", fare.decimalValue());
                    }
                }
            }
        }
        throw new Refused(409, "seats_unavailable");
    }

    private JsonNode stable(JsonNode node) {
        ObjectNode copy = ((ObjectNode) node).deepCopy();
        copy.remove("serverTime");
        if (copy.path("myHold").isObject()) ((ObjectNode) copy.path("myHold")).remove("serverTime");
        return copy;
    }

    private boolean future(String value) {
        try { return OffsetDateTime.parse(value).toInstant().isAfter(clock.instant()); }
        catch (java.time.DateTimeException ignored) {
            try { return LocalDateTime.parse(value).atZone(ZoneId.of("Africa/Cairo")).toInstant().isAfter(clock.instant()); }
            catch (java.time.DateTimeException invalid) { return false; }
        }
    }
}
