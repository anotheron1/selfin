package ru.selfin.backend.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.springframework.boot.test.context.SpringBootTest;
import org.testcontainers.junit.jupiter.Testcontainers;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

/**
 * Имя теста решает, в какой фазе он идёт: {@code *IT} — failsafe в {@code mvnw verify}, остальные — surefire в
 * {@code mvnw test} и PIT. Тест с контекстом Spring или Testcontainers под именем {@code *Test} потащит Docker в
 * {@code mvnw test}, а PIT, который исключает только {@code *IT}, поднимет контекст на каждого мутанта.
 * Нарушений на 19.12 нет.
 *
 * <p>Отдельный класс, потому что {@link ArchitectureRulesTest} смотрит только на классы бэка, без тестов.
 */
@AnalyzeClasses(packages = "ru.selfin.backend", importOptions = ImportOption.OnlyIncludeTests.class)
class TestNamingRulesTest {

    @ArchTest
    static final ArchRule springAndDockerTestsAreIT = classes()
            .that().areMetaAnnotatedWith(SpringBootTest.class).or().areMetaAnnotatedWith(Testcontainers.class)
            .should().haveSimpleNameEndingWith("IT")
            .because("контекст Spring и Docker — фаза интеграционных тестов: mvnw verify, не mvnw test и не PIT");
}
