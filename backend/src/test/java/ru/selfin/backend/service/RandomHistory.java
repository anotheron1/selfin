package ru.selfin.backend.service;

import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

/**
 * Случайная история одного человека — сразу в базу: записи и удалённые записи, обновления остатков (и дважды за день, и
 * задним числом), закрытые карты, кредитки, копилки с переездами на счёт и обратно, имущество и долги с привязанной
 * бронью. Нужна там, где два пути расчёта обязаны сойтись на любых данных, а не на придуманных под них.
 */
final class RandomHistory {

    private final JdbcTemplate jdbc;
    private final Random rnd;
    private final LocalDate today = LocalDate.now();
    private final LocalDate start;

    /** {@code months} полных месяцев до текущего; {@code anchored} — у основной карты остаток вводили. */
    RandomHistory(JdbcTemplate jdbc, long seed, int months, boolean anchored) {
        this.jdbc = jdbc;
        this.rnd = new Random(seed);
        this.start = YearMonth.from(today).minusMonths(months).atDay(1);
        clean();
        List<UUID> homes = accounts(anchored);
        List<UUID> funds = funds(homes);
        for (YearMonth ym = YearMonth.from(start); !ym.isAfter(YearMonth.from(today)); ym = ym.plusMonths(1)) {
            // Текущий месяц — и записи с датой впереди: точки графика идут дальше сегодняшнего дня.
            LocalDate end = ym.equals(YearMonth.from(today)) ? today.plusDays(40) : ym.atEndOfMonth();
            for (int i = 0; i < 12; i++) record(day(ym.atDay(1), end), funds);
        }
        // Хотелка без срока с суммой факта: до 04.10 такую могла записать ручка (спека 2026-10-04), база её допускает.
        jdbc.update("INSERT INTO financial_events (id, category_id, type, planned_amount, fact_amount, status, priority, event_kind, wishlist_status, created_at) "
                + "VALUES (gen_random_uuid(), ?, 'EXPENSE', 500, 500, 'PLANNED', 'LOW', 'PLAN', 'OPEN', ?)", category("EXPENSE"), at(start));
        capital(series(new BigDecimal("29978.00")), series(money(6_000)));
    }

    /** Та же история, но длиной 24 месяца: прошлое повторено раньше, последние семь месяцев не тронуты. */
    void lengthenFrom7To24Months() {
        LocalDate month = today.withDayOfMonth(1);
        String shift = " - make_interval(months => s.m)";
        String from = ", (VALUES (8), (17)) s(m) WHERE ";
        jdbc.update("INSERT INTO financial_events (id, date, category_id, type, fact_amount, status, is_deleted, target_fund_id, priority, event_kind, on_credit, created_at) "
                + "SELECT gen_random_uuid(), date" + shift + ", category_id, type, fact_amount, status, is_deleted, target_fund_id, priority, event_kind, on_credit, created_at" + shift
                + " FROM financial_events" + from + "event_kind = 'FACT' AND parent_event_id IS NULL AND date < ?", month);
        jdbc.update("INSERT INTO balance_checkpoints (id, date, amount, account_id, created_at) "
                + "SELECT gen_random_uuid(), date" + shift + ", amount, account_id, created_at" + shift
                + " FROM balance_checkpoints" + from + "date < ?", month);
        jdbc.update("INSERT INTO fund_transactions (id, fund_id, amount, transaction_date, is_deleted) "
                + "SELECT gen_random_uuid(), fund_id, amount, transaction_date" + shift + ", is_deleted"
                + " FROM fund_transactions" + from + "transaction_date < ?", month);
        jdbc.update("INSERT INTO capital_revaluations (id, item_id, value, valued_at, is_deleted, created_at) "
                + "SELECT gen_random_uuid(), item_id, value, valued_at" + shift + ", is_deleted, created_at" + shift
                + " FROM capital_revaluations" + from + "valued_at < ?", month);
    }

    private void clean() {
        for (String t : List.of("fund_transactions", "capital_revaluations", "capital_items", "financial_events",
                "recurring_rule", "fund_account_links", "target_funds", "balance_checkpoints")) {
            jdbc.update("DELETE FROM " + t);
        }
        jdbc.update("DELETE FROM accounts WHERE NOT is_default");
        // «Сделать основной» порядок карт не меняет: основная бывает в списке последней.
        jdbc.update("UPDATE accounts SET sort_order = 200 WHERE is_default");
    }

    /** Счета с остатками; ответ — те, на которых может лежать копилка. */
    private List<UUID> accounts(boolean anchored) {
        UUID main = jdbc.queryForObject("SELECT id FROM accounts WHERE is_default AND NOT is_deleted", UUID.class);
        UUID deposit = account("Вклад", "DEPOSIT", false, null), second = account("Вторая карта", "DEBIT", false, null);
        List<UUID> tracked = new ArrayList<>(List.of(deposit, second, account("Кредитка", "CREDIT", false, 300_000),
                account("Старая кредитка", "CREDIT", true, 100_000), account("Закрытая карта", "DEBIT", true, null)));
        if (anchored) tracked.add(main);
        for (UUID a : tracked) {
            for (LocalDate d = day(start, start.plusDays(40)); !d.isAfter(today); d = d.plusDays(1 + rnd.nextInt(50))) {
                checkpoint(a, d, at(d));
                if (rnd.nextInt(3) == 0) checkpoint(a, d, at(d));                 // дважды за день
                if (rnd.nextInt(5) == 0) checkpoint(a, d, at(day(d, today)));     // задним числом
            }
        }
        return List.of(deposit, second, main);
    }

    /** Копилки: конвертом, на счёте, с переездами между счетами и обратно в конверт; последняя — удалённая. */
    private List<UUID> funds(List<UUID> homes) {
        List<UUID> funds = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            UUID fund = UUID.randomUUID();
            funds.add(fund);
            jdbc.update("INSERT INTO target_funds (id, name, target_amount, current_balance, status, purchase_type, is_deleted) "
                    + "VALUES (?, ?, 100000, 0, 'FUNDING', 'SAVINGS', ?)", fund, "Копилка " + i, i == 5);
            if (i % 2 == 0) continue;
            LocalDate from = day(start, today), to = day(from, today);
            boolean stays = rnd.nextInt(3) == 0;
            link(fund, homes.get(rnd.nextInt(3)), from, stays ? null : to);
            if (!stays && rnd.nextBoolean()) link(fund, homes.get(rnd.nextInt(3)), to.plusDays(rnd.nextInt(20)), null);
        }
        return funds;
    }

    private void record(LocalDate d, List<UUID> funds) {
        int k = rnd.nextInt(10);
        String type = k < 2 ? "INCOME" : k < 5 ? "FUND_TRANSFER" : "EXPENSE";
        boolean deleted = rnd.nextInt(6) == 0, onPlan = rnd.nextInt(6) == 0, wish = k == 9 && rnd.nextInt(3) == 0;
        UUID fund = k >= 2 && k < 5 ? funds.get(rnd.nextInt(funds.size())) : null;
        BigDecimal amount = fund != null && rnd.nextInt(4) == 0 ? money(5_000).negate() : money(20_000);
        LocalDateTime created = at(d.isBefore(today) && rnd.nextInt(3) == 0 ? day(d, today) : d);
        jdbc.update("INSERT INTO financial_events (id, date, category_id, type, planned_amount, fact_amount, status, is_deleted, "
                        + "target_fund_id, priority, event_kind, wishlist_status, on_credit, created_at) "
                        + "VALUES (gen_random_uuid(), ?, ?, ?, ?, ?, 'EXECUTED', ?, ?, ?, ?, ?, ?, ?)",
                d, category(k < 2 ? "INCOME" : "EXPENSE"), type, onPlan || wish ? amount : null, amount, deleted, fund,
                wish ? "LOW" : "MEDIUM", onPlan || wish ? "PLAN" : "FACT", wish ? "OPEN" : null, k == 8 && !onPlan, created);
        if (fund != null) {
            jdbc.update("INSERT INTO fund_transactions (id, fund_id, amount, transaction_date, is_deleted) VALUES (gen_random_uuid(), ?, ?, ?, ?)",
                    fund, amount, d, deleted || rnd.nextInt(6) == 0);
        }
    }

    /** Бронь с повтором: прошлые строки оплачены записью, частью, на самой строке или без записи — остатком карты. */
    private UUID series(BigDecimal amount) {
        UUID rule = UUID.randomUUID(), category = category("EXPENSE");
        int dom = 1 + rnd.nextInt(28);
        jdbc.update("INSERT INTO recurring_rule (id, category_id, event_type, planned_amount, priority, description, frequency, day_of_month, start_date) "
                + "VALUES (?, ?, 'EXPENSE', ?, 'HIGH', 'Серия', 'MONTHLY', ?, ?)", rule, category, amount, dom, start);
        for (YearMonth ym = YearMonth.from(start); !ym.isAfter(YearMonth.from(today).plusMonths(3)); ym = ym.plusMonths(1)) {
            LocalDate d = ym.atDay(dom);
            UUID plan = UUID.randomUUID();
            int fate = d.isAfter(today) ? 3 : rnd.nextInt(4);
            jdbc.update("INSERT INTO financial_events (id, date, category_id, type, planned_amount, fact_amount, status, priority, event_kind, recurring_rule_id, rule_date, created_at) "
                            + "VALUES (?, ?, ?, 'EXPENSE', ?, ?, ?, 'HIGH', 'PLAN', ?, ?, ?)",
                    plan, d, category, amount, fate == 2 ? amount : null, fate == 0 || fate == 2 ? "EXECUTED" : "PLANNED", rule, d, at(start));
            if (fate > 1) continue;
            LocalDate paid = day(d.minusDays(3), d.plusDays(20).isAfter(today) ? today : d.plusDays(20));
            jdbc.update("INSERT INTO financial_events (id, date, category_id, type, fact_amount, status, is_deleted, priority, event_kind, parent_event_id, created_at) "
                            + "VALUES (gen_random_uuid(), ?, ?, 'EXPENSE', ?, 'EXECUTED', ?, 'MEDIUM', 'FACT', ?, ?)",
                    paid, category, fate == 0 ? amount : new BigDecimal("1500.50"), rnd.nextInt(6) == 0, plan, at(paid));
        }
        return rule;
    }

    /** Имущество (одно удалено) и долги: два — с привязанной бронью, один — только оценкой. */
    private void capital(UUID mortgage, UUID loan) {
        item("ASSET", false, null, null);
        item("ASSET", false, null, null);
        item("ASSET", true, null, null);
        item("LIABILITY", false, new BigDecimal("6"), mortgage);
        item("LIABILITY", false, BigDecimal.ZERO, loan);
        item("LIABILITY", false, null, null);
    }

    private void item(String kind, boolean deleted, BigDecimal rate, UUID rule) {
        UUID item = UUID.randomUUID();
        jdbc.update("INSERT INTO capital_items (id, kind, name, is_deleted, rate, payment_rule_id) VALUES (?, ?, 'Статья', ?, ?, ?)",
                item, kind, deleted, rate, rule);
        for (LocalDate d = day(start, start.plusDays(60)); !d.isAfter(today); d = d.plusDays(1 + rnd.nextInt(60))) {
            valuation(item, d, rnd.nextInt(5) == 0);
            if (rnd.nextInt(3) == 0) valuation(item, d, false);                   // дважды за день
        }
    }

    private void valuation(UUID item, LocalDate d, boolean deleted) {
        jdbc.update("INSERT INTO capital_revaluations (id, item_id, value, valued_at, is_deleted, created_at) VALUES (gen_random_uuid(), ?, ?, ?, ?, ?)",
                item, money(3_000_000), d, deleted, at(d));
    }

    private UUID account(String name, String kind, boolean deleted, Integer limit) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO accounts (id, name, kind, track_balance, credit_limit, is_deleted) VALUES (?, ?, ?, true, ?, ?)",
                id, name, kind, limit, deleted);
        return id;
    }

    private void checkpoint(UUID account, LocalDate d, LocalDateTime created) {
        jdbc.update("INSERT INTO balance_checkpoints (id, date, amount, account_id, created_at) VALUES (gen_random_uuid(), ?, ?, ?, ?)",
                d, money(200_000), account, created);
    }

    private void link(UUID fund, UUID account, LocalDate from, LocalDate to) {
        jdbc.update("INSERT INTO fund_account_links (id, fund_id, account_id, linked_from, linked_to) VALUES (gen_random_uuid(), ?, ?, ?, ?)",
                fund, account, from, to);
    }

    private UUID category(String type) {
        List<UUID> all = jdbc.queryForList("SELECT id FROM categories WHERE type = ? AND NOT is_deleted ORDER BY name LIMIT 4", UUID.class, type);
        return all.get(rnd.nextInt(all.size()));
    }

    private BigDecimal money(int max) {
        return BigDecimal.valueOf(1 + rnd.nextInt(max * 100), 2);
    }

    private LocalDate day(LocalDate from, LocalDate to) {
        return from.plusDays(rnd.nextInt((int) (to.toEpochDay() - from.toEpochDay()) + 1));
    }

    private LocalDateTime at(LocalDate d) {
        return d.atStartOfDay().plusSeconds(rnd.nextInt(86_399)).plusNanos(rnd.nextInt(999_999) * 1_000L);
    }
}
