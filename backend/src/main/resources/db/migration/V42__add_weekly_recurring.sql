-- V42: еженедельный повтор (WEEKLY) в recurring_rule.
-- Совместима с V16 (main V40 + V42) и с V41 (#270 fund_transfer_recurring):
-- обновляет только ограничения на frequency/month_of_year и добавляет nullable day_of_week (ISO 1=Пн..7=Вс),
-- не трогает event_type и сохраняет NOT NULL на day_of_month для обратной совместимости.

ALTER TABLE recurring_rule DROP CONSTRAINT recurring_rule_frequency_check;

ALTER TABLE recurring_rule
    ADD COLUMN day_of_week INTEGER CHECK (day_of_week BETWEEN 1 AND 7),
    ADD CONSTRAINT chk_recurring_frequency CHECK (frequency IN ('WEEKLY', 'MONTHLY', 'YEARLY')),
    ADD CONSTRAINT chk_weekly_no_month     CHECK (frequency <> 'WEEKLY' OR month_of_year IS NULL),
    ADD CONSTRAINT chk_weekly_day_of_week  CHECK (
        (frequency = 'WEEKLY' AND day_of_week IS NOT NULL)
        OR (frequency <> 'WEEKLY' AND day_of_week IS NULL)
    );

