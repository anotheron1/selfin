package ru.selfin.backend.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import ru.selfin.backend.dto.*;
import ru.selfin.backend.dto.wishlist.EventWishlistParamsDto;
import ru.selfin.backend.exception.ResourceNotFoundException;
import ru.selfin.backend.model.*;
import ru.selfin.backend.model.enums.*;
import ru.selfin.backend.repository.*;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class FinancialEventService {

    private final FinancialEventRepository eventRepository;
    private final McpWriteQuota mcpQuota;
    private final CategoryRepository categoryRepository;
    private final TargetFundRepository targetFundRepository;
    private final CategoryService categoryService;
    private final Clock clock;
    private final RecurringRuleService ruleService;
    private final WishlistArtifactService wishlistArtifactService;

    @Autowired @Lazy
    private TargetFundService targetFundService;

    /**
     * Месяцы года, где журнал покажет хоть одну строку (срез 3, п. 7): точки в сетке месяцев. Строки — те же, что у
     * {@link #findByPeriod}: живые и без хотелок вне плана месяца.
     *
     * @return номера месяцев 1–12 по возрастанию
     */
    @Transactional(readOnly = true)
    public List<Integer> monthsWithRows(int year) {
        // ponytail: год строк целиком в памяти — сотни строк; если станет тесно, DISTINCT по месяцу в запросе.
        return eventRepository.findAllByDeletedFalseAndDateBetweenOrderByDateAscCreatedAtAscIdAsc(
                        LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31))
                .stream().filter(e -> !e.outsideMonthPlan())
                .map(e -> e.getDate().getMonthValue()).distinct().toList(); // порядок — из запроса
    }

    /**
     * Возвращает список событий за период {@code [start, end]} с обогащением:
     * для PLAN-записей — агрегаты привязанных FACT-записей (количество, сумма),
     * для FACT-записей — описание родительского PLAN,
     * для FUND_TRANSFER — название целевого фонда.
     *
     * @param start начало периода (включительно)
     * @param end   конец периода (включительно)
     * @return обогащённый список DTO, отсортированный по дате
     */
    public List<FinancialEventDto> findByPeriod(LocalDate start, LocalDate end) {
        // ANO-106: хотелка, превращённая в план или копилку, — не событие периода: её обязательство
        // несёт созданное. Раньше журнал показывал её рядом с планом из неё — две одинаковые
        // строки, складывал обе в «Расходы … план», а факт, записанный в исходную, закрывал её
        // и оставлял план открытым — свободные считали покупку дважды.
        // Р4 (ANO-206): обсуждаемая и отложенная — тоже не строки месяца, их место — «Хотелки».
        List<FinancialEvent> events =
                eventRepository.findAllByDeletedFalseAndDateBetweenOrderByDateAscCreatedAtAscIdAsc(start, end)
                        .stream().filter(e -> !e.outsideMonthPlan()).toList();
        return enrich(events, aggregates(events));
    }

    /** Сколько строк поиск отдаёт: найденное сверх — только числом и суммой. */
    static final int SEARCH_LIMIT = 200;

    /**
     * Поиск по журналу за все месяцы (срез 3, п. 9, ANO-126): строки те же, что показывает журнал, — живые, с датой,
     * без хотелок вне плана и без плана, целиком закрытого записями: его несут они. Что подходит — {@link EventSearch}.
     *
     * @return до {@value #SEARCH_LIMIT} строк, свежие первыми; сколько нашлось всего и сколько в найденном записано
     */
    public JournalSearchDto search(String q, LocalDate from, LocalDate to, UUID categoryId, Priority priority,
                                   boolean factsOnly) {
        EventSearch search = EventSearch.of(q, from, to, categoryId, priority, factsOnly);
        Map<UUID, String> fundNames = targetFundRepository.findAll().stream()
                .collect(Collectors.toMap(TargetFund::getId, TargetFund::getName));
        // ponytail: все живые строки человека в памяти — тысячи; станет тесно — условия в запрос.
        List<FinancialEvent> matched = eventRepository.findAllLiveWithCategory().stream()
                .filter(e -> e.getDate() != null && !e.outsideMonthPlan())
                .filter(e -> search.test(e, e.getTargetFundId() == null ? null : fundNames.get(e.getTargetFundId())))
                .toList();
        Map<UUID, FactAggregateProjection> agg = aggregates(matched);
        List<FinancialEvent> found = matched.stream()
                .filter(e -> !settledByFacts(e, agg.get(e.getId())))
                .sorted(EventSearch.NEWEST_FIRST)
                .toList();
        BigDecimal recorded = found.stream().map(EventSearch::toFree).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new JournalSearchDto(enrich(found.stream().limit(SEARCH_LIMIT).toList(), agg), found.size(), recorded);
    }

    /** План закрыт своими записями — журнал его не рисует (journalSections, settledByFacts). */
    private static boolean settledByFacts(FinancialEvent e, FactAggregateProjection agg) {
        return e.getEventKind() == EventKind.PLAN && e.getPlannedAmount() != null && agg != null
                && agg.getCount() > 0
                && PlanRemainder.of(e.getPlannedAmount(), agg.getTotalAmount()).signum() <= 0;
    }

    /** Число и сумма живых записей у каждого плана из списка. */
    private Map<UUID, FactAggregateProjection> aggregates(List<FinancialEvent> events) {
        List<UUID> planIds = events.stream()
                .filter(e -> e.getEventKind() == EventKind.PLAN)
                .map(FinancialEvent::getId)
                .toList();
        return planIds.isEmpty()
                ? Collections.emptyMap()
                : eventRepository.findFactAggregatesByPlanIds(planIds).stream()
                        .collect(Collectors.toMap(FactAggregateProjection::getParentEventId, p -> p));
    }

    /** Строки в ответ: у плана — записи к нему, у записи — её план, у перевода — копилка; всё пачкой, без N+1. */
    private List<FinancialEventDto> enrich(List<FinancialEvent> events, Map<UUID, FactAggregateProjection> aggByPlan) {
        // Load parent plans for FACT enrichment (parentPlanDescription)
        Set<UUID> parentIds = events.stream()
                .filter(e -> e.getEventKind() == EventKind.FACT && e.getParentEventId() != null)
                .map(FinancialEvent::getParentEventId)
                .collect(Collectors.toSet());

        Map<UUID, FinancialEvent> parentById = parentIds.isEmpty()
                ? Collections.emptyMap()
                : eventRepository.findAllById(parentIds).stream()
                        .collect(Collectors.toMap(FinancialEvent::getId, e -> e));

        // Batch-load fund names to avoid N+1 queries
        Set<UUID> fundIds = events.stream()
                .map(FinancialEvent::getTargetFundId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        Map<UUID, String> fundNameById = fundIds.isEmpty()
                ? Collections.emptyMap()
                : targetFundRepository.findAllById(fundIds).stream()
                        .collect(Collectors.toMap(TargetFund::getId, TargetFund::getName));

        return events.stream()
                .map(e -> toDto(e, aggByPlan.get(e.getId()), parentById.get(e.getParentEventId()), fundNameById.get(e.getTargetFundId())))
                .toList();
    }

    /**
     * Создаёт новое PLAN-событие с гарантией идемпотентности: если событие
     * с таким {@code idempotencyKey} уже существует, возвращает его без изменений.
     * Для FUND_TRANSFER без categoryId автоматически подставляется системная категория.
     *
     * @param idempotencyKey UUID из заголовка {@code Idempotency-Key}
     * @param dto            данные для создания события
     * @return DTO созданного или ранее существующего события
     * @throws ResourceNotFoundException если категория не найдена
     */
    @Transactional
    public FinancialEventDto createIdempotent(UUID idempotencyKey, FinancialEventCreateDto dto) {
        return createIdempotent(idempotencyKey, dto, true);
    }

    FinancialEventDto createDraftPlan(UUID idempotencyKey, FinancialEventCreateDto dto) {
        return createIdempotent(idempotencyKey, dto, false);
    }

    private FinancialEventDto createIdempotent(UUID idempotencyKey, FinancialEventCreateDto dto,
                                                boolean accountMcp) {
        requireFundOnlyForTransfer(dto);
        String normalizedDescription = descriptionFor(dto.type(), dto.description());
        return eventRepository.findByIdempotencyKey(idempotencyKey)
                .map(e -> toDto(e, null, null))
                .orElseGet(() -> {
                    Category category;
                    if (dto.type() == EventType.FUND_TRANSFER && dto.categoryId() == null) {
                        category = targetFundService.getOrCreateFundTransferCategory();
                    } else {
                        category = categoryRepository.findById(dto.categoryId())
                                .filter(c -> !c.isDeleted())
                                .orElseThrow(() -> new ResourceNotFoundException(
                                        "Category", dto.categoryId()));
                    }

                    if (dto.recurring() != null) {
                        Priority effectivePriority = dto.priority() != null
                                ? dto.priority() : category.getPriority();
                        var result = ruleService.createFromDto(
                                category, dto.type(), dto.plannedAmount(),
                                effectivePriority, dto.description(),
                                dto.targetFundId(), dto.rawInput(),
                                dto.recurring());
                        // Head event = events[0] per CreateResult contract (earliest date, ascending order).
                        FinancialEvent head = result.events().get(0);
                        head.setIdempotencyKey(idempotencyKey);
                        eventRepository.save(head);
                        // Tail events have null idempotency_key per spec §3.
                        if (accountMcp) {
                            mcpQuota.record(result.events().size());
                        }
                        return toDto(head, null, null);
                    }

                    FinancialEvent event = FinancialEvent.builder()
                            .idempotencyKey(idempotencyKey)
                            .eventKind(EventKind.PLAN)
                            .date(dto.date())
                            .category(category)
                            .type(dto.type())
                            .plannedAmount(dto.plannedAmount())
                            .priority(dto.priority() != null ? dto.priority() : category.getPriority())
                            .description(normalizedDescription)
                            .rawInput(dto.rawInput())
                            .targetFundId(dto.targetFundId())
                            .build();
                    var saved = toDto(eventRepository.save(event), null, null);
                    if (accountMcp) mcpQuota.record(1);
                    return saved;
                });
    }

    /**
     * Факт значит «деньги ушли». В будущем они уйти не могли, поэтому дата факта — не
     * позже сегодня (ANO-155). Граница включительно: сегодня деньги уйти уже могли.
     *
     * <p>Запрет стоит на ВВОДЕ, а не в расчёте: окно остатка право, отсекая факты позже
     * {@code asOfDate} — банковское число их содержать не может. Пропущенный сюда факт с
     * будущей датой не попадал в остаток и при этом снимал родительский план с траектории:
     * расход исчезал с обеих сторон разом, и кармашек рос ровно на сумму плана.
     */
    private void requireNotFuture(LocalDate date) {
        if (date != null && date.isAfter(LocalDate.now(clock))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "fact date must not be in the future: " + date);
        }
    }

    /**
     * Возвращает все не-удалённые события с заданным приоритетом, отсортированные по createdAt.
     *
     * @param priority фильтр приоритета
     * @return список DTO
     */
    public List<FinancialEventDto> findByPriority(Priority priority) {
        return eventRepository.findAllByDeletedFalseAndPriorityOrderByCreatedAtAsc(priority)
                .stream().map(e -> toDto(e, null, null)).toList();
    }

    /**
     * Создаёт standalone FACT-запись без родительского PLAN.
     * Используется для внеплановых трат, когда план не создавался.
     *
     * @param idempotencyKey UUID попытки из заголовка {@code Idempotency-Key}: повтор с ним же
     *                       возвращает уже записанный факт (ANO-192)
     */
    @Transactional
    public FinancialEventDto createStandaloneFact(UUID idempotencyKey, StandaloneFactCreateDto dto) {
        return createStandaloneFact(idempotencyKey, dto, true);
    }

    FinancialEventDto createDraftStandaloneFact(UUID idempotencyKey, StandaloneFactCreateDto dto) {
        return createStandaloneFact(idempotencyKey, dto, false);
    }

    private FinancialEventDto createStandaloneFact(UUID idempotencyKey, StandaloneFactCreateDto dto,
                                                    boolean accountMcp) {
        // ANO-192: повтор с тем же ключом — потерянный ответ, а не вторая трата.
        var recorded = eventRepository.findByIdempotencyKey(idempotencyKey);
        if (recorded.isPresent()) return toDto(recorded.get(), null, null);

        // ANO-201: у такого факта нет ни копилки, ни движения — он уменьшил бы счёт и никуда
        // не положил деньги. Перевод записывается ручкой перевода: там копилка и ключ.
        if (dto.type() == EventType.FUND_TRANSFER) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A transfer into a fund is recorded by POST /funds/{id}/transfer, not as a standalone fact");
        }
        Category category = categoryRepository.findById(dto.categoryId())
                .filter(c -> !c.isDeleted())
                .orElseThrow(() -> new ResourceNotFoundException("Category", dto.categoryId()));
        requireNotFuture(dto.date());
        boolean onCredit = Boolean.TRUE.equals(dto.onCredit());
        requireCreditOnlyForExpense(onCredit, dto.type());

        Priority priority = dto.priority() != null ? dto.priority() : category.getPriority();
        // Срез 3 п. 1: трата встаёт к строке ожидания сама и гасит её, как факт к брони, —
        // «Свободно» не меняется: трата уже была в плане. Записано больше строки — лишнее уменьшает «Свободно» сразу.
        FinancialEvent expectation = expectationFor(dto.date(), category, dto.type(), priority, onCredit)
                .orElse(null);
        FinancialEvent fact = FinancialEvent.builder()
                .idempotencyKey(idempotencyKey)
                .eventKind(EventKind.FACT)
                .parentEventId(expectation != null ? expectation.getId() : null)
                .date(dto.date())
                .category(category)
                .type(dto.type())
                .factAmount(dto.factAmount())
                .priority(priority)
                .status(EventStatus.EXECUTED)
                .description(dto.description())
                .rawInput(dto.rawInput())        // ANO-33: «450+1230+890», если сумму ввели выражением
                .onCredit(onCredit)
                .build();

        FinancialEvent saved = eventRepository.save(fact);
        if (expectation != null) resettlePlan(expectation);
        if (accountMcp) mcpQuota.record(1);
        return toDto(saved, null, expectation);
    }

    /**
     * «В кредит» — только у расхода (срез 4, п. 1): доход и перевод с кредитки не приходят. Отказ — до записи.
     */
    private static void requireCreditOnlyForExpense(boolean onCredit, EventType type) {
        if (onCredit && type != EventType.EXPENSE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "onCredit applies to an expense only, not to " + type);
        }
    }

    /**
     * К какой строке ожидания встанет запись (срез 3 п. 12) — тем же правилом, что {@link #createStandaloneFact}:
     * по ответу форма «+» говорит, что будет со «Свободно», и правило на клиенте не повторяется. Категория
     * удалена или не найдена, запись — перевод: строки нет.
     */
    public Optional<FactPreviewDto> factPreview(UUID categoryId, LocalDate date, EventType type, Priority priority) {
        Category category = categoryRepository.findById(categoryId).filter(c -> !c.isDeleted()).orElse(null);
        if (category == null) return Optional.empty();
        return expectationFor(date, category, type, priority, false)
                .map(line -> new FactPreviewDto(line.getId(), lineName(line), line.getDate(), line.getPlannedAmount(),
                        PlanRemainder.settledByAggregates(eventRepository.findFactAggregatesByPlanIds(List.of(line.getId())))
                                .getOrDefault(line.getId(), BigDecimal.ZERO)));
    }

    /** Имя строки плана в подсказке: название, без него — категория. */
    private static String lineName(FinancialEvent line) {
        return line.getDescription() != null && !line.getDescription().isBlank()
                ? line.getDescription() : line.getCategory().getName();
    }

    /**
     * На какие брони похожа запись (П3 спринта 9, решение 83): подсказка формы «+» и карточки записи. Правило — одно, в
     * {@link BookingMatch}; ничего не привязывает.
     *
     * @return похожие брони, самая похожая первой; пусто — подсказки нет
     */
    public List<FactPreviewDto> bookingMatches(LocalDate date, EventType type, BigDecimal amount, UUID categoryId,
                                               String description) {
        List<FinancialEvent> rows = eventRepository.findAllByDeletedFalseAndDateBetween(
                date.minusDays(BookingMatch.WINDOW_DAYS), date.plusDays(BookingMatch.WINDOW_DAYS));
        List<UUID> bookings = rows.stream()
                .filter(r -> r.getEventKind() == EventKind.PLAN && r.getPriority() == Priority.HIGH)
                .map(FinancialEvent::getId).toList();
        Map<UUID, BigDecimal> settled = bookings.isEmpty() ? Map.of()
                : PlanRemainder.settledByAggregates(eventRepository.findFactAggregatesByPlanIds(bookings));
        return BookingMatch.pick(date, categoryId, type, amount, description, rows, settled).stream()
                .map(b -> new FactPreviewDto(b.getId(), lineName(b), b.getDate(), b.getPlannedAmount(),
                        settled.getOrDefault(b.getId(), BigDecimal.ZERO)))
                .toList();
    }

    /**
     * Запись — к брони или без брони (П3 спринта 9, решение 83): привязка из карточки потом, отвязка и перепривязка. Решает
     * человек: правило сходства спрашивает подсказка, а не ручка. Одна транзакция, без «удалить и записать заново».
     *
     * <p>Встав к брони, запись берёт у неё категорию и вид (решение 51) и гасит её, как «Оплачено»; прежняя строка — бронь
     * или ожидание — пересчитывается. Отвязанная запись остаётся без плана: вид у неё — брони, к ожиданию она не встаёт.
     *
     * @param planId бронь; {@code null} — без брони
     * @throws ResourceNotFoundException запись или бронь не найдены
     * @throws ResponseStatusException   400 — запись не трата (доход и перевод к брони и от неё — только «Получено» и
     *                                   удаление: обратно их подсказкой не привязать), «частями»; строка — не бронь, другого
     *                                   типа, отменённая или со своей суммой факта (старый путь)
     */
    @Transactional
    public FinancialEventDto setBooking(UUID factId, UUID planId) {
        FinancialEvent fact = eventRepository.findById(factId)
                .filter(e -> !e.isDeleted() && e.getEventKind() == EventKind.FACT)
                .orElseThrow(() -> new ResourceNotFoundException("FinancialEvent (FACT)", factId));
        if (fact.getType() != EventType.EXPENSE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only an expense goes to a booking or off it");
        }
        // Прежняя бронь — и удалённая: серию сняли, а запись осталась при её строке, и карточка зовёт её «По брони» — «отвязать»
        // обязано отвязать и тут (ревью Gemini).
        FinancialEvent oldParent = fact.getParentEventId() == null ? null
                : eventRepository.findById(fact.getParentEventId()).orElse(null);
        FinancialEvent plan = null;
        if (planId != null) {
            plan = eventRepository.findById(planId)
                    .filter(e -> !e.isDeleted() && e.getEventKind() == EventKind.PLAN)
                    .orElseThrow(() -> new ResourceNotFoundException("FinancialEvent (PLAN)", planId));
            if (plan.getPriority() != Priority.HIGH || plan.getType() != fact.getType()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "A record goes to a booking of its own type, not to " + plan.getPriority() + " " + plan.getType());
            }
            // Отменённую и старую строку с суммой факта resettlePlan не пересчитывает: запись встала бы молча (ревью П3).
            if (plan.getStatus() == EventStatus.CANCELLED || plan.getFactAmount() != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The booking is closed");
            }
            // Срез 4, п. 1: запись «частями» в плане не бывает — иначе бронь погасилась бы деньгами с кредитки.
            if (fact.isOnCredit()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A record on credit cannot go to a booking");
            }
            fact.setCategory(plan.getCategory());
            fact.setPriority(plan.getPriority());
        } else if (oldParent == null || oldParent.getPriority() != Priority.HIGH) {
            return toDto(fact, null, oldParent);   // брони и так нет
        }
        fact.setParentEventId(plan != null ? plan.getId() : null);
        FinancialEvent saved = eventRepository.save(fact);
        if (oldParent != null && oldParent != plan) resettlePlan(oldParent);
        if (plan != null) resettlePlan(plan);
        return toDto(saved, null, plan);
    }

    /** Строка ожидания, к которой встаёт запись без брони (срез 3 п. 1); правило — в {@link ExpectationMatch}. */
    private Optional<FinancialEvent> expectationFor(LocalDate date, Category category, EventType type,
                                                    Priority priority, boolean onCredit) {
        List<FinancialEvent> rows = eventRepository.findPlanRowsOfCategory(category.getId(), type,
                date.minusDays(ExpectationMatch.OWN_WEEK_DAYS_BACK), date.withDayOfMonth(date.lengthOfMonth()));
        return ExpectationMatch.pick(date, category.getId(), type, priority, onCredit, rows);
    }

    /**
     * Обновляет существующий PLAN-событие. FACT-записи обновлять через этот метод нельзя
     * (выбросит 400). Для recurring-событий принимает scope: THIS/FOLLOWING/ALL.
     *
     * @param id    идентификатор события
     * @param scope область применения изменений
     * @param dto   новые данные
     * @return обновлённый DTO
     * @throws ResourceNotFoundException если событие не найдено
     * @throws ResponseStatusException   400 при попытке обновить FACT-запись или при неверном scope
     */
    @Transactional
    public FinancialEventDto update(UUID id, ScopeEnum scope, FinancialEventCreateDto dto) {
        requireFundOnlyForTransfer(dto);
        FinancialEvent event = eventRepository.findById(id)
                .filter(e -> !e.isDeleted())
                .orElseThrow(() -> new ResourceNotFoundException("FinancialEvent", id));

        // Existing guard: FACT records are not editable via PUT (preserved from old method).
        if (event.getEventKind() == EventKind.FACT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Cannot update a FACT record via PUT — use the fact-specific endpoint");
        }

        RecurringRule rule = event.getRecurringRule();
        if (scope != ScopeEnum.THIS && rule == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Scope FOLLOWING/ALL requires a recurring event");
        }

        if (scope == ScopeEnum.THIS) {
            Category category = resolveCategoryForUpdate(event.getCategory(), dto.type(), dto.categoryId());
            // П4 (решение 84): сдвиг строки серии — серия помнит, с какой даты правила её сдвинули (первой);
            // вернули на эту дату — строка снова идёт за серией.
            if (rule != null && !Objects.equals(dto.date(), event.getDate())) {
                if (event.getRuleDate() == null) event.setRuleDate(event.getDate());
                else if (event.getRuleDate().equals(dto.date())) event.setRuleDate(null);
            }
            applyDto(event, dto, category);
            FinancialEvent saved = eventRepository.save(event);
            // Ревью #45: плановую сумму только что могли поднять поверх уже уплаченного —
            // тогда обязательство снова открыто, и статус обязан это сказать.
            resettlePlan(saved);
            return toDto(saved, null, null);
        }

        // FOLLOWING / ALL
        if (dto.recurring() != null && dto.recurring().endDate() != null
                && dto.recurring().endDate().isBefore(event.getDate())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "endDate must be on or after the trigger event date for scope FOLLOWING/ALL");
        }
        EventType ruleType = rule.getEventType() != null ? rule.getEventType() : event.getType();
        Category category = resolveCategoryForUpdate(rule.getCategory(), ruleType, dto.categoryId());
        ruleService.applyDtoToRule(rule, dto, category);   // throws 400 if startDate change attempted
        // Срез 3 п. 5: число/день недели серии могло смениться — правленая строка встаёт на новое
        // место своего периода (недели/месяца/года). Поэтому «этот и дальше» перестраивается с начала
        // периода, а не с даты строки: иначе сдвиг раньше прежнего снимал строку периода и не ставил новую.
        // Сдвинутая строка (П4) — платёж периода своей даты правила, а стоит, может быть, в соседнем: перестройка — с более
        // раннего из двух, чтобы захватить и её, и строку, стоящую на её дате. Дату в форме сменили — строка снова идёт
        // за серией: новое число и есть то, что человек для неё выбрал.
        RecurringFrequency freq = rule.getFrequency() != null ? rule.getFrequency() : RecurringFrequency.MONTHLY;
        LocalDate period = RecurringRuleService.periodStart(freq, event.getDate());
        if (event.getRuleDate() != null) {
            LocalDate own = RecurringRuleService.periodStart(freq, event.getRuleDate());
            if (own.isBefore(period)) period = own;
            if (!Objects.equals(dto.date(), event.getDate())) event.setRuleDate(null);
        }
        LocalDate responseFrom = period;
        LocalDate regenerateFrom = (scope == ScopeEnum.FOLLOWING) ? period : rule.getStartDate();
        ruleService.regenerate(rule, regenerateFrom);

        // Ответ — строка серии с начала того же периода: regenerate заменил строки, и прежней даты
        // может уже не быть. Раньше её искали по старой дате и отвечали 500.
        return eventRepository.findFirstByRecurringRuleIdAndDeletedFalseAndDateGreaterThanEqualOrderByDateAsc(
                        rule.getId(), responseFrom)
                .map(e -> toDto(e, null, null))
                .orElseThrow(() -> new IllegalStateException(
                        "Regenerate left no row from " + responseFrom + " for rule " + rule.getId()));
    }

    /**
     * Разрешает и проверяет категорию для правки плана (THIS) и правила серии (FOLLOWING/ALL):
     * существующий план/правило всегда может сохранить свою текущую категорию (включая архивную
     * или легаси-строку), чужая удалённая/отсутствующая категория отклоняется (404), а новая
     * категория должна совпадать по направлению (EXPENSE/INCOME) и не путать обычный план с
     * переводом в копилки (400).
     */
    private Category resolveCategoryForUpdate(Category current, EventType targetType, UUID categoryId) {
        if (targetType == EventType.FUND_TRANSFER && categoryId == null) {
            return targetFundService.getOrCreateFundTransferCategory();
        }
        if (categoryId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "categoryId is required for " + targetType);
        }
        boolean keepingCurrent = current != null && categoryId.equals(current.getId());
        Category category = categoryRepository.findById(categoryId)
                .filter(c -> !c.isDeleted() || keepingCurrent)
                .orElseThrow(() -> new ResourceNotFoundException("Category", categoryId));
        if (keepingCurrent) {
            return category;
        }
        if (targetType == EventType.FUND_TRANSFER) {
            if (category.getSystemKind() != SystemCategory.FUND_TRANSFER) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Category " + category.getName() + " is not for fund transfers");
            }
            return category;
        }
        if (category.getSystemKind() == SystemCategory.FUND_TRANSFER) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Category " + category.getName() + " is for fund transfers only");
        }
        if (category.getType() == null || !category.getType().name().equals(targetType.name())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Category " + category.getName() + " is not of type " + targetType);
        }
        return category;
    }

    /** Extracted from old update() — verbatim setter sequence. */
    private void applyDto(FinancialEvent event, FinancialEventCreateDto dto, Category category) {
        Priority priority = dto.priority() != null ? dto.priority() : category.getPriority();
        // ANO-183: до первого сеттера — отказ не оставляет строку наполовину переписанной.
        requireWishlistCharacter(event, priority);
        String normalizedDescription = descriptionFor(dto.type(), dto.description());
        BigDecimal oldFact = event.getFactAmount();
        // До смены типа: копилка решается и по прежнему типу строки (ANO-225).
        UUID fund = targetFundFor(event, dto);
        event.setDate(dto.date());
        event.setCategory(category);
        event.setType(dto.type());
        event.setPlannedAmount(dto.plannedAmount());
        event.setPriority(priority);
        event.setDescription(normalizedDescription);
        event.setRawInput(dto.rawInput());
        event.setTargetFundId(fund);
        if (oldFact != null) {
            log.info("plan_update event_id={} category={} planned={} (fact retained on FACT record)",
                    event.getId(), category.getName(), dto.plannedAmount());
        }
    }

    /** Граница длины комментария перевода — ширина {@code financial_events.description} (V1). */
    static final int TRANSFER_COMMENT_MAX = 255;

    /**
     * Комментарий у {@code FUND_TRANSFER}: обрезает пробелы, очищает пустую строку в {@code null} и не пускает
     * текст длиннее {@value #TRANSFER_COMMENT_MAX} символов до изменения денег (V1: {@code VARCHAR(255)}).
     * Остальные типы событий не затрагиваются.
     */
    static String descriptionFor(EventType type, String description) {
        if (type != EventType.FUND_TRANSFER || description == null) return description;
        String trimmed = description.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.length() > TRANSFER_COMMENT_MAX) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Transfer comment must be at most " + TRANSFER_COMMENT_MAX + " characters");
        }
        return trimmed;
    }

    /**
     * Копилка — только у перевода (ревью Codex на #138). Экран так и шлёт: выбор копилки есть только
     * у перевода, а при смене типа быстрый ввод её сбрасывает. Вход через API её принимал у любого типа —
     * и расход-серия со ссылкой на копилку выглядела бы графиком платежей по кредиту
     * ({@code CreditPaymentService}). Переводов серией не бывает: у правила тип только доход или расход (V16).
     */
    private static void requireFundOnlyForTransfer(FinancialEventCreateDto dto) {
        if (dto.targetFundId() != null && dto.type() != EventType.FUND_TRANSFER) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "targetFundId is allowed only for FUND_TRANSFER, not " + dto.type());
        }
    }

    /**
     * Копилка строки после правки (ANO-162). Прислали — она. Не прислали, а строка остаётся
     * переводом — прежняя: форма журнала копилку не знает и не шлёт, а раньше её отсутствие
     * снимало копилку с плана, и факт к нему навсегда падал 400 «has no fund to transfer into».
     * Строка перестала быть переводом — копилки у неё нет.
     *
     * <p>Строка была и осталась расходом — тоже прежняя (ANO-225). Копилка у расхода бывает только у
     * платежа графика кредита: журнал её у расхода не принимает и не шлёт, а не прислать — не значит
     * снять. Правка «только эта» единственного платежа месячного кредита иначе отвязывала его от
     * графика, и отказ от кредита оставлял этот платёж в плане. Расход, ставший доходом, ссылку теряет:
     * запросы графика тип строки не смотрят, и доход снимался бы вместе с кредитом (ревью Codex на #185).
     *
     * <p>Зовётся до перезаписи строки: прежний тип — {@code event.getType()}.
     */
    private static UUID targetFundFor(FinancialEvent event, FinancialEventCreateDto dto) {
        if (dto.targetFundId() != null) return dto.targetFundId();
        if (dto.type() == EventType.FUND_TRANSFER) return event.getTargetFundId();
        return event.getType() == EventType.EXPENSE && dto.type() == EventType.EXPENSE ? event.getTargetFundId() : null;
    }

    /**
     * Переносит параметры примерки в хотелку — сумму и, если прислан, срок (ANO-162). Только их:
     * описание, исходный текст, категорию, характер и ссылку не трогает. Путь «Что с капиталом»;
     * раньше он шёл полной перезаписью {@code PUT /events}, и всё, чего блок не знал, стиралось.
     *
     * @param id  идентификатор хотелки
     * @param dto сумма и срок из примерки
     * @throws ResourceNotFoundException если строки нет или она не хотелка
     */
    @Transactional
    public void applyWishlistParams(UUID id, EventWishlistParamsDto dto) {
        FinancialEvent e = eventRepository.findById(id)
                .filter(ev -> !ev.isDeleted() && ev.getWishlistStatus() != null)
                .orElseThrow(() -> new ResourceNotFoundException("FinancialEvent (wishlist)", id));
        e.setPlannedAmount(dto.plannedAmount());
        if (dto.date() != null) e.setDate(dto.date());
        // Как правка: поднятая сумма могла снова открыть погашенный план.
        resettlePlan(eventRepository.save(e));
    }

    /**
     * Создаёт FACT-запись, привязанную к существующему PLAN-событию.
     * Статус родительского PLAN пересчитывается по погашению ({@link #resettlePlan}):
     * EXECUTED — только когда факты покрыли плановую сумму.
     * FACT наследует категорию и тип от PLAN.
     *
     * @param planId         идентификатор родительского PLAN-события
     * @param idempotencyKey UUID попытки из заголовка {@code Idempotency-Key}: повтор с ним же
     *                       возвращает уже записанный факт (ANO-192). У факта перевода это и ключ
     *                       движения копилки
     * @param dto            фактическая сумма и описание
     * @return DTO созданной FACT-записи
     * @throws ResourceNotFoundException если PLAN не найден или удалён
     */
    @Transactional
    public FinancialEventDto createLinkedFact(UUID planId, UUID idempotencyKey, FactCreateDto dto) {
        return createLinkedFact(planId, idempotencyKey, dto, true);
    }

    FinancialEventDto createDraftLinkedFact(UUID planId, UUID idempotencyKey, FactCreateDto dto) {
        return createLinkedFact(planId, idempotencyKey, dto, false);
    }

    private FinancialEventDto createLinkedFact(UUID planId, UUID idempotencyKey, FactCreateDto dto,
                                                boolean accountMcp) {
        FinancialEvent plan = eventRepository.findById(planId)
                .filter(e -> !e.isDeleted() && e.getEventKind() == EventKind.PLAN)
                .orElseThrow(() -> new ResourceNotFoundException("FinancialEvent (PLAN)", planId));
        // ANO-192: повтор с тем же ключом — потерянный ответ. Факт уже записан, копилка сдвинута,
        // план пересчитан: вернуть записанное и больше ничего не делать.
        var recorded = eventRepository.findByIdempotencyKey(idempotencyKey);
        if (recorded.isPresent()) return toDto(recorded.get(), null, plan);
        requireNotFuture(dto.date());
        // Срез 4, п. 1: запись к плану — уже в плане, «в кредит» у неё не бывает.
        if (Boolean.TRUE.equals(dto.onCredit())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "onCredit applies to a record without a plan, not to a fact for plan " + planId);
        }
        boolean closePlan = Boolean.TRUE.equals(dto.closePlan());
        // Срез 3 п. 3: «Больше не нужно» закрывает только бронь — ожидание и так не держится после
        // своей даты, а о хотелке решают на её экране.
        if (closePlan && plan.getPriority() != Priority.HIGH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "closePlan applies to a booking only, not to " + plan.getPriority());
        }

        // ANO-169: факт к плану перевода — это перевод. Раньше он брал у плана категорию и
        // тип, но не копилку, и движения не писал: счёт уменьшался, копилка стояла на месте,
        // деньги пропадали из капитала. Замерено: на счёте 60 000 → 59 000, копилка 0.
        boolean transfer = plan.getType() == EventType.FUND_TRANSFER;
        if (transfer && plan.getTargetFundId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Transfer plan " + planId + " has no fund to transfer into");
        }
        String normalizedDescription = descriptionFor(plan.getType(), dto.description());

        FinancialEvent fact = FinancialEvent.builder()
                .idempotencyKey(idempotencyKey)
                .eventKind(EventKind.FACT)
                .parentEventId(planId)
                .date(dto.date())
                .category(plan.getCategory())
                .type(plan.getType())
                .targetFundId(plan.getTargetFundId())
                .factAmount(dto.factAmount())
                .priority(dto.priority() != null ? dto.priority() : plan.getPriority())
                // ANO-91: правило фактом НЕ наследуется. recurring_rule_id — поле ПЛАНА: им
                // владеет генератор (RecurringEventGenerator:74-75 всегда ставит eventKind=PLAN),
                // и уникальный индекс uq_events_rule_date_active (V16) исходит из того же —
                // «один рецепт, одно событие на дату». Факт, унаследовав ссылку, садился на тот
                // же ключ (rule_id, date), что его собственный родительский план, и вставка
                // падала с 500: ни аренду, ни ипотеку, ни подписки нельзя было отметить
                // оплаченными. На стенде это видно прямо: 331 PLAN несёт правило и НИ ОДИН из
                // 560 фактов — за всё время ни один повторяющийся платёж не был отмечен.
                //
                // Связь с рецептом у факта остаётся, просто через родителя: parent_event_id →
                // план → recurring_rule. Пять запросов репозитория по recurring_rule_id и так
                // написаны в расчёте на планы (ни один не фильтрует по event_kind), поэтому
                // без наследования они становятся корректными сами собой, а индекс V16 начинает
                // означать ровно то, что заявлено.
                .status(EventStatus.EXECUTED)
                .description(normalizedDescription)
                .rawInput(dto.rawInput())        // ANO-33: «450+1230+890», если сумму ввели выражением
                .build();

        FinancialEvent savedFact = eventRepository.save(fact);
        if (transfer) {
            targetFundService.syncMovement(plan.getTargetFundId(), savedFact.getIdempotencyKey(),
                    savedFact.getDate(), savedFact.getFactAmount());
        }

        if (closePlan) {
            // В той же транзакции: сумма брони — заплаченное, и пересчёт ниже её исполняет. Записано
            // больше брони — сумма прежняя: лишнее уменьшает «Свободно», как и без признака.
            BigDecimal settled = PlanRemainder.settledByAggregates(
                    eventRepository.findFactAggregatesByPlanIds(List.of(planId))).getOrDefault(planId, BigDecimal.ZERO);
            if (plan.getPlannedAmount() != null && settled.compareTo(plan.getPlannedAmount()) < 0) {
                plan.setPlannedAmount(settled);
                eventRepository.save(plan);
            }
        }
        resettlePlan(plan);

        if (accountMcp) mcpQuota.record(1);
        return toDto(savedFact, null, plan);
    }

    /**
     * Факт перевода и копилка меняются только вместе (ANO-169, ANO-201) — правило целиком в
     * {@link TargetFundService#syncMovement}; здесь только выбор копилки и ключа.
     *
     * <p>Копилка — события, иначе его плана: факты к плану, записанные до ANO-169, копилки не
     * помнили. Правка такого факта создаёт недостающее движение, а сам факт узнаёт свою
     * копилку; удаление обходится без движения — его и не было, счёт просто получает назад то,
     * что потерял. Нет ни копилки, ни ключа — связать нечего: новое движение легло бы вторым
     * поверх неизвестного старого.
     *
     * @param amount сумма, которую факт несёт после действия; {@code null} — факта больше нет
     */
    private void syncTransferMovement(FinancialEvent event, BigDecimal amount) {
        UUID fundId = event.getTargetFundId();
        if (fundId == null && event.getParentEventId() != null) {
            fundId = eventRepository.findById(event.getParentEventId())
                    .map(FinancialEvent::getTargetFundId)
                    .orElse(null);
            event.setTargetFundId(fundId);
        }
        if (fundId == null || event.getIdempotencyKey() == null) return;
        targetFundService.syncMovement(fundId, event.getIdempotencyKey(), event.getDate(),
                event.isDeleted() || amount == null ? BigDecimal.ZERO : amount);
    }

    /**
     * Приводит статус плана к погашению: {@code EXECUTED} значит «погашен полностью»,
     * а не «тронут» (ANO-155).
     *
     * <p>Раньше статус ставился ПЕРВЫМ ЖЕ фактом безусловно, и понятия «исполнен частично»
     * не было: чек на 300 снимал резерв продуктов на 20 000 целиком.
     *
     * <p><b>Почему пересчёт, а не отметка (ревью #45).</b> Погашение меняет не только
     * появление факта: факт можно уменьшить или снять, один из нескольких — удалить,
     * а плановую сумму — поднять. Статус, выставленный один раз при создании, после любой
     * из этих правок остаётся {@code EXECUTED} при положительном остатке, — и движок
     * кармашка вместе с нормой прогноза (оба держат только {@code PLANNED}) теряют деньги,
     * которые человек ещё должен. Поэтому статус пересчитывается на КАЖДОЙ правке,
     * влияющей на остаток, и всегда в обе стороны.
     *
     * <p>Два случая пропускаются намеренно. Собственный {@code factAmount} в строке плана —
     * легаси-путь PATCH: там статус не про детей, и пересчёт по ним «открыл» бы исполненный
     * план (расход посчитался бы дважды — ровно та проверка, что стоит в движковом
     * {@code isPendingPlan}). План без плановой суммы обязательства не несёт: измерять
     * нечего, и «погашен полностью» про него утверждать не о чем.
     */
    private void resettlePlan(FinancialEvent plan) {
        if (plan.getFactAmount() != null || plan.getPlannedAmount() == null) return;
        if (plan.getStatus() == EventStatus.CANCELLED) return;

        BigDecimal settled = eventRepository.findFactAggregatesByPlanIds(List.of(plan.getId())).stream()
                .findFirst()
                .map(FactAggregateProjection::getTotalAmount)
                .filter(Objects::nonNull)
                .orElse(BigDecimal.ZERO);
        EventStatus target = PlanRemainder.of(plan.getPlannedAmount(), settled).signum() == 0
                ? EventStatus.EXECUTED : EventStatus.PLANNED;
        if (plan.getStatus() != target) {
            plan.setStatus(target);
            eventRepository.save(plan);
        }
    }

    /**
     * Обновляет фактическую сумму события (PATCH-семантика).
     * Автоматически переключает статус самой записи: PLANNED ↔ EXECUTED по наличию factAmount.
     * Для FUND_TRANSFER копилка идёт за суммой факта на разницу — и при первом заполнении, и при
     * любой смене суммы ({@link #syncTransferMovement}, ANO-201).
     *
     * <p>Единственный путь правки уже записанного FACT (экран правки транзакции). Если у
     * записи есть родительский план, его статус пересчитывается по новому погашению
     * ({@link #resettlePlan}): уменьшенный или снятый факт снова открывает обязательство.
     *
     * <p>Строке плана — 400 (Р3, ANO-25): факт к плану — отдельная запись,
     * {@code POST /events/{planId}/facts}.
     *
     * @param id  идентификатор события
     * @param dto новая фактическая сумма (может быть {@code null} для отмены)
     * @return обновлённый DTO
     * @throws ResourceNotFoundException если событие не найдено
     * @throws ResponseStatusException   400, если это строка плана
     */
    @Transactional
    public FinancialEventDto updateFact(UUID id, FinancialEventUpdateFactDto dto) {
        FinancialEvent event = eventRepository.findById(id)
                .filter(e -> !e.isDeleted())
                .orElseThrow(() -> new ResourceNotFoundException("FinancialEvent", id));

        // Р3 (карта C1, Р3-Б): факт — только отдельной записью. Сумма факта в самой строке плана —
        // наследие: экран её не пишет, а у пути была дыра — факт в будущую строку снимал её из
        // резерва сразу, а сам считался только в свой день. Снять такой факт тоже нельзя:
        // легаси-строки разносит миграция после подсчёта на боевой базе, а не правка.
        if (event.getEventKind() == EventKind.PLAN) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A fact for a plan is a separate record: POST /events/" + id + "/facts");
        }

        // Ревью #96: перевод будущей датой поднял бы копилку уже сегодня, а счёт — только в день
        // перевода: ещё не ушедшие деньги можно было бы снять. Записи-факта будущей датой экран не
        // заводит, но старые могли остаться.
        if (event.getType() == EventType.FUND_TRANSFER && dto.factAmount() != null) {
            requireNotFuture(event.getDate());
        }

        // Срез 3 п. 2 (ANO-253): дата, категория и вид. Проверки — до первого сеттера: отказ не
        // оставляет запись наполовину переписанной.
        requireNotFuture(dto.date());
        String normalizedDescription = dto.description() != null
                ? descriptionFor(event.getType(), dto.description()) : null;
        FinancialEvent oldParent = event.getParentEventId() == null ? null
                : eventRepository.findById(event.getParentEventId()).filter(p -> !p.isDeleted()).orElse(null);
        // Запись к брони держит свою бронь: её гасит «Оплачено» или «своё», а не правка.
        boolean heldByPlan = oldParent != null && oldParent.getPriority() != Priority.MEDIUM;
        LocalDate date = dto.date() != null ? dto.date() : event.getDate();
        Category category = categoryForFact(event, dto.categoryId(), heldByPlan);
        Priority priority = dto.priority() != null ? dto.priority() : event.getPriority();
        // Срез 4, п. 1: отметка правится только у расхода без брони — запись к брони уже в плане.
        boolean onCredit = dto.onCredit() != null ? dto.onCredit() : event.isOnCredit();
        requireCreditOnlyForExpense(onCredit, event.getType());
        if (onCredit && heldByPlan) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A record to a booking cannot be on credit");
        }
        boolean moved = !Objects.equals(date, event.getDate()) || category != event.getCategory()
                || priority != event.getPriority() || onCredit != event.isOnCredit();
        // Правило п. 1 заново — только у правленой записи: старые записи не перепривязываются.
        UUID parentId = event.getParentEventId();
        if (moved && !heldByPlan && event.getType() != EventType.FUND_TRANSFER) {
            parentId = expectationFor(date, category, event.getType(), priority, onCredit)
                    .map(FinancialEvent::getId).orElse(null);
        }
        event.setDate(date);
        event.setCategory(category);
        event.setPriority(priority);
        event.setOnCredit(onCredit);
        event.setParentEventId(parentId);

        BigDecimal oldFact = event.getFactAmount();
        event.setFactAmount(dto.factAmount());
        if (dto.description() != null) {
            event.setDescription(normalizedDescription);
        }
        if (dto.rawInput() != null) event.setRawInput(dto.rawInput());   // ANO-33

        if (dto.factAmount() != null && event.getStatus() == EventStatus.PLANNED)
            event.setStatus(EventStatus.EXECUTED);
        else if (dto.factAmount() == null && event.getStatus() == EventStatus.EXECUTED)
            event.setStatus(EventStatus.PLANNED);

        // ANO-201: раньше копилка двигалась только при ПЕРВОМ заполнении факта (oldFact == null);
        // смена суммы уже записанного перевода меняла счёт и не трогала копилку — замерено:
        // 100 → 150 сдвинуло капитал на −50. Теперь копилка идёт за фактом на разницу.
        if (event.getType() == EventType.FUND_TRANSFER) {
            syncTransferMovement(event, dto.factAmount());
        }

        BigDecimal delta = (dto.factAmount() != null ? dto.factAmount() : BigDecimal.ZERO)
                .subtract(oldFact != null ? oldFact : BigDecimal.ZERO);
        log.info("fact_patch event_id={} category={} fact_old={} fact_new={} delta={}",
                id, event.getCategory().getName(), oldFact, dto.factAmount(), delta);

        FinancialEvent saved = eventRepository.save(event);
        // Ревью #45: это единственный путь правки уже записанного факта. Уменьшенный или
        // снятый факт гасит план меньше, чем гасил, — родитель обязан снова открыться.
        // Срез 3 п. 2: запись могла уйти к другой строке — пересчитываются обе.
        if (oldParent != null) resettlePlan(oldParent);
        if (saved.getParentEventId() != null && !saved.getParentEventId().equals(oldParent != null ? oldParent.getId() : null)) {
            eventRepository.findById(saved.getParentEventId())
                    .filter(p -> !p.isDeleted())
                    .ifPresent(this::resettlePlan);
        }
        return toDto(saved, null, null);
    }

    /**
     * Категория записи после правки (срез 3 п. 2). Та же — всегда можно; другая — только живая, того же
     * типа и не у записи к брони: у неё категория — от брони. У перевода в копилку другой категории нет
     * вовсе: тип перевода — не тип ни одной категории, и проверка типа отказывает ему сама.
     */
    private Category categoryForFact(FinancialEvent event, UUID categoryId, boolean heldByPlan) {
        if (categoryId == null || event.getCategory() != null && categoryId.equals(event.getCategory().getId())) {
            return event.getCategory();
        }
        if (heldByPlan) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A record to a booking keeps the booking's category");
        }
        Category category = categoryRepository.findById(categoryId)
                .filter(c -> !c.isDeleted())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Category " + categoryId + " not found or deleted"));
        if (category.getType() == null || !category.getType().name().equals(event.getType().name())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Category " + category.getName() + " is not of type " + event.getType());
        }
        return category;
    }

    /**
     * Циклически переключает приоритет события: HIGH → MEDIUM → LOW → HIGH.
     *
     * @param id идентификатор события
     * @return обновлённый DTO
     * @throws ResourceNotFoundException если событие не найдено
     * @throws ResponseStatusException   400, если строка — хотелка с экрана «Хотелки» (ANO-183)
     */
    @Transactional
    public FinancialEventDto cyclePriority(UUID id) {
        FinancialEvent event = eventRepository.findById(id)
                .filter(e -> !e.isDeleted())
                .orElseThrow(() -> new ResourceNotFoundException("FinancialEvent", id));
        Priority next = categoryService.nextPriority(event.getPriority());
        requireWishlistCharacter(event, next);
        event.setPriority(next);
        return toDto(eventRepository.save(event), null, null);
    }

    /**
     * Характер строки с экрана «Хотелки» — всегда «Хотелка» (ANO-183): инвариант I1 спеки 29.05,
     * в базе — {@code chk_wishlist_status_only_low}. Без проверки здесь запись доходила до базы, и
     * наружу уходило 409 «Operation conflicts with a data constraint», по которому экран не может
     * сказать, в чём дело. О хотелке решают на её экране: зафиксировать, отложить, вернуть в
     * обсуждение.
     *
     * @throws ResponseStatusException 400, если строка — хотелка, а характер не LOW
     */
    private static void requireWishlistCharacter(FinancialEvent event, Priority priority) {
        if (event.getWishlistStatus() != null && priority != Priority.LOW) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Priority of a wishlist item is always LOW — decide on it on the wishlist screen");
        }
    }

    /**
     * Устанавливает статус item'а в модуле /wishlist (OPEN/FIXED/DISMISSED).
     * Применимо только к LOW-приоритетным событиям (хотелкам) — иначе 400.
     * Идемпотентно: запись того же значения не меняет состояние.
     *
     * @param id     идентификатор события
     * @param status новый wishlist-статус
     * @throws ResourceNotFoundException если событие не найдено или удалено
     * @throws ResponseStatusException   400, если приоритет события не LOW
     */
    @Transactional
    public void setWishlistStatus(UUID id, WishlistStatus status) {
        setWishlistStatus(id, status, false);
    }

    /**
     * То же плюс явный выбор судьбы артефакта, созданного конверсией (ANO-103, спека §66:
     * «артефакт остаётся (или удаляется по явному выбору)»).
     *
     * <p><b>Операция атомарна.</b> Если артефакт удалить нельзя, откатывается и смена статуса:
     * иначе пришлось бы отдавать наружу «статус сменил, удалить не смог», а для этого у ручки
     * нет тела ответа. Запертым человек при этом не остаётся — возврат БЕЗ флага работает всегда
     * и ничем не ограничен, отказ касается только удаления.
     *
     * @param deleteArtifact удалить ли созданный артефакт
     * @throws ResponseStatusException 409, если у артефакта есть факты (план) или деньги (копилка)
     */
    @Transactional
    public void setWishlistStatus(UUID id, WishlistStatus status, boolean deleteArtifact) {
        FinancialEvent e = eventRepository.findById(id)
                .filter(ev -> !ev.isDeleted())
                .orElseThrow(() -> new ResourceNotFoundException("FinancialEvent", id));
        if (e.getPriority() != Priority.LOW) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "wishlist_status applies to LOW-priority events only");
        }
        if (deleteArtifact) {
            wishlistArtifactService.deleteArtifact(e.getConvertedToEventId(), e.getConvertedToFundId());
            e.setConvertedToEventId(null);
            e.setConvertedToFundId(null);
        }
        e.setWishlistStatus(status);   // idempotent: same value is a no-op write
        eventRepository.save(e);
    }

    /**
     * Удаляет событие с учётом scope. THIS — мягкое удаление только этого события
     * с сохранением контрактов плана-факта:
     * <ul>
     *   <li>PLAN с привязанными активными FACT-записями → 409 CONFLICT;</li>
     *   <li>удаление FACT → статус родительского PLAN пересчитывается по оставшемуся
     *       погашению ({@link #resettlePlan}), а не только при удалении последнего.</li>
     * </ul>
     * FOLLOWING/ALL — делегирует в ruleService.deleteScope.
     *
     * @param id    идентификатор события
     * @param scope область применения удаления
     * @throws ResourceNotFoundException если событие не найдено
     * @throws ResponseStatusException   400 при FOLLOWING/ALL для non-recurring; 409 при PLAN с FACTs
     */
    @Transactional
    public void delete(UUID id, ScopeEnum scope) {
        FinancialEvent event = eventRepository.findById(id)
                .filter(e -> !e.isDeleted())
                .orElseThrow(() -> new ResourceNotFoundException("FinancialEvent", id));

        if (scope != ScopeEnum.THIS && event.getRecurringRule() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Scope FOLLOWING/ALL requires a recurring event");
        }

        if (scope == ScopeEnum.THIS) {
            // 409 guard: cannot delete a PLAN that still has linked active FACTs
            if (event.getEventKind() == EventKind.PLAN) {
                List<FactAggregateProjection> aggs =
                        eventRepository.findFactAggregatesByPlanIds(List.of(id));
                if (!aggs.isEmpty() && aggs.get(0).getCount() > 0) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "Cannot delete PLAN with linked FACTs — delete FACTs first");
                }
            }

            // П4 (решение 84): пропуск строки серии — перестройка серии её не вернёт. Сдвинутая помнит первую дату.
            if (event.getRecurringRule() != null && event.getRuleDate() == null) {
                event.setRuleDate(event.getDate());
            }
            event.setDeleted(true);
            eventRepository.save(event);
            eventRepository.flush();

            // ANO-201: удалённый перевод обязан забрать деньги и из копилки. Раньше движение с
            // тем же ключом оставалось живым: счёт получал деньги назад, копилка их не отдавала
            // — замерено +100 к капиталу из воздуха. Отказ здесь откатывает и само удаление.
            if (event.getType() == EventType.FUND_TRANSFER) {
                syncTransferMovement(event, null);
            }

            // Удалили факт — план погашен меньше, чем был. Ревью #45: раньше план
            // возвращался в PLANNED, только если фактов не осталось ВОВСЕ, и удаление
            // одного из нескольких оставляло его закрытым с непогашенным остатком.
            if (event.getEventKind() == EventKind.FACT && event.getParentEventId() != null) {
                eventRepository.findById(event.getParentEventId())
                        .filter(p -> !p.isDeleted())
                        .ifPresent(this::resettlePlan);
            }
            return;
        }
        ruleService.deleteScope(event, scope);
    }

    /** Convenience overload used by callers that don't need enrichment. */
    public FinancialEventDto toDto(FinancialEvent e) {
        return toDto(e, null, null);
    }

    /**
     * Конвертирует entity в DTO с обогащением: агрегаты FACT-записей, описание
     * родительского PLAN, название фонда. Загружает fundName из БД (N+1 допустим
     * для единичных вызовов; пакетная загрузка — в {@link #findByPeriod}).
     *
     * @param e          entity события
     * @param agg        агрегат привязанных FACT-записей (может быть {@code null})
     * @param parentPlan родительский PLAN (может быть {@code null})
     * @return обогащённый DTO
     */
    public FinancialEventDto toDto(FinancialEvent e,
                                   FactAggregateProjection agg,
                                   FinancialEvent parentPlan) {
        String fundName = null;
        if (e.getTargetFundId() != null) {
            fundName = targetFundRepository.findById(e.getTargetFundId())
                    .map(TargetFund::getName).orElse(null);
        }
        return toDto(e, agg, parentPlan, fundName);
    }

    /**
     * Внутренний маппер entity → DTO с уже загруженным именем фонда.
     *
     * @param e          entity события
     * @param agg        агрегат привязанных FACT (может быть {@code null})
     * @param parentPlan родительский PLAN (может быть {@code null})
     * @param fundName   название целевого фонда (может быть {@code null})
     * @return обогащённый DTO
     */
    private FinancialEventDto toDto(FinancialEvent e,
                                    FactAggregateProjection agg,
                                    FinancialEvent parentPlan,
                                    String fundName) {
        int linkedFactsCount = agg != null ? agg.getCount().intValue() : 0;
        BigDecimal linkedFactsAmount = agg != null ? agg.getTotalAmount() : null;

        String parentPlanDescription = null;
        if (parentPlan != null) {
            parentPlanDescription = parentPlan.getDescription() != null
                    ? parentPlan.getDescription()
                    : parentPlan.getCategory().getName();
        }

        UUID recurringRuleId = e.getRecurringRule() != null ? e.getRecurringRule().getId() : null;
        ru.selfin.backend.model.enums.RecurringFrequency recurringFrequency =
                e.getRecurringRule() != null ? e.getRecurringRule().getFrequency() : null;
        Integer recurringDayOfMonth = e.getRecurringRule() != null ? e.getRecurringRule().getDayOfMonth() : null;
        Integer recurringMonthOfYear = e.getRecurringRule() != null ? e.getRecurringRule().getMonthOfYear() : null;
        Integer recurringDayOfWeek = e.getRecurringRule() != null ? e.getRecurringRule().getDayOfWeek() : null;
        LocalDate recurringStartDate = e.getRecurringRule() != null ? e.getRecurringRule().getStartDate() : null;
        LocalDate recurringEndDate = e.getRecurringRule() != null ? e.getRecurringRule().getEndDate() : null;

        return new FinancialEventDto(
                e.getId(), e.getDate(),
                e.getCategory().getId(), e.getCategory().getName(),
                e.getType(), e.getPlannedAmount(), e.getFactAmount(),
                e.getStatus(), e.getPriority(), e.getDescription(),
                e.getRawInput(), e.getCreatedAt(),
                e.getTargetFundId(), fundName, e.getUrl(),
                e.getEventKind(), e.getParentEventId(),
                linkedFactsCount, linkedFactsAmount, parentPlanDescription,
                parentPlan != null ? parentPlan.getPriority() : null,
                recurringRuleId, recurringFrequency, recurringDayOfMonth, recurringMonthOfYear,
                recurringDayOfWeek,
                recurringStartDate, recurringEndDate, e.getRuleDate(),
                e.getWishlistStatus(), e.isOnCredit());
    }

    /**
     * Создаёт хотелку: LOW-приоритетное PLANNED-событие типа EXPENSE в статусе
     * {@link WishlistStatus#OPEN}. Категория «Хотелки» — системная: заводится при первом
     * вызове, удалённая возвращается (ANO-224). Срок необязателен.
     *
     * <p>Статус проставляется ЗДЕСЬ, одной транзакцией (ANO-34). Раньше он оставался
     * null, и запись выпадала из обеих wishlist-выборок ({@code findAllWishlistEvents}
     * и {@code findByWishlistStatusInAndDeletedFalse}) — то есть создавалась невидимой
     * везде. Это же снимает двухфазный create «POST + PATCH», который оставлял сироту
     * при падении второго шага.
     *
     * @param dto описание, сумма и (необязательно) срок хотелки
     * @return DTO созданного события
     */
    @Transactional
    public FinancialEventDto createWishlistItem(WishlistCreateDto dto) {
        Category category = categoryService.systemCategory(SystemCategory.WISHLIST);

        FinancialEvent event = FinancialEvent.builder()
                .eventKind(EventKind.PLAN)
                .category(category)
                .type(EventType.EXPENSE)
                .priority(Priority.LOW)
                .status(EventStatus.PLANNED)
                .wishlistStatus(WishlistStatus.OPEN)
                .description(dto.description())
                .plannedAmount(dto.plannedAmount())
                .date(dto.date())
                .url(dto.url())
                .build();

        return toDto(eventRepository.save(event), null, null);
    }
}
