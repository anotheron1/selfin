package ru.selfin.backend.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.selfin.backend.model.Account;
import ru.selfin.backend.model.BalanceCheckpoint;
import ru.selfin.backend.model.CapitalItem;
import ru.selfin.backend.model.EventKind;
import ru.selfin.backend.model.FinancialEvent;
import ru.selfin.backend.model.RecurringRule;
import ru.selfin.backend.model.enums.CapitalItemKind;
import ru.selfin.backend.model.enums.EventStatus;
import ru.selfin.backend.repository.BalanceCheckpointRepository;
import ru.selfin.backend.repository.CapitalItemRepository;
import ru.selfin.backend.repository.CapitalRevaluationRepository;
import ru.selfin.backend.repository.CapitalSnapshotProjection;
import ru.selfin.backend.repository.FactAggregateProjection;
import ru.selfin.backend.repository.FinancialEventRepository;
import ru.selfin.backend.repository.RecurringRuleRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Долг с привязанной бронью на дату (V45): какие платежи идут в тело. Через базу — {@code DebtPaymentLinkIT}. */
class CapitalServiceDebtTest {

    private static final LocalDate VALUED = LocalDate.of(2026, 10, 10);
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 5);

    private final CapitalItemRepository itemRepo = mock(CapitalItemRepository.class);
    private final CapitalRevaluationRepository revRepo = mock(CapitalRevaluationRepository.class);
    private final FinancialEventRepository eventRepo = mock(FinancialEventRepository.class);
    private final AccountBalanceService balances = mock(AccountBalanceService.class);
    private final Account main = Account.builder().id(UUID.randomUUID()).defaultAccount(true).build();
    private final CapitalService service = new CapitalService(itemRepo, revRepo,
            mock(BalanceCheckpointRepository.class), balances,
            Clock.fixed(TODAY.atStartOfDay(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault()),
            eventRepo, mock(RecurringRuleRepository.class));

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
    @DisplayName("V45: досрочка, записанная в день оценки, уже в ней — окно запроса от оценки другого долга её не вернёт в тело")
    void earlyRecordedUpToValuation_notAgain() {
        stubDebt("0");
        when(eventRepo.findRuleFactPayments(any(), any(), any())).thenReturn(List.of(
                new Paid(rule, LocalDate.of(2026, 11, 1), new BigDecimal("1000"), VALUED),
                new Paid(rule, LocalDate.of(2026, 11, 1), new BigDecimal("400"), VALUED.plusDays(1))));

        assertThat(service.linkedDebtsAt(TODAY).get(0).remaining()).isEqualByComparingTo("9600");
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

    // ── П2 (решение 82): бронь, снятая обновлением остатка основной, гасит тело, как её считает «Свободно» ──

    @Test
    @DisplayName("П2: бронь по день обновления включительно гасит тело без записи; после обновления её держит «Свободно»")
    void bookingUpToBalanceUpdate_paysPrincipal() {
        stubDebt("0");
        anchor(TODAY, LocalDate.of(2026, 12, 1));
        bookings(booking(LocalDate.of(2026, 11, 3), "400"),
                booking(LocalDate.of(2026, 12, 1), "600"),    // в день обновления — уже в числе из банка
                booking(LocalDate.of(2026, 12, 2), "900"));   // после обновления — ещё в резерве

        CapitalService.LinkedDebt d = service.linkedDebtsAt(TODAY).get(0);

        assertThat(d.paid()).containsOnlyKeys(YearMonth.of(2026, 11), YearMonth.of(2026, 12));
        assertThat(d.remaining()).isEqualByComparingTo("9000");
    }

    @Test
    @DisplayName("П2: бронь сегодня, остаток обновлён сегодня — её ещё держит ядро, тело не гасит")
    void bookingToday_updatedToday_notPaid() {
        stubDebt("0");
        anchor(TODAY, TODAY);
        bookings(booking(TODAY.minusDays(1), "400"), booking(TODAY, "600"));

        assertThat(service.linkedDebtsAt(TODAY).get(0).remaining()).isEqualByComparingTo("9600");
    }

    @Test
    @DisplayName("П2: точка впереди — сегодняшняя бронь не оплачена и в ней: её добавит ядро, иначе тело ушло бы дважды")
    void futurePoint_bookingToday_notPaid() {
        stubDebt("0");
        LocalDate ahead = TODAY.plusMonths(2);
        anchor(ahead, TODAY);
        bookings(booking(TODAY, "600"));

        assertThat(service.linkedDebtsAt(ahead).get(0).remaining()).isEqualByComparingTo("10000");
    }

    @Test
    @DisplayName("П2: прошлая точка — по обновлению на ту дату, а не по последнему; бронь дня самой точки — включительно")
    void pastPoint_usesUpdateOfThatDate() {
        stubDebt("0");
        LocalDate point = LocalDate.of(2026, 10, 31);
        anchor(TODAY, TODAY);
        anchor(point, point);
        bookings(booking(point, "300"), booking(LocalDate.of(2026, 11, 3), "400"));

        assertThat(service.linkedDebtsAt(point).get(0).remaining()).isEqualByComparingTo("9700");
        assertThat(service.linkedDebtsAt(TODAY).get(0).remaining()).isEqualByComparingTo("9300");
    }

    @Test
    @DisplayName("П2: запись позже прошлой точки — платёж стоит своей датой, в прошлой точке бронь не оплачена")
    void pastPoint_recordedLater_paidOnRecordDate() {
        stubDebt("0");
        LocalDate point = LocalDate.of(2026, 10, 31);
        anchor(TODAY, point);
        anchor(point, point);
        FinancialEvent plan = booking(LocalDate.of(2026, 10, 20), "400");
        bookings(plan);
        recorded(plan, "300");
        when(eventRepo.findRuleFactPayments(any(), any(), eq(TODAY)))
                .thenReturn(List.of(payment(LocalDate.of(2026, 11, 20), "300")));

        assertThat(service.linkedDebtsAt(point).get(0).remaining())
                .as("300 ушли 20 ноября, обновление закрыло только остаток брони").isEqualByComparingTo("9900");
        assertThat(service.linkedDebtsAt(TODAY).get(0).remaining()).isEqualByComparingTo("9600");
    }

    @Test
    @DisplayName("П2: записано меньше брони — в тело запись и остаток брони, вместе ровно бронь")
    void partiallyRecorded_remainderOnly() {
        stubDebt("0");
        anchor(TODAY, TODAY);
        FinancialEvent plan = booking(LocalDate.of(2026, 11, 3), "1000");
        bookings(plan);
        recorded(plan, "300");
        when(eventRepo.findRuleFactPayments(any(), any(), any()))
                .thenReturn(List.of(payment(LocalDate.of(2026, 11, 4), "300")));

        assertThat(service.linkedDebtsAt(TODAY).get(0).remaining()).isEqualByComparingTo("9000");
    }

    @Test
    @DisplayName("П2: факт на самой строке (старый PATCH) — платёж один, даже если строка осталась запланированной")
    void patchFactOnRow_notDoubled() {
        stubDebt("0");
        anchor(TODAY, TODAY);
        FinancialEvent plan = booking(LocalDate.of(2026, 11, 3), "1000");
        plan.setFactAmount(new BigDecimal("1000"));
        bookings(plan);
        when(eventRepo.findRulePlanPayments(any(), any(), any()))
                .thenReturn(List.of(payment(LocalDate.of(2026, 11, 3), "1000")));

        assertThat(service.linkedDebtsAt(TODAY).get(0).remaining()).isEqualByComparingTo("9000");
    }

    @Test
    @DisplayName("П2: бронь другой серии и бронь без серии долг не гасят")
    void otherSeriesAndSingles_ignored() {
        stubDebt("0");
        anchor(TODAY, TODAY);
        FinancialEvent other = booking(LocalDate.of(2026, 11, 3), "400");
        other.setRecurringRule(RecurringRule.builder().id(UUID.randomUUID()).build());
        FinancialEvent single = booking(LocalDate.of(2026, 11, 3), "500");
        single.setRecurringRule(null);
        bookings(other, single);

        assertThat(service.linkedDebtsAt(TODAY).get(0).remaining()).isEqualByComparingTo("10000");
        verify(eventRepo, never()).findFactAggregatesByPlanIds(any());   // и запроса о чужих бронях нет
    }

    @Test
    @DisplayName("П2: бронь по день оценки уже в ней — у каждого долга от своей оценки")
    void bookingUpToValuation_alreadyInIt() {
        LocalDate earlier = VALUED.minusDays(30);
        UUID second = UUID.randomUUID();
        stubDebt("0");
        List<CapitalItem> debts = List.of(itemRepo.findLinkedDebts().get(0), CapitalItem.builder().id(second)
                .kind(CapitalItemKind.LIABILITY).rate(BigDecimal.ZERO).paymentRuleId(rule).build());
        List<CapitalSnapshotProjection> snaps = List.of(snapshot(item, VALUED), snapshot(second, earlier));
        when(itemRepo.findLinkedDebts()).thenReturn(debts);
        when(revRepo.snapshotAt(any())).thenReturn(snaps);
        anchor(TODAY, TODAY);
        bookings(booking(earlier, "50"), booking(earlier.plusDays(1), "70"),
                booking(VALUED, "400"), booking(VALUED.plusDays(1), "600"));

        List<CapitalService.LinkedDebt> out = service.linkedDebtsAt(TODAY);

        assertThat(out.get(0).remaining()).isEqualByComparingTo("9400");
        assertThat(out.get(1).remaining()).isEqualByComparingTo("8930");
    }

    @Test
    @DisplayName("П2: остаток основной не обновляли или обновили не позже оценки — долг стоит, как раньше")
    void noUpdateAfterValuation_asBefore() {
        stubDebt("0");
        bookings(booking(LocalDate.of(2026, 11, 3), "400"));

        assertThat(service.linkedDebtsAt(TODAY).get(0).remaining()).as("не обновляли").isEqualByComparingTo("10000");
        anchor(TODAY, VALUED);
        assertThat(service.linkedDebtsAt(TODAY).get(0).remaining()).as("в день оценки").isEqualByComparingTo("10000");
    }

    /** Обновление остатка основной, последнее на дату {@code at}. */
    private void anchor(LocalDate at, LocalDate date) {
        when(balances.defaultAccount()).thenReturn(Optional.of(main));
        when(balances.anchorAt(main, at)).thenReturn(Optional.of(
                BalanceCheckpoint.builder().date(date).amount(BigDecimal.TEN).account(main).build()));
    }

    /** Брони плана. Даты отбирает, как запрос, — обе границы исключительно; остальной его отбор — в {@code DebtPaymentLinkIT}. */
    private void bookings(FinancialEvent... rows) {
        when(eventRepo.findOverdueMandatoryExpenses(any(), any())).thenAnswer(in -> Arrays.stream(rows)
                .filter(e -> e.getDate().isAfter(in.getArgument(0)) && e.getDate().isBefore(in.getArgument(1)))
                .toList());
    }

    private FinancialEvent booking(LocalDate date, String amount) {
        return FinancialEvent.builder().id(UUID.randomUUID()).date(date).eventKind(EventKind.PLAN)
                .status(EventStatus.PLANNED).plannedAmount(new BigDecimal(amount))
                .recurringRule(RecurringRule.builder().id(rule).build()).build();
    }

    private record Recorded(UUID getParentEventId, Long getCount, BigDecimal getTotalAmount)
            implements FactAggregateProjection {}

    /** Сколько по брони записано — всеми её записями, когда бы ни внесли. */
    private void recorded(FinancialEvent plan, String amount) {
        when(eventRepo.findFactAggregatesByPlanIds(any()))
                .thenReturn(List.of(new Recorded(plan.getId(), 1L, new BigDecimal(amount))));
    }

    private void stubDebt(String rate) {
        CapitalItem debt = CapitalItem.builder().id(item).kind(CapitalItemKind.LIABILITY)
                .rate(new BigDecimal(rate)).paymentRuleId(rule).build();
        when(itemRepo.findLinkedDebts()).thenReturn(List.of(debt));
        CapitalSnapshotProjection snap = snapshot(item, VALUED);
        when(revRepo.snapshotAt(any())).thenReturn(List.of(snap));
    }

    private static CapitalSnapshotProjection snapshot(UUID item, LocalDate valuedAt) {
        CapitalSnapshotProjection snap = mock(CapitalSnapshotProjection.class);
        when(snap.getItemId()).thenReturn(item);
        when(snap.getKind()).thenReturn(CapitalItemKind.LIABILITY);
        when(snap.getValue()).thenReturn(BigDecimal.valueOf(10_000));
        when(snap.getValuedAt()).thenReturn(valuedAt);
        return snap;
    }

    private record Paid(UUID getRuleId, LocalDate getDate, BigDecimal getAmount, LocalDate getRecordedOn)
            implements FinancialEventRepository.RulePayment {}

    private FinancialEventRepository.RulePayment payment(LocalDate date, String amount) {
        return new Paid(rule, date, new BigDecimal(amount), date);
    }
}
