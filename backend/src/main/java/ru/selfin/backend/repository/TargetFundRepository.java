package ru.selfin.backend.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.selfin.backend.model.TargetFund;

import java.util.List;
import java.util.UUID;

public interface TargetFundRepository extends JpaRepository<TargetFund, UUID> {
    /**
     * Порядок списка «Целей» и быстрого ввода «В копилку»: приоритет, потом время заведения, потом id (ANO-202).
     * Приоритет у всех копилок один (100), и при равенстве Postgres отдавал строки в порядке хранения: копилка после
     * пополнения уезжала в конец.
     */
    List<TargetFund> findAllByDeletedFalseOrderByPriorityAscCreatedAtAscIdAsc();

    /**
     * Очередь на копилку до конца транзакции: её движения и правки идут по одному. Остаток конверта — поле, его пишет
     * сумма движений; без очереди два одновременных движения считали сумму, не видя друг друга, поле получало число
     * последнего, а два снятия проходили проверку «столько есть» (гонка 19.12, {@code ConcurrentFundMovesIT}).
     *
     * <p>Замок advisory по номеру копилки, а не строки: замок строки, взятый первым, переставил бы порядок «строки
     * графика, потом копилка» у правки и удаления, и они ждали бы друг друга (ревью Codex на #306). Advisory со
     * строками не пересекается: пути без очереди его не ждут. Берётся до первого чтения копилки — прочитанное после
     * него свежее. Число 52817 отделяет его от очереди черновиков MCP (37041).
     *
     * <p>Ключ — владелец и копилка ({@code current_owner()}, как в каждом нативном запросе, — сторож
     * {@code SecondLayerIT}): очередь на копилку человека. {@code concat}, а не {@code ||}: без владельца ключ
     * остаётся ключом, и очередь не пропускается молча.
     */
    @Query(value = "SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(concat(current_owner(), ':', CAST(:id AS text)), 52817))",
            nativeQuery = true)
    int lockFund(@Param("id") UUID id);

    /** НЗ человека (срез 4, п. 7): живой — один, его держит {@code uq_target_funds_owner_reserve}. */
    java.util.Optional<TargetFund> findByReserveTrueAndDeletedFalse();

    // --- Wishlist ---

    List<TargetFund> findByWishlistStatusAndDeletedFalse(
            ru.selfin.backend.model.enums.WishlistStatus status);

    /** Все копилки/кредиты с явным wishlist-статусом. Для страницы /wishlist. */
    @Query("SELECT f FROM TargetFund f WHERE f.wishlistStatus IS NOT NULL AND f.deleted = false")
    List<TargetFund> findAllWishlistFunds();
}
