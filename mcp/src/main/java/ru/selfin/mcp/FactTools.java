package ru.selfin.mcp;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static ru.selfin.mcp.EntryTools.object;
import static ru.selfin.mcp.EntryTools.objects;
import static ru.selfin.mcp.McpText.*;

final class FactTools {
    private static final String EXPENSE = "EXPENSE";
    private final SelfinClient selfin;
    private final EntryTools entries;

    FactTools(SelfinClient selfin, EntryTools entries) {
        this.selfin = selfin;
        this.entries = entries;
    }

    Map<String, Object> prepare(Request request) throws IOException, InterruptedException {
        if ((request.planId() == null) != (request.planDate() == null)) {
            throw new IllegalArgumentException(PLAN_FOR_PAYMENT);
        }
        BigDecimal amount = PlanTools.amountOf(request.amount());
        // The regular forecast read can materialize recurring events.
        var calendar = entries.context("categories", new EntryTools.Page(0, 1));
        LocalDate date = factDate(request.date(), LocalDate.parse((String) calendar.get("today")));
        var plan = request.planId() == null ? null : selfin.events(request.planDate(), request.planDate()).stream()
                .filter(e -> request.planId().equals(e.id()) && request.planDate().equals(e.date()))
                .filter(e -> PlanTools.currentPlan(e, EXPENSE) && e.plannedAmount() != null)
                .findFirst().orElseThrow(() -> new IllegalArgumentException(CHOOSE_PLAN));
        var category = plan == null ? selfin.categories().stream()
                .filter(PlanTools::planCategory)
                .filter(c -> EXPENSE.equals(c.type()) && c.id().equals(request.categoryId()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException(FACT_CATEGORY))
                : new SelfinClient.Category(plan.categoryId(), plan.categoryName(), plan.type(), plan.priority(), null);
        if (request.categoryId() != null && !request.categoryId().equals(category.id())) {
            throw new IllegalArgumentException(PLAN_CATEGORY);
        }
        String description = request.name() != null ? request.name()
                : PlanTools.oneLine(plan == null ? category.name() : PlanTools.displayName(plan));
        String priority = request.character() == null ? category.priority() : request.character();
        if (priority == null || !CHARACTERS.containsKey(priority)) {
            throw new IllegalArgumentException(CHARACTER_REQUIRED);
        }
        var row = new EntryTools.Row("expense", amount.toPlainString(), date.toString(), category.id(), null,
                PlanTools.nameOf(description), priority, null, null, request.planId(),
                request.planDate() == null ? null : request.planDate().toString(),
                Boolean.TRUE.equals(request.separatePurchase()) ? "separate" : null);
        var draft = entries.prepare(new EntryTools.Preparation(EntryTools.Source.text, null, List.of(row), List.of(), null), true);
        var items = objects(draft.get("items"));
        if ("prepared".equals(draft.get("status"))) {
            requireSingleExpense(items);
            var item = items.getFirst();
            var result = new LinkedHashMap<String, Object>();
            result.put("status", "prepared");
            result.put("draftId", draft.get("draftId"));
            result.put("line", confirmation(item, draft).getFirst());
            result.put("pocket", EntryTools.pocket(draft));
            result.put("bookingCandidates", item.get("bookingCandidates"));
            return result;
        }
        if (!items.isEmpty()) {
            var item = items.getFirst();
            if ("possible_duplicate".equals(item.get("reason"))) {
                return Map.of("status", "clarify", "existing", objects(item.get("duplicates")).stream()
                        .map(match -> Map.of("id", match.get("id"), "name",
                                match.get("name") == null ? category.name() : match.get("name"),
                                "date", date.toString(), "amount", factAmount(item))).toList());
            }
        }
        return EntryTools.view(draft);
    }

    static void requireSingleExpense(List<Map<String, Object>> items) {
        if (items.size() != 1 || !"expense".equals(items.getFirst().get("kind"))
                || Boolean.TRUE.equals(items.getFirst().get("onCredit")) || !EntryTools.selected(items.getFirst())) {
            throw new IllegalArgumentException(FACT_DRAFT_UNAVAILABLE);
        }
    }

    static List<String> confirmation(Map<String, Object> item, Map<String, Object> draft) {
        LocalDate today = LocalDate.parse((String) draft.get("today"));
        boolean linked = item.containsKey("booking");
        var link = object(item.get("linkBefore"));
        String relation = link == null ? FACT_OUTSIDE_PLAN
                : FACT_LINK_LINE.formatted(linked ? FACT_LINK_PLAN : FACT_LINK_EXPECTATION,
                        PlanTools.oneLine((String) link.get("name")), formDate(LocalDate.parse((String) link.get("date")), today),
                        link.get("recorded"), link.get("amount"));
        String line = FACT_LINE.formatted(PlanTools.oneLine((String) item.get("name")), factAmount(item),
                formDate(LocalDate.parse((String) item.get("date")), today),
                PlanTools.oneLine((String) item.get("categoryName")), CHARACTERS.get(item.get("character")), relation);
        return Boolean.TRUE.equals(item.get("separate")) ? List.of(line, ENTRY_SEPARATE) : List.of(line);
    }

    static Map<String, Object> receipt(Map<String, Object> draft) {
        var items = objects(draft.get("items"));
        requireSingleExpense(items);
        var item = items.getFirst();
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("status", "saved");
        receipt.put("eventId", item.get("eventId"));
        receipt.put("name", item.get("name"));
        receipt.put("date", item.get("date"));
        receipt.put("amount", factAmount(item));
        receipt.put("category", item.get("categoryName"));
        receipt.put("parentEventId", item.get("parentEventId"));
        if (item.get("linkAfter") instanceof Map<?, ?> parent) receipt.put("parentName", parent.get("name"));
        receipt.put("draftId", draft.get("draftId"));
        receipt.put("ref", item.get("ref"));
        receipt.put("pocket", EntryTools.pocket(draft));
        receipt.put("bookingCandidates", item.get("bookingCandidates"));
        if (Boolean.TRUE.equals(item.get("undone"))) receipt.put("undone", true);
        return receipt;
    }

    private static String factAmount(Map<String, Object> item) {
        return new BigDecimal((String) item.get("amount")).setScale(2).toPlainString();
    }

    private static LocalDate factDate(String value, LocalDate today) {
        try {
            LocalDate date = switch (value == null ? "today" : value) {
                case "today" -> today;
                case "yesterday" -> today.minusDays(1);
                default -> LocalDate.parse(value);
            };
            if (date.isAfter(today)) throw new IllegalArgumentException(FACT_FUTURE);
            return date;
        } catch (DateTimeParseException error) {
            throw new IllegalArgumentException(FACT_DATE);
        }
    }

    record Request(String name, BigDecimal amount, String date, UUID categoryId, String character,
                   UUID planId, LocalDate planDate, Boolean separatePurchase) {}
}
