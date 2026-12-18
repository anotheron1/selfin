package ru.selfin.backend.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.selfin.backend.dto.FinancialEventCreateDto;
import ru.selfin.backend.dto.RecurringConfigDto;
import ru.selfin.backend.model.Category;
import ru.selfin.backend.model.FinancialEvent;
import ru.selfin.backend.model.RecurringRule;
import ru.selfin.backend.model.enums.EventType;
import ru.selfin.backend.model.enums.Priority;
import ru.selfin.backend.model.enums.RecurringFrequency;
import ru.selfin.backend.repository.FinancialEventRepository;
import ru.selfin.backend.repository.RecurringRuleRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RecurringRuleServiceTest {

    private RecurringRuleRepository ruleRepo;
    private FinancialEventRepository eventRepo;
    private RecurringEventGenerator generator;
    private RecurringRuleService service;

    private Category category;

    @BeforeEach
    void setUp() {
        ruleRepo = mock(RecurringRuleRepository.class);
        eventRepo = mock(FinancialEventRepository.class);
        generator = new RecurringEventGenerator();    // real — пусть выдаёт настоящие даты
        service = new RecurringRuleService(ruleRepo, eventRepo, generator, Clock.systemDefaultZone());
        category = Category.builder().id(UUID.randomUUID()).build();

        // ruleRepo.save returns its argument with id
        when(ruleRepo.save(any(RecurringRule.class))).thenAnswer(inv -> {
            RecurringRule r = inv.getArgument(0);
            if (r.getId() == null) r.setId(UUID.randomUUID());
            return r;
        });
        when(eventRepo.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void createFromDto_with_endDate_generates_bounded_set() {
        // Use relative dates so the test does not rot when calendar moves past pinned dates.
        // I3: startDate must be today-or-later; we anchor on next month's 15th.
        LocalDate start = LocalDate.now().plusMonths(1).withDayOfMonth(15);
        LocalDate end = start.plusMonths(2);
        RecurringConfigDto cfg = new RecurringConfigDto(
                RecurringFrequency.MONTHLY, 15, null, start, end);

        var result = service.createFromDto(category, EventType.EXPENSE, new BigDecimal("80000"),
                Priority.HIGH, "Ипотека", cfg);

        assertThat(result.rule().getStartDate()).isEqualTo(start);
        ArgumentCaptor<List<FinancialEvent>> cap = ArgumentCaptor.forClass(List.class);
        verify(eventRepo).saveAll(cap.capture());
        assertThat(cap.getValue()).extracting("date").containsExactly(
                start, start.plusMonths(1), start.plusMonths(2));
    }

    @Test
    void regenerate_softDeletes_planEvents_from_cutoff_and_skips_executed_dates() {
        UUID ruleId = UUID.randomUUID();
        RecurringRule rule = RecurringRule.builder()
                .id(ruleId)
                .category(category)
                .eventType(EventType.EXPENSE)
                .plannedAmount(new BigDecimal("80000"))
                .frequency(RecurringFrequency.MONTHLY)
                .dayOfMonth(15)
                .startDate(LocalDate.of(2026, 5, 15))
                .endDate(LocalDate.of(2026, 8, 15))
                .build();

        // 2026-06-15 уже EXECUTED — генерация должна его пропустить
        when(ruleRepo.findForUpdate(ruleId)).thenReturn(java.util.Optional.of(rule));
        when(ruleRepo.findById(ruleId)).thenReturn(java.util.Optional.of(rule));
        when(eventRepo.findPreservedDatesByRule(ruleId))
                .thenReturn(java.util.Set.of(LocalDate.of(2026, 6, 15)));

        service.regenerate(rule, LocalDate.of(2026, 6, 15));

        verify(eventRepo).softDeleteUnpaidPlanEventsByRuleFromDate(ruleId, LocalDate.of(2026, 6, 15));

        ArgumentCaptor<List<FinancialEvent>> cap = ArgumentCaptor.forClass(List.class);
        verify(eventRepo).saveAll(cap.capture());
        assertThat(cap.getValue()).extracting("date").containsExactly(
                // 2026-06-15 пропущен (EXECUTED)
                LocalDate.of(2026, 7, 15),
                LocalDate.of(2026, 8, 15));
    }

    @Test
    void regenerate_indefinite_uses_now_plus_36_months_horizon() {
        // endDate==null path: horizon = LocalDate.now().plusMonths(36)
        // Use a startDate in the future and expect the generator stops before now+36mo.
        UUID ruleId = UUID.randomUUID();
        LocalDate start = LocalDate.now().plusMonths(1).withDayOfMonth(15);
        RecurringRule rule = RecurringRule.builder()
                .id(ruleId)
                .category(category)
                .eventType(EventType.EXPENSE)
                .plannedAmount(new BigDecimal("80000"))
                .frequency(RecurringFrequency.MONTHLY)
                .dayOfMonth(15)
                .startDate(start)
                .endDate(null)               // бессрочно
                .build();

        when(ruleRepo.findForUpdate(ruleId)).thenReturn(java.util.Optional.of(rule));
        when(ruleRepo.findById(ruleId)).thenReturn(java.util.Optional.of(rule));
        when(eventRepo.findPreservedDatesByRule(ruleId)).thenReturn(java.util.Set.of());

        service.regenerate(rule, start);

        ArgumentCaptor<List<FinancialEvent>> cap = ArgumentCaptor.forClass(List.class);
        verify(eventRepo).saveAll(cap.capture());
        // Все сгенерированные даты должны быть <= now+36mo.
        LocalDate horizonCap = LocalDate.now().plusMonths(36);
        assertThat(cap.getValue())
                .isNotEmpty()
                .allSatisfy(e -> assertThat(e.getDate()).isBeforeOrEqualTo(horizonCap));
        // И первая дата = startDate.
        assertThat(cap.getValue().get(0).getDate()).isEqualTo(start);
    }

    // --- П4 (решение 84): серия помнит пропуск, сдвиг и период оплаченной строки ---

    private RecurringRule rule(RecurringFrequency freq, int day, Integer month, Integer dow, LocalDate start, LocalDate end) {
        RecurringRule rule = RecurringRule.builder().id(UUID.randomUUID()).category(category)
                .eventType(EventType.EXPENSE).plannedAmount(new BigDecimal("3000")).frequency(freq)
                .dayOfMonth(day).monthOfYear(month).dayOfWeek(dow).startDate(start).endDate(end).build();
        when(ruleRepo.findForUpdate(rule.getId())).thenReturn(java.util.Optional.of(rule));
        when(ruleRepo.findById(rule.getId())).thenReturn(java.util.Optional.of(rule));
        return rule;
    }

    /** Строка серии, которую человек снял сам или сдвинул: у неё есть дата правила. */
    private FinancialEvent own(LocalDate ruleDate, LocalDate date, boolean deleted) {
        return FinancialEvent.builder().id(UUID.randomUUID()).ruleDate(ruleDate).date(date).deleted(deleted).build();
    }

    private List<FinancialEvent> saved() {
        ArgumentCaptor<List<FinancialEvent>> cap = ArgumentCaptor.forClass(List.class);
        verify(eventRepo).saveAll(cap.capture());
        return cap.getValue();
    }

    @Test
    void regenerate_skippedRow_doesNotComeBack() {
        RecurringRule rule = rule(RecurringFrequency.MONTHLY, 15, null, null,
                LocalDate.of(2026, 5, 15), LocalDate.of(2026, 8, 15));
        when(eventRepo.findOwnByRule(rule.getId()))
                .thenReturn(List.of(own(LocalDate.of(2026, 7, 15), LocalDate.of(2026, 7, 15), true)));

        service.regenerate(rule, LocalDate.of(2026, 6, 1));

        assertThat(saved()).extracting("date").containsExactly(LocalDate.of(2026, 6, 15), LocalDate.of(2026, 8, 15));
    }

    @Test
    void regenerate_shiftedRow_staysOnItsDate_withNewSeriesValues() {
        RecurringRule rule = rule(RecurringFrequency.MONTHLY, 15, null, null,
                LocalDate.of(2026, 5, 15), LocalDate.of(2026, 8, 15));
        // Июльский платёж человек перенёс на 3 авг. — в чужой месяц: период — июль, по дате правила.
        when(eventRepo.findOwnByRule(rule.getId()))
                .thenReturn(List.of(own(LocalDate.of(2026, 7, 15), LocalDate.of(2026, 8, 3), false)));

        service.regenerate(rule, LocalDate.of(2026, 6, 1));

        List<FinancialEvent> fresh = saved();
        assertThat(fresh).extracting("date").containsExactly(
                LocalDate.of(2026, 6, 15), LocalDate.of(2026, 8, 3), LocalDate.of(2026, 8, 15));
        assertThat(fresh.get(1).getRuleDate()).as("строка помнит, что её сдвинули").isEqualTo(LocalDate.of(2026, 7, 15));
        assertThat(fresh.get(1).getPlannedAmount()).as("сумма — серии").isEqualByComparingTo("3000");
        assertThat(fresh.get(0).getRuleDate()).isNull();
    }

    @Test
    void regenerate_dayChanged_monthWithPaidRow_getsNoSecondRow() {
        // Серия переехала с 15-го на 20-е; 15 июня оплачено целиком или частью.
        RecurringRule rule = rule(RecurringFrequency.MONTHLY, 20, null, null,
                LocalDate.of(2026, 5, 15), LocalDate.of(2026, 8, 31));
        when(eventRepo.findPreservedDatesByRule(rule.getId())).thenReturn(java.util.Set.of(LocalDate.of(2026, 6, 15)));

        service.regenerate(rule, LocalDate.of(2026, 6, 1));

        assertThat(saved()).extracting("date").containsExactly(LocalDate.of(2026, 7, 20), LocalDate.of(2026, 8, 20));
    }

    @Test
    void regenerate_newRuleDateOnRowShiftedFromAnotherPeriod_givesWayToThatRow() {
        // В одной дате у серии одна строка (uq_events_rule_date_active). Серия переехала на 20-е.
        // Июньский платёж оплачен частью и стоит на 20 июля; майский сдвинут на 20 июня и не оплачен.
        RecurringRule rule = rule(RecurringFrequency.MONTHLY, 20, null, null,
                LocalDate.of(2026, 5, 15), LocalDate.of(2026, 8, 31));
        when(eventRepo.findPreservedDatesByRule(rule.getId())).thenReturn(java.util.Set.of(LocalDate.of(2026, 6, 15)));
        when(eventRepo.findLiveDatesByRule(rule.getId())).thenReturn(java.util.Set.of(LocalDate.of(2026, 7, 20)));
        when(eventRepo.findOwnByRule(rule.getId()))
                .thenReturn(List.of(own(LocalDate.of(2026, 5, 15), LocalDate.of(2026, 6, 20), false)));

        service.regenerate(rule, LocalDate.of(2026, 5, 1));

        List<FinancialEvent> fresh = saved();
        assertThat(fresh).extracting("date").containsExactly(LocalDate.of(2026, 6, 20), LocalDate.of(2026, 8, 20));
        assertThat(fresh.get(0).getRuleDate()).as("на 20 июня — сдвинутый майский, июнь оплачен").isEqualTo(LocalDate.of(2026, 5, 20));
    }

    @Test
    void regenerate_newRuleDateOnDateOfShiftedRow_givesWayToIt() {
        // Майский платёж перенесён на 20 июня и не оплачен; серия переехала на 20-е. В дате одна строка:
        // июньская своя уступает перенесённой (предел П4 — «Известные пределы» в PR).
        RecurringRule rule = rule(RecurringFrequency.MONTHLY, 20, null, null,
                LocalDate.of(2026, 5, 15), LocalDate.of(2026, 8, 31));
        when(eventRepo.findOwnByRule(rule.getId()))
                .thenReturn(List.of(own(LocalDate.of(2026, 5, 15), LocalDate.of(2026, 6, 20), false)));

        service.regenerate(rule, LocalDate.of(2026, 5, 1));

        List<FinancialEvent> fresh = saved();
        assertThat(fresh).extracting("date").containsExactly(
                LocalDate.of(2026, 6, 20), LocalDate.of(2026, 7, 20), LocalDate.of(2026, 8, 20));
        assertThat(fresh.get(0).getRuleDate()).isEqualTo(LocalDate.of(2026, 5, 20));
    }

    @Test
    void regenerate_weekly_dayChanged_weekWithPaidRow_getsNoSecondRow() {
        // 1 июня 2026 — понедельник, оплачено; серия переехала на воскресенье. Воскресенье 7 июня — та же неделя.
        RecurringRule rule = rule(RecurringFrequency.WEEKLY, 1, null, 7,
                LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 21));
        when(eventRepo.findPreservedDatesByRule(rule.getId())).thenReturn(java.util.Set.of(LocalDate.of(2026, 6, 1)));

        service.regenerate(rule, LocalDate.of(2026, 6, 1));

        assertThat(saved()).extracting("date").containsExactly(LocalDate.of(2026, 6, 14), LocalDate.of(2026, 6, 21));
    }

    @Test
    void regenerate_yearly_monthChanged_yearWithPaidRow_getsNoSecondRow() {
        // Ежегодный платёж переехал с 15 марта на 15 мая; мартовский 2026 года оплачен.
        RecurringRule rule = rule(RecurringFrequency.YEARLY, 15, 5, null,
                LocalDate.of(2026, 3, 15), LocalDate.of(2027, 12, 31));
        when(eventRepo.findPreservedDatesByRule(rule.getId())).thenReturn(java.util.Set.of(LocalDate.of(2026, 3, 15)));

        service.regenerate(rule, LocalDate.of(2026, 1, 1));

        assertThat(saved()).extracting("date").containsExactly(LocalDate.of(2027, 5, 15));
    }

    @Test
    void extendIndefiniteRules_appends_only_missing_dates() {
        UUID ruleId = UUID.randomUUID();
        RecurringRule rule = RecurringRule.builder()
                .id(ruleId)
                .category(category)
                .eventType(EventType.EXPENSE)
                .plannedAmount(new BigDecimal("80000"))
                .frequency(RecurringFrequency.MONTHLY)
                .dayOfMonth(15)
                .startDate(LocalDate.of(2026, 5, 15))
                .endDate(null)               // бессрочно
                .build();

        when(ruleRepo.findIndefiniteActiveIds()).thenReturn(List.of(ruleId));
        when(ruleRepo.findForUpdate(ruleId)).thenReturn(java.util.Optional.of(rule));
        when(eventRepo.findMaxActiveDateByRule(ruleId))
                .thenReturn(java.util.Optional.of(LocalDate.of(2026, 6, 15)));

        service.extendIndefiniteRules(LocalDate.of(2026, 8, 15));

        ArgumentCaptor<List<FinancialEvent>> cap = ArgumentCaptor.forClass(List.class);
        verify(eventRepo).saveAll(cap.capture());
        assertThat(cap.getValue()).extracting("date").containsExactly(
                LocalDate.of(2026, 7, 15),
                LocalDate.of(2026, 8, 15));
    }

    @Test
    void extendIndefiniteRules_noop_when_already_covered() {
        UUID ruleId = UUID.randomUUID();
        RecurringRule rule = RecurringRule.builder()
                .id(ruleId)
                .category(category)
                .eventType(EventType.EXPENSE)
                .plannedAmount(new BigDecimal("80000"))
                .frequency(RecurringFrequency.MONTHLY)
                .dayOfMonth(15)
                .startDate(LocalDate.of(2026, 5, 15))
                .endDate(null)
                .build();
        when(ruleRepo.findIndefiniteActiveIds()).thenReturn(List.of(ruleId));
        when(ruleRepo.findForUpdate(ruleId)).thenReturn(java.util.Optional.of(rule));
        when(eventRepo.findMaxActiveDateByRule(ruleId))
                .thenReturn(java.util.Optional.of(LocalDate.of(2027, 1, 15)));   // уже за горизонтом

        service.extendIndefiniteRules(LocalDate.of(2026, 12, 31));

        verify(eventRepo, never()).saveAll(any());
    }

    // ── Сбой продления (спека 2026-12-18-recurring-extend-fallback-design.md) ──

    /** Бессрочная серия 15-го числа, расставленная до 15.06.2026. */
    private UUID laidThroughJune() {
        UUID ruleId = UUID.randomUUID();
        RecurringRule rule = RecurringRule.builder().id(ruleId).category(category).eventType(EventType.EXPENSE)
                .plannedAmount(new BigDecimal("80000")).frequency(RecurringFrequency.MONTHLY).dayOfMonth(15)
                .startDate(LocalDate.of(2026, 5, 15)).build();
        when(ruleRepo.findById(ruleId)).thenReturn(java.util.Optional.of(rule));
        when(ruleRepo.findForUpdate(ruleId)).thenReturn(java.util.Optional.of(rule));
        when(eventRepo.findMaxActiveDateByRule(ruleId)).thenReturn(java.util.Optional.of(LocalDate.of(2026, 6, 15)));
        return ruleId;
    }

    @Test
    void extendIndefiniteRules_failure_isNotSwallowed() {
        // После ошибки базы транзакция продления отменена целиком: продолжать по другим сериям нечего, сбой — наружу.
        UUID broken = UUID.randomUUID();
        UUID fine = laidThroughJune();
        when(ruleRepo.findIndefiniteActiveIds()).thenReturn(List.of(broken, fine));
        when(ruleRepo.findForUpdate(broken)).thenThrow(new IllegalStateException("сбой серии"));

        assertThatThrownBy(() -> service.extendIndefiniteRules(LocalDate.of(2026, 8, 15))).hasMessage("сбой серии");
    }

    @Test
    void unsavedOccurrences_missingRows_withoutWritingOrLocking() {
        UUID ruleId = laidThroughJune();
        when(ruleRepo.findIndefiniteActiveIds()).thenReturn(List.of(ruleId));

        List<FinancialEvent> rows = service.unsavedOccurrences(LocalDate.of(2026, 8, 15));

        assertThat(rows).extracting("date").containsExactly(LocalDate.of(2026, 7, 15), LocalDate.of(2026, 8, 15));
        assertThat(rows).extracting(FinancialEvent::getId).as("id из серии и даты — по нему строку узнают погашение долга и примерка")
                .containsExactly(RecurringRuleService.unsavedId(ruleId, LocalDate.of(2026, 7, 15)),
                        RecurringRuleService.unsavedId(ruleId, LocalDate.of(2026, 8, 15)));
        verify(eventRepo, never()).saveAll(any());
        // Зовётся в транзакции чтения: SELECT … FOR UPDATE там — ошибка Postgres.
        verify(ruleRepo, never()).findForUpdate(any());
    }

    @Test
    void unsavedOccurrences_skipsDatesTakenByLiveRows() {
        // Оплаченная наперёд строка в счёт последней расставленной не идёт (findMaxActiveDateByRule — только PLANNED),
        // а дату держит: продление упёрлось бы в uq_events_rule_date_active, память посчитала бы платёж дважды.
        UUID ruleId = laidThroughJune();
        when(ruleRepo.findIndefiniteActiveIds()).thenReturn(List.of(ruleId));
        when(eventRepo.findLiveDatesByRule(ruleId)).thenReturn(java.util.Set.of(LocalDate.of(2026, 7, 15)));

        assertThat(service.unsavedOccurrences(LocalDate.of(2026, 8, 15))).extracting("date")
                .containsExactly(LocalDate.of(2026, 8, 15));
    }

    @Test
    void deleteScope_FOLLOWING_setsEndDate_and_softDeletesPlan() {
        UUID ruleId = UUID.randomUUID();
        RecurringRule rule = RecurringRule.builder()
                .id(ruleId)
                .category(category)
                .eventType(EventType.EXPENSE)
                .plannedAmount(new BigDecimal("80000"))
                .frequency(RecurringFrequency.MONTHLY)
                .dayOfMonth(15)
                .startDate(LocalDate.of(2026, 5, 15))
                .endDate(LocalDate.of(2027, 5, 15))
                .build();

        FinancialEvent triggerEvent = FinancialEvent.builder()
                .id(UUID.randomUUID())
                .date(LocalDate.of(2026, 7, 15))
                .recurringRule(rule)
                .build();

        service.deleteScope(triggerEvent, ru.selfin.backend.model.enums.ScopeEnum.FOLLOWING);

        verify(eventRepo).softDeletePlanEventsByRuleFromDate(ruleId, LocalDate.of(2026, 7, 15));
        assertThat(rule.getEndDate()).isEqualTo(LocalDate.of(2026, 7, 14));
        assertThat(rule.isDeleted()).isFalse();
    }

    @Test
    void deleteScope_FOLLOWING_fromRowShiftedLater_endsBeforeItsRuleDate() {
        // П4, ревью субагентом: 15 июля сдвинули на 18-е и с неё «Удалить этот и дальше». Конец 17 июля оставил бы
        // 15 июля в сроке серии — следующая «Изменить серию» вернула бы удалённый платёж.
        UUID ruleId = UUID.randomUUID();
        RecurringRule rule = RecurringRule.builder().id(ruleId).category(category).eventType(EventType.EXPENSE)
                .plannedAmount(new BigDecimal("80000")).frequency(RecurringFrequency.MONTHLY).dayOfMonth(15)
                .startDate(LocalDate.of(2026, 5, 15)).endDate(LocalDate.of(2027, 5, 15)).build();
        FinancialEvent shifted = FinancialEvent.builder().id(UUID.randomUUID()).date(LocalDate.of(2026, 7, 18))
                .ruleDate(LocalDate.of(2026, 7, 15)).recurringRule(rule).build();

        service.deleteScope(shifted, ru.selfin.backend.model.enums.ScopeEnum.FOLLOWING);

        verify(eventRepo).softDeletePlanEventsByRuleFromDate(ruleId, LocalDate.of(2026, 7, 15));
        assertThat(rule.getEndDate()).isEqualTo(LocalDate.of(2026, 7, 14));

        // Сдвинутая раньше своего числа — по своей дате: строка 12 августа снимается вместе с остальными.
        FinancialEvent earlier = FinancialEvent.builder().id(UUID.randomUUID()).date(LocalDate.of(2026, 8, 12))
                .ruleDate(LocalDate.of(2026, 8, 15)).recurringRule(rule).build();
        service.deleteScope(earlier, ru.selfin.backend.model.enums.ScopeEnum.FOLLOWING);
        verify(eventRepo).softDeletePlanEventsByRuleFromDate(ruleId, LocalDate.of(2026, 8, 12));
        assertThat(rule.getEndDate()).isEqualTo(LocalDate.of(2026, 8, 11));
    }

    @Test
    void deleteScope_ALL_marksRuleDeleted_and_endsOnLastExecuted() {
        UUID ruleId = UUID.randomUUID();
        RecurringRule rule = RecurringRule.builder()
                .id(ruleId)
                .category(category)
                .eventType(EventType.EXPENSE)
                .plannedAmount(new BigDecimal("80000"))
                .frequency(RecurringFrequency.MONTHLY)
                .dayOfMonth(15)
                .startDate(LocalDate.of(2026, 5, 15))
                .endDate(LocalDate.of(2027, 5, 15))
                .build();

        FinancialEvent triggerEvent = FinancialEvent.builder()
                .id(UUID.randomUUID())
                .date(LocalDate.of(2026, 7, 15))
                .recurringRule(rule)
                .build();

        when(eventRepo.findMaxExecutedDateByRule(ruleId))
                .thenReturn(java.util.Optional.of(LocalDate.of(2026, 6, 15)));

        service.deleteScope(triggerEvent, ru.selfin.backend.model.enums.ScopeEnum.ALL);

        verify(eventRepo).softDeletePlanEventsByRuleFromDate(ruleId, rule.getStartDate());
        assertThat(rule.isDeleted()).isTrue();
        assertThat(rule.getEndDate()).isEqualTo(LocalDate.of(2026, 6, 15));
    }

    @Test
    void deleteScope_ALL_with_no_executed_events_endsOnStartDate() {
        // endDate < startDate нарушает chk_end_after_start; «правило не исполнялось»
        // кодируем как endDate = startDate — из активных его выводит deleted=true.
        UUID ruleId = UUID.randomUUID();
        RecurringRule rule = RecurringRule.builder()
                .id(ruleId)
                .category(category)
                .eventType(EventType.EXPENSE)
                .plannedAmount(new BigDecimal("80000"))
                .frequency(RecurringFrequency.MONTHLY)
                .dayOfMonth(15)
                .startDate(LocalDate.of(2026, 5, 15))
                .endDate(LocalDate.of(2027, 5, 15))
                .build();

        FinancialEvent triggerEvent = FinancialEvent.builder()
                .id(UUID.randomUUID())
                .date(LocalDate.of(2026, 7, 15))
                .recurringRule(rule)
                .build();

        when(eventRepo.findMaxExecutedDateByRule(ruleId)).thenReturn(java.util.Optional.empty());

        service.deleteScope(triggerEvent, ru.selfin.backend.model.enums.ScopeEnum.ALL);

        assertThat(rule.isDeleted()).isTrue();
        assertThat(rule.getEndDate()).isEqualTo(LocalDate.of(2026, 5, 15));
    }

    @Test
    void deleteScope_ALL_lastExec_before_startDate_clampsToStartDate() {
        // FACT наследует правило и может иметь ручную дату раньше startDate —
        // lastExec ниже startDate тоже нарушил бы chk_end_after_start.
        UUID ruleId = UUID.randomUUID();
        RecurringRule rule = RecurringRule.builder()
                .id(ruleId)
                .category(category)
                .eventType(EventType.EXPENSE)
                .plannedAmount(new BigDecimal("80000"))
                .frequency(RecurringFrequency.MONTHLY)
                .dayOfMonth(15)
                .startDate(LocalDate.of(2026, 5, 15))
                .endDate(LocalDate.of(2027, 5, 15))
                .build();

        FinancialEvent triggerEvent = FinancialEvent.builder()
                .id(UUID.randomUUID())
                .date(LocalDate.of(2026, 7, 15))
                .recurringRule(rule)
                .build();

        when(eventRepo.findMaxExecutedDateByRule(ruleId))
                .thenReturn(java.util.Optional.of(LocalDate.of(2026, 5, 1)));

        service.deleteScope(triggerEvent, ru.selfin.backend.model.enums.ScopeEnum.ALL);

        assertThat(rule.isDeleted()).isTrue();
        assertThat(rule.getEndDate()).isEqualTo(LocalDate.of(2026, 5, 15));
    }

    @Test
    void deleteScope_FOLLOWING_from_head_event_degradesToAll() {
        // FOLLOWING с головного повторения не оставляет ни одного будущего —
        // endDate = triggerDate - 1 < startDate нарушил бы chk_end_after_start,
        // поэтому ветка эквивалентна ALL: rule.deleted + endDate >= startDate.
        UUID ruleId = UUID.randomUUID();
        LocalDate start = LocalDate.of(2026, 5, 15);
        RecurringRule rule = RecurringRule.builder()
                .id(ruleId)
                .category(category)
                .eventType(EventType.EXPENSE)
                .plannedAmount(new BigDecimal("80000"))
                .frequency(RecurringFrequency.MONTHLY)
                .dayOfMonth(15)
                .startDate(start)
                .endDate(LocalDate.of(2027, 5, 15))
                .build();

        FinancialEvent headEvent = FinancialEvent.builder()
                .id(UUID.randomUUID())
                .date(start)
                .recurringRule(rule)
                .build();

        when(eventRepo.findMaxExecutedDateByRule(ruleId)).thenReturn(java.util.Optional.empty());

        service.deleteScope(headEvent, ru.selfin.backend.model.enums.ScopeEnum.FOLLOWING);

        verify(eventRepo).softDeletePlanEventsByRuleFromDate(ruleId, start);
        assertThat(rule.isDeleted()).isTrue();
        assertThat(rule.getEndDate()).isEqualTo(start);
    }

    @Test
    void applyDtoToRule_updatesAmountAndDescription_butNeverStartDateOrType() {
        RecurringRule rule = RecurringRule.builder()
                .id(UUID.randomUUID())
                .category(category)
                .eventType(EventType.EXPENSE)
                .plannedAmount(new BigDecimal("80000"))
                .priority(Priority.MEDIUM)
                .description("Старое описание")
                .frequency(RecurringFrequency.MONTHLY)
                .dayOfMonth(15)
                .startDate(LocalDate.of(2026, 5, 15))
                .endDate(LocalDate.of(2027, 5, 15))
                .build();

        var dto = new FinancialEventCreateDto(
                LocalDate.of(2026, 7, 15),  // ignored — date is per-event, not per-rule
                category.getId(),
                EventType.EXPENSE,           // type cannot change (I8); same value is fine
                new BigDecimal("90000"),
                Priority.HIGH,
                "Новое описание",
                null, null,
                new RecurringConfigDto(RecurringFrequency.MONTHLY, 15, null,
                        null,                 // startDate must be null at edit-time
                        LocalDate.of(2027, 12, 31)));

        service.applyDtoToRule(rule, dto);

        assertThat(rule.getPlannedAmount()).isEqualByComparingTo("90000");
        assertThat(rule.getPriority()).isEqualTo(Priority.HIGH);
        assertThat(rule.getDescription()).isEqualTo("Новое описание");
        assertThat(rule.getEndDate()).isEqualTo(LocalDate.of(2027, 12, 31));
        // Immutable per I8:
        assertThat(rule.getStartDate()).isEqualTo(LocalDate.of(2026, 5, 15));
        assertThat(rule.getEventType()).isEqualTo(EventType.EXPENSE);
    }

    @Test
    void applyDtoToRule_rejectsStartDateChange() {
        RecurringRule rule = RecurringRule.builder()
                .id(UUID.randomUUID())
                .startDate(LocalDate.of(2026, 5, 15))
                .frequency(RecurringFrequency.MONTHLY).dayOfMonth(15)
                .build();
        var dto = new FinancialEventCreateDto(
                LocalDate.of(2026, 6, 15), null, EventType.EXPENSE, BigDecimal.ONE,
                null, null, null, null,
                new RecurringConfigDto(RecurringFrequency.MONTHLY, 15, null,
                        LocalDate.of(2026, 6, 1),  // ← non-null = attempt to change start
                        null));

        assertThatThrownBy(() -> service.applyDtoToRule(rule, dto))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> {
                    ResponseStatusException rse = (ResponseStatusException) ex;
                    assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(rse.getReason()).contains("start_date is immutable");
                });
    }

    @Test
    void applyDtoToRule_updatesCategoryWhenProvided() {
        Category nextCategory = Category.builder().id(UUID.randomUUID()).name("Связь и подписки").build();
        RecurringRule rule = RecurringRule.builder()
                .id(UUID.randomUUID())
                .category(category)
                .eventType(EventType.EXPENSE)
                .plannedAmount(new BigDecimal("499"))
                .priority(Priority.HIGH)
                .description("Подписка")
                .frequency(RecurringFrequency.MONTHLY)
                .dayOfMonth(15)
                .startDate(LocalDate.of(2026, 5, 15))
                .build();
        var dto = new FinancialEventCreateDto(
                LocalDate.of(2026, 6, 15), nextCategory.getId(), EventType.EXPENSE,
                new BigDecimal("499"), Priority.HIGH, "Подписка", null, null, null);

        service.applyDtoToRule(rule, dto, nextCategory);

        assertThat(rule.getCategory()).isEqualTo(nextCategory);
    }

    @Test
    void createFromDto_weekly_derivesDayOfWeekFromStartDate_and_rejectsInvalidConfig() {
        LocalDate start = LocalDate.now().plusDays(1);
        LocalDate end = start.plusWeeks(2);
        RecurringConfigDto cfg = new RecurringConfigDto(
                RecurringFrequency.WEEKLY, null, null, start, end, null);

        var result = service.createFromDto(category, EventType.EXPENSE, new BigDecimal("1200"),
                Priority.MEDIUM, "Продукты", cfg);

        assertThat(result.rule().getFrequency()).isEqualTo(RecurringFrequency.WEEKLY);
        assertThat(result.rule().getDayOfWeek()).isEqualTo(start.getDayOfWeek().getValue());
        assertThat(result.rule().getDayOfMonth()).isEqualTo(start.getDayOfMonth());
        assertThat(result.events()).extracting("date").containsExactly(start, start.plusWeeks(1), start.plusWeeks(2));

        // Mismatched dayOfWeek -> 400 / IllegalArgumentException
        int wrongDow = (start.getDayOfWeek().getValue() % 7) + 1;
        assertThatThrownBy(() -> service.createFromDto(category, EventType.EXPENSE, BigDecimal.TEN,
                Priority.MEDIUM, "x", new RecurringConfigDto(RecurringFrequency.WEEKLY, null, null, start, end, wrongDow)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("dayOfWeek");

        // monthOfYear on WEEKLY -> rejected
        assertThatThrownBy(() -> service.createFromDto(category, EventType.EXPENSE, BigDecimal.TEN,
                Priority.MEDIUM, "x", new RecurringConfigDto(RecurringFrequency.WEEKLY, null, 5, start, end, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("monthOfYear");

        // dayOfWeek on MONTHLY -> rejected
        assertThatThrownBy(() -> service.createFromDto(category, EventType.EXPENSE, BigDecimal.TEN,
                Priority.MEDIUM, "x", new RecurringConfigDto(RecurringFrequency.MONTHLY, 15, null, start, end, 3)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("dayOfWeek");
    }

    @Test
    void extendIndefiniteRules_weekly_appendsMissingWeeksAcrossMonthBoundary() {
        UUID ruleId = UUID.randomUUID();
        RecurringRule rule = RecurringRule.builder()
                .id(ruleId).category(category).eventType(EventType.EXPENSE)
                .plannedAmount(new BigDecimal("1500"))
                .frequency(RecurringFrequency.WEEKLY).dayOfMonth(21).dayOfWeek(3)
                .startDate(LocalDate.of(2026, 1, 21)).endDate(null).build();

        when(ruleRepo.findIndefiniteActiveIds()).thenReturn(List.of(ruleId));
        when(ruleRepo.findForUpdate(ruleId)).thenReturn(java.util.Optional.of(rule));
        when(eventRepo.findMaxActiveDateByRule(ruleId))
                .thenReturn(java.util.Optional.of(LocalDate.of(2026, 1, 28)));

        service.extendIndefiniteRules(LocalDate.of(2026, 2, 12));

        ArgumentCaptor<List<FinancialEvent>> cap = ArgumentCaptor.forClass(List.class);
        verify(eventRepo).saveAll(cap.capture());
        assertThat(cap.getValue()).extracting("date").containsExactly(
                LocalDate.of(2026, 2, 4),
                LocalDate.of(2026, 2, 11));
    }
}
