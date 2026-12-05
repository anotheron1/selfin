package ru.selfin.backend.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
import ru.selfin.backend.repository.FinancialEventRepository;
import ru.selfin.backend.repository.RecurringRuleRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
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
        eventRepo.softDeleteUnpaidPlanEventsByRuleFromDate(locked.getId(), from);
        java.util.Set<LocalDate> preserved = eventRepo.findPreservedDatesByRule(locked.getId());

        // @Modifying(clearAutomatically) выше очистил persistence context: locked и его
        // прокси категории отсоединены. Перечитываем правило, иначе сгенерированные события
        // унесут отсоединённый прокси в PC и toDto упадёт с LazyInitializationException
        // на category.getName() при повторной выборке в этой же транзакции.
        RecurringRule attached = ruleRepo.findById(locked.getId())
                .orElseThrow(() -> new IllegalStateException("rule disappeared: " + locked.getId()));

        List<FinancialEvent> fresh = generator.generate(attached, from, horizonEnd).stream()
                .filter(e -> !preserved.contains(e.getDate()))
                .toList();
        fresh.forEach(e -> e.setTargetFundId(fundId));
        eventRepo.saveAll(fresh);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void extendIndefiniteRules(LocalDate requiredThrough) {
        for (java.util.UUID ruleId : ruleRepo.findIndefiniteActiveIds()) {
            // Per spec section 2 "Lazy-расширение бессрочных" — error handling:
            // "Если расширение упало — не заваливаем весь запрос планировщика,
            // логируем и читаем то, что есть." So wrap each rule independently.
            try {
                extendRule(ruleId, requiredThrough);
            } catch (Exception e) {
                log.warn("Failed to extend indefinite rule {}: {}", ruleId, e.getMessage());
            }
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<FinancialEvent> extendForDraft(LocalDate requiredThrough) {
        return ruleRepo.findIndefiniteActiveIds().stream()
                .flatMap(id -> extendRule(id, requiredThrough).stream()).toList();
    }

    private List<FinancialEvent> extendRule(java.util.UUID ruleId, LocalDate through) {
        RecurringRule rule = ruleRepo.findForUpdate(ruleId)
                .orElseThrow(() -> new IllegalStateException("rule disappeared: " + ruleId));
        LocalDate maxExisting = eventRepo.findMaxActiveDateByRule(ruleId).orElse(null);
        LocalDate from = maxExisting != null ? maxExisting.plusDays(1) : rule.getStartDate();
        if (from.isAfter(through)) return List.of();
        var extra = generator.generate(rule, from, through);
        // Ревью Gemini #270: бессрочная серия перевода продлевается в ту же цель, как и при правке.
        java.util.UUID fundId = fundOf(rule);
        extra.forEach(e -> e.setTargetFundId(fundId));
        return extra.isEmpty() ? List.of() : eventRepo.saveAll(extra);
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
        boolean keepsEarlierOccurrences = scope == ru.selfin.backend.model.enums.ScopeEnum.FOLLOWING
                && triggerEvent.getDate().isAfter(ruleStart);
        LocalDate cutoff = keepsEarlierOccurrences ? triggerEvent.getDate() : ruleStart;
        eventRepo.softDeletePlanEventsByRuleFromDate(rule.getId(), cutoff);

        if (keepsEarlierOccurrences) {
            rule.setEndDate(triggerEvent.getDate().minusDays(1));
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
