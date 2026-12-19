package ru.selfin.backend.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.selfin.backend.dto.TargetFundCreateDto;
import ru.selfin.backend.dto.TargetFundDto;
import ru.selfin.backend.model.Account;
import ru.selfin.backend.model.BalanceCheckpoint;
import ru.selfin.backend.model.FundTransaction;
import ru.selfin.backend.model.TargetFund;
import ru.selfin.backend.model.enums.AccountKind;
import ru.selfin.backend.dto.wishlist.FundWishlistParamsDto;
import ru.selfin.backend.model.enums.FundPurchaseType;
import ru.selfin.backend.model.enums.FundStatus;
import ru.selfin.backend.model.enums.WishlistStatus;
import ru.selfin.backend.repository.AccountRepository;
import ru.selfin.backend.repository.BalanceCheckpointRepository;
import ru.selfin.backend.repository.CategoryRepository;
import ru.selfin.backend.repository.FinancialEventRepository;
import ru.selfin.backend.repository.FundAccountLinkRepository;
import ru.selfin.backend.repository.FundTransactionRepository;
import ru.selfin.backend.repository.TargetFundRepository;
import ru.selfin.backend.testsupport.AccountFixtures;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Копилка, лежащая на реальном счёте (спека §3.3, план Task 3.4).
 *
 * <p>Два режима копилки. Без {@code accountId} — виртуальный конверт, как раньше: своё поле
 * {@code currentBalance}, пополняется переводом. С {@code accountId} — цель и дата поверх
 * чужого остатка: собственный баланс перестаёт быть источником правды, а перевод уводит деньги
 * с основной на этот счёт (срез 4, п. 6). Иначе два числа за одни деньги неизбежно разъедутся.
 */
@ExtendWith(MockitoExtension.class)
class TargetFundAccountTest {

    @Mock TargetFundRepository fundRepo;
    @Mock FundTransactionRepository txRepo;
    /** История привязок (ANO-163) проверяется на настоящей базе — {@code FundMoneyFlowIT}. */
    @Mock FundAccountLinkRepository linkRepo;
    @Mock FinancialEventRepository eventRepo;
    @Mock CategoryRepository categoryRepo;
    @Mock AccountRepository accountRepo;
    @Mock BalanceCheckpointRepository checkpointRepo;
    /** ANO-88: вопрос «отложить всё равно?» задаётся по кармашку после перевода. */
    @Mock PocketService pocketService;

    private TargetFundService service;

    @BeforeEach
    void setUp() {
        AccountBalanceService balanceService =
                new AccountBalanceService(accountRepo, checkpointRepo, eventRepo, txRepo, linkRepo);
        service = new TargetFundService(fundRepo, txRepo, linkRepo, eventRepo, categoryService(),
                accountRepo, balanceService, mock(WishlistArtifactService.class),
                mock(CreditPaymentService.class), mock(GoalContributionService.class), pocketService,
                Clock.systemDefaultZone());
    }

    /** Настоящий сервис категорий поверх мока: системную категорию он ищет и среди удалённых (ANO-224). */
    private CategoryService categoryService() {
        return new CategoryService(categoryRepo, eventRepo, mock(AccountService.class), java.time.Clock.systemDefaultZone());
    }

    private static TargetFund fund(UUID accountId, String storedBalance) {
        return TargetFund.builder()
                .id(UUID.randomUUID()).name("На квартиру")
                .targetAmount(new BigDecimal("1000000"))
                .currentBalance(new BigDecimal(storedBalance))
                .status(FundStatus.FUNDING).priority(100)
                .accountId(accountId).deleted(false)
                .build();
    }

    private static BalanceCheckpoint checkpoint(Account a, LocalDate date, String amount) {
        return BalanceCheckpoint.builder()
                .id(UUID.randomUUID()).date(date).amount(new BigDecimal(amount)).account(a)
                .build();
    }

    @Test
    @DisplayName("§3.3: у копилки со счётом баланс равен остатку СЧЁТА, а не сохранённому полю")
    void fundOnAccount_balanceComesFromAccount_notStoredField() {
        Account deposit = AccountFixtures.account(AccountKind.DEPOSIT, true).build();
        LocalDate today = LocalDate.now();
        // Сохранённое поле намеренно ненулевое и ОТЛИЧАЕТСЯ от остатка счёта: если правило
        // не сработает, тест увидит 7 000, а не 300 000.
        TargetFund f = fund(deposit.getId(), "7000");

        when(fundRepo.findAllByDeletedFalseOrderByPriorityAscCreatedAtAscIdAsc()).thenReturn(List.of(f));
        when(accountRepo.findById(deposit.getId())).thenReturn(Optional.of(deposit));
        when(checkpointRepo.findLatestForAccountAt(deposit.getId(), today))
                .thenReturn(Optional.of(checkpoint(deposit, today.minusDays(4), "300000")));

        TargetFundDto out = service.getOverview().funds().get(0);

        assertThat(out.currentBalance()).isEqualByComparingTo("300000");
        assertThat(out.accountId()).isEqualTo(deposit.getId());
    }

    @Test
    @DisplayName("§8: копилка ссылается на счёт без чекпоинта — баланс ноль, а не сохранённое поле")
    void fundOnAccountWithoutCheckpoint_balanceIsZero() {
        Account deposit = AccountFixtures.account(AccountKind.DEPOSIT, true).build();
        TargetFund f = fund(deposit.getId(), "7000");

        when(fundRepo.findAllByDeletedFalseOrderByPriorityAscCreatedAtAscIdAsc()).thenReturn(List.of(f));
        when(accountRepo.findById(deposit.getId())).thenReturn(Optional.of(deposit));
        when(checkpointRepo.findLatestForAccountAt(any(), any())).thenReturn(Optional.empty());

        assertThat(service.getOverview().funds().get(0).currentBalance()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("Виртуальный конверт (без accountId) по-прежнему держит собственный баланс")
    void envelopeFund_keepsItsOwnBalance() {
        TargetFund f = fund(null, "7000");
        when(fundRepo.findAllByDeletedFalseOrderByPriorityAscCreatedAtAscIdAsc()).thenReturn(List.of(f));

        assertThat(service.getOverview().funds().get(0).currentBalance()).isEqualByComparingTo("7000");
        // счёт для конверта не запрашивается вовсе
        verify(accountRepo, never()).findById(any());
    }

    @Test
    @DisplayName("Р8 (ANO-218): карточка копилки знает статус хотелки — по нему «Цели» ставят вне плана в конец")
    void overview_carriesWishlistStatus() {
        TargetFund deferred = fund(null, "0");
        deferred.setWishlistStatus(WishlistStatus.DISMISSED);
        TargetFund plain = fund(null, "0");
        when(fundRepo.findAllByDeletedFalseOrderByPriorityAscCreatedAtAscIdAsc()).thenReturn(List.of(deferred, plain));

        List<TargetFundDto> out = service.getOverview().funds();

        assertThat(out.get(0).wishlistStatus()).isEqualTo(WishlistStatus.DISMISSED);
        assertThat(out.get(1).wishlistStatus()).isNull();
    }

    /** Р9: сервис с часами на заданный день — темп считается от «сегодня». */
    private TargetFundService serviceOn(LocalDate today) {
        ZoneId zone = ZoneId.systemDefault();
        return new TargetFundService(fundRepo, txRepo, linkRepo, eventRepo, categoryService(), accountRepo,
                new AccountBalanceService(accountRepo, checkpointRepo, eventRepo, txRepo, org.mockito.Mockito.mock(ru.selfin.backend.repository.FundAccountLinkRepository.class)),
                mock(WishlistArtifactService.class), mock(CreditPaymentService.class), mock(GoalContributionService.class), pocketService,
                Clock.fixed(today.atStartOfDay(zone).toInstant(), zone));
    }

    private static FundTransaction tx(TargetFund f, String date, String amount) {
        return FundTransaction.builder().fund(f)
                .transactionDate(LocalDate.parse(date)).amount(new BigDecimal(amount)).build();
    }

    /** Копилка-конверт «Отпуск» на 300 000, в ней {@code saved}. */
    private static TargetFund vacation(String saved) {
        TargetFund f = fund(null, saved);
        f.setName("Отпуск");
        f.setTargetAmount(new BigDecimal("300000"));
        return f;
    }

    /** Дата «в нынешнем темпе» на карточке копилки. */
    private LocalDate paceDate(LocalDate today, TargetFund f, FundTransaction... moves) {
        when(fundRepo.findAllByDeletedFalseOrderByPriorityAscCreatedAtAscIdAsc()).thenReturn(List.of(f));
        when(txRepo.findByFundIdAndDeletedFalse(f.getId())).thenReturn(List.of(moves));
        return serviceOn(today).getOverview().funds().get(0).estimatedCompletionDate();
    }

    @Test
    @DisplayName("Р9-Б (ANO-219): первый день пополнений — стартовые деньги, темп — по следующим")
    void pace_firstDayIsStartingMoney() {
        TargetFund f = vacation("110000");
        // 100 000 сразу из уже отложенного, через месяц 10 000: темп 10 000, осталось 190 000.
        // Со стартовыми деньгами темп был бы 110 000 и срок — «к январю 2027».
        assertThat(paceDate(LocalDate.of(2026, 11, 5), f,
                tx(f, "2026-10-04", "100000"), tx(f, "2026-11-04", "10000")))
                .isEqualTo(LocalDate.of(2028, 6, 5));
    }

    @Test
    @DisplayName("Р9-Б: пополнения одного дня — ещё не темп, строки нет")
    void pace_singleDayOfDeposits_none() {
        TargetFund f = vacation("100000");
        assertThat(paceDate(LocalDate.of(2026, 10, 4), f,
                tx(f, "2026-10-04", "60000"), tx(f, "2026-10-04", "40000"))).isNull();
    }

    @Test
    @DisplayName("Р9: темп — за три последних месяца, месяцы без пополнений входят")
    void pace_matureFund_overThreeMonths() {
        TargetFund f = vacation("200000");
        // копилка с прошлого года, весеннее пополнение — за окном; за три месяца одно пополнение
        // 30 000 — темп 10 000, осталось 100 000
        assertThat(paceDate(LocalDate.of(2026, 10, 5), f,
                tx(f, "2025-01-10", "150000"), tx(f, "2026-03-01", "20000"), tx(f, "2026-09-01", "30000")))
                .isEqualTo(LocalDate.of(2027, 8, 5));
    }

    @Test
    @DisplayName("Р9: годовщина в конце месяца — полный месяц: с 31.01 по 30.04 три месяца, а не два (ревью Codex на #135)")
    void pace_endOfMonthAnniversary_countsFullMonth() {
        TargetFund f = vacation("130000");
        // 31.01 + 3 месяца = 30.04; ChronoUnit.MONTHS.between давал 2, и темп выходил 15 000, а не 10 000
        assertThat(paceDate(LocalDate.of(2026, 4, 30), f,
                tx(f, "2026-01-31", "100000"), tx(f, "2026-02-28", "10000"),
                tx(f, "2026-03-31", "10000"), tx(f, "2026-04-30", "10000")))
                .isEqualTo(LocalDate.of(2027, 9, 30));
    }

    @Test
    @DisplayName("Р9: второе пополнение в первый же месяц — делитель один месяц, а не ноль")
    void pace_youngFund_atLeastOneMonth() {
        TargetFund f = vacation("60000");
        // темп 10 000, осталось 240 000
        assertThat(paceDate(LocalDate.of(2026, 10, 20), f,
                tx(f, "2026-10-01", "50000"), tx(f, "2026-10-15", "10000")))
                .isEqualTo(LocalDate.of(2028, 10, 20));
    }

    @Test
    @DisplayName("срез 4 п. 6: перевод в копилку на счёте без обновления — 400: деньги ушли бы с карты в никуда")
    void transferToFundOnNeverUpdatedAccount_rejected() {
        Account deposit = AccountFixtures.account(AccountKind.DEPOSIT, true).build();
        when(accountRepo.findById(deposit.getId())).thenReturn(Optional.of(deposit));
        TargetFund f = fund(deposit.getId(), "0");
        UUID key = UUID.randomUUID();
        when(txRepo.findByIdempotencyKey(key)).thenReturn(Optional.empty());
        when(fundRepo.findForUpdate(f.getId())).thenReturn(Optional.of(f));
        // Копилка на вкладе с сегодняшнего дня — отказ именно за счёт без обновления, а не за день перевода.
        when(linkRepo.findAll()).thenReturn(List.of(ru.selfin.backend.model.FundAccountLink.builder()
                .fundId(f.getId()).accountId(deposit.getId()).linkedFrom(LocalDate.now()).build()));

        assertThatThrownBy(() -> service.transferToPocket(f.getId(), key, new BigDecimal("5000")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(t -> assertThat(((ResponseStatusException) t).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));

        verify(fundRepo, never()).save(any());
        verify(txRepo, never()).save(any());
    }

    @Test
    @DisplayName("Перевод в виртуальный конверт по-прежнему проходит")
    void transferToEnvelopeFund_stillWorks() {
        TargetFund f = fund(null, "1000");
        UUID key = UUID.randomUUID();
        when(txRepo.findByIdempotencyKey(key)).thenReturn(Optional.empty());
        when(fundRepo.findForUpdate(f.getId())).thenReturn(Optional.of(f));
        when(categoryRepo.findBySystemKind(ru.selfin.backend.model.enums.SystemCategory.FUND_TRANSFER))
                .thenReturn(Optional.of(ru.selfin.backend.model.Category.builder()
                        .id(UUID.randomUUID()).name("Накопление").build()));

        // ANO-157: подтверждения тут больше не нужно, и это предмет проверки. У этого
        // AccountBalanceService нет ни счетов, ни фактов — оснований судить об остатке нет,
        // а значит нет и мнения. До ANO-157 перевод упирался в предупреждение из пустоты, и
        // тест обходил его через confirm=true: костыль в тесте вместо починки в продукте.
        when(txRepo.sumEnvelopeMovesByFundId(f.getId())).thenReturn(new BigDecimal("6000"));
        service.transferToPocket(f.getId(), key, new BigDecimal("5000"));

        assertThat(f.getCurrentBalance()).isEqualByComparingTo("6000");
        verify(fundRepo).save(f);
    }

    @Test
    @DisplayName("§3.3: две цели на одном счёте — 409, делить остаток между ними нечем")
    void secondFundOnSameAccount_rejectedWithConflict() {
        Account deposit = AccountFixtures.account(AccountKind.DEPOSIT, true).build();
        TargetFund existing = fund(deposit.getId(), "0");
        when(accountRepo.findById(deposit.getId())).thenReturn(Optional.of(deposit));
        when(fundRepo.findAllByDeletedFalseOrderByPriorityAscCreatedAtAscIdAsc()).thenReturn(List.of(existing));

        assertThatThrownBy(() -> service.create(new TargetFundCreateDto("Вторая цель",
                new BigDecimal("100000"), null, null, null, null, null, deposit.getId())))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(t -> assertThat(((ResponseStatusException) t).getStatusCode())
                        .isEqualTo(HttpStatus.CONFLICT));

        verify(fundRepo, never()).save(any());
    }

    @Test
    @DisplayName("Цель на кредитке — 400: там чекпоинт хранит доступный лимит, и «накоплено» "
            + "показало бы деньги, которых нет")
    void fundOnCreditAccount_rejected() {
        Account credit = AccountFixtures.account(AccountKind.CREDIT, true)
                .creditLimit(new BigDecimal("200000")).build();
        when(accountRepo.findById(credit.getId())).thenReturn(Optional.of(credit));

        assertThatThrownBy(() -> service.create(new TargetFundCreateDto("Цель",
                new BigDecimal("100000"), null, null, null, null, null, credit.getId())))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(t -> assertThat(((ResponseStatusException) t).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
        verify(fundRepo, never()).save(any());
    }

    @Test
    @DisplayName("Цель на конверте без слежения — 400: его остаток не подтверждён ничем")
    void fundOnUntrackedAccount_rejected() {
        Account envelope = AccountFixtures.account(AccountKind.DEBIT, false).build();
        when(accountRepo.findById(envelope.getId())).thenReturn(Optional.of(envelope));

        assertThatThrownBy(() -> service.create(new TargetFundCreateDto("Цель",
                new BigDecimal("100000"), null, null, null, null, null, envelope.getId())))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(t -> assertThat(((ResponseStatusException) t).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
        verify(fundRepo, never()).save(any());
    }

    // ====== ANO-158: отвязка снимает ярлык, а не забирает чужие деньги ======
    //
    // Решение владельца 16.09.2026, вариант Б. До него отвязка клала в поле копилки
    // ОСТАТОК СЧЁТА: копилка заявляла деньги, которых в неё никто не переводил, а лежали
    // они на счёте и оставались свободными. Замер на стенде: поле 55 000 при движениях
    // 20 000. Капитал при этом не врал (он считает движения) — врали экран и кнопки:
    // диалог удаления спрашивал про 55 000, а возвращал 20 000.
    //
    // Теперь привязка и отвязка — это ярлык, а не перемещение денег. Копилке возвращается
    // ровно её собственная история переводов. Строка §8 спеки ANO-9, требовавшая обратного,
    // отменена владельцем — см. поправку в 2026-08-12-accounts-skeleton-design.md.

    @Test
    @DisplayName("ANO-158: отвязка возвращает копилке её СОБСТВЕННЫЕ движения, а не остаток счёта")
    void unlinkFromAccount_restoresOwnMovements_notAccountBalance() {
        Account deposit = AccountFixtures.account(AccountKind.DEPOSIT, true).build();
        TargetFund f = fund(deposit.getId(), "0");

        when(fundRepo.findForUpdate(f.getId())).thenReturn(Optional.of(f));
        when(txRepo.sumEnvelopeMovesByFundId(f.getId())).thenReturn(new BigDecimal("20000"));
        when(fundRepo.save(any(TargetFund.class))).thenAnswer(inv -> inv.getArgument(0));

        TargetFundDto out = service.update(f.getId(), new TargetFundCreateDto("На квартиру",
                new BigDecimal("1000000"), null, null, null, null, null, null));

        assertThat(f.getAccountId()).isNull();
        assertThat(f.getCurrentBalance())
                .as("в копилку переводили 20 000 — столько она и держит")
                .isEqualByComparingTo("20000");
        assertThat(out.currentBalance()).isEqualByComparingTo("20000");
    }

    @Test
    @DisplayName("ANO-158: копилка, жившая на счёте с рождения, после отвязки пуста")
    void unlinkFromAccount_withoutMovements_isEmpty() {
        // Следствие решения Б, названное владельцу прямо: прогресс упадёт до нуля. Это не
        // потеря — деньги как лежали на счёте, так и лежат, просто цель перестала
        // присваивать себе чужой остаток.
        Account deposit = AccountFixtures.account(AccountKind.DEPOSIT, true).build();
        TargetFund f = fund(deposit.getId(), "0");

        when(fundRepo.findForUpdate(f.getId())).thenReturn(Optional.of(f));
        when(txRepo.sumEnvelopeMovesByFundId(f.getId())).thenReturn(BigDecimal.ZERO);
        when(fundRepo.save(any(TargetFund.class))).thenAnswer(inv -> inv.getArgument(0));

        service.update(f.getId(), new TargetFundCreateDto("На квартиру",
                new BigDecimal("1000000"), null, null, null, null, null, null));

        assertThat(f.getCurrentBalance()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("ANO-158: отвязка снимает «цель достигнута», если накопленного меньше цели")
    void unlinkFromAccount_dropsReachedWhenBelowTarget() {
        // Пока копилка жила на счёте с миллионом, она числилась REACHED. После отвязки у неё
        // 20 000 из 1 000 000 — оставить REACHED значило бы врать на экране (правило ANO-87).
        Account deposit = AccountFixtures.account(AccountKind.DEPOSIT, true).build();
        TargetFund f = fund(deposit.getId(), "0");
        f.setStatus(FundStatus.REACHED);

        when(fundRepo.findForUpdate(f.getId())).thenReturn(Optional.of(f));
        when(txRepo.sumEnvelopeMovesByFundId(f.getId())).thenReturn(new BigDecimal("20000"));
        when(fundRepo.save(any(TargetFund.class))).thenAnswer(inv -> inv.getArgument(0));

        service.update(f.getId(), new TargetFundCreateDto("На квартиру",
                new BigDecimal("1000000"), null, null, null, null, null, null));

        assertThat(f.getStatus()).isEqualTo(FundStatus.FUNDING);
    }

    @Test
    @DisplayName("ANO-158: правка копилки без отвязки поля баланса не трогает")
    void updateWithoutUnlink_leavesBalanceAlone() {
        // Отвязка — единственный повод пересчитать поле. Переименование копилки на счёте
        // не должно ни звать движения, ни двигать баланс.
        Account deposit = AccountFixtures.account(AccountKind.DEPOSIT, true).build();
        TargetFund f = fund(deposit.getId(), "7000");

        when(fundRepo.findForUpdate(f.getId())).thenReturn(Optional.of(f));
        when(accountRepo.findById(deposit.getId())).thenReturn(Optional.of(deposit));
        when(fundRepo.findAllByDeletedFalseOrderByPriorityAscCreatedAtAscIdAsc()).thenReturn(List.of(f));
        when(fundRepo.save(any(TargetFund.class))).thenAnswer(inv -> inv.getArgument(0));

        service.update(f.getId(), new TargetFundCreateDto("Другое имя",
                new BigDecimal("1000000"), null, null, null, null, null, deposit.getId()));

        assertThat(f.getCurrentBalance()).isEqualByComparingTo("7000");
        verify(txRepo, never()).sumEnvelopeMovesByFundId(any());
    }

    @Test
    @DisplayName("ANO-158: правка виртуального конверта поля баланса не трогает")
    void updateVirtualEnvelope_leavesBalanceAlone() {
        // Пересчёт поля — событие отвязки, а не любой правки. У конверта, который на счёте
        // никогда не жил, поле и так истина: трогать его — значит на ровном месте заменить
        // накопленное суммой движений, а они расходятся у строк, созданных до ANO-156.
        TargetFund f = fund(null, "7000");

        when(fundRepo.findForUpdate(f.getId())).thenReturn(Optional.of(f));
        when(fundRepo.save(any(TargetFund.class))).thenAnswer(inv -> inv.getArgument(0));

        service.update(f.getId(), new TargetFundCreateDto("Другое имя",
                new BigDecimal("1000000"), null, null, null, null, null, null));

        assertThat(f.getCurrentBalance()).isEqualByComparingTo("7000");
        verify(txRepo, never()).sumEnvelopeMovesByFundId(any());
    }

    @Test
    @DisplayName("Копилка на несуществующем счёте — 404")
    void fundOnUnknownAccount_rejected() {
        UUID unknown = UUID.randomUUID();
        when(accountRepo.findById(unknown)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(new TargetFundCreateDto("Цель",
                new BigDecimal("100000"), null, null, null, null, null, unknown)))
                .isInstanceOf(ru.selfin.backend.exception.ResourceNotFoundException.class);

        verify(fundRepo, never()).save(any());
    }

    @Test
    @DisplayName("ANO-157: якорь на НОЛЬ — предупреждение остаётся, это знание, а не пустота")
    void transferOverBalance_withZeroAnchor_stillNeedsConfirmation() {
        // Самая острая пара к тесту выше: свободных денег ноль в обоих случаях, а исход
        // противоположный. Там ноль означал «мы не знаем», здесь — «человек ввёл ноль».
        // Никакая числовая проверка free == 0 эту пару не различит.
        TargetFund f = fund(null, "0");
        UUID key = UUID.randomUUID();
        Account defaultAccount = AccountFixtures.defaultAccount();
        when(txRepo.findByIdempotencyKey(key)).thenReturn(Optional.empty());
        when(fundRepo.findForUpdate(f.getId())).thenReturn(Optional.of(f));
        when(txRepo.sumEnvelopeMovesByFundId(f.getId())).thenReturn(new BigDecimal("5000"));
        when(accountRepo.findAllByDeletedFalseOrderBySortOrderAscNameAsc())
                .thenReturn(List.of(defaultAccount));
        when(checkpointRepo.findLatestForAccountAt(any(), any()))
                .thenReturn(Optional.of(BalanceCheckpoint.builder()
                        .id(UUID.randomUUID()).date(LocalDate.now()).amount(BigDecimal.ZERO)
                        .account(defaultAccount).build()));
        // ANO-88: порог — кармашек после перевода; при якоре на ноль он уходит в минус.
        // Остаток счёта сервер больше не считает, поэтому фактов подставлять не нужно.
        ru.selfin.backend.dto.pocket.PocketResultDto after =
                mock(ru.selfin.backend.dto.pocket.PocketResultDto.class);
        when(after.pocket()).thenReturn(new BigDecimal("-5000"));
        // Подсказка «что будет после перевода» строится по минимуму кармашка (ANO-88).
        when(after.minPoint()).thenReturn(new ru.selfin.backend.dto.pocket.PocketResultDto.MinPoint(
                LocalDate.now(), new BigDecimal("-5000"), null));
        when(pocketService.getPocket(any(), any())).thenReturn(after);

        assertThatThrownBy(() ->
                service.transferToPocket(f.getId(), key, new BigDecimal("5000")))
                .isInstanceOf(ru.selfin.backend.exception.ConfirmationRequiredException.class);
        // «Ничего не записано» — дело отката транзакции, моки его не видят: закреплено
        // в TransferFreeMoneyIT (копилка, история и журнал после вопроса пусты).
    }

    // ====== ANO-162: «Что с капиталом» пишет только параметры примерки ======
    //
    // Раньше блок писал копилку полной перезаписью (update), а отсутствующий счёт там —
    // «отвязать». Замер 28.09: «Первый взнос на ипотеку» на «Эталоне» — накоплено 5 000 → 0.

    /** Копилка-кредит в обсуждении — такую «Что с капиталом» фиксирует. */
    private static TargetFund wishlistCredit(UUID accountId, String storedBalance) {
        TargetFund f = fund(accountId, storedBalance);
        f.setName("Первый взнос на ипотеку");
        f.setPurchaseType(FundPurchaseType.CREDIT);
        f.setCreditRate(new BigDecimal("12"));
        f.setCreditTermMonths(24);
        f.setWishlistStatus(WishlistStatus.OPEN);
        return f;
    }

    @Test
    @DisplayName("ANO-162: параметры примерки не снимают копилку со счёта и не трогают имя и вид")
    void applyWishlistParams_fundOnAccount_keepsAccountNameAndKind() {
        UUID accountId = UUID.randomUUID();
        TargetFund f = wishlistCredit(accountId, "0");
        when(fundRepo.findById(f.getId())).thenReturn(Optional.of(f));

        service.applyWishlistParams(f.getId(), new FundWishlistParamsDto(
                new BigDecimal("900000"), LocalDate.of(2027, 9, 1), new BigDecimal("11.5"), 36));

        assertThat(f.getAccountId()).isEqualTo(accountId);
        assertThat(f.getName()).isEqualTo("Первый взнос на ипотеку");
        assertThat(f.getPurchaseType()).isEqualTo(FundPurchaseType.CREDIT);
        assertThat(f.getPriority()).isEqualTo(100);
        assertThat(f.getTargetAmount()).isEqualByComparingTo("900000");
        assertThat(f.getTargetDate()).isEqualTo(LocalDate.of(2027, 9, 1));
        assertThat(f.getCreditRate()).isEqualByComparingTo("11.5");
        assertThat(f.getCreditTermMonths()).isEqualTo(36);
        verify(fundRepo).save(f);
        verify(linkRepo, never()).findByFundIdAndLinkedToIsNull(any());
    }

    @Test
    @DisplayName("ANO-162: не присланные срок, ставка и срок кредита остаются прежними")
    void applyWishlistParams_missingOptionals_keepThem() {
        TargetFund f = wishlistCredit(null, "0");
        f.setTargetDate(LocalDate.of(2027, 3, 1));
        when(fundRepo.findById(f.getId())).thenReturn(Optional.of(f));

        service.applyWishlistParams(f.getId(), new FundWishlistParamsDto(new BigDecimal("500000"), null, null, null));

        assertThat(f.getTargetAmount()).isEqualByComparingTo("500000");
        assertThat(f.getTargetDate()).isEqualTo(LocalDate.of(2027, 3, 1));
        assertThat(f.getCreditRate()).isEqualByComparingTo("12");
        assertThat(f.getCreditTermMonths()).isEqualTo(24);
    }

    @Test
    @DisplayName("ANO-162: у копилки не на счёте новая цель пересчитывает статус, как правка (ANO-199)")
    void applyWishlistParams_offAccount_recomputesStatus() {
        TargetFund f = wishlistCredit(null, "5000");
        when(fundRepo.findById(f.getId())).thenReturn(Optional.of(f));

        service.applyWishlistParams(f.getId(), new FundWishlistParamsDto(new BigDecimal("5000"), null, null, null));

        assertThat(f.getStatus()).as("накоплено 5 000 при цели 5 000").isEqualTo(FundStatus.REACHED);
    }

    @Test
    @DisplayName("ANO-162: копилка не хотелка — 404, ничего не записано")
    void applyWishlistParams_notAWishlistFund_404() {
        TargetFund f = fund(null, "0");
        when(fundRepo.findById(f.getId())).thenReturn(Optional.of(f));

        assertThatThrownBy(() -> service.applyWishlistParams(f.getId(),
                new FundWishlistParamsDto(BigDecimal.TEN, null, null, null)))
                .isInstanceOf(ru.selfin.backend.exception.ResourceNotFoundException.class);
        verify(fundRepo, never()).save(any());
    }

    @Test
    @DisplayName("Служебная копилка в обзоре не видна (V37 is_service)")
    void overviewHidesServiceFund() {
        TargetFund pocket = fund(null, "0");
        pocket.setName("POCKET");
        pocket.setService(true);
        TargetFund trip = vacation("0");
        when(fundRepo.findAllByDeletedFalseOrderByPriorityAscCreatedAtAscIdAsc()).thenReturn(List.of(pocket, trip));

        assertThat(service.getOverview().funds()).extracting(TargetFundDto::name).containsExactly("Отпуск");
    }
}
