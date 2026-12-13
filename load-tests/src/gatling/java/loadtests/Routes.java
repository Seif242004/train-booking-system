package loadtests;

import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.ChainBuilder;
import java.util.ArrayList;
import java.util.List;

/**
 * The 26 read routes of the earlier hand-written runs (2026-11-17 and 2026-11-30), through the Gateway, GET only.
 * The request name is "role GET /path-shape", as in the earlier tables. The two booking-by-id routes are "passenger" routes but are called
 * with the admin's token: the only way to get a confirmed booking without Stripe is the admin's complimentary issue (see tools/prepare.mjs),
 * and that booking belongs to the admin.
 */
final class Routes {

    /** role is "public", "passenger" or "admin"; path may carry ids of the fixture. */
    record Route(String role, String name, String path, String tokenOf) {

        Route(String role, String name, String path) {
            this(role, name, path, role.equals("passenger") ? "user" : role.equals("admin") ? "admin" : null);
        }

        /** The Bearer token header value, or null for the public route. */
        String bearer() {
            return tokenOf == null ? null : "Bearer " + Config.token(tokenOf);
        }

        /** One request with a 200 check; anything else counts as a failed request. */
        ChainBuilder request() {
            var req = http(name).get(path).check(status().is(200));
            String b = bearer();
            return exec(b == null ? req : req.header("Authorization", b));
        }
    }

    private Routes() {
    }

    static List<Route> all() {
        String trip = Config.fixture("tripId");
        String from = Config.fixture("fromCode");
        String to = Config.fixture("toCode");
        String day = Config.fixture("day");
        String booking = Config.fixture("bookingId");
        List<Route> r = new ArrayList<>();
        r.add(new Route("public", "public GET /health", "/health"));
        r.add(new Route("passenger", "passenger GET /me", "/me"));
        r.add(new Route("passenger", "passenger GET /stations", "/stations"));
        r.add(new Route("passenger", "passenger GET /trips?from&to&date", "/trips?from=" + from + "&to=" + to + "&date=" + day));
        r.add(new Route("passenger", "passenger GET /trips/:id/seat-map", "/trips/" + trip + "/seat-map?from=0&to=2"));
        r.add(new Route("passenger", "passenger GET /bookings", "/bookings"));
        r.add(new Route("passenger", "passenger GET /bookings/:id", "/bookings/" + booking, "admin"));
        r.add(new Route("passenger", "passenger GET /bookings/:id/ticket", "/bookings/" + booking + "/ticket", "admin"));
        r.add(new Route("admin", "admin GET /admin/ping", "/admin/ping"));
        r.add(new Route("admin", "admin GET /admin/stations", "/admin/stations"));
        r.add(new Route("admin", "admin GET /admin/stations/:id", "/admin/stations/" + Config.fixture("stationId")));
        r.add(new Route("admin", "admin GET /admin/trains", "/admin/trains"));
        r.add(new Route("admin", "admin GET /admin/trains/:id", "/admin/trains/" + Config.fixture("trainId")));
        r.add(new Route("admin", "admin GET /admin/trains/:id/coaches", "/admin/trains/" + Config.fixture("trainId") + "/coaches"));
        r.add(new Route("admin", "admin GET /admin/coaches/:id/seats", "/admin/coaches/" + Config.fixture("coachId") + "/seats"));
        r.add(new Route("admin", "admin GET /admin/routes", "/admin/routes"));
        r.add(new Route("admin", "admin GET /admin/routes/:id", "/admin/routes/" + Config.fixture("routeId")));
        r.add(new Route("admin", "admin GET /admin/routes/:id/fares", "/admin/routes/" + Config.fixture("routeId") + "/fares"));
        r.add(new Route("admin", "admin GET /admin/trips", "/admin/trips"));
        r.add(new Route("admin", "admin GET /admin/trips/:id", "/admin/trips/" + trip));
        r.add(new Route("admin", "admin GET /admin/trips/:id/cancellation", "/admin/trips/" + trip + "/cancellation"));
        r.add(new Route("admin", "admin GET /admin/board/trips", "/admin/board/trips"));
        r.add(new Route("admin", "admin GET /admin/board/trips/:id", "/admin/board/trips/" + trip));
        r.add(new Route("admin", "admin GET /admin/bookings", "/admin/bookings"));
        r.add(new Route("admin", "admin GET /admin/bookings/:id", "/admin/bookings/" + booking));
        r.add(new Route("admin", "admin GET /admin/passengers/lookup?q=", "/admin/passengers/lookup?q=" + Config.fixture("adminSearchEmail")));
        return r;
    }
}
