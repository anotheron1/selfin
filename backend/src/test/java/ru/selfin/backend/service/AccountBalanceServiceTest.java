package ru.selfin.backend.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.selfin.backend.model.Account;
import ru.selfin.backend.model.BalanceCheckpoint;
import ru.selfin.backend.model.EventKind;
import ru.selfin.backend.model.FinancialEvent;
import ru.selfin.backend.model.FundAccountLink;
import ru.selfin.backend.model.FundTransaction;
import ru.selfin.backend.model.TargetFund;
import ru.selfin.backend.model.enums.AccountKind;
import ru.selfin.backend.model.enums.EventStatus;
import ru.selfin.backend.model.enums.EventType;
import ru.selfin.backend.model.enums.Priority;
import ru.selfin.backend.model.enums.WishlistStatus;
import ru.selfin.backend.repository.AccountRepository;
import ru.selfin.backend.repository.FundAccountLinkRepository;
import ru.selfin.backend.repository.FundTransactionRepository;
import ru.selfin.backend.repository.BalanceCheckpointRepository;
import ru.selfin.backend.repository.FinancialEventRepository;
import ru.selfin.backend.testsupport.AccountFixtures;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link AccountBalanceService} — единственное место правила «остаток счёта на дату»
 * (спека 2026-08-12-accounts-skeleton-design.md §4.1–§4.4). Моки репозиториев, образец
 * подхода — {@link BalanceCheckpointServiceTest}.
 */
class AccountBalanceServiceTest {

    private AccountRepository accountRepository;
    private BalanceCheckpointRepository checkpointRepository;
    private FinancialEventRepository eventRepository;
    private FundTransactionRepository fundTransactionRepository;
    private FundAccountLinkRepository linkRepository;
    private AccountBalanceService service;

    @BeforeEach
    void setUp() {
        accountRepository = mock(AccountRepository.class);
        checkpointRepository = mock(BalanceCheckpointRepository.class);
        eventRepository = mock(FinancialEventRepository.class);
        fundTransactionRepository = mock(FundTransactionRepository.class);
        linkRepository = mock(FundAccountLinkRepository.class);
        service = new AccountBalanceService(accountRepository, checkpointRepository, eventRepository, fundTransactionRepository, linkRepository);
    }

    // ── хелперы ──────────────────────────────────────────────────────────────

    private static BalanceCheckpoint anchor(Account account, LocalDate date, long amount) {
        return BalanceCheckpoint.builder()
                .id(UUID.randomUUID()).date(date).amount(BigDecimal.valueOf(amount))
                .account(account)
                .build();
    }

    /** Якорь с явным временем ВВОДА — для дня якоря решает оно, а не дата (ANO-82). */
    private static BalanceCheckpoint anchor(Account account, LocalDate date, long amount,
                                            LocalDateTime createdAt) {
        BalanceCheckpoint cp = anchor(account, date, amount);
        cp.setCreatedAt(createdAt);
        return cp;
    }

    private static FinancialEvent fact(LocalDate date, EventType type, long amount) {
        return FinancialEvent.builder()
                .id(UUID.randomUUID()).date(date).type(type)
                .eventKind(EventKind.FACT).factAmount(BigDecimal.valueOf(amount))
                .status(EventStatus.EXECUTED).priority(Priority.MEDIUM).deleted(false)
                .build();
    }

    /** Факт с явным временем ЗАПИСИ — см. {@link AnchorWindow}. */
    private static FinancialEvent fact(LocalDate date, EventType type, long amount,
                                       LocalDateTime createdAt) {
        FinancialEvent e = fact(date, type, amount);
        e.setCreatedAt(createdAt);
        return e;
    }

    private static FinancialEvent wishlistFact(LocalDate date, long amount) {
        FinancialEvent e = fact(date, EventType.EXPENSE, amount);
        e.setWishlistStatus(WishlistStatus.FIXED);
        return e;
    }

    /** PLAN без факта — planned, но ещё не исполнен; не должен считаться в balanceAt. */
    private static FinancialEvent planWithoutFact(LocalDate date, long plannedAmount) {
        return FinancialEvent.builder()
                .id(UUID.randomUUID()).date(date).type(EventType.EXPENSE)
                .eventKind(EventKind.PLAN).plannedAmount(BigDecimal.valueOf(plannedAmount))
                .status(EventStatus.PLANNED).priority(Priority.MEDIUM).deleted(false)
                .build();
    }

    // ── 1. balanceAt дефолтного счёта ───────────────────────────────────────

    @Test
    @DisplayName("balanceAt дефолтного счёта = якорь + знаковые факты строго после даты якоря, не позже t")
    void balanceAt_defaultAccount_addsSignedFactsStrictlyAfterAnchorUpToT() {
        Account defaultAccount = AccountFixtures.defaultAccount();
        LocalDate anchorDate = LocalDate.of(2026, 3, 8);
        LocalDate t = LocalDate.of(2026, 3, 10);
        BalanceCheckpoint cp = anchor(defaultAccount, anchorDate, 50_000);

        when(checkpointRepository.findLatestForAccountAt(defaultAccount.getId(), t))
                .thenReturn(Optional.of(cp));
        when(eventRepository.findAllByDeletedFalseAndDateBetween(anchorDate, t))
                .thenReturn(List.of(
                        fact(LocalDate.of(2026, 3, 9), EventType.EXPENSE, 3_000),
                        fact(t, EventType.INCOME, 8_000)
                ));

        BigDecimal balance = service.balanceAt(defaultAccount, t);

        // 50 000 − 3 000 + 8 000 = 55 000
        assertThat(balance).isEqualByComparingTo(BigDecimal.valueOf(55_000));
    }

    @Test
    @DisplayName("ANO-82: факт дня якоря, записанный после сверки, входит в остаток")
    void factOnAnchorDay_recordedAfter_entersBalance() {
        Account defaultAccount = AccountFixtures.defaultAccount();
        LocalDate day = LocalDate.of(2026, 9, 5);
        BalanceCheckpoint cp = anchor(defaultAccount, day, 50_000,
                LocalDateTime.of(2026, 9, 5, 10, 0));
        FinancialEvent late = fact(day, EventType.EXPENSE, 3_000,
                LocalDateTime.of(2026, 9, 5, 18, 0));

        when(checkpointRepository.findLatestForAccountAt(defaultAccount.getId(), day))
                .thenReturn(Optional.of(cp));
        when(eventRepository.findAllByDeletedFalseAndDateBetween(day, day))
                .thenReturn(List.of(late));

        assertThat(service.balanceAt(defaultAccount, day))
                .as("трата записана после сверки — в банковское число попасть не могла")
                .isEqualByComparingTo(BigDecimal.valueOf(47_000));
    }

    @Test
    @DisplayName("ANO-28: факт дня якоря, записанный до сверки, в остаток НЕ входит")
    void factOnAnchorDay_recordedBefore_staysOut() {
        Account defaultAccount = AccountFixtures.defaultAccount();
        LocalDate day = LocalDate.of(2026, 9, 5);
        BalanceCheckpoint cp = anchor(defaultAccount, day, 50_000,
                LocalDateTime.of(2026, 9, 5, 10, 0));
        FinancialEvent early = fact(day, EventType.EXPENSE, 3_000,
                LocalDateTime.of(2026, 9, 5, 9, 0));

        when(checkpointRepository.findLatestForAccountAt(defaultAccount.getId(), day))
                .thenReturn(Optional.of(cp));
        when(eventRepository.findAllByDeletedFalseAndDateBetween(day, day))
                .thenReturn(List.of(early));

        assertThat(service.balanceAt(defaultAccount, day))
                .as("защита от задвоения обязана уцелеть")
                .isEqualByComparingTo(BigDecimal.valueOf(50_000));
    }

    // ── 2. balanceAt не дефолтного счёта ────────────────────────────────────

    @Test
    @DisplayName("balanceAt НЕ дефолтного счёта = якорь без фактов — известное ограничение §6")
    void balanceAt_nonDefaultAccount_ignoresFacts() {
        Account other = AccountFixtures.account(AccountKind.DEBIT, true).build();
        LocalDate anchorDate = LocalDate.of(2026, 3, 8);
        LocalDate t = LocalDate.of(2026, 3, 20);
        BalanceCheckpoint cp = anchor(other, anchorDate, 20_000);

        when(checkpointRepository.findLatestForAccountAt(other.getId(), t))
                .thenReturn(Optional.of(cp));

        BigDecimal balance = service.balanceAt(other, t);

        assertThat(balance).isEqualByComparingTo(BigDecimal.valueOf(20_000));
        // Не-дефолтные счета факты вообще не запрашивают — деньги двигаются только чекпоинтами.
        verifyNoInteractions(eventRepository);
    }

    // ── 3. balanceAt счёта без чекпоинта ─────────────────────────────────────

    @Test
    @DisplayName("balanceAt счёта без чекпоинта = ноль")
    void balanceAt_noCheckpoint_returnsZero() {
        Account other = AccountFixtures.account(AccountKind.DEBIT, true).build();
        LocalDate t = LocalDate.of(2026, 3, 20);
        when(checkpointRepository.findLatestForAccountAt(other.getId(), t)).thenReturn(Optional.empty());

        BigDecimal balance = service.balanceAt(other, t);

        assertThat(balance).isEqualByComparingTo(BigDecimal.ZERO);
    }

    // ── правило отбора фактов (отдельно) ────────────────────────────────────

    @Test
    @DisplayName("Отбор фактов: якорный день до сверки исключён, хотелка исключена, событие без факта исключено")
    void balanceAt_defaultAccount_factSelectionRuleMatchesPocketEngine() {
        Account defaultAccount = AccountFixtures.defaultAccount();
        LocalDate anchorDate = LocalDate.of(2026, 3, 8);
        LocalDate t = LocalDate.of(2026, 3, 15);
        BalanceCheckpoint cp = anchor(defaultAccount, anchorDate, 10_000,
                LocalDateTime.of(2026, 3, 8, 10, 0));

        when(checkpointRepository.findLatestForAccountAt(defaultAccount.getId(), t))
                .thenReturn(Optional.of(cp));
        // Все события ниже возвращает МОК findAllByDeletedFalseAndDateBetween(...) — этот метод
        // уже исключает deleted=true по имени запроса (см. FinancialEventRepository), поэтому
        // удалённые здесь отдельно не моделируем: их и не может там оказаться.
        //
        // ANO-82 сменила контракт первой строки: день якоря исключается не «потому что день
        // якоря», а потому что трата записана ДО сверки — она уже сидела в числе из банка.
        // Время записи проставлено явно; полагаться на now() здесь нельзя, иначе тест
        // проверял бы порядок конструирования объектов, а не правило.
        when(eventRepository.findAllByDeletedFalseAndDateBetween(anchorDate, t))
                .thenReturn(List.of(
                        fact(anchorDate, EventType.EXPENSE, 999_999,
                                LocalDateTime.of(2026, 3, 8, 9, 0)),       // день якоря, до сверки — исключается
                        wishlistFact(LocalDate.of(2026, 3, 9), 777_777),   // хотелка — исключается
                        planWithoutFact(LocalDate.of(2026, 3, 10), 555_555), // без факта — исключается
                        fact(LocalDate.of(2026, 3, 11), EventType.EXPENSE, 1_000) // единственный, что считается
                ));

        BigDecimal balance = service.balanceAt(defaultAccount, t);

        assertThat(balance).isEqualByComparingTo(BigDecimal.valueOf(9_000)); // 10 000 − 1 000
    }

    // ── 4. freeMoneyAt ───────────────────────────────────────────────────────

    @Test
    @DisplayName("freeMoneyAt: полная сумма свободных денег, ВКЛЮЧАЯ дефолтный счёт; "
            + "конверт без слежения, кредитка и вклад не участвуют (ANO-9 Task 2.3, для CapitalService)")
    void freeMoneyAt_includesDefault_excludesEnvelopeCreditAndDeposit() {
        LocalDate t = LocalDate.of(2026, 3, 20);

        Account defaultAccount = AccountFixtures.defaultAccount(); // считается (в отличие от otherFreeMoneyAt)
        Account otherTracked = AccountFixtures.account(AccountKind.DEBIT, true).build(); // считается
        Account envelope = AccountFixtures.account(AccountKind.DEBIT, false).build(); // не считается
        Account credit = AccountFixtures.account(AccountKind.CREDIT, true).build(); // не считается
        Account deposit = AccountFixtures.account(AccountKind.DEPOSIT, true).build(); // не считается

        when(accountRepository.findAllByDeletedFalseOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(defaultAccount, otherTracked, envelope, credit, deposit));
        when(eventRepository.findAllByDeletedFalseAndDateBetween(any(), any())).thenReturn(List.of());
        // ВАЖНО: у ВСЕХ пяти счетов — ненулевой якорь, включая три, которые тест исключает.
        // Без этого тест зеленеет и с вырезанным фильтром countsAsFreeMoney: незастабленный
        // findLatestForAccountAt тихо отдаёт Optional.empty(), balanceAt — ноль, и «исключённый»
        // счёт вносит ноль вне зависимости от того, работает фильтр или нет (найдено ревью
        // мутацией, ANO-9 Task 2.1). Суммы разные и не равны 520 000 — любая утечка любого из
        // трёх счетов в сумму сдвинет итог и провалит assertEquals ниже.
        when(checkpointRepository.findLatestForAccountAt(defaultAccount.getId(), t))
                .thenReturn(Optional.of(anchor(defaultAccount, LocalDate.of(2026, 3, 1), 500_000)));
        when(checkpointRepository.findLatestForAccountAt(otherTracked.getId(), t))
                .thenReturn(Optional.of(anchor(otherTracked, LocalDate.of(2026, 3, 1), 20_000)));
        when(checkpointRepository.findLatestForAccountAt(envelope.getId(), t))
                .thenReturn(Optional.of(anchor(envelope, LocalDate.of(2026, 3, 1), 250_000)));
        when(checkpointRepository.findLatestForAccountAt(credit.getId(), t))
                .thenReturn(Optional.of(anchor(credit, LocalDate.of(2026, 3, 1), 125_000)));
        when(checkpointRepository.findLatestForAccountAt(deposit.getId(), t))
                .thenReturn(Optional.of(anchor(deposit, LocalDate.of(2026, 3, 1), 62_500)));

        BigDecimal result = service.freeMoneyAt(t);

        // 500 000 (дефолтный, без фактов после якоря) + 20 000 (прочий отслеживаемый) = 520 000
        assertThat(result).isEqualByComparingTo(BigDecimal.valueOf(520_000));
    }

    // ── 5. semiLiquidAt ──────────────────────────────────────────────────────

    @Test
    @DisplayName("semiLiquidAt = сумма вкладов")
    void semiLiquidAt_sumsDepositBalances() {
        LocalDate t = LocalDate.of(2026, 3, 20);

        Account deposit1 = AccountFixtures.account(AccountKind.DEPOSIT, true).build();
        Account deposit2 = AccountFixtures.account(AccountKind.DEPOSIT, true).build();
        Account debit = AccountFixtures.account(AccountKind.DEBIT, true).build(); // не считается

        when(accountRepository.findAllByDeletedFalseOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(deposit1, deposit2, debit));
        when(checkpointRepository.findLatestForAccountAt(deposit1.getId(), t))
                .thenReturn(Optional.of(anchor(deposit1, LocalDate.of(2026, 1, 1), 100_000)));
        when(checkpointRepository.findLatestForAccountAt(deposit2.getId(), t))
                .thenReturn(Optional.of(anchor(deposit2, LocalDate.of(2026, 1, 1), 50_000)));
        // Ненулевой якорь и у debit (не считается): та же причина, что в тесте выше — иначе
        // сломанный isSemiLiquid-фильтр остался бы незамеченным, потому что незастабленный
        // счёт и так даёт ноль (ANO-9 Task 2.1, мутационная проверка).
        when(checkpointRepository.findLatestForAccountAt(debit.getId(), t))
                .thenReturn(Optional.of(anchor(debit, LocalDate.of(2026, 1, 1), 777_000)));

        BigDecimal result = service.semiLiquidAt(t);

        assertThat(result).isEqualByComparingTo(BigDecimal.valueOf(150_000));
    }

    // ── 6. резерв возврата к планке (§4.2) — теперь только через snapshot(), публичного
    //      creditRestoreReserveAt больше нет (был без вызывающих в production, убран
    //      ANO-9 Task 2.3: единственный потребитель этого расчёта — PocketInputAssembler
    //      через snapshot()) ──────────────────────────────────────────────────

    @Test
    @DisplayName("snapshot().creditRestoreReserve() = сумма max(0, планка − доступно) по кредиткам с планкой; счета не-CREDIT не участвуют")
    void snapshotCreditRestoreReserve_sumsMaxZeroFloorMinusAvailable() {
        LocalDate t = LocalDate.of(2026, 3, 20);
        Account credit = AccountFixtures.account(AccountKind.CREDIT, true)
                .availableFloor(BigDecimal.valueOf(150_000)).creditLimit(BigDecimal.valueOf(200_000)).build();
        // Не-CREDIT счёт в том же списке — С НЕНУЛЕВЫМ availableFloor и ненулевым якорем,
        // иначе `if (target == null) continue;` вывел бы его из суммы независимо от того,
        // работает ли фильтр `kind == CREDIT`, и мутация этого фильтра осталась бы незамеченной
        // (та же ловушка, что в тестах freeMoneyAt/semiLiquidAt — see ANO-9 Task 2.1).
        // Реальный DEBIT-счёт так не заполняется (валидация в Task 3.1), это моделирует именно
        // «что если бы фильтр по kind пропустил этот объект».
        Account debit = AccountFixtures.account(AccountKind.DEBIT, true)
                .availableFloor(BigDecimal.valueOf(500_000)).build();

        when(accountRepository.findAllByDeletedFalseOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(credit, debit));
        when(checkpointRepository.findLatestForAccountAt(credit.getId(), t))
                .thenReturn(Optional.of(anchor(credit, LocalDate.of(2026, 3, 1), 100_000)));
        when(checkpointRepository.findLatestForAccountAt(debit.getId(), t))
                .thenReturn(Optional.of(anchor(debit, LocalDate.of(2026, 3, 1), 100_000)));
        when(eventRepository.findAllByDeletedFalseAndDateBetween(any(), any())).thenReturn(List.of());

        BigDecimal reserve = service.snapshot(t, null).creditRestoreReserve();

        // max(0, 150 000 − 100 000) = 50 000; debit (даже с планкой 500 000 − 100 000 = 400 000
        // потенциального «резерва») не участвует вообще, потому что не CREDIT
        assertThat(reserve).isEqualByComparingTo(BigDecimal.valueOf(50_000));
    }

    @Test
    @DisplayName("snapshot().creditRestoreReserve(): кредитка без планки в резерв не входит (даёт ноль)")
    void snapshotCreditRestoreReserve_creditWithoutFloor_givesZero() {
        LocalDate t = LocalDate.of(2026, 3, 20);
        Account credit = AccountFixtures.account(AccountKind.CREDIT, true)
                .creditLimit(BigDecimal.valueOf(200_000)).build(); // availableFloor не задан

        when(accountRepository.findAllByDeletedFalseOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(credit));

        BigDecimal reserve = service.snapshot(t, null).creditRestoreReserve();

        assertThat(reserve).isEqualByComparingTo(BigDecimal.ZERO);
        // Без планки счёт даже не пытается узнать остаток — сравнивать не с чем.
        verifyNoInteractions(checkpointRepository);
    }

    @Test
    @DisplayName("snapshot().creditRestoreReserve(): доступно выше планки даёт ноль резерва")
    void snapshotCreditRestoreReserve_availableAboveFloor_givesZero() {
        LocalDate t = LocalDate.of(2026, 3, 20);
        Account credit = AccountFixtures.account(AccountKind.CREDIT, true)
                .availableFloor(BigDecimal.valueOf(100_000)).creditLimit(BigDecimal.valueOf(200_000)).build();

        when(accountRepository.findAllByDeletedFalseOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(credit));
        when(checkpointRepository.findLatestForAccountAt(credit.getId(), t))
                .thenReturn(Optional.of(anchor(credit, LocalDate.of(2026, 3, 1), 160_000)));

        BigDecimal reserve = service.snapshot(t, null).creditRestoreReserve();

        // max(0, 100 000 − 160 000) = 0
        assertThat(reserve).isEqualByComparingTo(BigDecimal.ZERO);
    }

    // ── 7. creditDebtAt ──────────────────────────────────────────────────────

    @Test
    @DisplayName("creditDebtAt = сумма max(0, лимит − доступно); счета не-CREDIT не участвуют")
    void creditDebtAt_sumsMaxZeroLimitMinusAvailable() {
        LocalDate t = LocalDate.of(2026, 3, 20);
        Account credit = AccountFixtures.account(AccountKind.CREDIT, true)
                .creditLimit(BigDecimal.valueOf(200_000)).build();
        // Тот же приём, что в creditRestoreReserveAt: не-CREDIT счёт с ненулевым creditLimit
        // и ненулевым якорем — ловит мутацию фильтра `kind == CREDIT` независимо от
        // null-guard'а на level.apply(a).
        Account deposit = AccountFixtures.account(AccountKind.DEPOSIT, true)
                .creditLimit(BigDecimal.valueOf(300_000)).build();

        when(accountRepository.findAllByDeletedFalseOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(credit, deposit));
        when(checkpointRepository.findLatestForAccountAt(credit.getId(), t))
                .thenReturn(Optional.of(anchor(credit, LocalDate.of(2026, 3, 1), 62_000)));
        when(checkpointRepository.findLatestForAccountAt(deposit.getId(), t))
                .thenReturn(Optional.of(anchor(deposit, LocalDate.of(2026, 3, 1), 50_000)));

        BigDecimal debt = service.creditDebtAt(t);

        // max(0, 200 000 − 62 000) = 138 000; deposit не участвует вообще
        assertThat(debt).isEqualByComparingTo(BigDecimal.valueOf(138_000));
    }

    @Test
    @DisplayName("creditDebtAt: кредитка без чекпоинта молчит, а не считает ноль долгом")
    void creditDebtAt_noCheckpoint_isSkippedNotZero() {
        LocalDate t = LocalDate.of(2026, 3, 20);
        Account creditWithoutCheckpoint = AccountFixtures.account(AccountKind.CREDIT, true)
                .creditLimit(BigDecimal.valueOf(200_000)).build();
        Account creditWithCheckpoint = AccountFixtures.account(AccountKind.CREDIT, true)
                .creditLimit(BigDecimal.valueOf(100_000)).build();

        when(accountRepository.findAllByDeletedFalseOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(creditWithoutCheckpoint, creditWithCheckpoint));
        when(checkpointRepository.findLatestForAccountAt(creditWithoutCheckpoint.getId(), t))
                .thenReturn(Optional.empty());
        when(checkpointRepository.findLatestForAccountAt(creditWithCheckpoint.getId(), t))
                .thenReturn(Optional.of(anchor(creditWithCheckpoint, LocalDate.of(2026, 3, 1), 40_000)));

        BigDecimal debt = service.creditDebtAt(t);

        // Молчащая кредитка не добавляет 200 000 (лимит) как долг — только вторая: 100 000 − 40 000 = 60 000
        assertThat(debt).isEqualByComparingTo(BigDecimal.valueOf(60_000));
    }

    // ── 8. snapshot (ANO-9 Task 2.2) ─────────────────────────────────────────

    @Test
    @DisplayName("snapshot: три суммы за один проход (прочие свободные счета, резерв возврата, полу-ликвид)")
    void snapshot_matchesIndividualMethods_whenExcludingDefault() {
        LocalDate t = LocalDate.of(2026, 3, 20);
        Account defaultAccount = AccountFixtures.defaultAccount();
        Account otherTracked = AccountFixtures.account(AccountKind.DEBIT, true).build();
        Account deposit = AccountFixtures.account(AccountKind.DEPOSIT, true).build();
        Account credit = AccountFixtures.account(AccountKind.CREDIT, true)
                .availableFloor(BigDecimal.valueOf(150_000)).creditLimit(BigDecimal.valueOf(200_000)).build();

        when(accountRepository.findAllByDeletedFalseOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(defaultAccount, otherTracked, deposit, credit));
        when(checkpointRepository.findLatestForAccountAt(defaultAccount.getId(), t))
                .thenReturn(Optional.of(anchor(defaultAccount, LocalDate.of(2026, 3, 1), 500_000)));
        when(checkpointRepository.findLatestForAccountAt(otherTracked.getId(), t))
                .thenReturn(Optional.of(anchor(otherTracked, LocalDate.of(2026, 3, 1), 20_000)));
        when(checkpointRepository.findLatestForAccountAt(deposit.getId(), t))
                .thenReturn(Optional.of(anchor(deposit, LocalDate.of(2026, 3, 1), 150_000)));
        when(checkpointRepository.findLatestForAccountAt(credit.getId(), t))
                .thenReturn(Optional.of(anchor(credit, LocalDate.of(2026, 3, 1), 100_000)));

        AccountBalanceService.Snapshot snapshot = service.snapshot(t, defaultAccount.getId());

        assertThat(snapshot.otherAccountsBalance()).isEqualByComparingTo(BigDecimal.valueOf(20_000));
        assertThat(snapshot.semiLiquidBalance()).isEqualByComparingTo(BigDecimal.valueOf(150_000));
        assertThat(snapshot.creditRestoreReserve()).isEqualByComparingTo(BigDecimal.valueOf(50_000));
    }

    @Test
    @DisplayName("snapshot: excludedAccountId исключает КОНКРЕТНЫЙ счёт, а не «дефолтный» по флагу "
            + "— закрывает дыру двойного счёта (Task 2.1 «Поправки после ревью», п.2)")
    void snapshot_excludesGivenAccountRegardlessOfDefaultFlag() {
        LocalDate t = LocalDate.of(2026, 3, 20);
        // Вырожденное состояние: ни один счёт не дефолтный (например, дефолтного нет вовсе,
        // а якорь currentBalance движка достался этому счёту через legacy-запрос без учёта
        // счёта — см. PocketInputAssembler). Если бы snapshot исключал по isDefaultAccount(),
        // anchorAccount попал бы в сумму И как currentBalance, И здесь — задвоение.
        Account anchorAccount = AccountFixtures.account(AccountKind.DEBIT, true).build();
        Account otherTracked = AccountFixtures.account(AccountKind.DEBIT, true).build();

        when(accountRepository.findAllByDeletedFalseOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(anchorAccount, otherTracked));
        when(checkpointRepository.findLatestForAccountAt(anchorAccount.getId(), t))
                .thenReturn(Optional.of(anchor(anchorAccount, LocalDate.of(2026, 3, 1), 500_000)));
        when(checkpointRepository.findLatestForAccountAt(otherTracked.getId(), t))
                .thenReturn(Optional.of(anchor(otherTracked, LocalDate.of(2026, 3, 1), 20_000)));

        AccountBalanceService.Snapshot snapshot = service.snapshot(t, anchorAccount.getId());

        // Исключён anchorAccount (по id, не по isDefault — у него флага и нет): в сумме
        // только otherTracked. Ошибочная реализация «исключать isDefault» дала бы 520 000.
        assertThat(snapshot.otherAccountsBalance()).isEqualByComparingTo(BigDecimal.valueOf(20_000));
    }

    @Test
    @DisplayName("snapshot: excludedAccountId == null не исключает никого (легитимно — якоря вообще нет)")
    void snapshot_nullExcludedId_excludesNobody() {
        LocalDate t = LocalDate.of(2026, 3, 20);
        Account a = AccountFixtures.account(AccountKind.DEBIT, true).build();
        Account b = AccountFixtures.account(AccountKind.DEBIT, true).build();

        when(accountRepository.findAllByDeletedFalseOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(a, b));
        when(checkpointRepository.findLatestForAccountAt(a.getId(), t))
                .thenReturn(Optional.of(anchor(a, LocalDate.of(2026, 3, 1), 30_000)));
        when(checkpointRepository.findLatestForAccountAt(b.getId(), t))
                .thenReturn(Optional.of(anchor(b, LocalDate.of(2026, 3, 1), 20_000)));

        AccountBalanceService.Snapshot snapshot = service.snapshot(t, null);

        assertThat(snapshot.otherAccountsBalance()).isEqualByComparingTo(BigDecimal.valueOf(50_000));
    }

    // ── 6. основания для мнения об остатке (ANO-157) ────────────────────────

    @Test
    @DisplayName("ANO-157: ни якоря, ни фактов — оснований нет")
    void knowsFreeMoneyAt_nothingEntered_isFalse() {
        when(accountRepository.findAllByDeletedFalseOrderBySortOrderAscNameAsc())
                .thenReturn(List.of());
        when(eventRepository
                .existsByDeletedFalseAndFactAmountNotNullAndWishlistStatusIsNullAndDateLessThanEqual(any()))
                .thenReturn(false);

        assertThat(service.knowsFreeMoneyAt(LocalDate.of(2026, 3, 10)))
                .as("ноль здесь значит «мы не знаем», а не «у вас ничего нет»")
                .isFalse();
    }

    @Test
    @DisplayName("ANO-157: якорь на НОЛЬ — это знание, основание есть")
    void knowsFreeMoneyAt_zeroAnchor_isTrue() {
        Account defaultAccount = AccountFixtures.defaultAccount();
        LocalDate t = LocalDate.of(2026, 3, 10);
        when(accountRepository.findAllByDeletedFalseOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(defaultAccount));
        when(checkpointRepository.findLatestForAccountAt(defaultAccount.getId(), t))
                .thenReturn(Optional.of(anchor(defaultAccount, t, 0)));

        assertThat(service.knowsFreeMoneyAt(t))
                .as("человек сам сказал, что на счёте ноль — это основание, а не пустота")
                .isTrue();
    }

    @Test
    @DisplayName("ANO-157: якоря нет, но факты есть — основание есть (фолбэк ANO-28)")
    void knowsFreeMoneyAt_factsWithoutAnchor_isTrue() {
        LocalDate t = LocalDate.of(2026, 3, 10);
        when(accountRepository.findAllByDeletedFalseOrderBySortOrderAscNameAsc())
                .thenReturn(List.of());
        when(eventRepository
                .existsByDeletedFalseAndFactAmountNotNullAndWishlistStatusIsNullAndDateLessThanEqual(t))
                .thenReturn(true);

        assertThat(service.knowsFreeMoneyAt(t))
                .as("noAnchorFallbackAt существует ровно для этого случая")
                .isTrue();
    }

    @Test
    @DisplayName("ANO-157: счёт без свободных денег основанием не считается")
    void knowsFreeMoneyAt_nonFreeMoneyAccount_isFalse() {
        Account deposit = AccountFixtures.account(AccountKind.DEPOSIT, true).build();
        LocalDate t = LocalDate.of(2026, 3, 10);
        when(accountRepository.findAllByDeletedFalseOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(deposit));
        when(eventRepository
                .existsByDeletedFalseAndFactAmountNotNullAndWishlistStatusIsNullAndDateLessThanEqual(t))
                .thenReturn(false);

        assertThat(service.knowsFreeMoneyAt(t))
                .as("вклад не даёт свободных денег — по нему о них судить нельзя")
                .isFalse();
        verifyNoInteractions(checkpointRepository);
    }

    // ── Р10-А: копилка без счёта — доля основной карты (ANO-212) ─────────────

    @Test
    @DisplayName("Р10-А: перевод в копилку без счёта остаток основной карты не двигает")
    void transferToEnvelope_leavesDefaultAccountBalance() {
        Account defaultAccount = AccountFixtures.defaultAccount();
        LocalDate anchorDate = LocalDate.of(2026, 10, 1);
        LocalDate t = LocalDate.of(2026, 10, 5);
        when(checkpointRepository.findLatestForAccountAt(defaultAccount.getId(), t))
                .thenReturn(Optional.of(anchor(defaultAccount, anchorDate, 54_900)));
        when(eventRepository.findAllByDeletedFalseAndDateBetween(anchorDate, t))
                .thenReturn(List.of(
                        fact(LocalDate.of(2026, 10, 2), EventType.FUND_TRANSFER, 10_000),
                        fact(LocalDate.of(2026, 10, 3), EventType.EXPENSE, 3_000)));

        assertThat(service.balanceAt(defaultAccount, t))
                .as("деньги копилки остаются на карте — банк их видит, и сверка не задваивает")
                .isEqualByComparingTo(BigDecimal.valueOf(51_900));
    }

    @Test
    @DisplayName("Р10-А: без сверки перевод в копилку тоже не двигает остаток (фолбэк ANO-28)")
    void noAnchorFallback_ignoresTransferToEnvelope() {
        Account defaultAccount = AccountFixtures.defaultAccount();
        LocalDate t = LocalDate.of(2026, 10, 5);
        when(accountRepository.findByDefaultAccountTrueAndDeletedFalse())
                .thenReturn(Optional.of(defaultAccount));
        when(checkpointRepository.findLatestForAccountAt(defaultAccount.getId(), t))
                .thenReturn(Optional.empty());
        when(eventRepository.findAllByDeletedFalseAndDateBetween(any(), any()))
                .thenReturn(List.of(
                        fact(LocalDate.of(2026, 10, 1), EventType.INCOME, 90_000),
                        fact(LocalDate.of(2026, 10, 2), EventType.FUND_TRANSFER, 10_000)));

        assertThat(service.noAnchorFallbackAt(t)).isEqualByComparingTo(BigDecimal.valueOf(90_000));
    }

    // ── ANO-117: то же правило над строками, прочитанными один раз. На случайной истории — BalanceHistoryIT ──

    @Test
    @DisplayName("ANO-117: history() — на каждую дату свой последний остаток и записи по эту дату включительно")
    void history_boundariesPerDate() {
        Account main = AccountFixtures.defaultAccount();
        Account deposit = AccountFixtures.account(AccountKind.DEPOSIT, true).build();
        Account credit = AccountFixtures.account(AccountKind.CREDIT, true).creditLimit(BigDecimal.valueOf(300_000)).build();
        TargetFund trip = TargetFund.builder().id(UUID.randomUUID()).build();     // с 5 марта — на вкладе
        TargetFund gift = TargetFund.builder().id(UUID.randomUUID()).build();     // конверт
        TargetFund back = TargetFund.builder().id(UUID.randomUUID()).build();     // со 2 по 5 марта на вкладе, дальше конверт
        TargetFund home = TargetFund.builder().id(UUID.randomUUID()).build();     // на самой основной карте
        when(accountRepository.findAllByDeletedFalseOrderBySortOrderAscNameAsc()).thenReturn(List.of(main, deposit, credit));
        when(checkpointRepository.findAllByOrderByDateDesc()).thenReturn(List.of(
                anchor(main, day(8), 50_000, day(8).atTime(12, 0)), anchor(main, day(8), 40_000, day(8).atTime(9, 0)), anchor(main, day(1), 10_000, day(1).atTime(12, 0)),
                anchor(deposit, day(1), 100_000), anchor(credit, day(4), 280_000)));
        when(linkRepository.findAll()).thenReturn(List.of(
                FundAccountLink.builder().fundId(trip.getId()).accountId(deposit.getId()).linkedFrom(day(5)).build(),
                FundAccountLink.builder().fundId(back.getId()).accountId(deposit.getId()).linkedFrom(day(2)).linkedTo(day(6)).build(),
                FundAccountLink.builder().fundId(home.getId()).accountId(main.getId()).linkedFrom(day(1)).build()));
        when(eventRepository.findAllByDeletedFalseAndFactAmountNotNullAndDateNotNull()).thenReturn(List.of(
                fact(LocalDate.of(2026, 2, 10), EventType.INCOME, 5_000),
                fact(day(1), EventType.INCOME, 7, day(1).atTime(9, 0)),     // записано до остатка — уже в нём
                fact(day(8), EventType.INCOME, 11, day(8).atTime(20, 0)),   // записано после остатка — в него не вошло
                fact(day(7), EventType.EXPENSE, 1_000), fact(day(9), EventType.EXPENSE, 3_000), fact(day(10), EventType.INCOME, 500),
                transfer(day(3), trip, 200), transfer(day(9), trip, 2_000), transfer(day(9), gift, 700),
                transfer(day(9), home, 300), spentOn(day(9), trip, 60)));
        when(fundTransactionRepository.findAllByDeletedFalse()).thenReturn(List.of(
                move(day(3), trip, 200), move(day(3), back, 40), move(day(9), trip, 2_000), move(day(9), gift, 700), move(day(10), gift, 90)));

        AccountBalanceService history = service.history();

        assertThat(history.accountsBalanceAt(day(7))).as("остаток от 1-го минус запись 7-го").isEqualByComparingTo("9000");
        assertThat(history.accountsBalanceAt(day(8))).as("из двух остатков за день — последний").isEqualByComparingTo("50011");
        assertThat(history.accountsBalanceAt(day(9))).as("перевод на вклад ушёл с карты, в конверт — нет")
                .isEqualByComparingTo("44951");             // 50 011 − 3 000 − 2 000 − 60
        assertThat(history.accountsBalanceAt(day(10))).as("запись дня точки внутри").isEqualByComparingTo("45451");
        assertThat(history.semiLiquidAt(day(8))).isEqualByComparingTo("100000");
        assertThat(history.semiLiquidAt(day(9))).as("на вклад пришёл только перевод").isEqualByComparingTo("102000");
        assertThat(history.creditDebtAt(day(3))).as("остатка ещё нет — карта молчит").isEqualByComparingTo("0");
        assertThat(history.creditDebtAt(day(4))).isEqualByComparingTo("20000");
        assertThat(history.envelopesAt(day(4))).as("до переезда — конверт").isEqualByComparingTo("200");
        assertThat(history.envelopesAt(day(9))).as("копилка на вкладе — не в счёт, как и взнос, сделанный на вкладе до отвязки")
                .isEqualByComparingTo("700");
        assertThat(history.envelopesAt(day(10))).isEqualByComparingTo("790");
        assertThat(history.accountsBalanceAt(LocalDate.of(2026, 2, 28))).as("остатков ещё не было — записи с нуля")
                .isEqualByComparingTo("5000");
        verify(eventRepository).findAllByDeletedFalseAndFactAmountNotNullAndDateNotNull();
        verifyNoMoreInteractions(eventRepository);
    }

    private static LocalDate day(int d) {
        return LocalDate.of(2026, 3, d);
    }

    private static FinancialEvent transfer(LocalDate date, TargetFund fund, long amount) {
        FinancialEvent e = fact(date, EventType.FUND_TRANSFER, amount);
        e.setTargetFundId(fund.getId());
        return e;
    }

    /** Трата на цель: копилка указана, но это не перевод — на её счёт ничего не приходит. */
    private static FinancialEvent spentOn(LocalDate date, TargetFund fund, long amount) {
        FinancialEvent e = transfer(date, fund, amount);
        e.setType(EventType.EXPENSE);
        return e;
    }

    private static FundTransaction move(LocalDate date, TargetFund fund, long amount) {
        return FundTransaction.builder().fund(fund).amount(BigDecimal.valueOf(amount)).transactionDate(date).build();
    }
}
