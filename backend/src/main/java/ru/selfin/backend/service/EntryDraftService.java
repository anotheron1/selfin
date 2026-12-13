
package ru.selfin.backend.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.persistence.EntityManager;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import ru.selfin.backend.dto.EntryDraftRequest;
import ru.selfin.backend.exception.FundMovementRefusedException;
import ru.selfin.backend.exception.ResourceNotFoundException;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.StreamSupport;

@Service
@EnableScheduling
public class EntryDraftService {
    private static final Duration LIFETIME = Duration.ofHours(24);
    private static final Duration COALESCE = Duration.ofMinutes(10);

    private final EntryDraftStore store;
    private final EntryDraftRows rows;
    private final EntryDraftPocket pocket;
    private final EntryDraftUndo undo;
    private final EntityManager em;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final EntryDraftSavepoint savepoint;
    private final McpWriteQuota quota;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    public EntryDraftService(EntryDraftStore store, EntryDraftRows rows, EntryDraftPocket pocket, EntryDraftUndo undo,
                             EntityManager em, Clock clock, ObjectMapper json, EntryDraftSavepoint savepoint,
                             McpWriteQuota quota, PlatformTransactionManager manager) {
        this.store = store;
        this.rows = rows;
        this.pocket = pocket;
        this.undo = undo;
        this.em = em;
        this.jdbc = store.jdbc();
        this.clock = clock;
        this.savepoint = savepoint;
        this.quota = quota;
        this.json = json.copy().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        this.tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE);
    }

    public ObjectNode context(String section, int offset, int limit) {
        return transaction(() -> rows.context(LocalDate.now(clock), section, offset, limit));
    }

    public ObjectNode prepare(EntryDraftRequest request, UUID attempt, boolean singleFact) {
        int count = request.rows().size() + request.balances().size();
        if (count < 1 || count > 200) throw outcome(400, "rejected", "element_count");
        if (singleFact) {
            if (request.rows().size() != 1 || !request.balances().isEmpty() || request.replacesDraftId() != null
                    || request.source() != EntryDraftRequest.Source.text
                    || request.rows().getFirst().kind() != EntryDraftRequest.Kind.expense
                    || Boolean.TRUE.equals(request.rows().getFirst().onCredit())) {
                throw outcome(400, "rejected", "single_expense_required");
            }
        } else if (request.rows().stream().anyMatch(row -> row.name() != null && row.name().length() > 120)) {
            throw outcome(400, "rejected", "name_too_long");
        }
        String hash = EntryDraftStore.hash((singleFact ? "fact/" : "") + json.valueToTree(request).toString());
        return transaction(() -> {
            Instant now = clock.instant();
            var previous = store.attempt(attempt);
            if (previous != null) {
                if (!previous.hash().equals(hash)) throw outcome(409, "conflict", "attempt_content_changed");
                return view(previous.canonicalId() == null ? previous : store.byId(previous.canonicalId()), 0, 20);
            }

            var replacement = request.replacesDraftId() == null ? null : active(store.lock(request.replacesDraftId()));
            if (replacement != null && !open(replacement.status())) {
                throw outcome(409, "conflict", "draft_cannot_be_replaced");
            }
            UUID id = UUID.randomUUID();
            LocalDate today = LocalDate.now(clock);
            if (replacement == null) {
                for (var recent : store.recent(hash, now.minus(COALESCE), now)) {
                    // Preview identifiers are derived from the canonical draft.
                    if (!recent.snapshot().path("view").path("today").asText().equals(today.toString())) continue;
                    if (recent.snapshot().equals(snapshot(request, savepoint.preview(() -> apply(request, recent.id(), today))))) {
                        store.insert(id, attempt, hash, recent.id(), now, recent.expires(), "alias", null);
                        return view(recent, 0, 20);
                    }
                }
            }
            Simulation simulation = savepoint.preview(() -> apply(request, id, today));
            if (singleFact && simulation.view().path("rows").get(0).path("kind").asText().equals("plan_expense")) {
                throw outcome(409, "stale", "day_changed");
            }
            String status = simulation.view().path("status").asText();
            if (replacement != null) store.finish(replacement.id(), "replaced");
            store.insert(id, attempt, hash, null, now, now.plus(LIFETIME), status, snapshot(request, simulation));
            return view(store.byId(id), 0, 20);
        });
    }

    public ObjectNode get(UUID id, int offset, int limit) {
        return transaction(() -> view(store.byId(id), offset, limit));
    }

    public ObjectNode getByRef(UUID ref, int offset, int limit) {
        return transaction(() -> view(store.byId(store.byRef(ref)), offset, limit));
    }

    public ObjectNode decline(UUID id) {
        return transaction(() -> {
            var draft = active(store.lock(id));
            if (!open(draft.status()) && !draft.status().equals("declined")) {
                throw outcome(409, "conflict", "draft_cannot_be_declined");
            }
            store.finish(id, "declined");
            return status("declined").put("draftId", id.toString());
        });
    }

    public record Result(ObjectNode body, boolean written) {}

    public Result commit(UUID id) {
        return transaction(() -> {
            var draft = active(store.lock(id));
            if (draft.status().equals("saved")) return new Result(view(draft, 0, 20), false);
            if (!draft.status().equals("prepared")) {
                throw outcome(409, draft.status(), "draft_cannot_be_saved");
            }
            LocalDate today = LocalDate.now(clock);
            if (!today.toString().equals(draft.snapshot().path("view").path("today").asText())) {
                throw outcome(409, "stale", "day_changed");
            }
            var request = deserialize(draft.snapshot().path("request"));
            var applied = apply(request, id, today);
            if (!snapshot(request, applied).equals(draft.snapshot()) || !today.equals(LocalDate.now(clock))) {
                throw outcome(409, "stale", "preview_changed");
            }
            var saved = applied.view().deepCopy().put("status", "saved");
            var tracked = saved.putArray("objects");
            var refs = new ArrayList<UUID>();
            for (Written written : applied.written()) {
                UUID ref = UUID.randomUUID();
                refs.add(ref);
                boolean card = written.item().account() != null;
                var details = writtenView(saved, written.item()).put("ref", ref.toString())
                        .put(card ? "checkpointId" : "eventId", written.id().toString());
                if (written.parentId() != null) {
                    details.put("parentEventId", written.parentId().toString());
                    ((ObjectNode) details.get("linkAfter")).put("id", written.parentId().toString());
                }
                var trackedItem = undo.tracked(written.id(), ref, card, written.item().number());
                tracked.add(trackedItem);
            }
            if (!today.equals(LocalDate.now(clock))) throw outcome(409, "stale", "day_changed");
            active(draft);
            try {
                quota.record(applied.written().size());
            } catch (McpWriteQuota.Exceeded exceeded) {
                throw outcome(429, "rejected", "daily_write_quota");
            }
            store.save(id, clock.instant().plus(LIFETIME), saved, refs);
            return new Result(view(store.byId(id), 0, 20), true);
        });
    }

    public Result undo(UUID id, UUID ref, String token) {
        return transaction(() -> {
            var draft = active(token == null ? store.byId(id) : store.lock(id));
            if (!draft.status().equals("saved")) throw outcome(409, "conflict", "draft_not_saved");
            String selection = ref == null ? "all" : ref.toString();
            var receipts = (ObjectNode) draft.undos();
            if (receipts.has(selection)) return new Result((ObjectNode) receipts.get(selection), false);
            var alreadyUndone = undoneRefs(draft);
            var removedEvents = new HashSet<UUID>();
            for (var item : draft.receipt().path("objects")) {
                if (!item.path("balance").asBoolean() && alreadyUndone.contains(item.path("ref").asText())) {
                    removedEvents.add(UUID.fromString(item.path("id").asText()));
                }
            }
            var all = stream(draft.receipt().path("objects"))
                    .filter(item -> ref == null || ref.toString().equals(item.path("ref").asText())).toList();
            if (all.isEmpty()) throw outcome(404, "not_found", "entry_not_found");
            var items = all.stream().filter(item -> !alreadyUndone.contains(item.path("ref").asText())).toList();
            if (items.isEmpty()) throw outcome(409, "conflict", "already_undone");
            Supplier<ObjectNode> apply = () -> applyUndo(id, draft.receipt(), items, removedEvents);
            ObjectNode result = token == null ? savepoint.preview(apply) : apply.get();
            String signature = EntryDraftStore.hash(result.toString());
            if (token == null) return new Result(result.put("previewToken", signature), false);
            if (!signature.equals(token)) throw outcome(409, "stale", "undo_preview_changed");
            active(draft);
            result.put("status", "undone");
            receipts.set(selection, result);
            store.saveUndos(id, receipts);
            return new Result(result, true);
        });
    }

    private ObjectNode applyUndo(UUID id, JsonNode receipt, List<JsonNode> items, Set<UUID> removedEvents) {
        LocalDate today = LocalDate.now(clock);
        var before = pocket.at(today);
        ObjectNode result = status("undo_prepared").put("draftId", id.toString());
        ArrayNode refs = result.putArray("refs");
        ArrayNode entries = result.putArray("entries");
        for (JsonNode item : items.reversed()) {
            undo.remove(item, today, removedEvents);
            refs.add(item.path("ref").asText());
            var kind = item.path("balance").asBoolean() ? "balances" : "rows";
            entries.add(receipt.path(kind).get(item.path("number").asInt() - 1));
        }
        result.set("pocket", pocket.effect(today, before, pocket.at(today), Map.of()));
        if (!today.equals(LocalDate.now(clock))) throw outcome(409, "stale", "day_changed");
        return result;
    }

    private record Written(EntryDraftRows.Item item, UUID id, UUID parentId) {}
    private record Simulation(ObjectNode view, ArrayNode checks, List<Written> written) {}

    private Simulation apply(EntryDraftRequest request, UUID id, LocalDate today) {
        var items = rows.entries(request, today);
        var selected = items.stream().filter(EntryDraftRows.Item::selected).toList();
        String status = items.stream().anyMatch(item -> "clarify".equals(item.view().path("decision").asText()))
                ? "clarify" : selected.isEmpty() ? "nothing_to_save" : "prepared";
        int skipped = (int) items.stream().filter(item -> "skip".equals(item.view().path("decision").asText())).count();
        var view = status(status).put("today", today.toString()).put("source", request.source().name())
                .put("selectedCount", selected.size()).put("skippedCount", skipped)
                .put("clarifyCount", items.size() - selected.size() - skipped);
        var lines = view.putArray("rows");
        var balances = view.putArray("balances");
        for (int i = 0; i < items.size(); i++) {
            (i < request.rows().size() ? lines : balances).add(items.get(i).view());
        }
        var totals = view.putObject("totals");
        var sums = new EnumMap<EntryDraftRequest.Kind, java.math.BigDecimal>(EntryDraftRequest.Kind.class);
        selected.stream().filter(item -> item.kind() != null)
                .forEach(item -> sums.merge(item.kind(), item.amount(), java.math.BigDecimal::add));
        sums.forEach((kind, amount) -> totals.put(kind.name(), EntryDraftRows.money(amount)));

        ArrayNode checks = json.createArrayNode();
        List<Written> written = new ArrayList<>();
        if (!status.equals("prepared")) return new Simulation(view, checks, written);

        checks.add(rows.mainCardPrecondition(today));
        selected.forEach(item -> checks.add(rows.precondition(item, today)));
        var before = pocket.at(today);
        var stableIds = new HashMap<UUID, UUID>();
        var cards = new ArrayList<EntryDraftRows.Item>();
        try {
            for (var item : selected) {
                if (item.account() != null) {
                    cards.add(item);
                } else {
                    UUID key = UUID.nameUUIDFromBytes((id + "/row/" + item.number()).getBytes(StandardCharsets.UTF_8));
                    UUID eventId;
                    try {
                        eventId = rows.write(item, key, today);
                    } catch (FundMovementRefusedException e) {
                        throw new Outcome(409, "rejected", e.code(), item.number(), "row");
                    } catch (ResourceNotFoundException | ResponseStatusException e) {
                        throw new Outcome(409, "rejected", "domain_refusal", item.number(), "row");
                    }
                    stableIds.put(eventId, key);
                    UUID parent = item.view().hasNonNull("parentEventId")
                            ? UUID.fromString(item.view().path("parentEventId").asText()) : null;
                    written.add(new Written(item, eventId, parent));
                }
            }
            var updates = rows.writeBalances(cards, today);
            for (int i = 0; i < cards.size(); i++) {
                var item = cards.get(i);
                var update = updates.get(i);
                item.view().put("difference", EntryDraftRows.money(update.change().difference()));
                written.add(new Written(item, update.id(), null));
            }
        } catch (ResourceNotFoundException | ResponseStatusException e) {
            throw outcome(409, "rejected", "balance_refused");
        }
        em.flush();
        // Parent IDs for plans created by this batch do not exist outside its attempt until commit.
        for (Written item : written) {
            ObjectNode line = item.item().view();
            if (line.hasNonNull("parentEventId")) {
                UUID parent = UUID.fromString(line.path("parentEventId").asText());
                if (stableIds.containsKey(parent)) {
                    line.put("parentEventId", stableIds.get(parent).toString());
                    ((ObjectNode) line.get("linkAfter")).put("id", stableIds.get(parent).toString());
                }
            }
        }
        view.set("pocket", pocket.effect(today, before, pocket.at(today), stableIds));
        return new Simulation(view, checks, written);
    }

    private ObjectNode snapshot(EntryDraftRequest request, Simulation result) {
        var snapshot = json.createObjectNode();
        snapshot.set("view", result.view());
        snapshot.set("checks", result.checks());
        if (result.view().path("status").asText().equals("prepared")) {
            // Skip-only input may contain unreadable OCR. Keep solely its explicit skip marker.
            ObjectNode input = json.valueToTree(request);
            for (String field : List.of("rows", "balances")) {
                var array = (ArrayNode) input.get(field);
                for (int i = 0; i < array.size(); i++) {
                    if ("skip".equals(array.get(i).path("decision").asText())) {
                        var marker = json.createObjectNode().put("decision", "skip");
                        for (String display : List.of("kind", "name")) {
                            if (array.get(i).has(display)) marker.set(display, array.get(i).get(display));
                        }
                        array.set(i, marker);
                    }
                }
            }
            snapshot.set("request", input);
        }
        return snapshot;
    }

    private EntryDraftRequest deserialize(JsonNode request) {
        try {
            return json.treeToValue(request, EntryDraftRequest.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid entry draft request", e);
        }
    }

    private ObjectNode view(EntryDraftStore.Draft data, int offset, int limit) {
        var draft = active(data);
        boolean saved = draft.status().equals("saved");
        JsonNode content = saved ? draft.receipt() : draft.snapshot() == null ? null : draft.snapshot().get("view");
        ObjectNode page = status(draft.status()).put("draftId", draft.id().toString())
                .put("expiresAt", draft.expires().toString());
        if (content == null) return page;
        var undone = undoneRefs(draft);
        List<ObjectNode> items = new ArrayList<>();
        for (String field : List.of("rows", "balances")) {
            for (JsonNode node : content.path(field)) {
                ObjectNode item = node.deepCopy();
                if (undone.contains(item.path("ref").asText())) item.put("undone", true);
                items.add(item);
            }
        }
        for (String field : List.of("today", "source", "totals", "pocket", "selectedCount", "skippedCount", "clarifyCount")) {
            if (content.has(field)) page.set(field, content.get(field));
        }
        page.put("savedCount", saved ? content.path("selectedCount").asInt() : 0);
        ObjectNode slice = rows.page(items, offset, limit);
        page.setAll(slice);
        var skipped = page.putArray("skipped");
        items.stream().filter(i -> i.path("decision").asText().equals("skip")).forEach(i -> skipped.addObject()
                .put("number", i.path("number").asInt()).put("kind", i.path("kind").asText())
                .put("reason", i.path("reason").asText()));
        return page;
    }

    private Set<String> undoneRefs(EntryDraftStore.Draft draft) {
        Set<String> refs = new HashSet<>();
        if (draft.undos() != null) draft.undos().forEach(r -> r.path("refs").forEach(ref -> refs.add(ref.asText())));
        return refs;
    }

    private static ObjectNode writtenView(ObjectNode saved, EntryDraftRows.Item item) {
        return (ObjectNode) saved.path(item.account() == null ? "rows" : "balances").get(item.number() - 1);
    }

    private static boolean open(String status) {
        return status.equals("prepared") || status.equals("clarify") || status.equals("nothing_to_save");
    }

    private EntryDraftStore.Draft active(EntryDraftStore.Draft draft) {
        if (draft == null) throw outcome(404, "not_found", "draft_not_found");
        if (!draft.expires().isAfter(clock.instant())) throw outcome(410, "expired", "draft_expired");
        return draft;
    }

    private ObjectNode status(String value) { return json.createObjectNode().put("status", value); }

    private static java.util.stream.Stream<JsonNode> stream(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false);
    }

    private <T> T transaction(Supplier<T> action) {
        for (int attempt = 0; ; attempt++) {
            try {
                return tx.execute(status -> {
                    em.clear();
                    jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?::text, 37041))",
                            rs -> null, OwnerContext.get());
                    return action.get();
                });
            } catch (RuntimeException e) {
                String state = sqlState(e);
                if (!state.equals("40001") && !state.equals("40P01") && !state.equals("23505")) {
                    if (state.startsWith("23") || state.equals("22003") || e instanceof DataIntegrityViolationException) {
                        throw outcome(409, "rejected", "data_constraint");
                    }
                    throw e;
                }
                if (attempt == 3) throw outcome(503, "unknown", "retry_same_draft");
            }
        }
    }

    private static String sqlState(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause()) {
            if (e instanceof SQLException sql && sql.getSQLState() != null) return sql.getSQLState();
        }
        return "";
    }

    @Scheduled(cron = "${selfin.entry-drafts.cleanup-cron:0 * * * * *}")
    void expireStoredDrafts() {
        jdbc.query("SELECT expire_entry_drafts()", rs -> null);
    }

    static Outcome outcome(int http, String status, String reason) {
        return new Outcome(http, status, reason, null, null);
    }

    public static final class Outcome extends RuntimeException {
        private final int http;
        private final String status;
        private final String reason;
        private final Integer number;
        private final String kind;

        Outcome(int http, String status, String reason, Integer number, String kind) {
            super(reason);
            this.http = http;
            this.status = status;
            this.reason = reason;
            this.number = number;
            this.kind = kind;
        }

        public int http() { return http; }
        public Map<String, Object> body() {
            var body = new LinkedHashMap<String, Object>();
            body.put("status", status);
            body.put("reason", reason);
            if (number != null) {
                body.put("number", number);
                body.put("kind", kind);
            }
            return body;
        }
    }
}
