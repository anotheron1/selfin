-- Срез 6, ипотека в капитале (разбор s6-mortgage-capital, вариант В; ответы владельца 05.12): у долга — необязательная
-- годовая ставка и бронь с повтором, которая его гасит. С обоими долг тает на тело каждого платежа: в прошлом до
-- сегодня и вперёд. Без них — как раньше, стоит до «Переоценить».
--
-- Только новые пустые столбцы: строки не трогаются. Ссылка — составным ключом, как все с V33: проверка внешнего
-- ключа идёт в обход RLS, и одиночный пускал бы ссылку на бронь другого человека. Пустая ссылка проверку не проходит.
ALTER TABLE capital_items
    ADD COLUMN rate            NUMERIC(5, 2) CHECK (rate >= 0 AND rate < 100),
    ADD COLUMN payment_rule_id UUID;

ALTER TABLE capital_items
    ADD CONSTRAINT fk_capital_items_payment_rule_id
        FOREIGN KEY (user_id, payment_rule_id) REFERENCES recurring_rule (user_id, id);
