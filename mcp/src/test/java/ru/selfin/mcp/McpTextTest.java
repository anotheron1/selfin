package ru.selfin.mcp;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;

class McpTextTest {
    private static final Pattern PRODUCT_WORDS = Pattern.compile(
            "чекпоинт|\\bдоступно\\b|подушк|кармаш|траектори|узкий день|буфер|зарезервирован"
                    + "|бюджет|лимит|перерасход|превыс|превыш|неправильн|некорректн|сэкономил|просроч|забыл"
                    + "|самостоятельная трата|TRAJECTORY_MIN",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern RUSSIAN_LITERAL = Pattern.compile("\"[^\"\\r\\n]*[А-Яа-яЁё₽][^\"\\r\\n]*\"");

    @Test
    void usesProductWordsInTheCentralCopy() throws IOException {
        var texts = Files.readString(Path.of("src/main/java/ru/selfin/mcp/McpText.java"))
                // These occurrences instruct the model to avoid imposing spending caps.
                .replace("Не предлагай категорийных бюджетов, лимитов или потолков трат.", "")
                .replace("Описывай суммы без оценок и лимитов.", "")
                .replace("Для категорий не назначай лимиты и не оценивай их соблюдение.", "");
        var banned = PRODUCT_WORDS.matcher(texts);
        assertFalse(banned.find(), () -> "Use the app's wording in McpText: " + banned.group());
    }

    @Test
    void keepsUserFacingCopyInMcpText() throws IOException {
        try (var sources = Files.walk(Path.of("src/main/java"))) {
            for (var file : sources.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (file.getFileName().toString().equals("McpText.java")) {
                    continue;
                }
                var literal = RUSSIAN_LITERAL.matcher(Files.readString(file));
                assertFalse(literal.find(), () -> file + " has text outside McpText: " + literal.group());
            }
        }
    }
}
