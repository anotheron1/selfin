package ru.selfin.mcp;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpTextTest {
    private static final Pattern PRODUCT_WORDS = Pattern.compile(
            "чекпоинт|\\bдоступно\\b|подушк|кармаш|траектори|узкий день|буфер|зарезервирован"
                    + "|бюджет|лимит|перерасход|превыс|превыш|неправильн|некорректн|сэкономил|просроч|забыл"
                    + "|отклонени|выполнен|провал|проверьте заполненные|отклонит|отклонено"
                    + "|высок(?:ий|ая|ое|ие|ого|ому|ую|им|их|ой)\\b|средн(?:ий|яя|ее|ие|его|ему|юю|им|их|ей)\\b"
                    + "|низк(?:ий|ая|ое|ие|ого|ому|ую|им|их|ой)\\b|приоритет"
                    + "|самостоятельная трата|TRAJECTORY_MIN|\\bavailable\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern JAVA_TOKEN = Pattern.compile(
            "//[^\\r\\n]*|/\\*(?s:.*?)\\*/|'(?:\\\\.|[^'\\\\\\r\\n])*'"
                    + "|(\"\"\"(?:\\\\[\\s\\S]|(?!\"\"\")[^\\\\])*+\"\"\"|\"(?:\\\\.|[^\"\\\\\\r\\n])*\")");
    private static final Pattern RUSSIAN_TEXT = Pattern.compile("[\\p{IsCyrillic}₽]");

    @Test
    void detectsRussianCopyInJavaStringsAndTextBlocks() {
        assertTrue(hasRussianLiteral("String title = \"Остаток\";"));
        assertTrue(hasRussianLiteral("String title = \"\"\"\nОстаток на счёте\n\"\"\";"));
        assertFalse(hasRussianLiteral("// \"\"\" Не код\nString schema = \"\"\"\n{\"type\":\"object\"}\n\"\"\";"));
        assertFalse(hasRussianLiteral("char letter = 'ё'; /* \"Остаток\" */"));
        assertTrue(hasRussianLiteral("String schema = \"\"\"\n" + "x".repeat(10000) + "\nОстаток\n\"\"\";"));
    }

    @Test
    void usesProductWordsInTheCentralCopy() throws IOException {
        var texts = Files.readString(Path.of("src/main/java/ru/selfin/mcp/McpText.java"))
                // These occurrences are explicit instructions to avoid the vocabulary they quote.
                .replace("Не предлагай категорийных бюджетов, лимитов или потолков трат.", "")
                .replace("Не употребляй слово «бюджет», даже в коротких сообщениях перед вызовом инструмента.", "")
                .replace("Описывай суммы без оценок и лимитов.", "")
                .replace("Для категорий не назначай лимиты и не оценивай их соблюдение.", "")
                // The app calls the forecast minimum this, independently of plan character.
                .replace("Самый низкий остаток", "")
                .replace("самый низкий остаток", "")
                .replace("самый низкий дневной остаток", "");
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
                assertFalse(hasRussianLiteral(Files.readString(file)), () -> file + " has text outside McpText");
            }
        }
    }

    private static boolean hasRussianLiteral(String source) {
        var tokens = JAVA_TOKEN.matcher(source);
        while (tokens.find()) {
            if (tokens.group(1) != null && RUSSIAN_TEXT.matcher(tokens.group(1)).find()) {
                return true;
            }
        }
        return false;
    }
}
