package ru.selfin.backend.service;

import org.junit.jupiter.api.Test;
import ru.selfin.backend.model.enums.CategoryType;
import ru.selfin.backend.repository.FinancialEventRepository.NameInCategory;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.selfin.backend.model.enums.CategoryType.EXPENSE;
import static ru.selfin.backend.model.enums.CategoryType.INCOME;

/** Последние названия у категорий (решение 97): строки приходят из запроса уже по порядку. */
class RecentNamesTest {
    private static final UUID HEALTH = UUID.randomUUID();
    private static final UUID CAFE = UUID.randomUUID();
    private static final UUID LESSONS = UUID.randomUUID();

    private record Row(UUID getCategoryId, CategoryType getType, String getName) implements NameInCategory {}

    private static Map<UUID, List<String>> recent(Row... rows) {
        return EntryDraftRows.recentNames(List.of(rows));
    }

    @Test
    void keepsRowOrderInEachCategory() {
        assertThat(recent(new Row(HEALTH, EXPENSE, "Орбита"), new Row(CAFE, EXPENSE, "Маяк"), new Row(HEALTH, EXPENSE, "Лепка")))
                .isEqualTo(Map.of(HEALTH, List.of("Орбита", "Лепка"), CAFE, List.of("Маяк")));
    }

    @Test
    void keepsFifteenNamesAndSixtyCharacters() {
        var names = IntStream.rangeClosed(1, 16).mapToObj(i -> "Название " + i).toList();
        var rows = Stream.concat(names.stream().map(name -> new Row(HEALTH, EXPENSE, name)),
                // Не поместившееся название всё равно лежит в «Здоровье»: в другую категорию оно не переходит.
                Stream.of(new Row(CAFE, EXPENSE, "Название 16"), new Row(CAFE, EXPENSE, "я".repeat(60) + "ъ"),
                        // Смайлик — один знак из двух char: половинка сломала бы разбор всего ответа у клиента.
                        new Row(CAFE, EXPENSE, "ю".repeat(59) + "🎨ъ")));

        assertThat(recent(rows.toArray(Row[]::new)))
                .isEqualTo(Map.of(HEALTH, names.subList(0, 15), CAFE, List.of("я".repeat(60), "ю".repeat(59) + "🎨")));
    }

    @Test
    void sameNameStaysInTheFirstCategoryRegardlessOfCaseAndSpaces() {
        assertThat(recent(new Row(HEALTH, EXPENSE, " Орбита "), new Row(CAFE, EXPENSE, "ОРБИТА"), new Row(HEALTH, EXPENSE, "орбита"),
                new Row(HEALTH, EXPENSE, "Кофе латте"), new Row(CAFE, EXPENSE, "кофе  латте")))
                .isEqualTo(Map.of(HEALTH, List.of("Орбита", "Кофе латте"), CAFE, List.of()));
    }

    @Test
    void namesOfSpacesAloneAreSkipped() {
        assertThat(recent(new Row(HEALTH, EXPENSE, "\t\n"), new Row(HEALTH, EXPENSE, "\u00a0"), new Row(HEALTH, EXPENSE, "Орбита")))
                .isEqualTo(Map.of(HEALTH, List.of("Орбита")));
    }

    @Test
    void incomeAndExpenseDoNotShareNames() {
        assertThat(recent(new Row(HEALTH, EXPENSE, "Орбита"), new Row(LESSONS, INCOME, "Орбита")))
                .isEqualTo(Map.of(HEALTH, List.of("Орбита"), LESSONS, List.of("Орбита")));
    }
}
