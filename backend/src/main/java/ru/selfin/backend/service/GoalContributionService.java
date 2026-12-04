package ru.selfin.backend.service;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import ru.selfin.backend.dto.RecurringConfigDto;
import ru.selfin.backend.model.FinancialEvent;
import ru.selfin.backend.model.TargetFund;
import ru.selfin.backend.model.enums.EventStatus;
import ru.selfin.backend.model.enums.EventType;
import ru.selfin.backend.model.enums.FundPurchaseType;
import ru.selfin.backend.model.enums.Priority;
import ru.selfin.backend.model.enums.RecurringFrequency;
import ru.selfin.backend.model.enums.ScopeEnum;
import ru.selfin.backend.model.enums.SystemCategory;
import ru.selfin.backend.model.enums.WishlistStatus;
import ru.selfin.backend.repository.CategoryRepository;
import ru.selfin.backend.repository.FinancialEventRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Взносы цели планом (срез 6, пп. 1–2, решение 79, ANO-207): плановый перевод в цель с повтором до срока. Сумма —
 * остаток на число взносов, день — день основного дохода; правило раскладки одно — {@link SandboxLayout#goalContributions}.
 * Устроено, как график платежей кредита ({@link CreditPaymentService}): правило помнят строки серии, оплаченные и
 * прошедшие не трогаются.
 */
@Service
@RequiredArgsConstructor
public class GoalContributionService {

    static final String NO_DATE = "без срока взносы не посчитать";
    static final String NO_AMOUNT = "без суммы взносы не посчитать";

    private final FinancialEventRepository eventRepository;
    private final RecurringRuleService recurringRuleService;
    private final CategoryService categoryService;
    private final CategoryRepository categoryRepository;
    private final AccountBalanceService accountBalanceService;
    private final Clock clock;

    /**
     * Строка листа «по N в месяц, D-го, K взносов до …» — те же числа, что запишет {@link #schedule}. Лист сам не считает.
     *
     * @param accountId счёт новой цели: накопленное на нём в счёт цели. У существующей цели не нужен
     * @param fund      существующая цель или {@code null}: накопленное — её, взносы — после последнего внесённого
     */
    @Transactional(readOnly = true)
    public SandboxLayout.GoalContributions preview(BigDecimal amount, LocalDate target, UUID accountId,
                                                   TargetFund fund) {
        TargetFund holder = fund != null ? fund : TargetFund.builder().accountId(accountId).build();
        LocalDate from = fund != null ? resumeFrom(fund.getId()) : LocalDate.now(clock);
        return layout(amount, target, holder, from);
    }

    /**
     * Ставит взносы цели по её сумме и сроку. Стоявшие вперёд снимаются: двух серий у цели не бывает. Ставится с
     * сегодняшнего дня и после последнего внесённого взноса — внесённый заранее остаётся.
     *
     * @return что поставлено; {@code count == 0} — копить нечего или до срока ни одного дня взноса
     * @throws ResponseStatusException 400 без срока или суммы, у кредита, НЗ и цели «Примерить покупку» в обсуждении
     */
    @Transactional
    public SandboxLayout.GoalContributions schedule(TargetFund goal) {
        requireSchedulable(goal);
        if (onMainCard(goal)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "a goal on the main card takes no transfers: no contributions");
        }
        LocalDate from = resumeFrom(goal.getId());
        unscheduleFrom(goal.getId(), from);
        SandboxLayout.GoalContributions c = layout(goal.getTargetAmount(), goal.getTargetDate(), goal, from);
        if (c.count() == 0) return c;
        var cfg = new RecurringConfigDto(RecurringFrequency.MONTHLY, c.day(), null, c.first(), c.last());
        List<FinancialEvent> rows = recurringRuleService.createFromDto(
                categoryService.systemCategory(SystemCategory.FUND_TRANSFER), EventType.FUND_TRANSFER, c.monthly(),
                Priority.MEDIUM, goal.getName(), goal.getId(), null, cfg).events();
        // Последний взнос добирает копейки остатка: сумма взносов равна остатку.
        FinancialEvent last = rows.get(rows.size() - 1);
        if (last.getPlannedAmount().compareTo(c.lastAmount()) != 0) {
            last.setPlannedAmount(c.lastAmount());
            eventRepository.save(last);
        }
        return c;
    }

    /**
     * Снимает все незаплаченные взносы с сегодняшнего дня, и внесённый частью тоже: его факт остаётся, недоплата больше
     * не держится. Внесённые и прошедшие остаются. Без взносов — ничего.
     */
    @Transactional
    public void unschedule(UUID fundId) {
        unscheduleFrom(fundId, LocalDate.now(clock));
    }

    /** У цели стоят взносы вперёд: незаплаченный не раньше сегодняшнего дня. */
    @Transactional(readOnly = true)
    public boolean active(UUID fundId) {
        LocalDate today = LocalDate.now(clock);
        return eventRepository.findContributionRuleIds(fundId).stream().anyMatch(ruleId -> eventRepository
                .findFirstByRecurringRuleIdAndDeletedFalseAndStatusAndDateGreaterThanEqualOrderByDateAsc(
                        ruleId, EventStatus.PLANNED, today)
                .isPresent());
    }

    /** Цель, у которой взносы можно посчитать: накопительная цель со сроком и суммой. */
    static boolean schedulable(TargetFund goal) {
        return goal.getTargetDate() != null && goal.getTargetAmount() != null && goal.getTargetAmount().signum() > 0
                && goal.getPurchaseType() != FundPurchaseType.CREDIT && !goal.isReserve()
                && goal.getWishlistStatus() != WishlistStatus.OPEN && goal.getWishlistStatus() != WishlistStatus.DISMISSED;
    }

    /**
     * Взносы цели можно поставить: {@link #schedulable} и цель не на основной карте — её переводы не принимает
     * (ревью Gemini #270), «Оплачено» у взноса отвечало бы 400.
     */
    public boolean canSchedule(TargetFund goal) {
        return schedulable(goal) && !onMainCard(goal);
    }

    /**
     * Стоящие взносы следуют цели после фиксации: пересчитаны по ней, а посчитать нельзя (стала кредитом) — сняты
     * (ревью #270, второй круг). Нет взносов — ничего.
     */
    public void refresh(TargetFund goal) {
        if (!active(goal.getId())) return;
        if (canSchedule(goal)) schedule(goal); else unschedule(goal.getId());
    }

    private boolean onMainCard(TargetFund goal) {
        return goal.getAccountId() != null && accountBalanceService.defaultAccount()
                .map(a -> a.getId().equals(goal.getAccountId())).orElse(false);
    }

    private static void requireSchedulable(TargetFund goal) {
        if (goal.getTargetDate() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, NO_DATE);
        if (goal.getTargetAmount() == null || goal.getTargetAmount().signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, NO_AMOUNT);
        }
        if (!schedulable(goal)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "contributions are for a savings goal in the plan, not a credit, the reserve or a wish under discussion");
        }
    }

    /**
     * Остаток цели — сумма без накопленного и без того, что уже держат остающиеся плановые переводы в неё, — на дни
     * дохода с {@code from} до срока.
     */
    private SandboxLayout.GoalContributions layout(BigDecimal amount, LocalDate target, TargetFund holder, LocalDate from) {
        BigDecimal remaining = amount.subtract(accountBalanceService.fundBalanceAt(holder, LocalDate.now(clock)))
                .subtract(heldAhead(holder.getId(), from));
        // Доходы — той же выборкой, что шаг 2а сборки «Свободно»: откладывают с зарплаты (ANO-35).
        List<LocalDate> incomes = eventRepository.findPlannedIncomeDates(from.minusDays(1), target,
                categoryRepository.existsByPrimaryIncomeTrueAndDeletedFalse(), Pageable.unpaged());
        return SandboxLayout.goalContributions(remaining, target, from, incomes);
    }

    /**
     * Недоплата плановых переводов в цель, что остаются в плане (ревью #270): взнос, внесённый частью, и незаплаченный
     * перед внесённым заранее. Она уже держится — новые взносы её не повторяют.
     */
    private BigDecimal heldAhead(UUID fundId, LocalDate from) {
        if (fundId == null) return BigDecimal.ZERO;
        List<FinancialEvent> kept = eventRepository.findPlannedTransfersKept(fundId, LocalDate.now(clock), from);
        if (kept.isEmpty()) return BigDecimal.ZERO;
        Map<UUID, BigDecimal> settled = PlanRemainder.settledByAggregates(
                eventRepository.findFactAggregatesByPlanIds(kept.stream().map(FinancialEvent::getId).toList()));
        return kept.stream().map(e -> PlanRemainder.of(e.getPlannedAmount(), settled.get(e.getId())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private void unscheduleFrom(UUID fundId, LocalDate from) {
        for (UUID ruleId : eventRepository.findContributionRuleIds(fundId)) {
            eventRepository
                    .findFirstByRecurringRuleIdAndDeletedFalseAndStatusAndDateGreaterThanEqualOrderByDateAsc(
                            ruleId, EventStatus.PLANNED, from)
                    .ifPresent(first -> recurringRuleService.deleteScope(first, ScopeEnum.FOLLOWING));
        }
    }

    /** Не раньше сегодня (I3) и после последнего внесённого, хотя бы частично, взноса — как у кредита (ANO-225). */
    private LocalDate resumeFrom(UUID fundId) {
        LocalDate from = LocalDate.now(clock);
        for (UUID ruleId : eventRepository.findContributionRuleIds(fundId)) {
            LocalDate paid = eventRepository.findLastPaidDateByRule(ruleId).orElse(null);
            if (paid != null && !paid.isBefore(from)) from = paid.plusDays(1);
        }
        return from;
    }
}
