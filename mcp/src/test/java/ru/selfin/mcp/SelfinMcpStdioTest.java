package ru.selfin.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class SelfinMcpStdioTest {
    private static final McpJsonMapper JSON = McpJsonDefaults.getMapper();
    private static final UUID CATEGORY = UUID.fromString("00000000-0000-0000-0000-000000000271");
    private static final String TOKEN = "synthetic-stdio-token";

    private final AtomicInteger writes = new AtomicInteger();
    private HttpServer selfin;
    private String baseUrl;
    private volatile String pocketResponse = "{\"trajectory\":[{\"date\":\"2026-11-30\"}]}";

    @BeforeEach
    void startSelfinFixture() throws IOException {
        selfin = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        selfin.createContext("/api/v1/pocket", exchange -> json(exchange, 200, pocketResponse));
        selfin.createContext("/api/v1/categories", exchange -> json(exchange, 200, """
                [{"id":"%s","name":"Синтетическая категория","type":"EXPENSE",
                  "priority":"HIGH","systemKind":null}]
                """.formatted(CATEGORY)));
        selfin.createContext("/api/v1/events/indefinite-plan-rules", exchange -> json(exchange, 200, "[]"));
        selfin.createContext("/api/v1/events/fact-preview", exchange -> json(exchange, 204, ""));
        selfin.createContext("/api/v1/events/facts", exchange -> {
            writes.incrementAndGet();
            json(exchange, 201, """
                    {"id":"00000000-0000-0000-0000-000000000272","date":"2026-11-30",
                     "categoryId":"%s","type":"EXPENSE","factAmount":100,"priority":"HIGH",
                     "description":"Синтетическая трата","eventKind":"FACT","onCredit":false}
                    """.formatted(CATEGORY));
        });
        selfin.createContext("/api/v1/events", exchange -> {
            if ("POST".equals(exchange.getRequestMethod())) {
                writes.incrementAndGet();
                json(exchange, 200, """
                        {"id":"00000000-0000-0000-0000-000000000273","date":"2026-12-01",
                         "categoryId":"%s","categoryName":"Синтетическая категория","type":"EXPENSE",
                         "plannedAmount":100,"status":"PLANNED","priority":"HIGH",
                         "description":"Синтетический план","eventKind":"PLAN","linkedFactsCount":0,"onCredit":false}
                        """.formatted(CATEGORY));
            } else {
                json(exchange, 200, "[]");
            }
        });
        selfin.start();
        baseUrl = "http://127.0.0.1:" + selfin.getAddress().getPort();
    }

    @AfterEach
    void stopSelfinFixture() {
        selfin.stop(0);
    }

    @Test
    @Timeout(15)
    void publishesProductInstructionsAndToolCatalog() throws Exception {
        var forecast = SelfinMcpTest.pocketFixtures().getFirst();
        pocketResponse = JSON.writeValueAsString(forecast.response());
        try (var mcp = new StdioMcp(baseUrl)) {
            var initialized = mcp.initialize();
            assertEquals(McpText.INSTRUCTIONS, initialized.get("instructions"));
            mcp.send(Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/list", "params", Map.of()));
            var catalog = child(mcp.readResponse(2), "result");
            var tools = ((List<?>) catalog.get("tools")).stream().map(tool -> (Map<?, ?>) tool)
                    .sorted(Comparator.comparing(tool -> (String) tool.get("name"))).toList();
            try (var snapshot = Objects.requireNonNull(getClass().getResourceAsStream("/tools-list.json"))) {
                var expected = JSON.readValue(snapshot.readAllBytes(), new TypeRef<List<Map<String, Object>>>() {});
                assertEquals(expected, tools);
            }

            mcp.call(3, "get_available_money", Map.of());
            var result = child(mcp.readResponse(3), "result");
            assertEquals(false, result.get("isError"));
            var data = child(result, "structuredContent");
            var total = child(data, "result");
            assertEquals("Свободно", total.get("label"));
            assertEquals("17000", total.get("amount"));
            assertEquals("17\u00a0000\u00a0₽", total.get("displayAmount"));
            String text = (String) ((Map<?, ?>) ((List<?>) result.get("content")).getFirst()).get("text");
            assertEquals(JSON.readValue(text, new TypeRef<Map<String, Object>>() {}), data);
        }
    }

    @Timeout(30)
    @Test
    void waitsBeyondTheOldTenSecondLimitAndWritesAfterAffirmativeReply() throws Exception {
        try (var mcp = new StdioMcp(baseUrl)) {
            String tool = "save_plan";
            String draftId = mcp.prepare(tool);
            mcp.call(3, tool, Map.of("draftId", draftId));
            Map<String, Object> elicitation = mcp.readRequest("elicitation/create");

            Thread.sleep(Duration.ofSeconds(11));
            mcp.accept(elicitation.get("id"));

            Map<String, Object> result = child(mcp.readResponse(3), "result");
            assertFalse((Boolean) result.get("isError"));
            assertEquals("processed", child(result, "structuredContent").get("status"));
            assertEquals(1, writes.get());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"save_plan", "save_fact"})
    @Timeout(15)
    void writesOnlyAfterAffirmativeReply(String tool) throws Exception {
        try (var mcp = new StdioMcp(baseUrl)) {
            String draftId = mcp.prepare(tool);
            mcp.call(3, tool, Map.of("draftId", draftId));
            var elicitation = mcp.readRequest("elicitation/create");
            assertEquals(0, writes.get());
            mcp.accept(elicitation.get("id"));
            assertSaved(mcp, tool, 3);
        }
    }

    @ParameterizedTest
    @CsvSource({"save_plan,decline,declined", "save_fact,decline,declined",
            "save_plan,cancel,cancelled", "save_fact,cancel,cancelled"})
    @Timeout(15)
    void handlesDeclineAndCancelWithoutWriting(String tool, String action, String expected) throws Exception {
        try (var mcp = new StdioMcp(baseUrl)) {
            var args = Map.<String, Object>of("draftId", mcp.prepare(tool));
            mcp.call(3, tool, args);
            var elicitation = mcp.readRequest("elicitation/create");
            // A positive checkbox cannot override an explicit decline or cancel action.
            mcp.reply(elicitation.get("id"), action, Map.of("confirm", true));
            assertEquals(expected, child(child(mcp.readResponse(3), "result"), "structuredContent").get("status"));
            assertEquals(0, writes.get());

            mcp.call(4, tool, args);
            if ("cancel".equals(action)) {
                mcp.accept(mcp.readRequest("elicitation/create").get("id"));
                assertSaved(mcp, tool, 4);
            } else {
                assertEquals("declined", child(child(mcp.readResponse(4), "result"), "structuredContent").get("status"));
                assertEquals(0, writes.get());
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"save_plan,false", "save_fact,false", "save_plan,true", "save_fact,true"})
    @Timeout(15)
    void refusesWritesWithoutFormCapability(String tool, boolean urlOnly) throws Exception {
        try (var mcp = new StdioMcp(baseUrl)) {
            var capabilities = urlOnly ? Map.of("elicitation", Map.of("url", Map.of())) : Map.of();
            String draftId = mcp.prepare(tool, capabilities);
            mcp.call(3, tool, Map.of("draftId", draftId));
            assertToolError(mcp, 3, McpText.CONFIRM_UNSUPPORTED);
            assertEquals(0, writes.get());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"save_plan", "save_fact"})
    @Timeout(15)
    void requiresExplicitYesAndKeepsDraftRetryable(String tool) throws Exception {
        try (var mcp = new StdioMcp(baseUrl)) {
            var args = Map.<String, Object>of("draftId", mcp.prepare(tool));
            mcp.call(3, tool, args);
            mcp.reply(mcp.readRequest("elicitation/create").get("id"), "accept", Map.of("confirm", false));
            assertToolError(mcp, 3, McpText.CONFIRM_FAILED);
            assertEquals(0, writes.get());

            mcp.call(4, tool, args);
            mcp.reply(mcp.readRequest("elicitation/create").get("id"), "accept", Map.of());
            assertToolError(mcp, 4, McpText.CONFIRM_FAILED);
            assertEquals(0, writes.get());

            mcp.call(5, tool, args);
            mcp.accept(mcp.readRequest("elicitation/create").get("id"));
            assertSaved(mcp, tool, 5);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"save_plan", "save_fact"})
    @Timeout(15)
    void reportsFailedElicitationWithoutWriting(String tool) throws Exception {
        try (var mcp = new StdioMcp(baseUrl)) {
            String draftId = mcp.prepare(tool);
            mcp.call(3, tool, Map.of("draftId", draftId));
            Map<String, Object> elicitation = mcp.readRequest("elicitation/create");

            mcp.failElicitation(elicitation.get("id"));

            assertToolError(mcp, 3, McpText.CONFIRM_FAILED);
            assertEquals(0, writes.get());

            mcp.call(4, tool, Map.of("draftId", draftId));
            mcp.accept(mcp.readRequest("elicitation/create").get("id"));
            assertSaved(mcp, tool, 4);
        }
    }

    private void assertSaved(StdioMcp mcp, String tool, int id) throws Exception {
        var result = child(mcp.readResponse(id), "result");
        assertFalse((Boolean) result.get("isError"));
        Map<?, ?> receipt = child(result, "structuredContent");
        if ("save_plan".equals(tool)) {
            assertEquals("processed", receipt.get("status"));
            receipt = (Map<?, ?>) ((List<?>) receipt.get("rows")).getFirst();
        }
        assertEquals("saved", receipt.get("status"), receipt::toString);
        assertEquals(1, writes.get());
    }

    private static void assertToolError(StdioMcp mcp, int id, String message) throws Exception {
        var result = child(mcp.readResponse(id), "result");
        assertTrue((Boolean) result.get("isError"));
        assertEquals(message, ((Map<?, ?>) ((List<?>) result.get("content")).getFirst()).get("text"));
    }

    private static void json(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (status != 204) {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
        }
        exchange.sendResponseHeaders(status, status == 204 ? -1 : bytes.length);
        if (status != 204) {
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> child(Map<?, ?> parent, String key) {
        return (Map<String, Object>) parent.get(key);
    }

    private static final class StdioMcp implements AutoCloseable {
        private final Process process;
        private final PrintWriter input;
        private final BlockingQueue<String> output = new LinkedBlockingQueue<>();
        private final StringBuilder errors = new StringBuilder();

        private StdioMcp(String baseUrl) throws Exception {
            Path java = Path.of(System.getProperty("java.home"), "bin", "java");
            if (!Files.isExecutable(java)) {
                java = java.resolveSibling("java.exe");
            }
            String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
            var builder = new ProcessBuilder(java.toString(), "-cp", classpath, SelfinMcp.class.getName())
                    .redirectErrorStream(false);
            builder.environment().put("SELFIN_MCP_BASE_URL", baseUrl);
            builder.environment().put("SELFIN_MCP_ACCESS_TOKEN", TOKEN);
            process = builder.start();
            input = new PrintWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8), true);
            readLines(process.inputReader(StandardCharsets.UTF_8), output, null);
            readLines(process.errorReader(StandardCharsets.UTF_8), null, errors);
        }

        private static void readLines(BufferedReader reader, BlockingQueue<String> lines, StringBuilder captured) {
            Thread.startVirtualThread(() -> {
                try {
                    for (String line; (line = reader.readLine()) != null; ) {
                        if (lines != null) {
                            lines.add(line);
                        } else {
                            synchronized (captured) {
                                captured.append(line).append('\n');
                            }
                        }
                    }
                } catch (IOException ignored) {
                    // Closing the child process closes its streams.
                }
            });
        }

        private void send(Object value) throws IOException {
            input.println(JSON.writeValueAsString(value));
        }

        private void call(int id, String name, Map<String, Object> arguments) throws IOException {
            send(Map.of("jsonrpc", "2.0", "id", id, "method", "tools/call",
                    "params", Map.of("name", name, "arguments", arguments)));
        }

        private Map<String, Object> initialize() throws Exception {
            return initialize(Map.of("elicitation", Map.of("form", Map.of())));
        }

        private Map<String, Object> initialize(Map<?, ?> capabilities) throws Exception {
            send(Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize", "params", Map.of(
                    "protocolVersion", "2025-11-25",
                    "capabilities", capabilities,
                    "clientInfo", Map.of("name", "synthetic-stdio-test", "version", "1"))));
            var initialized = child(readResponse(1), "result");
            send(Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));
            return initialized;
        }

        private String prepare(String saveTool) throws Exception {
            return prepare(saveTool, Map.of("elicitation", Map.of("form", Map.of())));
        }

        private String prepare(String saveTool, Map<?, ?> capabilities) throws Exception {
            initialize(capabilities);
            if ("save_plan".equals(saveTool)) {
                call(2, "prepare_plan", Map.of("rows", new Object[]{Map.of(
                        "name", "Синтетический план", "type", "EXPENSE", "amount", "100",
                        "date", "2026-12-01", "categoryId", CATEGORY.toString(), "character", "HIGH")}));
            } else {
                call(2, "prepare_fact", Map.of(
                        "name", "Синтетическая трата", "amount", "100", "date", "2026-11-30",
                        "categoryId", CATEGORY.toString(), "character", "HIGH", "separatePurchase", true));
            }
            Map<String, Object> prepared = child(child(readResponse(2), "result"), "structuredContent");
            return (String) prepared.get("draftId");
        }

        private Map<String, Object> readRequest(String method) throws Exception {
            return read(message -> method.equals(message.get("method")));
        }

        private Map<String, Object> readResponse(int id) throws Exception {
            return read(message -> {
                if ("elicitation/create".equals(message.get("method"))) {
                    fail("Unexpected confirmation request while waiting for response " + id);
                }
                return message.get("id") instanceof Number number && number.intValue() == id
                        && (message.containsKey("result") || message.containsKey("error"));
            });
        }

        private Map<String, Object> read(java.util.function.Predicate<Map<String, Object>> expected) throws Exception {
            long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
            while (System.nanoTime() < deadline) {
                String line = output.poll(100, TimeUnit.MILLISECONDS);
                if (line != null) {
                    Map<String, Object> message = JSON.readValue(line, new TypeRef<>() {});
                    if (expected.test(message)) {
                        return message;
                    }
                }
                if (!process.isAlive()) {
                    throw new AssertionError("MCP process exited " + process.exitValue() + ": " + errors());
                }
            }
            throw new AssertionError("Timed out waiting for MCP message: " + errors());
        }

        private void accept(Object id) throws IOException {
            reply(id, "accept", Map.of("confirm", true));
        }

        private void reply(Object id, String action, Map<String, Object> content) throws IOException {
            send(Map.of("jsonrpc", "2.0", "id", id, "result", Map.of(
                    "action", action, "content", content)));
        }

        private void failElicitation(Object id) throws IOException {
            send(Map.of("jsonrpc", "2.0", "id", id, "error", Map.of(
                    "code", -32603, "message", "synthetic elicitation failure")));
        }

        private String errors() {
            synchronized (errors) {
                return errors.toString();
            }
        }

        @Override
        public void close() throws Exception {
            input.close();
            if (!process.waitFor(3, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor(3, TimeUnit.SECONDS);
            }
        }
    }
}
