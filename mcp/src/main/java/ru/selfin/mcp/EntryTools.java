package ru.selfin.mcp;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.modelcontextprotocol.json.McpJsonDefaults;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import static ru.selfin.mcp.McpText.*;
import static ru.selfin.mcp.SelfinMcp.Decision;

final class EntryTools {
    private static final int PAGE_SIZE = 100;
    private static final Set<String> OUTCOMES = Set.of("stale", "expired", "not_found", "conflict", "rejected", "unknown");
    private final SelfinClient selfin;
    // Approval is only a convenience for an interrupted request. The draft and receipts live in Selfin.
    private final Map<UUID, Approval> approvals;

    EntryTools(SelfinClient selfin) {
        this(selfin, new State());
    }

    EntryTools(SelfinClient selfin, State state) {
        this.selfin = selfin;
        this.approvals = state.approvals;
    }

    static final class State {
        private final Map<UUID, Approval> approvals = new ConcurrentHashMap<>();
    }

    Map<String, Object> context(String section, Page page) throws IOException, InterruptedException {
        if (section != null && !Set.of("categories", "funds", "cards").contains(section)) {
            throw new IllegalArgumentException(INVALID_ARGUMENTS);
        }
        return result(selfin.entryDraft("/context" + page.query() + (section == null ? "" : "&section=" + section),
                false, null, null));
    }

    Map<String, Object> get(UUID id, Page page) throws IOException, InterruptedException {
        return view(read(id, page));
    }

    Map<String, Object> prepare(Preparation input) throws IOException, InterruptedException {
        int count = size(input.rows()) + size(input.balances());
        if (input.source() == null) throw new IllegalArgumentException(INVALID_ARGUMENTS);
        Integer sourceCount = input.sourceItemCount();
        if (count > 200 || sourceCount != null && (sourceCount < 1 || sourceCount > 200)) {
            throw new IllegalArgumentException(ENTRY_COUNT);
        }
        if (sourceCount == null && input.source() != Source.text) return importProblem(ENTRY_SOURCE_COUNT_REQUIRED);
        if (sourceCount != null && sourceCount != count) {
            return importProblem(ENTRY_SOURCE_COUNT_MISMATCH.formatted(sourceCount, count));
        }
        if (count == 0) throw new IllegalArgumentException(ENTRY_COUNT);
        return view(prepare(input, false));
    }

    private static Map<String, Object> importProblem(String message) {
        return Map.of("status", "clarify", "message", message, "problems", List.of(message));
    }

    Map<String, Object> prepare(Preparation input, boolean singleFact) throws IOException, InterruptedException {
        UUID attempt = UUID.randomUUID();
        String path = singleFact ? "?singleFact=true" : "";
        try {
            return selfin.entryDraft(path, true, attempt, input);
        } catch (SelfinClient.LoginException exception) {
            throw exception;
        } catch (IOException lost) {
            if (lost instanceof SelfinClient.ApiException api && api.rejectedWrite()) throw lost;
            return selfin.entryDraft(path, true, attempt, input);
        }
    }

    Map<String, Object> save(UUID id, boolean singleFact, Function<List<String>, Decision> confirmation)
            throws IOException, InterruptedException {
        Instant now = Instant.now();
        approvals.values().removeIf(approval -> !approval.expiresAt().isAfter(now));
        Map<String, Object> draft;
        try {
            draft = read(id, new Page(0, 20));
        } catch (IOException error) {
            if (uncertain(id)) return outcome(id, "unknown", WRITE_UNKNOWN);
            throw error;
        }
        if ("saved".equals(draft.get("status"))) {
            if (singleFact) FactTools.requireSingleExpense(objects(draft.get("items")));
            try {
                validateReceipt(draft, id);
                var receipt = receipt(draft, singleFact);
                approvals.remove(id);
                return receipt;
            } catch (IOException | RuntimeException error) {
                return outcome(id, "unknown", RECEIPT_MISMATCH);
            }
        }
        if (!"prepared".equals(draft.get("status"))) {
            approvals.remove(id);
            if (singleFact && "not_found".equals(draft.get("status"))) {
                throw new IllegalArgumentException(FACT_DRAFT_UNAVAILABLE);
            }
            return result(draft);
        }
        var items = allItems(id, draft);
        if (singleFact) FactTools.requireSingleExpense(items);
        if (!approvals.containsKey(id)) {
            List<String> lines = singleFact ? FactTools.confirmation(items.getFirst(), draft)
                    : EntryTools.confirmation(items, draft, false);
            switch (confirmation.apply(lines)) {
                case DECLINE -> {
                    return result(selfin.entryDraft("/" + id + "/decline", true, null, null));
                }
                case CANCEL -> {
                    return outcome(id, "cancelled", CONFIRM_CANCELLED);
                }
                case ACCEPT -> approvals.putIfAbsent(id, new Approval(Instant.parse((String) draft.get("expiresAt")), false));
            }
        }
        boolean retry = uncertain(id);
        try {
            var saved = selfin.entryDraft("/" + id + "/commit", true, null, null);
            Map<String, Object> response;
            if ("saved".equals(saved.get("status"))) {
                validateReceipt(saved, id);
                validateSelection(draft, saved);
                response = receipt(saved, singleFact);
            } else if (OUTCOMES.contains(saved.get("status")) && !"unknown".equals(saved.get("status"))) {
                response = result(withId(saved, id));
                if (singleFact && "stale".equals(saved.get("status"))) response.put("message", FACT_STALE);
            } else {
                throw new IOException("Missing commit outcome");
            }
            approvals.remove(id);
            return response;
        } catch (SelfinClient.LoginException error) {
            return outcome(id, retry ? "unknown" : "not_sent", retry ? WRITE_UNKNOWN : WRITE_LOGIN_REQUIRED);
        } catch (IOException | RuntimeException error) {
            if (!retry && error instanceof SelfinClient.ApiException api && api.rejectedWrite()) {
                approvals.remove(id);
                return outcome(id, "rejected", api.accessDenied() ? ACCESS_DENIED
                        : api.quotaExceeded() ? HTTP_WRITE_QUOTA : WRITE_REJECTED);
            }
            markUncertain(id);
            return outcome(id, "unknown", WRITE_UNKNOWN);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            markUncertain(id);
            return outcome(id, "unknown", WRITE_INTERRUPTED);
        }
    }

    Map<String, Object> undo(UUID draftId, UUID ref, Function<List<String>, Decision> confirmation)
            throws IOException, InterruptedException {
        if ((draftId == null) == (ref == null)) throw new IllegalArgumentException(ENTRY_UNDO_SELECTION);
        if (ref != null) {
            var origin = selfin.entryDraft("/by-ref/" + ref, false, null, null);
            if (!"saved".equals(origin.get("status"))) return result(origin);
            draftId = UUID.fromString((String) origin.get("draftId"));
        }
        String path = "/" + draftId;
        var preview = selfin.entryDraft(path + "/undo-preview" + (ref == null ? "" : "?ref=" + ref),
                true, null, null);
        if ("undone".equals(preview.get("status"))) {
            validateUndo(preview, draftId, ref);
            return undoView(preview);
        }
        if (!"undo_prepared".equals(preview.get("status"))) return result(withId(preview, draftId));
        validateUndo(preview, draftId, ref);
        if (!(preview.get("previewToken") instanceof String token) || !token.matches("[a-f0-9]{64}")) {
            throw new IOException("Missing undo preview token");
        }
        var decision = confirmation.apply(confirmation(objects(preview.get("entries")), preview, true));
        if (decision != Decision.ACCEPT) {
            return decision == Decision.CANCEL ? outcome(draftId, "cancelled", CONFIRM_CANCELLED)
                    : result(withId(Map.of("status", "declined"), draftId));
        }
        var input = new LinkedHashMap<String, Object>();
        input.put("previewToken", token);
        if (ref != null) input.put("ref", ref);
        try {
            var undone = selfin.entryDraft(path + "/undo", true, null, input);
            if ("undone".equals(undone.get("status"))) {
                validateUndo(undone, draftId, ref);
                if (!preview.get("refs").equals(undone.get("refs"))) throw new IOException("Wrong undo receipt selection");
                return undoView(undone);
            }
            if (OUTCOMES.contains(undone.get("status")) && !"unknown".equals(undone.get("status"))) {
                return result(withId(undone, draftId));
            }
            throw new IOException("Missing undo outcome");
        } catch (SelfinClient.LoginException error) {
            // A 401 cannot establish the outcome of an earlier request for the same selection.
            return unknownUndo(draftId, ref);
        } catch (IOException | RuntimeException error) {
            return unknownUndo(draftId, ref);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return unknownUndo(draftId, ref);
        }
    }

    private static Map<String, Object> unknownUndo(UUID id, UUID ref) {
        var result = outcome(id, "unknown", ENTRY_UNDO_UNKNOWN);
        if (ref != null) result.put("ref", ref.toString());
        return result;
    }

    private boolean uncertain(UUID id) {
        var approval = approvals.get(id);
        return approval != null && approval.uncertain();
    }

    private void markUncertain(UUID id) {
        approvals.computeIfPresent(id, (key, approval) -> new Approval(approval.expiresAt(), true));
    }

    private Map<String, Object> read(UUID id, Page page) throws IOException, InterruptedException {
        if (id == null) throw new IllegalArgumentException(INVALID_ARGUMENTS);
        var draft = selfin.entryDraft("/" + id + page.query(), false, null, null);
        if (!OUTCOMES.contains(draft.getOrDefault("status", "")) && !id.toString().equals(draft.get("draftId"))) {
            throw new IOException("Wrong entry draft");
        }
        return withId(draft, id);
    }

    private List<Map<String, Object>> allItems(UUID id, Map<String, Object> draft)
            throws IOException, InterruptedException {
        var all = new ArrayList<>(objects(draft.get("items")));
        var page = draft;
        while (Boolean.TRUE.equals(page.get("truncated"))) {
            if (!(page.get("nextOffset") instanceof Integer next) || next != all.size() || next == 0 || next >= 200) {
                throw new IOException("Invalid entry draft page");
            }
            page = read(id, new Page(next, PAGE_SIZE));
            var items = objects(page.get("items"));
            if (!"prepared".equals(page.get("status")) || !draft.get("total").equals(page.get("total")) || items.isEmpty()) {
                throw new IOException("Entry draft changed while opening the form");
            }
            all.addAll(items);
        }
        if (!Integer.valueOf(all.size()).equals(draft.get("total"))
                || !(draft.get("selectedCount") instanceof Integer selectedCount)
                || all.stream().filter(EntryTools::selected).count() != selectedCount) {
            throw new IOException("Incomplete entry draft");
        }
        return all;
    }

    private static Map<String, Object> receipt(Map<String, Object> draft, boolean singleFact) {
        return singleFact ? FactTools.receipt(draft) : view(draft);
    }

    private static void validateReceipt(Map<String, Object> draft, UUID id) throws IOException {
        var items = objects(draft.get("items"));
        if (!id.toString().equals(draft.get("draftId")) || !(draft.get("savedCount") instanceof Integer count)
                || count < 1 || !count.equals(draft.get("selectedCount")) || items.isEmpty()
                || items.stream().filter(EntryTools::selected).anyMatch(item -> !isUuid(item.get("ref"))
                        || !isUuid(item.get(balance(item) ? "checkpointId" : "eventId")))
                || !draft.containsKey("pocket")) {
            throw new IOException("Invalid entry receipt");
        }
    }

    private static void validateSelection(Map<String, Object> draft, Map<String, Object> receipt) throws IOException {
        var preview = objects(draft.get("items"));
        var saved = objects(receipt.get("items"));
        if (!draft.get("selectedCount").equals(receipt.get("savedCount")) || preview.size() != saved.size()) {
            throw new IOException("Wrong receipt count");
        }
        for (int i = 0; i < preview.size(); i++) {
            var before = preview.get(i);
            var after = saved.get(i);
            for (String field : List.of("kind", "number", "decision", "date", "amount", "name", "categoryId",
                    "fundId", "accountId", "difference")) {
                if (!Objects.equals(before.get(field), after.get(field))) throw new IOException("Wrong receipt selection");
            }
        }
    }

    private static void validateUndo(Map<String, Object> draft, UUID id, UUID ref) throws IOException {
        var entries = objects(draft.get("entries"));
        if (!id.toString().equals(draft.get("draftId")) || !(draft.get("refs") instanceof List<?> refs)
                || refs.isEmpty() || !refs.equals(entries.stream().map(entry -> entry.get("ref")).toList())
                || refs.stream().anyMatch(item -> !isUuid(item)) || !draft.containsKey("pocket")
                || (ref != null && !refs.equals(List.of(ref.toString())))) {
            throw new IOException("Invalid undo receipt");
        }
    }

    private static boolean isUuid(Object value) {
        try {
            return value instanceof String text && UUID.fromString(text).toString().equals(text);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static Map<String, Object> view(Map<String, Object> draft) {
        var result = result(draft);
        if (draft.containsKey("items")) {
            var items = objects(result.remove("items")).stream().map(McpText::entryView).toList();
            result.put("rows", items.stream().filter(item -> !balance(item)).toList());
            result.put("balances", items.stream().filter(EntryTools::balance).toList());
            var problems = items.stream().filter(item -> !selected(item)).map(item -> item.get("line")).toList();
            if (!problems.isEmpty()) result.put("problems", problems);
        }
        if (draft.containsKey("pocket")) result.put("pocket", pocket(draft));
        return result;
    }

    private static Map<String, Object> undoView(Map<String, Object> draft) {
        var result = result(draft);
        result.remove("previewToken");
        result.put("pocket", pocket(draft));
        result.put("entries", objects(draft.get("entries")).stream().map(McpText::entryView).toList());
        return result;
    }

    static Map<String, Object> pocket(Map<String, Object> draft) {
        var raw = object(draft.get("pocket"));
        var effect = new LinkedHashMap<String, Object>(raw);
        for (String side : List.of("before", "after")) {
            var snapshot = object(raw.get(side));
            var view = PocketView.of(McpJsonDefaults.getMapper().convertValue(snapshot, SelfinClient.Pocket.class));
            view.put("date", snapshot.get("date"));
            view.put("amount", snapshot.get("pocket"));
            effect.put(side, view);
        }
        return effect;
    }

    private static List<String> confirmation(List<Map<String, Object>> items, Map<String, Object> draft, boolean undo) {
        var lines = new ArrayList<String>();
        for (var item : items) {
            if (selected(item)) lines.add(entryLine(item, undo));
        }
        if (!undo) {
            var totals = object(draft.get("totals"));
            if (totals != null && !totals.isEmpty()) lines.add(entryTotals(totals));
            lines.add(ENTRY_COUNTS.formatted(draft.get("selectedCount"), draft.get("skippedCount")));
            for (var item : items) {
                if ("skip".equals(item.get("decision"))) lines.add(entryLine(item, false));
            }
        }
        var effect = pocket(draft);
        lines.add(pocketLine(ENTRY_BEFORE, object(effect.get("before"))));
        lines.add(pocketLine(undo ? ENTRY_AFTER_UNDO : ENTRY_AFTER, object(effect.get("after"))));
        if (!Boolean.TRUE.equals(effect.get("comparable"))) lines.add(ENTRY_HORIZON_CHANGED);
        return lines;
    }

    static boolean selected(Map<String, Object> item) { return "include".equals(item.get("decision")); }

    static boolean balance(Map<String, Object> item) { return "balance".equals(item.get("kind")); }

    static Map<String, Object> result(Map<String, Object> data) {
        var result = new LinkedHashMap<>(data);
        String message = entryOutcome(String.valueOf(data.get("status")), data.get("number"), data.get("kind"),
                data.get("reason"));
        if (message != null) result.put("message", message);
        return result;
    }

    private static Map<String, Object> withId(Map<String, Object> map, UUID id) {
        var result = new LinkedHashMap<>(map);
        result.putIfAbsent("draftId", id.toString());
        return result;
    }

    private static Map<String, Object> outcome(UUID id, String status, String message) {
        return withId(Map.of("status", status, "message", message), id);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> object(Object value) {
        return (Map<String, Object>) value;
    }

    static List<Map<String, Object>> objects(Object value) {
        return value instanceof List<?> list ? list.stream().map(EntryTools::object).toList() : List.of();
    }

    private static int size(List<?> list) { return list == null ? 0 : list.size(); }

    private record Approval(Instant expiresAt, boolean uncertain) {}

    record Page(int offset, int limit) {
        Page {
            if (offset < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException(INVALID_ARGUMENTS);
        }

        String query() { return "?offset=" + offset + "&limit=" + limit; }
    }

    enum Source { text, statement, image, sms }

    record Preparation(Source source, UUID replacesDraftId, List<Row> rows, List<Balance> balances,
                       @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) Integer sourceItemCount) {}

    // Money is passed unchanged to the API, which distinguishes an unreadable value from a valid string.
    record Row(String kind, Object amount, String date, UUID categoryId, String categoryHint, String name,
               String character, UUID fundId, Boolean onCredit, UUID planId, String planDate, String decision) {}

    record Balance(UUID accountId, Object amount, String date, String decision) {}
}
