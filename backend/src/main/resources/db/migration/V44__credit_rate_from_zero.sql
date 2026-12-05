-- Срез 6, п. 4 (решение 78): «Частями» в «Решить» — ставка от нуля. 0 % — рассрочка: платёж — сумма на срок, без переплаты.
--
-- V8 пускал ставку копилки-кредита только больше нуля, и «В план» рассрочкой падал на проверке (409). Строки не
-- трогаются: ограничение только расширяется. Номер — V44: V42 в main, V43 занят #272 (MCP, этап Г).
-- Решено 05.12, ответ владельца — «А, миграция V44».
ALTER TABLE target_funds DROP CONSTRAINT target_funds_credit_rate_check;
ALTER TABLE target_funds ADD CONSTRAINT target_funds_credit_rate_check CHECK (credit_rate >= 0);
