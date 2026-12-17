package ru.selfin.mcp;

import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.json.McpJsonDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static ru.selfin.mcp.SelfinMcp.Decision.*;

class FactToolsTest {
    private static final LocalDate TODAY = LocalDate.parse("2026-11-25");
    private static final LocalDate PLAN_DATE = TODAY.plusDays(1);
    private static final UUID CATEGORY = UUID.randomUUID();
    private static final UUID PLAN = UUID.randomUUID();

    private HttpServer server;
    private SelfinClient client;
    private EntryTools entries;
    private FactTools facts;
    private EntryApiFixture api;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        api = new EntryApiFixture(new AtomicInteger(), TODAY.toString());
        server.createContext("/api/v1/entry-drafts", api::handle);
        server.createContext("/api/v1/pocket", exchange -> json(exchange,
                Map.of("trajectory", List.of(Map.of("date", TODAY)))));
        server.createContext("/api/v1/categories", exchange -> json(exchange, List.of(
                new SelfinClient.Category(CATEGORY, "Кафе", "EXPENSE", "MEDIUM", null))));
        server.createContext("/api/v1/events", exchange -> json(exchange, List.of(new SelfinClient.PlanEvent(
                PLAN, PLAN_DATE, CATEGORY, "Кафе", "EXPENSE", new BigDecimal("10000"),
                null, "PLANNED", "HIGH", "Аренда", "PLAN", null, null,
                null, null, null, null, null, 0, BigDecimal.ZERO, false))));
        server.start();
        client = new SelfinClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "test");
        entries = new EntryTools(client);
        facts = new FactTools(client, entries);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void keepsLegacyFormAndReceivesDurableReceipt() throws Exception {
        var prepared = facts.prepare(lunch(false));
        String line = "Обед · расход · 420.00 ₽ · 24 нояб. · Синтетическая категория · Ожидание · В плане этого не было";
        assertEquals(line, prepared.get("line"));
        var saved = entries.save(id(prepared), true, lines -> {
            assertEquals(List.of(line), lines);
            assertEquals(0, api.commits.get());
            return ACCEPT;
        });
        assertEquals("saved", saved.get("status"));
        assertEquals(EntryApiFixture.EVENT, saved.get("eventId"));
        assertEquals(EntryApiFixture.REF, saved.get("ref"));
        assertEquals("420.00", saved.get("amount"));
        assertNull(saved.get("parentEventId"));
        assertEquals(saved, new EntryTools(client).save(id(prepared), true, lines -> fail("Receipt reopened")));
        assertEquals(1, api.commits.get());
    }

    @Test
    void reportsStaleWhenBackendRevalidatesLinkAfterForm() throws Exception {
        api.link = link();
        var prepared = facts.prepare(lunch(false));
        assertTrue(prepared.get("line").toString().contains("Трата встанет к ожиданию «Аренда»"));
        assertEquals("stale", entries.save(id(prepared), true, lines -> {
            api.stale = true;
            return ACCEPT;
        }).get("status"));
        assertEquals(0, api.writes.get());
    }

    @Test
    void recoversLegacyReceiptAfterLostReplyAndLogin() throws Exception {
        api.loseCommit = true;
        api.link = link();
        UUID draft = id(facts.prepare(lunch(false)));
        assertEquals("unknown", entries.save(draft, true, lines -> ACCEPT).get("status"));
        api.unauthorized = true;
        assertEquals("unknown", entries.save(draft, true, lines -> fail("Receipt reopened")).get("status"));
        api.unauthorized = false;
        var saved = new EntryTools(client).save(draft, true, lines -> fail("Receipt reopened"));
        assertEquals("saved", saved.get("status"));
        assertEquals(PLAN.toString(), saved.get("parentEventId"));
        assertEquals("Аренда", saved.get("parentName"));
        assertEquals(1, api.commits.get());
    }

    @Test
    void retriesUnsentFactAfterLoginUsingTheSameDraft() throws Exception {
        UUID draft = id(facts.prepare(lunch(true)));
        api.commitUnauthorized = true;
        var unsent = entries.save(draft, true, lines -> {
            assertTrue(lines.contains(McpText.ENTRY_SEPARATE));
            return ACCEPT;
        });
        assertEquals("not_sent", unsent.get("status"));
        assertEquals(McpText.WRITE_LOGIN_REQUIRED, unsent.get("message"));
        assertEquals(0, api.writes.get());
        api.commitUnauthorized = false;
        assertEquals("saved", entries.save(draft, true, lines -> fail("Approval was already given")).get("status"));
        assertEquals(2, api.commits.get());
        assertEquals(1, api.writes.get());
    }

    @Test
    void explainsQuotaRejectionWithoutWritingAndAllowsLaterRetry() throws Exception {
        UUID draft = id(facts.prepare(lunch(false)));
        api.quotaExceeded = true;
        var rejected = entries.save(draft, true, lines -> ACCEPT);
        assertEquals("rejected", rejected.get("status"));
        assertEquals(McpText.HTTP_WRITE_QUOTA, rejected.get("message"));
        assertEquals(0, api.writes.get());

        assertEquals(rejected, entries.save(draft, true, lines -> ACCEPT));
        assertEquals(2, api.commits.get());
        assertEquals(0, api.writes.get());
    }

    @Test
    void targetsTheSelectedOccurrenceAndPreservesLegacyNameLimit() throws Exception {
        api.link = link();
        var request = new FactTools.Request("А".repeat(255), new BigDecimal("2500"), "today",
                null, null, PLAN, PLAN_DATE, false);
        var prepared = facts.prepare(request);
        assertTrue(prepared.get("line").toString().contains("2500.00 ₽ · 25 нояб."));
        assertTrue(prepared.get("line").toString().contains("по плану «Аренда», плановая дата 26 нояб."));
        var sent = EntryTools.objects(api.input.get("rows")).getFirst();
        assertEquals(PLAN.toString(), sent.get("planId"));
        assertEquals(PLAN_DATE.toString(), sent.get("planDate"));
        assertEquals(request.name(), sent.get("name"));
        assertEquals("2500.00", sent.get("amount"));
        assertEquals(PLAN.toString(), entries.save(id(prepared), true, lines -> ACCEPT).get("parentEventId"));
    }

    @Test
    void validatesActualDateAndDoesNotAcceptAnIdForADifferentOccurrence() {
        assertThrows(IllegalArgumentException.class, () -> facts.prepare(new FactTools.Request("Обед",
                BigDecimal.TEN, "today", null, null, PLAN, PLAN_DATE.plusMonths(1), false)));
        assertThrows(IllegalArgumentException.class, () -> facts.prepare(new FactTools.Request("Обед",
                BigDecimal.TEN, "today", null, null, PLAN, null, false)));
        assertThrows(IllegalArgumentException.class, () -> facts.prepare(new FactTools.Request("Обед",
                BigDecimal.TEN, TODAY.plusDays(1).toString(), CATEGORY, null, null, null, false)));
        assertTrue(api.attempts.isEmpty());
    }

    private static void json(com.sun.net.httpserver.HttpExchange exchange, Object value) throws IOException {
        byte[] body = McpJsonDefaults.getMapper().writeValueAsBytes(value);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        try (var output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private static Map<String, Object> link() {
        return Map.of("id", PLAN.toString(), "date", PLAN_DATE.toString(), "name", "Аренда", "amount", "10000",
                "status", "PLANNED", "character", "HIGH", "recorded", "0", "remaining", "7500");
    }

    private static FactTools.Request lunch(boolean separate) {
        return new FactTools.Request("Обед", new BigDecimal("420"), "yesterday", CATEGORY, null, null, null, separate);
    }

    private static UUID id(Map<String, Object> prepared) {
        assertEquals("prepared", prepared.get("status"), prepared::toString);
        return UUID.fromString((String) prepared.get("draftId"));
    }
}
