package ru.selfin.backend.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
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
     * Копилка под замком строки до конца транзакции: движения одной копилки и её правка идут по очереди. Остаток
     * конверта — поле, его пишет сумма движений; без очереди два одновременных движения считали сумму, не видя друг
     * друга, поле получало число последнего, а два снятия проходили проверку «столько есть» (гонка 19.12,
     * {@code ConcurrentFundMovesIT}). Hibernate ставит на PostgreSQL {@code FOR NO KEY UPDATE}: внешние ключи движения
     * и факта ({@code KEY SHARE}) им не задерживаются, взаимной блокировки с ними нет.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT f FROM TargetFund f WHERE f.id = :id")
    java.util.Optional<TargetFund> findForUpdate(@Param("id") UUID id);

    /** НЗ человека (срез 4, п. 7): живой — один, его держит {@code uq_target_funds_owner_reserve}. */
    java.util.Optional<TargetFund> findByReserveTrueAndDeletedFalse();

    // --- Wishlist ---

    List<TargetFund> findByWishlistStatusAndDeletedFalse(
            ru.selfin.backend.model.enums.WishlistStatus status);

    /** Все копилки/кредиты с явным wishlist-статусом. Для страницы /wishlist. */
    @Query("SELECT f FROM TargetFund f WHERE f.wishlistStatus IS NOT NULL AND f.deleted = false")
    List<TargetFund> findAllWishlistFunds();
}
