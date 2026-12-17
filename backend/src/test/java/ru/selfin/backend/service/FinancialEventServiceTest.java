package ru.selfin.backend.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import ru.selfin.backend.dto.*;
import ru.selfin.backend.exception.ResourceNotFoundException;
import ru.selfin.backend.model.*;
import ru.selfin.backend.model.enums.*;
import ru.selfin.backend.repository.CategoryRepository;
import ru.selfin.backend.repository.FactAggregateProjection;
import ru.selfin.backend.repository.FinancialEventRepository;
import ru.selfin.backend.repository.TargetFundRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FinancialEventServiceTest {

    private final FinancialEventRepository eventRepository = mock(FinancialEventRepository.class);
    private final CategoryRepository categoryRepository = mock(CategoryRepository.class);
    private final TargetFundRepository targetFundRepository = mock(TargetFundRepository.class);
    private final CategoryService categoryService = mock(CategoryService.class);
    private final TargetFundService targetFundService = mock(TargetFundService.class);
    private final RecurringRuleService ruleService = mock(RecurringRuleService.class);

    // Build service and inject the @Lazy TargetFundService + RecurringRuleService via reflection
    private final FinancialEventService service;
    {
        service = new FinancialEventService(eventRepository, mock(McpWriteQuota.class), categoryRepository, targetFundRepository, categoryService, Clock.systemDefaultZone(), ruleService, mock(WishlistArtifactService.class));
        try {
            var field = FinancialEventService.class.getDeclaredField("targetFundService");
            field.setAccessible(true);
            field.set(service, targetFundService);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    @DisplayName("createLinkedFact: бросает ResourceNotFoundException если plan не найден")
    void createLinkedFact_planNotFound_throws() {
        when(eventRepository.findById(any())).thenReturn(Optional.empty());

        assertThatThrownBy(() ->
                service.createLinkedFact(UUID.randomUUID(), UUID.randomUUID(),
                        new FactCreateDto(LocalDate.now(), BigDecimal.TEN, null, null, null)))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("createLinkedFact: бросает ResourceNotFoundException если запись — FACT, не PLAN")
    void createLinkedFact_notAPlan_throws() {
        UUID factId = UUID.randomUUID();
        FinancialEvent fact = aFact(factId);
        when(eventRepository.findById(factId)).thenReturn(Optional.of(fact));

        assertThatThrownBy(() ->
                service.createLinkedFact(factId, UUID.randomUUID(),
                        new FactCreateDto(LocalDate.now(), BigDecimal.TEN, null, null, null)))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("createLinkedFact: создаёт FACT запись и привязывает её к плану")
    void createLinkedFact_success_createsFact() {
        UUID planId = UUID.randomUUID();
        Category cat = category();
        FinancialEvent plan = aPlan(planId, cat, EventStatus.PLANNED);

        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(targetFundRepository.findById(any())).thenReturn(Optional.empty());

        FinancialEvent savedFact = FinancialEvent.builder()
                .id(UUID.randomUUID())
                .eventKind(EventKind.FACT)
                .parentEventId(planId)
                .date(LocalDate.now())
                .category(cat)
                .type(EventType.EXPENSE)
                .factAmount(BigDecimal.TEN)
                .status(EventStatus.EXECUTED)
                .build();
        // first save = fact, second save = plan status update
        when(eventRepository.save(any())).thenReturn(savedFact, plan);
        when(eventRepository.findFactAggregatesByPlanIds(any())).thenReturn(Collections.emptyList());

        FinancialEventDto result = service.createLinkedFact(planId, UUID.randomUUID(),
                new FactCreateDto(LocalDate.now(), BigDecimal.TEN, "оплатил", null, null));

        assertThat(result.eventKind()).isEqualTo(EventKind.FACT);
        assertThat(result.parentEventId()).isEqualTo(planId);
        assertThat(result.factAmount()).isEqualByComparingTo(BigDecimal.TEN);
        // ANO-155: десятка из пяти тысяч обязательство не закрывает — план остаётся
        // в PLANNED с остатком. Смысл статуса проверяют partialFact_keepsPlanPlanned
        // и factCoveringPlan_marksExecuted.
        assertThat(plan.getStatus()).isEqualTo(EventStatus.PLANNED);
        verify(eventRepository, times(1)).save(any());
    }

    // ====== ANO-155: статус значит «погашен полностью», а не «тронут» ======

    /** Заглушка агрегата фактов по плану. */
    private static FactAggregateProjection agg(UUID planId, String total) {
        return new FactAggregateProjection() {
            public UUID getParentEventId() { return planId; }
            public Long getCount() { return 1L; }
            public BigDecimal getTotalAmount() { return new BigDecimal(total); }
        };
    }

    @Test
    @DisplayName("ANO-155: частичный факт оставляет план в PLANNED — остаток ещё впереди")
    void partialFact_keepsPlanPlanned() {
        UUID planId = UUID.randomUUID();
        FinancialEvent plan = aPlan(planId, category(), EventStatus.PLANNED);   // план 5 000
        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(eventRepository.findFactAggregatesByPlanIds(any())).thenReturn(List.of(agg(planId, "300")));

        service.createLinkedFact(planId, UUID.randomUUID(),
                new FactCreateDto(LocalDate.now(), new BigDecimal("300"), null, null, null));

        assertThat(plan.getStatus())
                .as("чек на 300 из 5 000 не закрывает обязательство")
                .isEqualTo(EventStatus.PLANNED);
    }

    @Test
    @DisplayName("ANO-155: факт на всю сумму переводит план в EXECUTED")
    void factCoveringPlan_marksExecuted() {
        UUID planId = UUID.randomUUID();
        FinancialEvent plan = aPlan(planId, category(), EventStatus.PLANNED);
        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(eventRepository.findFactAggregatesByPlanIds(any())).thenReturn(List.of(agg(planId, "5000")));

        service.createLinkedFact(planId, UUID.randomUUID(),
                new FactCreateDto(LocalDate.now(), new BigDecimal("5000"), null, null, null));

        assertThat(plan.getStatus()).isEqualTo(EventStatus.EXECUTED);
    }

    @Test
    @DisplayName("ANO-155: переплата тоже закрывает план")
    void overpayingFact_marksExecuted() {
        UUID planId = UUID.randomUUID();
        FinancialEvent plan = aPlan(planId, category(), EventStatus.PLANNED);
        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(eventRepository.findFactAggregatesByPlanIds(any())).thenReturn(List.of(agg(planId, "7300")));

        service.createLinkedFact(planId, UUID.randomUUID(),
                new FactCreateDto(LocalDate.now(), new BigDecimal("7300"), null, null, null));

        assertThat(plan.getStatus()).isEqualTo(EventStatus.EXECUTED);
    }

    // ====== ANO-155: факт значит «деньги ушли» — в будущем они уйти не могли ======

    @Test
    @DisplayName("ANO-155: связанный факт с будущей датой — 400, ничего не сохранено")
    void createLinkedFact_futureDate_throws400_andSavesNothing() {
        // Такой факт не попадал в остаток (окно по asOfDate) и при этом снимал план
        // с траектории: расход исчезал с обеих сторон, кармашек рос на сумму плана.
        UUID planId = UUID.randomUUID();
        FinancialEvent plan = aPlan(planId, category(), EventStatus.PLANNED);
        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));

        assertThatThrownBy(() -> service.createLinkedFact(planId, UUID.randomUUID(),
                new FactCreateDto(LocalDate.now().plusDays(1), new BigDecimal("5480"), null, null, null)))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("must not be in the future");

        verify(eventRepository, never()).save(any());
        assertThat(plan.getStatus())
                .as("план обязан остаться нетронутым: факта-то не появилось")
                .isEqualTo(EventStatus.PLANNED);
    }

    // Границу «сегодня можно» держит createLinkedFact_success_createsFact — он пишет
    // факт сегодняшним числом. Отдельной формы не заводим, чтобы не дублировать.

    @Test
    @DisplayName("ANO-155: внеплановый факт с будущей датой — 400")
    void createStandaloneFact_futureDate_throws400() {
        Category cat = category();
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));

        assertThatThrownBy(() -> service.createStandaloneFact(UUID.randomUUID(), new StandaloneFactCreateDto(
                LocalDate.now().plusDays(1), cat.getId(), EventType.EXPENSE,
                new BigDecimal("300"), null, null, null)))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("must not be in the future");

        verify(eventRepository, never()).save(any());
    }

    @Test
    @DisplayName("ANO-155: внеплановый факт сегодняшним числом принимается")
    void createStandaloneFact_todayDate_isAccepted() {
        // Граница включительно: сегодня деньги уйти уже могли.
        Category cat = category();
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.save(any())).thenAnswer(i -> {
            FinancialEvent e = i.getArgument(0);
            if (e.getId() == null) e.setId(UUID.randomUUID());
            return e;
        });

        FinancialEventDto result = service.createStandaloneFact(UUID.randomUUID(), new StandaloneFactCreateDto(
                LocalDate.now(), cat.getId(), EventType.EXPENSE,
                new BigDecimal("300"), null, null, null));

        assertThat(result.eventKind()).isEqualTo(EventKind.FACT);
        assertThat(result.date()).isEqualTo(LocalDate.now());
    }

    @Test
    @DisplayName("createLinkedFact: без priority в DTO — наследует от плана")
    void createLinkedFact_noPriority_inheritsPlanPriority() {
        UUID planId = UUID.randomUUID();
        Category cat = category(); // returns Priority.HIGH
        FinancialEvent plan = aPlan(planId, cat, EventStatus.PLANNED);

        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(targetFundRepository.findById(any())).thenReturn(Optional.empty());

        FinancialEvent[] saved = new FinancialEvent[1];
        when(eventRepository.save(any())).thenAnswer(inv -> {
            FinancialEvent e = inv.getArgument(0);
            if (e.getEventKind() == EventKind.FACT) saved[0] = e;
            return e;
        });
        when(eventRepository.findFactAggregatesByPlanIds(any())).thenReturn(Collections.emptyList());

        service.createLinkedFact(planId, UUID.randomUUID(),
                new FactCreateDto(LocalDate.now(), BigDecimal.TEN, null, null, null));

        assertThat(saved[0].getPriority()).isEqualTo(Priority.HIGH);
    }

    @Test
    @DisplayName("createLinkedFact: priority в DTO — использует его, не наследует")
    void createLinkedFact_withPriority_usesDtoPriority() {
        UUID planId = UUID.randomUUID();
        Category cat = category(); // returns Priority.HIGH
        FinancialEvent plan = aPlan(planId, cat, EventStatus.PLANNED);

        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(targetFundRepository.findById(any())).thenReturn(Optional.empty());

        FinancialEvent[] saved = new FinancialEvent[1];
        when(eventRepository.save(any())).thenAnswer(inv -> {
            FinancialEvent e = inv.getArgument(0);
            if (e.getEventKind() == EventKind.FACT) saved[0] = e;
            return e;
        });
        when(eventRepository.findFactAggregatesByPlanIds(any())).thenReturn(Collections.emptyList());

        service.createLinkedFact(planId, UUID.randomUUID(),
                new FactCreateDto(LocalDate.now(), BigDecimal.TEN, null, Priority.LOW, null));

        assertThat(saved[0].getPriority()).isEqualTo(Priority.LOW);
    }

    @Test
    @DisplayName("delete THIS: бросает 409 при попытке удалить PLAN с привязанными FACTs")
    void delete_THIS_planWithFacts_throws409() {
        UUID planId = UUID.randomUUID();
        FinancialEvent plan = aPlan(planId, category(), EventStatus.EXECUTED);
        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));

        FactAggregateProjection agg = mock(FactAggregateProjection.class);
        when(agg.getCount()).thenReturn(1L);
        when(eventRepository.findFactAggregatesByPlanIds(List.of(planId))).thenReturn(List.of(agg));

        assertThatThrownBy(() -> service.delete(planId, ScopeEnum.THIS))
                .hasMessageContaining("Cannot delete PLAN");
    }

    @Test
    @DisplayName("delete THIS: удаление FACT переводит родительский PLAN обратно в PLANNED")
    void delete_THIS_lastFact_revertsPlanToPlanned() {
        UUID planId = UUID.randomUUID();
        UUID factId = UUID.randomUUID();
        Category cat = category();
        FinancialEvent plan = aPlan(planId, cat, EventStatus.EXECUTED);
        FinancialEvent fact = FinancialEvent.builder()
                .id(factId)
                .eventKind(EventKind.FACT)
                .parentEventId(planId)
                .category(cat)
                .type(EventType.EXPENSE)
                .factAmount(BigDecimal.TEN)
                .status(EventStatus.EXECUTED)
                .deleted(false)
                .build();

        when(eventRepository.findById(factId)).thenReturn(Optional.of(fact));
        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));
        // After deletion, no remaining facts
        when(eventRepository.findFactAggregatesByPlanIds(List.of(planId)))
                .thenReturn(Collections.emptyList());
        when(eventRepository.save(any())).thenReturn(fact);
        doNothing().when(eventRepository).flush();

        service.delete(factId, ScopeEnum.THIS);

        assertThat(plan.getStatus()).isEqualTo(EventStatus.PLANNED);
        verify(eventRepository, times(2)).save(any()); // deleted fact + reverted plan
    }

    // --- Task 3.7 test ---

    @Test
    @DisplayName("ANO-91: FACT НЕ наследует recurringRule — связь с рецептом идёт через parentEventId")
    void createLinkedFact_doesNotInherit_recurringRule_from_parent_plan() {
        UUID planId = UUID.randomUUID();
        Category cat = Category.builder().id(UUID.randomUUID()).build();
        RecurringRule rule = RecurringRule.builder().id(UUID.randomUUID()).build();
        FinancialEvent plan = FinancialEvent.builder()
                .id(planId)
                .eventKind(EventKind.PLAN)
                .category(cat)
                .type(EventType.EXPENSE)
                .recurringRule(rule)
                .priority(Priority.HIGH)
                .status(EventStatus.PLANNED)
                .build();

        when(eventRepository.findById(planId)).thenReturn(java.util.Optional.of(plan));
        when(eventRepository.save(any(FinancialEvent.class))).thenAnswer(inv -> inv.getArgument(0));
        when(targetFundRepository.findById(any())).thenReturn(java.util.Optional.empty());

        var factDto = new ru.selfin.backend.dto.FactCreateDto(
                LocalDate.now(), new BigDecimal("90000"), "Оплачено", null, null);

        service.createLinkedFact(planId, UUID.randomUUID(), factDto);

        ArgumentCaptor<FinancialEvent> cap = ArgumentCaptor.forClass(FinancialEvent.class);
        verify(eventRepository, atLeastOnce()).save(cap.capture());
        // First saved entity is the new FACT row.
        FinancialEvent fact = cap.getAllValues().get(0);
        assertThat(fact.getEventKind()).isEqualTo(EventKind.FACT);

        // До ANO-91 здесь стояло isSameAs(rule), и этот тест был ЗЕЛЁНЫМ при полностью
        // сломанном поведении: на моках нет базы, а значит нет и уникального индекса
        // uq_events_rule_date_active, об который наследование разбивалось в проде. Тест не
        // просто пропустил дефект — он зафиксировал его как требование. Настоящую проверку
        // делает RecurringFactIT на Testcontainers.
        assertThat(fact.getRecurringRule())
                .as("recurring_rule_id — поле плана; факту оно не принадлежит")
                .isNull();
        assertThat(fact.getParentEventId())
                .as("связь с рецептом остаётся через родителя")
                .isEqualTo(planId);
    }

    // --- Task 3.3 tests ---

    @Test
    @DisplayName("createIdempotent: recurring != null delegates to ruleService and returns head event")
    void createIdempotent_withRecurring_delegatesToRuleService() {
        UUID idempKey = UUID.randomUUID();
        Category cat = category();
        when(eventRepository.findByIdempotencyKey(idempKey)).thenReturn(Optional.empty());
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));

        RecurringRule rule = RecurringRule.builder().id(UUID.randomUUID()).build();
        LocalDate start = LocalDate.now().plusMonths(1).withDayOfMonth(15);
        FinancialEvent headEvent = FinancialEvent.builder()
                .id(UUID.randomUUID()).eventKind(EventKind.PLAN).category(cat)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("5000"))
                .date(start).status(EventStatus.PLANNED).priority(Priority.HIGH)
                .recurringRule(rule)
                .build();
        FinancialEvent tailEvent = FinancialEvent.builder()
                .id(UUID.randomUUID()).eventKind(EventKind.PLAN).category(cat)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("5000"))
                .date(start.plusMonths(1)).status(EventStatus.PLANNED).priority(Priority.HIGH)
                .recurringRule(rule)
                .build();

        RecurringConfigDto cfg = new RecurringConfigDto(RecurringFrequency.MONTHLY, 15, null, start, null);
        when(ruleService.createFromDto(eq(cat), eq(EventType.EXPENSE), any(), eq(Priority.HIGH),
                any(), any(), any(), eq(cfg)))
                .thenReturn(new RecurringRuleService.CreateResult(rule, List.of(headEvent, tailEvent)));
        when(eventRepository.save(any(FinancialEvent.class))).thenAnswer(inv -> inv.getArgument(0));
        when(targetFundRepository.findById(any())).thenReturn(Optional.empty());

        var dto = new FinancialEventCreateDto(start, cat.getId(), EventType.EXPENSE,
                new BigDecimal("5000"), Priority.HIGH, "Ипотека", null, null, cfg);

        FinancialEventDto result = service.createIdempotent(idempKey, dto);

        verify(ruleService).createFromDto(eq(cat), eq(EventType.EXPENSE), any(), eq(Priority.HIGH),
                eq("Ипотека"), isNull(), isNull(), eq(cfg));
        ArgumentCaptor<FinancialEvent> cap = ArgumentCaptor.forClass(FinancialEvent.class);
        verify(eventRepository).save(cap.capture());
        assertThat(cap.getValue().getIdempotencyKey()).isEqualTo(idempKey);
        assertThat(result.eventKind()).isEqualTo(EventKind.PLAN);
    }

    @Test
    @DisplayName("createIdempotent: recurring == null does NOT call ruleService")
    void createIdempotent_withoutRecurring_doesNotCallRuleService() {
        UUID idempKey = UUID.randomUUID();
        Category cat = category();
        when(eventRepository.findByIdempotencyKey(idempKey)).thenReturn(Optional.empty());
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.save(any(FinancialEvent.class))).thenAnswer(inv -> inv.getArgument(0));
        when(targetFundRepository.findById(any())).thenReturn(Optional.empty());

        var dto = new FinancialEventCreateDto(LocalDate.now(), cat.getId(), EventType.EXPENSE,
                new BigDecimal("5000"), Priority.HIGH, null, null, null, null);

        service.createIdempotent(idempKey, dto);

        verifyNoInteractions(ruleService);
    }

    // --- Task 3.4b tests ---

    @Test
    @DisplayName("update THIS on recurring event: updates only that event, no ruleService interaction")
    void update_THIS_on_recurring_event_updates_only_that_event() {
        UUID id = UUID.randomUUID();
        Category cat = category();
        RecurringRule rule = RecurringRule.builder().id(UUID.randomUUID()).build();
        FinancialEvent event = FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(cat)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("5000"))
                .date(LocalDate.now()).status(EventStatus.PLANNED).priority(Priority.HIGH)
                .recurringRule(rule).deleted(false).build();

        when(eventRepository.findById(id)).thenReturn(Optional.of(event));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.save(any(FinancialEvent.class))).thenAnswer(inv -> inv.getArgument(0));
        when(targetFundRepository.findById(any())).thenReturn(Optional.empty());

        var dto = new FinancialEventCreateDto(LocalDate.now(), cat.getId(), EventType.EXPENSE,
                new BigDecimal("6000"), Priority.HIGH, null, null, null, null);

        service.update(id, ScopeEnum.THIS, dto);

        verifyNoInteractions(ruleService);
        assertThat(event.getPlannedAmount()).isEqualByComparingTo("6000");
        assertThat(event.getRuleDate()).as("дата та же — это не сдвиг, серия правит строку дальше").isNull();
    }

    @Test
    @DisplayName("П4: сдвиг строки серии «Изменить этот» — строка помнит дату правила, с которой её сдвинули, и только первую")
    void update_THIS_shiftOfSeriesRow_remembersRuleDate() {
        UUID id = UUID.randomUUID();
        Category cat = category();
        LocalDate ruleDate = LocalDate.now().plusMonths(1).withDayOfMonth(10);
        FinancialEvent event = FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(cat)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("5000"))
                .date(ruleDate).status(EventStatus.PLANNED).priority(Priority.HIGH)
                .recurringRule(RecurringRule.builder().id(UUID.randomUUID()).build()).deleted(false).build();
        when(eventRepository.findById(id)).thenReturn(Optional.of(event));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.save(any(FinancialEvent.class))).thenAnswer(inv -> inv.getArgument(0));

        service.update(id, ScopeEnum.THIS, new FinancialEventCreateDto(ruleDate.plusDays(3), cat.getId(),
                EventType.EXPENSE, new BigDecimal("5000"), Priority.HIGH, null, null, null, null));
        service.update(id, ScopeEnum.THIS, new FinancialEventCreateDto(ruleDate.plusDays(5), cat.getId(),
                EventType.EXPENSE, new BigDecimal("5000"), Priority.HIGH, null, null, null, null));

        assertThat(event.getDate()).isEqualTo(ruleDate.plusDays(5));
        assertThat(event.getRuleDate()).isEqualTo(ruleDate);

        // Вернули на число правила — строка снова идёт за серией (ревью субагентом).
        service.update(id, ScopeEnum.THIS, new FinancialEventCreateDto(ruleDate, cat.getId(),
                EventType.EXPENSE, new BigDecimal("5000"), Priority.HIGH, null, null, null, null));
        assertThat(event.getRuleDate()).isNull();

        // Разовая строка — не серия: перенос даты правила у неё не оставляет.
        event.setRecurringRule(null);
        event.setRuleDate(null);
        service.update(id, ScopeEnum.THIS, new FinancialEventCreateDto(ruleDate.plusDays(7), cat.getId(),
                EventType.EXPENSE, new BigDecimal("5000"), Priority.HIGH, null, null, null, null));
        assertThat(event.getRuleDate()).isNull();
    }

    @Test
    @DisplayName("П4: «Этот и дальше» со сдвинутой строки — перестройка с периода её даты правила, а не новой даты")
    void update_FOLLOWING_fromShiftedRow_regeneratesFromRuleDatePeriod() {
        UUID id = UUID.randomUUID();
        Category cat = category();
        RecurringRule rule = RecurringRule.builder().id(UUID.randomUUID()).category(cat).eventType(EventType.EXPENSE)
                .frequency(RecurringFrequency.MONTHLY).startDate(LocalDate.now().minusMonths(2)).build();
        LocalDate ruleDate = LocalDate.now().plusMonths(1).withDayOfMonth(28);
        FinancialEvent event = FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(cat)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("5000"))
                .date(ruleDate.plusMonths(1).withDayOfMonth(2)).ruleDate(ruleDate)
                .status(EventStatus.PLANNED).priority(Priority.HIGH).recurringRule(rule).deleted(false).build();
        when(eventRepository.findById(id)).thenReturn(Optional.of(event));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.findFirstByRecurringRuleIdAndDeletedFalseAndDateGreaterThanEqualOrderByDateAsc(
                rule.getId(), ruleDate.withDayOfMonth(1))).thenReturn(Optional.of(event));

        service.update(id, ScopeEnum.FOLLOWING, new FinancialEventCreateDto(event.getDate(), cat.getId(),
                EventType.EXPENSE, new BigDecimal("7000"), null, null, null, null, null));

        verify(ruleService).regenerate(rule, ruleDate.withDayOfMonth(1));
        assertThat(event.getRuleDate()).as("дату не трогали — строка остаётся сдвинутой").isEqualTo(ruleDate);
    }

    @Test
    @DisplayName("П4: «Этот и дальше» со строки, сдвинутой в прошлый месяц, — с периода её даты; ответ — строка оттуда, не 500")
    void update_FOLLOWING_fromRowShiftedIntoPreviousMonth_regeneratesFromItsDatePeriod() {
        UUID id = UUID.randomUUID();
        Category cat = category();
        RecurringRule rule = RecurringRule.builder().id(UUID.randomUUID()).category(cat).eventType(EventType.EXPENSE)
                .frequency(RecurringFrequency.MONTHLY).startDate(LocalDate.now().minusMonths(2)).build();
        LocalDate ruleDate = LocalDate.now().plusMonths(2).withDayOfMonth(10);
        LocalDate date = ruleDate.minusMonths(1).withDayOfMonth(25);
        FinancialEvent event = FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(cat)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("5000"))
                .date(date).ruleDate(ruleDate)
                .status(EventStatus.PLANNED).priority(Priority.HIGH).recurringRule(rule).deleted(false).build();
        when(eventRepository.findById(id)).thenReturn(Optional.of(event));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.findFirstByRecurringRuleIdAndDeletedFalseAndDateGreaterThanEqualOrderByDateAsc(
                rule.getId(), date.withDayOfMonth(1))).thenReturn(Optional.of(event));

        service.update(id, ScopeEnum.FOLLOWING, new FinancialEventCreateDto(date, cat.getId(),
                EventType.EXPENSE, new BigDecimal("7000"), null, null, null, null, null));

        verify(ruleService).regenerate(rule, date.withDayOfMonth(1));
    }

    @Test
    @DisplayName("П4: «Этот и дальше» со сдвинутой строки с новой датой — строка идёт за новым числом серии")
    void update_FOLLOWING_fromShiftedRow_withNewDate_followsSeriesAgain() {
        UUID id = UUID.randomUUID();
        Category cat = category();
        RecurringRule rule = RecurringRule.builder().id(UUID.randomUUID()).category(cat).eventType(EventType.EXPENSE)
                .frequency(RecurringFrequency.MONTHLY).startDate(LocalDate.now().minusMonths(2)).build();
        LocalDate ruleDate = LocalDate.now().plusMonths(1).withDayOfMonth(10);
        FinancialEvent event = FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(cat)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("5000"))
                .date(ruleDate.withDayOfMonth(20)).ruleDate(ruleDate)
                .status(EventStatus.PLANNED).priority(Priority.HIGH).recurringRule(rule).deleted(false).build();
        when(eventRepository.findById(id)).thenReturn(Optional.of(event));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.findFirstByRecurringRuleIdAndDeletedFalseAndDateGreaterThanEqualOrderByDateAsc(
                rule.getId(), ruleDate.withDayOfMonth(1))).thenReturn(Optional.of(event));

        service.update(id, ScopeEnum.FOLLOWING, new FinancialEventCreateDto(ruleDate.withDayOfMonth(25), cat.getId(),
                EventType.EXPENSE, new BigDecimal("5000"), null, null, null, null, null));

        assertThat(event.getRuleDate()).isNull();
        verify(ruleService).regenerate(rule, ruleDate.withDayOfMonth(1));
    }

    @Test
    @DisplayName("update THIS on FACT throws 400")
    void update_THIS_on_FACT_throws_400() {
        UUID id = UUID.randomUUID();
        FinancialEvent fact = aFact(id);
        when(eventRepository.findById(id)).thenReturn(Optional.of(fact));

        var dto = new FinancialEventCreateDto(LocalDate.now(), null, EventType.EXPENSE,
                BigDecimal.ONE, null, null, null, null, null);

        assertThatThrownBy(() -> service.update(id, ScopeEnum.THIS, dto))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }

    @Test
    @DisplayName("update FOLLOWING on non-recurring event throws 400")
    void update_FOLLOWING_on_non_recurring_event_throws_400() {
        UUID id = UUID.randomUUID();
        Category cat = category();
        FinancialEvent event = FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(cat)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("5000"))
                .date(LocalDate.now()).status(EventStatus.PLANNED).priority(Priority.HIGH)
                .recurringRule(null).deleted(false).build();
        when(eventRepository.findById(id)).thenReturn(Optional.of(event));

        var dto = new FinancialEventCreateDto(LocalDate.now(), cat.getId(), EventType.EXPENSE,
                BigDecimal.ONE, null, null, null, null, null);

        assertThatThrownBy(() -> service.update(id, ScopeEnum.FOLLOWING, dto))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }

    @Test
    @DisplayName("update FOLLOWING calls applyDtoToRule then regenerate from the start of the event month (срез 3 п. 5)")
    void update_FOLLOWING_calls_applyDtoToRule_then_regenerate_from_event_date() {
        UUID id = UUID.randomUUID();
        Category cat = category();
        RecurringRule rule = RecurringRule.builder().id(UUID.randomUUID())
                .category(cat).eventType(EventType.EXPENSE)
                .startDate(LocalDate.now().minusMonths(2)).build();
        LocalDate eventDate = LocalDate.now().plusMonths(1);
        FinancialEvent event = FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(cat)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("5000"))
                .date(eventDate).status(EventStatus.PLANNED).priority(Priority.HIGH)
                .recurringRule(rule).deleted(false).build();

        when(eventRepository.findById(id)).thenReturn(Optional.of(event));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.findFirstByRecurringRuleIdAndDeletedFalseAndDateGreaterThanEqualOrderByDateAsc(
                rule.getId(), eventDate.withDayOfMonth(1))).thenReturn(Optional.of(event));
        when(targetFundRepository.findById(any())).thenReturn(Optional.empty());

        var dto = new FinancialEventCreateDto(eventDate, cat.getId(), EventType.EXPENSE,
                new BigDecimal("7000"), null, null, null, null, null);

        service.update(id, ScopeEnum.FOLLOWING, dto);

        verify(ruleService).applyDtoToRule(rule, dto, cat);
        verify(ruleService).regenerate(rule, eventDate.withDayOfMonth(1));
    }

    @Test
    @DisplayName("update FOLLOWING with changed startDate throws 400 (I8)")
    void update_FOLLOWING_with_changed_startDate_throws_400() {
        UUID id = UUID.randomUUID();
        Category cat = category();
        LocalDate ruleStart = LocalDate.now().plusMonths(1).withDayOfMonth(15);
        RecurringRule rule = RecurringRule.builder()
                .id(UUID.randomUUID())
                .category(cat).eventType(EventType.EXPENSE)
                .startDate(ruleStart)
                .build();
        FinancialEvent event = FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(cat)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("5000"))
                .date(ruleStart).status(EventStatus.PLANNED).priority(Priority.HIGH)
                .recurringRule(rule).deleted(false).build();

        when(eventRepository.findById(id)).thenReturn(Optional.of(event));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.findActiveByRuleAndDate(rule.getId(), ruleStart))
                .thenReturn(Optional.of(event));

        // Attempt to change startDate to ruleStart + 1 day
        RecurringConfigDto cfgWithChangedStart = new RecurringConfigDto(
                RecurringFrequency.MONTHLY, 15, null,
                ruleStart.plusDays(1),   // <-- different from rule.startDate
                null);
        var dto = new FinancialEventCreateDto(ruleStart, cat.getId(), EventType.EXPENSE,
                new BigDecimal("5000"), Priority.HIGH, null, null, null, cfgWithChangedStart);

        // applyDtoToRule on the real ruleService would throw; wire it up here
        doThrow(new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST,
                "start_date is immutable; delete the rule and create a new one (I8)"))
                .when(ruleService).applyDtoToRule(rule, dto, cat);

        assertThatThrownBy(() -> service.update(id, ScopeEnum.FOLLOWING, dto))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .satisfies(ex -> {
                    var rse = (org.springframework.web.server.ResponseStatusException) ex;
                    assertThat(rse.getStatusCode())
                            .isEqualTo(org.springframework.http.HttpStatus.BAD_REQUEST);
                    assertThat(rse.getReason()).contains("start_date is immutable");
                });
    }

    @Test
    @DisplayName("update ALL calls regenerate from rule startDate")
    void update_ALL_calls_regenerate_from_rule_startDate() {
        UUID id = UUID.randomUUID();
        Category cat = category();
        LocalDate ruleStart = LocalDate.now().minusMonths(3).withDayOfMonth(1);
        RecurringRule rule = RecurringRule.builder().id(UUID.randomUUID())
                .category(cat).eventType(EventType.EXPENSE)
                .startDate(ruleStart).build();
        LocalDate eventDate = LocalDate.now().plusMonths(1);
        FinancialEvent event = FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(cat)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("5000"))
                .date(eventDate).status(EventStatus.PLANNED).priority(Priority.HIGH)
                .recurringRule(rule).deleted(false).build();

        when(eventRepository.findById(id)).thenReturn(Optional.of(event));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.findFirstByRecurringRuleIdAndDeletedFalseAndDateGreaterThanEqualOrderByDateAsc(
                rule.getId(), eventDate.withDayOfMonth(1))).thenReturn(Optional.of(event));
        when(targetFundRepository.findById(any())).thenReturn(Optional.empty());

        var dto = new FinancialEventCreateDto(eventDate, cat.getId(), EventType.EXPENSE,
                new BigDecimal("7000"), null, null, null, null, null);

        service.update(id, ScopeEnum.ALL, dto);

        verify(ruleService).applyDtoToRule(rule, dto, cat);
        verify(ruleService).regenerate(rule, ruleStart);
    }

    @Test
    @DisplayName("update FOLLOWING/ALL: передаёт новую допустимую категорию того же типа в applyDtoToRule")
    void update_FOLLOWING_and_ALL_changeCategory() {
        Category oldCat = category();
        Category newCat = Category.builder()
                .id(UUID.randomUUID()).name("Связь и подписки")
                .type(CategoryType.EXPENSE).priority(Priority.HIGH).build();
        LocalDate ruleStart = LocalDate.now().minusMonths(2).withDayOfMonth(10);
        LocalDate eventDate = LocalDate.now().plusMonths(1).withDayOfMonth(10);
        RecurringRule rule = RecurringRule.builder().id(UUID.randomUUID())
                .category(oldCat).eventType(EventType.EXPENSE)
                .frequency(RecurringFrequency.MONTHLY).dayOfMonth(10)
                .startDate(ruleStart).build();
        UUID id = UUID.randomUUID();
        FinancialEvent event = FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(oldCat)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("499"))
                .date(eventDate).status(EventStatus.PLANNED).priority(Priority.HIGH)
                .recurringRule(rule).deleted(false).build();

        when(eventRepository.findById(id)).thenReturn(Optional.of(event));
        when(categoryRepository.findById(newCat.getId())).thenReturn(Optional.of(newCat));
        when(eventRepository.findFirstByRecurringRuleIdAndDeletedFalseAndDateGreaterThanEqualOrderByDateAsc(
                rule.getId(), eventDate.withDayOfMonth(1))).thenReturn(Optional.of(event));
        when(targetFundRepository.findById(any())).thenReturn(Optional.empty());

        var dto = new FinancialEventCreateDto(eventDate, newCat.getId(), EventType.EXPENSE,
                new BigDecimal("499"), Priority.HIGH, "Подписка", null, null, null);

        service.update(id, ScopeEnum.FOLLOWING, dto);
        verify(ruleService).applyDtoToRule(rule, dto, newCat);

        service.update(id, ScopeEnum.ALL, dto);
        verify(ruleService, times(2)).applyDtoToRule(rule, dto, newCat);
    }

    @Test
    @DisplayName("update FOLLOWING/ALL/THIS: отвергает несовместимую категорию другого направления, категорию переводов и чужую удалённую")
    void update_rejectsIncompatibleAndDeletedCategories() {
        Category oldCat = category();
        Category incomeCat = Category.builder()
                .id(UUID.randomUUID()).name("Зарплата")
                .type(CategoryType.INCOME).priority(Priority.HIGH).build();
        Category transferCat = Category.builder()
                .id(UUID.randomUUID()).name("Накопление")
                .type(CategoryType.EXPENSE).system(true).systemKind(SystemCategory.FUND_TRANSFER).build();
        Category otherDeleted = Category.builder()
                .id(UUID.randomUUID()).name("Архивная чужая")
                .type(CategoryType.EXPENSE).deleted(true).build();
        LocalDate eventDate = LocalDate.now().plusDays(5);
        RecurringRule rule = RecurringRule.builder().id(UUID.randomUUID())
                .category(oldCat).eventType(EventType.EXPENSE)
                .frequency(RecurringFrequency.MONTHLY).dayOfMonth(eventDate.getDayOfMonth())
                .startDate(eventDate).build();
        UUID id = UUID.randomUUID();
        FinancialEvent event = FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(oldCat)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("499"))
                .date(eventDate).status(EventStatus.PLANNED).priority(Priority.HIGH)
                .recurringRule(rule).deleted(false).build();

        when(eventRepository.findById(id)).thenReturn(Optional.of(event));
        when(categoryRepository.findById(incomeCat.getId())).thenReturn(Optional.of(incomeCat));
        when(categoryRepository.findById(transferCat.getId())).thenReturn(Optional.of(transferCat));
        when(categoryRepository.findById(otherDeleted.getId())).thenReturn(Optional.of(otherDeleted));

        // 1. INCOME-категория для EXPENSE-серии → 400 (даже если в DTO подменить type на INCOME)
        var incomeDto = new FinancialEventCreateDto(eventDate, incomeCat.getId(), EventType.INCOME,
                new BigDecimal("499"), Priority.HIGH, null, null, null, null);
        assertThatThrownBy(() -> service.update(id, ScopeEnum.FOLLOWING, incomeDto))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        assertThatThrownBy(() -> service.update(id, ScopeEnum.ALL, incomeDto))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));

        // 2. EXPENSE-план THIS с INCOME-категорией при type=EXPENSE → 400
        var mismatchThisDto = new FinancialEventCreateDto(eventDate, incomeCat.getId(), EventType.EXPENSE,
                new BigDecimal("499"), Priority.HIGH, null, null, null, null);
        assertThatThrownBy(() -> service.update(id, ScopeEnum.THIS, mismatchThisDto))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));

        // 3. Системная категория переводов «Накопление» для EXPENSE-серии и THIS → 400
        var transferCatDto = new FinancialEventCreateDto(eventDate, transferCat.getId(), EventType.EXPENSE,
                new BigDecimal("499"), Priority.HIGH, null, null, null, null);
        assertThatThrownBy(() -> service.update(id, ScopeEnum.FOLLOWING, transferCatDto))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        assertThatThrownBy(() -> service.update(id, ScopeEnum.THIS, transferCatDto))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));

        // 4. Чужая удалённая категория → 404
        var deletedDto = new FinancialEventCreateDto(eventDate, otherDeleted.getId(), EventType.EXPENSE,
                new BigDecimal("499"), Priority.HIGH, null, null, null, null);
        assertThatThrownBy(() -> service.update(id, ScopeEnum.FOLLOWING, deletedDto))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.update(id, ScopeEnum.ALL, deletedDto))
                .isInstanceOf(ResourceNotFoundException.class);

        // 5. null categoryId для EXPENSE → 400
        var nullCatDto = new FinancialEventCreateDto(eventDate, null, EventType.EXPENSE,
                new BigDecimal("499"), Priority.HIGH, null, null, null, null);
        assertThatThrownBy(() -> service.update(id, ScopeEnum.FOLLOWING, nullCatDto))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));

        verifyNoInteractions(ruleService);
    }

    // --- Task 3.4c tests ---

    @Test
    @DisplayName("delete THIS: soft-deletes only the event")
    void delete_THIS_softDeletes_only_event() {
        UUID id = UUID.randomUUID();
        Category cat = category();
        FinancialEvent event = FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(cat)
                .type(EventType.EXPENSE).date(LocalDate.now())
                .status(EventStatus.PLANNED).priority(Priority.HIGH)
                .deleted(false).build();
        when(eventRepository.findById(id)).thenReturn(Optional.of(event));
        when(eventRepository.save(any())).thenReturn(event);

        service.delete(id, ScopeEnum.THIS);

        assertThat(event.isDeleted()).isTrue();
        assertThat(event.getRuleDate()).as("не серия — пропуска нет").isNull();
        verify(eventRepository).save(event);
        verifyNoInteractions(ruleService);
    }

    @Test
    @DisplayName("П4: «Пропустить» строку серии — снятая строка помнит дату правила; сдвинутую раньше — первую")
    void delete_THIS_seriesRow_remembersRuleDate() {
        RecurringRule rule = RecurringRule.builder().id(UUID.randomUUID()).build();
        LocalDate date = LocalDate.now().plusMonths(1);
        FinancialEvent skipped = FinancialEvent.builder().id(UUID.randomUUID()).eventKind(EventKind.PLAN)
                .category(category()).type(EventType.EXPENSE).date(date).status(EventStatus.PLANNED)
                .priority(Priority.HIGH).recurringRule(rule).deleted(false).build();
        FinancialEvent shifted = FinancialEvent.builder().id(UUID.randomUUID()).eventKind(EventKind.PLAN)
                .category(category()).type(EventType.EXPENSE).date(date.plusMonths(1).plusDays(2))
                .ruleDate(date.plusMonths(1)).status(EventStatus.PLANNED)
                .priority(Priority.HIGH).recurringRule(rule).deleted(false).build();
        when(eventRepository.findById(skipped.getId())).thenReturn(Optional.of(skipped));
        when(eventRepository.findById(shifted.getId())).thenReturn(Optional.of(shifted));

        service.delete(skipped.getId(), ScopeEnum.THIS);
        service.delete(shifted.getId(), ScopeEnum.THIS);

        assertThat(skipped.isDeleted()).isTrue();
        assertThat(skipped.getRuleDate()).isEqualTo(date);
        assertThat(shifted.getRuleDate()).isEqualTo(date.plusMonths(1));
    }

    @Test
    @DisplayName("delete FOLLOWING on non-recurring event throws 400")
    void delete_FOLLOWING_on_non_recurring_throws_400() {
        UUID id = UUID.randomUUID();
        FinancialEvent event = FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(category())
                .type(EventType.EXPENSE).date(LocalDate.now())
                .recurringRule(null).deleted(false).build();
        when(eventRepository.findById(id)).thenReturn(Optional.of(event));

        assertThatThrownBy(() -> service.delete(id, ScopeEnum.FOLLOWING))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }

    @Test
    @DisplayName("delete FOLLOWING delegates to ruleService.deleteScope")
    void delete_FOLLOWING_delegates_to_ruleService_deleteScope() {
        UUID id = UUID.randomUUID();
        RecurringRule rule = RecurringRule.builder().id(UUID.randomUUID()).build();
        FinancialEvent event = FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(category())
                .type(EventType.EXPENSE).date(LocalDate.now())
                .recurringRule(rule).deleted(false).build();
        when(eventRepository.findById(id)).thenReturn(Optional.of(event));

        service.delete(id, ScopeEnum.FOLLOWING);

        verify(ruleService).deleteScope(event, ScopeEnum.FOLLOWING);
    }

    @Test
    @DisplayName("delete ALL delegates to ruleService.deleteScope")
    void delete_ALL_delegates_to_ruleService_deleteScope() {
        UUID id = UUID.randomUUID();
        RecurringRule rule = RecurringRule.builder().id(UUID.randomUUID()).build();
        FinancialEvent event = FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(category())
                .type(EventType.EXPENSE).date(LocalDate.now())
                .recurringRule(rule).deleted(false).build();
        when(eventRepository.findById(id)).thenReturn(Optional.of(event));

        service.delete(id, ScopeEnum.ALL);

        verify(ruleService).deleteScope(event, ScopeEnum.ALL);
    }

    @Test
    @DisplayName("update FOLLOWING: endDate before trigger event date throws 400")
    void update_FOLLOWING_with_endDate_before_triggerDate_throws_400() {
        UUID id = UUID.randomUUID();
        Category cat = category();
        LocalDate ruleStart = LocalDate.now().minusMonths(3).withDayOfMonth(1);
        RecurringRule rule = RecurringRule.builder()
                .id(UUID.randomUUID())
                .startDate(ruleStart)
                .build();
        LocalDate eventDate = LocalDate.now().plusMonths(1);
        FinancialEvent event = FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(cat)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("5000"))
                .date(eventDate).status(EventStatus.PLANNED).priority(Priority.HIGH)
                .recurringRule(rule).deleted(false).build();

        when(eventRepository.findById(id)).thenReturn(Optional.of(event));

        // endDate is one day before the trigger event date — must be rejected with 400
        LocalDate endDateBeforeTrigger = eventDate.minusDays(1);
        RecurringConfigDto cfg = new RecurringConfigDto(
                RecurringFrequency.MONTHLY, 1, null, null, endDateBeforeTrigger);
        var dto = new FinancialEventCreateDto(eventDate, cat.getId(), EventType.EXPENSE,
                new BigDecimal("5000"), Priority.HIGH, null, null, null, cfg);

        assertThatThrownBy(() -> service.update(id, ScopeEnum.FOLLOWING, dto))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .satisfies(ex -> {
                    var rse = (org.springframework.web.server.ResponseStatusException) ex;
                    assertThat(rse.getStatusCode())
                            .isEqualTo(org.springframework.http.HttpStatus.BAD_REQUEST);
                    assertThat(rse.getReason())
                            .contains("endDate must be on or after the trigger event date");
                });
        verifyNoInteractions(ruleService);
    }

    @Test
    @DisplayName("setWishlistStatus: на не-LOW событии бросает 400")
    void setWishlistStatus_onNonLowEvent_throws400() {
        UUID id = UUID.randomUUID();
        FinancialEvent e = FinancialEvent.builder().id(id).priority(Priority.HIGH).build();
        when(eventRepository.findById(id)).thenReturn(Optional.of(e));
        assertThatThrownBy(() -> service.setWishlistStatus(id, WishlistStatus.FIXED))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }

    @Test
    @DisplayName("setWishlistStatus: на LOW событии обновляет статус")
    void setWishlistStatus_onLowEvent_updates() {
        UUID id = UUID.randomUUID();
        FinancialEvent e = FinancialEvent.builder().id(id).priority(Priority.LOW)
                .wishlistStatus(WishlistStatus.OPEN).build();
        when(eventRepository.findById(id)).thenReturn(Optional.of(e));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        service.setWishlistStatus(id, WishlistStatus.DISMISSED);
        assertThat(e.getWishlistStatus()).isEqualTo(WishlistStatus.DISMISSED);
    }

    @Test
    @DisplayName("setWishlistStatus: то же значение — no-op без исключения")
    void setWishlistStatus_sameValue_isNoOpNoThrow() {
        UUID id = UUID.randomUUID();
        FinancialEvent e = FinancialEvent.builder().id(id).priority(Priority.LOW)
                .wishlistStatus(WishlistStatus.FIXED).build();
        when(eventRepository.findById(id)).thenReturn(Optional.of(e));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        service.setWishlistStatus(id, WishlistStatus.FIXED);   // same value
        assertThat(e.getWishlistStatus()).isEqualTo(WishlistStatus.FIXED);  // unchanged, no exception
    }

    // ====== Ревью #45: статус плана — производная погашения, а не отметка «тронут» ======
    //
    // Статус пересчитывался только в момент создания факта. Но погашение меняют ещё три
    // правки: факт можно уменьшить, факт можно удалить (оставив другие), плановую сумму
    // можно поднять. После любой из них план оставался EXECUTED с положительным остатком —
    // а и движок кармашка, и норма прогноза держат только PLANNED. Деньги, которые человек
    // ещё должен, исчезали с экрана ровно тем же способом, что чинит ANO-155.

    @Test
    @DisplayName("Р3 (ANO-25): факт в строку плана не принимается — только отдельной записью")
    void updateFact_onPlanRow_isRejected() {
        UUID planId = UUID.randomUUID();
        FinancialEvent plan = aPlan(planId, category(), EventStatus.PLANNED);
        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));

        assertThatThrownBy(() -> service.updateFact(planId,
                new FinancialEventUpdateFactDto(new BigDecimal("4000"), null, null, null, null, null)))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("/facts");
        assertThat(plan.getFactAmount()).isNull();
        assertThat(plan.getStatus()).isEqualTo(EventStatus.PLANNED);
        verify(eventRepository, never()).save(any());
    }

    @Test
    @DisplayName("ревью #45: уменьшенный факт снова открывает план")
    void factEditedDown_reopensPlan() {
        UUID planId = UUID.randomUUID();
        UUID factId = UUID.randomUUID();
        Category cat = category();
        FinancialEvent plan = aPlan(planId, cat, EventStatus.EXECUTED);          // план 5 000
        FinancialEvent fact = aLinkedFact(factId, planId, cat, new BigDecimal("5000"));
        when(eventRepository.findById(factId)).thenReturn(Optional.of(fact));
        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(eventRepository.findFactAggregatesByPlanIds(List.of(planId)))
                .thenReturn(List.of(agg(planId, "300")));

        service.updateFact(factId, new FinancialEventUpdateFactDto(new BigDecimal("300"), null, null, null, null, null));

        assertThat(plan.getStatus())
                .as("погашено 300 из 5 000 — 4 700 человек ещё должен")
                .isEqualTo(EventStatus.PLANNED);
    }

    @Test
    @DisplayName("ревью #45: снятая отметка факта снова открывает план")
    void factCleared_reopensPlan() {
        UUID planId = UUID.randomUUID();
        UUID factId = UUID.randomUUID();
        Category cat = category();
        FinancialEvent plan = aPlan(planId, cat, EventStatus.EXECUTED);
        FinancialEvent fact = aLinkedFact(factId, planId, cat, new BigDecimal("5000"));
        when(eventRepository.findById(factId)).thenReturn(Optional.of(fact));
        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(eventRepository.findFactAggregatesByPlanIds(List.of(planId)))
                .thenReturn(Collections.emptyList());

        service.updateFact(factId, new FinancialEventUpdateFactDto(null, null, null, null, null, null));

        assertThat(plan.getStatus()).isEqualTo(EventStatus.PLANNED);
    }

    @Test
    @DisplayName("ревью #45: удаление одного из двух фактов снова открывает план")
    void oneOfSeveralFactsDeleted_reopensPlan() {
        // Старое правило возвращало план в PLANNED, только если фактов не осталось ВОВСЕ:
        // у плана 5 000, погашенного парой 2 000 + 3 000, удаление трёшки оставляло
        // EXECUTED — и 3 000 долга пропадали из кармашка.
        UUID planId = UUID.randomUUID();
        UUID factId = UUID.randomUUID();
        Category cat = category();
        FinancialEvent plan = aPlan(planId, cat, EventStatus.EXECUTED);
        FinancialEvent fact = aLinkedFact(factId, planId, cat, new BigDecimal("3000"));
        when(eventRepository.findById(factId)).thenReturn(Optional.of(fact));
        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(eventRepository.findFactAggregatesByPlanIds(List.of(planId)))
                .thenReturn(List.of(agg(planId, "2000")));   // осталась двушка

        service.delete(factId, ScopeEnum.THIS);

        assertThat(plan.getStatus()).isEqualTo(EventStatus.PLANNED);
    }

    @Test
    @DisplayName("ревью #45: поднятая плановая сумма снова открывает план")
    void plannedAmountRaisedAboveSettled_reopensPlan() {
        UUID planId = UUID.randomUUID();
        Category cat = category();
        FinancialEvent plan = aPlan(planId, cat, EventStatus.EXECUTED);          // 5 000, погашен
        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(eventRepository.findFactAggregatesByPlanIds(List.of(planId)))
                .thenReturn(List.of(agg(planId, "5000")));

        service.update(planId, ScopeEnum.THIS, new FinancialEventCreateDto(
                LocalDate.now(), cat.getId(), EventType.EXPENSE, new BigDecimal("9000"),
                Priority.HIGH, null, null, null, null));

        assertThat(plan.getStatus())
                .as("счёт оказался больше — 4 000 остались непогашенными")
                .isEqualTo(EventStatus.PLANNED);
    }

    @Test
    @DisplayName("ревью #45: сниженная до уплаченного плановая сумма закрывает план")
    void plannedAmountLoweredToSettled_closesPlan() {
        // Производная работает в обе стороны, иначе правило превратилось бы в храповик.
        UUID planId = UUID.randomUUID();
        Category cat = category();
        FinancialEvent plan = aPlan(planId, cat, EventStatus.PLANNED);
        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(eventRepository.findFactAggregatesByPlanIds(List.of(planId)))
                .thenReturn(List.of(agg(planId, "300")));

        service.update(planId, ScopeEnum.THIS, new FinancialEventCreateDto(
                LocalDate.now(), cat.getId(), EventType.EXPENSE, new BigDecimal("300"),
                Priority.HIGH, null, null, null, null));

        assertThat(plan.getStatus()).isEqualTo(EventStatus.EXECUTED);
    }

    @Test
    @DisplayName("ревью #45: план с собственным фактом (легаси PATCH) статус не меняет")
    void planWithOwnFact_keepsExecutedOnUpdate() {
        // Легаси-путь: факт лежит в строке самого плана, детей у него нет. Пересчёт по
        // детям увидел бы ноль погашенного и «открыл» бы исполненный план — расход
        // посчитался бы дважды. Ровно поэтому движок и здесь смотрит на factAmount плана.
        UUID planId = UUID.randomUUID();
        Category cat = category();
        FinancialEvent plan = aPlan(planId, cat, EventStatus.EXECUTED);
        plan.setFactAmount(new BigDecimal("5000"));
        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.update(planId, ScopeEnum.THIS, new FinancialEventCreateDto(
                LocalDate.now(), cat.getId(), EventType.EXPENSE, new BigDecimal("9000"),
                Priority.HIGH, null, null, null, null));

        assertThat(plan.getStatus()).isEqualTo(EventStatus.EXECUTED);
        verify(eventRepository, never()).findFactAggregatesByPlanIds(any());
    }

    @Test
    @DisplayName("ревью #45: у плана без плановой суммы статус не трогаем")
    void planWithoutPlannedAmount_keepsStatus() {
        // Обязательства нет — измерять нечего, и «погашен полностью» утверждать не о чем.
        // Такие заглушки чистила V13; правило записано, чтобы пересчёт не выдавал
        // «исполнено» строке, в которой исполнять нечего.
        UUID planId = UUID.randomUUID();
        Category cat = category();
        FinancialEvent plan = aPlan(planId, cat, EventStatus.PLANNED);
        plan.setPlannedAmount(null);
        when(eventRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.createLinkedFact(planId, UUID.randomUUID(),
                new FactCreateDto(LocalDate.now(), new BigDecimal("300"), null, null, null));

        assertThat(plan.getStatus()).isEqualTo(EventStatus.PLANNED);
        verify(eventRepository, never()).findFactAggregatesByPlanIds(any());
    }

    // --- helpers ---

    private FinancialEvent aLinkedFact(UUID id, UUID planId, Category cat, BigDecimal amount) {
        return FinancialEvent.builder()
                .id(id).eventKind(EventKind.FACT).parentEventId(planId).category(cat)
                .type(EventType.EXPENSE).factAmount(amount).date(LocalDate.now())
                .status(EventStatus.EXECUTED).priority(Priority.HIGH).deleted(false).build();
    }

    @Test
    @DisplayName("findByPeriod: в периоде — только строки плана ядра; обсуждаемая, отложенная и сконвертированные — нет (ANO-106, Р4)")
    void findByPeriod_skipsWishlistOutsidePlan() {
        // Замер 28.09: после конверсии в журнале две одинаковые строки, а факт в исходную
        // считал покупку дважды. Её деньги несёт созданное — план или копилка. Р4 (ANO-206):
        // обсуждаемая и отложенная тоже не строки месяца — их место «Хотелки».
        Category cat = category();
        FinancialEvent plain = aPlan(UUID.randomUUID(), cat, EventStatus.PLANNED);
        FinancialEvent open = aPlan(UUID.randomUUID(), cat, EventStatus.PLANNED);
        open.setPriority(Priority.LOW);
        open.setWishlistStatus(WishlistStatus.OPEN);
        FinancialEvent dismissed = aPlan(UUID.randomUUID(), cat, EventStatus.PLANNED);
        dismissed.setPriority(Priority.LOW);
        dismissed.setWishlistStatus(WishlistStatus.DISMISSED);
        FinancialEvent fixed = aPlan(UUID.randomUUID(), cat, EventStatus.PLANNED);
        fixed.setPriority(Priority.LOW);
        fixed.setWishlistStatus(WishlistStatus.FIXED);
        FinancialEvent toPlan = aPlan(UUID.randomUUID(), cat, EventStatus.PLANNED);
        toPlan.setPriority(Priority.LOW);
        toPlan.setWishlistStatus(WishlistStatus.FIXED);
        toPlan.setConvertedToEventId(UUID.randomUUID());
        FinancialEvent toFund = aPlan(UUID.randomUUID(), cat, EventStatus.PLANNED);
        toFund.setPriority(Priority.LOW);
        toFund.setWishlistStatus(WishlistStatus.FIXED);
        toFund.setConvertedToFundId(UUID.randomUUID());
        FinancialEvent fact = aFact(UUID.randomUUID());
        fact.setDate(LocalDate.now());
        when(eventRepository.findAllByDeletedFalseAndDateBetweenOrderByDateAscCreatedAtAscIdAsc(any(), any()))
                .thenReturn(List.of(plain, open, dismissed, fixed, toPlan, toFund, fact));
        when(eventRepository.findFactAggregatesByPlanIds(anyList())).thenReturn(List.of());

        List<UUID> ids = service.findByPeriod(LocalDate.now(), LocalDate.now()).stream()
                .map(FinancialEventDto::id).toList();

        assertThat(ids)
                .as("обычный план, зафиксированная хотелка и факт остаются; остальные хотелки — нет")
                .containsExactly(plain.getId(), fixed.getId(), fact.getId());
    }

    @Test
    @DisplayName("findByPeriod: факт, записанный прямо в строку сконвертированной хотелки, остаётся (ревью #109)")
    void findByPeriod_keepsFactStoredOnConvertedWishlistRow() {
        // Старый путь PATCH /events/{id}/fact пишет факт в саму строку плана. Спрятать строку —
        // спрятать настоящие деньги.
        FinancialEvent paid = aPlan(UUID.randomUUID(), category(), EventStatus.EXECUTED);
        paid.setPriority(Priority.LOW);
        paid.setWishlistStatus(WishlistStatus.FIXED);
        paid.setConvertedToEventId(UUID.randomUUID());
        paid.setFactAmount(new BigDecimal("1063"));
        when(eventRepository.findAllByDeletedFalseAndDateBetweenOrderByDateAscCreatedAtAscIdAsc(any(), any()))
                .thenReturn(List.of(paid));
        when(eventRepository.findFactAggregatesByPlanIds(anyList())).thenReturn(List.of());

        assertThat(service.findByPeriod(LocalDate.now(), LocalDate.now()))
                .extracting(FinancialEventDto::id)
                .containsExactly(paid.getId());
    }

    // ====== ANO-183: характер строки с экрана «Хотелки» не меняется ======
    //
    // Инвариант I1 спеки 29.05 держала только база (chk_wishlist_status_only_low): запись доходила
    // до неё и получала 409 «Operation conflicts with a data constraint». Мок записи на ограничение
    // не смотрит — поэтому на старом коде эти тесты видят успешную смену характера.

    @ParameterizedTest
    @EnumSource(WishlistStatus.class)
    @DisplayName("ANO-183: точка у строки хотелки — 400 до записи, при любом статусе")
    void cyclePriority_wishlistRow_throws400_andSavesNothing(WishlistStatus status) {
        UUID id = UUID.randomUUID();
        FinancialEvent row = aWishlistRow(id, status);
        when(eventRepository.findById(id)).thenReturn(Optional.of(row));
        when(categoryService.nextPriority(Priority.LOW)).thenReturn(Priority.HIGH);
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        assertThatThrownBy(() -> service.cyclePriority(id))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        assertThat(row.getPriority()).isEqualTo(Priority.LOW);
        verify(eventRepository, never()).save(any());
    }

    @Test
    @DisplayName("ANO-183: точка у обычной строки «Хотелка» меняет характер, как прежде")
    void cyclePriority_regularLowRow_becomesHigh() {
        // Граница правила: характер «Хотелка» без статуса хотелки — обычная строка журнала.
        UUID id = UUID.randomUUID();
        FinancialEvent row = aPlan(id, category(), EventStatus.PLANNED);
        row.setPriority(Priority.LOW);
        when(eventRepository.findById(id)).thenReturn(Optional.of(row));
        when(categoryService.nextPriority(Priority.LOW)).thenReturn(Priority.HIGH);
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        assertThat(service.cyclePriority(id).priority()).isEqualTo(Priority.HIGH);
        verify(eventRepository).save(row);
    }

    @Test
    @DisplayName("ANO-183: форма со сменой характера у строки хотелки — 400, строка не тронута")
    void update_wishlistRow_otherCharacter_throws400_andLeavesRowIntact() {
        UUID id = UUID.randomUUID();
        FinancialEvent row = aWishlistRow(id, WishlistStatus.OPEN);
        Category cat = row.getCategory();
        when(eventRepository.findById(id)).thenReturn(Optional.of(row));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        assertThatThrownBy(() -> service.update(id, ScopeEnum.THIS, new FinancialEventCreateDto(
                row.getDate(), cat.getId(), EventType.EXPENSE, new BigDecimal("50000"),
                Priority.HIGH, "Велокресло", null, null, null)))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        // Отказ — до первого сеттера: строка не переписана наполовину.
        assertThat(row.getPriority()).isEqualTo(Priority.LOW);
        assertThat(row.getPlannedAmount()).isEqualByComparingTo("49504");
        assertThat(row.getDescription()).isEqualTo("Детское велокресло");
        verify(eventRepository, never()).save(any());
    }

    @Test
    @DisplayName("ANO-183: форма без характера у строки хотелки — характер категории, 400")
    void update_wishlistRow_noCharacter_takesCategoryDefault_throws400() {
        // Без характера сервер подставляет характер категории; у «Хотелок» по умолчанию — «Ожидание».
        UUID id = UUID.randomUUID();
        FinancialEvent row = aWishlistRow(id, WishlistStatus.OPEN);
        Category cat = row.getCategory();
        when(eventRepository.findById(id)).thenReturn(Optional.of(row));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        assertThatThrownBy(() -> service.update(id, ScopeEnum.THIS, new FinancialEventCreateDto(
                row.getDate(), cat.getId(), EventType.EXPENSE, new BigDecimal("49504"),
                null, "Детское велокресло", null, null, null)))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        assertThat(row.getPriority()).isEqualTo(Priority.LOW);
        verify(eventRepository, never()).save(any());
    }

    @Test
    @DisplayName("ANO-183: форма с «Хотелкой» у строки хотелки записывает, как прежде")
    void update_wishlistRow_keepsCharacter_saves() {
        UUID id = UUID.randomUUID();
        FinancialEvent row = aWishlistRow(id, WishlistStatus.OPEN);
        Category cat = row.getCategory();
        when(eventRepository.findById(id)).thenReturn(Optional.of(row));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.update(id, ScopeEnum.THIS, new FinancialEventCreateDto(
                row.getDate(), cat.getId(), EventType.EXPENSE, new BigDecimal("50000"),
                Priority.LOW, "Детское велокресло", null, null, null));

        assertThat(row.getPlannedAmount()).isEqualByComparingTo("50000");
        assertThat(row.getPriority()).isEqualTo(Priority.LOW);
        verify(eventRepository).save(row);
    }

    // ====== ANO-162: правка плана перевода не снимает копилку ======
    //
    // Форма журнала шлёт правку без targetFundId — копилку она не знает. applyDto писал null, и
    // факт к плану падал 400 «Transfer plan … has no fund to transfer into» — навсегда.

    /** План «В копилку», как его заводит быстрый ввод: перевод, «Ожидание», копилка задана. */
    private FinancialEvent aTransferPlan(UUID id, Category cat, UUID fundId) {
        FinancialEvent plan = aPlan(id, cat, EventStatus.PLANNED);
        plan.setType(EventType.FUND_TRANSFER);
        plan.setPriority(Priority.MEDIUM);
        plan.setTargetFundId(fundId);
        return plan;
    }

    @Test
    @DisplayName("ANO-162: правка плана перевода без копилки — копилка прежняя")
    void update_transferPlanWithoutFund_keepsFund() {
        UUID id = UUID.randomUUID();
        UUID fundId = UUID.randomUUID();
        Category cat = category();
        FinancialEvent plan = aTransferPlan(id, cat, fundId);
        when(eventRepository.findById(id)).thenReturn(Optional.of(plan));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        // Тело формы журнала: без targetFundId.
        service.update(id, ScopeEnum.THIS, new FinancialEventCreateDto(
                plan.getDate(), cat.getId(), EventType.FUND_TRANSFER, new BigDecimal("1184"),
                Priority.MEDIUM, null, null, null, null));

        assertThat(plan.getTargetFundId()).isEqualTo(fundId);
        assertThat(plan.getPlannedAmount()).isEqualByComparingTo("1184");
    }

    @Test
    @DisplayName("ANO-162: правка плана перевода с другой копилкой — пишется она")
    void update_transferPlanWithOtherFund_setsIt() {
        UUID id = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        Category cat = category();
        FinancialEvent plan = aTransferPlan(id, cat, UUID.randomUUID());
        when(eventRepository.findById(id)).thenReturn(Optional.of(plan));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.update(id, ScopeEnum.THIS, new FinancialEventCreateDto(
                plan.getDate(), cat.getId(), EventType.FUND_TRANSFER, new BigDecimal("1184"),
                Priority.MEDIUM, null, null, other, null));

        assertThat(plan.getTargetFundId()).isEqualTo(other);
    }

    @Test
    @DisplayName("ANO-162: строка перестала быть переводом — копилки у неё нет")
    void update_transferPlanBecomesExpense_dropsFund() {
        // Граница правила: копилка держится, пока строка — перевод.
        UUID id = UUID.randomUUID();
        Category cat = category();
        FinancialEvent plan = aTransferPlan(id, cat, UUID.randomUUID());
        when(eventRepository.findById(id)).thenReturn(Optional.of(plan));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.update(id, ScopeEnum.THIS, new FinancialEventCreateDto(
                plan.getDate(), cat.getId(), EventType.EXPENSE, new BigDecimal("1184"),
                Priority.MEDIUM, null, null, null, null));

        assertThat(plan.getTargetFundId()).isNull();
    }

    @Test
    @DisplayName("Ревью Codex на #185: платёж графика кредита, ставший доходом, ссылку на кредит теряет")
    void update_creditPaymentBecomesIncome_dropsFund() {
        // Ссылку держит только расход, оставшийся расходом: запросы графика тип строки не смотрят,
        // и доход со ссылкой снимался бы вместе с кредитом.
        UUID id = UUID.randomUUID();
        Category cat = category();
        FinancialEvent payment = aPlan(id, cat, EventStatus.PLANNED);
        payment.setTargetFundId(UUID.randomUUID());
        when(eventRepository.findById(id)).thenReturn(Optional.of(payment));
        when(categoryRepository.findById(cat.getId())).thenReturn(Optional.of(cat));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.update(id, ScopeEnum.THIS, new FinancialEventCreateDto(
                payment.getDate(), cat.getId(), EventType.INCOME, new BigDecimal("5000"),
                Priority.HIGH, null, null, null, null));

        assertThat(payment.getTargetFundId()).isNull();
    }

    @Test
    @DisplayName("THIS: старая строка с легаси-категорией остаётся редактируемой, если категорию не меняют")
    void update_THIS_retainsLegacyCategoryWhenUnchanged() {
        UUID id = UUID.randomUUID();
        Category legacyCat = Category.builder()
                .id(UUID.randomUUID()).name("Накопление")
                .type(CategoryType.EXPENSE).systemKind(SystemCategory.FUND_TRANSFER)
                .priority(Priority.MEDIUM).build();
        FinancialEvent row = aPlan(id, legacyCat, EventStatus.PLANNED);
        when(eventRepository.findById(id)).thenReturn(Optional.of(row));
        when(categoryRepository.findById(legacyCat.getId())).thenReturn(Optional.of(legacyCat));
        when(eventRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.update(id, ScopeEnum.THIS, new FinancialEventCreateDto(
                row.getDate(), legacyCat.getId(), EventType.EXPENSE, new BigDecimal("1500"),
                Priority.HIGH, "Старая строка", null, null, null));

        assertThat(row.getCategory()).isSameAs(legacyCat);
        assertThat(row.getPlannedAmount()).isEqualByComparingTo("1500");
    }

    /** Строка с экрана «Хотелки», как на стенде: категория «Хотелки» с характером по умолчанию «Ожидание». */
    private FinancialEvent aWishlistRow(UUID id, WishlistStatus status) {
        Category wishlist = Category.builder()
                .id(UUID.randomUUID()).name("Хотелки").system(true)
                .type(CategoryType.EXPENSE).priority(Priority.MEDIUM).build();
        return FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(wishlist)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("49504"))
                .description("Детское велокресло")
                .status(EventStatus.PLANNED).priority(Priority.LOW).wishlistStatus(status)
                .date(LocalDate.now()).build();
    }

    private Category category() {
        return Category.builder()
                .id(UUID.randomUUID()).name("Коммуналка")
                .type(CategoryType.EXPENSE).priority(Priority.HIGH).build();
    }

    private FinancialEvent aPlan(UUID id, Category cat, EventStatus status) {
        return FinancialEvent.builder()
                .id(id).eventKind(EventKind.PLAN).category(cat)
                .type(EventType.EXPENSE).plannedAmount(new BigDecimal("5000"))
                .status(status).priority(Priority.HIGH).date(LocalDate.now()).build();
    }

    private FinancialEvent aFact(UUID id) {
        return FinancialEvent.builder()
                .id(id).eventKind(EventKind.FACT).category(category())
                .type(EventType.EXPENSE).factAmount(BigDecimal.TEN)
                .status(EventStatus.EXECUTED).build();
    }
}
