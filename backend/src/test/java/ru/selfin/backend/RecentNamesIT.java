package ru.selfin.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** {@code recent} в справочнике для нейронки: последние названия категории (решение 97). */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class RecentNamesIT {
    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired Clock clock;

    LocalDate today;
    String cafe;
    String health;

    @BeforeEach
    void seed() throws Exception {
        today = LocalDate.now(clock);
        // Название стоит в одной категории на всю историю человека — записи соседнего теста забрали бы его себе.
        jdbc.update("DELETE FROM financial_events");
        jdbc.update("DELETE FROM recurring_rule");
        cafe = category();
        health = category();
    }

    @Test
    void withoutHistoryEveryCategoryHasEmptyList() throws Exception {
        assertThat(categories()).isNotEmpty().allSatisfy(c -> assertThat(c.get("recent")).isEqualTo(json.createArrayNode()));
    }

    @Test
    void nameStaysWhereItWasRecordedLastAndSeriesDoesNotMoveIt() throws Exception {
        fact(cafe, "Орбита");
        fact(health, "Орбита");
        assertRecent(List.of(), List.of("Орбита"));

        LocalDate start = today.plusDays(1);
        send(HttpMethod.POST, "/api/v1/events", """
                {"date":"%s","categoryId":"%s","type":"EXPENSE","plannedAmount":300,"priority":"HIGH","description":"Орбита",
                 "recurring":{"frequency":"MONTHLY","dayOfMonth":%d,"startDate":"%s"}}"""
                .formatted(start, cafe, start.getDayOfMonth(), start));
        assertRecent(List.of(), List.of("Орбита"));
    }

    @Test
    void namesOnlyFromPlansGoAfterRecordedOnes() throws Exception {
        fact(health, "Орбита");
        fact(health, "Лепка, занятие");
        plan(health, "Абонемент");
        plan(health, "Взнос");
        assertRecent(List.of(), List.of("Лепка, занятие", "Орбита", "Взнос", "Абонемент"));
    }

    /** «Оплачено» шлёт запись без названия: в журнале она стоит под именем плана, здесь — тоже. */
    @Test
    void paymentWithoutNameCountsUnderThePlanName() throws Exception {
        fact(cafe, "Орбита");
        fact(health, "Лепка");
        pay(plan(health, "Орбита"), "");
        assertRecent(List.of(), List.of("Орбита", "Лепка"));

        pay(plan(health, "Абонемент"), """
                ,"description":"  "\
                """);
        pay(plan(health, "Взнос"), """
                ,"description":"Взнос за январь"\
                """);
        assertRecent(List.of(), List.of("Взнос за январь", "Абонемент", "Орбита", "Лепка", "Взнос"));
    }

    @Test
    void correctedCategoryMovesTheName() throws Exception {
        String id = fact(cafe, "Орбита");
        send(HttpMethod.PATCH, "/api/v1/events/" + id + "/fact", """
                {"factAmount":450,"categoryId":"%s"}""".formatted(health));
        assertRecent(List.of(), List.of("Орбита"));
    }

    @Test
    void deletedCategoryReturnsTheNameToTheLivingOne() throws Exception {
        fact(cafe, "Орбита");
        fact(health, "Орбита");
        send(HttpMethod.DELETE, "/api/v1/categories/" + health, null);
        assertThat(recent(cafe)).containsExactly("Орбита");
        assertThat(categories()).noneMatch(c -> c.path("id").asText().equals(health));
    }

    @Test
    void deletedRowIsForgotten() throws Exception {
        fact(cafe, "Орбита");
        String id = fact(health, "Орбита");
        send(HttpMethod.DELETE, "/api/v1/events/" + id, null);
        assertRecent(List.of("Орбита"), List.of());
    }

    @Test
    void rowsWithoutNameAreSkipped() throws Exception {
        fact(cafe, "   ");
        fact(cafe, "");
        send(HttpMethod.POST, "/api/v1/events/facts", """
                {"date":"%s","categoryId":"%s","type":"EXPENSE","factAmount":450}""".formatted(today, cafe));
        assertRecent(List.of(), List.of());
    }

    @Test
    void systemCategoryDoesNotTakeTheName() throws Exception {
        plan(health, "Велосипед");
        // Хотелка ложится в системную «Хотелки», которой в справочнике нет, — и ложится позже.
        send(HttpMethod.POST, "/api/v1/events/wishlist", """
                {"description":"Велосипед","plannedAmount":30000}""");
        assertRecent(List.of(), List.of("Велосипед"));
    }

    private void assertRecent(List<String> inCafe, List<String> inHealth) throws Exception {
        assertThat(recent(cafe)).as("первая категория").isEqualTo(inCafe);
        assertThat(recent(health)).as("вторая категория").isEqualTo(inHealth);
    }

    private List<String> recent(String category) throws Exception {
        var found = categories().stream().filter(c -> c.path("id").asText().equals(category)).findFirst().orElseThrow();
        assertThat(found.has("recent")).as("поле recent у категории").isTrue();
        return StreamSupport.stream(found.get("recent").spliterator(), false).map(JsonNode::asText).toList();
    }

    private List<JsonNode> categories() throws Exception {
        var items = send(HttpMethod.GET, "/api/v1/entry-drafts/context?section=categories&limit=100", null)
                .at("/categories/items");
        return StreamSupport.stream(items.spliterator(), false).toList();
    }

    private String category() throws Exception {
        return send(HttpMethod.POST, "/api/v1/categories", """
                {"name":"%s","type":"EXPENSE"}""".formatted(UUID.randomUUID())).path("id").asText();
    }

    private String fact(String category, String name) throws Exception {
        return send(HttpMethod.POST, "/api/v1/events/facts", """
                {"date":"%s","categoryId":"%s","type":"EXPENSE","factAmount":450,"description":"%s"}"""
                .formatted(today, category, name)).path("id").asText();
    }

    private void pay(String plan, String description) throws Exception {
        send(HttpMethod.POST, "/api/v1/events/" + plan + "/facts", """
                {"date":"%s","factAmount":700%s}""".formatted(today, description));
    }

    private String plan(String category, String name) throws Exception {
        return send(HttpMethod.POST, "/api/v1/events", """
                {"date":"%s","categoryId":"%s","type":"EXPENSE","plannedAmount":700,"priority":"HIGH","description":"%s"}"""
                .formatted(today.plusDays(3), category, name)).path("id").asText();
    }

    private JsonNode send(HttpMethod method, String path, String body) throws Exception {
        var request = request(method, path).header("Idempotency-Key", UUID.randomUUID());
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(body);
        return json.readTree(mvc.perform(request).andExpect(status().is2xxSuccessful())
                .andReturn().getResponse().getContentAsByteArray());
    }
}
