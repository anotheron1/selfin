-- V48: хвосты данных. Спека: docs/superpowers/specs/2026-12-22-s11-data-tails-design.md

-- ANO-268: имя категории уникально только среди живых. Удалённая не возвращается (решение 96), а имя уступает:
-- CategoryService.archiveNamesake.
ALTER TABLE categories DROP CONSTRAINT uq_categories_owner_name;
CREATE UNIQUE INDEX uq_categories_owner_live_name ON categories (user_id, name) WHERE NOT is_deleted;

-- budget_snapshots: таблица без кода с 29.09.2026 (ANO-121). Снимки владелец решил сохранить (28.09): есть строки —
-- таблица остаётся с ними.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM budget_snapshots) THEN
        DROP TABLE budget_snapshots;
    END IF;
END $$;
