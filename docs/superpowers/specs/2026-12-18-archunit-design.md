# ArchUnit: правила устройства бэка

18.12.2026. Спринт 9, раздел 5.1, строка «ArchUnit: `now()` только через `Clock`, ядро без Spring и JPA, слои, `BigDecimal.doubleValue()` только в статистике». Поток «параллельно», один PR — план в этой же спеке.

## 1. Что было

Правила устройства кода держали сторожа, которые читают `.java` как текст и ищут образцы регулярками. Из четырёх правил строки охранялось одно:

| правило | чем держалось | дыры |
|---|---|---|
| «сегодня» только из `Clock` (ANO-39) | `ClockInjectionGuardTest`, регулярка | только десять перечисленных типов; только `Тип.now()` без аргументов в одной строке — статический импорт, `LocalDate::now`, `now(зона)`, `now(Clock.systemUTC())` и вызов с переносом строки проходят; в комментариях нельзя писать `Тип.now()` — уронит сборку |
| ядро расчёта без Spring и JPA | ничем | о «без Spring» и «на плоских снимках без JPA» говорят только javadoc и README |
| контроллер не ходит в репозиторий | ничем | — |
| деньги не уходят в `double` | ничем | — |

ArchUnit проверяет байткод: видит зависимости и вызовы как компилятор, а не как текст, и комментариев не видит вовсе.

## 2. Совместимость с JUnit 6

Spring Boot 4.0.3 тянет JUnit 6.0.3. `archunit-junit5` 1.5.1 (последний, сентябрь 2026) объявляет `junit-platform-engine` 1.14.4, но управление зависимостями Spring Boot поднимает его до 6.0.3 — дерево зависимостей это показывает.

Прогон первым шагом, одно правило (контроллер → репозиторий): движок ArchUnit запустился под JUnit Platform 6.0.3, правило зелёное; подсаженное поле `AccountRepository` в `HelloController` — красное с указанием поля. Вывод: `archunit-junit5` 1.5.1 работает, запасной путь (ядро `archunit` и обычный `@Test` с `rule.check(…)`) не нужен.

## 3. Правила

Один класс `backend/src/test/java/ru/selfin/backend/architecture/ArchitectureRulesTest.java`, классы продукта без тестов (`ImportOption.DoNotIncludeTests`). Пустой выбор классов ArchUnit считает ошибкой по умолчанию — переименованный пакет не превратит правило в молчащее. Поэтому правило «сегодня из `Clock`» заведено на каждый пакет отдельно: на объединение `service` и `controller` пустым стал бы только случай, когда исчезли оба, — а старый сторож проверял каждый каталог.

| правило | что запрещает | нарушений на 18.12 |
|---|---|---|
| `todayOnlyFromClockInService`, `…InController` | любой `now(…)` из `java.time`, кроме `now(clock)`, и системные часы `Clock.system…`, `Clock.tick…(зона)`; вызов и ссылку на метод | 0 |
| `coreWithoutSpringAndJpa` | ядру — зависимость от `org.springframework..`, `org.hibernate..`, `jakarta.persistence..`, `ru.selfin.backend.repository..`, от классов с `@Entity` и от бинов (`@Component` и производные) | 0 |
| `controllerDoesNotUseRepository` | контроллеру — зависимость от `ru.selfin.backend.repository..` | 0 |
| `doubleValueOnlyInStatistics` | `BigDecimal.doubleValue()` и `floatValue()` везде, кроме веера «Диапазон»; вызов и ссылку на метод | 2 метода аннуитета — временное исключение, 4.3 |

## 4. Решения

### 4.1. Что такое ядро

Ориентир — цели PIT по умолчанию из профиля `mutation`. По коду:

| класс | в ядре | почему |
|---|---|---|
| `PocketEngine` | да | «движок работает на плоских снимках без JPA» (javadoc), README зовёт его чистым ядром |
| `SandboxLayout` | да | «Pure, без Spring» (javadoc), раскладка «Примерки» |
| `AnchorWindow` | да | правило «входит ли факт в остаток счёта», без Spring и сущностей |
| `FutureForecastCalculator` | да | «Pure, без Spring» (javadoc), прогноз будущих месяцев для движка; в целях PIT его нет, но код объявляет его чистым |
| `RecurringEventGenerator` | нет | `@Component` и строит сущность `FinancialEvent` из `RecurringRule`. Логика чистая, но «без Spring и JPA» о нём неправда; переделывать его в простой класс — не задача строки |

Классы заданы литералами `.class`: переименование ломает компиляцию теста, а не тихо выводит класс из-под правила. Вложенные классы (записи входа и выхода движка) входят сами.

Кроме пакетов Spring, Hibernate и JPA запрещены сущности, пакет репозиториев и бины. Класс ядра, принявший `FinancialEvent` или `AccountBalanceService`, прямой зависимости от `jakarta.persistence` не имеет, но «плоских снимков» уже нет — запрет только на пакеты такую дыру оставил бы.

Проверяются прямые зависимости. `PocketEngine` зовёт `PlanRemainder`, у которого в сигнатурах есть `FinancialEvent` и `FactAggregateProjection`; на этот уровень вглубь правило не смотрит. Транзитивный запрет уронил бы ядро на этом же `PlanRemainder` — ввести его под правило можно отдельной задачей, если понадобится.

### 4.2. Слои

Замер: ни один класс `controller` не зависит от `repository` (и `import`, и полных имён нет). Заморозка не нужна, развилки для владельца нет — правило держит то, что есть.

### 4.3. `doubleValue()`: статистика и аннуитет

`doubleValue()` встречается в трёх классах:

* `BaselineTimelineBuilder$Fan` — веер «Диапазон»: полуразмах по истории категорий, растёт как √k. Это оценка разброса, а не сумма — статистика. Разрешён по полному имени вложенной записи: остальной код `BaselineTimelineBuilder` считает деньги и под правилом. Переименуют запись — правило покраснеет, а не расширится.
* `SandboxLayout.monthlyPmt` и `WishlistSimulationService.computeCreditDelta` — аннуитет в `double`. Его переводит на `BigDecimal` параллельная сессия спринта 9 (строка «Аннуитет в double»).

Для аннуитета выбрано исключение с пометкой, а не заморозка:

| вариант | что | цена |
|---|---|---|
| **Исключение по двум методам (выбрано)** | `Set` из двух имён «класс.метод» рядом с правилом, javadoc: «влита сессия аннуитета — удалить» | забудут удалить — останется разрешение на `double` в двух методах, которым оно уже не нужно; остальной код обоих классов — под правилом |
| `FreezingArchRule` | нарушения записаны в хранилище, новые краснеют, починенные уходят из хранилища сами | хранилище из двух файлов и `archunit.properties` в репозитории ради долга, который живёт дни и уже чинится; после починки первый же прогон переписывает файл хранилища, и его надо закоммитить |

Исключение видно в коде правила и ограничено двумя методами, а не классами: `SandboxLayout` — ядро, `WishlistSimulationService` считает деньги, и `double` в остальных их методах правило ловит (мутация M4b). Если сессия аннуитета вольётся раньше этого PR, исключения в нём не будет вовсе; если позже — удалить его последним шагом её PR или следующим PR.

### 4.4. Старые сторожа

| сторож | что делаем | почему |
|---|---|---|
| `architecture/ClockInjectionGuardTest` | заменяем правилом «сегодня из `Clock`» (по правилу на пакет), файл удаляем | правило строже: весь `java.time` вместо десяти типов, `now(зона)`, `Clock.system…`, ссылка на метод, статический импорт, перенос строки; комментарии не мешают — снята плата «пиши `now()` без префикса». Основания (ANO-39, счётчик 31 → 36 → 38, «исключений нет — это условие смысла», сущности и DTO вне запрета) перенесены в javadoc правила. Комментарий в `CategoryService`, ссылавшийся на сторожа, ведёт теперь на правило |
| `architecture/RegressionTestExplainsNumbersGuardTest` | оставляем | правило о javadoc эталонов; в байткоде javadoc нет |
| `service/ForecastThresholdSingleSourceTest` | оставляем | запрет второй копии константы по имени. ArchUnit выразил бы то же по полям, но проверка была бы та же — менять нечего |
| `service/PlanRemainderSingleSourceTest` | оставляем | ловит форму арифметики в тексте — `plannedAmount().subtract(…)`, `merge(…ParentEventId())`; в байткоде её не отличить от любого другого вычитания |

## 5. Как мерил

Нарушения — первым прогоном правил на `main` (`5d49519`): все четыре правила писались без исключений, затем исключения добавлялись только под найденное. Нашлось одно правило с нарушениями — `doubleValue()`: `BaselineTimelineBuilder$Fan` (два вызова), `SandboxLayout.monthlyPmt` (три), `WishlistSimulationService.computeCreditDelta` (три). Сверено с `grep -rn "doubleValue()" backend/src/main/java` — те же три класса. Слои — `grep -n "repository" controller/*.java`: пусто.

## 6. Правила продукта — сверка

Правка — тесты устройства кода. Экранов, расчёта и данных пользователя не касается: ни одно число не меняется, исключение для аннуитета оставляет его как есть.

| правило | как соблюдено |
|---|---|
| 1–4, запреты | не затрагиваются. К запрету 3 «не продаём точность»: `BigDecimal` — внутренняя дисциплина денег, а не обещание точности на экране; текстов правка не добавляет |
| 5–9, требования | не затрагиваются |
| 10–13, тексты на экране | не затрагиваются: сообщения правил видят разработчики |
| характер плановой строки | не затрагивается |
| покупка частями | не затрагивается: аннуитет считается как раньше |
| данные респондентов | не затрагиваются |

## 7. План и проверки

Один PR:

1. `backend/pom.xml` — `com.tngtech.archunit:archunit-junit5` 1.5.1, scope test.
2. `ArchitectureRulesTest` — четыре правила, основания в javadoc.
3. `ClockInjectionGuardTest` удалён, комментарий в `CategoryService` перенаправлен.
4. README — строка про архитектурные тесты.
5. План спринта 9 — своя строка в 5.1.

Мутации на итоговом коде: контроль без подмены, затем по одному подсаженному нарушению — каждое роняет ровно своё правило, после возврата — снова контроль.

| мутация | где | роняет |
|---|---|---|
| M1a `LocalDate.now()` | `HelloController` | `todayOnlyFromClockInController` |
| M1b `YearMonth::now` | `HelloController` | `todayOnlyFromClockInController` |
| M1c `LocalDate.now(ZoneId.systemDefault())` | `VisitService` | `todayOnlyFromClockInService` |
| M1d `LocalDate.now(Clock.systemDefaultZone())` | `VisitService` | `todayOnlyFromClockInService` |
| M2a `@Component` | `AnchorWindow` | `coreWithoutSpringAndJpa` |
| M2b метод с параметром `FinancialEvent` | `PocketEngine` | `coreWithoutSpringAndJpa` |
| M2c поле `FactAggregateProjection` | `FutureForecastCalculator` | `coreWithoutSpringAndJpa` |
| M2d поле `AccountBalanceService` | `PocketEngine` | `coreWithoutSpringAndJpa` |
| M3 поле `AccountRepository` | `HelloController` | `controllerDoesNotUseRepository` |
| M4a `doubleValue()` | `CategoryService` | `doubleValueOnlyInStatistics` |
| M4b `doubleValue()` вне `monthlyPmt` | `SandboxLayout` | `doubleValueOnlyInStatistics` |
| M4c `doubleValue()` вне веера | `BaselineTimelineBuilder` | `doubleValueOnlyInStatistics` |
| M4d `mapToDouble(BigDecimal::doubleValue)` | `CategoryService` | `doubleValueOnlyInStatistics` |
| M5 пакет контроллеров в тесте переименован в несуществующий | `ArchitectureRulesTest` | `todayOnlyFromClockInController` и `controllerDoesNotUseRepository` — пустой выбор |

## 8. Не закрывает

* Исключение для аннуитета — до вливания сессии аннуитета (4.3).
* `RecurringEventGenerator` вне ядра: чтобы ввести его под правило, его надо снять с `@Component` и отвязать от сущностей — отдельная задача, если понадобится.
* `System.currentTimeMillis()` и `new Date()` правило не ловит, как не ловил и сторож; в `service` и `controller` их нет.
* Контроллеру запрещён пакет репозиториев, а не `EntityManager` и `JdbcTemplate`; в контроллерах их нет.
* Ядро проверяется только на прямые зависимости (4.1).
