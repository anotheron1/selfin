
package ru.selfin.backend.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.selfin.backend.dto.BalanceSheetDto;
import ru.selfin.backend.dto.EntryDraftRequest;
import ru.selfin.backend.dto.EntryDraftRequest.*;
import ru.selfin.backend.dto.FactCreateDto;
import ru.selfin.backend.dto.FinancialEventCreateDto;
import ru.selfin.backend.dto.StandaloneFactCreateDto;
import ru.selfin.backend.model.*;
import ru.selfin.backend.model.enums.*;
import ru.selfin.backend.repository.CategoryRepository;
import ru.selfin.backend.repository.FinancialEventRepository;
import ru.selfin.backend.repository.FinancialEventRepository.NameInCategory;
import ru.selfin.backend.repository.TargetFundRepository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
class EntryDraftRows {
    private static final Pattern MONEY = Pattern.compile("[0-9]{1,17}(?:\\.[0-9]{1,2})?");
    private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");

    private final ObjectMapper json;
    private final EntryDraftStore store;
    private final CategoryRepository categories;
    private final TargetFundRepository funds;
    private final FinancialEventRepository events;
    private final FinancialEventService eventService;
    private final TargetFundService fundService;
    private final BalanceCheckpointService balanceService;
    private final AccountBalanceService accounts;
    private final EntryDraftPocket pocket;

    record Item(int number, Kind kind, LocalDate date, BigDecimal amount, Category category, TargetFund fund,
                String name, Priority priority, boolean onCredit, UUID planId, Account account, ObjectNode view) {
        boolean selected() { return "include".equals(view.path("decision").asText()); }
    }

    List<Item> entries(EntryDraftRequest request, LocalDate today) {
        List<Item> items = new ArrayList<>();
        var prior = new HashMap<Signature, Integer>();
        for (Row row : request.rows()) {
            items.add(row(row, items.size() + 1, today, request.source(), prior));
        }
        var cards = accounts.active().stream().filter(Account::isTrackBalance)
                .collect(Collectors.toMap(Account::getId, Function.identity()));
        var seen = new HashSet<UUID>();
        int number = 0;
        for (Balance balance : request.balances()) {
            items.add(balance(balance, ++number, today, cards.get(balance.accountId()), seen));
        }
        return items;
    }

    private Item row(Row row, int number, LocalDate today, Source source, Map<Signature, Integer> prior) {
        ObjectNode view = json.createObjectNode().put("number", number).put("name", row.name());
        if (row.kind() != null) view.put("kind", row.kind().name());
        if (row.decision() == Decision.skip) return skipped(view);
        LocalDate date = date(row.date(), source == Source.text ? today : null, today);
        BigDecimal amount = amount(row.amount());
        if (date != null) view.put("date", date.toString());
        if (amount != null) view.put("amount", money(amount));
        if (row.kind() == null) return clarify(view, "kind_required");
        if (date == null) return clarify(view, "date_required");
        if (amount == null || amount.signum() == 0) return clarify(view, "positive_amount_required");
        Kind kind = switch (row.kind()) {
            case expense -> date.isAfter(today) ? Kind.plan_expense : Kind.expense;
            case income -> date.isAfter(today) ? Kind.plan_income : Kind.income;
            default -> row.kind();
        };
        boolean onCredit = Boolean.TRUE.equals(row.onCredit());
        view.put("kind", kind.name());
        if (onCredit) view.put("onCredit", true);
        if ((onCredit && (kind != Kind.expense || row.planId() != null))
                || ((row.planId() == null) != (row.planDate() == null))
                || (row.planId() != null && (isPlan(kind) || kind == Kind.fund))
                || (row.fundId() != null && kind != Kind.fund)) {
            return clarify(view, "incompatible_fields");
        }

        Category category = null;
        TargetFund fund = null;
        UUID planId = null;
        Priority priority = row.character();
        if (kind == Kind.fund) {
            if (row.categoryId() != null || row.categoryHint() != null || priority != null || date.isAfter(today)) {
                return clarify(view, "fund_fields_or_date");
            }
            fund = row.fundId() == null ? null : funds.findById(row.fundId())
                    .filter(f -> !f.isDeleted() && f.getWishlistStatus() == null).orElse(null);
            if (fund == null) return clarify(view, "fund_required");
            view.put("fundId", fund.getId().toString()).put("fundName", fund.getName());
        } else {
            var type = CategoryType.valueOf(type(kind).name());
            category = category(row, type, view);
            if (category == null) return clarify(view, "category_required");
            if (priority == null) priority = category.getPriority();
            if (priority == null) return clarify(view, "character_required");
            view.put("categoryId", category.getId().toString()).put("categoryName", category.getName())
                    .put("character", priority.name());
            if (row.planId() != null) {
                LocalDate planDate = date(row.planDate(), null, today);
                var plan = events.findById(row.planId()).orElse(null);
                if (!isOpenPlan(plan) || !plan.getCategory().getId().equals(category.getId())
                        || plan.getType() != type(kind) || !Objects.equals(plan.getDate(), planDate)
                        || remaining(plan).signum() <= 0) {
                    return clarify(view, "booking_unavailable");
                }
                planId = plan.getId();
                view.set("booking", planView(plan));
            } else if (!isPlan(kind) && !onCredit) {
                ArrayNode candidates = view.putArray("bookingCandidates");
                events.findPlanRowsOfCategory(category.getId(), type(kind), date.minusDays(7), date.plusDays(7))
                        .stream().filter(p -> isOpenPlan(p) && p.getPriority() == Priority.HIGH)
                        .sorted(Comparator.comparing(FinancialEvent::getDate)
                                .thenComparing(FinancialEvent::getId))
                        .filter(p -> remaining(p).signum() > 0).forEach(p -> candidates.add(planView(p)));
            }
        }

        UUID scope = fund == null ? category.getId() : fund.getId();
        var signature = new Signature(kind, date, scope, money(amount));
        var duplicates = view.putArray("duplicates");
        events.findAllByDeletedFalseAndDateBetween(date, date).stream()
                .filter(e -> matches(e, signature, amount)).sorted(Comparator.comparing(FinancialEvent::getId))
                .forEach(e -> duplicates.add(json.createObjectNode().put("id", e.getId().toString())
                        .put("name", e.getDescription())));
        Integer previous = prior.get(signature);
        if (previous != null) duplicates.add(json.createObjectNode().put("number", previous));
        boolean separate = row.decision() == Decision.separate;
        if (separate) view.put("separate", true);
        if (!duplicates.isEmpty() && !separate) {
            view.put("decision", "skip").put("reason", "possible_duplicate");
        } else {
            view.put("decision", "include");
            prior.putIfAbsent(signature, number);
        }
        return new Item(number, kind, date, amount, category, fund, row.name(), priority, onCredit, planId, null, view);
    }

    private Category category(Row row, CategoryType type, ObjectNode view) {
        if (row.categoryId() != null) {
            return categories.findById(row.categoryId()).filter(c -> eligible(c) && c.getType() == type).orElse(null);
        }
        if (row.categoryHint() == null) return null;
        String hint = normalize(row.categoryHint());
        view.put("categoryHint", row.categoryHint());
        var candidates = categories.findAllByDeletedFalseAndType(type).stream().filter(EntryDraftRows::eligible)
                .filter(c -> normalize(c.getName()).equals(hint)).sorted(Comparator.comparing(Category::getId)).toList();
        if (candidates.size() == 1) return candidates.getFirst();
        ArrayNode list = view.putArray("categoryCandidates");
        candidates.forEach(c -> list.add(categoryView(c)));
        return null;
    }

    private Item balance(Balance balance, int number, LocalDate today, Account account, Set<UUID> seen) {
        ObjectNode view = json.createObjectNode().put("number", number).put("kind", "balance");
        if (balance.decision() == Decision.skip) return skipped(view);
        BigDecimal amount = amount(balance.amount());
        LocalDate date = date(balance.date(), today, today);
        if (account == null || amount == null || !today.equals(date) || balance.decision() == Decision.separate) {
            return clarify(view, "current_balance_required");
        }
        view.put("accountId", account.getId().toString()).put("accountName", account.getName())
                .put("accountKind", account.getKind().name()).put("isDefault", account.isDefaultAccount())
                .put("amount", money(amount)).put("date", date.toString());
        if (!seen.add(account.getId())) return clarify(view, "card_twice");
        var anchor = accounts.anchorAt(account, today).orElse(null);
        if (anchor != null && anchor.getDate().equals(today) && anchor.getAmount().compareTo(amount) == 0) {
            view.put("decision", "skip").put("reason", "already_checked_today");
        } else {
            view.put("decision", "include");
        }
        return new Item(number, null, date, amount, null, null, null, null, false, null, account, view);
    }

    UUID write(Item item, UUID key, LocalDate today) {
        // A committed draft has a receipt. A key already present here came from a different write path.
        if (events.findByIdempotencyKey(key).isPresent()) {
            throw EntryDraftService.outcome(409, "conflict", "entry_key_already_used");
        }
        if (item.kind() == Kind.fund) {
            boolean knownBefore = accounts.knowsFreeMoneyAt(today);
            fundService.recordDraftTransfer(item.fund().getId(), key, item.amount(), item.date());
            if (knownBefore) {
                var transfer = pocket.at(today).amount();
                if (transfer.signum() < 0) {
                    item.view().put("warning", "fund_transfer_shortfall").put("freeAfterTransfer", money(transfer));
                }
            }
            return events.findByIdempotencyKey(key).orElseThrow().getId();
        }
        UUID category = item.category().getId();
        EventType type = type(item.kind());
        if (item.planId() != null && events.findById(item.planId())
                .filter(EntryDraftRows::isOpenPlan).filter(p -> remaining(p).signum() > 0).isEmpty()) {
            throw EntryDraftService.outcome(409, "rejected", "selected_plan_already_settled");
        }
        if (item.planId() != null) {
            var plan = events.findById(item.planId()).orElseThrow();
            ObjectNode before = planView(plan).put("recorded", money(recorded(plan)));
            before.remove("id");
            item.view().set("linkBefore", before);
        } else if (!isPlan(item.kind()) && !item.onCredit()) {
            eventService.factPreview(category, item.date(), type, item.priority()).ifPresent(plan ->
                    item.view().set("linkBefore", json.createObjectNode().put("name", plan.name())
                            .put("date", plan.date().toString()).put("amount", money(plan.plannedAmount()))
                            .put("recorded", money(plan.recorded()))));
        }
        var saved = isPlan(item.kind())
                ? eventService.createDraftPlan(key, new FinancialEventCreateDto(item.date(), category, type,
                        item.amount(), item.priority(), item.name(), null, null, null))
                : item.planId() == null
                    ? eventService.createDraftStandaloneFact(key, new StandaloneFactCreateDto(item.date(), category, type,
                            item.amount(), item.name(), item.priority(), null, item.onCredit()))
                    : eventService.createDraftLinkedFact(item.planId(), key, new FactCreateDto(item.date(), item.amount(),
                            item.name(), item.priority(), null));
        if (saved.parentEventId() != null) {
            item.view().put("parentEventId", saved.parentEventId().toString());
            var parent = events.findById(saved.parentEventId()).orElseThrow();
            item.view().set("linkAfter", planView(parent));
        }
        return saved.id();
    }

    List<BalanceCheckpointService.Written> writeBalances(List<Item> cards, LocalDate today) {
        return balanceService.append(new BalanceSheetDto.Batch(cards.stream()
                .map(item -> new BalanceSheetDto.Entry(item.account().getId(), item.amount())).toList()), today);
    }

    String precondition(Item item, LocalDate today) {
        if (item.account() != null) {
            return cardPrecondition(item.account(), today);
        }
        if (item.fund() != null) {
            return fingerprint("target_funds", item.fund().getId()) + "/" + linksForFund(item.fund().getId());
        }
        return (item.category() == null ? "" : fingerprint("categories", item.category().getId())) + "/"
                + (item.planId() == null ? "" : fingerprint("financial_events", item.planId()));
    }

    String mainCardPrecondition(LocalDate today) {
        return accounts.defaultAccount().map(card -> cardPrecondition(card, today)).orElse("");
    }

    private String cardPrecondition(Account card, LocalDate today) {
        var anchor = accounts.anchorAt(card, today).orElse(null);
        return fingerprint("accounts", card.getId()) + "/"
                + (anchor == null ? "" : fingerprint("balance_checkpoints", anchor.getId())) + "/"
                + linksForCard(card.getId());
    }

    ObjectNode context(LocalDate today, String section, int offset, int limit) {
        ObjectNode result = json.createObjectNode().put("today", today.toString());
        if (section == null || section.equals("categories")) {
            var recent = recentNames(events.findNamesInCategories());
            var list = categories.findAllByDeletedFalse().stream().filter(EntryDraftRows::eligible)
                    .sorted(Comparator.comparing(Category::getName).thenComparing(Category::getId))
                    .map(c -> categoryView(c).<ObjectNode>set("recent",
                            json.valueToTree(recent.getOrDefault(c.getId(), List.of())))).toList();
            result.set("categories", page(list, offset, limit));
        }
        if (section == null || section.equals("funds")) {
            var activeAccounts = accounts.active().stream().collect(Collectors.toMap(Account::getId, Function.identity()));
            var links = accounts.fundLinks();
            var list = funds.findAllByDeletedFalseOrderByPriorityAscCreatedAtAscIdAsc().stream()
                    .filter(f -> f.getWishlistStatus() == null)
                    .map(f -> {
                        var item = json.createObjectNode().put("id", f.getId().toString()).put("name", f.getName());
                        var account = activeAccounts.get(f.getAccountId());
                        if (account != null && account.getId().equals(links.accountOn(f.getId(), today))) {
                            item.putObject("linkedAccount").put("id", account.getId().toString()).put("name", account.getName());
                        }
                        return item;
                    }).toList();
            result.set("funds", page(list, offset, limit));
        }
        if (section == null || section.equals("cards")) {
            var list = balanceService.sheet().cards().stream()
                    .map(c -> json.createObjectNode().put("id", c.accountId().toString()).put("name", c.name())
                            .put("kind", c.kind().name()).put("isDefault", c.isDefault())
                            .put("byRecords", money(c.byRecords()))
                            .put("updatedOn", c.updatedOn() == null ? null : c.updatedOn().toString())).toList();
            result.set("cards", page(list, offset, limit));
        }
        return result;
    }

    /** Что человек записывал в категории. Название стоит в одной категории своего направления — где оно записано последним. */
    // ponytail: читает все разные названия человека; станет долго — row_number() по категории в запросе.
    static Map<UUID, List<String>> recentNames(List<NameInCategory> rows) {
        var seen = new HashSet<String>();
        var recent = new HashMap<UUID, List<String>>();
        for (var row : rows) {
            String name = row.getName().strip(), key = normalize(name);
            if (key.isBlank()) continue;
            var names = recent.computeIfAbsent(row.getCategoryId(), id -> new ArrayList<>());
            if (seen.add(row.getType() + key) && names.size() < 15) {
                // По знакам, а не по char: половинка смайлика — битый JSON для клиента.
                names.add(name.substring(0, name.offsetByCodePoints(0, Math.min(name.codePointCount(0, name.length()), 60))));
            }
        }
        return recent;
    }

    ObjectNode page(List<? extends ObjectNode> items, int offset, int limit) {
        int start = Math.min(offset, items.size());
        int end = start + Math.min(limit, items.size() - start);
        ObjectNode page = json.createObjectNode().put("total", items.size()).put("truncated", end < items.size());
        if (end < items.size()) page.put("nextOffset", end);
        page.putArray("items").addAll(items.subList(start, end));
        return page;
    }

    String fingerprint(String table, UUID id) {
        // Table names are constants at call sites. The explicit owner predicate also protects maintenance-role tests.
        return store.jdbc().query("SELECT md5(to_jsonb(t)::text) FROM " + table + " t WHERE user_id = ? AND id = ?",
                (r, n) -> r.getString(1), OwnerContext.get(), id).stream().findFirst().orElse(null);
    }

    String linksForCard(UUID id) { return linkFingerprint("account_id", id); }

    String linksForFund(UUID id) { return linkFingerprint("fund_id", id); }

    private String linkFingerprint(String column, UUID id) {
        return store.jdbc().queryForObject("SELECT md5(coalesce(string_agg(to_jsonb(t)::text, ',' ORDER BY id), ''))"
                + " FROM fund_account_links t WHERE user_id = ? AND " + column + " = ?",
                String.class, OwnerContext.get(), id);
    }

    private ObjectNode categoryView(Category c) {
        return json.createObjectNode().put("id", c.getId().toString()).put("name", c.getName())
                .put("type", c.getType().name()).put("priority", c.getPriority() == null ? null : c.getPriority().name());
    }

    private ObjectNode planView(FinancialEvent plan) {
        String description = plan.getDescription();
        return json.createObjectNode().put("id", plan.getId().toString()).put("date", plan.getDate().toString())
                .put("name", description == null || description.isBlank() ? plan.getCategory().getName() : description)
                .put("amount", money(plan.getPlannedAmount())).put("remaining", money(remaining(plan)))
                .put("status", plan.getStatus().name()).put("character", plan.getPriority().name());
    }

    private BigDecimal remaining(FinancialEvent plan) {
        return PlanRemainder.of(plan.getPlannedAmount(), recorded(plan));
    }

    private BigDecimal recorded(FinancialEvent plan) {
        var paid = PlanRemainder.settledByAggregates(events.findFactAggregatesByPlanIds(List.of(plan.getId())));
        return paid.getOrDefault(plan.getId(), BigDecimal.ZERO);
    }

    private static boolean isOpenPlan(FinancialEvent e) {
        return e != null && !e.isDeleted() && e.getEventKind() == EventKind.PLAN && e.getDate() != null
                && e.getPlannedAmount() != null && e.getFactAmount() == null
                && e.getStatus() == EventStatus.PLANNED && e.getWishlistStatus() == null;
    }

    private static boolean matches(FinancialEvent event, Signature signature, BigDecimal amount) {
        if (event.getType() != type(signature.kind()) || event.getWishlistStatus() != null
                || event.getStatus() == EventStatus.CANCELLED) return false;
        boolean plan = isPlan(signature.kind());
        if (plan && event.getEventKind() != EventKind.PLAN) return false;
        // Before the plan/fact split, standalone and paid rows could carry a fact in a PLAN.
        if (!plan && event.getFactAmount() == null) return false;
        var storedAmount = plan ? event.getPlannedAmount() : event.getFactAmount();
        var scope = signature.kind() == Kind.fund ? event.getTargetFundId() : event.getCategory().getId();
        return signature.scope().equals(scope) && storedAmount != null && storedAmount.compareTo(amount) == 0;
    }

    private record Signature(Kind kind, LocalDate date, UUID scope, String amount) {}

    private static String normalize(String name) {
        return name.strip().replaceAll("(?U)\\s+", " ").toLowerCase(Locale.ROOT);
    }

    private static boolean eligible(Category c) {
        return !c.isDeleted() && c.getSystemKind() == null;
    }

    private static boolean isPlan(Kind kind) { return kind == Kind.plan_expense || kind == Kind.plan_income; }

    private static EventType type(Kind kind) {
        return switch (kind) {
            case plan_expense, expense -> EventType.EXPENSE;
            case plan_income, income -> EventType.INCOME;
            case fund -> EventType.FUND_TRANSFER;
        };
    }

    private static Item clarify(ObjectNode view, String reason) {
        return unresolved(view.put("decision", "clarify").put("reason", reason));
    }

    private static Item skipped(ObjectNode view) {
        return unresolved(view.put("decision", "skip").put("reason", "user_skipped"));
    }

    private static Item unresolved(ObjectNode view) {
        return new Item(view.path("number").asInt(), null, null, null, null, null, null, null, false, null, null, view);
    }

    private static LocalDate date(String raw, LocalDate fallback, LocalDate today) {
        if (raw == null) return fallback;
        if (raw.equals("today")) return today;
        if (raw.equals("yesterday")) return today.minusDays(1);
        if (!DATE.matcher(raw).matches()) return null;
        try {
            LocalDate date = LocalDate.parse(raw);
            return date.getYear() > 0 ? date : null;
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    static BigDecimal amount(Object amount) {
        return amount instanceof String text && MONEY.matcher(text).matches() ? new BigDecimal(text) : null;
    }

    static String money(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }
}
