package loadtests;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.global;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.core.CoreDsl.listFeeder;
import static io.gatling.javaapi.core.CoreDsl.rampUsers;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.Simulation;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A modest passenger journey, 20 LOAD users ramped over 30 s, each with its own token and its own seat (so no pick can fail by design):
 * search trips, seat map, pick the seat (this starts the 5-minute hold), look at the booking, release the seat (the last item ends the hold).
 * One second of think time between the steps. Nothing is paid: no Stripe call, no ticket, no email. The bookings it leaves are ABANDONED
 * rows of LOAD users; tools/cleanup.mjs deletes them.
 *
 * <p>There is no separate "trip detail" call for passengers at the Gateway (only the search and the seat map), so the journey has no such step.
 *
 * <p>Assertions: 0 failed requests; global p95 below 400 ms (the earlier slowest steps of this journey were the search ~180 ms and the seat
 * map ~150 ms at p95, the pick ~20 ms; 400 ms leaves more than a factor 2).
 */
public class PassengerJourney extends Simulation {

    static final int USERS = 20;

    public PassengerJourney() {
        Config.init(30 + 60);
        String trip = Config.fixture("tripId");
        List<Map<String, Object>> users = Config.loadUsers().subList(0, USERS);
        // One seat per user: 1A..5D (the paid fixture booking sits on the last seat, 6D).
        List<Map<String, Object>> seats = new ArrayList<>();
        for (String id : Config.seatIds().subList(0, USERS)) {
            seats.add(Map.of("seatId", id));
        }
        String auth = "Bearer #{token}";
        setUp(scenario("passenger journey")
                .feed(listFeeder(users).queue())
                .feed(listFeeder(seats).queue())
                .exec(http("journey 1 search trips").get("/trips?from=" + Config.fixture("fromCode") + "&to=" + Config.fixture("toCode") + "&date=" + Config.fixture("day"))
                    .header("Authorization", auth).check(status().is(200)))
                .pause(Duration.ofSeconds(1))
                .exec(http("journey 2 seat map").get("/trips/" + trip + "/seat-map?from=0&to=2")
                    .header("Authorization", auth).check(status().is(200)))
                .pause(Duration.ofSeconds(1))
                .exec(http("journey 3 pick seat").post("/bookings/pick")
                    .header("Authorization", auth).asJson()
                    .body(StringBody("{\"tripId\":" + trip + ",\"fromStop\":0,\"toStop\":2,\"seatId\":#{seatId}}"))
                    .check(status().is(201), jsonPath("$.id").saveAs("bookingId")))
                .pause(Duration.ofSeconds(1))
                .exec(http("journey 4 get booking").get("/bookings/#{bookingId}")
                    .header("Authorization", auth).check(status().is(200)))
                .pause(Duration.ofSeconds(1))
                .exec(http("journey 5 release seat").post("/bookings/#{bookingId}/release")
                    .header("Authorization", auth).asJson()
                    .body(StringBody("{\"seatId\":#{seatId}}"))
                    .check(status().in(200, 204)))
                .injectOpen(rampUsers(USERS).during(Duration.ofSeconds(30))))
            .protocols(Http.protocol())
            .assertions(
                global().failedRequests().count().is(0L),
                global().responseTime().percentile(95).lt(400));
    }
}
