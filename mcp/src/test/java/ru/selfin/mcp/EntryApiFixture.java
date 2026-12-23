package ru.selfin.mcp;

import com.sun.net.httpserver.HttpExchange;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.TypeRef;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class EntryApiFixture {
    private static final String API = "/api/v1/entry-drafts";
    static final String DRAFT = "00000000-0000-0000-0000-000000000280";
    static final String EVENT = "00000000-0000-0000-0000-000000000281";
    static final String REF = "00000000-0000-0000-0000-000000000282";
    static final String CARD = "00000000-0000-0000-0000-000000000283";
    private static final String TOKEN = "a".repeat(64);

    final AtomicInteger commits = new AtomicInteger();
    final AtomicInteger undos = new AtomicInteger();
    final AtomicInteger declines = new AtomicInteger();
    final AtomicInteger gets = new AtomicInteger();
    final List<String> attempts = new ArrayList<>();
    final AtomicInteger writes;
    final Map<String, Object> pocket;
    final String today;
    Map<String, Object> input;
    List<Map<String, Object>> items;
    String status = "prepared";
    volatile boolean loseCommit, losePrepare, loseUndo, stale, unauthorized, commitUnauthorized, quotaExceeded;
    String undoRef;
    Map<String, Object> undoReceipt;
    Map<String, Object> link;

    EntryApiFixture(AtomicInteger writes, String today) throws IOException {
        this.writes = writes;
        this.today = today;
        var before = new LinkedHashMap<>(SelfinMcpTest.pocketFixtures().getFirst().response());
        before.put("date", today);
        before.put("pocket", "17000");
        pocket = Map.of("before", before, "after", before, "comparable", true, "delta", "0");
    }

    synchronized void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath().substring(API.length());
        String query = exchange.getRequestURI().getQuery();
        if (unauthorized) {
            json(exchange, 401, Map.of());
        } else if (path.isEmpty()) {
            assertEquals("POST", exchange.getRequestMethod());
            String attempt = exchange.getRequestHeaders().getFirst("Idempotency-Key");
            UUID.fromString(attempt);
            attempts.add(attempt);
            input = body(exchange);
            items = new ArrayList<>();
            int number = 0;
            for (var row : EntryTools.objects(input.get("rows"))) {
                var item = new LinkedHashMap<>(row);
                item.put("number", ++number);
                item.put("decision", "skip".equals(row.get("decision")) ? "skip" : "include");
                if ("skip".equals(item.get("decision"))) item.put("reason", "user_skipped");
                item.put("date", switch (String.valueOf(row.get("date"))) {
                    case "today", "null" -> today;
                    default -> row.get("date");
                });
                if ("separate".equals(row.get("decision"))) item.put("separate", true);
                item.put("categoryName", "Синтетическая категория");
                item.putIfAbsent("character", "HIGH");
                if (link != null) {
                    item.put("linkBefore", link);
                    item.put("linkAfter", link);
                    item.put("parentEventId", link.get("id"));
                    if (row.get("planId") != null) item.put("booking", link);
                }
                if ("singleFact=true".equals(query)) assertEquals(1, EntryTools.objects(input.get("rows")).size());
                items.add(item);
            }
            number = 0;
            for (var balance : EntryTools.objects(input.get("balances"))) {
                var item = new LinkedHashMap<>(balance);
                item.putAll(Map.of("number", ++number, "kind", "balance", "accountName", "Основная",
                        "accountKind", "DEBIT", "difference", "-700", "date", today, "decision", "include"));
                items.add(item);
            }
            if (losePrepare) {
                losePrepare = false;
                json(exchange, 503, Map.of());
            } else {
                json(exchange, 200, page(0, 20));
            }
        } else if (path.equals("/" + DRAFT + "/decline")) {
            assertEquals("POST", exchange.getRequestMethod());
            declines.incrementAndGet();
            status = "declined";
            json(exchange, 200, Map.of("status", status, "draftId", DRAFT));
        } else if (path.equals("/" + DRAFT + "/commit")) {
            assertEquals("POST", exchange.getRequestMethod());
            assertEquals(0, exchange.getRequestBody().readAllBytes().length);
            commits.incrementAndGet();
            if (commitUnauthorized) {
                json(exchange, 401, Map.of());
            } else if (quotaExceeded) {
                json(exchange, 429, Map.of("status", "rejected", "reason", "daily_write_quota"));
            } else if (stale) {
                json(exchange, 409, Map.of("status", "stale", "reason", "preview_changed"));
            } else {
                boolean first = !status.equals("saved");
                if (first) {
                    writes.incrementAndGet();
                    status = "saved";
                    for (var item : items) {
                        if (!EntryTools.selected(item)) continue;
                        boolean balance = EntryTools.balance(item);
                        item.put(balance ? "checkpointId" : "eventId", balance ? CARD : EVENT);
                        item.put("ref", balance ? CARD : REF);
                    }
                }
                if (loseCommit) {
                    loseCommit = false;
                    json(exchange, 503, Map.of());
                } else {
                    json(exchange, first ? 201 : 200, page(0, 20));
                }
            }
        } else if (path.equals("/" + DRAFT + "/undo-preview")) {
            assertEquals("POST", exchange.getRequestMethod());
            if (undoReceipt != null) {
                json(exchange, 200, undoReceipt);
            } else {
                undoRef = query == null ? null : query.substring("ref=".length());
                json(exchange, 200, undoPage("undo_prepared"));
            }
        } else if (path.equals("/" + DRAFT + "/undo")) {
            assertEquals("POST", exchange.getRequestMethod());
            assertEquals(undoRef == null ? Map.of("previewToken", TOKEN) : Map.of("previewToken", TOKEN, "ref", undoRef),
                    body(exchange));
            undos.incrementAndGet();
            undoReceipt = undoPage("undone");
            if (loseUndo) {
                loseUndo = false;
                json(exchange, 503, Map.of());
            } else {
                json(exchange, 201, undoReceipt);
            }
        } else if (path.equals("/context")) {
            assertEquals("GET", exchange.getRequestMethod());
            if ("offset=1&limit=1&section=funds".equals(query)) {
                json(exchange, 200, Map.of("today", today, "funds", Map.of("total", 2, "truncated", false,
                        "items", List.of(Map.of("id", REF, "name", "Ремонт",
                                "linkedAccount", Map.of("id", CARD, "name", "Накопительный счёт"))))));
            } else if (query.endsWith("&section=categories")) {
                json(exchange, 200, Map.of("today", today, "categories", Map.of("total", 1, "truncated", false,
                        "items", List.of(Map.of("id", REF, "name", "Здоровье", "type", "EXPENSE", "priority", "MEDIUM",
                                "recent", List.of("Орбита", "Лепка, занятие"))))));
            } else {
                json(exchange, 200, Map.of("today", today, "cards", Map.of("total", 1, "truncated", false,
                        "items", List.of(Map.of("id", CARD, "name", "Основная")))));
            }
        } else if (path.equals("/" + DRAFT) || path.equals("/by-ref/" + REF)) {
            assertEquals("GET", exchange.getRequestMethod());
            gets.incrementAndGet();
            if (status.equals("declined")) {
                json(exchange, 200, Map.of("status", status, "draftId", DRAFT));
            } else {
                String[] args = query == null ? new String[]{"offset=0", "limit=20"} : query.split("&");
                json(exchange, 200, page(Integer.parseInt(args[0].substring(7)), Integer.parseInt(args[1].substring(6))));
            }
        } else {
            json(exchange, 404, Map.of("status", "not_found", "reason", "draft_not_found"));
        }
    }

    synchronized Map<String, Object> page(int offset, int limit) {
        int end = Math.min(items.size(), offset + limit);
        var data = new LinkedHashMap<String, Object>();
        data.putAll(Map.of("status", status, "draftId", DRAFT, "today", today, "pocket", pocket,
                "total", items.size(), "items", items.subList(Math.min(offset, end), end),
                "truncated", end < items.size(), "expiresAt", Instant.now().plusSeconds(86400).toString()));
        int selected = (int) items.stream().filter(EntryTools::selected).count();
        data.put("selectedCount", selected);
        data.put("skippedCount", items.size() - selected);
        data.put("savedCount", status.equals("saved") ? selected : 0);
        data.put("totals", Map.of("expense", "250"));
        if (end < items.size()) data.put("nextOffset", end);
        return data;
    }

    private Map<String, Object> undoPage(String status) {
        var entries = items.stream().filter(item -> undoRef == null || undoRef.equals(item.get("ref"))).toList();
        var result = new LinkedHashMap<String, Object>(Map.of("status", status, "draftId", DRAFT, "pocket", pocket,
                "entries", entries, "refs", entries.stream().map(item -> item.get("ref")).toList()));
        if (status.equals("undo_prepared")) result.put("previewToken", TOKEN);
        return result;
    }

    private static Map<String, Object> body(HttpExchange exchange) throws IOException {
        return McpJsonDefaults.getMapper().readValue(exchange.getRequestBody().readAllBytes(), new TypeRef<>() {});
    }

    private static void json(HttpExchange exchange, int status, Map<String, Object> data) throws IOException {
        byte[] body = McpJsonDefaults.getMapper().writeValueAsString(data).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try (var output = exchange.getResponseBody()) {
            output.write(body);
        }
    }
}
