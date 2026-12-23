package ru.selfin.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** ANO-178: an archived category remains attached to an editable plan. ANO-268: its name is free for another category. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Testcontainers
class ArchivedCategoryEditIT {
    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void retainsArchivedCategoryWhenChangingAmountAndDate() throws Exception {
        String categoryId = category();
        var body = plan(categoryId);
        String eventId = create(body);
        archive(categoryId);
        LocalDate newDate = LocalDate.now().plusDays(2);
        body.put("date", newDate.toString());
        body.put("plannedAmount", 600);

        mvc.perform(put("/api/v1/events/" + eventId).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categoryId").value(categoryId))
                .andExpect(jsonPath("$.categoryName", startsWith("Проба архива ")))
                .andExpect(jsonPath("$.plannedAmount").value(600))
                .andExpect(jsonPath("$.date").value(newDate.toString()));
        mvc.perform(get("/api/v1/events").param("startDate", newDate.toString())
                        .param("endDate", newDate.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + eventId + "')].categoryId", hasItem(categoryId)))
                .andExpect(jsonPath("$[?(@.id == '" + eventId + "')].plannedAmount", hasItem(600.0)));
    }

    @Test
    void rejectsNewAssignmentsToArchivedCategory() throws Exception {
        String archivedId = category();
        archive(archivedId);
        String eventId = create(plan(category()));
        var body = plan(archivedId);
        mvc.perform(put("/api/v1/events/" + eventId).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/events").header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
                .andExpect(status().isNotFound());
    }

    @Test
    void canSwitchFromArchivedCategoryToActiveCategory() throws Exception {
        String archivedId = category();
        String eventId = create(plan(archivedId));
        archive(archivedId);
        String activeId = category();
        mvc.perform(put("/api/v1/events/" + eventId).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(plan(activeId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categoryId").value(activeId));
    }

    @ParameterizedTest
    @ValueSource(strings = {"THIS", "FOLLOWING", "ALL"})
    void editsRecurringPlanWithItsArchivedCategory(String scope) throws Exception {
        String categoryId = category();
        var body = plan(categoryId);
        LocalDate start = LocalDate.parse((String) body.get("date"));
        body.put("recurring", Map.of("frequency", "MONTHLY", "dayOfMonth", start.getDayOfMonth(),
                "startDate", start.toString(), "endDate", start.plusMonths(1).toString()));
        String eventId = create(body);
        archive(categoryId);
        body.remove("recurring"); // The edit form sends scope, not the series configuration.
        body.put("plannedAmount", 600);
        mvc.perform(put("/api/v1/events/" + eventId).param("scope", scope)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categoryId").value(categoryId))
                .andExpect(jsonPath("$.plannedAmount").value(600));
    }

    /** ANO-268: удалил и завёл заново — две категории, и в отчётах у каждой своя строка и своя сумма. */
    @Test
    void nameOfArchivedCategory_isTakenByNewOne_andOldRowsStayWithArchived() throws Exception {
        String name = "Проба архива " + UUID.randomUUID();
        String archivedName = name + " (в архиве)";
        String today = LocalDate.now().toString();
        String archivedId = category(name);
        String oldFact = fact(archivedId, 1000);
        archive(archivedId);

        String newId = category(name);
        fact(newId, 300);

        assertThat(newId).isNotEqualTo(archivedId);
        mvc.perform(get("/api/v1/events").param("startDate", today).param("endDate", today))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + oldFact + "')].categoryId", contains(archivedId)))
                .andExpect(jsonPath("$[?(@.id == '" + oldFact + "')].categoryName", contains(archivedName)));
        mvc.perform(get("/api/v1/analytics/report"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.planFact.categories[?(@.categoryName == '" + name + "')].fact", contains(300.0)))
                .andExpect(jsonPath("$.planFact.categories[?(@.categoryName == '" + archivedName + "')].fact", contains(1000.0)));
        mvc.perform(get("/api/v1/analytics/multi-month").param("startDate", today).param("endDate", today))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[?(@.label == '" + name + "')].values[*].actual", contains(300.0)))
                .andExpect(jsonPath("$.rows[?(@.label == '" + archivedName + "')].values[*].actual", contains(1000.0)));
        saveCategory(post("/api/v1/categories"), name).andExpect(status().isConflict());
    }

    /** ANO-268: переименовать можно в имя удалённой, в имя живой — нет. */
    @Test
    void renamesToNameOfArchivedCategory_butNotToNameOfLiveOne() throws Exception {
        String archivedName = "Проба архива " + UUID.randomUUID();
        String liveName = "Проба архива " + UUID.randomUUID();
        archive(category(archivedName));
        category(liveName);
        String uri = "/api/v1/categories/" + category();

        saveCategory(put(uri), archivedName).andExpect(status().isOk()).andExpect(jsonPath("$.name").value(archivedName));
        saveCategory(put(uri), liveName).andExpect(status().isConflict());
    }

    private String category() throws Exception {
        return category("Проба архива " + UUID.randomUUID());
    }

    private String category(String name) throws Exception {
        String result = saveCategory(post("/api/v1/categories"), name)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(result).get("id").asText();
    }

    private ResultActions saveCategory(MockHttpServletRequestBuilder request, String name) throws Exception {
        return mvc.perform(request.contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("name", name, "type", "EXPENSE", "priority", "HIGH"))));
    }

    private String fact(String categoryId, int amount) throws Exception {
        String result = mvc.perform(post("/api/v1/events/facts").header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                                "date", LocalDate.now().toString(), "categoryId", categoryId, "type", "EXPENSE",
                                "factAmount", amount))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(result).get("id").asText();
    }

    private void archive(String categoryId) throws Exception {
        mvc.perform(delete("/api/v1/categories/" + categoryId)).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/categories"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[*].id", not(hasItem(categoryId))));
    }

    private Map<String, Object> plan(String categoryId) {
        return new HashMap<>(Map.of("date", LocalDate.now().plusDays(1).toString(),
                "categoryId", categoryId, "type", "EXPENSE", "plannedAmount", 178, "priority", "HIGH"));
    }

    private String create(Map<String, Object> body) throws Exception {
        String result = mvc.perform(post("/api/v1/events").header("Idempotency-Key", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(result).get("id").asText();
    }
}
