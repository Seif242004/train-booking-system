package loadtests;

import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Settings of every simulation, read from environment variables:
 * <ul>
 *   <li>{@code BASE_URL}: the Gateway, default {@code http://localhost:8080}. Anything but localhost is refused (dev-only guard).</li>
 *   <li>{@code TOKEN_FILE}: CSV {@code role,username,token,exp} written by {@code tools/tokens.mjs}.</li>
 *   <li>{@code FIXTURE_FILE}: properties file with the ids of the fixture trip, written by {@code tools/prepare.mjs}.</li>
 *   <li>{@code RUN_LABEL}: free text that goes into the Gatling run description (default "adhoc").</li>
 * </ul>
 * No token or password is ever printed or logged here.
 */
final class Config {

    static final String BASE_URL = env("BASE_URL", "http://localhost:8080");
    static final String RUN_LABEL = env("RUN_LABEL", "adhoc");
    private static final String TOKEN_FILE = env("TOKEN_FILE", "../.local/gatling/run/tokens.csv");
    private static final String FIXTURE_FILE = env("FIXTURE_FILE", "../.local/gatling/run/fixture.properties");

    private static final List<Map<String, String>> TOKEN_ROWS = new ArrayList<>();
    private static final Properties FIXTURE = new Properties();

    private Config() {
    }

    static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v;
    }

    /** Dev-only guard plus loading of the token and fixture files; called first by every simulation. */
    static synchronized void init(int secondsTheRunNeeds) {
        String host = URI.create(BASE_URL).getHost();
        if (!"localhost".equals(host) && !"127.0.0.1".equals(host)) {
            throw new IllegalStateException("Refusing to run: BASE_URL must be localhost, got host '" + host + "'");
        }
        if (!TOKEN_ROWS.isEmpty()) {
            return;
        }
        try {
            List<String> lines = Files.readAllLines(Path.of(TOKEN_FILE));
            for (String line : lines.subList(1, lines.size())) {
                String[] p = line.split(",", -1);
                Map<String, String> row = new HashMap<>();
                row.put("role", p[0]);
                row.put("username", p[1]);
                row.put("token", p[2]);
                row.put("exp", p[3]);
                TOKEN_ROWS.add(row);
            }
            try (Reader r = Files.newBufferedReader(Path.of(FIXTURE_FILE))) {
                FIXTURE.load(r);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read the token or fixture file (run tools/prepare.mjs and tools/tokens.mjs first): " + e.getMessage(), e);
        }
        // Keycloak access tokens last 5 minutes. A run that would outlive its tokens would measure 401s, so it refuses to start instead.
        long now = Instant.now().getEpochSecond();
        long shortest = TOKEN_ROWS.stream().mapToLong(r -> Long.parseLong(r.get("exp"))).min().orElse(0);
        if (shortest - now < secondsTheRunNeeds + 15L) {
            throw new IllegalStateException("The tokens expire in " + (shortest - now) + " s but this run needs about " + secondsTheRunNeeds
                + " s. Run tools/tokens.mjs again right before the run (tools/run.mjs does that).");
        }
    }

    /** The one token of a role ("admin" or "user"); the simulations only call this after init(). */
    static String token(String role) {
        return TOKEN_ROWS.stream().filter(r -> r.get("role").equals(role)).findFirst()
            .orElseThrow(() -> new IllegalStateException("no token for role " + role)).get("token");
    }

    /** The rows of the temporary LOAD users, in order LOAD-1, LOAD-2, ...; keys: role, username, token, exp. */
    static List<Map<String, Object>> loadUsers() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, String> r : TOKEN_ROWS) {
            if (r.get("role").equals("load")) {
                out.add(new HashMap<>(r));
            }
        }
        return out;
    }

    static String fixture(String key) {
        String v = FIXTURE.getProperty(key);
        if (v == null || v.isBlank()) {
            throw new IllegalStateException("fixture value '" + key + "' is missing; run tools/prepare.mjs");
        }
        return v;
    }

    /** The database ids of the fixture seats in seat order 1A, 1B, 1C, 1D, 2A, ... */
    static List<String> seatIds() {
        return List.of(fixture("seatIds").split(","));
    }
}
