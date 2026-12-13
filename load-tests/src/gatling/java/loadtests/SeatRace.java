package loadtests;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.atOnceUsers;
import static io.gatling.javaapi.core.CoreDsl.details;
import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.global;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.core.CoreDsl.listFeeder;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.PopulationBuilder;
import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Simulation;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Same-seat race: 50 users (LOAD-1..LOAD-50, one real token each) start at the same instant and all pick the SAME seat of the fixture trip
 * (journey stop 0 to 1). Three rounds, a different seat each round (1A, 1B, 1C); the winner of a round releases its hold before the next
 * round starts (after the burst has been fully answered). The database decides the race (primary key trip, seat, segment), so the rule per round is:
 * <ul><li>exactly 1 answer 201 (the winner), 49 answers 409 with error code seats_unavailable, 0 answers 5xx, nothing else.</li></ul>
 *
 * <p>How the rule becomes a Gatling assertion: the 50 pick answers are counted in {@link Tally}; after each burst a one-user step sends
 * GET /health named "race rule round N" whose status check is only satisfied when the counts of that round are exactly 1 / 49 / 0. If the
 * rule is broken that request is KO, and the simulation fails (global failed requests must be 0, each rule request must succeed once).
 * A pick answer other than 201 or 409 (a 5xx, a 401) is a failed request on its own.
 */
public class SeatRace extends Simulation {

    static final int USERS = 50;
    static final int ROUNDS = 3;

    /** The counts of every round, filled while the answers arrive. */
    static final class Tally {
        static final AtomicInteger[] WON = new AtomicInteger[ROUNDS + 1];
        static final AtomicInteger[] LOST = new AtomicInteger[ROUNDS + 1];
        static final AtomicInteger[] OTHER = new AtomicInteger[ROUNDS + 1];
        /** The winners of each round (token and booking id), released after the burst is over. */
        @SuppressWarnings("unchecked")
        static final ConcurrentLinkedQueue<Map<String, Object>>[] WINNERS = new ConcurrentLinkedQueue[ROUNDS + 1];

        static {
            for (int i = 0; i <= ROUNDS; i++) {
                WON[i] = new AtomicInteger();
                LOST[i] = new AtomicInteger();
                OTHER[i] = new AtomicInteger();
                WINNERS[i] = new ConcurrentLinkedQueue<>();
            }
        }

        static boolean ruleHolds(int round) {
            return WON[round].get() == 1 && LOST[round].get() == USERS - 1 && OTHER[round].get() == 0;
        }
    }

    public SeatRace() {
        Config.init(120);
        List<java.util.Map<String, Object>> users = Config.loadUsers();
        if (users.size() < USERS) {
            throw new IllegalStateException("need " + USERS + " LOAD users in the token file, found " + users.size());
        }
        String trip = Config.fixture("tripId");
        List<String> seats = Config.seatIds();

        PopulationBuilder chain = null;
        for (int round = ROUNDS; round >= 1; round--) {
            final int r = round;
            String body = "{\"tripId\":" + trip + ",\"fromStop\":0,\"toStop\":1,\"seatId\":" + seats.get(r - 1) + "}";
            // Every user of the burst takes the next LOAD token (a fresh feeder per round, so each round uses all 50 users once).
            ScenarioBuilder burst = scenario("race round " + r + ": 50 users, one seat")
                .feed(listFeeder(users.subList(0, USERS)).queue())
                .exec(http("pick round " + r).post("/bookings/pick")
                    .header("Authorization", "Bearer #{token}")
                    .asJson().body(StringBody(body))
                    .check(status().in(201, 409), status().saveAs("st"),
                        jsonPath("$.id").optional().saveAs("bookingId"),
                        jsonPath("$.error.code").optional().saveAs("code")))
                .exec(session -> {
                    int st = session.contains("st") ? session.getInt("st") : -1; // no status saved: the check failed
                    if (st == 201) {
                        Tally.WON[r].incrementAndGet();
                        Tally.WINNERS[r].add(Map.of("token", session.getString("token"), "bookingId", String.valueOf((Object) session.get("bookingId"))));
                    } else if (st == 409 && "seats_unavailable".equals(session.getString("code"))) {
                        Tally.LOST[r].incrementAndGet();
                    } else {
                        Tally.OTHER[r].incrementAndGet();
                    }
                    return session;
                });
            ScenarioBuilder rule = scenario("race rule round " + r)
                .exec(http("race rule round " + r).get("/health")
                    .check(status().is(session -> Tally.ruleHolds(r) ? 200 : 999)));
            // After the rule check, the winner lets go of the seat (DELETE /bookings/{id}/hold). It must not do this earlier: while other picks of
            // the burst are still being answered, a freed seat could legitimately be won by a slower request, which is not a double booking.
            ScenarioBuilder release = scenario("race release round " + r)
                .exec(session -> session.set("winners", new ArrayList<>(Tally.WINNERS[r])))
                .foreach("#{winners}", "w").on(
                    exec(http("release winner round " + r).delete("/bookings/#{w.bookingId}/hold")
                        .header("Authorization", "Bearer #{w.token}")
                        .check(status().in(200, 204))));
            PopulationBuilder population = burst.injectOpen(atOnceUsers(USERS))
                .andThen(rule.injectOpen(atOnceUsers(1))
                    .andThen(release.injectOpen(atOnceUsers(1))));
            chain = chain == null ? population : population.andThen(chain);
        }
        setUp(chain)
            .protocols(Http.protocol())
            .assertions(
                global().failedRequests().count().is(0L),
                details("race rule round 1").successfulRequests().count().is(1L),
                details("race rule round 2").successfulRequests().count().is(1L),
                details("race rule round 3").successfulRequests().count().is(1L));
    }
}
