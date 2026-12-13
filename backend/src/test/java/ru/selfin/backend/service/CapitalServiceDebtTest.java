package ru.selfin.backend.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.selfin.backend.model.CapitalItem;
import ru.selfin.backend.model.enums.CapitalItemKind;
import ru.selfin.backend.repository.BalanceCheckpointRepository;
import ru.selfin.backend.repository.CapitalItemRepository;
import ru.selfin.backend.repository.CapitalRevaluationRepository;
import ru.selfin.backend.repository.CapitalSnapshotProjection;
import ru.selfin.backend.repository.FinancialEventRepository;
import ru.selfin.backend.repository.RecurringRuleRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Долг с привязанной бронью на дату (V45): какие платежи идут в тело. Через базу — {@code DebtPaymentLinkIT}. */
class CapitalServiceDebtTest {

    private static final LocalDate VALUED = LocalDate.of(2026, 10, 10);
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 5);

    private final CapitalItemRepository itemRepo = mock(CapitalItemRepository.class);
    private final CapitalRevaluationRepository revRepo = mock(CapitalRevaluationRepository.class);
    private final FinancialEventRepository eventRepo = mock(FinancialEventRepository.class);
    private final CapitalService service = new CapitalService(itemRepo, revRepo,
            mock(BalanceCheckpointRepository.class), mock(AccountBalanceService.class),
            Clock.systemDefaultZone(), eventRepo, mock(RecurringRuleRepository.class));

    private final UUID item = UUID.randomUUID();
    private final UUID rule = UUID.randomUUID();

    @Test
    @DisplayName("V45: платёж в день оценки уже в ней; запись-факт и факт на строке серии — оба в тело, по месяцам")
    void paymentsAfterValuation_bothFactPaths_groupedByMonth() {
        stubDebt("0");
        when(eventRepo.findRuleFactPayments(any(), any(), any())).thenReturn(List.of(
                payment(VALUED, "1000"),                       // в день оценки — не считается
                payment(LocalDate.of(2026, 11, 3), "400"),
                payment(LocalDate.of(2026, 11, 20), "600")));  // тот же месяц — одним платежом
        when(eventRepo.findRulePlanPayments(any(), any(), any())).thenReturn(List.of(
                payment(LocalDate.of(2026, 12, 1), "500")));

        CapitalService.LinkedDebt d = service.linkedDebtsAt(TODAY).get(0);

        assertThat(d.paid()).hasSize(2);
        assertThat(d.remaining()).isEqualByComparingTo("8500");
    }

    @Test
    @DisplayName("V45: долг без оценки на дату в расчёт не идёт")
    void noValuationYet_skipped() {
        CapitalItem debt = CapitalItem.builder().id(item).kind(CapitalItemKind.LIABILITY)
                .rate(BigDecimal.ONE).paymentRuleId(rule).build();
        when(itemRepo.findLinkedDebts()).thenReturn(List.of(debt));
        when(revRepo.snapshotAt(any())).thenReturn(List.of());

        assertThat(service.linkedDebtsAt(TODAY)).isEmpty();
    }

    private void stubDebt(String rate) {
        CapitalItem debt = CapitalItem.builder().id(item).kind(CapitalItemKind.LIABILITY)
                .rate(new BigDecimal(rate)).paymentRuleId(rule).build();
        when(itemRepo.findLinkedDebts()).thenReturn(List.of(debt));
        CapitalSnapshotProjection snap = mock(CapitalSnapshotProjection.class);
        when(snap.getItemId()).thenReturn(item);
        when(snap.getKind()).thenReturn(CapitalItemKind.LIABILITY);
        when(snap.getValue()).thenReturn(BigDecimal.valueOf(10_000));
        when(snap.getValuedAt()).thenReturn(VALUED);
        when(revRepo.snapshotAt(any())).thenReturn(List.of(snap));
    }

    private record Paid(UUID getRuleId, LocalDate getDate, BigDecimal getAmount)
            implements FinancialEventRepository.RulePayment {}

    private FinancialEventRepository.RulePayment payment(LocalDate date, String amount) {
        return new Paid(rule, date, new BigDecimal(amount));
    }
}
