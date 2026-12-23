package ru.selfin.backend.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.selfin.backend.model.FinancialEvent;
import ru.selfin.backend.model.enums.CategoryType;
import ru.selfin.backend.model.enums.EventStatus;
import ru.selfin.backend.model.enums.EventType;
import ru.selfin.backend.model.enums.Priority;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface FinancialEventRepository extends JpaRepository<FinancialEvent, UUID> {

    /**
     * Выдача журнала за период. Порядок обязан быть детерминированным (ANO-7):
     * одного `ORDER BY date` мало — при равных датах Postgres не гарантирует порядок,
     * и после UPDATE строка переезжает в heap, из-за чего одинаковые по дню записи
     * молча переставлялись между запросами.
     *
     * <p>Тай-брейкер по `createdAt` (момент ввода — времени операции в модели нет),
     * затем по `id`: у пачки recurring-событий, созданных одной транзакцией,
     * `createdAt` практически совпадает, и без `id` недетерминизм вернулся бы.
     *
     * <p>Направление остаётся ASC: разворот здесь журнал не починит (фронт всё равно
     * перегруппировывает список целиком), но сломает порядок у остальных потребителей.
     */
    List<FinancialEvent> findAllByDeletedFalseAndDateBetweenOrderByDateAscCreatedAtAscIdAsc(
            LocalDate start, LocalDate end);

    /** Все живые строки человека с категорией одним запросом — для поиска по журналу (срез 3, п. 9). */
    @Query("SELECT e FROM FinancialEvent e JOIN FETCH e.category WHERE e.deleted = false")
    List<FinancialEvent> findAllLiveWithCategory();

    /** Название записи или плана и категория, в которой оно лежит. */
    interface NameInCategory {
        UUID getCategoryId();
        CategoryType getType();
        String getName();
    }

    /** Названия в живых категориях (решение 97): сначала из записей, свежие первыми, потом — которые есть только в планах.
     *  У записи без своего названия — а «Оплачено» шлёт именно такую — название её плана, как в журнале. */
    @Query("SELECT c.id AS categoryId, c.type AS type, COALESCE(NULLIF(TRIM(e.description), ''), p.description) AS name " +
           "FROM FinancialEvent e JOIN e.category c LEFT JOIN FinancialEvent p ON p.id = e.parentEventId " +
           "WHERE e.deleted = false AND c.deleted = false AND c.systemKind IS NULL " +
           "AND COALESCE(NULLIF(TRIM(e.description), ''), p.description) IS NOT NULL " +
           "GROUP BY c.id, c.type, name " +
           "ORDER BY MAX(CASE WHEN e.eventKind = ru.selfin.backend.model.EventKind.FACT THEN e.createdAt END) DESC NULLS LAST, " +
           "MAX(e.createdAt) DESC")
    List<NameInCategory> findNamesInCategories();

    boolean existsByCategoryIdAndDeletedFalse(UUID categoryId);

    List<FinancialEvent> findAllByDeletedFalseAndDateBetween(LocalDate start, LocalDate end);

    /** Переводы в эти копилки за даты — остаток счёта копилки (срез 4, п. 6; {@code AccountBalanceService.balanceAt}). */
    List<FinancialEvent> findAllByDeletedFalseAndTypeAndTargetFundIdInAndDateBetween(
            ru.selfin.backend.model.enums.EventType type, java.util.Collection<UUID> fundIds,
            LocalDate start, LocalDate end);

    Optional<FinancialEvent> findByIdempotencyKey(UUID idempotencyKey);

    /** All non-deleted events with given priority, ordered by createdAt. */
    List<FinancialEvent> findAllByDeletedFalseAndPriorityOrderByCreatedAtAsc(Priority priority);

    /** Планировщик фондов: все не-удалённые PLANы с любым статусом кроме CANCELLED */
    @Query("SELECT e FROM FinancialEvent e WHERE e.deleted = false " +
           "AND e.eventKind = ru.selfin.backend.model.EventKind.PLAN " +
           "AND e.status <> :excludeStatus")
    List<FinancialEvent> findAllByDeletedFalseAndStatusNot(@Param("excludeStatus") EventStatus excludeStatus);

    /**
     * Агрегаты фактов по родительским планам для обогащения DTO.
     * Возвращает (parentEventId, count, totalAmount) для каждого уникального parentEventId из списка.
     */
    @Query("""
        SELECT e.parentEventId as parentEventId, COUNT(e) as count, SUM(e.factAmount) as totalAmount
        FROM FinancialEvent e
        WHERE e.parentEventId IN :planIds
          AND e.deleted = false
          AND e.eventKind = ru.selfin.backend.model.EventKind.FACT
        GROUP BY e.parentEventId
        """)
    List<FactAggregateProjection> findFactAggregatesByPlanIds(@Param("planIds") List<UUID> planIds);

    /**
     * Строки плана одной категории и типа в окне дат — кандидаты, к которым может встать запись
     * (срез 3 п. 1). Остальной отбор — в {@code ExpectationMatch}: правило живёт там одно.
     */
    @Query("""
        SELECT e FROM FinancialEvent e
        WHERE e.deleted = false
          AND e.eventKind = ru.selfin.backend.model.EventKind.PLAN
          AND e.category.id = :categoryId
          AND e.type = :type
          AND e.date BETWEEN :from AND :to
        ORDER BY e.date ASC, e.createdAt ASC, e.id ASC
        """)
    List<FinancialEvent> findPlanRowsOfCategory(@Param("categoryId") UUID categoryId,
                                                @Param("type") EventType type,
                                                @Param("from") LocalDate from,
                                                @Param("to") LocalDate to);

    /**
     * FACT-записи в диапазоне дат (для FundPlannerService).
     * Возвращает только eventKind=FACT записи с factAmount != null.
     */
    @Query("""
        SELECT e FROM FinancialEvent e
        WHERE e.deleted = false
          AND e.eventKind = ru.selfin.backend.model.EventKind.FACT
          AND e.date >= :startDate AND e.date <= :endDate
        """)
    List<FinancialEvent> findFactsByDateRange(
        @Param("startDate") LocalDate startDate,
        @Param("endDate") LocalDate endDate);

    /**
     * Дата самой ранней траты по ВСЕМ категориям; {@code null}, если трат нет.
     *
     * <p>ANO-80: задаёт начало окна наблюдения. Окно общее, а не покатегорийное — оно
     * отвечает на вопрос «давно ли человек ведёт учёт», а не «давно ли он покупает одежду».
     * Покатегорийное окно означало бы, что редкая категория считается по своим же редким
     * месяцам и потому выглядит регулярной.
     *
     * <p>Признак траты — {@code factAmount IS NOT NULL}, а НЕ вид события. Факт живёт либо на
     * отдельном событии вида FACT, либо на строке плана, если его внесли через
     * {@code PATCH /events/{id}/fact}. Фильтр по виду терял второй путь целиком: человек,
     * который отмечает траты прямо в плане, не имел бы ни одного месяца наблюдения и не
     * получил бы прогноза никогда.
     */
    @Query("""
        SELECT MIN(e.date) FROM FinancialEvent e
        WHERE e.deleted = false
          AND e.factAmount IS NOT NULL
          AND e.type = ru.selfin.backend.model.enums.EventType.EXPENSE
        """)
    LocalDate findFirstSpendingDate();

    /**
     * Дата самой ранней живой строки человека — плана или записи любого типа; {@code null}, если строк нет.
     *
     * <p>Срез 5, п. 4 (ANO-127): с её месяца начинаются «Итоги» и «По месяцам». Граница — та же, что у отчёта месяца:
     * условие {@code FinancialEvent.outsideMonthPlan} перенесено в запрос. Хотелка вне плана ядра без денег в строке не
     * считается, а со старым фактом в самой строке — считается: это деньги, которые были (ревью Codex на #252).
     */
    @Query("""
        SELECT MIN(e.date) FROM FinancialEvent e
        WHERE e.deleted = false
          AND (e.factAmount IS NOT NULL
               OR e.wishlistStatus IS NULL
               OR (e.wishlistStatus = ru.selfin.backend.model.enums.WishlistStatus.FIXED
                   AND e.convertedToEventId IS NULL AND e.convertedToFundId IS NULL))
        """)
    LocalDate findFirstLiveRowDate();

    /**
     * Траты-расходы в диапазоне дат: всё, что несёт {@code factAmount}, любого вида события.
     *
     * <p>ANO-80. Отличается от {@link #findFactsByDateRange} предикатом: там «событие вида
     * FACT», здесь «событие, по которому ушли деньги». Для медианы верен второй — иначе
     * траты, записанные правкой строки плана, в историю не попадают и норма занижается.
     * Старый запрос не трогаем: у него пять других потребителей со своей семантикой.
     */
    @Query("""
        SELECT e FROM FinancialEvent e
        WHERE e.deleted = false
          AND e.factAmount IS NOT NULL
          AND e.type = ru.selfin.backend.model.enums.EventType.EXPENSE
          AND e.date >= :startDate AND e.date <= :endDate
        """)
    List<FinancialEvent> findSpendingByDateRange(
        @Param("startDate") LocalDate startDate,
        @Param("endDate") LocalDate endDate);

    /**
     * Просроченные обязательные (HIGH) расходы текущего месяца, которые ещё не исполнены
     * и не имеют привязанного FACT-ребёнка (чтобы не резервировать дважды).
     * Используется для резервирования в балансе кармашка и прогнозах.
     */
    @Query("""
        SELECT COALESCE(SUM(e.plannedAmount), 0) FROM FinancialEvent e
        WHERE e.eventKind = ru.selfin.backend.model.EventKind.PLAN
          AND e.type = ru.selfin.backend.model.enums.EventType.EXPENSE
          AND e.priority = ru.selfin.backend.model.enums.Priority.HIGH
          AND e.status = ru.selfin.backend.model.enums.EventStatus.PLANNED
          AND e.date >= :monthStart
          AND e.date < :today
          AND e.deleted = false
          AND NOT EXISTS (
              SELECT 1 FROM FinancialEvent f
              WHERE f.parentEventId = e.id
                AND f.deleted = false
          )
        """)
    BigDecimal sumOverdueMandatoryExpenses(
        @Param("monthStart") LocalDate monthStart,
        @Param("today") LocalDate today);

    // --- Strategy ---

    /**
     * PLAN-события в диапазоне дат, которые считаются деньгами (включая recurring-материализованные).
     * Потребитель — прогноз обычных трат кармашка ({@code PocketInputAssembler}): план вычитается из
     * медианы категории. Стратегия своей выборкой больше не пользуется — её точки из ядра (Р1).
     *
     * <p>ANO-108: хотелка — тоже PLAN-событие, но деньгами становится, только когда зафиксирована
     * и не сконвертирована. Кандидат (OPEN) и отклонённая (DISMISSED) — намерения, а у
     * сконвертированной деньги несёт артефакт — план или копилка. Правило то же, что
     * {@code PocketEngine.allowedInTrajectory}; дата есть по условию выборки. Раньше запрос брал
     * хотелки любого статуса, и Стратегия считала кандидата тратой, а сконвертированную — дважды.
     */
    @Query("SELECT e FROM FinancialEvent e " +
           "WHERE e.deleted = false " +
           "  AND e.eventKind = ru.selfin.backend.model.EventKind.PLAN " +
           "  AND e.date >= :startDate AND e.date <= :endDate " +
           "  AND (e.wishlistStatus IS NULL " +
           "       OR (e.wishlistStatus = ru.selfin.backend.model.enums.WishlistStatus.FIXED " +
           "           AND e.convertedToEventId IS NULL AND e.convertedToFundId IS NULL))")
    List<FinancialEvent> findPlannedEventsByDateRange(
        @Param("startDate") LocalDate startDate,
        @Param("endDate") LocalDate endDate);

    @Query("SELECT MIN(e.date) FROM FinancialEvent e " +
           "WHERE e.eventKind = ru.selfin.backend.model.EventKind.FACT " +
           "  AND e.deleted = false")
    Optional<LocalDate> findEarliestFactDate();

    // --- Recurring ---

    /**
     * До какой даты серия уже расставлена — отсюда её продлевают ({@code RecurringRuleService.extendRule}): живые
     * открытые строки и пропуски человека, по дате правила (П4). Иначе продление вернуло бы пропущенную последнюю
     * строку и поставило вторую в период последней, сдвинутой раньше своего числа.
     */
    @Query("SELECT MAX(COALESCE(e.ruleDate, e.date)) FROM FinancialEvent e " +
           "WHERE e.recurringRule.id = :ruleId " +
           "  AND ((e.deleted = false AND e.status = 'PLANNED') OR (e.deleted = true AND e.ruleDate IS NOT NULL))")
    Optional<LocalDate> findMaxActiveDateByRule(@Param("ruleId") UUID ruleId);

    /**
     * Снимает все открытые {@code PLANNED}-планы правила с {@code fromDate} при прекращении/удалении
     * серии ({@code deleteScope}): открытый остаток частично оплаченных планов также уходит из
     * прогноза, а уже записанные {@code FACT}-строки и {@code EXECUTED}-планы остаются.
     * Сдвинутая строка теряет дату правила (П4): снятая с концом серии — не пропуск, продлят серию — встанет снова.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE FinancialEvent e SET e.deleted = true, e.ruleDate = null, e.updatedAt = CURRENT_TIMESTAMP " +
           "WHERE e.recurringRule.id = :ruleId " +
           "  AND e.deleted = false " +
           "  AND e.status = 'PLANNED' " +
           "  AND e.date >= :fromDate")
    int softDeletePlanEventsByRuleFromDate(@Param("ruleId") UUID ruleId,
                                           @Param("fromDate") LocalDate fromDate);

    /**
     * Снимает только неоплаченные {@code PLANNED}-планы правила с {@code fromDate} при перестройке
     * серии ({@code regenerate}): частично оплаченные планы с живыми {@code FACT}-записями остаются
     * на месте, чтобы сохранить связи {@code parentEventId} и не плодить дубли при генерации.
     * Сдвинутая строка (П4) снимается по периоду своей даты правила, и её след стирается: перестройка ставит её
     * заново на ту же дату, а снятая с датой правила читалась бы пропуском.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE FinancialEvent e SET e.deleted = true, e.ruleDate = null, e.updatedAt = CURRENT_TIMESTAMP " +
           "WHERE e.recurringRule.id = :ruleId " +
           "  AND e.deleted = false " +
           "  AND e.status = 'PLANNED' " +
           "  AND COALESCE(e.ruleDate, e.date) >= :fromDate " +
           "  AND NOT EXISTS (SELECT f.id FROM FinancialEvent f " +
           "                  WHERE f.parentEventId = e.id AND f.deleted = false)")
    int softDeleteUnpaidPlanEventsByRuleFromDate(@Param("ruleId") UUID ruleId,
                                                 @Param("fromDate") LocalDate fromDate);

    @Query("SELECT e.date FROM FinancialEvent e " +
           "WHERE e.recurringRule.id = :ruleId " +
           "  AND e.deleted = false " +
           "  AND e.status = 'EXECUTED'")
    Set<LocalDate> findExecutedDatesByRule(@Param("ruleId") UUID ruleId);

    /**
     * Строки серии, которые человек сам пропустил (снятые) или сдвинул (живые): у них есть дата правила (П4, V47).
     */
    @Query("SELECT e FROM FinancialEvent e WHERE e.recurringRule.id = :ruleId AND e.ruleDate IS NOT NULL")
    List<FinancialEvent> findOwnByRule(@Param("ruleId") UUID ruleId);

    /** Даты живых строк серии: в одной дате у серии одна строка ({@code uq_events_rule_date_active}). */
    @Query("SELECT e.date FROM FinancialEvent e WHERE e.recurringRule.id = :ruleId AND e.deleted = false")
    Set<LocalDate> findLiveDatesByRule(@Param("ruleId") UUID ruleId);

    /**
     * Даты плана правила, которые уже имеют записанный факт (исполненные целиком или оплаченные
     * частично): {@link #softDeleteUnpaidPlanEventsByRuleFromDate} их не снимает, а генератор при
     * перестройке серии их период пропускает, чтобы не плодить дубли и не рвать связь с фактом.
     * У сдвинутой строки — дата правила (П4): период — её.
     */
    @Query("SELECT COALESCE(e.ruleDate, e.date) FROM FinancialEvent e " +
           "WHERE e.recurringRule.id = :ruleId " +
           "  AND e.deleted = false " +
           "  AND (e.status = 'EXECUTED' OR EXISTS (SELECT f.id FROM FinancialEvent f " +
           "       WHERE f.parentEventId = e.id AND f.deleted = false))")
    Set<LocalDate> findPreservedDatesByRule(@Param("ruleId") UUID ruleId);

    @Query("SELECT MAX(e.date) FROM FinancialEvent e " +
           "WHERE e.recurringRule.id = :ruleId " +
           "  AND e.deleted = false " +
           "  AND e.status = 'EXECUTED'")
    Optional<LocalDate> findMaxExecutedDateByRule(@Param("ruleId") UUID ruleId);

    /**
     * Последний платёж правила, внесённый хотя бы частично: исполненный или с живым фактом (ANO-225,
     * ревью Codex на #185). Частично внесённый остаётся в плане, а снятый унёс бы с собой зачёт факта.
     */
    @Query("SELECT MAX(e.date) FROM FinancialEvent e " +
           "WHERE e.recurringRule.id = :ruleId " +
           "  AND e.deleted = false " +
           "  AND (e.status = 'EXECUTED' OR EXISTS (SELECT f.id FROM FinancialEvent f " +
           "       WHERE f.parentEventId = e.id AND f.deleted = false))")
    Optional<LocalDate> findLastPaidDateByRule(@Param("ruleId") UUID ruleId);

    /** Первая живая строка серии не раньше даты — ответ правки серии (срез 3 п. 5). */
    Optional<FinancialEvent> findFirstByRecurringRuleIdAndDeletedFalseAndDateGreaterThanEqualOrderByDateAsc(
            UUID ruleId, LocalDate date);

    @Query("SELECT e FROM FinancialEvent e " +
           "WHERE e.recurringRule.id = :ruleId " +
           "  AND e.date = :date " +
           "  AND e.deleted = false")
    Optional<FinancialEvent> findActiveByRuleAndDate(@Param("ruleId") UUID ruleId,
                                                     @Param("date") LocalDate date);

    // --- Wishlist ---

    /** Все хотелки (LOW-события с явным статусом). Для страницы /wishlist. */
    @Query("SELECT e FROM FinancialEvent e " +
           "WHERE e.priority = ru.selfin.backend.model.enums.Priority.LOW " +
           "  AND e.wishlistStatus IS NOT NULL " +
           "  AND e.deleted = false")
    List<FinancialEvent> findAllWishlistEvents();

    /** Хотелки-события с конкретным статусом (например FIXED для timeline). */
    List<FinancialEvent> findByWishlistStatusAndDeletedFalse(
            ru.selfin.backend.model.enums.WishlistStatus status);

    // --- Pocket (ANO-12) ---

    /**
     * Просроченные обязательные расходы БЕЗ границы месяца (спека §3.4):
     * PLAN(PLANNED) HIGH EXPENSE с датой в прошлом. Факты-дети не исключают: бронь, оплаченная частью
     * («Доплачу позже», срез 3 п. 3), держит остаток — его считает {@code PocketInputAssembler}.
     * Возвращает события (не сумму) — движку нужны details для breakdown.
     * wishlistStatus проверять не нужно: хотелки всегда LOW (DB constraint), HIGH-фильтр их исключает.
     *
     * <p>ANO-28: нижняя граница {@code after} (исключительно) = дата последнего якоря.
     * Семантика якоря (ANO-15): «число из банка уже содержит всё до него» — план старше
     * якоря либо исполнен (деньги уже ушли из числа чекпоинта — резерв был бы задвоением),
     * либо неактуален. Живой долг из прошлого переносят на будущую дату.
     *
     * <p>Решение 82: брони не новее якоря этим же отбором гасят привязанный долг ({@code CapitalService}).
     */
    @Query("""
        SELECT e FROM FinancialEvent e
        WHERE e.eventKind = ru.selfin.backend.model.EventKind.PLAN
          AND e.type = ru.selfin.backend.model.enums.EventType.EXPENSE
          AND e.priority = ru.selfin.backend.model.enums.Priority.HIGH
          AND e.status = ru.selfin.backend.model.enums.EventStatus.PLANNED
          AND e.date > :after
          AND e.date < :today
          AND e.deleted = false
        ORDER BY e.date, e.id
        """)
    // ANO-232: порядок — дата, потом id. Без ORDER BY Postgres отдавал строки в порядке хранения, и просрочка на
    // главном экране и имена в её расшифровке менялись местами от чужих записей.
    List<FinancialEvent> findOverdueMandatoryExpenses(@Param("after") LocalDate after,
                                                      @Param("today") LocalDate today);

    /**
     * Есть ли хотя бы один факт с датой не позже {@code date} (ANO-157).
     *
     * <p>Предикат зеркалит отбор {@code AccountBalanceService.factsDelta}: факт — это
     * не удалённое событие с заполненным {@code factAmount} и без {@code wishlistStatus}.
     * Основанием судить о деньгах может быть только то, что деньгами и считается.
     *
     * <p>Существование, а не сумма: факты на +100 и −100 дают ноль, но основание дают.
     */
    boolean existsByDeletedFalseAndFactAmountNotNullAndWishlistStatusIsNullAndDateLessThanEqual(
            LocalDate date);

    /**
     * Ближайшие РАЗЛИЧНЫЕ даты будущих планов-доходов, по возрастанию
     * (горизонты NEXT_INCOME / SECOND_INCOME, спека §4 + ANO-14 §4). Лимит — через Pageable.
     * Хотелки исключены явно (income-хотелок не бывает, но фильтр дешёвый и страхует).
     *
     * <p>ANO-35: при {@code onlyPrimary = true} считаются только категории с флагом
     * «основной доход» — иначе мелкий возврат долга схлопывал горизонт «до дохода»
     * до пары дней. Вызывающий передаёт true, только если такие категории существуют,
     * поэтому без настройки поведение прежнее (любой доход).
     */
    @Query("""
        SELECT DISTINCT e.date FROM FinancialEvent e
        WHERE e.deleted = false
          AND e.eventKind = ru.selfin.backend.model.EventKind.PLAN
          AND e.status = ru.selfin.backend.model.enums.EventStatus.PLANNED
          AND e.type = ru.selfin.backend.model.enums.EventType.INCOME
          AND e.wishlistStatus IS NULL
          AND e.date > :after AND e.date <= :until
          AND (:onlyPrimary = false OR (e.category.primaryIncome = true AND e.category.deleted = false))
        ORDER BY e.date
        """)
    List<LocalDate> findPlannedIncomeDates(
        @Param("after") LocalDate after, @Param("until") LocalDate until,
        @Param("onlyPrimary") boolean onlyPrimary, Pageable pageable);

    /** Хотелки нескольких статусов одним запросом (вход движка wishlistEvents, спека §3.1). */
    List<FinancialEvent> findByWishlistStatusInAndDeletedFalse(
            java.util.Collection<ru.selfin.backend.model.enums.WishlistStatus> statuses);

    /**
     * Правила графика платежей копилки-кредита (Р2-Б, ANO-40): хоть одно событие правила — живое или
     * удалённое — ссылается на копилку. Ссылку несут события, а не правило, и правка правила
     * перегенерирует будущие события без неё (V27, ANO-188): удалённые старые её помнят.
     *
     * <p>Только у копилки-кредита, как в V27 (ревью Codex на #138). Журнал передаёт копилку в правило
     * при любом типе: через API расход-правило со ссылкой на копилку-накопление завести можно, и снятие
     * «графика» при её удалении уничтожило бы чужую серию.
     */
    @Query("SELECT DISTINCT e.recurringRule.id FROM FinancialEvent e, TargetFund f " +
           "WHERE e.targetFundId = :fundId AND f.id = e.targetFundId " +
           "  AND f.purchaseType = ru.selfin.backend.model.enums.FundPurchaseType.CREDIT " +
           "  AND e.recurringRule IS NOT NULL " +
           // Срез 6 (ревью #270): серия перевода — взносы цели, не график; цель, ставшая кредитом, её сюда не тянет.
           "  AND e.type <> ru.selfin.backend.model.enums.EventType.FUND_TRANSFER")
    List<UUID> findCreditPaymentRuleIds(@Param("fundId") UUID fundId);

    /**
     * Правила взносов цели (срез 6, п. 1): серии перевода, хоть одна строка которых — живая или удалённая — ведёт в
     * эту цель. Удалённые в счёт, как у {@link #findCreditPaymentRuleIds}.
     */
    @Query("SELECT DISTINCT e.recurringRule.id FROM FinancialEvent e " +
           "WHERE e.targetFundId = :fundId " +
           "  AND e.type = ru.selfin.backend.model.enums.EventType.FUND_TRANSFER " +
           "  AND e.recurringRule IS NOT NULL")
    List<UUID> findContributionRuleIds(@Param("fundId") UUID fundId);

    /** Цель, в которую ведёт серия перевода: её помнят строки серии, живые или удалённые, — не правило. */
    @Query("SELECT DISTINCT e.targetFundId FROM FinancialEvent e " +
           "WHERE e.recurringRule.id = :ruleId AND e.targetFundId IS NOT NULL")
    List<UUID> findTargetFundIdsByRule(@Param("ruleId") UUID ruleId);

    /**
     * Цели с плановыми переводами не раньше {@code from} (срез 6, п. 3, ANO-207): у них взносы — эти переводы,
     * и шаг 2а сборки «Свободно» своих не добавляет. Запланирован только план: факт всегда исполнен.
     */
    @Query("SELECT DISTINCT e.targetFundId FROM FinancialEvent e " +
           "WHERE e.type = ru.selfin.backend.model.enums.EventType.FUND_TRANSFER " +
           "  AND e.status = ru.selfin.backend.model.enums.EventStatus.PLANNED " +
           "  AND e.deleted = false AND e.date >= :from")
    Set<UUID> findFundIdsWithPlannedTransfersFrom(@Param("from") LocalDate from);

    /**
     * Плановые переводы в цель, что остаются в плане, когда взносы ставятся заново с {@code from} (ревью #270): не
     * раньше сегодня, кроме строк серий с {@code from} — их серия заменяет. Их недоплата уже держится.
     */
    @Query("SELECT e FROM FinancialEvent e " +
           "WHERE e.targetFundId = :fundId " +
           "  AND e.type = ru.selfin.backend.model.enums.EventType.FUND_TRANSFER " +
           "  AND e.status = ru.selfin.backend.model.enums.EventStatus.PLANNED " +
           "  AND e.deleted = false AND e.date >= :today " +
           "  AND (e.recurringRule IS NULL OR e.date < :from)")
    List<FinancialEvent> findPlannedTransfersKept(@Param("fundId") UUID fundId, @Param("today") LocalDate today,
                                                  @Param("from") LocalDate from);

    /** Первое живое событие правила в статусе {@code status} не раньше {@code from} — откуда снимать серию. */
    Optional<FinancialEvent> findFirstByRecurringRuleIdAndDeletedFalseAndStatusAndDateGreaterThanEqualOrderByDateAsc(
            UUID ruleId, EventStatus status, LocalDate from);

    /** Событие графика платежей и его копилка-кредит. */
    interface CreditPaymentLink {
        UUID getEventId();
        UUID getFundId();
    }

    /**
     * Живые события графиков платежей зафиксированных копилок-кредитов (ANO-190): ядро держит их по
     * ссылке копилки, примерка и «Что с капиталом» считают платёж один раз. Правило опознаётся,
     * как в {@link #findCreditPaymentRuleIds}: по событию со ссылкой, живому или удалённому.
     */
    @Query("SELECT DISTINCT e.id AS eventId, link.targetFundId AS fundId " +
           "FROM FinancialEvent e, FinancialEvent link, TargetFund f " +
           "WHERE link.recurringRule = e.recurringRule AND link.targetFundId = f.id " +
           "  AND f.purchaseType = :credit AND f.wishlistStatus = :fixed AND f.deleted = false " +
           "  AND e.deleted = false")
    List<CreditPaymentLink> findCreditPaymentLinks(
            @Param("credit") ru.selfin.backend.model.enums.FundPurchaseType credit,
            @Param("fixed") ru.selfin.backend.model.enums.WishlistStatus fixed);

    /** Внесённый платёж брони с повтором: правило, дата брони, сумма, дата записи. */
    interface RulePayment {
        UUID getRuleId();
        LocalDate getDate();
        BigDecimal getAmount();
        LocalDate getRecordedOn();
    }

    /**
     * Внесённые платежи правил за ({@code from}, {@code to}] — записи-факты к строкам серии (V45, долг с привязанным
     * платежом). Факт правила не наследует — оно у родителя (см. {@code FinancialEventService}).
     *
     * <p>Окно — по дате записи: записанное позже прошлой точки в ней не оплачено. Дата платежа — дата брони: так её
     * вперёд считает ядро, и линия долга от записи не прыгает. Платёж уже в оценке, если не новее её бронь или запись
     * — это каждый долг сверяет со своей оценкой: окно одно на все долги, от самой ранней.
     */
    @Query("SELECT p.recurringRule.id AS ruleId, p.date AS date, f.factAmount AS amount, f.date AS recordedOn " +
           "FROM FinancialEvent f, FinancialEvent p " +
           "WHERE f.parentEventId = p.id AND p.recurringRule.id IN :ruleIds " +
           "  AND f.deleted = false AND f.eventKind = ru.selfin.backend.model.EventKind.FACT " +
           "  AND f.factAmount IS NOT NULL AND f.date > :from AND f.date <= :to")
    List<RulePayment> findRuleFactPayments(@Param("ruleIds") Collection<UUID> ruleIds,
                                           @Param("from") LocalDate from, @Param("to") LocalDate to);

    /**
     * То же — факт, записанный на саму строку серии (старый PATCH-путь): у такой строки своих записей-фактов нет
     * ({@code resettlePlan} её не трогает), так что с {@link #findRuleFactPayments} платёж не задваивается.
     */
    @Query("SELECT e.recurringRule.id AS ruleId, e.date AS date, e.factAmount AS amount, e.date AS recordedOn " +
           "FROM FinancialEvent e " +
           "WHERE e.recurringRule.id IN :ruleIds AND e.deleted = false " +
           "  AND e.eventKind = ru.selfin.backend.model.EventKind.PLAN " +
           "  AND e.factAmount IS NOT NULL AND e.date > :from AND e.date <= :to")
    List<RulePayment> findRulePlanPayments(@Param("ruleIds") Collection<UUID> ruleIds,
                                           @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** Строка серии и её правило. */
    interface EventRule {
        UUID getEventId();
        UUID getRuleId();
    }

    /** Живые строки серий этих правил — какие строки ядра гасят долг (V45). */
    @Query("SELECT e.id AS eventId, e.recurringRule.id AS ruleId FROM FinancialEvent e " +
           "WHERE e.recurringRule.id IN :ruleIds AND e.deleted = false " +
           "  AND e.eventKind = ru.selfin.backend.model.EventKind.PLAN")
    List<EventRule> findPlanRules(@Param("ruleIds") Collection<UUID> ruleIds);
}
