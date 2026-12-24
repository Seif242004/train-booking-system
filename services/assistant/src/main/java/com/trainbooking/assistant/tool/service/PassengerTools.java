package com.trainbooking.assistant.tool.service;

import com.trainbooking.assistant.tool.model.PassengerTool;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Component
public class PassengerTools {
    public record Card(String type, JsonNode data, JsonNode evidence) {}
    private static final Set<String> CLASSES = Set.of("FIRST", "SECOND", "THIRD");
    private static final Set<String> STATES = Set.of("AVAILABLE", "HELD", "BOOKED", "OPEN", "CANCELLING",
            "CANCELLED", "ACTIVE", "PENDING_PAYMENT", "CONFIRMED", "ABANDONED", "EXPIRED", "CARD", "COUNTER",
            "COMPLIMENTARY", "NONE", "REFUND_PENDING", "REFUNDED", "REFUND_FAILED", "MANUAL_REFUND_DUE",
            "REFUNDED_AT_COUNTER", "NOT_APPLICABLE", "SEAT", "STANDING", "EGP", "FIRST", "SECOND", "THIRD");
    /** Arabic station names (locale.properties) and what they are called in the catalogue, which is in English. */
    private static final Map<Pattern, String> ARABIC_NAMES = arabicNames();
    private final ObjectMapper parser = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final PassengerGatewayClient gateway;
    private final ObjectMapper json;

    public PassengerTools(PassengerGatewayClient gateway, ObjectMapper json) {
        this.gateway = gateway;
        this.json = json;
    }

    public final class RequestContext {
        private JsonNode stations;
        private final String bearer;
        private RequestContext(String bearer) { this.bearer = bearer; }
        private JsonNode catalogue() throws IOException, InterruptedException {
            if (stations == null) stations = PassengerTools.this.catalogue(bearer);
            return stations;
        }
        public Card read(String operation, String arguments) throws IOException, InterruptedException {
            return PassengerTools.this.read(operation, arguments, bearer, this);
        }
        public Card stationMentions(String message) throws IOException, InterruptedException {
            return PassengerTools.this.stationMentions(message, this);
        }
    }

    public RequestContext request(String bearer) { return new RequestContext(bearer); }

    public Card read(String operation, String arguments, String bearer) throws IOException, InterruptedException {
        return request(bearer).read(operation, arguments);
    }

    private Card read(String operation, String arguments, String bearer, RequestContext context) throws IOException, InterruptedException {
        PassengerTool tool = PassengerTool.fromWire(operation);
        if (arguments.length() > 2_048) throw invalid();
        JsonNode args = parser.readTree(arguments);
        if (!args.isObject() || !args.propertyNames().equals(tool.argumentNames())) throw invalid();
        return switch (tool) {
            case SEARCH_STATIONS -> stations(args, context);
            case SEARCH_TRIPS -> trips(args, bearer, context);
            case TRIP_DETAILS, SEAT_MAP, FARE_QUOTE -> journey(tool, args, bearer);
            case MY_BOOKINGS -> bookings(bearer);
            case BOOKING_DETAILS, TICKET_LINK, CALENDAR_LINK -> booking(tool, args, bearer);
        };
    }

    private Card stations(JsonNode args, RequestContext context) throws IOException, InterruptedException {
        String query = text(args, "query", "[\\p{L}\\p{M}0-9 .'-]{1,80}").toLowerCase(Locale.ROOT);
        if (query.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.ARABIC)) return stationMentions(query, context);
        return stations(query, context.catalogue());
    }

    // Detect exact station/city mentions locally. Only the validated station codes enter the provider context.
    private Card stationMentions(String message, RequestContext context) throws IOException, InterruptedException {
        String input = catalogueNames(message).toLowerCase(Locale.ROOT);
        var mentions = new java.util.TreeMap<Integer, java.util.List<JsonNode>>();
        for (JsonNode source : context.catalogue()) {
            for (String field : new String[]{"code", "name", "city"}) {
                String term = source.path(field).asString("").toLowerCase(Locale.ROOT);
                var match = java.util.regex.Pattern.compile(
                        "(?<![\\p{L}\\p{N}])" + java.util.regex.Pattern.quote(term) + "(?![\\p{L}\\p{N}])").matcher(input);
                if (term.length() >= 2 && match.find()) {
                    mentions.computeIfAbsent(match.start(), ignored -> new java.util.ArrayList<>()).add(source);
                    break;
                }
            }
        }
        ArrayNode matched = json.createArrayNode();
        mentions.values().forEach(list -> list.forEach(matched::add));
        return stations("", matched);
    }

    private static Map<Pattern, String> arabicNames() {
        var copy = new Properties();
        try (var in = new ClassPathResource("knowledge/locale.properties").getInputStream()) {
            copy.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException missing) {
            throw new UncheckedIOException(missing);
        }
        var names = new LinkedHashMap<Pattern, String>();
        for (String pair : copy.getProperty("stations.ar").split(";")) {
            String[] parts = pair.strip().split("=");
            // "and", "to", "in" and the article are written as one word with the name.
            names.put(Pattern.compile("(?<!\\p{L})[\u0648\u0641]?(?:\u0644\u0644|[\u0628\u0644\u0643]?(?:\u0627\u0644)?)(?:" + parts[0] + ")(?!\\p{L})"), parts[1]);
        }
        return names;
    }

    // Replaces the names in place, so the order of the stations in the sentence is kept.
    private static String catalogueNames(String message) {
        String text = message.replaceAll("[\\u064B-\\u0652\\u0640]", "").replaceAll("[\u0623\u0625\u0622]", "\u0627").replace('\u0629', '\u0647').replace('\u0649', '\u064a');
        for (var name : ARABIC_NAMES.entrySet()) text = name.getKey().matcher(text).replaceAll(name.getValue());
        return text;
    }

    private Card stations(String query, JsonNode sourceList) {
        ArrayNode rows = json.createArrayNode();
        ArrayNode evidence = json.createArrayNode();
        int count = 0;
        for (JsonNode station : sourceList) {
            String code = station.path("code").asString("");
            if (!code.matches("[A-Za-z0-9]{2,10}")) continue;
            String name = label(station, "name");
            String city = label(station, "city");
            if (!(code + " " + name + " " + city).toLowerCase(Locale.ROOT).contains(query)) continue;
            if (++count > 5) break;
            rows.addObject().put("code", code).put("name", name).put("city", city);
            evidence.addObject().put("code", code);
        }
        return new Card("stations", json.createObjectNode().set("stations", rows)
                .put("truncated", count > 5), evidence);
    }

    private JsonNode catalogue(String bearer) throws IOException, InterruptedException {
        JsonNode result = gateway.read("/stations", bearer);
        if (!result.isArray()) throw new IOException("gateway_shape");
        return result;
    }

    private Card trips(JsonNode args, String bearer, RequestContext context) throws IOException, InterruptedException {
        String from = text(args, "from", "[A-Za-z0-9]{2,10}").toUpperCase(Locale.ROOT);
        String to = text(args, "to", "[A-Za-z0-9]{2,10}").toUpperCase(Locale.ROOT);
        String date = text(args, "date", "[0-9]{4}-[0-9]{2}-[0-9]{2}");
        try { LocalDate.parse(date); } catch (java.time.DateTimeException error) { throw invalid(); }
        if (from.equals(to)) throw invalid();
        Set<String> codes = new HashSet<>();
        for (JsonNode station : context.catalogue()) codes.add(station.path("code").asString("").toUpperCase(Locale.ROOT));
        if (!codes.contains(from) || !codes.contains(to)) throw invalid();
        JsonNode result = gateway.read("/trips?from=" + from + "&to=" + to + "&date=" + date, bearer);
        if (!result.path("trips").isArray()) throw new IOException("gateway_shape");
        ArrayNode rows = json.createArrayNode();
        for (JsonNode trip : result.path("trips")) {
            if (rows.size() == 5) break;
            var row = copy(trip, "tripId", "fromStopIndex", "toStopIndex", "departureTime", "arrivalTime", "departureDate");
            if (!row.has("tripId") || !row.has("fromStopIndex") || !row.has("toStopIndex")) continue;
            row.put("href", seats(row.path("tripId").asLong(), row.path("fromStopIndex").asLong(), row.path("toStopIndex").asLong()));
            if (trip.path("availability").isObject()) row.set("availability", availability(trip.path("availability")));
            else row.putNull("availability");
            row.set("fares", projectedRows(trip.path("fares"), 3, "class", "amount", "price", "currency"));
            row.set("stops", projectedRows(trip.path("stops"), 20, "stopIndex", "arrivalTime", "departureTime"));
            row.put("trainName", label(trip, "trainName")).put("trainNumber", label(trip, "trainNumber"));
            rows.add(row);
        }
        ObjectNode card = copy(result, "nextAvailableDate").put("from", from).put("to", to).put("date", date)
                .put("truncated", result.path("trips").size() > 5);
        card.set("trips", rows);
        // The stops are for the passenger's card only: on a long route they alone take the model's input over its limit.
        Card full = card("trip", card);
        full.evidence().path("trips").forEach(row -> ((ObjectNode) row).remove("stops"));
        return full;
    }

    private Card journey(PassengerTool tool, JsonNode args, String bearer) throws IOException, InterruptedException {
        long id = number(args, "tripId", 1, 999_999_999_999L);
        long from = number(args, "fromStop", 0, Integer.MAX_VALUE);
        long to = number(args, "toStop", from + 1, Integer.MAX_VALUE);
        String cls = tool == PassengerTool.FARE_QUOTE ? text(args, "class", "FIRST|SECOND|THIRD") : "";
        long quantity = tool == PassengerTool.FARE_QUOTE ? number(args, "quantity", 1, 20) : 1;
        JsonNode map = gateway.read("/trips/" + id + "/seat-map?from=" + from + "&to=" + to, bearer);
        if (map.path("tripId").asLong(-1) != id || map.path("journey").path("fromStop").asLong(-1) != from
                || map.path("journey").path("toStop").asLong(-1) != to) throw new IOException("gateway_shape");
        var data = copy(map, "tripId", "status", "tripStatus", "departureDate").put("href", seats(id, from, to));
        data.set("journey", copy(map.path("journey"), "fromStop", "toStop", "departureTime", "arrivalTime"));
        if (tool == PassengerTool.FARE_QUOTE) {
            JsonNode fare = map.path("fares").path(cls);
            data.put("class", cls).put("quantity", quantity).put("currency", "EGP");
            if (fare.isNumber() && fare.decimalValue().signum() >= 0) {
                data.put("unitPrice", fare.decimalValue()).put("total", fare.decimalValue().multiply(BigDecimal.valueOf(quantity)));
            }
            return card("fare", data);
        }
        data.set("fares", byClass(map.path("fares")));
        data.set("summary", availability(map.path("summary")));
        data.set("stops", projectedRows(map.path("stops"), 20, "stopIndex", "arrivalTime", "departureTime"));
        if (tool == PassengerTool.SEAT_MAP) {
            ArrayNode coaches = data.putArray("coaches");
            int seatsLeft = 20;
            for (JsonNode coach : map.path("coaches")) {
                if (coaches.size() == 10) break;
                ObjectNode row = copy(coach, "id", "class", "position");
                ArrayNode seats = projectedRows(coach.path("seats"), seatsLeft, "id", "class", "state", "row");
                for (int i = 0; i < seats.size(); i++) {
                    ((ObjectNode) seats.get(i)).put("seatNumber", label(coach.path("seats").get(i), "seatNumber"));
                }
                row.put("code", label(coach, "code"));
                row.put("truncated", coach.path("seats").size() > seats.size());
                row.set("seats", seats);
                row.set("standing", copy(coach.path("standing"), "capacity", "remaining"));
                seatsLeft -= seats.size();
                coaches.add(row);
            }
        }
        if (map.path("myHold").isObject()) data.set("myHold", projectBooking(map.path("myHold")));
        return card(tool == PassengerTool.SEAT_MAP ? "seat_map" : "trip", data);
    }

    private Card bookings(String bearer) throws IOException, InterruptedException {
        JsonNode list = gateway.read("/bookings", bearer);
        if (!list.isArray()) throw new IOException("gateway_shape");
        ObjectNode data = json.createObjectNode().put("truncated", list.size() > 5);
        ArrayNode rows = data.putArray("bookings");
        for (JsonNode entry : list) {
            if (rows.size() == 5) break;
            if (entry.path("booking").isObject()) rows.add(projectBooking(entry.path("booking"))
                    .put("cancellable", entry.path("cancellable").asBoolean(false)));
        }
        return card("booking", data);
    }

    private Card booking(PassengerTool tool, JsonNode args, String bearer) throws IOException, InterruptedException {
        long id = number(args, "bookingId", 1, 999_999_999_999L);
        JsonNode raw = gateway.read("/bookings/" + id, bearer);
        if (raw.path("id").asLong(-1) != id) throw new IOException("gateway_shape");
        ObjectNode data = projectBooking(raw);
        if (tool == PassengerTool.BOOKING_DETAILS) return card("booking", data);
        if (!data.path("status").asString("").equals("CONFIRMED")) throw new IOException("not_confirmed");
        if (tool == PassengerTool.CALENDAR_LINK) {
            if (!data.path("trip").path("from").hasNonNull("departureTime")
                    || !data.path("trip").path("to").hasNonNull("arrivalTime")) throw new IOException("calendar_unavailable");
            return card("calendar", json.createObjectNode().put("bookingId", id));
        }
        return card("ticket", json.createObjectNode().put("bookingId", id).put("href", "/bookings/" + id + "/ticket"));
    }

    public ObjectNode projectBooking(JsonNode booking) {
        ObjectNode out = copy(booking, "id", "status", "refundStatus", "tripId", "fromStop", "toStop", "amount", "currency",
                "expiresAt", "serverTime", "paymentMethod");
        if ("PENDING_PAYMENT".equals(out.path("status").asString(""))) out.put("holdSeconds", 300);
        out.set("items", projectedRows(booking.path("items"), 20, "type", "seatId", "coachId", "coachClass", "qty", "price"));
        ObjectNode trip = copy(booking.path("trip"), "departureDate");
        trip.set("from", copy(booking.path("trip").path("from"), "stopIndex", "departureTime"));
        trip.set("to", copy(booking.path("trip").path("to"), "stopIndex", "arrivalTime"));
        out.set("trip", trip);
        return out;
    }

    private ObjectNode availability(JsonNode source) {
        ObjectNode data = json.createObjectNode();
        data.set("seatsLeft", byClass(source.path("seatsLeft")));
        data.set("standingLeft", byClass(source.path("standingLeft")));
        return data;
    }

    private ObjectNode byClass(JsonNode source) {
        return copy(source, CLASSES.toArray(String[]::new));
    }

    private ArrayNode projectedRows(JsonNode rows, int max, String... fields) {
        ArrayNode out = json.createArrayNode();
        for (JsonNode row : rows) {
            if (out.size() >= max) break;
            out.add(copy(row, fields));
        }
        return out;
    }

    private ObjectNode copy(JsonNode source, String... fields) {
        ObjectNode result = json.createObjectNode();
        for (String field : fields) {
            JsonNode value = source.get(field);
            if (value == null) continue;
            if (value.isNumber() || value.isBoolean() || value.isNull()
                    || value.isString() && (STATES.contains(value.asString()) || time(value.asString()))) {
                result.set(field, value);
            }
        }
        return result;
    }

    private static boolean time(String value) {
        return value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}(?:T[0-9]{2}:[0-9]{2}(?::[0-9]{2}(?:\\.[0-9]{1,9})?)?(?:Z|[+-][0-9]{2}:[0-9]{2})?)?");
    }

    private Card card(String type, ObjectNode data) {
        return new Card(type, data, providerData(data));
    }

    private JsonNode providerData(JsonNode node) {
        if (node.isObject()) {
            ObjectNode out = json.createObjectNode();
            node.properties().stream().filter(field -> !Set.of("href", "trainName", "trainNumber", "seatNumber", "code").contains(field.getKey()))
                    .forEach(field -> out.set(field.getKey(), providerData(field.getValue())));
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = json.createArrayNode();
            node.forEach(item -> out.add(providerData(item)));
            return out;
        }
        return node;
    }

    private static String label(JsonNode row, String field) {
        String value = row.path(field).asString("");
        return value.substring(0, Math.min(120, value.length()));
    }

    private static long number(JsonNode args, String field, long min, long max) {
        JsonNode v = args.path(field);
        if (!v.isIntegralNumber() || !v.canConvertToLong() || v.asLong() < min || v.asLong() > max) throw invalid();
        return v.asLong();
    }

    private static String text(JsonNode args, String field, String pattern) {
        JsonNode v = args.path(field);
        if (!v.isString() || !v.asString().matches(pattern)) throw invalid();
        return v.asString();
    }

    private static String seats(long trip, long from, long to) {
        return "/trips/" + trip + "/seats?from=" + from + "&to=" + to;
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid_tool_arguments"); }
}
