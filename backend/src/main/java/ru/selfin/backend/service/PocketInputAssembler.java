package ru.selfin.backend.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import ru.selfin.backend.dto.CategoryForecastDto;
import ru.selfin.backend.dto.MonthlyForecastDto;
import ru.selfin.backend.dto.pocket.EventSnapshot;
import ru.selfin.backend.dto.pocket.FallbackKind;
import ru.selfin.backend.dto.pocket.PocketInput;
import ru.selfin.backend.dto.pocket.PocketScope;
import ru.selfin.backend.dto.pocket.SandboxRef;
import ru.selfin.backend.dto.pocket.SyntheticKind;
import ru.selfin.backend.model.BalanceCheckpoint;
import ru.selfin.backend.model.EventKind;
import ru.selfin.backend.model.FinancialEvent;
import ru.selfin.backend.model.TargetFund;
import ru.selfin.backend.model.enums.FundPurchaseType;
import ru.selfin.backend.model.enums.WishlistStatus;
import ru.selfin.backend.repository.FinancialEventRepository;
import ru.selfin.backend.repository.TargetFundRepository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Сборка входа движка кармашка: lazy-extend recurring, резолюция горизонта, выборки,
 * прогноз, буфер (спека pocket-core §2–§4; выделено из PocketService по спеке sandbox §3,
 * чтобы GET /pocket и POST /pocket/sandbox собирали вход ОДНИМ кодом).
 */
@Component
@RequiredArgsConstructor
@Slf4j
@Transactional(readOnly = true)
public class PocketInputAssembler {

    /** Кап поиска следующего дохода (спека §4): дальше квартала — не «период до дохода». */
    static final int NEXT_INCOME_SEARCH_DAYS = 92;
    static final int FALLBACK_HORIZON_DAYS = 30;
    /** Дата «с начала времён» для выборки фактов без чекпоинта. */
    private static final LocalDate EPOCH = LocalDate.of(2000, 1, 1);

    private final FinancialEventRepository eventRepository;
    private final PredictionService predictionService;
    private final RecurringRuleService recurringRuleService;
    private final TargetFundRepository fundRepository;
    private final ru.selfin.backend.repository.CategoryRepository categoryRepository;
    private final AccountBalanceService accountBalanceService;

    /**
     * Результат сборки: вход движка + что фактически развёрнуто в baseline
     * (операциональный ключ правил §9 sandbox; порядок вставки сохраняется)
     * + разрешённые даты доходов.
     *
     * @param incomeDates даты доходов для раскладки взносов, уже с учётом фильтра
     *                    «основной доход» (ANO-35). Отдаются наружу, чтобы примерка
     *                    раскладывала взносы ТЕМИ ЖЕ днями, что и baseline — иначе
     *                    exclude+tryOn одной копилки давал расхождение на ровном месте.
     * @param forecastByCategory прогноз сверх плана по месяцам и категориям — те же суммы,
     *                    что во входе ядра (Р1): «Стратегия» показывает их строками разбивки
     *                    месяца. Текущий месяц — по дневному темпу, будущие — медиана минус план
     * @param plannedFunds зафиксированные копилки-накопления с датой — в плане ядра, даже когда
     *                    держать по ним нечего: накоплено до цели или срок в этом месяце. В
     *                    {@code baselineRefs} такие не попадают — для примерки они не сидят в
     *                    траектории (§9 sandbox). «Что с капиталом» берёт отсюда, что ядро копилку
     *                    знает и её взносы по оси счёта — его строки, пусть и пустые (Р1)
     */
    public record Assembled(PocketInput input, Map<SandboxRef, List<EventSnapshot>> baselineRefs,
                            List<LocalDate> incomeDates,
                            Map<java.time.YearMonth, Map<String, BigDecimal>> forecastByCategory,
                            java.util.Set<UUID> plannedFunds) {

        /** Без раскладки прогноза и копилок плана — примерке и её тестам они не нужны. */
        public Assembled(PocketInput input, Map<SandboxRef, List<EventSnapshot>> baselineRefs,
                         List<LocalDate> incomeDates) {
            this(input, baselineRefs, incomeDates, Map.of(), java.util.Set.of());
        }

        /** Без копилок плана — тестам сборки «Стратегии», которым они не нужны. */
        public Assembled(PocketInput input, Map<SandboxRef, List<EventSnapshot>> baselineRefs,
                         List<LocalDate> incomeDates,
                         Map<java.time.YearMonth, Map<String, BigDecimal>> forecastByCategory) {
            this(input, baselineRefs, incomeDates, forecastByCategory, java.util.Set.of());
        }
    }

    public Assembled build(PocketScope scope, LocalDate asOfDate) {
        // 0. Материализация recurring-правил ДО резолюции горизонта (ANO-14 §6):
        //    нематериализованный доход не должен ронять NEXT/SECOND_INCOME в фолбэк,
        //    а расходы за пределами сгенерированных строк — теряться из траектории.
        //    Сбой продления не роняет чтение и не прячет платежи: недописанное считается в памяти (REQUIRES_NEW,
        //    зеркально FundPlannerService; спека 2026-12-18-recurring-extend-fallback-design.md).
        LocalDate through = PocketScope.maxEnd(asOfDate);
        List<FinancialEvent> unsaved = List.of();
        try {
            recurringRuleService.extendIndefiniteRules(through);
        } catch (Exception e) {
            log.error("Lazy-extend of indefinite rules failed; pocket counts unsaved occurrences", e);
            unsaved = recurringRuleService.unsavedOccurrences(through);
        }
        return buildFromOccurrences(scope, asOfDate, unsaved);
    }

    Assembled buildFromOccurrences(PocketScope scope, LocalDate asOfDate) {
        return buildFromOccurrences(scope, asOfDate, List.of());
    }

    /**
     * @param unsaved строки бессрочных серий, которые продление не записало (его сбой): идут туда же, куда шли бы
     *                записанные, — в путь денег, даты доходов и планы месяцев прогноза. Без {@code id}, как синтетика.
     */
    private Assembled buildFromOccurrences(PocketScope scope, LocalDate asOfDate, List<FinancialEvent> unsaved) {
        // Один раз на запрос: считать ли доходом только размеченные категории (ANO-35).
        boolean onlyPrimary = categoryRepository.existsByPrimaryIncomeTrueAndDeletedFalse();

        // 1. Горизонт (спека §4)
        FallbackKind fallback = FallbackKind.NONE;
        LocalDate horizonEnd;
        switch (scope.type()) {
            case NEXT_INCOME -> {
                List<LocalDate> dates = incomeDates(asOfDate, onlyPrimary, unsaved);
                if (!dates.isEmpty()) {
                    horizonEnd = dates.get(0);
                } else {
                    horizonEnd = asOfDate.plusDays(FALLBACK_HORIZON_DAYS);
                    fallback = FallbackKind.NO_INCOMES;
                }
            }
            case SECOND_INCOME -> {
                List<LocalDate> dates = incomeDates(asOfDate, onlyPrimary, unsaved);
                if (dates.size() >= 2) {
                    horizonEnd = dates.get(1);
                } else if (dates.size() == 1) {
                    // Второго дохода нет — горизонт всё равно накрывает известный первый
                    // и тянется минимум на 30 дней (правдивый label, ANO-14 §4).
                    LocalDate floor = asOfDate.plusDays(FALLBACK_HORIZON_DAYS);
                    horizonEnd = dates.get(0).isAfter(floor) ? dates.get(0) : floor;
                    fallback = FallbackKind.SECOND_NOT_FOUND;
                } else {
                    horizonEnd = asOfDate.plusDays(FALLBACK_HORIZON_DAYS);
                    fallback = FallbackKind.NO_INCOMES;
                }
            }
            case MONTHS -> horizonEnd = asOfDate.plusMonths(scope.months());
            case DATE -> {
                horizonEnd = scope.date();
                if (!horizonEnd.isAfter(asOfDate) || horizonEnd.isAfter(PocketScope.maxEnd(asOfDate))) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "DATE scope must be in the future and not past the end of the 36th month");
                }
            }
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown scope");
        }

        // 2. Чекпоинт и события (баланс + траектория; диапазон — до конца хвоста §3.9).
        //    Якорь берётся у ДЕФОЛТНОГО СЧЁТА (accountBalanceService.anchorAt), а не как
        //    раньше — «глобально последний чекпоинт по всей таблице». Прежний
        //    checkpointRepository.findTopByOrderByDateDesc() не фильтровал ни по природе
        //    счёта, ни по track_balance, ни по удалению: победивший чекпоинт мог принадлежать
        //    вкладу, кредитке или конверту без слежения, и их остаток молча становился
        //    currentBalance движка (найдено ревью на реальных данных: вклад, переякоренный
        //    позже карты, поднимал «свободные деньги» с 38 000 до 338 000 — не экзотика,
        //    а конфигурация владельца из спеки §6, основная карта + конверты + вклад).
        //    Отсутствие чекпоинта — ОТДЕЛЬНЫЙ, сознательно сохранённый случай (ANO-28): ниже
        //    события выбираются от EPOCH на нулевую базу, чтобы у пользователя без единого
        //    введённого остатка вся история фактов не исчезла из числа. Это поведение
        //    зафиксировано PocketInputAssemblerAnchorRegressionTest и НЕ меняется этой правкой.
        Optional<BalanceCheckpoint> checkpoint = accountBalanceService.defaultAccount()
                .flatMap(a -> accountBalanceService.anchorAt(a, asOfDate));
        LocalDate from = checkpoint.map(BalanceCheckpoint::getDate).orElse(EPOCH);
        FundLinks links = accountBalanceService.fundLinks();
        LocalDate trajectoryEnd = PocketEngine.trajectoryEnd(asOfDate, horizonEnd);
        List<FinancialEvent> found = eventRepository.findAllByDeletedFalseAndDateBetween(from, trajectoryEnd);
        List<EventSnapshot> events = new ArrayList<>(Stream.concat(found.stream(), within(unsaved, from, trajectoryEnd))
                .map(e -> EventSnapshot.from(e, links.leavesCard(e))).toList());

        // Операциональные refs baseline (§9 sandbox): датированные FIXED-неконвертированные
        // события-хотелки, реально сидящие в траектории. Фильтр обязан зеркалить движковый
        // isPendingPlan + allowedInTrajectory: событие с фактом в траекторию не попадает,
        // значит и в baselineRefs ему нельзя (иначе exclude чанка 2 «вернёт» несуществующее).
        Map<SandboxRef, List<EventSnapshot>> baselineRefs = new LinkedHashMap<>();
        java.util.function.Predicate<EventSnapshot> pendingPlan = e -> e.date() != null
                && e.factAmount() == null && e.eventKind() == EventKind.PLAN
                && e.status() == ru.selfin.backend.model.enums.EventStatus.PLANNED;
        events.stream()
                .filter(e -> e.wishlistStatus() == WishlistStatus.FIXED && !e.converted()
                        && pendingPlan.test(e) && e.date().isAfter(asOfDate))
                .forEach(e -> baselineRefs.put(SandboxRef.event(e.id()), List.of(e)));

        // 2а. Резервирование датированных FIXED-копилок (спека sandbox §6): SAVINGS,
        //     неконвертированные, с положительным остатком и целью не в текущем месяце.
        //     Взносы = остаток / n той же раскладкой, что примерка. CREDIT-фонды не
        //     резервируются: их поток начинается с покупки (recurring PMT при конверсии).
        List<TargetFund> reservable = fundRepository
                .findByWishlistStatusAndDeletedFalse(WishlistStatus.FIXED).stream()
                .filter(f -> f.getPurchaseType() == FundPurchaseType.SAVINGS
                        && f.getTargetDate() != null && f.getTargetAmount() != null
                        && f.getConvertedToEventId() == null && f.getConvertedToFundId() == null)
                .toList();
        // День взноса = первый доход месяца, с тем же фильтром «основного дохода» (ANO-35):
        // откладывают с зарплаты, а не со случайного возврата долга. Список считается
        // ВСЕГДА и уезжает в Assembled — примерка обязана раскладывать взносы теми же днями.
        List<LocalDate> allIncomes = plannedIncomeDates(asOfDate, trajectoryEnd, onlyPrimary, Pageable.unpaged(), unsaved);
        // Срез 6, п. 3 (ловушка ANO-207): у цели стоят плановые переводы вперёд — взносы уже в плане, ядро держит
        // их строками; своих поверх — «Свободно» уменьшилось бы дважды. Старые решённые без переводов — как раньше.
        Set<UUID> plannedByTransfers = new java.util.HashSet<>(eventRepository.findFundIdsWithPlannedTransfersFrom(asOfDate));
        // Строки в памяти (сбой продления) — условием того же запроса: план-перевод не раньше сегодня. Иначе цель, чьи
        // переводы остались только в памяти, получила бы свои взносы поверх них (ревью Codex на #303).
        unsaved.stream()
                .filter(e -> e.getType() == ru.selfin.backend.model.enums.EventType.FUND_TRANSFER && !e.getDate().isBefore(asOfDate))
                .forEach(e -> plannedByTransfers.add(e.getTargetFundId()));
        // Ревью #270: взносы такой цели — её строки и в примерке, как платежи кредита в 2б: исключить цель — убрать
        // их, примерить — только с парным исключением. Иначе цель выпадала из основы: исключить — 400, примерить —
        // синтетика поверх переводов.
        // Строки в памяти (сбой продления) — тоже: их устойчивый id сидит в events, как у записанных.
        Map<UUID, UUID> fundByTransfer = Stream.concat(found.stream(), unsaved.stream())
                .filter(e -> e.getType() == ru.selfin.backend.model.enums.EventType.FUND_TRANSFER && e.getTargetFundId() != null)
                .collect(java.util.stream.Collectors.toMap(FinancialEvent::getId, FinancialEvent::getTargetFundId));
        for (TargetFund f : reservable) {
            if (plannedByTransfers.contains(f.getId())) {
                baselineRefs.put(SandboxRef.fund(f.getId()), events.stream()
                        .filter(e -> f.getId().equals(fundByTransfer.get(e.id())) && pendingPlan.test(e)
                                && !e.date().isBefore(asOfDate))
                        .toList());
                continue;
            }
            // fundBalanceAt, а не getCurrentBalance(): у копилки со счётом накопленное лежит
            // на счёте, и её собственное поле навсегда осталось бы нулём (§3.3) — резервировали
            // бы взносы на всю цель поверх уже отложенных денег.
            BigDecimal remaining = f.getTargetAmount()
                    .subtract(accountBalanceService.fundBalanceAt(f, asOfDate));
            int n = SandboxLayout.maxStretchMonths(asOfDate, f.getTargetDate());
            if (remaining.signum() <= 0 || n <= 0) continue; // края §6: тотально, без 400
            List<EventSnapshot> contribs = SandboxLayout.layoutSavings(f.getName(), remaining,
                    f.getTargetDate(), n, asOfDate, allIncomes, SyntheticKind.SAVINGS_CONTRIBUTION);
            events.addAll(contribs);
            baselineRefs.put(SandboxRef.fund(f.getId()), contribs);
        }

        // 2б. Платежи по кредиту (Р2-Б, ANO-190): брони графика зафиксированной копилки-кредита.
        //     Ядро держит их как обычные планы, а по ссылке копилки они нужны примерке и «Что с
        //     капиталом»: выключить кредит — исключить его платежи; основа без зафиксированного их
        //     возвращает; дельта кредита по оси счёта — ровно они. Без ссылки блок накладывал формулу
        //     кредита поверх уже удержанных броней — платёж дважды и «+сумма на счёт».
        Map<UUID, UUID> creditFundByEvent = new java.util.HashMap<>();
        eventRepository.findCreditPaymentLinks(FundPurchaseType.CREDIT, WishlistStatus.FIXED)
                .forEach(l -> creditFundByEvent.put(l.getEventId(), l.getFundId()));
        //     Платёж с датой сегодня ядро тоже держит (todayPending) — он по ссылке кредита наравне с
        //     будущими (ревью Codex на #138): иначе исключение кредита оставляло бы сегодняшний платёж.
        for (EventSnapshot e : events) {
            UUID fundId = creditFundByEvent.get(e.id());
            if (fundId != null && pendingPlan.test(e) && !e.date().isBefore(asOfDate)) {
                baselineRefs.computeIfAbsent(SandboxRef.fund(fundId), k -> new ArrayList<>()).add(e);
            }
        }

        // 3. Просрочка (без границы месяца, но строго ПОСЛЕ якоря — ANO-28: план старше
        //    чекпоинта уже «съеден» числом из банка, резерв был бы задвоением)
        //    и хотелки (отдельные выборки, спека §3.1, §3.4)
        //    Бронь, оплаченная частью, держит остаток (срез 3 п. 3, «Доплачу позже»), погашенная — ничего.
        List<FinancialEvent> overdueFound = eventRepository.findOverdueMandatoryExpenses(from, asOfDate);
        List<EventSnapshot> overdue = unsettled(overdueFound);
        Set<UUID> overdueIds = overdue.stream().map(EventSnapshot::id).collect(java.util.stream.Collectors.toSet());
        List<FinancialEvent> overdueEvents = overdueFound.stream().filter(e -> overdueIds.contains(e.getId())).toList();

        // ANO-79: та же выборка при других границах даёт ДОПОЛНИТЕЛЬНОЕ множество — просрочку,
        // которую последний ре-якорь удержал вне резерва. Движок её не вычитает, а объясняет:
        // до этой правки строка OVERDUE_RESERVE после ре-якоря исчезала молча.
        //
        // Второго запроса не заводим. Копия предиката из девяти условий — ровно та болезнь,
        // которую ANO-23 называет по имени; два множества, посчитанные одним предикатом, не
        // могут разойтись по определению.
        //
        // Верхняя граница — день якоря включительно, но не позже сегодня: план сегодняшнего дня
        // не просрочка, его считает шаг 2 движка (todayExpenses), и назвать его удержанным было
        // бы враньём. Нижняя — ПРЕЖНИЙ якорь: человеку объясняем то изменение, которое он
        // только что наблюдал, а не всё, что накопилось за историю (спека §«что считать
        // удержанным»).
        List<EventSnapshot> releasedOverdue = checkpoint.map(cp -> {
            LocalDate previousAnchor = accountBalanceService
                    .anchorAt(cp.getAccount(), cp.getDate().minusDays(1))
                    .map(BalanceCheckpoint::getDate).orElse(EPOCH);
            return unsettled(eventRepository.findOverdueMandatoryExpenses(previousAnchor,
                    releasedBefore(cp.getDate(), asOfDate)));
        }).orElse(List.of());
        List<EventSnapshot> wishlist = eventRepository
                .findByWishlistStatusInAndDeletedFalse(EnumSet.of(WishlistStatus.OPEN, WishlistStatus.FIXED))
                .stream().map(EventSnapshot::from).toList();

        // 4. Прогноз незапланированных: текущий месяц, как в старом adjustedPocket (спека §3.5)
        LocalDate monthStart = asOfDate.withDayOfMonth(1);
        LocalDate monthEnd = asOfDate.withDayOfMonth(asOfDate.lengthOfMonth());
        List<FinancialEvent> monthEvents = Stream.concat(
                eventRepository.findAllByDeletedFalseAndDateBetween(monthStart, monthEnd).stream(),
                within(unsaved, monthStart, monthEnd)).toList();
        // ANO-80: прогнозу передаётся ИМЕННО ТОТ список просрочки, который удержан резервом.
        // Иначе норма вычитала бы планы, не стоящие в пути денег, и второе число выходило бы
        // оптимистичнее правды (найдено ревью PR #43).
        MonthlyForecastDto forecast = predictionService.forecastFromEvents(monthEvents, overdueEvents, asOfDate);
        BigDecimal delta = forecast.netPredictionDelta().max(BigDecimal.ZERO);
        List<String> contributors = buildContributors(forecast);

        // 4a. Прогноз будущих месяцев (ANO-36): план на них содержит примерно половину
        //     реальной жизни, поэтому за пределами текущего месяца ждём медиану по истории.
        //     План уже в events — добавляем только разницу, иначе трата считалась бы дважды.
        //     Р1: те же суммы по категориям уезжают в Assembled — разбивке «Стратегии».
        Map<java.time.YearMonth, Map<String, BigDecimal>> forecastByCategory = new LinkedHashMap<>();
        Map<String, BigDecimal> currentByCategory = new LinkedHashMap<>();
        forecast.categories().stream()
                .filter(c -> c.beyondPlan().signum() > 0)
                .forEach(c -> currentByCategory.merge(c.categoryName(), c.beyondPlan(), BigDecimal::add));
        if (!currentByCategory.isEmpty()) {
            forecastByCategory.put(java.time.YearMonth.from(asOfDate), currentByCategory);
        }
        Map<java.time.YearMonth, BigDecimal> futureForecast =
                buildFutureForecast(asOfDate, horizonEnd, forecastByCategory, unsaved);

        // 5. Буфер — НЗ (срез 4, п. 7). На основной карте «Свободно» держит его «сколько держать»; на своём счёте НЗ —
        //    остаток счёта, с карт не вычитается ничего (замечание 1.4). Примерка берёт тот же вход.
        BigDecimal buffer = fundRepository.findByReserveTrueAndDeletedFalse()
                .filter(nz -> nz.getAccountId() == null && nz.getTargetAmount() != null)
                .map(TargetFund::getTargetAmount)
                .orElse(BigDecimal.ZERO);

        // 6. Счета (спека §4.1–§4.3). Якорь currentBalance теперь ВСЕГДА чекпоинт дефолтного
        //    счёта (см. выше), поэтому "счёт того чекпоинта, что стал якорём" и "дефолтный
        //    счёт" — один и тот же id. Передаём id явно, а не полагаемся на то, что
        //    snapshot() сам знает про дефолтность — исключаемый счёт остаётся ответственностью
        //    вызывающего (см. AccountBalanceService.snapshot).
        UUID anchorAccountId = checkpoint.map(cp -> cp.getAccount().getId()).orElse(null);
        AccountBalanceService.Snapshot accounts = accountBalanceService.snapshot(asOfDate, anchorAccountId);

        PocketInput input = new PocketInput(asOfDate,
                checkpoint.map(BalanceCheckpoint::getAmount).orElse(BigDecimal.ZERO),
                checkpoint.map(BalanceCheckpoint::getDate).orElse(null),
                // Время ВВОДА якоря (ANO-82): без него движок не отличит факт дня якоря,
                // существовавший в момент сверки, от записанного после неё.
                checkpoint.map(BalanceCheckpoint::getCreatedAt).orElse(null),
                events, wishlist, overdue, releasedOverdue,
                scope, horizonEnd, fallback, buffer, delta, contributors,
                futureForecast,
                accounts.otherAccountsBalance(), accounts.creditRestoreReserve(), accounts.semiLiquidBalance(),
                // Р10-А (ANO-212): деньги копилок без счёта сидят в остатке карты — движок их вычтет.
                accountBalanceService.envelopesAt(asOfDate),
                planSettled(events));
        return new Assembled(input, baselineRefs, allIncomes, forecastByCategory,
                reservable.stream().map(TargetFund::getId).collect(java.util.stream.Collectors.toSet()));
    }

    /**
     * Брони с датой раньше этой обновление остатка сняло с резерва: день обновления включительно, но не сегодня —
     * сегодняшнюю бронь держит ядро. Этим же признаком бронь гасит привязанный долг (решение 82, {@link CapitalService}).
     */
    static LocalDate releasedBefore(LocalDate anchorDate, LocalDate today) {
        LocalDate dayAfter = anchorDate.plusDays(1);
        return dayAfter.isAfter(today) ? today : dayAfter;
    }

    /** Просроченные брони суммой непогашенного остатка; погашенные целиком выпадают. */
    private List<EventSnapshot> unsettled(List<FinancialEvent> plans) {
        if (plans.isEmpty()) return List.of();
        Map<UUID, BigDecimal> settled = PlanRemainder.settledByAggregates(
                eventRepository.findFactAggregatesByPlanIds(plans.stream().map(FinancialEvent::getId).toList()));
        return plans.stream()
                .map(e -> EventSnapshot.from(e, PlanRemainder.of(e.getPlannedAmount(), settled.get(e.getId()))))
                .filter(s -> s.plannedAmount().signum() > 0)
                .toList();
    }

    /**
     * Погашение планов окна по всем их живым фактам — тем же запросом, что {@code resettlePlan}
     * (срез 3 п. 4). Факт раньше сверки в окно не попадает, а строку впереди он погасил.
     */
    private Map<UUID, BigDecimal> planSettled(List<EventSnapshot> events) {
        List<UUID> planIds = events.stream()
                .filter(e -> e.id() != null && e.eventKind() == EventKind.PLAN)
                .map(EventSnapshot::id)
                .toList();
        if (planIds.isEmpty()) return Map.of();
        return PlanRemainder.settledByAggregates(eventRepository.findFactAggregatesByPlanIds(planIds));
    }

    // ANO-80: порог и окно жили здесь своей копией, а в конусе fan chart — своей. Обе
    // переехали в PredictionService, потому что расходиться им нельзя: тест-сторож
    // ForecastThresholdSingleSourceTest запрещает вторую копию.

    /**
     * Прогноз «сверх плана» по будущим месяцам горизонта (ANO-36).
     *
     * <p>Правило: медиана категории — это ВСЯ обычная трата за месяц, а план — её часть,
     * посчитанная заранее. Поэтому добавляем {@code max(0, медиана − план)}: сложение
     * дало бы «Продукты 32 000 плана + 35 818 прогноза = 67 818», чего не бывает.
     *
     * <p>Текущий месяц сюда не входит — им занимается {@code PredictionService} по
     * дневному темпу (§3.5), у него уже есть факты этого месяца.
     *
     * @param byCategory сюда дописываются те же суммы по категориям (Р1) — по имени категории
     */
    private Map<java.time.YearMonth, BigDecimal> buildFutureForecast(
            LocalDate asOfDate, LocalDate horizonEnd,
            Map<java.time.YearMonth, Map<String, BigDecimal>> byCategory, List<FinancialEvent> unsaved) {

        java.time.YearMonth firstFuture = java.time.YearMonth.from(asOfDate).plusMonths(1);
        java.time.YearMonth lastFuture = java.time.YearMonth.from(horizonEnd);
        if (lastFuture.isBefore(firstFuture)) return Map.of();

        List<java.time.YearMonth> months = new ArrayList<>();
        for (java.time.YearMonth m = firstFuture; !m.isAfter(lastFuture); m = m.plusMonths(1)) {
            months.add(m);
        }

        Map<java.util.UUID, BigDecimal> medians = new java.util.LinkedHashMap<>();
        Map<java.util.UUID, String> names = new java.util.HashMap<>();
        for (var cat : categoryRepository.findAllByForecastEnabledTrueAndDeletedFalse()) {
            var stats = predictionService.getStatsForCategory(cat, PredictionService.HISTORY_WINDOW_MONTHS);
            if (stats.monthsOfHistory() >= PredictionService.MIN_HISTORY_MONTHS) {
                medians.put(cat.getId(), stats.median());
                names.put(cat.getId(), cat.getName());
            }
        }
        if (medians.isEmpty()) return Map.of();

        // Планы будущих месяцев по категориям — один запрос на весь горизонт
        Map<java.time.YearMonth, Map<java.util.UUID, BigDecimal>> plannedByMonth =
                new java.util.LinkedHashMap<>();
        Stream.concat(eventRepository.findPlannedEventsByDateRange(firstFuture.atDay(1), lastFuture.atEndOfMonth()).stream(),
                        within(unsaved, firstFuture.atDay(1), lastFuture.atEndOfMonth()))
                .filter(e -> !e.isDeleted())
                .filter(e -> e.getEventKind() == EventKind.PLAN)
                .filter(e -> e.getType() == ru.selfin.backend.model.enums.EventType.EXPENSE)
                .filter(e -> e.getDate() != null && e.getCategory() != null)
                .forEach(e -> plannedByMonth
                        .computeIfAbsent(java.time.YearMonth.from(e.getDate()), k -> new java.util.HashMap<>())
                        .merge(e.getCategory().getId(),
                                e.getPlannedAmount() != null ? e.getPlannedAmount() : BigDecimal.ZERO,
                                BigDecimal::add));

        FutureForecastCalculator.beyondPlanByCategory(medians, plannedByMonth, months)
                .forEach((ym, amounts) -> amounts.forEach((categoryId, amount) -> byCategory
                        .computeIfAbsent(ym, k -> new LinkedHashMap<>())
                        .merge(names.get(categoryId), amount, BigDecimal::add)));
        return FutureForecastCalculator.forecastByMonth(medians, plannedByMonth, months);
    }

    /**
     * Две ближайшие различные даты плановых доходов в окне поиска (NEXT/SECOND_INCOME).
     * Если размечены категории «основной доход» — считаем только их (ANO-35): иначе
     * возврат долга на 6 400 становился «следующим доходом» и схлопывал горизонт.
     *
     * <p>Флаг только УТОЧНЯЕТ: если по размеченным категориям в окне ничего нет,
     * откатываемся на любой доход. Иначе галочка на категории без плановых поступлений
     * роняла бы кармашек в 30-дневный фолбэк с неправдивой подписью «нет плановых
     * доходов» — при том что доходы есть.
     */
    private List<LocalDate> incomeDates(LocalDate asOfDate, boolean onlyPrimary, List<FinancialEvent> unsaved) {
        LocalDate until = asOfDate.plusDays(NEXT_INCOME_SEARCH_DAYS);
        if (onlyPrimary) {
            List<LocalDate> primary = plannedIncomeDates(asOfDate, until, true, PageRequest.of(0, 2), unsaved);
            if (!primary.isEmpty()) return primary;
        }
        return plannedIncomeDates(asOfDate, until, false, PageRequest.of(0, 2), unsaved);
    }

    /**
     * Даты плановых доходов в {@code (after, until]} по возрастанию — из базы и из строк серий в памяти. Строка в памяти —
     * план серии без хотелки, остальное условие запроса {@code findPlannedIncomeDates} проверяется здесь. Страница
     * ограничивает только базу: её первые даты — самые ранние, и первые даты объединения от лишних не меняются.
     */
    private List<LocalDate> plannedIncomeDates(LocalDate after, LocalDate until, boolean onlyPrimary, Pageable page,
                                               List<FinancialEvent> unsaved) {
        java.util.TreeSet<LocalDate> dates = new java.util.TreeSet<>(
                eventRepository.findPlannedIncomeDates(after, until, onlyPrimary, page));
        within(unsaved, after.plusDays(1), until)
                .filter(e -> e.getType() == ru.selfin.backend.model.enums.EventType.INCOME)
                .filter(e -> !onlyPrimary || (e.getCategory().isPrimaryIncome() && !e.getCategory().isDeleted()))
                .forEach(e -> dates.add(e.getDate()));
        return List.copyOf(dates);
    }

    /** Строки в памяти с датой в {@code [start, end]}. */
    private static Stream<FinancialEvent> within(List<FinancialEvent> unsaved, LocalDate start, LocalDate end) {
        return unsaved.stream().filter(e -> !e.getDate().isBefore(start) && !e.getDate().isAfter(end));
    }

    /**
     * Имена линейных категорий с ожидаемым добором (для details строки UNPLANNED_FORECAST).
     * Фильтр идентичен бывшему TargetFundService.buildContributors (линейная категория =
     * без PLAN-событий, plannedLimit == 0; вклад = projection − currentFact > 0),
     * но вывод — голые имена категорий, без сумм «(+3к)».
     */
    private List<String> buildContributors(MonthlyForecastDto forecast) {
        // ANO-80: виновник — тот, кто реально даёт вклад. Отбор по «plannedLimit == 0» был
        // верен, пока категория с планом давала ноль по построению; теперь она отдаёт разницу
        // между нормой и планом, и такой отбор молча прятал бы её из объяснения.
        return forecast.categories().stream()
                .filter(c -> c.beyondPlan().signum() > 0)
                .map(CategoryForecastDto::categoryName)
                .toList();
    }
}
