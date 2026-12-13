package loadtests;

import static io.gatling.javaapi.http.HttpDsl.http;

import io.gatling.javaapi.http.HttpProtocolBuilder;

/** The one HTTP protocol of all simulations: the Gateway, JSON, keep-alive connections, no redirects followed silently. */
final class Http {

    private Http() {
    }

    static HttpProtocolBuilder protocol() {
        return http.baseUrl(Config.BASE_URL)
            .acceptHeader("application/json, application/pdf;q=0.9, */*;q=0.5")
            .userAgentHeader("tbs-load-test")
            // The earlier scripts were plain fetch() clients without an HTTP cache. Gatling's cache would turn repeated requests into
            // conditional ones (If-None-Match) answered 304, which is not the same load, so it is off.
            .disableCaching()
            .disableFollowRedirect();
    }
}
