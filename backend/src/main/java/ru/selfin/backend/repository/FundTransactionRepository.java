package ru.selfin.backend.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.selfin.backend.model.FundTransaction;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FundTransactionRepository extends JpaRepository<FundTransaction, UUID> {
    Optional<FundTransaction> findByIdempotencyKey(UUID idempotencyKey);

    boolean existsByIdempotencyKey(UUID idempotencyKey);

    /** Живые движения одной копилки — темп на «Целях» (Р9) ищет в них первый день пополнений. */
    List<FundTransaction> findByFundIdAndDeletedFalse(UUID fundId);

    /** Было ли у копилки живое движение в этот день — смену её счёта такой день не пускает (срез 4, п. 6). */
    boolean existsByFund_IdAndDeletedFalseAndTransactionDate(UUID fundId, LocalDate date);

    /** Живые движения копилок по дату включительно — отложенное на эту дату ({@code AccountBalanceService.envelopesAt}). */
    List<FundTransaction> findAllByDeletedFalseAndTransactionDateLessThanEqual(LocalDate date);

    /** Все живые движения копилок — отложенное на много дат одним чтением ({@code AccountBalanceService.history}, ANO-117). */
    List<FundTransaction> findAllByDeletedFalse();

    /**
     * Сколько ОДНА копилка держит конвертом: живые движения, сделанные не на счёте (ANO-156, найдено ревью PR #42;
     * срез 4, п. 6).
     *
     * <p>Выбытие копилки обязано обнулить именно эту сумму: её складывает
     * {@code AccountBalanceService.envelopesAt}, и с ANO-156 фильтра по
     * удалённости там нет — любой остаток виден в капитале навсегда, за каждую дату. Отвязка от счёта
     * возвращает копилке её же (ANO-158): переводы, сделанные на счёт, остались на счёте.
     *
     * <p><b>Поле {@code current_balance} для этого не годится.</b> Оно может разойтись с
     * движениями: {@code TargetFundService.update} при отвязке копилки от счёта переносил в
     * поле остаток СЧЁТА, не создавая движения. Компенсация по полю оставляла разницу —
     * замерено на живой базе: −460 000 вместо нуля.
     */
    @Query("""
            SELECT COALESCE(SUM(t.amount), 0) FROM FundTransaction t
            WHERE t.fund.id = :fundId
              AND t.deleted = false
              AND NOT EXISTS (
                    SELECT 1 FROM FundAccountLink l
                    WHERE l.fundId = t.fund.id
                      AND l.linkedFrom <= t.transactionDate
                      AND (l.linkedTo IS NULL OR l.linkedTo > t.transactionDate))
            """)
    BigDecimal sumEnvelopeMovesByFundId(@Param("fundId") UUID fundId);
}
