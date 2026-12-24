package ru.selfin.backend.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import ru.selfin.backend.dto.capital.*;
import ru.selfin.backend.exception.ResourceNotFoundException;
import ru.selfin.backend.model.BalanceCheckpoint;
import ru.selfin.backend.model.CapitalItem;
import ru.selfin.backend.model.CapitalRevaluation;
import ru.selfin.backend.model.FinancialEvent;
import ru.selfin.backend.model.RecurringRule;
import ru.selfin.backend.model.enums.EventType;
import ru.selfin.backend.model.enums.Priority;
import ru.selfin.backend.model.enums.CapitalItemKind;
import ru.selfin.backend.repository.*;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Доменный сервис модуля «Капитал».
 *
 * <p>Все мутации (CRUD по items и revaluations) — {@code @Transactional}.
 * Чтения (summary, trajectory, list, history) — readOnly на классе.
 *
 * <p>Два публичных числа ликвидности, и разница между ними — вклад (спека
 * 2026-08-12-accounts-skeleton-design.md §4.3–§4.4, ANO-9 Task 2.3, ANO-46):
 * <pre>
 *   ликвид(t)        = кассовыйЛиквид(t) + semiLiquidAt(t)   ← экран Капитала
 *   кассовыйЛиквид(t)= freeMoneyAt(t) + noAnchorFallbackAt(t)  ← прогнозы: /strategy, /wishlist
 *   обязательства(t) = creditDebtAt(t) + Σ CapitalItem(LIABILITY)
 * </pre>
 * Кто на каком числе сидит и почему — в Javadoc {@link #cashLiquidAt}.
 * {@code freeMoneyAt}/{@code semiLiquidAt}/{@code creditDebtAt} — {@link AccountBalanceService},
 * единственное место правила «остаток счёта на дату». {@code CapitalService} больше НЕ дублирует
 * это правило инлайн (раньше дублировал — через {@code sumFactByTypeBetween}, у которого не
 * было фильтра {@code wishlistStatus}, см. историю в Javadoc {@link #liquidAt}).
 *
 * <p>Копилки в ликвид отдельно не добавляются. Копилка на счёте — её деньги внутри баланса счёта
 * (спека §3.3, §4.4); копилка без счёта — доля основной карты, её деньги внутри остатка карты
 * (Р10-А, ANO-212). Прибавить их ещё раз значило бы задвоить.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
@Slf4j
public class CapitalService {

    private final CapitalItemRepository itemRepo;
    private final CapitalRevaluationRepository revRepo;
    private final BalanceCheckpointRepository checkpointRepo;
    private final AccountBalanceService accountBalanceService;
    /** ANO-39: «сегодня» приходит извне — иначе календарную логику не проверить детерминированно. */
    private final Clock clock;
    /** Платежи брони, которая гасит долг (V45). */
    private final FinancialEventRepository eventRepo;
    private final RecurringRuleRepository ruleRepo;

    // === CRUD: items ===

    @Transactional
    public CapitalItemDto create(CapitalItemCreateDto dto) {
        CapitalItem item = CapitalItem.builder()
                .kind(dto.kind())
                .name(dto.name())
                .description(dto.description())
                .build();
        item = itemRepo.save(item);

        LocalDate valuedAt = dto.initialValuedAt() != null ? dto.initialValuedAt() : LocalDate.now(clock);
        CapitalRevaluation rev = CapitalRevaluation.builder()
                .itemId(item.getId())
                .value(dto.initialValue())
                .valuedAt(valuedAt)
                .build();
        revRepo.save(rev);

        return toItemDto(item, rev);
    }

    public List<CapitalItemDto> list(CapitalItemKind kind, boolean includeArchived) {
        Map<UUID, BigDecimal> remaining = remainingToday();
        return itemRepo.findAllActive(kind).stream()
                .map(item -> loadAndMap(item, remaining))
                .filter(dto -> includeArchived || !dto.isArchived())
                .toList();
    }

    public CapitalItemDto get(UUID id) {
        CapitalItem item = itemRepo.findActiveById(id)
                .orElseThrow(() -> new ResourceNotFoundException("CapitalItem", id));
        return loadAndMap(item, remainingToday());
    }

    /**
     * Чем гасится долг (V45; разбор s6-mortgage-capital, вариант В): бронь с повтором и ставка, обе ставятся целиком.
     * Привязывает человек — Selfin только предлагает (ответ владельца 05.12).
     *
     * @throws ResponseStatusException 400 у имущества и у серии, что не бронь расхода; 404 — брони нет
     */
    @Transactional
    public CapitalItemDto setPayment(UUID id, DebtPaymentDto dto) {
        CapitalItem item = itemRepo.findActiveById(id)
                .orElseThrow(() -> new ResourceNotFoundException("CapitalItem", id));
        // Бронь ищется до проверок вида: чужая и неизвестная — 404 при любом предмете (TwoPeopleIsolationIT).
        RecurringRule rule = dto.ruleId() == null ? null : ruleRepo.findById(dto.ruleId())
                .filter(r -> !r.isDeleted())
                .orElseThrow(() -> new ResourceNotFoundException("RecurringRule", dto.ruleId()));
        if (item.getKind() != CapitalItemKind.LIABILITY) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "payment applies to a debt only");
        }
        // Только бронь: к ожиданию встаёт любая трата его категории, и она ушла бы в тело долга.
        if (rule != null && (rule.getEventType() != EventType.EXPENSE || rule.getPriority() != Priority.HIGH)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "a debt is paid by a booked expense series");
        }
        item.setPaymentRuleId(dto.ruleId());
        item.setRate(dto.rate());
        return loadAndMap(itemRepo.save(item), remainingToday());
    }

    /** Брони с повтором, которыми можно гасить долг: живые серии расходов, не закончившиеся до сегодня. */
    public List<DebtPaymentOptionDto> paymentOptions() {
        return ruleRepo.findLiveExpenseRules(LocalDate.now(clock)).stream()
                .map(r -> new DebtPaymentOptionDto(r.getId(), ruleName(r), r.getPlannedAmount()))
                .toList();
    }

    /** Имя серии, как у её строки в журнале: описание, без него — категория. */
    private static String ruleName(RecurringRule r) {
        if (r.getDescription() != null && !r.getDescription().isBlank()) return r.getDescription();
        return r.getCategory() != null ? r.getCategory().getName() : "";
    }

    @Transactional
    public CapitalItemDto update(UUID id, CapitalItemUpdateDto dto) {
        CapitalItem item = itemRepo.findActiveById(id)
                .orElseThrow(() -> new ResourceNotFoundException("CapitalItem", id));
        if (dto.name() != null) item.setName(dto.name());
        if (dto.description() != null) item.setDescription(dto.description());
        return loadAndMap(itemRepo.save(item), remainingToday());
    }

    @Transactional
    public void delete(UUID id) {
        CapitalItem item = itemRepo.findActiveById(id)
                .orElseThrow(() -> new ResourceNotFoundException("CapitalItem", id));
        item.setDeleted(true);
        itemRepo.save(item);
    }

    // === CRUD: revaluations ===

    @Transactional
    public CapitalRevaluationDto addRevaluation(UUID itemId, CapitalRevaluationCreateDto dto) {
        CapitalItem item = itemRepo.findActiveById(itemId)
                .orElseThrow(() -> new ResourceNotFoundException("CapitalItem", itemId));

        LocalDate valuedAt = dto.valuedAt() != null ? dto.valuedAt() : LocalDate.now(clock);
        CapitalRevaluation rev = CapitalRevaluation.builder()
                .itemId(item.getId())
                .value(dto.value())
                .valuedAt(valuedAt)
                .note(dto.note())
                .build();
        return toRevDto(revRepo.save(rev));
    }

    public List<CapitalRevaluationDto> getHistory(UUID itemId) {
        return revRepo.findHistoryByItemId(itemId).stream().map(this::toRevDto).toList();
    }

    @Transactional
    public CapitalRevaluationDto updateRevaluation(UUID id, CapitalRevaluationUpdateDto dto) {
        CapitalRevaluation rev = revRepo.findActiveById(id)
                .orElseThrow(() -> new ResourceNotFoundException("CapitalRevaluation", id));
        if (dto.value() != null) rev.setValue(dto.value());
        if (dto.valuedAt() != null) rev.setValuedAt(dto.valuedAt());
        if (dto.note() != null) rev.setNote(dto.note());
        return toRevDto(revRepo.save(rev));
    }

    @Transactional
    public void deleteRevaluation(UUID id) {
        CapitalRevaluation rev = revRepo.findActiveById(id)
                .orElseThrow(() -> new ResourceNotFoundException("CapitalRevaluation", id));
        rev.setDeleted(true);
        revRepo.save(rev);
    }

    // === aggregates ===

    public CapitalSummaryDto summary() {
        LocalDate today = LocalDate.now(clock);

        BigDecimal liquid = liquidAt(today);
        Map<CapitalItemKind, BigDecimal> sums = sumByKindAt(today);
        BigDecimal assetsTotal = sums.getOrDefault(CapitalItemKind.ASSET, BigDecimal.ZERO);
        // Р7: долг по картам — один снимок на сводку (ревью Codex на #135). Строка «Долги по картам»
        // обязана сойтись с обязательствами, а второй расчёт мог увидеть другую сверку кредитки.
        BigDecimal cardDebts = accountBalanceService.creditDebtAt(today);
        BigDecimal liabilitiesTotal = liabilities(sums, cardDebts);
        BigDecimal total = liquid.add(assetsTotal).subtract(liabilitiesTotal);

        List<CapitalItemDto> items = list(null, true); // все, включая архивные — UI решит

        BigDecimal capitalMonthAgo   = pointAt(today.minusMonths(1)).capital();
        BigDecimal capitalQuarterAgo = pointAt(today.minusMonths(3)).capital();
        BigDecimal capitalYearAgo    = pointAt(today.minusYears(1)).capital();

        return new CapitalSummaryDto(
                total, liquid, assetsTotal, liabilitiesTotal, cardDebts, items,
                new CapitalSummaryDto.Deltas(
                        total.subtract(capitalMonthAgo),
                        total.subtract(capitalQuarterAgo),
                        total.subtract(capitalYearAgo)));
    }

    public CapitalTrajectoryDto trajectory(LocalDate from, LocalDate to) {
        LocalDate today = LocalDate.now(clock);
        LocalDate effectiveTo = to != null ? to : today;
        LocalDate effectiveFrom = from != null
                ? from
                : revRepo.findEarliestValuedAt()
                    .orElseGet(() -> checkpointRepo.findTopByOrderByDateAsc()
                        .map(BalanceCheckpoint::getDate)
                        .orElse(today));
        if (effectiveFrom.isAfter(effectiveTo)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "from must be <= to");
        }

        List<LocalDate> points = buildMonthEndPoints(effectiveFrom, effectiveTo);
        if (points.isEmpty() || !points.get(points.size() - 1).equals(today)) {
            points.add(today);
        }

        // Строки читаются один раз на весь путь: запрос на точку делал его дороже с каждым месяцем истории (ANO-117).
        AccountBalanceService balances = accountBalanceService.history();
        List<CapitalSnapshotProjection> valuations = revRepo.findLiveValuations();
        DebtRows debts = debtRows(valuations, Collections.max(points));
        return new CapitalTrajectoryDto(points.stream()
                .map(t -> pointAt(t, latest(valuations, t), debts, balances))
                .toList());
    }

    /**
     * Самая ранняя дата переоценки капитала. Null если переоценок нет.
     * Используется StrategyTimelineService.firstActivityMonth().
     */
    public Optional<LocalDate> findEarliestRevaluationDate() {
        return revRepo.findEarliestValuedAt();
    }

    // === helpers ===

    /** Капитал на одну дату; {@link #trajectory} считает точки тем же расчётом, но строки берёт из памяти. */
    CapitalTrajectoryDto.Point pointAt(LocalDate t) {
        List<CapitalSnapshotProjection> snapshot = revRepo.snapshotAt(t);
        return pointAt(t, snapshot, debtRows(snapshot, t), accountBalanceService);
    }

    private CapitalTrajectoryDto.Point pointAt(LocalDate t, List<CapitalSnapshotProjection> snapshot, DebtRows debts,
                                               AccountBalanceService balances) {
        BigDecimal cash = balances.accountsBalanceAt(t);
        BigDecimal liquid = cash.add(balances.semiLiquidAt(t));
        Map<CapitalItemKind, BigDecimal> sums = sumByKind(snapshot, linkedDebts(t, snapshot, debts, balances));
        BigDecimal assets = sums.getOrDefault(CapitalItemKind.ASSET, BigDecimal.ZERO);
        BigDecimal liabilities = liabilities(sums, balances.creditDebtAt(t));
        return new CapitalTrajectoryDto.Point(
                t, liquid.add(assets).subtract(liabilities), liquid, assets, liabilities, cash);
    }

    /** Срез на дату из всех оценок ({@link CapitalRevaluationRepository#findLiveValuations}): у предмета — последняя не позже неё. */
    private static List<CapitalSnapshotProjection> latest(List<CapitalSnapshotProjection> valuations, LocalDate t) {
        Map<UUID, CapitalSnapshotProjection> byItem = new LinkedHashMap<>();
        for (CapitalSnapshotProjection v : valuations) {
            if (!v.getValuedAt().isAfter(t)) byItem.putIfAbsent(v.getItemId(), v);
        }
        return List.copyOf(byItem.values());
    }

    private Map<CapitalItemKind, BigDecimal> sumByKindAt(LocalDate t) {
        List<CapitalSnapshotProjection> snapshot = revRepo.snapshotAt(t);
        return sumByKind(snapshot, linkedDebts(t, snapshot, debtRows(snapshot, t), accountBalanceService));
    }

    private static Map<CapitalItemKind, BigDecimal> sumByKind(List<CapitalSnapshotProjection> snapshot, List<LinkedDebt> debts) {
        Map<CapitalItemKind, BigDecimal> result = new HashMap<>();
        for (CapitalSnapshotProjection p : snapshot) {
            result.merge(p.getKind(), p.getValue(), BigDecimal::add);
        }
        // V45: долг с привязанной бронью и ставкой — оценка минус тело платежей после неё.
        for (LinkedDebt d : debts) {
            result.merge(CapitalItemKind.LIABILITY, d.remaining().subtract(d.valued()), BigDecimal::add);
        }
        return result;
    }

    /**
     * Долг с привязанной бронью и ставкой на дату (V45; разбор s6-mortgage-capital, вариант В): последняя оценка не
     * позже даты и внесённые после неё платежи брони — записью или обновлением остатка основной (решение 82) — суммой
     * по месяцам.
     *
     * <p>Одно правило «долг на дату» для «Капитала» ({@link #sumByKindAt}, строка долга) и для капитала вперёд
     * ({@code BaselineTimelineBuilder}) — разъехавшись, они дали бы шов в точке «сегодня» (ответ владельца 05.12:
     * «двигай долг и до сегодня»).
     */
    public record LinkedDebt(UUID itemId, UUID ruleId, BigDecimal rate, BigDecimal valued, LocalDate valuedAt,
                             SortedMap<YearMonth, BigDecimal> paid) {

        /** Остаток: оценка минус тело внесённых платежей. */
        public BigDecimal remaining() {
            return DebtPaydown.remaining(valued, rate, paid);
        }

        /** Остаток, если к внесённым добавить платежи {@code ahead} — суммой по месяцам. */
        public BigDecimal remainingWith(Map<YearMonth, BigDecimal> ahead) {
            TreeMap<YearMonth, BigDecimal> all = new TreeMap<>(paid);
            ahead.forEach((month, amount) -> all.merge(month, amount, BigDecimal::add));
            return DebtPaydown.remaining(valued, rate, all);
        }
    }

    /** Долги с привязанной бронью и ставкой на дату {@code t} — см. {@link LinkedDebt}. */
    public List<LinkedDebt> linkedDebtsAt(LocalDate t) {
        List<CapitalSnapshotProjection> snapshot = revRepo.snapshotAt(t);
        return linkedDebts(t, snapshot, debtRows(snapshot, t), accountBalanceService);
    }

    /**
     * Строки, которыми гасятся долги с привязанной бронью: записанные платежи и брони, которые могло снять обновление
     * остатка. Что из них успело к дате, решает {@link #linkedDebts}: одно правило и для даты, и для всего графика.
     */
    private record DebtRows(List<CapitalItem> debts, List<FinancialEventRepository.RulePayment> recorded,
                            List<FinancialEventRepository.RulePayment> bookings) {}

    /** Платежи на даты по {@code to} — от самой ранней из этих оценок долга. */
    private DebtRows debtRows(List<CapitalSnapshotProjection> valuations, LocalDate to) {
        List<CapitalItem> debts = itemRepo.findLinkedDebts();
        Set<UUID> ids = debts.stream().map(CapitalItem::getId).collect(Collectors.toSet());
        LocalDate from = valuations.stream().filter(v -> ids.contains(v.getItemId()))
                .map(CapitalSnapshotProjection::getValuedAt).min(Comparator.naturalOrder()).orElse(null);
        if (from == null) return new DebtRows(List.of(), List.of(), List.of());

        Set<UUID> ruleIds = debts.stream().map(CapitalItem::getPaymentRuleId).collect(Collectors.toSet());
        List<FinancialEventRepository.RulePayment> recorded = new ArrayList<>(eventRepo.findRuleFactPayments(ruleIds, from, to));
        recorded.addAll(eventRepo.findRulePlanPayments(ruleIds, from, to));
        return new DebtRows(debts, recorded, bookings(ruleIds, from));
    }

    private List<LinkedDebt> linkedDebts(LocalDate t, List<CapitalSnapshotProjection> snapshot, DebtRows rows,
                                         AccountBalanceService balances) {
        if (rows.debts().isEmpty()) return List.of();
        Map<UUID, CapitalSnapshotProjection> valued = new HashMap<>();
        for (CapitalSnapshotProjection p : snapshot) valued.put(p.getItemId(), p);

        // Записанное позже даты в ней ещё не оплачено; бронь без записи оплатило обновление остатка — последнее на дату.
        List<FinancialEventRepository.RulePayment> payments = new ArrayList<>(
                rows.recorded().stream().filter(p -> !p.getRecordedOn().isAfter(t)).toList());
        balances.defaultAccount().flatMap(a -> balances.anchorAt(a, t))
                .map(c -> PocketInputAssembler.releasedBefore(c.getDate(), LocalDate.now(clock)))
                .ifPresent(before -> rows.bookings().stream().filter(b -> b.getDate().isBefore(before)).forEach(payments::add));

        List<LinkedDebt> out = new ArrayList<>();
        for (CapitalItem d : rows.debts()) {
            CapitalSnapshotProjection v = valued.get(d.getId());
            if (v == null) continue;   // на эту дату оценки ещё нет
            // Платёж в день оценки уже в ней: человек вводит число банка после платежа. Досрочка — и записанная
            // не позже оценки: окно запроса — от самой ранней оценки, оценка этого долга может быть позже.
            TreeMap<YearMonth, BigDecimal> paid = new TreeMap<>();
            for (FinancialEventRepository.RulePayment p : payments) {
                if (p.getRuleId().equals(d.getPaymentRuleId()) && p.getDate().isAfter(v.getValuedAt())
                        && p.getRecordedOn().isAfter(v.getValuedAt())) {
                    paid.merge(YearMonth.from(p.getDate()), p.getAmount(), BigDecimal::add);
                }
            }
            out.add(new LinkedDebt(d.getId(), d.getPaymentRuleId(), d.getRate(), v.getValue(), v.getValuedAt(), paid));
        }
        return out;
    }

    /** Записи нет — платёж стоит датой брони. */
    private record ReleasedPayment(UUID getRuleId, LocalDate getDate, BigDecimal getAmount)
            implements FinancialEventRepository.RulePayment {
        @Override
        public LocalDate getRecordedOn() {
            return getDate;
        }
    }

    /**
     * Платежи без записи (решение 82): брони серий с прошедшей датой — остатком, не покрытым записями. Снимает их
     * обновление остатка основной; отбор — тот же, что у «Свободно» ({@code PocketInputAssembler}, шаг 3): тело долга
     * уходит ровно с той брони, которую ядро больше не держит, — платёж не пропадает и не считается дважды. Здесь —
     * все такие брони, какие из них сняты к дате — в {@link #linkedDebts}; записи — все, и поздние: записанное стоит
     * своей датой.
     */
    private List<FinancialEventRepository.RulePayment> bookings(Set<UUID> ruleIds, LocalDate after) {
        List<FinancialEvent> plans = eventRepo.findOverdueMandatoryExpenses(after, LocalDate.now(clock)).stream()
                .filter(e -> e.getRecurringRule() != null && ruleIds.contains(e.getRecurringRule().getId()))
                .filter(e -> e.getFactAmount() == null)   // факт на самой строке — уже в findRulePlanPayments
                .toList();
        if (plans.isEmpty()) return List.of();
        Map<UUID, BigDecimal> settled = PlanRemainder.settledByAggregates(
                eventRepo.findFactAggregatesByPlanIds(plans.stream().map(FinancialEvent::getId).toList()));
        return plans.stream()
                .<FinancialEventRepository.RulePayment>map(e -> new ReleasedPayment(e.getRecurringRule().getId(), e.getDate(),
                        PlanRemainder.of(e.getPlannedAmount(), settled.get(e.getId()))))
                .toList();
    }

    /** Остаток каждого долга с привязанной бронью на сегодня — строке долга на «Капитале». */
    private Map<UUID, BigDecimal> remainingToday() {
        Map<UUID, BigDecimal> out = new HashMap<>();
        for (LinkedDebt d : linkedDebtsAt(LocalDate.now(clock))) out.put(d.itemId(), d.remaining());
        return out;
    }

    /** Обязательства: статьи-долги плюс долг по кредитным картам — от лимита и доступного (спека §4.4). */
    private static BigDecimal liabilities(Map<CapitalItemKind, BigDecimal> sums, BigDecimal cardDebts) {
        return sums.getOrDefault(CapitalItemKind.LIABILITY, BigDecimal.ZERO).add(cardDebts);
    }

    /**
     * Жидкий баланс на дату {@code t} (спека §4.4, ANO-9 Task 2.3):
     * <pre>
     *   ликвид(t) = freeMoneyAt(t) + semiLiquidAt(t) + noAnchorFallbackAt(t)
     *             + Σ копилок-конвертов на дату t
     * </pre>
     * Публичный API для согласования с другими сервисами (например, StrategyTimelineService
     * использует этот метод для seed {@code balanceConfirmed}).
     *
     * <p><b>История правки.</b> До ANO-9 Task 2.3 счёт считался инлайн через
     * {@code checkpointRepo.findTopByDateLessThanEqualOrderByDateDesc(t)} +
     * {@code eventRepo.sumFactByTypeBetween(...)} — второй запрос НЕ фильтровал
     * {@code wishlistStatus}, в отличие от {@link AccountBalanceService#balanceAt} /
     * {@link PocketEngine#calculate}, которые факты по хотелкам из баланса исключают
     * сознательно. Из-за этого факт по хотелке (нечастый, но реальный случай — см.
     * {@code FinancialEventService}, хотелки конвертируются с сохранением факта) молча
     * уменьшал/увеличивал ликвид капитала, хотя кармашек его игнорировал — капитал и кармашек
     * показывали разную ликвидность на одних и тех же данных. Переход на
     * {@code accountBalanceService.freeMoneyAt} убирает дублирование правила отбора фактов
     * (теперь оно живёт только в {@link AccountBalanceService#factsDelta}) и синхронизирует
     * это поведение с кармашком.
     *
     * <p><b>{@code noAnchorFallbackAt} — правка того же ревью, что нашла дефект выше.</b>
     * Первая версия перехода на {@code freeMoneyAt} без этого слагаемого молча ЗАВЕЛА новый
     * дефект вместо старого: {@code balanceAt} без чекпоинта возвращает ноль (§6 спеки — счёт
     * без чекпоинта «молчит»), а не сумму фактов с нулевой базы, как раньше делал
     * {@code EPOCH_SENTINEL}-фолбэк старой формулы и как до сих пор делает
     * {@link PocketEngine#calculate} для кармашка (ANO-28: у пользователя без единого введённого
     * остатка вся история фактов не должна исчезнуть из числа). На реальных данных (факт дохода
     * 90 000, чекпоинта нет) ликвид капитала обнулялся вместо 90 000 — капитал и кармашек снова
     * разошлись, ровно там, где пользователь новый. {@link AccountBalanceService#noAnchorFallbackAt}
     * возвращает эту сумму ТОЛЬКО когда у дефолтного счёта нет чекпоинта — иначе ноль, без
     * двойного счёта поверх {@code freeMoneyAt}.
     */
    public BigDecimal liquidAt(LocalDate t) {
        return cashLiquidAt(t).add(accountBalanceService.semiLiquidAt(t));
    }

    /**
     * Кассовый ликвид на дату {@code t} — то же, что {@link #liquidAt}, но <b>БЕЗ вкладов</b>
     * (ANO-46, решение пользователя 2026-08-15):
     * <pre>
     *   кассовыйЛиквид(t) = freeMoneyAt(t) + noAnchorFallbackAt(t)
     * </pre>
     *
     * <p><b>Копилки без счёта отдельно не прибавляются</b> (Р10-А, ANO-212): их деньги лежат на
     * основной карте и уже сидят в её остатке — перевод в копилку остаток не двигает. Прибавка
     * копилок сверху задваивала их, как только карту сверяли числом банка.
     *
     * <p><b>Зачем два числа.</b> Спека §4.3 сознательно держит вклад вне основного числа
     * кармашка: он показывается отдельной сноской мелким шрифтом, потому что вкладом не
     * планируют жить. Но кассовый график стратегии и зоны риска хотелок сидели на
     * {@link #liquidAt} — и вклад молча оказывался в кумулятивном балансе как обычные
     * деньги. Одна сущность считалась по-разному на соседних экранах: человек, проедающий
     * 10 000 в месяц при вкладе 1 500 000, не получал предупреждения о разрыве ближайшие
     * 12 лет, хотя кармашек показывал ему только остаток карты.
     *
     * <p>Формулировка решения: «Вклад, конечно, может помочь пережить месяц, но это должно
     * быть осознанным решением пользователя, а не предполагаемое действие». Поэтому вклад
     * остался ровно в одном месте — на экране Капитала ({@link #liquidAt}, §4.4), где он и
     * есть имущество. Все прогнозные потребители переведены сюда:
     * {@link BaselineTimelineBuilder} (кассовый график /strategy) и
     * {@link WishlistSimulationService} (в том числе «потолок кредита» — он падает, и это
     * принято осознанно).
     *
     * <p>Дефект не проявлялся до чанка 3 только потому, что DEPOSIT-счёт нечем было создать:
     * CRUD появляется в этом же чанке.
     */
    public BigDecimal cashLiquidAt(LocalDate t) {
        return accountBalanceService.accountsBalanceAt(t);
    }

    private List<LocalDate> buildMonthEndPoints(LocalDate from, LocalDate to) {
        List<LocalDate> result = new ArrayList<>();
        YearMonth ym = YearMonth.from(from);
        YearMonth toYm = YearMonth.from(to);
        while (!ym.isAfter(toYm)) {
            LocalDate eom = ym.atEndOfMonth();
            if (!eom.isBefore(from) && !eom.isAfter(to)) result.add(eom);
            ym = ym.plusMonths(1);
        }
        return result;
    }

    /** {@code remaining} — остатки долгов с привязанной бронью на сегодня ({@link #remainingToday}). */
    private CapitalItemDto loadAndMap(CapitalItem item, Map<UUID, BigDecimal> remaining) {
        List<CapitalRevaluation> history = revRepo.findHistoryByItemId(item.getId());
        CapitalRevaluation last = history.isEmpty() ? null : history.get(0);
        CapitalItemDto dto = toItemDto(item, last);
        BigDecimal moved = remaining.get(item.getId());
        if (moved == null) return dto;
        // В архив уводит только «Погасил»: долг, растаявший до нуля по расчёту, остаётся на виду до числа банка.
        return new CapitalItemDto(dto.id(), dto.kind(), dto.name(), dto.description(), dto.createdAt(),
                moved, dto.lastValuedAt(), dto.isArchived(), dto.rate(), dto.paymentRuleId());
    }

    private CapitalItemDto toItemDto(CapitalItem item, CapitalRevaluation last) {
        BigDecimal currentValue = last != null ? last.getValue() : BigDecimal.ZERO;
        LocalDate lastValuedAt = last != null ? last.getValuedAt() : null;
        boolean isArchived = currentValue.signum() == 0;
        return new CapitalItemDto(
                item.getId(), item.getKind(), item.getName(), item.getDescription(),
                item.getCreatedAt().toInstant(ZoneOffset.UTC),
                currentValue, lastValuedAt, isArchived, item.getRate(), item.getPaymentRuleId());
    }

    private CapitalRevaluationDto toRevDto(CapitalRevaluation r) {
        return new CapitalRevaluationDto(
                r.getId(), r.getItemId(), r.getValue(), r.getValuedAt(), r.getNote(),
                r.getCreatedAt().toInstant(ZoneOffset.UTC));
    }
}
