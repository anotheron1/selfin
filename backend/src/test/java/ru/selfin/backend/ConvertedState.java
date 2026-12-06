package ru.selfin.backend;

import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Хотелка, сконвертированная прежней ручкой {@code /wishlist/items/{id}/convert}. Ручку сняли (решение «Решить» — одна
 * запись {@code /fix}), а такие строки лежат в живых данных — и их поведение проверяется. {@code fix} их не заводит:
 * плана из хотелки и копилки-копии без взносов у него нет, поэтому строки пишутся прямо в базу — как их писала конверсия.
 */
final class ConvertedState {

    private ConvertedState() {
    }

    /**
     * Хотелка → план покупки: бронь (HIGH, ANO-215) без статуса хотелки, сумма, категория и имя — хотелки;
     * хотелка — FIXED со ссылкой на план.
     *
     * @param date срок плана; {@code null} — срок хотелки
     * @return id плана
     */
    static String toPlan(JdbcTemplate jdbc, Object wishId, LocalDate date) {
        String planId = UUID.randomUUID().toString();
        one(jdbc.update("""
                INSERT INTO financial_events
                    (id, user_id, date, category_id, type, planned_amount, status, is_deleted, description,
                     created_at, priority, event_kind)
                SELECT ?::uuid, user_id, COALESCE(?::date, date), category_id, 'EXPENSE', planned_amount, 'PLANNED', FALSE,
                       description, now(), 'HIGH', 'PLAN'
                FROM financial_events WHERE id = ?::uuid
                """, planId, date, wishId.toString()));
        one(jdbc.update("UPDATE financial_events SET wishlist_status = 'FIXED', converted_to_event_id = ?::uuid WHERE id = ?::uuid",
                planId, wishId.toString()));
        return planId;
    }

    /**
     * Хотелка → копилка-копия: накопление без взносов на сумму хотелки к её сроку, FIXED; хотелка — FIXED со ссылкой.
     *
     * @return id копилки
     */
    static String toFund(JdbcTemplate jdbc, Object wishId) {
        String fundId = UUID.randomUUID().toString();
        one(jdbc.update("""
                INSERT INTO target_funds
                    (id, user_id, name, target_amount, target_date, current_balance, status, purchase_type,
                     wishlist_status, is_deleted, created_at)
                SELECT ?::uuid, user_id, description, planned_amount, date, 0, 'FUNDING', 'SAVINGS', 'FIXED', FALSE, now()
                FROM financial_events WHERE id = ?::uuid
                """, fundId, wishId.toString()));
        one(jdbc.update("UPDATE financial_events SET wishlist_status = 'FIXED', converted_to_fund_id = ?::uuid WHERE id = ?::uuid",
                fundId, wishId.toString()));
        return fundId;
    }

    /** Неверный id хотелки — не тихий id несуществующей строки, а падение подготовки. */
    private static void one(int rows) {
        if (rows != 1) throw new IllegalStateException("ожидалась одна строка, задето " + rows);
    }
}
