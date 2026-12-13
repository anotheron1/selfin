package ru.selfin.mcp;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static ru.selfin.mcp.SelfinClient.Category;
import static ru.selfin.mcp.SelfinClient.IndefinitePlanRule;
import static ru.selfin.mcp.SelfinClient.PlanEvent;
import static ru.selfin.mcp.SelfinClient.PlanInput;
import static ru.selfin.mcp.SelfinClient.Recurring;

import static ru.selfin.mcp.McpText.*;
import ru.selfin.mcp.SelfinMcp.Decision;

final class PlanTools {

    private static final Set<String> TYPES = Set.of("EXPENSE", "INCOME");
    // Last date in the API's YYYY-MM-DD format.
    private static final LocalDate LAST_JOURNAL_DATE = LocalDate.of(9999, 12, 31);

    private final SelfinClient selfin;
    private final Map<UUID, PlanSource> sources;
    private final Map<UUID, Draft> drafts;
    private final Object writes;

    PlanTools(SelfinClient selfin) {
        this(selfin, new State());
    }

    PlanTools(SelfinClient selfin, State state) {
        this.selfin = selfin;
        sources = state.sources;
        drafts = state.drafts;
        writes = state.writes;
    }

    static final class State {
        private final Map<UUID, PlanSource> sources = new ConcurrentHashMap<>();
        private final Map<UUID, Draft> drafts = new ConcurrentHashMap<>();
        private final Object writes = new Object();
    }

    Map<String, Object> context(ContextQuery query) throws IOException, InterruptedException {
        String name = nameOf(query.name());
        String type = query.type();
        if (type != null && !TYPES.contains(type)) {
            throw new IllegalArgumentException(PLAN_DIRECTION);
        }
        if (query.month() == null) {
            throw new IllegalArgumentException(PLAN_MONTH);
        }

        LocalDate today = selfin.today();
        var categories = selfin.categories().stream()
                .filter(PlanTools::planCategory)
                .filter(c -> type == null || type.equals(c.type()))
                .map(PlanTools::categoryView)
                .toList();
        var existing = selfin.events(query.month().atDay(1), query.month().atEndOfMonth()).stream()
                .filter(e -> currentPlan(e, type) && hasName(e, name))
                .map(PlanTools::eventView)
                .toList();

        Map<String, Object> context = new LinkedHashMap<>();
        context.put("today", today);
        context.put("categories", categories);
        context.put("existing", existing);
        if (!Boolean.TRUE.equals(query.includeHistory())) {
            return context;
        }

        LocalDate end = query.month().atDay(1).minusDays(1);
        if (end.isAfter(today)) {
            end = today;
        }
        LocalDate start = YearMonth.from(end).minusMonths(2).atDay(1);
        var history = selfin.events(start, end);
        var priorPlans = history.stream()
                .filter(e -> currentPlan(e, type) && e.plannedAmount() != null && hasName(e, name))
                .toList();
        var priorFacts = history.reversed().stream()
                .filter(e -> "FACT".equals(e.eventKind()) && e.factAmount() != null
                        && TYPES.contains(e.type()) && (type == null || type.equals(e.type())))
                .filter(e -> hasName(e, name))
                .toList();
        priorPlans.forEach(event -> sources.putIfAbsent(event.id(), new PlanSource(event, false)));
        priorFacts.forEach(event -> sources.put(event.id(), new PlanSource(event, true)));
        context.put("history", Map.of("from", start, "to", end,
                "plans", priorPlans.stream().map(PlanTools::eventView).toList(),
                "facts", priorFacts.stream().map(PlanTools::eventView).toList(),
                "factsTruncated", false));
        return context;
    }

    private static Map<String, Object> categoryView(Category category) {
        var view = new LinkedHashMap<>(Map.<String, Object>of(
                "id", category.id(), "name", category.name(), "type", category.type()));
        addCharacter(view, category.priority());
        return view;
    }

    static void addCharacter(Map<String, Object> view, String priority) {
        String label = priority == null ? null : CHARACTERS.get(priority);
        if (label != null) {
            view.put("character", label);
        }
    }

    Map<String, Object> monthContext(MonthPlanContext.Query query) throws IOException, InterruptedException {
        return new MonthPlanContext(selfin).read(query,
                fact -> sources.put(fact.id(), new PlanSource(fact, true)));
    }

    Map<String, Object> prepare(List<RowInput> inputs) throws IOException, InterruptedException {
        if (inputs == null || inputs.isEmpty()) {
            throw new IllegalArgumentException(PLAN_ROWS);
        }
        LocalDate today = selfin.today();
        var categories = categoriesById();
        var rules = selfin.indefinitePlanRules();
        Map<DateRange, List<PlanEvent>> periods = new HashMap<>();
        List<Row> rows = new ArrayList<>();
        List<Map<String, Object>> conflicts = new ArrayList<>();
        for (RowInput input : inputs) {
            if (input == null) {
                throw new IllegalArgumentException(EMPTY_ROW);
            }
            var category = categories.get(input.categoryId());
            var plan = planOf(input, category, today);
            boolean separatePayment = Boolean.TRUE.equals(input.separatePayment());
            if (!separatePayment && rows.stream().anyMatch(row -> row.plan.equals(plan))) {
                throw new IllegalArgumentException(DUPLICATE_ROWS);
            }
            PlanSource source = input.sourceId() == null ? null : sources.get(input.sourceId());
            if (input.sourceId() != null && (source == null || !plan.type().equals(source.event().type())
                    || !plan.categoryId().equals(source.event().categoryId())
                    || !source.event().date().isBefore(plan.date()))) {
                throw new IllegalArgumentException(SOURCE_MISMATCH);
            }

            var matches = new Matches(matches(plan, periodEvents(periods, plan)), projectedMatches(plan, rules));
            String display = lineOf(plan, category, source, today);
            if (!separatePayment) {
                var sameRequest = rows.stream()
                        .filter(row -> !row.separatePayment && overlapping(row.plan, plan))
                        .map(row -> row.display)
                        .toList();
                if (!matches.isEmpty() || !sameRequest.isEmpty()) {
                    Map<String, Object> conflict = new LinkedHashMap<>();
                    conflict.put("proposed", display);
                    conflict.put("existing", conflictViews(matches));
                    if (!sameRequest.isEmpty()) {
                        conflict.put("sameRequest", sameRequest);
                    }
                    conflicts.add(conflict);
                }
            }
            rows.add(new Row(plan, category, display, matches, separatePayment));
        }
        if (!conflicts.isEmpty()) {
            return Map.of("status", "clarify", "conflicts", conflicts);
        }

        var draft = new Draft(List.copyOf(rows));
        UUID id = UUID.randomUUID();
        drafts.put(id, draft);
        return Map.of("status", "prepared", "draftId", id, "lines", draft.lines());
    }

    Map<String, Object> save(UUID draftId, Confirmation confirmation) throws IOException, InterruptedException {
        var draft = draftId == null ? null : drafts.get(draftId);
        if (draft == null) {
            throw new IllegalArgumentException(PLAN_DRAFT_UNAVAILABLE);
        }

        synchronized (draft) {
            if (draft.closed != null) {
                return Map.of("status", draft.closed);
            }
            if (!draft.approved) {
                switch (confirmation.confirm(draft.lines())) {
                    case DECLINE -> {
                        draft.closed = "declined";
                        return Map.of("status", draft.closed);
                    }
                    case CANCEL -> {
                        return Map.of("status", "cancelled", "message", CONFIRM_CANCELLED);
                    }
                    case ACCEPT -> draft.approved = true;
                }
            }
            synchronized (writes) {
                boolean firstSave = !draft.started;
                if (firstSave) {
                    if (!stillCurrent(draft.rows)) {
                        draft.closed = "stale";
                        return Map.of("status", draft.closed,
                                "message", PLAN_STALE);
                    }
                }
                LocalDate retryDate = !firstSave && draft.rows.stream().anyMatch(Row::pending) ? selfin.today() : null;
                Map<UUID, Category> retryCategories = null;
                Map<DateRange, List<PlanEvent>> retryPeriods = new HashMap<>();
                for (Row row : draft.rows) {
                    if (Thread.currentThread().isInterrupted()) {
                        break;
                    }
                    if (!row.pending()) {
                        continue;
                    }
                    if (row.outcome.equals("unknown")) {
                        if (retryDate != null && row.plan.date().isBefore(retryDate)) {
                            row.message = PLAN_DATE_PASSED;
                            continue;
                        }
                    } else {
                        if (!firstSave) {
                            if (retryCategories == null) {
                                retryCategories = categoriesById();
                            }
                            switch (checkUnsentRow(row, draft.rows, retryDate, retryCategories, retryPeriods)) {
                                case CURRENT -> {}
                                case WAITING -> {
                                    row.message = PLAN_PREVIOUS_UNKNOWN;
                                    continue;
                                }
                                case STALE -> {
                                    row.outcome = "stale";
                                    row.message = PLAN_ROW_STALE;
                                    continue;
                                }
                            }
                        }
                    }
                    try {
                        saveRow(row);
                        draft.started = true;
                    } catch (SelfinClient.LoginException error) {
                        row.message = WRITE_LOGIN_REQUIRED;
                        break;
                    }
                }
            }
            return Map.of("status", "processed", "rows", draft.rows.stream().map(Row::receipt).toList());
        }
    }

    private boolean stillCurrent(List<Row> rows) throws IOException, InterruptedException {
        LocalDate today = selfin.today();
        var categories = categoriesById();
        var rules = selfin.indefinitePlanRules();
        Map<DateRange, List<PlanEvent>> periods = new HashMap<>();
        for (Row row : rows) {
            PlanInput plan = row.plan;
            if (plan.date().isBefore(today) || !row.category.equals(categories.get(plan.categoryId()))
                    || !row.matches.equals(new Matches(matches(plan, periodEvents(periods, plan)),
                            projectedMatches(plan, rules)))) {
                return false;
            }
        }
        return true;
    }

    private RetryCheck checkUnsentRow(Row row, List<Row> rows, LocalDate today,
                                      Map<UUID, Category> categories, Map<DateRange, List<PlanEvent>> periods)
            throws IOException, InterruptedException {
        PlanInput plan = row.plan;
        if (plan.date().isBefore(today) || !row.category.equals(categories.get(plan.categoryId()))) {
            return RetryCheck.STALE;
        }
        // Read the horizon before the journal so expansion between the reads cannot hide a payment.
        var projected = projectedMatches(plan, selfin.indefinitePlanRules()).stream()
                .filter(match -> rows.stream().noneMatch(saved -> match.rule().id().equals(saved.recurringRuleId)
                        && matchesRule(saved.plan, match.rule())))
                .toList();
        // An unchanged occurrence saved by this confirmation is an expected change to the journal.
        var current = matches(plan, periodEvents(periods, plan)).stream()
                .filter(event -> rows.stream().noneMatch(saved -> unchangedSavedOccurrence(saved, event)))
                .toList();
        if (row.matches.equals(new Matches(current, projected))) {
            return RetryCheck.CURRENT;
        }
        // A matching new event may be the previous attempt whose response was lost.
        var withoutPossibleWrites = current.stream().filter(event -> row.matches.events().contains(event)
                || rows.stream().noneMatch(other -> other.outcome.equals("unknown")
                        && matchesScheduledPayment(other.plan, event))).toList();
        var withoutPossibleRules = projected.stream().filter(match -> row.matches.projected().contains(match)
                || rows.stream().noneMatch(other -> other.outcome.equals("unknown")
                        && matchesRule(other.plan, match.rule()))).toList();
        return row.matches.equals(new Matches(withoutPossibleWrites, withoutPossibleRules))
                ? RetryCheck.WAITING : RetryCheck.STALE;
    }

    private static boolean matchesRule(PlanInput plan, IndefinitePlanRule rule) {
        var repeat = plan.recurring();
        return repeat != null && repeat.endDate() == null && repeat.frequency().equals(rule.frequency())
                && Objects.equals(repeat.dayOfMonth(), rule.dayOfMonth()) && rule.monthOfYear() == null
                && repeat.startDate().equals(rule.startDate()) && plan.type().equals(rule.type())
                && plan.categoryId().equals(rule.categoryId()) && plan.priority().equals(rule.priority())
                && plan.description().equals(rule.description()) && plan.plannedAmount().compareTo(rule.plannedAmount()) == 0;
    }

    private static boolean unchangedSavedOccurrence(Row saved, PlanEvent event) {
        PlanInput plan = saved.plan;
        boolean fromRow = plan.recurring() == null ? event.id().equals(saved.eventId)
                : saved.recurringRuleId != null && saved.recurringRuleId.equals(event.recurringRuleId());
        return fromRow && matchesScheduledPayment(plan, event);
    }

    private static boolean matchesScheduledPayment(PlanInput plan, PlanEvent event) {
        return samePaymentDetails(plan, event)
                && event.date().equals(occurrence(plan, YearMonth.from(event.date()), scheduleEnd(plan)));
    }

    private void saveRow(Row row) throws SelfinClient.LoginException {
        try {
            PlanEvent saved = selfin.createPlan(row.key, row.plan);
            if (saved != null && saved.id() != null && row.plan.date().equals(saved.date())
                    && samePaymentDetails(row.plan, saved)) {
                row.eventId = saved.id();
                row.recurringRuleId = saved.recurringRuleId();
                row.outcome = "saved";
                return;
            }
            row.outcome = "unknown";
            row.message = PLAN_RECEIPT_MISMATCH;
        } catch (SelfinClient.LoginException error) {
            throw error;
        } catch (SelfinClient.ApiException error) {
            // A rejection on replay does not resolve a previously lost response.
            if (error.rejectedWrite() && !row.outcome.equals("unknown")) {
                row.outcome = "rejected";
                row.message = error.accessDenied() ? ACCESS_DENIED
                        : error.quotaExceeded() ? HTTP_WRITE_QUOTA : WRITE_REJECTED;
            } else {
                row.outcome = "unknown";
                row.message = WRITE_UNKNOWN;
            }
        } catch (IOException error) {
            row.outcome = "unknown";
            row.message = WRITE_RESPONSE_LOST;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            row.outcome = "unknown";
            row.message = WRITE_INTERRUPTED;
        }
    }

    private Map<UUID, Category> categoriesById() throws IOException, InterruptedException {
        Map<UUID, Category> categories = new HashMap<>();
        selfin.categories().stream().filter(PlanTools::planCategory)
                .forEach(c -> categories.put(c.id(), c));
        return categories;
    }

    private List<PlanEvent> periodEvents(Map<DateRange, List<PlanEvent>> periods, PlanInput plan)
            throws IOException, InterruptedException {
        YearMonth month = YearMonth.from(plan.date());
        // The service can already contain future payments beyond its rolling recurrence horizon.
        YearMonth last = YearMonth.from(scheduleEnd(plan));
        DateRange period = new DateRange(month.atDay(1), last.atEndOfMonth());
        var events = periods.get(period);
        if (events == null) {
            events = selfin.events(period.start(), period.end());
            periods.put(period, events);
        }
        return events;
    }

    private static PlanInput planOf(RowInput input, Category category, LocalDate today) {
        String name = nameOf(input.name());
        if (input.date() == null || input.date().isBefore(today)) {
            throw new IllegalArgumentException(PLAN_FUTURE);
        }
        if (category == null || input.type() == null || !input.type().equals(category.type())) {
            throw new IllegalArgumentException(PLAN_CATEGORY_DIRECTION);
        }
        BigDecimal amount = amountOf(input.amount());
        String character = input.character() == null ? category.priority() : input.character();
        if (character == null || !CHARACTERS.containsKey(character)) {
            throw new IllegalArgumentException(CHARACTER_REQUIRED);
        }
        return new PlanInput(input.date(), category.id(), category.type(),
                amount, character, name,
                recurringOf(input.monthly(), input.date(), today));
    }

    private static Recurring recurringOf(MonthlyRepeat monthly, LocalDate firstDate, LocalDate today) {
        if (monthly == null) {
            return null;
        }
        Integer day = monthly.dayOfMonth();
        if (day == null || day < 1 || day > 31) {
            throw new IllegalArgumentException(REPEAT_DAY);
        }
        if (!fallsOn(firstDate, day)) {
            throw new IllegalArgumentException(REPEAT_FIRST_DAY);
        }
        var recurring = new Recurring("MONTHLY", day, firstDate, monthly.endDate());
        if (firstDate.isAfter(lastMaterializedDate(recurring, today))) {
            throw new IllegalArgumentException(monthly.endDate() == null
                    ? REPEAT_START
                    : REPEAT_END);
        }
        return recurring;
    }

    private static LocalDate lastMaterializedDate(Recurring recurring, LocalDate today) {
        return recurring.endDate() == null ? today.plusMonths(36) : recurring.endDate();
    }

    private static boolean fallsOn(LocalDate date, int day) {
        return date.getDayOfMonth() == Math.min(day, YearMonth.from(date).lengthOfMonth());
    }

    private static boolean overlapping(PlanInput left, PlanInput right) {
        if (!left.type().equals(right.type())) {
            return false;
        }
        String leftName = normalize(left.description());
        boolean sameName = leftName.isEmpty() ? left.description().equalsIgnoreCase(right.description())
                : leftName.equals(normalize(right.description()));
        if (!sameName && (!left.categoryId().equals(right.categoryId())
                || left.plannedAmount().compareTo(right.plannedAmount()) != 0)) {
            return false;
        }
        YearMonth first = YearMonth.from(left.date().isAfter(right.date()) ? left.date() : right.date());
        LocalDate leftEnd = scheduleEnd(left);
        LocalDate rightEnd = scheduleEnd(right);
        YearMonth last = YearMonth.from(leftEnd.isBefore(rightEnd) ? leftEnd : rightEnd);
        // Different days can coincide only when both fall on the last day of a short month.
        if (!sameName && left.recurring() != null && right.recurring() != null
                && left.recurring().dayOfMonth() != right.recurring().dayOfMonth()
                && Math.min(left.recurring().dayOfMonth(), right.recurring().dayOfMonth()) < 28) {
            return false;
        }
        for (YearMonth month = first; !month.isAfter(last); month = month.plusMonths(1)) {
            var leftDate = occurrence(left, month, leftEnd);
            var rightDate = occurrence(right, month, rightEnd);
            if (leftDate != null && rightDate != null && (sameName || leftDate.equals(rightDate))) {
                return true;
            }
        }
        return false;
    }

    private static LocalDate scheduleEnd(PlanInput plan) {
        return plan.recurring() == null ? plan.date()
                : Objects.requireNonNullElse(plan.recurring().endDate(), LAST_JOURNAL_DATE);
    }

    private static LocalDate occurrence(PlanInput plan, YearMonth month, LocalDate end) {
        if (plan.recurring() == null) {
            return month.equals(YearMonth.from(plan.date())) ? plan.date() : null;
        }
        LocalDate date = month.atDay(Math.min(plan.recurring().dayOfMonth(), month.lengthOfMonth()));
        return !date.isBefore(plan.date()) && !date.isAfter(end) ? date : null;
    }

    private static boolean samePaymentDetails(PlanInput plan, PlanEvent event) {
        return "PLAN".equals(event.eventKind()) && event.plannedAmount() != null
                && plan.categoryId().equals(event.categoryId()) && plan.type().equals(event.type())
                && plan.priority().equals(event.priority()) && plan.description().equals(event.description())
                && plan.plannedAmount().compareTo(event.plannedAmount()) == 0
                && sameRecurrence(plan.recurring(), event);
    }

    private static boolean sameRecurrence(Recurring recurring, PlanEvent event) {
        if (recurring == null) {
            return event.recurringRuleId() == null;
        }
        return event.recurringRuleId() != null && recurring.frequency().equals(event.recurringFrequency())
                && Objects.equals(recurring.dayOfMonth(), event.recurringDayOfMonth())
                && event.recurringMonthOfYear() == null
                && recurring.startDate().equals(event.recurringStartDate())
                && Objects.equals(recurring.endDate(), event.recurringEndDate());
    }

    static BigDecimal amountOf(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || amount.compareTo(new BigDecimal("100000000000000000")) >= 0
                || amount.stripTrailingZeros().scale() > 2) {
            throw new IllegalArgumentException(PLAN_AMOUNT);
        }
        return amount.setScale(2, RoundingMode.UNNECESSARY);
    }

    static String nameOf(String value) {
        if (value == null || value.isBlank() || value.length() > 255 || value.codePoints().anyMatch(c ->
                Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                        || Character.getType(c) == Character.LINE_SEPARATOR
                        || Character.getType(c) == Character.PARAGRAPH_SEPARATOR)) {
            throw new IllegalArgumentException(PLAN_INVALID_NAME);
        }
        return value.strip();
    }

    static boolean planCategory(Category c) {
        return c.type() != null && TYPES.contains(c.type()) && !"FUND_TRANSFER".equals(c.systemKind());
    }

    static boolean currentPlan(PlanEvent event, String type) {
        return "PLAN".equals(event.eventKind()) && event.type() != null && TYPES.contains(event.type())
                && (type == null || type.equals(event.type()));
    }

    private static List<PlanEvent> matches(PlanInput plan, List<PlanEvent> events) {
        LocalDate end = scheduleEnd(plan);
        String name = normalize(plan.description());
        return events.stream().filter(e -> currentPlan(e, plan.type()))
                .filter(e -> {
                    LocalDate date = occurrence(plan, YearMonth.from(e.date()), end);
                    if (date == null) {
                        return false;
                    }
                    boolean sameDescription = matchesDescription(plan.description(), name, e.description());
                    return sameDescription || (plan.categoryId().equals(e.categoryId()) && date.equals(e.date())
                            && e.plannedAmount() != null && plan.plannedAmount().compareTo(e.plannedAmount()) == 0);
                })
                .sorted(Comparator.comparing(PlanEvent::date).thenComparing(PlanEvent::id))
                .toList();
    }

    private static List<ProjectedMatch> projectedMatches(PlanInput plan, List<IndefinitePlanRule> rules) {
        List<ProjectedMatch> matches = new ArrayList<>();
        for (IndefinitePlanRule rule : rules) {
            LocalDate date = projectedConflictDate(plan, rule);
            if (date != null) {
                matches.add(new ProjectedMatch(rule, date));
            }
        }
        return matches.stream().sorted(Comparator.comparing(ProjectedMatch::date)
                .thenComparing(match -> match.rule().id())).toList();
    }

    private static LocalDate projectedConflictDate(PlanInput plan, IndefinitePlanRule rule) {
        if (!plan.type().equals(rule.type())) {
            return null;
        }
        boolean sameDescription = matchesDescription(plan.description(), normalize(plan.description()), rule.description());
        if (!sameDescription && (!plan.categoryId().equals(rule.categoryId())
                || plan.plannedAmount().compareTo(rule.plannedAmount()) != 0)) {
            return null;
        }

        LocalDate start = rule.startDate();
        if (rule.lastPlannedDate() != null && !rule.lastPlannedDate().isBefore(start)) {
            start = rule.lastPlannedDate().plusDays(1);
        }
        LocalDate end = scheduleEnd(plan);
        YearMonth month = YearMonth.from(plan.date().isAfter(start) ? plan.date() : start);
        YearMonth last = YearMonth.from(end);
        if ("WEEKLY".equals(rule.frequency())) {
            DayOfWeek dow = rule.dayOfWeek() != null
                    ? DayOfWeek.of(rule.dayOfWeek())
                    : rule.startDate().getDayOfWeek();
            for (; !month.isAfter(last); month = month.plusMonths(1)) {
                LocalDate proposed = occurrence(plan, month, end);
                if (proposed == null) {
                    continue;
                }
                if (sameDescription) {
                    LocalDate firstInMonth = month.atDay(1).isBefore(start) ? start : month.atDay(1);
                    LocalDate hit = firstInMonth.with(TemporalAdjusters.nextOrSame(dow));
                    if (YearMonth.from(hit).equals(month) && !hit.isAfter(end)) {
                        return hit;
                    }
                } else if (proposed.getDayOfWeek() == dow && !proposed.isBefore(start)) {
                    return proposed;
                }
            }
            return null;
        }
        int step = 1;
        int shortestMonth = 28;
        if ("YEARLY".equals(rule.frequency())) {
            Month yearlyMonth = Month.of(rule.monthOfYear());
            shortestMonth = yearlyMonth.minLength();
            month = month.plusMonths(Math.floorMod(yearlyMonth.getValue() - month.getMonthValue(), 12));
            step = 12;
        }
        // Different days only collide when both clamp to the end of a short month.
        if (!sameDescription && plan.recurring() != null
                && rule.dayOfMonth() != plan.recurring().dayOfMonth()
                && Math.min(rule.dayOfMonth(), plan.recurring().dayOfMonth()) < shortestMonth) {
            return null;
        }
        for (; !month.isAfter(last); month = month.plusMonths(step)) {
            LocalDate date = month.atDay(Math.min(rule.dayOfMonth(), month.lengthOfMonth()));
            LocalDate proposed = occurrence(plan, month, end);
            if (!date.isBefore(start) && proposed != null && (sameDescription || date.equals(proposed))) {
                return date;
            }
        }
        return null;
    }

    private static boolean matchesDescription(String description, String normalized, String otherDescription) {
        return normalized.isEmpty() ? description.equalsIgnoreCase(otherDescription)
                : containsWords(normalize(otherDescription), normalized);
    }

    private static List<Map<String, Object>> conflictViews(Matches matches) {
        Map<UUID, Map<String, Object>> displayed = new LinkedHashMap<>();
        for (PlanEvent event : matches.events()) {
            UUID id = event.recurringRuleId() == null ? event.id() : event.recurringRuleId();
            displayed.putIfAbsent(id, eventView(event));
        }
        for (ProjectedMatch match : matches.projected()) {
            IndefinitePlanRule rule = match.rule();
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("recurringRuleId", rule.id());
            view.put("date", match.date());
            view.put("name", rule.description());
            view.put("type", rule.type());
            view.put("categoryId", rule.categoryId());
            view.put("amount", rule.plannedAmount().toPlainString());
            view.put("projected", true);
            displayed.putIfAbsent(rule.id(), view);
        }
        return List.copyOf(displayed.values());
    }

    private static boolean hasName(PlanEvent event, String name) {
        String target = normalize(name);
        if (target.isEmpty()) {
            return name.equalsIgnoreCase(event.description()) || name.equalsIgnoreCase(event.categoryName());
        }
        String searchable = normalize(event.description()) + " " + normalize(event.categoryName());
        return containsWords(searchable, target);
    }

    private static boolean containsWords(String searchable, String target) {
        return Arrays.stream(target.split(" ")).allMatch(searchable::contains);
    }

    private static String normalize(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT).replace('ё', 'е')
                .replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    static Map<String, Object> eventView(PlanEvent event) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", event.id());
        view.put("name", displayName(event));
        view.put("date", event.date());
        view.put("type", event.type());
        view.put("categoryId", event.categoryId());
        view.put("kind", event.eventKind());
        if (event.recurringRuleId() != null) {
            view.put("recurringRuleId", event.recurringRuleId());
            view.put("recurringFrequency", event.recurringFrequency());
            view.put("recurringDayOfMonth", event.recurringDayOfMonth());
            view.put("recurringMonthOfYear", event.recurringMonthOfYear());
            if (event.recurringDayOfWeek() != null) {
                view.put("recurringDayOfWeek", event.recurringDayOfWeek());
            }
            view.put("recurringStartDate", event.recurringStartDate());
            view.put("recurringEndDate", event.recurringEndDate());
        }
        BigDecimal amount = "FACT".equals(event.eventKind()) ? event.factAmount() : event.plannedAmount();
        if (amount != null) {
            view.put("amount", amount.toPlainString());
        }
        return view;
    }

    private static String lineOf(PlanInput plan, Category category, PlanSource source, LocalDate today) {
        Recurring recurring = plan.recurring();
        String date = formDate(plan.date(), today);
        String schedule = recurring == null ? PLAN_SINGLE_DATE.formatted(date)
                : PLAN_MONTHLY_LINE.formatted(
                        recurring.dayOfMonth(), date, recurring.endDate() == null
                                ? PLAN_WITHOUT_END : PLAN_UNTIL.formatted(formDate(recurring.endDate(), today)));
        String line = PLAN_LINE.formatted(
                plan.description(), "EXPENSE".equals(plan.type()) ? EXPENSE_WORD : INCOME_WORD,
                plan.plannedAmount().toPlainString(), schedule,
                oneLine(category.name()), CHARACTERS.get(plan.priority()));
        if (source == null) {
            return line;
        }
        var event = source.event();
        String name = displayName(event);
        return line + PLAN_SOURCE_LINE.formatted(
                source.fact() ? PLAN_SOURCE_FACT : PLAN_SOURCE_PLAN, oneLine(name),
                (source.fact() ? event.factAmount() : event.plannedAmount()).toPlainString(), formDate(event.date(), today));
    }

    static String oneLine(String text) {
        return text.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]+", " ");
    }

    static String displayName(PlanEvent event) {
        return event.description() == null || event.description().isBlank() ? event.categoryName() : event.description();
    }

    record ContextQuery(String name, String type, YearMonth month, Boolean includeHistory) {}

    record RowInput(String name, String type, BigDecimal amount, LocalDate date, UUID categoryId,
                    String character, Boolean separatePayment, UUID sourceId, MonthlyRepeat monthly) {}

    record MonthlyRepeat(Integer dayOfMonth, LocalDate endDate) {}

    private record PlanSource(PlanEvent event, boolean fact) {}

    private record DateRange(LocalDate start, LocalDate end) {}

    private record ProjectedMatch(IndefinitePlanRule rule, LocalDate date) {}

    private record Matches(List<PlanEvent> events, List<ProjectedMatch> projected) {
        private boolean isEmpty() {
            return events.isEmpty() && projected.isEmpty();
        }
    }

    private enum RetryCheck { CURRENT, WAITING, STALE }

    @FunctionalInterface
    interface Confirmation {
        Decision confirm(List<String> lines);
    }

    private static final class Draft {
        private final List<Row> rows;
        private boolean approved;
        private boolean started;
        private String closed;

        private Draft(List<Row> rows) {
            this.rows = rows;
        }

        private List<String> lines() {
            return rows.stream().map(row -> row.display).toList();
        }
    }

    private static final class Row {
        private final PlanInput plan;
        private final Category category;
        private final String display;
        private final Matches matches;
        private final boolean separatePayment;
        private final UUID key = UUID.randomUUID();
        private String outcome = "not_sent";
        private UUID eventId;
        private UUID recurringRuleId;
        private String message;

        private Row(PlanInput plan, Category category, String display, Matches matches, boolean separatePayment) {
            this.plan = plan;
            this.category = category;
            this.display = display;
            this.matches = matches;
            this.separatePayment = separatePayment;
        }

        private boolean pending() {
            return outcome.equals("unknown") || outcome.equals("not_sent");
        }

        private Map<String, Object> receipt() {
            Map<String, Object> receipt = new LinkedHashMap<>();
            receipt.put("line", display);
            receipt.put("status", outcome);
            if (eventId != null) {
                receipt.put("eventId", eventId);
                if (recurringRuleId != null) {
                    receipt.put("recurringRuleId", recurringRuleId);
                }
            } else if (message != null) {
                receipt.put("message", message);
            } else if (outcome.equals("not_sent")) {
                receipt.put("message", PLAN_NOT_SENT);
            }
            return receipt;
        }
    }
}
