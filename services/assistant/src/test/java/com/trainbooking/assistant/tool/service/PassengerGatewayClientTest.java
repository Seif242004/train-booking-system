package com.trainbooking.assistant.tool.service;

import com.sun.net.httpserver.HttpServer;
import com.trainbooking.assistant.common.AssistantSettings;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;

class PassengerGatewayClientTest {
    @Test
    void passengerHttpCallNeverAttemptsAnUpgradeOrAddsAnInternalCredential() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var seen = new AtomicReference<String>();
        server.createContext("/bookings", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                seen.set(exchange.getRequestMethod() + " " + headers.getFirst("Authorization") + " "
                        + headers.getFirst("Upgrade") + " " + headers.getFirst("X-Internal-Api-Key"));
                byte[] body = "[]".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var env = new MockEnvironment().withProperty("ASSISTANT_GATEWAY_URL", "http://127.0.0.1:" + server.getAddress().getPort());
            var client = new PassengerGatewayClient(new AssistantSettings(env), new ObjectMapper());
            assertThat(client.read("/bookings", "test-bearer").isArray()).isTrue();
            assertThat(seen.get()).isEqualTo("GET Bearer test-bearer null null");
        } finally {
            server.stop(0);
        }
    }
}
