package loadtests;

import static io.gatling.javaapi.core.CoreDsl.constantUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.global;
import static io.gatling.javaapi.core.CoreDsl.rampUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.scenario;

import io.gatling.javaapi.core.ChainBuilder;
import io.gatling.javaapi.core.Simulation;
import java.time.Duration;

/**
 * The same 26 read routes, with an open model: new virtual users arrive at a fixed rate whatever the answer times are. A slow response
 * therefore does not delay the next arrival, which is what the closed-loop scripts (and ReadLoad) cannot show: their sending slows down
 * exactly when the server does, so they under-report the delays a real client would see (coordinated omission).
 *
 * <p>Each arriving user calls every one of the 26 routes once, in order, without a pause. The arrival rate is the number of users per
 * second, so EVERY route receives that many requests per second, and the whole system receives 26 times that.
 *
 * <p>Rate: {@code OPEN_RATE} users/s (default 4 = 104 requests/s in total, 4/s per route). It was chosen from the earlier closed-loop
 * throughput: at c=10 the routes managed (after virtual threads) 34 to 1,660 req/s; the cost of one pass over all 26 routes at saturation is
 * the sum of 1/throughput over the routes, about 0.12 s, so the system saturates at roughly 8 passes/s. 4 passes/s is about half of that,
 * and 4 req/s is far below the slowest route's own limit (GET /admin/bookings, ~34 req/s). Ramp: 1 to the rate in 30 s, hold 90 s,
 * back to 1 in 30 s (150 s in total, inside the 5-minute token life).
 *
 * <p>Assertions: 0 failed requests; global p95 below 300 ms (same threshold as ReadLoad: at half the load it should not be slower).
 */
public class ReadLoadOpen extends Simulation {

    public ReadLoadOpen() {
        Config.init(150 + 30);
        int rate = Integer.parseInt(Config.env("OPEN_RATE", "4"));
        if (rate < 1 || rate > 6) {
            throw new IllegalStateException("OPEN_RATE must be 1..6 users/s (the earlier load level is not exceeded), got " + rate);
        }
        // The 26 requests one after the other, in the order of the route table.
        ChainBuilder allRoutes = null;
        for (Routes.Route route : Routes.all()) {
            allRoutes = allRoutes == null ? route.request() : allRoutes.exec(route.request());
        }
        setUp(scenario("all 26 read routes per arriving user").exec(allRoutes).injectOpen(
                rampUsersPerSec(1).to(rate).during(Duration.ofSeconds(30)),
                constantUsersPerSec(rate).during(Duration.ofSeconds(90)),
                rampUsersPerSec(rate).to(1).during(Duration.ofSeconds(30))))
            .protocols(Http.protocol())
            .assertions(
                global().failedRequests().count().is(0L),
                global().responseTime().percentile(95).lt(300));
    }
}
