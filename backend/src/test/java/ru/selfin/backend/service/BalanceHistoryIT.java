package ru.selfin.backend.service;

import com.jayway.jsonpath.JsonPath;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.selfin.backend.dto.capital.CapitalTrajectoryDto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * График на много дат (ANO-117): число запросов не зависит от длины истории, а числа — те же, что у расчёта на каждую
 * дату отдельно. Спека: {@code docs/superpowers/specs/2026-12-22-s11-timeline-speed-design.md}.
 */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.session_factory.statement_inspector="
        + "ru.selfin.backend.service.BalanceHistoryIT$Queries")
@AutoConfigureMockMvc
@Testcontainers
class BalanceHistoryIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountBalanceService balances;
    @Autowired CapitalService capital;

    /** Счётчик запросов приложения; запросы самого теста идут мимо Hibernate. */
    public static class Queries implements StatementInspector {
        static final AtomicInteger COUNT = new AtomicInteger();

        @Override
        public String inspect(String sql) {
            COUNT.incrementAndGet();
            return sql;
        }
    }

    @Test
    @DisplayName("ANO-117: 24 месяца истории стоят столько же запросов, сколько 7, а 36 месяцев вперёд — сколько 6")
    void queries_doNotGrowWithHistoryOrHorizon() throws Exception {
        RandomHistory history = new RandomHistory(jdbc, 1, 7, true);
        Map<String, Integer> seven = queries(8, 6);

        history.lengthenFrom7To24Months();

        assertThat(queries(25, 6)).as("длиннее история").isEqualTo(seven);
        assertThat(queries(25, 36)).as("длиннее срок").isEqualTo(seven);
    }

    /**
     * Старый путь — методы на одну дату: каждая читает свои строки запросом. Даты — все концы месяцев графика, сегодня и
     * ещё каждый пятый день истории: границы окон ломаются не на концах месяцев.
     */
    @ParameterizedTest(name = "история {0}")
    @ValueSource(ints = {1, 2, 3, 4, 5, 6})
    @DisplayName("ANO-117: на случайной истории график и расчёт по одной дате сходятся до копейки")
    void manyDates_equalOneByOne(int seed) {
        int months = 1 + seed;
        new RandomHistory(jdbc, seed, months, seed % 3 != 0);
        LocalDate today = LocalDate.now(), from = today.withDayOfMonth(1).minusMonths(months + 1);

        List<CapitalTrajectoryDto.Point> points = capital.trajectory(from, YearMonth.from(today).plusMonths(2).atEndOfMonth()).points();

        assertThat(points).hasSize(months + 5).allSatisfy(p -> assertThat(p).usingRecursiveComparison()
                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class).isEqualTo(capital.pointAt(p.date())));
        AccountBalanceService history = balances.history();
        for (LocalDate d = from; !d.isAfter(today.plusDays(45)); d = d.plusDays(5)) {
            assertThat(history.accountsBalanceAt(d)).as("на картах %s", d).isEqualByComparingTo(balances.accountsBalanceAt(d));
            assertThat(history.semiLiquidAt(d)).as("вклады %s", d).isEqualByComparingTo(balances.semiLiquidAt(d));
            assertThat(history.creditDebtAt(d)).as("долг карт %s", d).isEqualByComparingTo(balances.creditDebtAt(d));
            assertThat(history.envelopesAt(d)).as("в конвертах %s", d).isEqualByComparingTo(balances.envelopesAt(d));
        }
    }

    /** Сколько запросов стоит каждая ручка; {@code months} — месяцев до текущего включительно, {@code ahead} — после него. */
    private Map<String, Integer> queries(int months, int ahead) throws Exception {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String url : List.of("/api/v1/strategy/timeline?horizonMonths=" + ahead, "/api/v1/wishlist/simulation?horizonMonths=" + ahead,
                "/api/v1/capital/trajectory?to=" + YearMonth.now().plusMonths(ahead).atEndOfMonth())) {
            body(url);   // первый заход дописывает серии вперёд
            Queries.COUNT.set(0);
            String body = body(url);
            out.put(url.substring(0, url.indexOf('?')), Queries.COUNT.get());
            if (url.contains("timeline")) {
                assertThat(JsonPath.<Integer>read(body, "$.points.length()")).isEqualTo(months + ahead);
            }
        }
        assertThat(out.values()).allMatch(n -> n > 0);
        return out;
    }

    private String body(String url) throws Exception {
        return mvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }
}
