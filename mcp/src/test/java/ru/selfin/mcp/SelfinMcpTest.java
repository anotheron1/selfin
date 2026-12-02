package ru.selfin.mcp;

import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class SelfinMcpTest {

    private static final String TOKEN = "synthetic-credential";
    private static final McpJsonMapper JSON = McpJsonDefaults.getMapper();

    private final AtomicReference<String> upstreamRequest = new AtomicReference<>();
    private HttpServer http;
    private URI base;
    private volatile int status = 200;
    private volatile String body = "{}";

    @BeforeEach
    void start() throws IOException {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/api/v1/pocket", exchange -> {
            upstreamRequest.set(exchange.getRequestMethod() + " " + exchange.getRequestURI()
                    + " " + exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        http.start();
        base = URI.create("http://127.0.0.1:" + http.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        http.stop(0);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("pocketFixtures")
    void matchesTheAppBreakdown(SyntheticPocket fixture) throws IOException {
        body = JSON.writeValueAsString(fixture.response());
        var result = call(Map.of());

        assertEquals(Boolean.FALSE, result.isError(), () -> result.content().toString());
        assertEquals("GET /api/v1/pocket Bearer " + TOKEN, upstreamRequest.get());
        String text = ((McpSchema.TextContent) result.content().getFirst()).text();
        Map<String, Object> output = JSON.readValue(text, new TypeRef<>() {});
        var total = (Map<?, ?>) output.get("result");

        assertAppRow(fixture.view().get("result"), total);
        assertAppRows(fixture.view().get("calc"), output.get("breakdown"));
        assertAppRows(fixture.view().get("caveats"), output.get("caveats"));
        assertEquals(total.get("label") + " " + total.get("displayAmount"), output.get("free_text"));
        assertTrue(new BigDecimal((String) total.get("amount")).signum() >= 0);
        assertFalse(total.get("displayAmount").toString().matches("^[-−].*"));
        assertFalse(output.containsKey("available"));
        assertEquals(fixture.noExpectationsNote(), output.get("noExpectationsNote"));
        assertEquals(fixture.response().get("checkpointDate"), output.get("checkpointDate"));
        var horizon = (Map<?, ?>) fixture.response().get("horizon");
        assertEquals(Map.of("endDate", horizon.get("endDate"), "label", horizon.get("label"),
                "fallback", horizon.get("fallback")), output.get("horizon"));
        assertEquals(fixture.response().get("planHasExpectations"), output.get("planHasExpectations"));
        assertFalse(text.contains("Синтетическая личная заметка"));
        assertFalse(text.contains("TRAJECTORY_MIN"));
        assertFalse(text.contains("чекпоинт"));
        assertFalse(text.contains("trajectory"));
        assertFalse(text.contains(TOKEN));
    }

    static List<SyntheticPocket> pocketFixtures() throws IOException {
        try (var resource = Objects.requireNonNull(SelfinMcpTest.class.getResourceAsStream("/pocket-views.json"))) {
            return JSON.readValue(resource.readAllBytes(), new TypeRef<>() {});
        }
    }

    @ParameterizedTest
    @CsvSource({"117000.49, 117\u00a0000\u00a0₽", "0, 0\u00a0₽"})
    void appendsTheDepositCaveatEvenWhenItsAmountIsZero(String amount, String display) throws IOException {
        var forecast = new LinkedHashMap<>(pocketFixtures().get(1).response());
        forecast.put("pocketWithDeposits", new BigDecimal(amount));
        body = JSON.writeValueAsString(forecast);

        var result = call(Map.of());

        assertEquals(Boolean.FALSE, result.isError());
        var caveats = (List<?>) ((Map<?, ?>) result.structuredContent()).get("caveats");
        assertEquals(new PocketView.Row("caveat", "Если распечатать вклад", amount, display,
                "столько будет свободно, если снять вклад"), caveats.getLast());
    }

    private static void assertAppRows(Object expected, Object actual) {
        var ui = (List<?>) expected;
        var mcp = (List<?>) actual;
        assertEquals(ui.size(), mcp.size());
        for (int i = 0; i < ui.size(); i++) {
            assertAppRow(ui.get(i), (Map<?, ?>) mcp.get(i));
        }
    }

    private static void assertAppRow(Object expected, Map<?, ?> actual) {
        var ui = (Map<?, ?>) expected;
        assertEquals(ui.get("kind"), actual.get("kind"));
        assertEquals(ui.get("label"), actual.get("label"));
        assertEquals(ui.get("amount"), actual.get("displayAmount"));
        assertEquals(ui.get("note"), actual.get("note"));
    }

    record SyntheticPocket(String name, Map<String, Object> response, Map<String, Object> view,
                           String noExpectationsNote) {
        @Override
        public String toString() {
            return name;
        }
    }

    @Test
    void rejectsUnexpectedArgumentsBeforeCallingSelfin() {
        var result = call(Map.of("ownerId", "anything"));

        assertEquals(Boolean.TRUE, result.isError());
        assertNull(upstreamRequest.get());
    }

    @Test
    void hidesUpstreamBodyOnUnauthorizedResponse() {
        status = 401;
        body = "{\"debug\":\"" + TOKEN + "\"}";

        var result = call(Map.of());

        assertEquals(Boolean.TRUE, result.isError());
        assertNull(result.structuredContent());
        String disclosure = ((McpSchema.TextContent) result.content().getFirst()).text();
        assertFalse(disclosure.contains(TOKEN));
        assertEquals(McpText.LOGIN_REQUIRED, disclosure);
    }

    @Test
    void treatsMissingHorizonAsErrorInsteadOfInventingPeriod() {
        body = "{\"pocket\": 500}";

        assertEquals(Boolean.TRUE, call(Map.of()).isError());
    }

    @Test
    void rejectsSendingBearerOverPlainHttpOutsideLoopback() {
        assertThrows(IllegalArgumentException.class,
                () -> new SelfinClient(URI.create("http://example.test"), TOKEN));
    }

    @Test
    void configuresTwoMinuteClientRequestTimeout() {
        var specification = new CapturingSpecification();

        SelfinMcp.configure(specification, new SelfinClient(base, TOKEN));

        assertEquals(Duration.ofMinutes(2), specification.requestTimeout);
    }

    private McpSchema.CallToolResult call(Map<String, Object> arguments) {
        return SelfinMcp.getAvailableMoney(new SelfinClient(base, TOKEN), arguments);
    }

    private static final class CapturingSpecification
            extends McpServer.SyncSpecification<CapturingSpecification> {
        private Duration requestTimeout;

        @Override
        public McpServer.SyncSpecification<CapturingSpecification> requestTimeout(Duration timeout) {
            requestTimeout = timeout;
            return super.requestTimeout(timeout);
        }

        @Override
        public McpSyncServer build() {
            return null;
        }
    }
}
