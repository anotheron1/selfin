package ru.selfin.backend.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.selfin.backend.model.Account;
import ru.selfin.backend.model.BalanceCheckpoint;
import ru.selfin.backend.model.FinancialEvent;
import ru.selfin.backend.model.FundAccountLink;
import ru.selfin.backend.model.FundTransaction;
import ru.selfin.backend.model.TargetFund;
import ru.selfin.backend.model.enums.AccountKind;
import ru.selfin.backend.model.enums.EventType;
import ru.selfin.backend.repository.AccountRepository;
import ru.selfin.backend.repository.BalanceCheckpointRepository;
import ru.selfin.backend.repository.FinancialEventRepository;
import ru.selfin.backend.repository.FundAccountLinkRepository;
import ru.selfin.backend.repository.FundTransactionRepository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Единственное место, где живёт правило «остаток счёта на дату» (спека §4.1).
 *
 * <p>Безадресные факты применяются ТОЛЬКО к дефолтному счёту: транзакции адреса не
 * имеют осознанно (§5.1), разнести их по счетам нечем. Остальные счета двигаются
 * чекпоинтами — известное ограничение первой версии (§6) — и переводами в свою копилку (срез 4, п. 6): у
 * перевода адрес есть. Фиктивных операций, чтобы это обойти, не выдумываем: замерший остаток честнее мусора
 * в аналитике.
 *
 * <p>Расчёт на много дат берёт {@link #history()}: те же методы, но строки прочитаны один раз (ANO-117).
 *
 * <p>NB: граница окна «что уже внутри якоря» живёт в {@link AnchorWindow} — одно место на
 * три бывших копии (ANO-82 централизовала то, что ANO-23 называла дублированием). Движок
 * по-прежнему суммирует факты сам, но по тому же правилу, а не по своей копии.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AccountBalanceService {

    /** «С начала времён» — та же граница, что {@code PocketInputAssembler.EPOCH}, для случая
     *  «чекпоинта нет вовсе» (ANO-28, см. {@link #noAnchorFallbackAt}). Значения самого по себе
     *  не имеет смысла сравнивать — важно только что оно раньше любых реальных данных. */
    private static final LocalDate EPOCH = LocalDate.of(2000, 1, 1);

    private final AccountRepository accountRepository;
    private final BalanceCheckpointRepository checkpointRepository;
    private final FinancialEventRepository eventRepository;
    private final FundTransactionRepository fundTransactionRepository;
    private final FundAccountLinkRepository linkRepository;

    public Optional<Account> defaultAccount() {
        return accountRepository.findByDefaultAccountTrueAndDeletedFalse();
    }

    public List<Account> active() {
        return accountRepository.findAllByDeletedFalseOrderBySortOrderAscNameAsc();
    }

    public Optional<BalanceCheckpoint> anchorAt(Account a, LocalDate t) {
        return checkpointRepository.findLatestForAccountAt(a.getId(), t);
    }

    /**
     * Остаток счёта на дату. Для CREDIT — доступный остаток.
     *
     * <p>Правило отбора фактов (см. {@link #factsDelta}) совпадает с шагом 1
     * {@link PocketEngine#calculate} ТОЛЬКО когда у счёта есть якорь. Без якоря поведение
     * СОЗНАТЕЛЬНО расходится: движок в этом случае суммирует ВСЕ факты на нулевую базу
     * (у него для этого своя строка breakdown — «по событиям, чекпоинта нет»), а этот метод
     * факты вообще не запрашивает и сразу возвращает ноль (план Task 2.1, §6 спеки — счёт без
     * чекпоинта «молчит»). Формулы одинаковые только при наличии чекпоинта — не «правило
     * совпадает» без оговорок.
     *
     * <p><b>{@code trackBalance} не проверяется.</b> Метод вернёт число по чекпоинту, даже
     * если {@code a.isTrackBalance() == false} (конверт без слежения, §5.2 — там пополнение
     * считается потраченным, а не остатком на счёте). Класс — единственное место правила
     * «остаток на дату», но фильтр по трекингу — ответственность вызывающего (см.
     * {@link #freeMoneyAt}, {@link #semiLiquidAt}: оба фильтруют счета ДО вызова этого
     * метода).
     *
     * <p><b>Решено в Task 3.1: так и остаётся контрактом вызывающего, guard'а внутри не будет.</b>
     * У метода появился законный потребитель, которому нужен остаток счёта, НЕ дающего свободных
     * денег: карточка кредитки на экране счетов показывает доступный остаток, а кредитка по
     * определению не {@code countsAsFreeMoney}. Guard внутри метода запретил бы именно этот
     * сценарий. Фильтр по трекингу остаётся там, где живёт смысл фильтра — у вызывающего.
     */
    public BigDecimal balanceAt(Account a, LocalDate t) {
        return balanceAt(a, t, anchorAt(a, t).orElse(null));
    }

    /**
     * То же правило, но с уже найденным якорем — для вызывающих, которым якорь нужен и сам по
     * себе (дата на карточке, подсказка планки, различение «долга нет» и «считать нечем»).
     * Без этой перегрузки {@code AccountService.toDto} спрашивал якорь одного счёта до трёх раз
     * за карточку, и три ответа в принципе могли разойтись (найдено ревью чанка 3).
     *
     * @param anchor якорь на дату {@code t} либо {@code null}, если его нет
     */
    public BigDecimal balanceAt(Account a, LocalDate t, BalanceCheckpoint anchor) {
        if (anchor == null) return BigDecimal.ZERO;
        BigDecimal base = anchor.getAmount();
        if (!a.isDefaultAccount()) return base.add(fundTransfersDelta(a, anchor, t));
        return base.add(factsDelta(anchor.getDate(), anchor.getCreatedAt(), t));
    }

    /** История привязок копилок на один расчёт (срез 4, п. 6): чьи переводы уводят деньги с основной. */
    public FundLinks fundLinks() {
        return new FundLinks(linkRepository.findAll(), defaultAccount().map(Account::getId).orElse(null));
    }

    /**
     * Переводы в копилку, лежавшую в день записи на этом счёте, — после его обновления (срез 4, п. 6; ANO-262). Это те
     * же деньги, что {@link AnchorWindow#balanceEffect} снял с основной: капитал от перевода не меняется. Граница —
     * {@link AnchorWindow}, как у записей основной: число из банка уже содержит то, что было до обновления.
     */
    private BigDecimal fundTransfersDelta(Account a, BalanceCheckpoint anchor, LocalDate t) {
        FundLinks links = fundLinks();
        List<UUID> funds = links.fundsEverOn(a.getId());
        if (funds.isEmpty()) return BigDecimal.ZERO;
        return transfers(funds, anchor.getDate(), t).stream()
                .filter(e -> e.getFactAmount() != null && e.getWishlistStatus() == null)
                .filter(e -> a.getId().equals(links.accountOn(e.getTargetFundId(), e.getDate())))
                .filter(e -> AnchorWindow.countsTowardBalance(
                        e.getDate(), e.getCreatedAt(), anchor.getDate(), anchor.getCreatedAt(), t))
                .map(FinancialEvent::getFactAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * Полная сумма свободных денег по ВСЕМ участвующим счетам, ВКЛЮЧАЯ дефолтный (§4.1, §4.4).
     * Нужна капиталу ({@link CapitalService#liquidAt}), которому — в отличие от движка
     * кармашка — никто не даёт остаток дефолтного счёта отдельно как {@code currentBalance}
     * (Task 2.1 «Поправки после ревью», добавлено в Task 2.3).
     */
    public BigDecimal freeMoneyAt(LocalDate t) {
        return active().stream()
                .filter(Account::countsAsFreeMoney)
                .map(a -> balanceAt(a, t))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * «На счёте» на дату — то же число, что у ядра (Р1): остатки счетов, дающих свободные деньги,
     * а у дефолтного счёта без якоря — все факты с нуля (ANO-28). Деньги копилок без счёта
     * внутри: перевод в копилку остаток карты не двигает (Р10-А, ANO-212).
     *
     * <p>Это и есть кассовый ликвид капитала ({@link CapitalService#cashLiquidAt}). Прошлые
     * месяцы «Стратегии» берут его за вычетом {@link #envelopesAt} — так же, как ядро вычитает
     * копилки из траектории текущего и будущих, и линия остаётся одним остатком.
     */
    public BigDecimal accountsBalanceAt(LocalDate t) {
        return freeMoneyAt(t).add(noAnchorFallbackAt(t));
    }

    /**
     * Сколько денег основной карты лежит в копилках без счёта на дату (Р10-А, ANO-212): сумма их
     * движений, как её складывал капитал. Ядро вычитает её из свободных строкой «Уже в копилках», прошлые месяцы
     * «На годы вперёд» — из остатка на конец месяца.
     *
     * <p>Копилка, которая в день {@code t} на счёте, не в счёт: её деньги — остаток своего счёта (§3.3), вторая сумма
     * задвоила бы их. Смотрим историю привязок, а не сегодняшний {@code accountId}: с ним привязка сегодня меняла бы
     * каждый прошлый месяц (ANO-163). Движение, сделанное в день на счёте, — деньги, ушедшие с карты: отложенными на
     * карте их нет ни тогда, ни после отвязки (срез 4, п. 6; ANO-262).
     *
     * <p><b>Удалённую копилку не отсеивать</b> (ANO-156): её деньги списывает движение в день удаления, а признак
     * «удалена сейчас» переписал бы прошлые месяцы.
     */
    public BigDecimal envelopesAt(LocalDate t) {
        FundLinks links = fundLinks();
        return fundMoves(t).stream()
                .filter(m -> links.accountOn(m.getFund().getId(), t) == null)
                .filter(m -> links.accountOn(m.getFund().getId(), m.getTransactionDate()) == null)
                .map(FundTransaction::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * Сколько на копилке на самом деле (§3.3). У копилки С {@code accountId} это остаток
     * СЧЁТА, а не собственное поле {@code currentBalance}: держать два числа за одни деньги
     * значит гарантированно их разъехать. Копилка со счётом становится целью и датой поверх
     * чужого остатка, а не отдельным кошельком.
     *
     * <p>Счёт без чекпоинта даёт ноль (§8: «Копилка ссылается на счёт, у которого нет
     * чекпоинта → баланс копилки = 0, прогресс не показывается»). Удалённый счёт — тоже ноль:
     * денег на нём для нас больше нет.
     *
     * <p>Живёт здесь, а не в {@code TargetFundService}, потому что потребителей правила трое
     * ({@code TargetFundService}, {@code PocketInputAssembler}, {@code PocketSandboxService}),
     * и разъехавшись, они дали бы три разных ответа на «сколько уже накоплено».
     */
    public BigDecimal fundBalanceAt(TargetFund f, LocalDate t) {
        if (f.getAccountId() == null) {
            return f.getCurrentBalance() != null ? f.getCurrentBalance() : BigDecimal.ZERO;
        }
        return accountRepository.findById(f.getAccountId())
                .filter(a -> !a.isDeleted())
                .map(a -> balanceAt(a, t))
                .orElse(BigDecimal.ZERO);
    }

    /** Полу-ликвид: вклады (§4.3). */
    public BigDecimal semiLiquidAt(LocalDate t) {
        return active().stream()
                .filter(Account::isSemiLiquid)
                .map(a -> balanceAt(a, t))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Долг по кредиткам для капитала (§4.4). Считается от лимита, а не от планки. */
    public BigDecimal creditDebtAt(LocalDate t) {
        return creditGap(t, Account::getCreditLimit);
    }

    /**
     * Долг ОДНОГО кредитного счёта на дату — для карточки счёта (§5.3). Ноль означает и
     * «долга нет», и «считать нечем» (нет лимита либо нет чекпоинта): различить эти случаи
     * может только вызывающий, у которого якорь уже на руках — см. {@code AccountService.toDto},
     * он отдаёт наружу {@code null}, а не ноль (§8, «счёт молчит»).
     */
    public BigDecimal creditDebtAt(Account a, LocalDate t) {
        return creditGapFor(a, t, Account::getCreditLimit);
    }

    /** То же с уже найденным якорем — см. {@link #balanceAt(Account, LocalDate, BalanceCheckpoint)}. */
    public BigDecimal creditDebtAt(Account a, BalanceCheckpoint anchor) {
        if (a.getKind() != AccountKind.CREDIT || a.getCreditLimit() == null || anchor == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal gap = a.getCreditLimit().subtract(anchor.getAmount());
        return gap.signum() > 0 ? gap : BigDecimal.ZERO;
    }

    /**
     * ANO-28 фолбэк для ДЕФОЛТНОГО счёта БЕЗ чекпоинта на дату {@code t}: сумма ВСЕХ знаковых
     * фактов на нулевой базе, без нижней границы по дате якоря — то же самое, что делает
     * {@link PocketEngine#calculate}, когда чекпоинта нет вовсе (пустой {@code checkpointAmount}
     * + инлайн-цикл по всем событиям без {@code checkpointDate}-отсечки). У кармашка это
     * поведение сознательно сохранено (пользователь без единого введённого остатка не должен
     * потерять всю историю фактов из числа) и покрыто регрессией.
     *
     * <p>{@link #balanceAt} для счёта без чекпоинта возвращает ноль — и для его прямого
     * назначения (свободные деньги ДРУГИХ счетов, §4.1) это верно: у не-дефолтных счетов
     * действительно нет фактов, замерший ноль честен (§6 спеки). Но для ДЕФОЛТНОГО счёта эта
     * формула не годится потребителям, у которых, в отличие от {@link PocketInputAssembler}, нет
     * готового {@code currentBalance} движка кармашка — единственный такой потребитель сейчас
     * {@link CapitalService#liquidAt}. Без этого метода ликвид капитала молча обнулялся бы у
     * пользователя без единого введённого остатка (найдено ревью ANO-9 Task 2.3 на реальных
     * данных: факт дохода 90 000 без чекпоинта давал {@code liquid = 0} вместо {@code 90 000} —
     * капитал и кармашек снова разошлись, ровно там, где пользователь новый).
     *
     * <p><b>Не подмешан в {@link #balanceAt}/{@link #freeMoneyAt}/{@link #snapshot} сознательно.</b>
     * В {@link #snapshot} дефолтный счёт либо исключён явно через {@code excludedAccountId}, либо
     * (вырожденный случай «чекпоинта нет вовсе», исключать нечего — id пустой) и так дал бы ноль
     * через {@code balanceAt}, а PocketEngine ПАРАЛЛЕЛЬНО уже сам просуммировал эти же факты своим
     * инлайн-циклом. Если бы это правило жило внутри {@code balanceAt}, снимок отдал бы ту же
     * сумму фактов ЕЩЁ РАЗ через {@code otherAccountsBalance} — кармашек задвоил бы факты ровно в
     * сценарии «дефолтного счёта без чекпоинта», том самом крае, который ANO-28 защищает.
     *
     * @return ноль, если у дефолтного счёта ЕСТЬ чекпоинт на дату {@code t} (тогда всё уже верно
     *         посчитано через {@link #freeMoneyAt}) или дефолтного счёта нет вовсе.
     */
    /**
     * Есть ли у продукта ОСНОВАНИЯ судить о свободных деньгах на дату {@code t} (ANO-157).
     *
     * <p>{@link #freeMoneyAt} и {@link #noAnchorFallbackAt} возвращают ноль в двух разных
     * случаях, и склеивать их нельзя. Якорь, говорящий «на счёте ноль», — это ЗНАНИЕ, и
     * предупреждать по нему верно: человек сам ввёл это число. Отсутствие якоря и фактов —
     * НЕЗНАНИЕ, и мнения из него не бывает (правило продукта 5: ни один экран не сообщает
     * пользователю, что он завёл неправильно).
     *
     * <p>Поэтому различение структурное, а не числовое: проверка {@code free == 0} склеила бы
     * оба случая обратно.
     *
     * <p>Живёт здесь, а не у вызывающего: класс объявлен единственным местом правила «остаток
     * счёта на дату», и «знаем ли мы остаток» — часть того же правила. Второе место, знающее,
     * из чего складывается остаток, разъехалось бы с этим при первой правке.
     */
    public boolean knowsFreeMoneyAt(LocalDate t) {
        boolean anyAnchor = active().stream()
                .filter(Account::countsAsFreeMoney)
                .anyMatch(a -> anchorAt(a, t).isPresent());
        return anyAnchor || eventRepository
                .existsByDeletedFalseAndFactAmountNotNullAndWishlistStatusIsNullAndDateLessThanEqual(t);
    }

    public BigDecimal noAnchorFallbackAt(LocalDate t) {
        Optional<Account> defaultAcc = defaultAccount();
        if (defaultAcc.isEmpty() || anchorAt(defaultAcc.get(), t).isPresent()) return BigDecimal.ZERO;
        // EPOCH — не якорь, а «с начала времён»: времени ввода у него нет и быть не может.
        return factsDelta(EPOCH, null, t);
    }

    /**
     * Три производных суммы (§4.1–§4.3) за ОДИН проход по {@link #active()} — вызывается
     * один раз на запрос из {@link PocketInputAssembler} вместо трёх отдельных обходов
     * (Task 2.1 «Поправки после ревью», п.3). Счетов в системе единицы, пакетная выборка
     * якорей не нужна — важна только стабильность точки вызова.
     *
     * @param excludedAccountId счёт, чей остаток уже учтён отдельно как {@code currentBalance}
     *        движка, и его нельзя засчитать ещё раз внутри {@code otherAccountsBalance}.
     *        В текущем и единственном вызывающем ({@link PocketInputAssembler}) это всегда id
     *        дефолтного счёта — currentBalance движка с этой правки (ANO-9, ревью Task 2.2)
     *        считается строго от {@code accountBalanceService.anchorAt(defaultAccount, t)}, а
     *        не от глобально последнего чекпоинта по всей таблице, как было раньше. Параметр
     *        остаётся явным id, а не жёсткой проверкой на {@code isDefaultAccount()} внутри
     *        метода: какой именно счёт уже учтён отдельно — знание вызывающего, а не этого
     *        сервиса. {@code null} — не исключать никого; используется, когда якоря вообще нет
     *        (тогда у каждого счёта {@link #balanceAt} и так вернёт ноль).
     */
    public Snapshot snapshot(LocalDate t, UUID excludedAccountId) {
        BigDecimal other = BigDecimal.ZERO;
        BigDecimal semiLiquid = BigDecimal.ZERO;
        BigDecimal creditReserve = BigDecimal.ZERO;
        for (Account a : active()) {
            if (a.countsAsFreeMoney() && !Objects.equals(a.getId(), excludedAccountId)) {
                other = other.add(balanceAt(a, t));
            }
            if (a.isSemiLiquid()) {
                semiLiquid = semiLiquid.add(balanceAt(a, t));
            }
            creditReserve = creditReserve.add(creditGapFor(a, t, Account::getAvailableFloor));
        }
        return new Snapshot(other, creditReserve, semiLiquid);
    }

    /** Результат {@link #snapshot}: свободные деньги прочих счетов, резерв возврата, полу-ликвид. */
    public record Snapshot(BigDecimal otherAccountsBalance, BigDecimal creditRestoreReserve,
                            BigDecimal semiLiquidBalance) {}

    private BigDecimal creditGap(LocalDate t, java.util.function.Function<Account, BigDecimal> level) {
        BigDecimal sum = BigDecimal.ZERO;
        for (Account a : active()) {
            sum = sum.add(creditGapFor(a, t, level));
        }
        return sum;
    }

    /**
     * Разрыв «цель − доступно» для ОДНОГО кредитного счёта (0, если счёт не CREDIT, цель
     * не задана или чекпоинта нет). Общая точка для {@link #creditGap} (используется
     * {@link #creditDebtAt}) и {@link #snapshot} (резерв возврата к планке §4.2, инлайн) —
     * раньше {@code snapshot} держал вторую копию этого правила инлайн, и они были обязаны
     * меняться синхронно, что легко упустить при следующей правке.
     */
    private BigDecimal creditGapFor(Account a, LocalDate t, java.util.function.Function<Account, BigDecimal> level) {
        if (a.getKind() != AccountKind.CREDIT) return BigDecimal.ZERO;
        BigDecimal target = level.apply(a);
        if (target == null) return BigDecimal.ZERO;
        Optional<BalanceCheckpoint> anchor = anchorAt(a, t);
        if (anchor.isEmpty()) return BigDecimal.ZERO; // нет остатка — счёт молчит, а не считает ноль
        BigDecimal gap = target.subtract(anchor.get().getAmount());
        return gap.signum() > 0 ? gap : BigDecimal.ZERO;
    }

    /**
     * Знаковая сумма фактов в окне якоря по {@code to}. Вызывается только когда якорь уже
     * найден — см. {@link #balanceAt}, там же оговорено единственное расхождение с движком
     * (поведение без якоря). Отбор — только факты и не-хотелки, а граница окна живёт в
     * {@link AnchorWindow}: одно место на три бывших копии (ANO-23).
     *
     * <p>Граница больше не «строго после даты якоря». Операции дня якоря сидят внутри его
     * суммы только если существовали В МОМЕНТ СВЕРКИ — записанное позже в число из банка
     * попасть не могло (ANO-82, ANO-15 §5). Отсюда второй параметр.
     *
     * @param fromCreatedAt время ВВОДА якоря; {@code null} — решать день якоря по-старому
     *                      (используется фолбэком без якоря, см. {@link #noAnchorFallbackAt})
     */
    private BigDecimal factsDelta(LocalDate from, LocalDateTime fromCreatedAt, LocalDate to) {
        FundLinks links = fundLinks();
        return facts(from, to).stream()
                .filter(e -> e.getFactAmount() != null)
                .filter(e -> e.getWishlistStatus() == null)
                .filter(e -> AnchorWindow.countsTowardBalance(
                        e.getDate(), e.getCreatedAt(), from, fromCreatedAt, to))
                .map(e -> AnchorWindow.balanceEffect(e.getType(), e.getFactAmount(), e.isOnCredit(),
                        links.leavesCard(e)))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    // ── откуда правило берёт строки: здесь — запросом на дату, в History — из прочитанного ──

    List<FinancialEvent> facts(LocalDate from, LocalDate to) {
        return eventRepository.findAllByDeletedFalseAndDateBetween(from, to);
    }

    List<FinancialEvent> transfers(List<UUID> funds, LocalDate from, LocalDate to) {
        return eventRepository.findAllByDeletedFalseAndTypeAndTargetFundIdInAndDateBetween(
                EventType.FUND_TRANSFER, funds, from, to);
    }

    List<FundTransaction> fundMoves(LocalDate to) {
        return fundTransactionRepository.findAllByDeletedFalseAndTransactionDateLessThanEqual(to);
    }

    /**
     * То же правило для расчёта на много дат (ANO-117): счета, остатки, записи и движения копилок читаются один раз,
     * пятью запросами, и дальше каждая дата берёт строки из памяти. Запрос на каждую дату делал график дороже с каждым
     * месяцем истории.
     *
     * <p>Живёт один расчёт: записанного позже не видит.
     */
    public AccountBalanceService history() {
        return new History(active(), checkpointRepository.findAllByOrderByDateDesc(), linkRepository.findAll(),
                eventRepository.findAllByDeletedFalseAndFactAmountNotNullAndDateNotNull(), fundTransactionRepository.findAllByDeletedFalse());
    }

    /**
     * Меняет только источник строк; что входит в остаток, решают методы выше. Репозиториев нет: метод, который пойдёт в
     * базу мимо источника, упадёт, дойдя до запроса, а не вернёт графику запросы. {@link #fundBalanceAt} и
     * {@link #knowsFreeMoneyAt} — такие: на {@code history()} их не зовут.
     */
    private static final class History extends AccountBalanceService {
        private final List<Account> active;
        private final Map<UUID, List<BalanceCheckpoint>> anchors;
        private final FundLinks links;
        private final List<FinancialEvent> facts;
        private final List<FundTransaction> moves;

        /** {@code checkpoints} — от свежих к старым: порядок запроса решает, какой из двух остатков за день последний. */
        History(List<Account> active, List<BalanceCheckpoint> checkpoints, List<FundAccountLink> links,
                List<FinancialEvent> facts, List<FundTransaction> moves) {
            super(null, null, null, null, null);
            this.active = active;
            this.anchors = checkpoints.stream().collect(Collectors.groupingBy(c -> c.getAccount().getId()));
            this.links = new FundLinks(links, defaultAccount().map(Account::getId).orElse(null));
            this.facts = facts;
            this.moves = moves;
        }

        @Override
        public List<Account> active() {
            return active;
        }

        @Override
        public Optional<Account> defaultAccount() {
            return active.stream().filter(Account::isDefaultAccount).findFirst();
        }

        @Override
        public Optional<BalanceCheckpoint> anchorAt(Account a, LocalDate t) {
            return anchors.getOrDefault(a.getId(), List.of()).stream().filter(c -> !c.getDate().isAfter(t)).findFirst();
        }

        @Override
        public FundLinks fundLinks() {
            return links;
        }

        @Override
        List<FinancialEvent> facts(LocalDate from, LocalDate to) {
            return facts.stream().filter(e -> !e.getDate().isBefore(from) && !e.getDate().isAfter(to)).toList();
        }

        @Override
        List<FinancialEvent> transfers(List<UUID> funds, LocalDate from, LocalDate to) {
            return facts(from, to).stream()
                    .filter(e -> e.getType() == EventType.FUND_TRANSFER && funds.contains(e.getTargetFundId())).toList();
        }

        @Override
        List<FundTransaction> fundMoves(LocalDate to) {
            return moves.stream().filter(m -> !m.getTransactionDate().isAfter(to)).toList();
        }
    }
}
