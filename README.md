# Selfin

Личный финансовый директор для российской реальности. Отвечает на два вопроса: «сколько я могу потратить» и «дотяну ли до следующего дохода».

Статус: альфа, пет-проект. Java 21, Spring Boot 4, PostgreSQL, React и TypeScript.

## Что умеет

- **«Свободно до дохода».** Минимум траектории остатка за горизонт минус неприкосновенный запас, с разбивкой по строкам расчёта.
- **«Примерка».** Пересчёт «что если» для будущей покупки или взноса в копилку. Сценарий не попадает в журнал.
- **План и факт.** Частичные оплаты плана, сверка с банковским остатком, повторяющиеся платежи, копилки на общей карте и на отдельных счетах, капитал.
- **MCP-сервер.** Подключает к Selfin внешних ИИ-ассистентов: пятнадцать инструментов, чтение прогноза и запись плана и трат после подтверждения человеком.

Чего в продукте нет намеренно: бюджетов и лимитов по категориям, оценок «вы много тратите». Правила продукта — [`product-rules.md`](docs/product-rules.md).

## Архитектура

```mermaid
flowchart LR
  user([Браузер]) --> nginx
  nginx --> spa["React<br/>frontend/"]
  nginx -->|"/api"| api["Spring Boot<br/>backend/"]
  nginx -->|"/auth"| kc[Keycloak]
  kc -.->|вход| tg[Telegram]
  ai([ИИ-ассистент]) -->|stdio| mcp["MCP-сервер<br/>mcp/, локально"]
  mcp -->|"REST + токен человека"| api
  api -->|"роль selfin_app,<br/>владелец на каждом соединении"| db[("PostgreSQL<br/>RLS, Flyway")]
  kc --> kcdb[(БД Keycloak)]
  backup[Ночная копия] --> db
  backup --> kcdb
```

Ключевые решения:

| Решение | Где посмотреть |
|---|---|
| Единое ядро расчёта (Functional Core, Imperative Shell): общий движок для прогноза, «Примерки» и MCP | [`PocketEngine.java`](backend/src/main/java/ru/selfin/backend/service/PocketEngine.java), [`PocketSandboxService.java`](backend/src/main/java/ru/selfin/backend/service/PocketSandboxService.java) |
| Остатки не хранятся счётчиком: они выводятся из журнала (сверка с банком плюс записи после неё). Поэтому одновременные записи не теряют деньги, а правка старой записи сама меняет остаток | [`PocketEngine.java`](backend/src/main/java/ru/selfin/backend/service/PocketEngine.java) |
| Изоляция пользователей на уровне БД: Row-Level Security, составные внешние ключи владельца, проверка роли пула при старте (приложение не стартует с опасной ролью) | [`V32__row_level_security.sql`](backend/src/main/resources/db/migration/V32__row_level_security.sql), [`V33__owner_references.sql`](backend/src/main/resources/db/migration/V33__owner_references.sql), [`DatabaseRolesConfig.java`](backend/src/main/java/ru/selfin/backend/config/DatabaseRolesConfig.java) |
| Идемпотентная запись: `Idempotency-Key` и уникальность `(user_id, idempotency_key)` | [`FinancialEventService.java`](backend/src/main/java/ru/selfin/backend/service/FinancialEventService.java) |
| MCP: строгие JSON Schema, двухфазная запись (черновик, затем подтверждение), расчёты только на сервере | [`mcp/`](mcp/), [`EntryDraftService.java`](backend/src/main/java/ru/selfin/backend/service/EntryDraftService.java) |

## Как проверяется качество

- Интеграционные тесты на реальном PostgreSQL (Testcontainers), включая повторную выдачу соединения из пула.
- Изоляция людей — отдельный тест: двое заводят одинаковые данные, и тест пытается достать чужое через каждый REST-маршрут. Список маршрутов он берёт у самого Spring, так что новый маршрут без такой проверки сборку не пройдёт.
- Архитектурные тесты на ArchUnit: «сегодня» только из внедрённого `Clock`; ядро расчёта без Spring и JPA; слои сверху вниз — контроллер → сервис → репозиторий, сущности ни от кого из них не зависят; API не отдаёт JPA-сущности; деньги не уходят в `double` — ни переводом из `BigDecimal` вне статистики, ни полем в сущности или DTO; тест с контекстом Spring или Testcontainers называется `*IT`. Рядом — проверки по исходнику: единый источник формул, словарь пользовательских текстов.
- Мутационные проверки денежных исправлений: после фикса код намеренно ломают и убеждаются, что нужный тест падает. Вдобавок на каждом PR CI прогоняет PIT по изменённым классам бэка и пишет оценку мутаций в сводку прогона; локально — `./mvnw -Pmutation test-compile pitest:mutationCoverage` из `backend/`.
- CI проверяет миграции на данных, записанных старой версией через API, а не на пустой базе.
- Восстановление из копии проверяется отдельно: PostgreSQL и Keycloak, с повтором журнала удалений, чтобы удалённый после копии пользователь не вернулся.

## Как идёт разработка

Разработка идёт с ИИ-агентами по настроенному циклу: разбор → спецификация → сверка с правилами продукта → план → TDD → мутационная проверка → ревью другой моделью → приёмка владельцем. Каждое обсуждённое решение фиксируется письменно в репозитории — спецификации, планы спринтов, журнал решений, ретроспективы, — как переписка с заказчиком: на них ссылаются код, тесты и PR, их можно править и цитировать. Ворота в CI не пропускают PR с неотвеченным замечанием ревью и спецификацию без сверки с правилами продукта. Цикл целиком — роли, документы, проверки, мутации — в [docs/ai-sdlc.md](docs/ai-sdlc.md).

## Куда смотреть в коде

1. [`PocketEngine.java`](backend/src/main/java/ru/selfin/backend/service/PocketEngine.java) — чистое ядро «Свободно»: без Spring и базы, только данные на входе и расчёт на выходе.
2. [`DatabaseRolesConfig.java`](backend/src/main/java/ru/selfin/backend/config/DatabaseRolesConfig.java) и [`V32__row_level_security.sql`](backend/src/main/resources/db/migration/V32__row_level_security.sql) — RLS и отказ стартовать с ролью, которая её обходит.
3. [`TwoPeopleIsolationIT.java`](backend/src/test/java/ru/selfin/backend/TwoPeopleIsolationIT.java) — изоляция как инвариант на всех маршрутах.
4. [`mcp/`](mcp/) и [`EntryDraftService.java`](backend/src/main/java/ru/selfin/backend/service/EntryDraftService.java) — запись из ИИ-ассистента в две фазы, сериализуемая транзакция и блокировка на человека.
5. [`ci.yml`](.github/workflows/ci.yml) (джоба `migrations`) и [`ci-migrations.sh`](tools/ci-migrations.sh) — миграции на данных старой версии.
6. [`system-design.md`](docs/system-design.md) — устройство целиком: компоненты, изоляция людей, расчёт «Свободно», запись из MCP, копии и CI, со ссылками на код.

Документы — с [`docs/README.md`](docs/README.md): концепция, модель расчёта, правила продукта, решения. Процесс — [цикл разработки](docs/ai-sdlc.md) и, например, [ретроспектива спринта](docs/superpowers/specs/2026-09-26-sprint-retro.md).

## Известные ограничения

Здесь это записано прямо, чтобы не создавать ложных ожиданий:

- Продление повторяющихся платежей выполняется при чтении прогноза. При росте нагрузки его стоит вынести в фоновую задачу.
- Измеренных SLO, RPO и RTO нет. Один хост на Docker Compose.

## Запуск

Локальный стенд: PostgreSQL, Keycloak, бэк и фронт.

```bash
cp .env.example .env              # для локального стенда значения можно оставить пустыми
docker compose -f docker-compose.yml -f docker-compose.test.yml up -d --build
node tools/keycloak-token.mjs > /dev/null   # включает регистрацию в локальном Keycloak
```

Приложение — http://127.0.0.1:5174, вход — «Войти без Telegram», затем «Регистрация».

Тесты, из корня репозитория:

```bash
(cd backend && ./mvnw verify)           # юниты и интеграционные, нужен Docker
./backend/mvnw -f mcp/pom.xml verify    # MCP-сервер
(cd frontend && npm ci && npm test)
```

Подробнее: [`deploy/RESTORE.md`](deploy/RESTORE.md), [`mcp/README.md`](mcp/README.md).
