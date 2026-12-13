-- V46: серия помнит пропуск и сдвиг (П4 спринта 9, решение 84, ANO-266).
--
-- Перестройка серии («Изменить серию», «Этот и дальше») снимала неоплаченные строки и ставила новые на все даты
-- правила. Пропущенная человеком строка («Пропустить», «Удалить этот платёж», «Не было») возвращалась, а сдвинутая
-- «Изменить этот» вставала обратно на число правила. Следа у них не было: пропуск — такая же снятая строка, как снятая
-- самой перестройкой, сдвиг — обычная строка с другой датой.
--
-- rule_date — дата правила, с которой человек строку снял или сдвинул; NULL — строка стоит, как её поставило правило.
-- Перестройка по ней помнит период строки (неделю, месяц, год серии).
ALTER TABLE financial_events ADD COLUMN rule_date DATE;

-- Пропуски, сделанные до этой миграции. Снятая строка живой серии, в периоде которой у серии нет ни одной живой строки:
-- перестройка снимает строку только вместе с новой в том же периоде, а пустой период внутри срока серии оставляет только
-- человек. Сейчас в этом периоде платежа нет — и после перестройки не будет, «Свободно» не меняется.
-- Сдвиги до миграции не восстановить: строку, сдвинутую человеком, не отличить от строки прежнего числа серии.
UPDATE financial_events e
   SET rule_date = e.date
  FROM recurring_rule r
 WHERE r.id = e.recurring_rule_id
   AND e.is_deleted
   AND e.event_kind = 'PLAN'
   AND NOT r.is_deleted
   AND (r.end_date IS NULL OR e.date <= r.end_date)
   AND NOT EXISTS (
         SELECT 1 FROM financial_events l
          WHERE l.recurring_rule_id = e.recurring_rule_id
            AND NOT l.is_deleted
            AND date_trunc(CASE r.frequency WHEN 'WEEKLY' THEN 'week' WHEN 'YEARLY' THEN 'year' ELSE 'month' END, l.date)
              = date_trunc(CASE r.frequency WHEN 'WEEKLY' THEN 'week' WHEN 'YEARLY' THEN 'year' ELSE 'month' END, e.date));
