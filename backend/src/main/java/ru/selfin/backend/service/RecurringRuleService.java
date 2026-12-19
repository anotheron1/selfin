package ru.selfin.backend.service;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import ru.selfin.backend.dto.IndefinitePlanRuleDto;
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
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class RecurringRuleService {

    private final RecurringRuleRepository ruleRepo;
    private final FinancialEventRepository eventRepo;
    private final RecurringEventGenerator generator;
    /** ANO-39: «сегодня» приходит извне — иначе календарную логику не проверить детерминированно. */
    private final Clock clock;

    @Transactional(readOnly = true)
    public List<IndefinitePlanRuleDto> findIndefinitePlanRules() {
        return ruleRepo.findIndefinitePlanRules();
    }

    /**
     * @param rule   created and persisted rule (id assigned)
     * @param events generated PLAN events in ascending date order;
     *               {@code events.get(0)} is the earliest occurrence (head event).
     */
    public record CreateResult(RecurringRule rule, List<FinancialEvent> events) {}

    @Transactional
    public CreateResult createFromDto(Category category, EventType type, BigDecimal plannedAmount,
                                      Priority priority, String description,
                                      java.util.UUID targetFundId, String headRawInput,
                                      RecurringConfigDto cfg) {
        validateConfig(cfg);
        boolean weekly = cfg.frequency() == ru.selfin.backend.model.enums.RecurringFrequency.WEEKLY;
        int dayOfMonth = weekly && cfg.dayOfMonth() == null
                ? cfg.startDate().getDayOfMonth()
                : cfg.dayOfMonth();
        Integer dayOfWeek = weekly
                ? (cfg.dayOfWeek() != null ? cfg.dayOfWeek() : cfg.startDate().getDayOfWeek().getValue())
                : null;
        RecurringRule rule = RecurringRule.builder()
                .category(category)
                .eventType(type)
                .plannedAmount(plannedAmount)
                .priority(priority != null ? priority : Priority.MEDIUM)
                .description(description)
                .frequency(cfg.frequency())
                .dayOfMonth(dayOfMonth)
                .monthOfYear(cfg.monthOfYear())
                .dayOfWeek(dayOfWeek)
                .startDate(cfg.startDate())
                .endDate(cfg.endDate())
                .build();
        rule = ruleRepo.save(rule);

        LocalDate horizonEnd = cfg.endDate() != null
                ? cfg.endDate()
                : LocalDate.now(clock).plusMonths(36);
        List<FinancialEvent> events = generator.generate(rule, cfg.startDate(), horizonEnd);
        // Propagate targetFundId to ALL events (FUND_TRANSFER recurring needs it on every row).
        events.forEach(e -> e.setTargetFundId(targetFundId));
        // rawInput only on head event — represents user's original NL input at creation.
        if (!events.isEmpty() && headRawInput != null) {
            events.get(0).setRawInput(headRawInput);
        }
        eventRepo.saveAll(events);
        return new CreateResult(rule, events);
    }

    // Keep the 6-arg form delegating to the new 8-arg form for back-compat with Chunk-2 tests.
    @Transactional
    public CreateResult createFromDto(Category category, EventType type, BigDecimal plannedAmount,
                                      Priority priority, String description, RecurringConfigDto cfg) {
        return createFromDto(category, type, plannedAmount, priority, description, null, null, cfg);
    }

    @Transactional
    public void regenerate(RecurringRule rule, LocalDate from) {
        // Pessimistic lock on the rule prevents two parallel scope=ALL/FOLLOWING edits
        // (or one edit racing with extendIndefiniteRules) from producing
        // DataIntegrityViolationException on the partial unique index uq_events_rule_date_active.
        // Re-fetched rule supersedes the caller's reference for downstream operations.
        RecurringRule locked = ruleRepo.findForUpdate(rule.getId())
                .orElseThrow(() -> new IllegalStateException("rule disappeared: " + rule.getId()));

        LocalDate horizonEnd = locked.getEndDate() != null
                ? locked.getEndDate()
                : LocalDate.now(clock).plusMonths(36);

        // Срез 6, п. 1: цель перевода помнят строки серии, не правило, а генератор её не ставит. Без неё взнос после
        // правки серии в журнале вёл бы в никуда и «Оплачено» отвечало бы 400. Только у перевода: строки графика кредита
        // после правки серии ссылки не несут, его опознают по удалённым (CreditPaymentsIT.editedRule_stillRecognized).
        // Читаем ДО удаления: после него строк серии с целью уже нет.
        java.util.UUID fundId = fundOf(locked);
        // П4 (решение 84): что человек сам сделал со строками — тоже до удаления: оно снимет сдвинутые и сотрёт их след.
        // Период — по дате правила строки: перенесённый в чужой месяц платёж остаётся платежом своего месяца.
        RecurringFrequency freq = locked.getFrequency();
        Map<LocalDate, LocalDate> shiftedTo = new HashMap<>();
        Set<LocalDate> skipped = new HashSet<>();
        for (FinancialEvent own : eventRepo.findOwnByRule(locked.getId())) {
            LocalDate period = periodStart(freq, own.getRuleDate());
            if (own.isDeleted()) skipped.add(period); else shiftedTo.put(period, own.getDate());
        }
        eventRepo.softDeleteUnpaidPlanEventsByRuleFromDate(locked.getId(), from);
        // Период с оплаченной строкой занят: смена числа не ставит в нём вторую (ревью Gemini на #282).
        Set<LocalDate> paid = new HashSet<>();
        eventRepo.findPreservedDatesByRule(locked.getId()).forEach(d -> paid.add(periodStart(freq, d)));
        Set<LocalDate> taken = new HashSet<>(eventRepo.findLiveDatesByRule(locked.getId()));

        // @Modifying(clearAutomatically) выше очистил persistence context: locked и его
        // прокси категории отсоединены. Перечитываем правило, иначе сгенерированные события
        // унесут отсоединённый прокси в PC и toDto упадёт с LazyInitializationException
        // на category.getName() при повторной выборке в этой же транзакции.
        RecurringRule attached = ruleRepo.findById(locked.getId())
                .orElseThrow(() -> new IllegalStateException("rule disappeared: " + locked.getId()));

        List<FinancialEvent> fresh = new ArrayList<>();
        for (FinancialEvent e : generator.generate(attached, from, horizonEnd)) {
            LocalDate period = periodStart(freq, e.getDate());
            if (paid.contains(period)) continue;
            LocalDate to = shiftedTo.get(period);
            if (to != null) {
                // Сдвинутая: новые сумма, категория и характер серии, но дата — та, что выбрал человек.
                e.setRuleDate(e.getDate());
                e.setDate(to);
                taken.add(to);
            } else if (skipped.contains(period)) {
                continue;
            }
            e.setTargetFundId(fundId);
            fresh.add(e);
        }
        // В одной дате у серии одна строка (uq_events_rule_date_active): новое число правила, попавшее на строку, которую
        // человек перенёс туда из соседнего периода, уступает ей — как и до П4 уступало оплаченной.
        fresh.removeIf(e -> e.getRuleDate() == null && taken.contains(e.getDate()));
        eventRepo.saveAll(fresh);
    }

    /** Период серии, в который попадает дата: неделя с понедельника, месяц, год. В периоде у серии одна строка. */
    static LocalDate periodStart(RecurringFrequency freq, LocalDate date) {
        return switch (freq) {
            case WEEKLY -> date.with(DayOfWeek.MONDAY);
            case YEARLY -> date.withDayOfYear(1);
            case MONTHLY -> date.withDayOfMonth(1);
        };
    }

    /**
     * Дописывает бессрочные серии до {@code requiredThrough}. Сбой — наружу, целиком: после ошибки базы Postgres отменяет
     * транзакцию, и продолжать по другим сериям нечего. Вызывающий считает недописанное через {@link #unsavedOccurrences}
     * (спека 2026-12-18-recurring-extend-fallback-design.md).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void extendIndefiniteRules(LocalDate requiredThrough) {
        for (java.util.UUID ruleId : ruleRepo.findIndefiniteActiveIds()) {
            extendRule(ruleId, requiredThrough);
        }
    }

    /**
     * Строки, которые продление дописало бы, — в памяти, без записи и без блокировки правила: зовётся в транзакции
     * чтения, когда продление упало. Без даты, которую уже держит живая строка серии: продление упёрлось бы в
     * {@code uq_events_rule_date_active}, а память посчитала бы платёж дважды. Id — {@link #unsavedId}: по нему строку
     * узнают там, где серию или цель ищут по id записи (погашение долга, ссылки примерки).
     *
     * <p>ponytail: занятые даты и события прогноза читаются разными запросами (READ COMMITTED). Закоммить параллельное
     * чтение того же человека продление между ними — дальний конец этого ответа посчитается дважды; следующее чтение
     * верно. Закрывать — общим снимком (REPEATABLE READ у чтения прогноза), если гонку увидят.
     */
    @Transactional(readOnly = true)
    public List<FinancialEvent> unsavedOccurrences(LocalDate through) {
        List<FinancialEvent> rows = new ArrayList<>();
        for (java.util.UUID ruleId : ruleRepo.findIndefiniteActiveIds()) {
            RecurringRule rule = ruleRepo.findById(ruleId)
                    .orElseThrow(() -> new IllegalStateException("rule disappeared: " + ruleId));
            Set<LocalDate> taken = eventRepo.findLiveDatesByRule(ruleId);
            for (FinancialEvent e : missing(rule, through)) {
                if (taken.contains(e.getDate())) continue;
                e.setId(unsavedId(ruleId, e.getDate()));
                rows.add(e);
            }
        }
        return rows;
    }

    /**
     * Id строки серии, которой нет в базе: из серии и даты, как у строк черновика MCP ({@code EntryDraftPocket}). Версия 3
     * против случайной версии 4 у записей — с записанной строкой не совпадёт.
     */
    static java.util.UUID unsavedId(java.util.UUID ruleId, LocalDate date) {
        return java.util.UUID.nameUUIDFromBytes((ruleId + "/" + date).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<FinancialEvent> extendForDraft(LocalDate requiredThrough) {
        return ruleRepo.findIndefiniteActiveIds().stream()
                .flatMap(id -> extendRule(id, requiredThrough).stream()).toList();
    }

    private List<FinancialEvent> extendRule(java.util.UUID ruleId, LocalDate through) {
        RecurringRule rule = ruleRepo.findForUpdate(ruleId)
                .orElseThrow(() -> new IllegalStateException("rule disappeared: " + ruleId));
        var extra = missing(rule, through);
        return extra.isEmpty() ? List.of() : eventRepo.saveAll(extra);
    }

    /** Чего у серии нет до {@code through}: даты после последней расставленной, ещё не записанные. */
    private List<FinancialEvent> missing(RecurringRule rule, LocalDate through) {
        LocalDate maxExisting = eventRepo.findMaxActiveDateByRule(rule.getId()).orElse(null);
        LocalDate from = maxExisting != null ? maxExisting.plusDays(1) : rule.getStartDate();
        if (from.isAfter(through)) return List.of();
        var extra = generator.generate(rule, from, through);
        // Ревью Gemini #270: бессрочная серия перевода продлевается в ту же цель, как и при правке.
        java.util.UUID fundId = fundOf(rule);
        extra.forEach(e -> e.setTargetFundId(fundId));
        return extra;
    }

    /** Цель серии перевода: её помнят строки серии, не правило; у других серий — нет. */
    private java.util.UUID fundOf(RecurringRule rule) {
        return rule.getEventType() == EventType.FUND_TRANSFER
                ? eventRepo.findTargetFundIdsByRule(rule.getId()).stream().findFirst().orElse(null)
                : null;
    }

    @Transactional
    public void deleteScope(FinancialEvent triggerEvent, ru.selfin.backend.model.enums.ScopeEnum scope) {
        RecurringRule rule = triggerEvent.getRecurringRule();
        if (rule == null) {
            throw new IllegalArgumentException("Scope requires recurring event");
        }
        // startDate читаем ДО модифицирующего запроса: clearAutomatically отсоединяет
        // неинициализированный прокси правила, и любой доступ к нему после — LazyInitializationException.
        LocalDate ruleStart = rule.getStartDate();
        // П4: строка, сдвинутая позже своей даты правила, — серия кончается до даты правила, иначе следующая
        // перестройка поставила бы удалённый платёж обратно.
        LocalDate from = triggerEvent.getRuleDate() != null && triggerEvent.getRuleDate().isBefore(triggerEvent.getDate())
                ? triggerEvent.getRuleDate() : triggerEvent.getDate();
        boolean keepsEarlierOccurrences = scope == ru.selfin.backend.model.enums.ScopeEnum.FOLLOWING
                && from.isAfter(ruleStart);
        LocalDate cutoff = keepsEarlierOccurrences ? from : ruleStart;
        eventRepo.softDeletePlanEventsByRuleFromDate(rule.getId(), cutoff);

        if (keepsEarlierOccurrences) {
            rule.setEndDate(from.minusDays(1));
        } else {
            // FOLLOWING с головного повторения не оставляет ни одного будущего — эквивалент ALL.
            rule.setDeleted(true);
            LocalDate lastExec = eventRepo.findMaxExecutedDateByRule(rule.getId()).orElse(null);
            // chk_end_after_start требует end_date >= start_date: «не исполнялось» кодируем
            // как endDate = startDate (из активных правило выводит deleted=true), а lastExec
            // раньше startDate возможен у FACT с ручной датой — клэмпим к startDate.
            rule.setEndDate(lastExec != null && lastExec.isAfter(ruleStart) ? lastExec : ruleStart);
        }
        ruleRepo.save(rule);
    }

    public void applyDtoToRule(RecurringRule rule, ru.selfin.backend.dto.FinancialEventCreateDto dto) {
        applyDtoToRule(rule, dto, null);
    }

    /**
     * Применяет редактируемые поля из FinancialEventCreateDto (и разрешённую категорию) к правилу.
     * Запрещено: смена startDate, type, frequency (см. spec, I8). Эти поля игнорируются
     * для frequency/type, но изменение startDate вызывает 400.
     * Также проверяет, что endDate не раньше startDate правила.
     */
    public void applyDtoToRule(RecurringRule rule, ru.selfin.backend.dto.FinancialEventCreateDto dto,
                               Category category) {
        if (dto.recurring() != null && dto.recurring().startDate() != null
                && !dto.recurring().startDate().equals(rule.getStartDate())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "start_date is immutable; delete the rule and create a new one (I8)");
        }
        if (dto.recurring() != null && dto.recurring().endDate() != null
                && dto.recurring().endDate().isBefore(rule.getStartDate())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "endDate must be >= startDate (I2)");
        }
        // Editable per-rule fields:
        if (category != null) {
            rule.setCategory(category);
        }
        rule.setPlannedAmount(dto.plannedAmount());
        rule.setPriority(dto.priority() != null ? dto.priority() : rule.getPriority());
        rule.setDescription(dto.description());
        if (dto.recurring() != null) {
            var r = dto.recurring();
            // dayOfMonth / monthOfYear / dayOfWeek are editable — they affect regenerated open plans;
            // existing EXECUTED and partially paid plans are preserved by regenerate().
            if (rule.getFrequency() == ru.selfin.backend.model.enums.RecurringFrequency.WEEKLY) {
                if (r.monthOfYear() != null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "monthOfYear must be null for WEEKLY (I1)");
                }
                int nextDow = r.dayOfWeek() != null
                        ? r.dayOfWeek()
                        : (dto.date() != null ? dto.date().getDayOfWeek().getValue()
                                : (rule.getDayOfWeek() != null ? rule.getDayOfWeek()
                                        : rule.getStartDate().getDayOfWeek().getValue()));
                rule.setDayOfWeek(nextDow);
                if (r.dayOfMonth() != null) {
                    rule.setDayOfMonth(r.dayOfMonth());
                } else if (dto.date() != null) {
                    rule.setDayOfMonth(dto.date().getDayOfMonth());
                }
                rule.setMonthOfYear(null);
            } else {
                if (r.dayOfWeek() != null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "dayOfWeek is allowed only for WEEKLY");
                }
                if (r.dayOfMonth() != null) {
                    rule.setDayOfMonth(r.dayOfMonth());
                }
                rule.setMonthOfYear(r.monthOfYear());
            }
            rule.setEndDate(r.endDate());
        }
    }

    private void validateConfig(RecurringConfigDto cfg) {
        if (cfg.startDate() == null) {
            throw new IllegalArgumentException("startDate is required");
        }
        if (cfg.startDate().isBefore(LocalDate.now(clock))) {
            throw new IllegalArgumentException("startDate must be today or later (I3)");
        }
        if (cfg.frequency() == ru.selfin.backend.model.enums.RecurringFrequency.WEEKLY) {
            if (cfg.monthOfYear() != null) {
                throw new IllegalArgumentException("monthOfYear must be null for WEEKLY (I1)");
            }
            int expectedDow = cfg.startDate().getDayOfWeek().getValue();
            if (cfg.dayOfWeek() != null && cfg.dayOfWeek() != expectedDow) {
                throw new IllegalArgumentException("dayOfWeek must match startDate weekday for WEEKLY");
            }
        } else {
            if (cfg.dayOfMonth() == null) {
                throw new IllegalArgumentException("dayOfMonth is required for " + cfg.frequency());
            }
            if (cfg.dayOfWeek() != null) {
                throw new IllegalArgumentException("dayOfWeek must be null for " + cfg.frequency());
            }
            if (cfg.frequency() == ru.selfin.backend.model.enums.RecurringFrequency.YEARLY
                    && cfg.monthOfYear() == null) {
                throw new IllegalArgumentException("monthOfYear required for YEARLY (I1)");
            }
            if (cfg.frequency() == ru.selfin.backend.model.enums.RecurringFrequency.MONTHLY
                    && cfg.monthOfYear() != null) {
                throw new IllegalArgumentException("monthOfYear must be null for MONTHLY (I1)");
            }
        }
        if (cfg.endDate() != null && cfg.endDate().isBefore(cfg.startDate())) {
            throw new IllegalArgumentException("endDate must be >= startDate (I2)");
        }
    }
}
