# System Design: Selfin

Как Selfin устроен сейчас: компоненты, путь запроса, изоляция людей, расчёт остатков и «Свободно», запись из ИИ-ассистента, копии, CI. Состояние — `main` на 18.12.2026. Документ заменяет мартовский «Личный платёжный календарь»: тот описывал замысел до входа через Keycloak, изоляции в базе и MCP.

Что умеет продукт — в [README](../../README.md), правила продукта — в [`2026-09-01-product-rules.md`](../superpowers/specs/2026-09-01-product-rules.md). У каждого утверждения ниже — ссылка на код. Подробности и причины решений — в спеках, список в разделе 10.

## 1. Компоненты

```mermaid
flowchart LR
  user([Браузер]) --> nginx
  nginx --> spa["React<br/>frontend/"]
  nginx -->|"/api"| api["Spring Boot<br/>backend/"]
  nginx -->|"/auth"| kc[Keycloak]
  kc -.->|вход| tg[Telegram]
  ai([ИИ-ассистент]) -->|stdio| mcp["MCP-сервер<br/>mcp/, локально"]
  mcp -->|"REST + токен человека"| api
  ai -.->|"HTTPS /mcp, OAuth"| nginx
  nginx -.->|"/mcp"| mcpr["MCP-сервер<br/>профиль mcp"]
  mcpr -.->|"REST + токен после обмена"| api
  api -->|"роль selfin_app,<br/>владелец на каждом соединении"| db[("PostgreSQL<br/>RLS, Flyway")]
  kc --> kcdb[(БД Keycloak)]
  backup[Ночная копия] --> db
  backup --> kcdb
```

Схема — та же, что в README, плюс удалённое подключение MCP пунктиром: его контейнер включается профилем Compose `mcp` ([`deploy/docker-compose.yml`](../../deploy/docker-compose.yml)).

| Компонент | Что делает | Где |
|---|---|---|
| Внешний nginx | HTTPS с сертификатом Let's Encrypt; передаёт запросы nginx экранов на `127.0.0.1` | [`deploy/nginx/selfin.conf.template`](../../deploy/nginx/selfin.conf.template) |
| nginx экранов | отдаёт сборку React; `/api/`, `/oauth2/`, `/login/oauth2/`, `/logout` — бэку, `/auth/` — Keycloak; `/mcp`, метаданные OAuth `/.well-known/oauth-protected-resource` и регистрацию OAuth-клиентов — MCP-серверу | [`frontend/nginx.conf`](../../frontend/nginx.conf) |
| Фронт | React 18, TypeScript, Vite | [`frontend/package.json`](../../frontend/package.json) |
| Бэк | Java 21, Spring Boot 4.0.3, Hibernate, Flyway | [`backend/pom.xml`](../../backend/pom.xml) |
| Keycloak 26.8.0 | вход; Telegram подключён к нему как поставщик OIDC | [`keycloak/selfin-realm.json`](../../keycloak/selfin-realm.json), версия — [`deploy/docker-compose.yml`](../../deploy/docker-compose.yml) |
| PostgreSQL 15 | два экземпляра: база `selfin` и база Keycloak | [`deploy/docker-compose.yml`](../../deploy/docker-compose.yml) |
| MCP-сервер | пятнадцать инструментов для ИИ-ассистента; в бэк ходит по REST | [`mcp/`](../../mcp/) |
| Копии | ночной `pg_dump` обеих баз | [`deploy/backup/`](../../deploy/backup/) |

Всё стоит на одном хосте. В Docker Compose — всё, кроме внешнего nginx и таймера выкатки: это службы самого хоста ([`deploy/nginx/selfin.conf.template`](../../deploy/nginx/selfin.conf.template), [`deploy/systemd/`](../../deploy/systemd/)). Наружу смотрит только внешний nginx: порт nginx экранов и консоль администратора Keycloak опубликованы на `127.0.0.1`, базы не опубликованы вовсе ([`deploy/docker-compose.yml`](../../deploy/docker-compose.yml)). Консоль администратора Keycloak, реалм `master` и консоль учётной записи снаружи закрыты: nginx отвечает на них 404 ([`frontend/nginx.conf`](../../frontend/nginx.conf)).

## 2. Путь запроса

### 2.1. Вход из браузера

Токены держит бэк, у браузера — только cookie сеанса ([`SecurityConfig.java`](../../backend/src/main/java/ru/selfin/backend/config/SecurityConfig.java)):

1. Человек отмечает согласие на обработку данных. Без отметки адрес входа возвращает на экран входа (`ConsentBeforeKeycloak`).
2. Бэк ведёт в Keycloak; кнопка «Войти через Telegram» ведёт сразу к Telegram (`ProviderHint`).
3. Keycloak возвращает человека на бэк (`oauth2Login`), бэк открывает сеанс на 30 дней (`LongSessionAfterSignIn`, `server.servlet.session.cookie.max-age` в [`application.properties`](../../backend/src/main/resources/application.properties)).
4. Записи из браузера защищены от CSRF: токен лежит в cookie `XSRF-TOKEN`, фронт возвращает его заголовком `X-XSRF-TOKEN`.

Запрос к `/api/**` без сеанса получает 401, а не переадресацию на вход: так фронт видит, что пора входить.

### 2.2. Запрос к API

У бэка две цепочки фильтров ([`SecurityConfig.java`](../../backend/src/main/java/ru/selfin/backend/config/SecurityConfig.java)):

* запрос с заголовком `Authorization` — скрипты, CI и MCP. Без сеанса и CSRF; Spring проверяет у токена подпись, срок, издателя и аудиторию `selfin`;
* остальные запросы — браузер с сеансом.

В обеих цепочках после авторизации стоит [`OwnerFilter`](../../backend/src/main/java/ru/selfin/backend/config/OwnerFilter.java). Он находит владельца запроса через [`OwnerService`](../../backend/src/main/java/ru/selfin/backend/service/OwnerService.java): `sub` из токена Keycloak сопоставляется со строкой `users` по `external_id`. Незнакомого человека без согласия бэк не заводит и отвечает 403 с кодом `CONSENT_REQUIRED`. Исключение одно — `sub` из настройки `selfin.owner-sub`: он без согласия привязывается к синтетическому владельцу, хозяину данных, заведённых до входа ([`V31`](../../backend/src/main/resources/db/migration/V31__owner_in_data.sql)). Владелец лежит в `OwnerContext` до конца запроса, и по нему пул соединений настраивает базу (раздел 3.2).

### 2.3. ИИ-ассистент через MCP

У MCP-сервера два режима ([`SelfinMcp.java`](../../mcp/src/main/java/ru/selfin/mcp/SelfinMcp.java), метод `main`).

**Локально, по stdio.** Ассистент запускает MCP-сервер у себя. Адрес бэка и токен человека приходят из окружения — `SELFIN_MCP_BASE_URL` и `SELFIN_MCP_ACCESS_TOKEN`. С этим токеном MCP ходит в REST бэка по той же цепочке с `Authorization`, что и скрипты.

**Удалённо, по HTTPS** ([`RemoteMcp.java`](../../mcp/src/main/java/ru/selfin/mcp/RemoteMcp.java)): адрес `/mcp`, вход OAuth через Keycloak. Чтение и запись — отдельные разрешения `selfin-mcp:read` и `selfin-mcp:write`. Токен клиента MCP обменивает в Keycloak на токен с аудиторией `selfin` для того же человека и того же сеанса входа — и с ним идёт в REST бэка ([`KeycloakAccess.java`](../../mcp/src/main/java/ru/selfin/mcp/KeycloakAccess.java), обмен токенов OAuth).

В обоих режимах MCP — клиент того же REST, что и фронт, поэтому изоляция и проверки бэка действуют и на него. «Свободно» и примерку MCP сам не считает: берёт их из `GET /api/v1/pocket` и `POST /api/v1/pocket/sandbox` ([`SelfinClient.java`](../../mcp/src/main/java/ru/selfin/mcp/SelfinClient.java)). Запись из MCP — в разделе 6.2.

## 3. Изоляция людей

Чужие строки отсекает база, а не только код приложения. Защита в три слоя.

### 3.1. Row-Level Security

Миграция [`V32__row_level_security.sql`](../../backend/src/main/resources/db/migration/V32__row_level_security.sql):

* функция `current_owner()` читает переменную сеанса `selfin.user_id`. Пустая строка превращается в `NULL`, а с `NULL` не совпадает ни одна строка: без владельца нет ни чтения, ни записи;
* на каждой таблице с владельцем — политика `owner_rows`: `USING (user_id = current_owner()) WITH CHECK (user_id = current_owner())`;
* приложение ходит ролью `selfin_app`, и политики на неё действуют. Суперпользователь и владелец таблиц RLS обходят, поэтому владелец таблиц — это роль миграций, а не приложения. `FORCE ROW LEVEL SECURITY` не ставится: миграция данных должна видеть все строки;
* таблица `users` — без RLS: в ней бэк ищет владельца запроса, ещё его не зная.

Намеренное исключение одно: функция `expire_entry_drafts()` объявлена `SECURITY DEFINER` и работает в обход RLS ([`V43`](../../backend/src/main/resources/db/migration/V43__entry_drafts.sql)). Бэк вызывает её раз в минуту без владельца (`EntryDraftService.expireStoredDrafts`): она помечает истёкшими черновики MCP всех людей и стирает их снимки.

Таблицы, добавленные позже, заводятся с той же политикой — например, `visit_days` ([`V36`](../../backend/src/main/resources/db/migration/V36__visit_days.sql)), `entry_drafts` ([`V43`](../../backend/src/main/resources/db/migration/V43__entry_drafts.sql)), `mcp_write_usage` ([`V46`](../../backend/src/main/resources/db/migration/V46__mcp_write_quota.sql)). Что политика есть у каждой таблицы с владельцем, проверяет [`RowLevelSecurityIT`](../../backend/src/test/java/ru/selfin/backend/RowLevelSecurityIT.java), тест `everyOwnerTableIsGuarded`.

### 3.2. Две роли и владелец на каждом соединении

Всё это — в [`DatabaseRolesConfig.java`](../../backend/src/main/java/ru/selfin/backend/config/DatabaseRolesConfig.java):

* миграции Flyway идут отдельным источником данных под учётной записью из `spring.datasource.*` — это владелец таблиц;
* пул приложения получает роль `selfin_app` (`selfin.db.app-username`). Пароль этой роли бэк ставит сам после каждого прогона миграций при старте (`appRolePassword`), значение берёт из `selfin.db.app-password`;
* пул обёрнут в `OwnerAwareDataSource`. При **каждой выдаче** соединения он выполняет `set_config('selfin.user_id', <владелец>, false)`, а без владельца ставит пустую строку. Каждая выдача перезаписывает прежнее значение, и соединение, вернувшееся в пул, не унесёт владельца в чужой запрос. Значение ставится при выдаче, а не при открытии транзакции: ленивые загрузки после транзакции идут на соединении вне её.

**Проверка роли при старте** (`appRoleGuard` → `requireRowLevelSecurityRole`). После миграций и до старта веб-сервера бэк смотрит, под какой ролью на самом деле работает пул. Если это суперпользователь, роль с `BYPASSRLS` или владелец таблицы с `user_id` (в том числе через членство в роли-владельце), приложение не стартует. Выключателя у проверки нет: при такой ошибке настройки политики на месте, а защиты нет, и ни один тест этого не увидит — CI проверяет свою настройку, а не серверную.

Что пул не уносит владельца между запросами, проверяет `RowLevelSecurityIT.poolDoesNotCarryOwner` на пуле из одного соединения.

### 3.3. Второй слой: схема и Hibernate

Миграция [`V33__owner_references.sql`](../../backend/src/main/resources/db/migration/V33__owner_references.sql):

* каждая ссылка между таблицами — составной внешний ключ `(user_id, id)`. Postgres проверяет внешний ключ в обход RLS, и одиночный ключ позволил бы сослаться на строку другого человека;
* `user_id` по умолчанию — `current_owner()`. Строка, вставленная без владельца сеанса, упирается в `NOT NULL`, а не достаётся кому-то молча.

У Hibernate свой фильтр ([`OwnerTenantConfig.java`](../../backend/src/main/java/ru/selfin/backend/config/OwnerTenantConfig.java)). У сущностей есть поле `@TenantId`: ко всем их запросам, загрузке по id и ленивым связям Hibernate дописывает `user_id = владелец`, а при вставке ставит владельца сам. Без владельца арендатор — «никто», нулевой UUID: ни одной строки, а запись упрётся во внешний ключ на `users`.

Уникальности тоже действуют в пределах владельца ([`V31__owner_in_data.sql`](../../backend/src/main/resources/db/migration/V31__owner_in_data.sql)): имя категории, ключ настройки, ключ идемпотентности. Глобальная уникальность связывала бы людей: вставка с чужим ключом падала бы и выдавала, что такой ключ у кого-то уже есть.

### 3.4. Как проверяется

[`TwoPeopleIsolationIT`](../../backend/src/test/java/ru/selfin/backend/TwoPeopleIsolationIT.java): двое заводят через API одинаковые данные, и тест проверяет, что ни одна ручка не отдаёт и не меняет чужое, а на чужой id отвечает как на несуществующий: обычно 404, на ссылку на чужую строку в теле запроса — 409 от составного ключа. Список ручек тест сверяет с картой маршрутов Spring: новая ручка без такой проверки тест не проходит.

## 4. Данные

* PostgreSQL 15. Схемой управляет Flyway ([`db/migration/`](../../backend/src/main/resources/db/migration/)), Hibernate схему только сверяет: `spring.jpa.hibernate.ddl-auto=validate` ([`application.properties`](../../backend/src/main/resources/application.properties)).
* Деньги — `NUMERIC(19, 2)` в базе ([`V1__init.sql`](../../backend/src/main/resources/db/migration/V1__init.sql)) и `BigDecimal` в коде ([`PocketEngine.java`](../../backend/src/main/java/ru/selfin/backend/service/PocketEngine.java)). Правила ArchUnit запрещают поля `double` и `float` в сущностях, DTO и контроллерах, а `BigDecimal.doubleValue()` пускают только в статистику ([`ArchitectureRulesTest.java`](../../backend/src/test/java/ru/selfin/backend/architecture/ArchitectureRulesTest.java)).
* Удаление мягкое: столбец `is_deleted`, в сущностях — поле `deleted` (например, [`FinancialEvent.java`](../../backend/src/main/java/ru/selfin/backend/model/FinancialEvent.java)).
* «Сегодня» бэк берёт из бина `Clock` ([`AppConfig.java`](../../backend/src/main/java/ru/selfin/backend/config/AppConfig.java)); в сервисах и контроллерах это держит правило ArchUnit ([`ArchitectureRulesTest.java`](../../backend/src/test/java/ru/selfin/backend/architecture/ArchitectureRulesTest.java)). Зона контейнера бэка — `Europe/Moscow` ([`deploy/docker-compose.yml`](../../deploy/docker-compose.yml)).
* Журнал удалений людей — таблица `ops.deletions` в отдельной схеме ([`V35__deletion_journal.sql`](../../backend/src/main/resources/db/migration/V35__deletion_journal.sql)). Права `selfin_app` есть только на схему `public`, поэтому приложению журнал недоступен. Зачем он — раздел 7.
* Таблица `budget_snapshots` осталась без кода. «Снимки бюджета» убраны 29.09.2026 (ANO-121, [`2026-09-29-budget-snapshots-removed-design.md`](../superpowers/specs/2026-09-29-budget-snapshots-removed-design.md)), а таблицу и её строки владелец решил оставить. Владельца строк у неё нет ([`V31`](../../backend/src/main/resources/db/migration/V31__owner_in_data.sql)), у `selfin_app` к ней нет доступа ([`V32`](../../backend/src/main/resources/db/migration/V32__row_level_security.sql)).

## 5. Остатки, прогноз и «Свободно»

### 5.1. Остаток выводится из журнала

Счётчика остатка нет: у счёта нет столбца с балансом ([`Account.java`](../../backend/src/main/java/ru/selfin/backend/model/Account.java)). Остаток считается при каждом чтении: последняя сверка с банком плюс записи после неё. Правило «остаток счёта на дату» живёт в одном месте — [`AccountBalanceService.java`](../../backend/src/main/java/ru/selfin/backend/service/AccountBalanceService.java). Какие записи уже вошли в число из банка, решает [`AnchorWindow.java`](../../backend/src/main/java/ru/selfin/backend/service/AnchorWindow.java): записи с датой после сверки прибавляются всегда, с датой раньше неё — никогда. Записи, датированные днём сверки, прибавляются, только если внесены после её ввода: в число из банка они попасть не могли.

Что это даёт:

* одновременные записи не теряют деньги: общего счётчика, который читают, меняют и пишут обратно, нет — каждая запись остаётся своей строкой;
* правка или удаление старой записи сами меняют остаток, пересчитывать нечего.

У записей журнала нет поля счёта. Они двигают основной счёт — кроме расходов «в кредит» и переводов в копилку, у которой нет своего счёта (`AnchorWindow.balanceEffect`). Остальные счета двигаются сверками и переводами в свою копилку ([`AccountBalanceService.java`](../../backend/src/main/java/ru/selfin/backend/service/AccountBalanceService.java)).

Исключение — копилка без своего счёта: её остаток хранится в столбце `target_funds.current_balance` ([`TargetFund.java`](../../backend/src/main/java/ru/selfin/backend/model/TargetFund.java)). При каждом движении поле пересчитывается заново суммой её движений (`TargetFundService.settleEnvelope`, [`TargetFundService.java`](../../backend/src/main/java/ru/selfin/backend/service/TargetFundService.java)), а сами движения — отдельные строки `fund_transactions`. Движения, правка и удаление одной копилки идут по очереди: первым делом каждое берёт `pg_advisory_xact_lock` по владельцу и копилке (`TargetFundRepository.lockFund`, [`TargetFundRepository.java`](../../backend/src/main/java/ru/selfin/backend/repository/TargetFundRepository.java)). Без очереди два одновременных движения считали сумму, не видя друг друга, поле получало число последнего, а два снятия проходили проверку «столько есть» и уводили копилку в минус. Эту гонку проверяет [`ConcurrentFundMovesIT`](../../backend/src/test/java/ru/selfin/backend/ConcurrentFundMovesIT.java). Без очереди остались записи хотелки: статус, параметры примерки, «Решить», удаление артефакта. Деньги они не двигают, но, совпав с переводом в доли секунды, вернут полю прежнее число — до следующего движения этой копилки.

### 5.2. «Свободно» — чистое ядро

[`PocketEngine.java`](../../backend/src/main/java/ru/selfin/backend/service/PocketEngine.java) не обращается ни к базе, ни к Spring: данные на входе, расчёт на выходе. Это держит правило ArchUnit `coreWithoutSpringAndJpa` ([`ArchitectureRulesTest.java`](../../backend/src/test/java/ru/selfin/backend/architecture/ArchitectureRulesTest.java)). Формула: «Свободно» — минимум прогнозной траектории остатка за горизонт минус буфер. Буфер — сумма «сколько держать» у неприкосновенного запаса, если запас лежит на основной карте; запас на своём счёте с карт не вычитается ([`PocketInputAssembler.java`](../../backend/src/main/java/ru/selfin/backend/service/PocketInputAssembler.java), шаг 5). К результату прилагается разбивка по строкам расчёта, и она сходится с минимумом — инвариант записан в описании класса `PocketEngine`.

Горизонт выбирает [`PocketInputAssembler.java`](../../backend/src/main/java/ru/selfin/backend/service/PocketInputAssembler.java): до следующего дохода, до второго дохода, на N месяцев или до даты, но не дальше конца 36-го месяца ([`PocketScope.java`](../../backend/src/main/java/ru/selfin/backend/dto/pocket/PocketScope.java)). Доход ищется на 92 дня вперёд. Не нашлось ни одного — горизонт 30 дней; не нашлось второго — горизонт до первого дохода, но не короче 30 дней. В обоих случаях в ответе есть пометка.

Вход для движка собирает один код:

* `GET /api/v1/pocket` — [`PocketService.java`](../../backend/src/main/java/ru/selfin/backend/service/PocketService.java): сборка входа и движок;
* `POST /api/v1/pocket/sandbox`, «Примерка» — [`PocketSandboxService.java`](../../backend/src/main/java/ru/selfin/backend/service/PocketSandboxService.java): тот же вход плюс примеряемые строки, движок дважды — до и после. Своей математики у примерки нет, её транзакция — только на чтение;
* `GET /api/v1/strategy/timeline`, прогноз на годы вперёд, — [`BaselineTimelineBuilder.java`](../../backend/src/main/java/ru/selfin/backend/service/BaselineTimelineBuilder.java): тот же сборщик и движок с горизонтом до даты;
* черновики MCP считают «Свободно» до и после записи через тот же `PocketService` ([`EntryDraftPocket.java`](../../backend/src/main/java/ru/selfin/backend/service/EntryDraftPocket.java)).

Перед расчётом сборщик продлевает бессрочные повторяющиеся платежи до конца 36-го месяца (шаг 0 в `PocketInputAssembler.build`). Продление пишет в базу в своей транзакции (`REQUIRES_NEW`, [`RecurringRuleService.java`](../../backend/src/main/java/ru/selfin/backend/service/RecurringRuleService.java)) — и при чтении «Свободно», и при примерке. Если продление упало, сбой пишется в журнал как ошибка, а недописанные строки серий считаются в памяти, так что прогноз их не теряет (`RecurringRuleService.unsavedOccurrences`). Продление при чтении — известное ограничение, раздел 9.

## 6. Запись

### 6.1. Идемпотентность

Заголовок `Idempotency-Key` (UUID) требуют ручки, которые пишут в журнал планы, траты, доходы и переводы в копилки: `POST /api/v1/events`, `/events/facts`, `/events/{planId}/facts` ([`FinancialEventController.java`](../../backend/src/main/java/ru/selfin/backend/controller/FinancialEventController.java)) и `POST /api/v1/funds/{id}/transfer` ([`TargetFundController.java`](../../backend/src/main/java/ru/selfin/backend/controller/TargetFundController.java)), а также черновики MCP (раздел 6.2). Повтор с тем же ключом возвращает уже записанное, второй записи нет: сервис ищет запись по ключу до вставки ([`FinancialEventService.java`](../../backend/src/main/java/ru/selfin/backend/service/FinancialEventService.java), для перевода — [`TargetFundService.java`](../../backend/src/main/java/ru/selfin/backend/service/TargetFundService.java)). Сверки, хотелки, счета, категории, копилки и предметы капитала создаются без ключа.

От гонки двух одинаковых запросов страхует база: уникальность `(user_id, idempotency_key)` у `financial_events` и `fund_transactions` с миграции [`V31`](../../backend/src/main/resources/db/migration/V31__owner_in_data.sql). Второй из пары упирается в неё, и бэк отвечает 409; ключ не той формы — 400 ([`GlobalExceptionHandler.java`](../../backend/src/main/java/ru/selfin/backend/config/GlobalExceptionHandler.java)).

Фронт держит один ключ, пока человек повторяет ту же запись ([`attemptKey.ts`](../../frontend/src/lib/attemptKey.ts)). Ответ потерялся, человек жмёт снова — уходит тот же ключ, и бэк вернёт записанное. Данные поменялись или запись удалась — ключ новый.

### 6.2. Запись из MCP — в две фазы

Ни один инструмент записи не пишет сразу. Сначала черновик, потом подтверждение человека в форме MCP-клиента (elicitation, [`SelfinMcp.java`](../../mcp/src/main/java/ru/selfin/mcp/SelfinMcp.java)), и только после этого запись. Путей два.

**План** (`prepare_plan` → `save_plan`). Черновик держит сам MCP-сервер. После согласия в форме строки уходят в `POST /api/v1/events`, у каждой свой `Idempotency-Key` ([`PlanTools.java`](../../mcp/src/main/java/ru/selfin/mcp/PlanTools.java), [`SelfinClient.java`](../../mcp/src/main/java/ru/selfin/mcp/SelfinClient.java)).

**Траты, доходы, взносы и сверки** (`prepare_entries` → `commit_entries`, а также `prepare_fact` → `save_fact`). Черновик хранит бэк — [`EntryDraftService.java`](../../backend/src/main/java/ru/selfin/backend/service/EntryDraftService.java), таблица `entry_drafts` ([`V43`](../../backend/src/main/resources/db/migration/V43__entry_drafts.sql)):

1. `POST /api/v1/entry-drafts` с `Idempotency-Key` — ключом попытки ([`EntryDraftController.java`](../../backend/src/main/java/ru/selfin/backend/controller/EntryDraftController.java)). Бэк применяет пачку внутри точки сохранения и откатывает её ([`EntryDraftSavepoint.java`](../../backend/src/main/java/ru/selfin/backend/service/EntryDraftSavepoint.java)). Так получаются совпадения с уже записанным и «Свободно» до и после, а в журнал ничего не попадает. Черновик живёт 24 часа. Тот же ключ попытки с другим содержимым — 409.
2. MCP показывает пачку в форме. Отказ закрывает черновик.
3. `POST /api/v1/entry-drafts/{id}/commit`: бэк применяет пачку заново и сверяет результат с сохранённым снимком. Если за это время что-то изменилось или наступил другой день — 409 `stale`, и человек подтверждает свежую версию. Совпало — записи ложатся одной транзакцией. Повторное подтверждение сохранённого черновика возвращает ту же квитанцию.
4. Отмена (`undo_entry`) тоже идёт через предпросмотр: бэк показывает, что снимется, и отменяет, только если результат с тех пор не изменился (`previewToken`).

Каждая операция с черновиком идёт в транзакции `SERIALIZABLE` и первым делом берёт `pg_advisory_xact_lock` по владельцу (`EntryDraftService.transaction`): операции одного человека идут по одной. При конфликте сериализации, взаимной блокировке или нарушении уникальности транзакция повторяется — всего до четырёх попыток, потом 503 `retry_same_draft`.

Ограничения удалённого режима ([`RemoteMcp.java`](../../mcp/src/main/java/ru/selfin/mcp/RemoteMcp.java), [`McpWriteQuota.java`](../../backend/src/main/java/ru/selfin/backend/service/McpWriteQuota.java), [`frontend/nginx.conf`](../../frontend/nginx.conf)):

* на человека — 60 вызовов инструментов в минуту, 12 новых сессий в минуту, 8 открытых сессий;
* инструменты записи — только с разрешением `selfin-mcp:write`;
* записать можно не больше 300 строк в день на человека (таблица `mcp_write_usage`, [`V46`](../../backend/src/main/resources/db/migration/V46__mcp_write_quota.sql)); квота считается только для токенов удалённого MCP (`azp = selfin-mcp`);
* регистрацию OAuth-клиентов nginx пропускает через проверку в MCP и ограничивает: 3 запроса в минуту с одного адреса (всплеск — до 4 сверх) и 12 со всех (всплеск — до 8), сверх — 429.

Входные схемы всех пятнадцати инструментов запрещают лишние поля — `additionalProperties: false` ([`SelfinMcp.java`](../../mcp/src/main/java/ru/selfin/mcp/SelfinMcp.java)).

## 7. Копии и восстановление

Контейнер `backup` ([`deploy/backup/`](../../deploy/backup/)) каждую ночь в 03:30 по Москве ([`crontab`](../../deploy/backup/crontab)) снимает `pg_dump` обеих баз — сначала `selfin`, потом Keycloak — и манифест: версию бэка, число строк и отпечаток каждой таблицы ([`backup`](../../deploy/backup/backup), [`manifest.sql`](../../deploy/backup/manifest.sql)). Копия пишется во временный скрытый каталог и переименовывается, когда снято всё, поэтому в каталоге копий лежат только целые копии.

Режим задаётся явно переменной `SELFIN_BACKUP_MODE`, без неё скрипт отказывает:

* `local` — копии только на сервере, открытым текстом, до 7 дней. С этим режимом сервер запускается ([`deploy/RESTORE.md`](../../deploy/RESTORE.md));
* `external` — каждый файл шифруется открытым ключом `age` и уходит во внешнее хранилище S3 через `rclone`, там хранится 28 дней; на сервере зашифрованные копии — до 7 дней. Включить его — задача ANO-239; пока она не сделана, копии живут только на том же сервере.

Обновление сервера начинается с копии: не снялась копия — обновления нет ([`deploy/update.sh`](../../deploy/update.sh)).

**Журнал удалений.** Когда человека удаляют ([`tools/delete-person.mjs`](../../tools/delete-person.mjs)), его `sub` и id пишутся в `ops.deletions` той же транзакцией ([`V35`](../../backend/src/main/resources/db/migration/V35__deletion_journal.sql)). После восстановления удаления повторяются, иначе человек, удалённый после копии, вернулся бы. Записи журнала живут меньше 30 дней (функция `journal` в [`backup`](../../deploy/backup/backup)), поэтому копия внешнего хранилища старше 28 дней для восстановления не годится ([`deploy/RESTORE.md`](../../deploy/RESTORE.md), раздел 1).

Восстановление — по шагам [`deploy/RESTORE.md`](../../deploy/RESTORE.md): остановить выкатку, выбрать копию, восстановить обе базы ([`restore`](../../deploy/backup/restore)), запустить [`tools/restore-check.mjs`](../../tools/restore-check.mjs). Проверка сверяет таблицы с манифестом копии, ищет у каждого человека учётную запись в Keycloak и повторяет удаления — из журнала копии и из журнала владельца.

## 8. CI и выкатка

### 8.1. Ворота CI

[`.github/workflows/ci.yml`](../../.github/workflows/ci.yml) на каждом PR:

| Джоба | Что проверяет |
|---|---|
| `frontend` | типы (`tsc`) и тесты Vitest |
| `tools` | тесты скриптов из `tools/` — ворот, копий, удаления человека, выкатки и других |
| `specs` | изменённая спека `docs/superpowers/specs/*-design.md` содержит раздел «Правила продукта — сверка», а если в ней есть замер — ещё и «Как мерил» ([`tools/spec-check.mjs`](../../tools/spec-check.mjs)) |
| `backend` | `mvnw verify` — юниты (в том числе правила ArchUnit) и интеграционные тесты на PostgreSQL в Testcontainers, затем `verify` MCP-сервера; покрытие строк — в сводку прогона |
| `mutation` | мутации PIT на классах бэка, изменённых в PR; не блокирует, оценка — в сводку прогона |
| `image-frontend` | образ фронта собирается; ошибка в конфиге nginx роняет сборку (`nginx -t` в [`frontend/Dockerfile`](../../frontend/Dockerfile)) |
| `migrations` | база встаёт на версию `main`, код `main` пишет в неё данные через API, поверх идут миграции PR. Живые данные должны совпасть по числу строк и суммам, ручки чтения — ответить 200 ([`tools/ci-migrations.sh`](../../tools/ci-migrations.sh)). PR, который меняет данные намеренно, помечается меткой `меняет-данные` |

Ещё два рубежа. [`codex-replies.yml`](../../.github/workflows/codex-replies.yml) краснеет, пока у ревью Codex есть ветка замечаний без ответа. [`tools/pr-ready.sh`](../../tools/pr-ready.sh) перед вливанием проверяет пять пунктов готовности PR и выходит с 0 только при чистом итоге ([`tools/pr-ready.mjs`](../../tools/pr-ready.mjs)).

### 8.2. Выкатка

При вливании в `main` [`publish-images.yml`](../../.github/workflows/publish-images.yml) публикует образы бэка, фронта и MCP в GHCR. Выкатка — кнопкой [`release.yml`](../../.github/workflows/release.yml): она сдвигает ветку `release` вперёд к коммиту из `main`. Ключей к серверу у GitHub нет: сервер сам раз в 2 минуты смотрит на `release` ([`deploy/release.sh`](../../deploy/release.sh), [`selfin-release.timer`](../../deploy/systemd/selfin-release.timer)) и обновляется через `update.sh` — сначала копия, потом новые образы. Если новая версия не встала, без новых миграций сервер возвращается на прежнюю, а с миграциями откат — только из копии ([`deploy/release.sh`](../../deploy/release.sh)).

## 9. Известные ограничения

Те же, что в README:

* Продление повторяющихся платежей выполняется при чтении прогноза ([`PocketInputAssembler.java`](../../backend/src/main/java/ru/selfin/backend/service/PocketInputAssembler.java), шаг 0; [`EntryDraftPocket.java`](../../backend/src/main/java/ru/selfin/backend/service/EntryDraftPocket.java); [`FundPlannerService.java`](../../backend/src/main/java/ru/selfin/backend/service/FundPlannerService.java)). При росте нагрузки его стоит вынести в фоновую задачу.
* Измеренных SLO, RPO и RTO нет. Один хост на Docker Compose ([`deploy/docker-compose.yml`](../../deploy/docker-compose.yml)).

## 10. Где подробнее

| Тема | Спека |
|---|---|
| Владелец в данных | [`2026-10-12-owner-in-data-design.md`](../superpowers/specs/2026-10-12-owner-in-data-design.md) |
| Вход, владелец запроса | [`2026-10-13-server-knows-owner-design.md`](../superpowers/specs/2026-10-13-server-knows-owner-design.md) |
| Row-Level Security | [`2026-10-14-row-level-security-design.md`](../superpowers/specs/2026-10-14-row-level-security-design.md) |
| Проверка роли пула | [`2026-10-15-app-role-guard-design.md`](../superpowers/specs/2026-10-15-app-role-guard-design.md) |
| Второй слой: составные ключи и `@TenantId` | [`2026-10-15-tenant-id-second-layer-design.md`](../superpowers/specs/2026-10-15-tenant-id-second-layer-design.md) |
| Ядро «Свободно» | [`2026-07-02-pocket-core-design.md`](../superpowers/specs/2026-07-02-pocket-core-design.md) |
| «Примерка» | [`2026-07-18-pocket-sandbox-design.md`](../superpowers/specs/2026-07-18-pocket-sandbox-design.md) |
| Сбой продления повторов | [`2026-12-18-recurring-extend-fallback-design.md`](../superpowers/specs/2026-12-18-recurring-extend-fallback-design.md) |
| Правила ArchUnit | [`2026-12-18-archunit-design.md`](../superpowers/specs/2026-12-18-archunit-design.md) |
| Ключ попытки записи | [`2026-09-27-write-attempt-key-design.md`](../superpowers/specs/2026-09-27-write-attempt-key-design.md) |
| Квота записи MCP | [`2026-12-13-mcp-write-quota.md`](../superpowers/specs/2026-12-13-mcp-write-quota.md) |
| Compose сервера | [`2026-10-17-server-compose-design.md`](../superpowers/specs/2026-10-17-server-compose-design.md) |
| nginx | [`2026-10-25-nginx-door-design.md`](../superpowers/specs/2026-10-25-nginx-door-design.md) |
| Копии | [`2026-10-18-backups-design.md`](../superpowers/specs/2026-10-18-backups-design.md), [`2026-10-25-backups-local-mode-design.md`](../superpowers/specs/2026-10-25-backups-local-mode-design.md) |
| Срок журнала удалений | [`2026-10-23-journal-retention-design.md`](../superpowers/specs/2026-10-23-journal-retention-design.md) |
| Кнопка выкатки | [`2026-10-27-release-button-design.md`](../superpowers/specs/2026-10-27-release-button-design.md) |
| CI на PR | [`2026-09-23-ci-on-pr-design.md`](../superpowers/specs/2026-09-23-ci-on-pr-design.md) |
| Подключение MCP | [`mcp/README.md`](../../mcp/README.md), [`deploy/MCP.md`](../../deploy/MCP.md) |
