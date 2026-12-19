package ru.selfin.backend;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.flyway.autoconfigure.FlywayDataSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.selfin.backend.dto.TargetFundCreateDto;
import ru.selfin.backend.model.TargetFund;
import ru.selfin.backend.model.enums.FundMoneyDisposal;
import ru.selfin.backend.repository.FundTransactionRepository;
import ru.selfin.backend.repository.TargetFundRepository;
import ru.selfin.backend.service.OwnerContext;
import ru.selfin.backend.service.OwnerService;
import ru.selfin.backend.service.TargetFundService;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * Два одновременных движения одной копилки без счёта (найдено 19.12 при сверке {@code 02-system-design.md}, #301).
 * Остаток конверта хранится в {@code target_funds.current_balance} и пишется суммой движений. Без очереди на копилку
 * каждое движение считало сумму, не видя чужого незакоммиченного, и поле получало то, что записал последний: движения
 * на 300, в копилке 100. Тем же путём два снятия проходили проверку «столько есть» и уводили копилку в минус. Правка
 * копилки пишет строку целиком и возвращала остаток, прочитанный до чужого перевода; удаление «потрачено» списывало
 * накопленное до перевода, и перевод оставался в удалённой копилке.
 *
 * <p>Как воспроизводится детерминированно: тест держит строку копилки внешним {@code FOR NO KEY UPDATE} — так её
 * держит {@code UPDATE}. Внешний ключ движения ({@code KEY SHARE}) проходит, а запись поля встаёт. Без очереди оба
 * действия доходят до записи поля, прочитав копилку порознь; с очередью первое встаёт на записи, второе — в очереди
 * ({@code TargetFundRepository.lockFund}). После этого тест строку отпускает. Перед гонкой в копилку кладётся перевод:
 * первый перевод человека заводит системную категорию «Накопление», и два первых перевода встали бы друг за другом на
 * ней, а не на строке копилки.
 */
@SpringBootTest
@Testcontainers
class ConcurrentFundMovesIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired JdbcTemplate jdbc;
    @Autowired @FlywayDataSource DataSource tableOwner;
    @Autowired TargetFundService funds;
    @Autowired TargetFundRepository fundRepository;
    @Autowired FundTransactionRepository moves;
    @Autowired Clock clock;

    @Test
    @DisplayName("Два одновременных перевода в копилку — в ней сумма обоих")
    void concurrentDeposits_bothCounted() throws Exception {
        UUID fund = envelope("Одновременно");
        move(fund, "100");

        List<Throwable> outcomes = whileRowHeld(fund, () -> move(fund, "100"), () -> move(fund, "200"));

        assertThat(outcomes).as("оба перевода прошли").containsOnlyNulls();
        assertThat(moves.sumEnvelopeMovesByFundId(fund)).as("движения все записаны").isEqualByComparingTo("400");
        assertThat(balance(fund)).as("в копилке — сумма её движений").isEqualByComparingTo("400");
    }

    @Test
    @DisplayName("Два одновременных снятия больше половины — второе отказано, копилка не в минусе")
    void concurrentWithdrawals_secondRefused() throws Exception {
        UUID fund = envelope("Снятия");
        move(fund, "300");

        List<Throwable> outcomes = whileRowHeld(fund, () -> move(fund, "-200"), () -> move(fund, "-200"));

        assertThat(outcomes).as("одно снятие прошло, другое отказано").filteredOn(e -> e == null).hasSize(1);
        assertThat(outcomes).filteredOn(e -> e != null).singleElement()
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(moves.sumEnvelopeMovesByFundId(fund)).as("копилка не в минусе").isEqualByComparingTo("100");
        assertThat(balance(fund)).isEqualByComparingTo("100");
    }

    @Test
    @DisplayName("Два одновременных факта перевода (факт к плану, правка) — в копилке сумма обоих")
    void concurrentTransferFacts_bothCounted() throws Exception {
        UUID fund = envelope("Факты");
        move(fund, "100");
        LocalDate today = LocalDate.now(clock);

        List<Throwable> outcomes = whileRowHeld(fund,
                () -> funds.syncMovement(fund, UUID.randomUUID(), today, new BigDecimal("100")),
                () -> funds.syncMovement(fund, UUID.randomUUID(), today, new BigDecimal("200")));

        assertThat(outcomes).as("оба факта прошли").containsOnlyNulls();
        assertThat(moves.sumEnvelopeMovesByFundId(fund)).as("движения все записаны").isEqualByComparingTo("400");
        assertThat(balance(fund)).as("в копилке — сумма её движений").isEqualByComparingTo("400");
    }

    @Test
    @DisplayName("Переименование во время перевода не возвращает копилке прежний остаток")
    void renameDuringTransfer_keepsTransfer() throws Exception {
        UUID fund = envelope("Старое имя");
        move(fund, "100");

        List<Throwable> outcomes = whileRowHeld(fund,
                () -> move(fund, "100"),
                () -> funds.update(fund, new TargetFundCreateDto("Новое имя", new BigDecimal("1000000"),
                        null, null, null, null, null)));

        assertThat(outcomes).as("перевод и правка прошли").containsOnlyNulls();
        assertThat(funds.goal(fund).getName()).isEqualTo("Новое имя");
        assertThat(moves.sumEnvelopeMovesByFundId(fund)).isEqualByComparingTo("200");
        assertThat(balance(fund)).as("в копилке — сумма её движений").isEqualByComparingTo("200");
    }

    @Test
    @DisplayName("Удаление «потрачено» во время перевода списывает и его — деньги не остаются в удалённой копилке")
    void spentDeleteDuringTransfer_spendsEverything() throws Exception {
        UUID fund = envelope("Удаляемая");
        move(fund, "300");

        List<Throwable> outcomes = whileRowHeld(fund,
                () -> move(fund, "100"),
                () -> funds.delete(fund, FundMoneyDisposal.SPENT));

        assertThat(outcomes).as("перевод и удаление прошли").containsOnlyNulls();
        assertThat(fundRepository.findById(fund)).get().extracting(TargetFund::isDeleted).isEqualTo(true);
        assertThat(moves.sumEnvelopeMovesByFundId(fund)).as("в удалённой копилке денег нет").isEqualByComparingTo("0");
    }

    /**
     * Ставит оба действия в очередь на строку копилки, пока тест её держит, — первое, потом второе, — и отпускает.
     * Порядок нужен: строку получает тот, кто встал первым, и иначе удаление могло бы успеть до перевода.
     *
     * @return исход каждого: {@code null} — прошло, иначе отказ
     */
    private List<Throwable> whileRowHeld(UUID fund, Runnable first, Runnable second) throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try (Connection lock = tableOwner.getConnection()) {
            lock.setAutoCommit(false);
            try (PreparedStatement hold = lock.prepareStatement(
                    "SELECT 1 FROM target_funds WHERE id = ? FOR NO KEY UPDATE")) {
                hold.setObject(1, fund);
                hold.executeQuery();
            }
            CompletableFuture<Throwable> one = run(threads, first);
            awaitWaitingOnFund(List.of(one));
            CompletableFuture<Throwable> two = run(threads, second);
            awaitWaitingOnFund(List.of(one, two));
            lock.rollback();
            return Arrays.asList(one.get(20, TimeUnit.SECONDS), two.get(20, TimeUnit.SECONDS));
        } finally {
            threads.shutdownNow();
        }
    }

    private CompletableFuture<Throwable> run(ExecutorService threads, Runnable action) {
        return CompletableFuture.supplyAsync(() -> {
            OwnerContext.set(OwnerService.SYNTHETIC_OWNER);
            try {
                action.run();
                return null;
            } catch (RuntimeException e) {
                return e;
            } finally {
                OwnerContext.set(null);
            }
        }, threads);
    }

    /** Все запросы ждут — на записи поля копилки или в очереди на неё. */
    private void awaitWaitingOnFund(List<CompletableFuture<Throwable>> requests) throws InterruptedException {
        for (int attempt = 0; attempt < 400; attempt++) {
            for (CompletableFuture<Throwable> r : requests) {
                if (r.isDone()) fail("движение закончилось, не встав на строке копилки: %s", r.join());
            }
            Long waiting = jdbc.queryForObject("""
                    SELECT count(*) FROM pg_stat_activity
                    WHERE wait_event_type = 'Lock' AND (query ILIKE '%target_funds%' OR wait_event = 'advisory')
                    """, Long.class);
            if (waiting >= requests.size()) return;
            Thread.sleep(50);
        }
        fail("за 20 с на строке копилки не встали %d запроса", requests.size());
    }

    private void move(UUID fund, String amount) {
        funds.transferToPocket(fund, UUID.randomUUID(), new BigDecimal(amount), true);
    }

    private UUID envelope(String name) {
        return funds.create(new TargetFundCreateDto(name, new BigDecimal("1000000"), null, null, null, null, null)).id();
    }

    private BigDecimal balance(UUID fund) {
        return funds.toDto(funds.goal(fund)).currentBalance();
    }
}
