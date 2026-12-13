package loadtests;

import static io.gatling.javaapi.core.CoreDsl.atOnceUsers;
import static io.gatling.javaapi.core.CoreDsl.global;
import static io.gatling.javaapi.core.CoreDsl.scenario;

import io.gatling.javaapi.core.PopulationBuilder;
import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Simulation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The earlier hand-written read run, reproduced: every one of the 26 read routes gets 200 requests at a concurrency of 10, one route after
 * the other (a route starts when the previous one is done).
 *
 * <p>Closed model: 10 virtual users start together, each sends 20 requests one after the other (each waits for its answer, no pause), so
 * there are always 10 requests in flight and a slow answer slows the sending. That is the same load shape as the old scripts, so the numbers
 * compare directly (and it has the same blind spot, coordinated omission; ReadLoadOpen is the counterpart without it).
 *
 * <p>Assertions: 0 failed requests, and a global p95 below 300 ms. The threshold comes from the earlier "after virtual threads" table
 * (docs: load-tests/README.md): weighting all 26 routes equally, about 5 % of the 5,200 requests were slower than ~150 ms, so the earlier
 * global p95 was roughly 150 ms; 300 ms is that with a factor 2 margin.
 */
public class ReadLoad extends Simulation {

    static final int USERS = 10;
    static final int REQUESTS_PER_USER = 20; // 10 x 20 = 200 requests per route

    /** First start and last end of each route's batch (ms since the epoch), to give a requests-per-second figure per route like the old scripts. */
    private static final Map<String, long[]> WINDOWS = new ConcurrentHashMap<>();

    public ReadLoad() {
        Config.init(240);
        List<Routes.Route> routes = Routes.all();
        // Chain the routes: route n+1 is the child of route n and starts when every user of route n has finished. Built from the last to the first.
        PopulationBuilder chain = null;
        for (int i = routes.size() - 1; i >= 0; i--) {
            Routes.Route route = routes.get(i);
            String name = route.name();
            ScenarioBuilder scn = scenario(name)
                .exec(session -> {
                    WINDOWS.compute(name, (k, w) -> w == null ? new long[] {System.currentTimeMillis(), 0} : w);
                    return session;
                })
                .repeat(REQUESTS_PER_USER).on(route.request())
                .exec(session -> {
                    WINDOWS.get(name)[1] = Math.max(WINDOWS.get(name)[1], System.currentTimeMillis());
                    return session;
                });
            PopulationBuilder population = scn.injectOpen(atOnceUsers(USERS));
            chain = chain == null ? population : population.andThen(chain);
        }
        setUp(chain)
            .protocols(Http.protocol())
            .assertions(
                global().failedRequests().count().is(0L),
                global().responseTime().percentile(95).lt(300));
    }

    /** Called by Gatling when the run is over. */
    @Override
    public void after() {
        writeWindows();
    }

    /** build/route-windows.csv: route name, first request start, last request end (epoch ms); tools/run.mjs copies it next to the report. */
    private static void writeWindows() {
        StringBuilder out = new StringBuilder("route,startMs,endMs\n");
        WINDOWS.forEach((name, w) -> out.append('"').append(name).append("\",").append(w[0]).append(',').append(w[1]).append('\n'));
        try {
            Files.createDirectories(Path.of("build"));
            Files.writeString(Path.of("build", "route-windows.csv"), out.toString());
        } catch (IOException e) {
            System.err.println("could not write route-windows.csv: " + e.getMessage());
        }
    }
}
