package ru.selfin.backend;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Хвосты данных: миграция {@code V48} на базе версии 47 — имя категории уникально среди живых (ANO-268), пустая
 * {@code budget_snapshots} уходит, а со снимками остаётся: их владелец решил сохранить 28.09.
 *
 * <p>Своим прогоном миграцию не проверить: на базе Testcontainers она наступает на пустую таблицу снимков. Поэтому
 * Flyway останавливается на {@code V47}, а дальше исполняется <b>сам файл</b> {@code V48} одной транзакцией ролью
 * владельца таблиц — как его исполнил бы Flyway.
 *
 * <p>Сверки схемы с сущностями нет: следующие миграции добавят сущностям колонки, которых на {@code V47} ещё нет, а
 * JPA этот тест не использует.
 *
 * <p>Спека: {@code docs/superpowers/specs/2026-12-22-s11-data-tails-design.md}.
 */
@SpringBootTest(properties = {"spring.flyway.target=47", "spring.jpa.hibernate.ddl-auto=none"})
@Testcontainers
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DataTailsMigrationIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired JdbcTemplate jdbc;

    /** Транзакция — на том же источнике данных, что у {@code jdbc}: это роль владельца таблиц, а не пул приложения. */
    private TransactionTemplate asTableOwner() {
        return new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    }

    @Test
    @Order(1)
    @DisplayName("в budget_snapshots есть строка — таблица остаётся с ней, а имя категории всё равно освобождается")
    void snapshotsWithRows_stay() {
        asTableOwner().executeWithoutResult(status -> {
            jdbc.update("""
                    INSERT INTO budget_snapshots (id, period_start, period_end)
                    VALUES (gen_random_uuid(), '2026-05-01', '2026-05-31')
                    """);

            jdbc.execute(migration());

            assertThat(jdbc.queryForObject("SELECT count(*) FROM budget_snapshots", Integer.class)).isEqualTo(1);
            assertThat(exists("uq_categories_owner_live_name")).isTrue();
            // Следующий тест снова видит V47: ни строки, ни миграции.
            status.setRollbackOnly();
        });
    }

    @Test
    @Order(2)
    @DisplayName("снимков нет — таблицы тоже; ANO-268: имя категории уникально среди живых одного человека")
    void emptySnapshots_areDropped_nameIsUniqueAmongLive() {
        asTableOwner().executeWithoutResult(status -> jdbc.execute(migration()));

        assertThat(exists("budget_snapshots")).isFalse();
        assertThat(exists("uq_categories_owner_name")).as("прежний замок держал и удалённые").isFalse();

        String person = person();
        category(person, true);
        category(person, false);
        category(person(), false);
        assertThatThrownBy(() -> category(person, false))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uq_categories_owner_live_name");
    }

    /** Есть ли таблица или индекс с этим именем; у ограничения уникальности индекс зовётся так же. */
    private boolean exists(String relation) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT to_regclass(?) IS NOT NULL", Boolean.class, relation));
    }

    private String person() {
        return jdbc.queryForObject("INSERT INTO users (id) VALUES (gen_random_uuid()) RETURNING id::text", String.class);
    }

    private void category(String owner, boolean deleted) {
        jdbc.update("""
                INSERT INTO categories (id, user_id, name, type, is_deleted)
                VALUES (gen_random_uuid(), ?::uuid, 'Кафе', 'EXPENSE', ?)
                """, owner, deleted);
    }

    private String migration() {
        try {
            return new String(new ClassPathResource("db/migration/V48__data_tails.sql")
                    .getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
