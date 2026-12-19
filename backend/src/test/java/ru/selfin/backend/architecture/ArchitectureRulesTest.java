package ru.selfin.backend.architecture;

import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import jakarta.persistence.Entity;
import org.springframework.stereotype.Component;
import ru.selfin.backend.service.AnchorWindow;
import ru.selfin.backend.service.FutureForecastCalculator;
import ru.selfin.backend.service.PocketEngine;
import ru.selfin.backend.service.SandboxLayout;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.Set;
import java.util.regex.Pattern;

import static com.tngtech.archunit.base.DescribedPredicate.describe;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;

/**
 * Правила устройства бэка, проверяемые по байткоду (ArchUnit): что от чего зависит и что откуда зовётся.
 *
 * <p>Сторожа, которые читают исходник как текст, остаются там, где правило — о тексте: единый источник
 * порога и остатка ({@code service/ForecastThresholdSingleSourceTest}, {@code service/PlanRemainderSingleSourceTest}),
 * «эталон объясняет числа» ({@link RegressionTestExplainsNumbersGuardTest}).
 *
 * <p>Правило, которому не досталось ни одного класса, ArchUnit считает упавшим: переименованный пакет не превратит
 * его в молчащее. Поэтому у каждого пакета под запретом — своё правило, а не одно на объединение.
 *
 * <p>Имена тестов по фазе сборки проверяет {@link TestNamingRulesTest}: ему нужны классы тестов, а этому классу — нет.
 *
 * <p>Спека: {@code docs/superpowers/specs/2026-12-18-archunit-design.md}.
 */
@AnalyzeClasses(packages = "ru.selfin.backend", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureRulesTest {

    private static final String SERVICE = "ru.selfin.backend.service..";
    private static final String CONTROLLER = "ru.selfin.backend.controller..";
    private static final String REPOSITORY = "ru.selfin.backend.repository..";
    private static final String MODEL = "ru.selfin.backend.model..";
    private static final String DTO = "ru.selfin.backend.dto..";
    private static final String CONFIG = "ru.selfin.backend.config..";

    @ArchTest
    static final ArchRule todayOnlyFromClockInService = todayOnlyFromClock(SERVICE);

    @ArchTest
    static final ArchRule todayOnlyFromClockInController = todayOnlyFromClock(CONTROLLER);

    /**
     * ANO-39. «Сегодня» в слоях {@code service} и {@code controller} берётся ТОЛЬКО из внедрённого {@code Clock}.
     *
     * <p>Счётчик прямых вызовов рос 31 → 36 → 38, и каждое новое место добавляла очередная починка: запрета не
     * было, {@code Clock} в большинстве сервисов не инжектился, и человек писал то, что работает. Пока «сегодня»
     * невозможно подменить, календарно-зависимую логику нельзя проверить детерминированно — только «повезло
     * с датой прогона»: два теста {@code FundPlannerServiceTest} падали бы в последний день ЛЮБОГО месяца.
     *
     * <p>Запрещён любой {@code now(…)} из {@code java.time}, кроме {@code now(clock)}: и без аргумента, и с зоной —
     * она тоже читает системные часы. Запрещены и системные часы, заведённые на месте ({@code Clock.systemUTC()},
     * {@code Clock.systemDefaultZone()}, {@code Clock.tickMillis(зона)}): «из Clock» значит из внедрённого, а
     * единственный законный {@code Clock.systemDefaultZone()} живёт в {@code config}. Ловится и ссылка на метод
     * ({@code LocalDate::now}). Первая редакция сторожа знала лишь {@code LocalDate} и {@code LocalDateTime} и
     * пропустила пять {@code YearMonth.now()}; правило по пакету {@code java.time} целиком такой дыры не оставляет.
     *
     * <p><b>Список исключений отсутствует, и это условие смысла.</b> Правило с исключениями превращается в
     * счётчик долга: каждый следующий вызов попадает в список «пока так», и запрета не остаётся. Если сюда
     * захотелось добавить исключение — место надо мигрировать, а не разрешать.
     *
     * <p>Сущности ({@code model}) и DTO под запрет не подпадают: там штамп «когда запись создана» — факт о
     * записи, а не решение продукта, и в JPA-сущность {@code Clock} не внедряется технически.
     *
     * <p>Спека: {@code docs/superpowers/specs/2026-09-13-clock-injection-design.md}.
     */
    private static ArchRule todayOnlyFromClock(String layer) {
        return noClasses()
                .that().resideInAPackage(layer)
                .should().accessTargetWhere(describe("now(…) из java.time без Clock или системные часы Clock.system…",
                        ArchitectureRulesTest::systemTime))
                .because("«сегодня» берётся из внедрённого Clock — иначе логику нельзя проверить детерминированно. "
                        + "Не добавляйте исключение: мигрируйте место.");
    }

    /** Фабрики {@code Clock}, которые читают системные часы; {@code Clock.fixed}, {@code offset}, {@code tick(clock, …)} — нет. */
    private static final Pattern SYSTEM_CLOCK = Pattern.compile("system.*|tick(Millis|Seconds|Minutes)");

    private static boolean systemTime(JavaAccess<?> access) {
        String owner = access.getTargetOwner().getName();
        if (owner.equals(Clock.class.getName())) {
            return SYSTEM_CLOCK.matcher(access.getName()).matches();
        }
        return owner.startsWith("java.time")
                && access.getName().equals("now")
                && !access.getTarget().getFullName().endsWith(".now(" + Clock.class.getName() + ")");
    }

    /**
     * Чистое ядро расчёта работает на плоских снимках: без Spring, без JPA и без базы. Поэтому «Свободно»,
     * «Примерку» и MCP считает один и тот же движок, а его тесты идут без контекста Spring и без БД.
     *
     * <p>Ядро — {@code PocketEngine} («на плоских снимках без JPA») и его чистые помощники: {@code SandboxLayout} и
     * {@code FutureForecastCalculator} («Pure, без Spring») и {@code AnchorWindow} — правило «входит ли факт в
     * остаток», без Spring и сущностей. Цели PIT по умолчанию — те же, кроме {@code FutureForecastCalculator}, и ещё
     * {@code RecurringEventGenerator}; тот сюда не входит: он {@code @Component} и строит сущность {@code FinancialEvent}.
     *
     * <p>Кроме пакетов Spring, Hibernate и JPA запрещены сущности, репозитории и бины ({@code @Component},
     * {@code @Service} и прочие). Класс ядра, принявший {@code FinancialEvent} или {@code AccountBalanceService},
     * прямой зависимости от {@code jakarta.persistence} не имеет, но «плоских снимков» уже нет.
     *
     * <p>Проверяются прямые зависимости: {@code PocketEngine} зовёт {@code PlanRemainder}, у которого в сигнатурах
     * есть сущность, — на этот уровень вглубь правило не смотрит.
     */
    @ArchTest
    static final ArchRule coreWithoutSpringAndJpa = noClasses()
            .that().belongToAnyOf(PocketEngine.class, SandboxLayout.class, AnchorWindow.class,
                    FutureForecastCalculator.class)
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "org.hibernate..",
                    "jakarta.persistence..", REPOSITORY)
            .orShould().dependOnClassesThat().areAnnotatedWith(Entity.class)
            .orShould().dependOnClassesThat().areMetaAnnotatedWith(Component.class)
            .because("ядро считает на плоских снимках — его зовут прогноз, «Примерка» и MCP");

    /**
     * Слои: запрос идёт сверху вниз — контроллер → сервис → репозиторий, а сущность ({@code model}) не знает ни
     * о ком из них. В базу — только через сервис: там владелец записи, транзакция и правила записи. {@code config}
     * собирает приложение и вправе видеть любой слой; DTO и исключения — общие, их доступ не ограничен.
     *
     * <p>Заменило правило «контроллер не трогает репозиторий» из первого захода: из трёх стрелок держалась одна,
     * а сервис, зовущий контроллер, или сущность, зовущая сервис, проходили. Нарушений на 19.12 нет — правило
     * держит то, что есть. Слой, которому не досталось ни одного класса, ArchUnit считает ошибкой.
     */
    @ArchTest
    static final ArchRule layers = layeredArchitecture()
            .consideringOnlyDependenciesInLayers()
            .layer("Config").definedBy(CONFIG)
            .layer("Controller").definedBy(CONTROLLER)
            .layer("Service").definedBy(SERVICE)
            .layer("Repository").definedBy(REPOSITORY)
            .layer("Dto").definedBy(DTO)
            .layer("Model").definedBy(MODEL)
            .whereLayer("Controller").mayOnlyBeAccessedByLayers("Config")
            .whereLayer("Service").mayOnlyBeAccessedByLayers("Controller", "Config")
            .whereLayer("Repository").mayOnlyBeAccessedByLayers("Service", "Config")
            .whereLayer("Model").mayNotAccessAnyLayer()
            .because("запрос идёт сверху вниз: контроллер → сервис → репозиторий; в базу — через сервис");

    /**
     * API отдаёт DTO, а не сущность. JSON сущности тянет ленивые связи — исключение или лишние запросы уже после
     * закрытия сессии, — служебные поля (владелец записи, мягкое удаление) и меняет контракт API с каждой
     * миграцией. Нарушений на 19.12 нет.
     */
    @ArchTest
    static final ArchRule controllerWithoutEntities = noClasses()
            .that().resideInAPackage(CONTROLLER)
            .should().dependOnClassesThat().areAnnotatedWith(Entity.class)
            .because("API отдаёт и принимает DTO: сущность в JSON тянет ленивые связи и служебные поля");

    /** Веер «Диапазон» на прогнозе: полуразмах по истории и рост как √k — статистика, не деньги. */
    private static final String STATISTICS = "ru.selfin.backend.service.BaselineTimelineBuilder$Fan";

    /**
     * Аннуитет в {@code double} — временное исключение: его переводит на {@code BigDecimal} параллельная сессия
     * спринта 9 (план, раздел 5.1, строка «Аннуитет в double»). Влита она — строку удалить вместе с этим полем.
     */
    private static final Set<String> ANNUITY_IN_DOUBLE =
            Set.of("SandboxLayout.monthlyPmt", "WishlistSimulationService.computeCreditDelta");

    /**
     * Деньги — в {@code BigDecimal}: {@code double} копит ошибку в вычислениях — степенях, процентах в цикле — и
     * расходится с {@code BigDecimal} на копейки. Допустим только в статистике, где число — оценка разброса, а не
     * сумма. Ловятся и вызов, и ссылка на метод ({@code mapToDouble(BigDecimal::doubleValue)}).
     */
    @ArchTest
    static final ArchRule doubleValueOnlyInStatistics = noClasses()
            .that().doNotHaveFullyQualifiedName(STATISTICS)
            .should().accessTargetWhere(describe("BigDecimal.doubleValue() или floatValue()",
                    ArchitectureRulesTest::moneyToFloatingPoint))
            .because("деньги считаются в BigDecimal; double — только в статистике");

    @ArchTest
    static final ArchRule noFloatingPointFieldsInModel = noFloatingPointFields(MODEL);

    @ArchTest
    static final ArchRule noFloatingPointFieldsInDto = noFloatingPointFields(DTO);

    @ArchTest
    static final ArchRule noFloatingPointFieldsInController = noFloatingPointFields(CONTROLLER);

    /**
     * Поле {@code double} в сущности или DTO правило {@code doubleValueOnlyInStatistics} не ловит: перевода из
     * {@code BigDecimal} нет, а сумма, пришедшая в JSON как {@code double}, теряет точность уже на входе. Деньги и
     * доли в {@code model}, {@code dto} и {@code controller} — {@code BigDecimal}: записи запросов живут и в
     * контроллерах ({@code TargetFundController.TransferRequest}). Нарушений на 19.12 нет.
     */
    private static ArchRule noFloatingPointFields(String layer) {
        return noFields()
                .that().areDeclaredInClassesThat().resideInAPackage(layer)
                .should().haveRawType(double.class).orShould().haveRawType(Double.class)
                .orShould().haveRawType(float.class).orShould().haveRawType(Float.class)
                .because("деньги и доли хранятся и ходят по API в BigDecimal");
    }

    private static boolean moneyToFloatingPoint(JavaAccess<?> access) {
        return access.getTargetOwner().isEquivalentTo(BigDecimal.class)
                && (access.getName().equals("doubleValue") || access.getName().equals("floatValue"))
                && !ANNUITY_IN_DOUBLE.contains(access.getOriginOwner().getSimpleName() + "." + access.getOrigin().getName());
    }
}
