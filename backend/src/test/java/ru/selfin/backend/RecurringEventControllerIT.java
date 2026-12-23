package ru.selfin.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.assertj.core.api.AssertionsForInterfaceTypes;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.selfin.backend.dto.IndefinitePlanRuleDto;
import ru.selfin.backend.model.enums.EventStatus;
import ru.selfin.backend.model.enums.EventType;
import ru.selfin.backend.model.enums.Priority;
import ru.selfin.backend.model.enums.RecurringFrequency;
import ru.selfin.backend.repository.FinancialEventRepository;
import ru.selfin.backend.repository.RecurringRuleRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Интеграционные тесты HTTP-уровня для recurring-events (Chunk 4).
 * Тестирует полный стек: HTTP → Controller → Service → Repository → БД.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Testcontainers
class RecurringEventControllerIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired
    MockMvc mockMvc;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    RecurringRuleRepository ruleRepository;

    @Autowired
    FinancialEventRepository eventRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    /** Получить первую попавшуюся категорию из БД (засеяны V2 миграцией) */
    private String getFirstCategoryId() throws Exception {
        String body = mockMvc.perform(get("/api/v1/categories"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        var list = objectMapper.readValue(body, java.util.List.class);
        @SuppressWarnings("unchecked")
        var first = (Map<String, Object>) list.get(0);
        return (String) first.get("id");
    }

    @Test
    void readsIndefiniteRuleDefinitionsAndTheirLastPlannedDatesWithoutWriting() throws Exception {
        String category = getFirstCategoryId();
        LocalDate start = LocalDate.now().plusDays(1);
        var active = createSchedule(category, start, null, "MONTHLY", "Связь");
        var yearly = createSchedule(category, start, null, "YEARLY", "Страховка");
        var finite = createSchedule(category, start, start.plusMonths(1), "MONTHLY", "Срочный платёж");
        var cancelled = createSchedule(category, start, null, "MONTHLY", "Отменённый платёж");
        mockMvc.perform(delete("/api/v1/events/" + cancelled.path("id").asText()).param("scope", "ALL"))
                .andExpect(status().isNoContent());

        UUID ruleId = UUID.fromString(active.path("recurringRuleId").asText());
        UUID yearlyId = UUID.fromString(yearly.path("recurringRuleId").asText());
        LocalDate lastPlannedDate = eventRepository.findMaxActiveDateByRule(ruleId).orElseThrow();
        long ruleCount = ruleRepository.count();
        long eventCount = eventRepository.count();
        byte[] response = mockMvc.perform(get("/api/v1/events/indefinite-plan-rules"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        List<IndefinitePlanRuleDto> rules = objectMapper.readerForListOf(IndefinitePlanRuleDto.class).readValue(response);
        var monthly = rules.stream().filter(rule -> rule.id().equals(ruleId)).findFirst().orElseThrow();
        assertThat(monthly.type()).isEqualTo(EventType.EXPENSE);
        assertThat(monthly.categoryId()).isEqualTo(UUID.fromString(category));
        assertThat(monthly.plannedAmount()).isEqualByComparingTo("2300");
        assertThat(monthly.priority()).isEqualTo(Priority.HIGH);
        assertThat(monthly.description()).isEqualTo("Связь");
        assertThat(monthly.frequency()).isEqualTo(RecurringFrequency.MONTHLY);
        assertThat(monthly.dayOfMonth()).isEqualTo(start.getDayOfMonth());
        assertThat(monthly.startDate()).isEqualTo(start);
        assertThat(monthly.lastPlannedDate()).isEqualTo(lastPlannedDate);

        var annual = rules.stream().filter(rule -> rule.id().equals(yearlyId)).findFirst().orElseThrow();
        assertThat(annual.frequency()).isEqualTo(RecurringFrequency.YEARLY);
        assertThat(annual.monthOfYear()).isEqualTo(start.getMonthValue());
        assertThat(rules).extracting(IndefinitePlanRuleDto::id).doesNotContain(
                UUID.fromString(finite.path("recurringRuleId").asText()),
                UUID.fromString(cancelled.path("recurringRuleId").asText()));
        assertThat(ruleRepository.count()).isEqualTo(ruleCount);
        assertThat(eventRepository.count()).isEqualTo(eventCount);
    }

    @Test
    void includesExecutedOccurrencesButSkipsCancelledAndDeletedOccurrences() throws Exception {
        LocalDate start = LocalDate.now().plusDays(1);
        var active = createSchedule(getFirstCategoryId(), start, null, "MONTHLY", "Синтетическая серия");
        UUID ruleId = UUID.fromString(active.path("recurringRuleId").asText());
        var occurrences = eventRepository.findAllByDeletedFalseAndDateBetweenOrderByDateAscCreatedAtAscIdAsc(
                        start, start.plusYears(4)).stream()
                .filter(event -> event.getRecurringRule() != null && ruleId.equals(event.getRecurringRule().getId()))
                .toList();
        var executed = occurrences.get(occurrences.size() - 3);
        var cancelled = occurrences.get(occurrences.size() - 2);
        var deleted = occurrences.getLast();
        executed.setStatus(EventStatus.EXECUTED);
        cancelled.setStatus(EventStatus.CANCELLED);
        deleted.setDeleted(true);
        eventRepository.saveAllAndFlush(List.of(executed, cancelled, deleted));

        try {
            byte[] response = mockMvc.perform(get("/api/v1/events/indefinite-plan-rules"))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsByteArray();
            List<IndefinitePlanRuleDto> rules = objectMapper.readerForListOf(IndefinitePlanRuleDto.class).readValue(response);
            var rule = rules.stream().filter(row -> row.id().equals(ruleId)).findFirst().orElseThrow();
            assertThat(rule.lastPlannedDate()).isEqualTo(executed.getDate());
            assertThat(eventRepository.findMaxActiveDateByRule(ruleId))
                    .contains(occurrences.get(occurrences.size() - 4).getDate());
        } finally {
            // Other tests extend every active series in this database.
            executed.setStatus(EventStatus.PLANNED);
            cancelled.setStatus(EventStatus.PLANNED);
            deleted.setDeleted(false);
            eventRepository.saveAllAndFlush(List.of(executed, cancelled, deleted));
        }
    }

    private JsonNode createSchedule(String category, LocalDate start, LocalDate end,
                                    String frequency, String description) throws Exception {
        var body = objectMapper.createObjectNode()
                .put("date", start.toString())
                .put("categoryId", category)
                .put("type", "EXPENSE")
                .put("priority", "HIGH")
                .put("plannedAmount", 2300)
                .put("description", description);
        var recurring = body.putObject("recurring")
                .put("frequency", frequency)
                .put("startDate", start.toString())
                .put("dayOfMonth", start.getDayOfMonth());
        if (frequency.equals("YEARLY")) recurring.put("monthOfYear", start.getMonthValue());
        if (end != null) recurring.put("endDate", end.toString());
        return objectMapper.readTree(mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(body.toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Task 4.1 — create monthly with end_date generates 12 events
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void createRecurring_monthly_with_endDate_generates_full_horizon() throws Exception {
        String catId = getFirstCategoryId();
        String idem = UUID.randomUUID().toString();
        String startDate = LocalDate.now().plusDays(1).toString();   // I3 — будущее
        String endDate = LocalDate.now().plusDays(1).plusMonths(11).toString();   // от первого платежа

        String body = """
            {
              "date": "%s",
              "categoryId": "%s",
              "type": "EXPENSE",
              "plannedAmount": 80000,
              "priority": "HIGH",
              "description": "Ипотека",
              "recurring": {
                "frequency": "MONTHLY",
                "dayOfMonth": %d,
                "startDate": "%s",
                "endDate": "%s"
              }
            }
            """.formatted(startDate, catId, LocalDate.now().plusDays(1).getDayOfMonth(), startDate, endDate);

        String createResp = mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", idem)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recurringRuleId").exists())
                .andReturn().getResponse().getContentAsString();
        String ruleId = objectMapper.readTree(createResp).get("recurringRuleId").asText();

        // Список событий по периоду должен содержать 12 шт. с тем же ruleId
        // (фильтруем по ruleId: другие тесты класса делят одну БД).
        String list = mockMvc.perform(get("/api/v1/events")
                        .param("startDate", startDate)
                        .param("endDate", endDate))
                .andReturn().getResponse().getContentAsString();
        List<Map<String, Object>> arr = objectMapper.readValue(list, List.class);
        assertThat(arr.stream().filter(e -> ruleId.equals(e.get("recurringRuleId"))))
                .hasSize(12);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Task 4.2 — scope=FOLLOWING update changes only future events
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void scopeFollowing_update_amount_changes_only_future_events() throws Exception {
        String catId = getFirstCategoryId();
        // Create 12 monthly events starting tomorrow
        LocalDate startDate = LocalDate.now().plusDays(1);
        int dayOfMonth = startDate.getDayOfMonth();
        LocalDate endDate = startDate.plusMonths(11);

        String createBody = """
            {
              "date": "%s",
              "categoryId": "%s",
              "type": "EXPENSE",
              "plannedAmount": 10000,
              "priority": "MEDIUM",
              "description": "Аренда",
              "recurring": {
                "frequency": "MONTHLY",
                "dayOfMonth": %d,
                "startDate": "%s",
                "endDate": "%s"
              }
            }
            """.formatted(startDate, catId, dayOfMonth, startDate, endDate);

        String createResp = mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String ruleId = objectMapper.readTree(createResp).get("recurringRuleId").asText();

        // Fetch all 12 events, sort by date, pick the 6th (index 5)
        String listJson = mockMvc.perform(get("/api/v1/events")
                        .param("startDate", startDate.toString())
                        .param("endDate", endDate.toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // Фильтруем по ruleId: другие тесты класса делят одну БД.
        List<Map<String, Object>> allEvents = objectMapper.readValue(listJson, List.class);
        List<Map<String, Object>> events = allEvents.stream()
                .filter(e -> ruleId.equals(e.get("recurringRuleId")))
                .toList();
        assertThat(events).hasSize(12);
        // Events are returned ordered by date (repository ORDER BY date ASC)
        Map<String, Object> sixthEvent = events.get(5);
        String sixthId = (String) sixthEvent.get("id");
        String sixthDate = (String) sixthEvent.get("date");

        // PUT the 6th event with scope=FOLLOWING and new amount 20000
        String updateBody = """
            {
              "date": "%s",
              "categoryId": "%s",
              "type": "EXPENSE",
              "plannedAmount": 20000,
              "priority": "MEDIUM",
              "description": "Аренда повышенная",
              "recurring": {
                "frequency": "MONTHLY",
                "dayOfMonth": %d,
                "startDate": "%s",
                "endDate": "%s"
              }
            }
            """.formatted(sixthDate, catId, dayOfMonth, startDate, endDate);

        mockMvc.perform(put("/api/v1/events/" + sixthId)
                        .param("scope", "FOLLOWING")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody))
                .andExpect(status().isOk());

        // Re-list after update
        String updatedListJson = mockMvc.perform(get("/api/v1/events")
                        .param("startDate", startDate.toString())
                        .param("endDate", endDate.toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        List<Map<String, Object>> allUpdatedEvents = objectMapper.readValue(updatedListJson, List.class);
        List<Map<String, Object>> updatedEvents = allUpdatedEvents.stream()
                .filter(e -> ruleId.equals(e.get("recurringRuleId")))
                .toList();
        assertThat(updatedEvents).hasSize(12);

        // First 5 events: old amount (10000)
        for (int i = 0; i < 5; i++) {
            Object amount = updatedEvents.get(i).get("plannedAmount");
            assertThat(((Number) amount).doubleValue())
                    .as("Event %d should have old amount", i + 1)
                    .isEqualTo(10000.0);
        }

        // Last 7 events (index 5-11): new amount (20000)
        for (int i = 5; i < 12; i++) {
            Object amount = updatedEvents.get(i).get("plannedAmount");
            assertThat(((Number) amount).doubleValue())
                    .as("Event %d should have new amount", i + 1)
                    .isEqualTo(20000.0);
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Task 4.3 — FACT preserved during scope=ALL edit
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void scopeAll_update_preserves_executed_fact_event() throws Exception {
        String catId = getFirstCategoryId();
        LocalDate startDate = LocalDate.now().plusDays(1);
        int dayOfMonth = startDate.getDayOfMonth();
        LocalDate endDate = startDate.plusMonths(5);

        String createBody = """
            {
              "date": "%s",
              "categoryId": "%s",
              "type": "EXPENSE",
              "plannedAmount": 5000,
              "priority": "MEDIUM",
              "description": "Связь",
              "recurring": {
                "frequency": "MONTHLY",
                "dayOfMonth": %d,
                "startDate": "%s",
                "endDate": "%s"
              }
            }
            """.formatted(startDate, catId, dayOfMonth, startDate, endDate);

        String createResp = mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String headEventId = objectMapper.readTree(createResp).get("id").asText();
        String headEventDate = objectMapper.readTree(createResp).get("date").asText();
        String ruleId = objectMapper.readTree(createResp).get("recurringRuleId").asText();

        // Факт к первому событию — запись (Р3, ANO-25): полная сумма погашает план, он EXECUTED.
        // Дата факта — сегодня: план завтра, а факт будущей датой сервер не принимает.
        String factBody = """
            { "date": "%s", "factAmount": 5000, "description": "Оплачено" }
            """.formatted(LocalDate.now());
        String factResp = mockMvc.perform(post("/api/v1/events/" + headEventId + "/facts")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(factBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String factId = objectMapper.readTree(factResp).get("id").asText();

        // PUT scope=ALL with new plannedAmount=9999
        String updateBody = """
            {
              "date": "%s",
              "categoryId": "%s",
              "type": "EXPENSE",
              "plannedAmount": 9999,
              "priority": "MEDIUM",
              "description": "Связь обновлена",
              "recurring": {
                "frequency": "MONTHLY",
                "dayOfMonth": %d,
                "startDate": "%s",
                "endDate": "%s"
              }
            }
            """.formatted(headEventDate, catId, dayOfMonth, startDate, endDate);

        mockMvc.perform(put("/api/v1/events/" + headEventId)
                        .param("scope", "ALL")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody))
                .andExpect(status().isOk());

        // Re-list all events for this period
        String listJson = mockMvc.perform(get("/api/v1/events")
                        .param("startDate", startDate.toString())
                        .param("endDate", endDate.toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        List<Map<String, Object>> events = objectMapper.readValue(listJson, List.class);

        // The EXECUTED head event should keep old plannedAmount (5000) and have factAmount set
        Map<String, Object> executedEvent = events.stream()
                .filter(e -> headEventId.equals(e.get("id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("EXECUTED event not found in list"));

        assertThat(executedEvent.get("status")).isEqualTo("EXECUTED");
        // Запись-факт правка правила не трогает: она по-прежнему гасит план.
        String factsJson = mockMvc.perform(get("/api/v1/events")
                        .param("startDate", LocalDate.now().toString())
                        .param("endDate", LocalDate.now().toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<Map<String, Object>> factsToday = objectMapper.readValue(factsJson, List.class);
        Map<String, Object> fact = factsToday.stream()
                .filter(e -> factId.equals(e.get("id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("FACT record not found"));
        assertThat(((Number) fact.get("factAmount")).doubleValue()).isEqualTo(5000.0);
        assertThat(fact.get("parentEventId")).isEqualTo(headEventId);
        // I4: EXECUTED rows must never be modified by the rule — plannedAmount stays at original value
        assertThat(((Number) executedEvent.get("plannedAmount")).doubleValue())
                .as("EXECUTED event plannedAmount must remain at original value (5000), not updated to 9999")
                .isEqualTo(5000.0);

        // All PLANNED events (non-executed) should have new amount 9999.
        // ANO-200: только события этого правила — окно «завтра + 5 месяцев» делят с ним
        // соседние тесты класса, и без фильтра проверка держалась на порядке запуска.
        List<Map<String, Object>> plannedOfRule = events.stream()
                .filter(e -> ruleId.equals(e.get("recurringRuleId")))
                .filter(e -> "PLANNED".equals(e.get("status")))
                .toList();
        assertThat(plannedOfRule).as("PLANNED events of this rule").isNotEmpty();
        plannedOfRule
                .forEach(e -> {
                    Object amount = e.get("plannedAmount");
                    assertThat(((Number) amount).doubleValue())
                            .as("PLANNED event should have new amount")
                            .isEqualTo(9999.0);
                });
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Task 4.4 — scope=ALL delete marks rule deleted, FACT alive
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void scopeAll_delete_marks_rule_deleted_no_plan_events_remain() throws Exception {
        String catId = getFirstCategoryId();
        LocalDate startDate = LocalDate.now().plusDays(1);
        int dayOfMonth = startDate.getDayOfMonth();
        LocalDate endDate = startDate.plusMonths(5);

        String createBody = """
            {
              "date": "%s",
              "categoryId": "%s",
              "type": "EXPENSE",
              "plannedAmount": 3000,
              "priority": "LOW",
              "description": "Подписка",
              "recurring": {
                "frequency": "MONTHLY",
                "dayOfMonth": %d,
                "startDate": "%s",
                "endDate": "%s"
              }
            }
            """.formatted(startDate, catId, dayOfMonth, startDate, endDate);

        String createResp = mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String headEventId = objectMapper.readTree(createResp).get("id").asText();
        String ruleId = objectMapper.readTree(createResp).get("recurringRuleId").asText();

        // DELETE with scope=ALL
        mockMvc.perform(delete("/api/v1/events/" + headEventId)
                        .param("scope", "ALL"))
                .andExpect(status().isNoContent());

        // Re-list events for the period — should return 0 active PLAN events for this rule
        String listJson = mockMvc.perform(get("/api/v1/events")
                        .param("startDate", startDate.toString())
                        .param("endDate", endDate.toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        List<Map<String, Object>> events = objectMapper.readValue(listJson, List.class);
        long eventsForRule = events.stream()
                .filter(e -> ruleId.equals(e.get("recurringRuleId")))
                .count();
        assertThat(eventsForRule)
                .as("All PLAN events for the rule must be soft-deleted")
                .isZero();

        // Verify rule is marked deleted in DB
        assertThat(ruleRepository.findById(UUID.fromString(ruleId)))
                .isPresent()
                .hasValueSatisfying(rule -> assertThat(rule.isDeleted())
                        .as("Rule must be soft-deleted")
                        .isTrue());
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Regression — scope=FOLLOWING с головного события не должен падать 500:
    // endDate = headDate - 1 нарушил бы chk_end_after_start; ветка эквивалентна ALL.
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void scopeFollowing_delete_from_head_event_retires_whole_rule() throws Exception {
        String catId = getFirstCategoryId();
        LocalDate startDate = LocalDate.now().plusDays(1);
        int dayOfMonth = startDate.getDayOfMonth();
        LocalDate endDate = startDate.plusMonths(5);

        String createBody = """
            {
              "date": "%s",
              "categoryId": "%s",
              "type": "EXPENSE",
              "plannedAmount": 3000,
              "priority": "LOW",
              "description": "Подписка",
              "recurring": {
                "frequency": "MONTHLY",
                "dayOfMonth": %d,
                "startDate": "%s",
                "endDate": "%s"
              }
            }
            """.formatted(startDate, catId, dayOfMonth, startDate, endDate);

        String createResp = mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String headEventId = objectMapper.readTree(createResp).get("id").asText();
        String ruleId = objectMapper.readTree(createResp).get("recurringRuleId").asText();

        mockMvc.perform(delete("/api/v1/events/" + headEventId)
                        .param("scope", "FOLLOWING"))
                .andExpect(status().isNoContent());

        String listJson = mockMvc.perform(get("/api/v1/events")
                        .param("startDate", startDate.toString())
                        .param("endDate", endDate.toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        List<Map<String, Object>> events = objectMapper.readValue(listJson, List.class);
        long eventsForRule = events.stream()
                .filter(e -> ruleId.equals(e.get("recurringRuleId")))
                .count();
        assertThat(eventsForRule)
                .as("FOLLOWING с головы не оставляет ни одного PLAN-события")
                .isZero();

        assertThat(ruleRepository.findById(UUID.fromString(ruleId)))
                .isPresent()
                .hasValueSatisfying(rule -> {
                    assertThat(rule.isDeleted())
                            .as("FOLLOWING с головы эквивалентен ALL — правило soft-deleted")
                            .isTrue();
                    assertThat(rule.getEndDate())
                            .as("endDate обязан удовлетворять chk_end_after_start")
                            .isAfterOrEqualTo(rule.getStartDate());
                });
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Task 4.5 — indefinite rule lazy-extends through GET /pocket
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void indefiniteRule_lazyExtend_through_pocket() throws Exception {
        // Per spec: createFromDto generates up to now+36mo horizon.
        // extendIndefiniteRules is called by PocketInputAssembler.build().
        //
        // Simulating gap in coverage by soft-deleting the tail; the pocket must lazily
        // regenerate them via extendIndefiniteRules.
        //
        // The partial unique index uq_events_rule_date_active only covers active rows
        // (is_deleted=false), so soft-deleted events do not block re-insertion of new
        // active rows for the same (rule_id, date) pairs — this is the intended design.
        String catId = getFirstCategoryId();
        LocalDate startDate = LocalDate.now().plusDays(1);
        int dayOfMonth = startDate.getDayOfMonth();

        // Create indefinite rule (no endDate)
        String createBody = """
            {
              "date": "%s",
              "categoryId": "%s",
              "type": "INCOME",
              "plannedAmount": 50000,
              "priority": "HIGH",
              "description": "Зарплата бессрочная",
              "recurring": {
                "frequency": "MONTHLY",
                "dayOfMonth": %d,
                "startDate": "%s"
              }
            }
            """.formatted(startDate, catId, dayOfMonth, startDate);

        String createResp = mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String ruleId = objectMapper.readTree(createResp).get("recurringRuleId").asText();
        UUID ruleUuid = UUID.fromString(ruleId);

        // Fetch all active events for this rule, sorted by date
        List<ru.selfin.backend.model.FinancialEvent> allForRule = eventRepository.findAll().stream()
                .filter(e -> !e.isDeleted()
                        && e.getRecurringRule() != null
                        && e.getRecurringRule().getId().equals(ruleUuid))
                .sorted(java.util.Comparator.comparing(ru.selfin.backend.model.FinancialEvent::getDate))
                .collect(java.util.stream.Collectors.toList());

        // createFromDto generates 36mo worth of events — expect ~36 occurrences
        assertThat(allForRule.size())
                .as("Should have generated ~36 monthly events at creation")
                .isGreaterThanOrEqualTo(35);

        // Soft-delete the last 3 events to simulate a gap in coverage
        int totalBeforeDeletion = allForRule.size();
        List<ru.selfin.backend.model.FinancialEvent> tailToDelete =
                allForRule.subList(totalBeforeDeletion - 3, totalBeforeDeletion);
        for (ru.selfin.backend.model.FinancialEvent event : tailToDelete) {
            event.setDeleted(true);
            eventRepository.save(event);
        }

        // countBefore reflects the gap (~33 active events)
        long countBefore = eventRepository.findAll().stream()
                .filter(e -> !e.isDeleted()
                        && e.getRecurringRule() != null
                        && e.getRecurringRule().getId().equals(ruleUuid))
                .count();
        assertThat(countBefore)
                .as("After soft-deleting 3 tail events, active count should be ~33")
                .isEqualTo(totalBeforeDeletion - 3);

        // GET pocket triggers extendIndefiniteRules — must regenerate the missing tail
        mockMvc.perform(get("/api/v1/pocket"))
                .andExpect(status().isOk());

        // Count events after pocket call
        long countAfter = eventRepository.findAll().stream()
                .filter(e -> !e.isDeleted()
                        && e.getRecurringRule() != null
                        && e.getRecurringRule().getId().equals(ruleUuid))
                .count();

        // extendIndefiniteRules must have regenerated the 3 deleted tail events
        assertThat(countAfter)
                .as("Lazy-extend must regenerate missing tail events: countAfter > countBefore")
                .isGreaterThan(countBefore);

        // Coverage must be restored to at least now+36mo horizon
        assertThat(countAfter)
                .as("Lazy-extend must restore coverage to spec horizon (~36 events)")
                .isGreaterThanOrEqualTo(36);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Task 4.6 — retroactive recurring create rejected (I3)
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void retroactiveRecurring_create_rejected_with_400() throws Exception {
        String catId = getFirstCategoryId();
        // startDate = yesterday (past) — violates I3
        LocalDate yesterday = LocalDate.now().minusDays(1);

        String body = """
            {
              "date": "%s",
              "categoryId": "%s",
              "type": "EXPENSE",
              "plannedAmount": 1000,
              "priority": "MEDIUM",
              "description": "Просроченная подписка",
              "recurring": {
                "frequency": "MONTHLY",
                "dayOfMonth": %d,
                "startDate": "%s",
                "endDate": "%s"
              }
            }
            """.formatted(yesterday, catId, yesterday.getDayOfMonth(),
                yesterday, yesterday.plusMonths(6));

        long ruleCountBefore = ruleRepository.count();

        mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());

        // No new rule should have been created
        long ruleCountAfter = ruleRepository.count();
        assertThat(ruleCountAfter)
                .as("No recurring_rule row should have been inserted")
                .isEqualTo(ruleCountBefore);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Task 4.7 — YEARLY 29 February clamp at create
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void yearly_29February_clamped_to_last_day_of_month() throws Exception {
        String catId = getFirstCategoryId();
        // Non-leap year 2027, day=29, monthOfYear=2
        // Expected dates: 2027-02-28, 2028-02-29, 2029-02-28, 2030-02-28
        String startDate = "2027-02-28";
        String endDate = "2030-03-01";

        String body = """
            {
              "date": "%s",
              "categoryId": "%s",
              "type": "EXPENSE",
              "plannedAmount": 12000,
              "priority": "MEDIUM",
              "description": "Годовая страховка",
              "recurring": {
                "frequency": "YEARLY",
                "dayOfMonth": 29,
                "monthOfYear": 2,
                "startDate": "%s",
                "endDate": "%s"
              }
            }
            """.formatted(startDate, catId, startDate, endDate);

        String createResp = mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recurringRuleId").exists())
                .andReturn().getResponse().getContentAsString();
        String ruleId = objectMapper.readTree(createResp).get("recurringRuleId").asText();

        String listJson = mockMvc.perform(get("/api/v1/events")
                        .param("startDate", startDate)
                        .param("endDate", endDate))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // ANO-200: фильтруем по ruleId, как остальные тесты класса, — они делят одну БД.
        // Соседний scopeAll_update_preserves_executed_fact_event кладёт месячное событие на
        // «сегодня + 1 день + 5 месяцев»; с 27.09.2026 оно попадает в это окно, и счёт без
        // фильтра давал 5 вместо 4.
        List<Map<String, Object>> allEvents = objectMapper.readValue(listJson, List.class);
        List<Map<String, Object>> events = allEvents.stream()
                .filter(e -> ruleId.equals(e.get("recurringRuleId")))
                .toList();
        assertThat(events).hasSize(4);

        List<String> expectedDates = List.of("2027-02-28", "2028-02-29", "2029-02-28", "2030-02-28");
        List<String> actualDates = events.stream()
                .map(e -> (String) e.get("date"))
                .toList();

        assertThat(actualDates).containsExactlyElementsOf(expectedDates);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Task 4.8 — start_date immutability via PUT (I8)
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void startDate_immutable_put_returns_400() throws Exception {
        String catId = getFirstCategoryId();
        LocalDate startDate = LocalDate.now().plusDays(1);
        int dayOfMonth = startDate.getDayOfMonth();
        LocalDate endDate = startDate.plusMonths(5);

        String createBody = """
            {
              "date": "%s",
              "categoryId": "%s",
              "type": "EXPENSE",
              "plannedAmount": 2000,
              "priority": "MEDIUM",
              "description": "Ежемесячный платеж",
              "recurring": {
                "frequency": "MONTHLY",
                "dayOfMonth": %d,
                "startDate": "%s",
                "endDate": "%s"
              }
            }
            """.formatted(startDate, catId, dayOfMonth, startDate, endDate);

        String createResp = mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String headEventId = objectMapper.readTree(createResp).get("id").asText();

        // Attempt to PUT with a different startDate — should return 400 (I8)
        LocalDate differentStartDate = startDate.plusDays(5);
        String updateBody = """
            {
              "date": "%s",
              "categoryId": "%s",
              "type": "EXPENSE",
              "plannedAmount": 2500,
              "priority": "MEDIUM",
              "description": "Ежемесячный платеж изменен",
              "recurring": {
                "frequency": "MONTHLY",
                "dayOfMonth": %d,
                "startDate": "%s",
                "endDate": "%s"
              }
            }
            """.formatted(startDate, catId, dayOfMonth, differentStartDate, endDate);

        mockMvc.perform(put("/api/v1/events/" + headEventId)
                        .param("scope", "ALL")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody))
                .andExpect(status().isBadRequest());

        // Verify rule's startDate is unchanged in DB
        String ruleId = objectMapper.readTree(createResp).get("recurringRuleId").asText();
        assertThat(ruleRepository.findById(UUID.fromString(ruleId)))
                .isPresent()
                .hasValueSatisfying(rule ->
                        assertThat(rule.getStartDate())
                                .as("startDate must remain unchanged (I8)")
                                .isEqualTo(startDate));
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Task 4.9 — FACT inherits recurring_rule_id
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void fact_inherits_recurringRuleId_from_parent_plan() throws Exception {
        String catId = getFirstCategoryId();
        LocalDate startDate = LocalDate.now().plusDays(1);
        int dayOfMonth = startDate.getDayOfMonth();
        LocalDate endDate = startDate.plusMonths(5);

        String createBody = """
            {
              "date": "%s",
              "categoryId": "%s",
              "type": "EXPENSE",
              "plannedAmount": 7000,
              "priority": "HIGH",
              "description": "Рекуррентный платеж",
              "recurring": {
                "frequency": "MONTHLY",
                "dayOfMonth": %d,
                "startDate": "%s",
                "endDate": "%s"
              }
            }
            """.formatted(startDate, catId, dayOfMonth, startDate, endDate);

        String createResp = mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String planId = objectMapper.readTree(createResp).get("id").asText();
        String ruleId = objectMapper.readTree(createResp).get("recurringRuleId").asText();

        // Факт к плану — запись (Р3, ANO-25); полная сумма переводит план в EXECUTED.
        // Дата факта — сегодня: план завтра, а факт будущей датой сервер не принимает.
        String factBody = """
            { "date": "%s", "factAmount": 7000, "description": "Оплачено фактически" }
            """.formatted(LocalDate.now());
        mockMvc.perform(post("/api/v1/events/" + planId + "/facts")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(factBody))
                .andExpect(status().isOk());

        // План сохраняет правило — факт к нему его не отнимает
        String planAfterPatch = mockMvc.perform(get("/api/v1/events")
                        .param("startDate", startDate.toString())
                        .param("endDate", startDate.toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        List<Map<String, Object>> planEvents = objectMapper.readValue(planAfterPatch, List.class);
        Map<String, Object> planEvent = planEvents.stream()
                .filter(e -> planId.equals(e.get("id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Plan event not found"));

        assertThat(planEvent.get("recurringRuleId"))
                .as("PLAN event must retain recurringRuleId after its fact is recorded")
                .isEqualTo(ruleId);
        assertThat(planEvent.get("status")).isEqualTo("EXECUTED");
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Task 4.10 — invalid recurring.frequency=BIWEEKLY rejected with 400 (no extra frequencies)
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void invalidFrequency_biweekly_returns_400() throws Exception {
        String catId = getFirstCategoryId();
        LocalDate startDate = LocalDate.now().plusDays(1);

        // Only WEEKLY, MONTHLY, YEARLY are valid — BIWEEKLY must be rejected with 400
        String body = """
            {
              "date": "%s",
              "categoryId": "%s",
              "type": "EXPENSE",
              "plannedAmount": 1000,
              "priority": "MEDIUM",
              "description": "Раз в две недели",
              "recurring": {
                "frequency": "BIWEEKLY",
                "dayOfMonth": 5,
                "startDate": "%s"
              }
            }
            """.formatted(startDate, catId, startDate);

        mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Weekly recurring: generation, month transition, THIS/FOLLOWING/ALL, finish, lazy-extend
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    void weeklyRecurring_generate_monthTransition_editScopes_finish_and_lazyExtend() throws Exception {
        String catA = createCategory("Продукты-неделя", "EXPENSE");
        String catB = createCategory("Кафе-неделя", "EXPENSE");

        // Start on a Wednesday near the end of next month so the 6-week series crosses a month boundary
        LocalDate base = LocalDate.now().plusMonths(1).withDayOfMonth(20);
        LocalDate start = base.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.WEDNESDAY));
        LocalDate end = start.plusWeeks(5);

        String createBody = """
            {
              "date": "%s",
              "categoryId": "%s",
              "type": "EXPENSE",
              "plannedAmount": 4000,
              "priority": "MEDIUM",
              "description": "Закупка продуктов",
              "recurring": {
                "frequency": "WEEKLY",
                "dayOfMonth": %d,
                "dayOfWeek": 3,
                "startDate": "%s",
                "endDate": "%s"
              }
            }
            """.formatted(start, catA, start.getDayOfMonth(), start, end);

        String createResp = mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recurringFrequency").value("WEEKLY"))
                .andExpect(jsonPath("$.recurringDayOfWeek").value(3))
                .andReturn().getResponse().getContentAsString();

        UUID ruleId = UUID.fromString(objectMapper.readTree(createResp).get("recurringRuleId").asText());
        List<Map<String, Object>> created = eventsOfRule(ruleId, start, end);
        assertThat(created).hasSize(6);
        assertThat(created).extracting(e -> (String) e.get("date")).containsExactly(
                start.toString(),
                start.plusWeeks(1).toString(),
                start.plusWeeks(2).toString(),
                start.plusWeeks(3).toString(),
                start.plusWeeks(4).toString(),
                start.plusWeeks(5).toString());
        // Verify series actually crosses a month boundary
        assertThat(start.getMonth()).isNotEqualTo(end.getMonth());

        // 1. THIS edit on week #2 (index 1) -> only index 1 changes
        String w2Id = (String) created.get(1).get("id");
        String w2Date = (String) created.get(1).get("date");
        mockMvc.perform(put("/api/v1/events/" + w2Id).param("scope", "THIS")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"date": "%s", "categoryId": "%s", "type": "EXPENSE",
                             "plannedAmount": 4500, "priority": "MEDIUM", "description": "Разовая правка"}
                            """.formatted(w2Date, catA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.plannedAmount").value(4500));

        // 2. FOLLOWING edit on week #3 (index 2): move Wednesday -> Monday of SAME week + change category & amount!
        //    Weeks #1 and #2 (earlier in the same month!) MUST remain untouched!
        String w3Id = (String) created.get(2).get("id");
        LocalDate w3Monday = start.plusWeeks(2).minusDays(2);
        mockMvc.perform(put("/api/v1/events/" + w3Id).param("scope", "FOLLOWING")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"date": "%s", "categoryId": "%s", "type": "EXPENSE",
                             "plannedAmount": 5000, "priority": "MEDIUM", "description": "Продукты пн",
                             "recurring": {"frequency": "WEEKLY", "dayOfMonth": %d, "dayOfWeek": 1, "endDate": "%s"}}
                            """.formatted(w3Monday, catB, w3Monday.getDayOfMonth(), end)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.date").value(w3Monday.toString()))
                .andExpect(jsonPath("$.categoryId").value(catB))
                .andExpect(jsonPath("$.recurringDayOfWeek").value(1));

        List<Map<String, Object>> afterFollowing = eventsOfRule(ruleId, start, end);
        assertThat(afterFollowing).extracting(e -> (String) e.get("date")).containsExactly(
                start.toString(),
                start.plusWeeks(1).toString(),
                w3Monday.toString(),
                w3Monday.plusWeeks(1).toString(),
                w3Monday.plusWeeks(2).toString(),
                w3Monday.plusWeeks(3).toString());
        assertThat(afterFollowing.get(0)).containsEntry("categoryId", catA);
        assertThat(((Number) afterFollowing.get(1).get("plannedAmount")).doubleValue()).isEqualTo(4500.0);
        assertThat(afterFollowing.get(2)).containsEntry("categoryId", catB);
        assertThat(((Number) afterFollowing.get(2).get("plannedAmount")).doubleValue()).isEqualTo(5000.0);

        // 3. Finish series («Закончить серию») on index 3 (w3Monday + 1w) -> stops there
        String w4Id = (String) afterFollowing.get(3).get("id");
        LocalDate w4Date = w3Monday.plusWeeks(1);
        mockMvc.perform(put("/api/v1/events/" + w4Id).param("scope", "FOLLOWING")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"date": "%s", "categoryId": "%s", "type": "EXPENSE",
                             "plannedAmount": 5000, "priority": "MEDIUM", "description": "Продукты пн",
                             "recurring": {"frequency": "WEEKLY", "dayOfMonth": %d, "dayOfWeek": 1, "endDate": "%s"}}
                            """.formatted(w4Date, catB, w4Date.getDayOfMonth(), w4Date)))
                .andExpect(status().isOk());
        assertThat(eventsOfRule(ruleId, start, end)).hasSize(4);

        // 4. Indefinite WEEKLY rule appears in /indefinite-plan-rules with dayOfWeek and lazy-extends via /pocket
        LocalDate indefStart = LocalDate.now().plusDays(1);
        int indefDow = indefStart.getDayOfWeek().getValue();
        String indefResp = mockMvc.perform(post("/api/v1/events")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"date": "%s", "categoryId": "%s", "type": "EXPENSE",
                             "plannedAmount": 2000, "priority": "MEDIUM", "description": "Бессрочная неделя",
                             "recurring": {"frequency": "WEEKLY", "startDate": "%s"}}
                            """.formatted(indefStart, catA, indefStart)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recurringDayOfWeek").value(indefDow))
                .andReturn().getResponse().getContentAsString();
        UUID indefRuleId = UUID.fromString(objectMapper.readTree(indefResp).get("recurringRuleId").asText());

        byte[] rulesBytes = mockMvc.perform(get("/api/v1/events/indefinite-plan-rules"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        List<IndefinitePlanRuleDto> rules = objectMapper.readerForListOf(IndefinitePlanRuleDto.class).readValue(rulesBytes);
        var weeklyRuleDto = rules.stream().filter(r -> r.id().equals(indefRuleId)).findFirst().orElseThrow();
        assertThat(weeklyRuleDto.frequency()).isEqualTo(RecurringFrequency.WEEKLY);
        assertThat(weeklyRuleDto.dayOfWeek()).isEqualTo(indefDow);

        // Заведение ставит строки до «сегодня + 36 месяцев», кармашек — до конца 36-го месяца (PocketScope.maxEnd): первое
        // чтение дописывает разницу, и только после него счёт строк ниже не зависит от дня прогона.
        mockMvc.perform(get("/api/v1/pocket")).andExpect(status().isOk());

        // Soft-delete last 3 weekly occurrences and verify lazy-extend regenerates them
        List<ru.selfin.backend.model.FinancialEvent> indefEvents = eventRepository.findAll().stream()
                .filter(e -> !e.isDeleted() && e.getRecurringRule() != null && e.getRecurringRule().getId().equals(indefRuleId))
                .sorted(java.util.Comparator.comparing(ru.selfin.backend.model.FinancialEvent::getDate))
                .toList();
        int initialCount = indefEvents.size();
        assertThat(initialCount).isGreaterThanOrEqualTo(150);
        for (var ev : indefEvents.subList(initialCount - 3, initialCount)) {
            ev.setDeleted(true);
            eventRepository.save(ev);
        }
        mockMvc.perform(get("/api/v1/pocket")).andExpect(status().isOk());
        long restoredCount = eventRepository.findAll().stream()
                .filter(e -> !e.isDeleted() && e.getRecurringRule() != null && e.getRecurringRule().getId().equals(indefRuleId))
                .count();
        assertThat(restoredCount).isEqualTo(initialCount);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Category change on recurring series (THIS / FOLLOWING / ALL) + partial pay
    // ─────────────────────────────────────────────────────────────────────────

    private String createCategory(String name, String type) throws Exception {
        String resp = mockMvc.perform(post("/api/v1/categories")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": "%s", "type": "%s", "priority": "HIGH"}
                                """.formatted(name + " " + UUID.randomUUID(), type)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(resp).get("id").asText();
    }

    @Test
    void categoryChange_THIS_FOLLOWING_ALL_preservesExecutedAndPartiallyPaid_andUpdatesOpenPlans() throws Exception {
        String subsCat = createCategory("Подписки", "EXPENSE");
        String commSubsCat = createCategory("Связь и подписки", "EXPENSE");
        String thirdCat = createCategory("Интернет", "EXPENSE");

        LocalDate today = LocalDate.now();
        // 5 monthly occurrences starting on day 15 of next month, then shifted back 2 months in DB
        // so we have real past EXECUTED (-2m), past unpaid (-1m), partially paid (0m), and future unpaid (+1m, +2m).
        LocalDate initialStart = today.plusMonths(1).withDayOfMonth(15);
        LocalDate initialEnd = initialStart.plusMonths(4);
        JsonNode created = createSchedule(subsCat, initialStart, initialEnd, "MONTHLY", "Яндекс Плюс");
        UUID ruleId = UUID.fromString(created.get("recurringRuleId").asText());

        // Shift rule and generated events back by 3 months so occurrences sit at -2m, -1m, 0m (<= today or near), +1m, +2m
        LocalDate mMinus2 = initialStart.minusMonths(3);
        LocalDate mMinus1 = initialStart.minusMonths(2);
        LocalDate m0 = initialStart.minusMonths(1);
        LocalDate mPlus1 = initialStart;
        LocalDate mPlus2 = initialStart.plusMonths(1);
        jdbcTemplate.update("UPDATE recurring_rule SET start_date = ?, end_date = ? WHERE id = ?", mMinus2, mPlus2, ruleId);
        // Two-step shift avoids intermediate collision on uq_events_rule_date_active during multi-row UPDATE
        jdbcTemplate.update("UPDATE financial_events SET date = date - INTERVAL '10 years' WHERE recurring_rule_id = ?", ruleId);
        jdbcTemplate.update("UPDATE financial_events SET date = date + INTERVAL '10 years' - INTERVAL '3 months' WHERE recurring_rule_id = ?", ruleId);

        List<Map<String, Object>> rows = eventsOfRule(ruleId, mMinus2, mPlus2);
        assertThat(rows).hasSize(5);
        String idMinus2 = (String) rows.get(0).get("id");
        String idMinus1 = (String) rows.get(1).get("id");
        String idM0 = (String) rows.get(2).get("id");
        String idPlus1 = (String) rows.get(3).get("id");
        String idPlus2 = (String) rows.get(4).get("id");

        // Pay mMinus2 in full -> EXECUTED
        String fullFactResp = mockMvc.perform(post("/api/v1/events/" + idMinus2 + "/facts")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"date\": \"" + today + "\", \"factAmount\": 2300}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String fullFactId = objectMapper.readTree(fullFactResp).get("id").asText();

        // Pay m0 partially (800 of 2300) -> status remains PLANNED with linked FACT
        String partialFactResp = mockMvc.perform(post("/api/v1/events/" + idM0 + "/facts")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"date\": \"" + today + "\", \"factAmount\": 800}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String partialFactId = objectMapper.readTree(partialFactResp).get("id").asText();

        // 1. THIS on mPlus2 -> changes only mPlus2
        putSeriesCategory(idPlus2, "THIS", mPlus2, commSubsCat, mPlus2).andExpect(status().isOk())
                .andExpect(jsonPath("$.categoryId").value(commSubsCat));
        assertThat(ruleRepository.findById(ruleId).orElseThrow().getCategory().getId())
                .isEqualTo(UUID.fromString(subsCat));
        assertThat(eventsOfRule(ruleId, mMinus2, mPlus2))
                .extracting(e -> (String) e.get("categoryId"))
                .containsExactly(subsCat, subsCat, subsCat, subsCat, commSubsCat);

        // 2. FOLLOWING from m0 (partially paid!) -> rule updated, mPlus1 & mPlus2 updated,
        //    mMinus2 (EXECUTED), mMinus1 (earlier unpaid), and m0 (partially paid) stay preserved with FACT links intact!
        putSeriesCategory(idM0, "FOLLOWING", m0, commSubsCat, mPlus2).andExpect(status().isOk());
        assertThat(ruleRepository.findById(ruleId).orElseThrow().getCategory().getId())
                .isEqualTo(UUID.fromString(commSubsCat));

        List<Map<String, Object>> afterFollowing = eventsOfRule(ruleId, mMinus2, mPlus2);
        assertThat(afterFollowing).hasSize(5); // no duplicate on m0!
        assertThat(afterFollowing.get(0)).containsEntry("id", idMinus2).containsEntry("categoryId", subsCat).containsEntry("status", "EXECUTED");
        assertThat(afterFollowing.get(1)).containsEntry("id", idMinus1).containsEntry("categoryId", subsCat);
        assertThat(afterFollowing.get(2)).containsEntry("id", idM0).containsEntry("categoryId", subsCat).containsEntry("status", "PLANNED")
                .containsEntry("linkedFactsCount", 1);
        assertThat(((Number) afterFollowing.get(2).get("linkedFactsAmount")).doubleValue()).isEqualTo(800.0);
        assertThat(afterFollowing.get(3).get("categoryId")).isEqualTo(commSubsCat);
        assertThat(afterFollowing.get(4).get("categoryId")).isEqualTo(commSubsCat);

        // 3. ALL from mPlus1 -> thirdCat updates past unpaid (mMinus1) + future unpaid (mPlus1, mPlus2),
        //    while EXECUTED (mMinus2) and partially paid (m0) stay untouched with linked FACTs intact!
        String currentPlus1Id = (String) afterFollowing.get(3).get("id");
        putSeriesCategory(currentPlus1Id, "ALL", mPlus1, thirdCat, mPlus2).andExpect(status().isOk())
                .andExpect(jsonPath("$.categoryId").value(thirdCat));
        assertThat(ruleRepository.findById(ruleId).orElseThrow().getCategory().getId())
                .isEqualTo(UUID.fromString(thirdCat));

        List<Map<String, Object>> afterAll = eventsOfRule(ruleId, mMinus2, mPlus2);
        assertThat(afterAll).hasSize(5);
        assertThat(afterAll.get(0)).containsEntry("id", idMinus2).containsEntry("categoryId", subsCat).containsEntry("status", "EXECUTED");
        assertThat(afterAll.get(1)).containsEntry("categoryId", thirdCat).containsEntry("status", "PLANNED");
        assertThat(afterAll.get(2)).containsEntry("id", idM0).containsEntry("categoryId", subsCat).containsEntry("status", "PLANNED")
                .containsEntry("linkedFactsCount", 1);
        assertThat(((Number) afterAll.get(2).get("linkedFactsAmount")).doubleValue()).isEqualTo(800.0);
        assertThat(afterAll.get(3).get("categoryId")).isEqualTo(thirdCat);
        assertThat(afterAll.get(4).get("categoryId")).isEqualTo(thirdCat);

        // Verify both recorded FACTs are alive and still linked to active plans with original category
        assertThat(jdbcTemplate.queryForObject(
                "SELECT parent_event_id::text FROM financial_events WHERE id = ?::uuid AND is_deleted = false",
                String.class, fullFactId)).isEqualTo(idMinus2);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT parent_event_id::text FROM financial_events WHERE id = ?::uuid AND is_deleted = false",
                String.class, partialFactId)).isEqualTo(idM0);

        // 4. After regenerate, resettlePlan still works on partially paid m0:
        //    pay remaining 1500 -> m0 becomes EXECUTED; delete that fact -> m0 returns to PLANNED (800 paid, 1500 open)
        String topUpFactResp = mockMvc.perform(post("/api/v1/events/" + idM0 + "/facts")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"date\": \"" + today + "\", \"factAmount\": 1500}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String topUpFactId = objectMapper.readTree(topUpFactResp).get("id").asText();
        assertThat(eventRepository.findById(UUID.fromString(idM0)).orElseThrow().getStatus())
                .isEqualTo(ru.selfin.backend.model.enums.EventStatus.EXECUTED);

        mockMvc.perform(delete("/api/v1/events/" + topUpFactId).param("scope", "THIS"))
                .andExpect(status().isNoContent());
        assertThat(eventRepository.findById(UUID.fromString(idM0)).orElseThrow().getStatus())
                .isEqualTo(ru.selfin.backend.model.enums.EventStatus.PLANNED);

        // 5. DELETE scope=ALL removes ALL open plans (including open remainder of partially paid m0 and past unpaid mMinus1),
        //    leaves EXECUTED plan (mMinus2) and both recorded FACTs alive!
        mockMvc.perform(delete("/api/v1/events/" + afterAll.get(3).get("id")).param("scope", "ALL"))
                .andExpect(status().isNoContent());
        List<Map<String, Object>> afterDelete = eventsOfRule(ruleId, mMinus2, mPlus2);
        assertThat(afterDelete).extracting(e -> (String) e.get("id"))
                .containsExactly(idMinus2);
        assertThat(ruleRepository.findById(ruleId).orElseThrow().isDeleted()).isTrue();
        assertThat(ruleRepository.findById(ruleId).orElseThrow().getEndDate()).isEqualTo(mMinus2);

        // Open remainder of partially paid m0 is gone from forecast queries too (no ghost 1500 reserve)
        assertThat(eventRepository.findPlannedEventsByDateRange(mMinus2, mPlus2))
                .extracting(ru.selfin.backend.model.FinancialEvent::getId)
                .doesNotContain(UUID.fromString(idM0), UUID.fromString(idMinus1));
        assertThat(eventRepository.findOverdueMandatoryExpenses(mMinus2.minusDays(1), mPlus2))
                .extracting(ru.selfin.backend.model.FinancialEvent::getId)
                .doesNotContain(UUID.fromString(idM0), UUID.fromString(idMinus1));

        // Recorded FACTs (fullFact and partialFact) remain alive in DB and journal
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_deleted FROM financial_events WHERE id = ?::uuid",
                Boolean.class, fullFactId)).isFalse();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_deleted FROM financial_events WHERE id = ?::uuid",
                Boolean.class, partialFactId)).isFalse();

        // 6. Deleting partialFact AFTER DELETE ALL must NOT resurrect soft-deleted m0 into forecast;
        //    deleting fullFact recalculates alive EXECUTED mMinus2 back to PLANNED via resettlePlan.
        mockMvc.perform(delete("/api/v1/events/" + partialFactId).param("scope", "THIS"))
                .andExpect(status().isNoContent());
        assertThat(eventRepository.findById(UUID.fromString(idM0)).orElseThrow().isDeleted()).isTrue();
        assertThat(eventRepository.findPlannedEventsByDateRange(mMinus2, mPlus2))
                .extracting(ru.selfin.backend.model.FinancialEvent::getId)
                .doesNotContain(UUID.fromString(idM0));

        mockMvc.perform(delete("/api/v1/events/" + fullFactId).param("scope", "THIS"))
                .andExpect(status().isNoContent());
        var resettledMinus2 = eventRepository.findById(UUID.fromString(idMinus2)).orElseThrow();
        assertThat(resettledMinus2.isDeleted()).isFalse();
        assertThat(resettledMinus2.getStatus()).isEqualTo(ru.selfin.backend.model.enums.EventStatus.PLANNED);
    }

    @Test
    void deleteScope_FOLLOWING_fromPartiallyPaidPlan_removesOpenRemainder_keepsEarlierOpenAndRecordedFact() throws Exception {
        String cat = createCategory("Подписки-delete-following", "EXPENSE");
        LocalDate today = LocalDate.now();
        LocalDate start = today.plusDays(2);
        LocalDate end = start.plusMonths(2);
        JsonNode created = createSchedule(cat, start, end, "MONTHLY", "Облако");
        UUID ruleId = UUID.fromString(created.get("recurringRuleId").asText());

        List<Map<String, Object>> rows = eventsOfRule(ruleId, start, end);
        assertThat(rows).hasSize(3);
        String id1 = (String) rows.get(0).get("id");
        String id2 = (String) rows.get(1).get("id");
        String id3 = (String) rows.get(2).get("id");

        // Partially pay 2nd occurrence (500 of 2300)
        String partialResp = mockMvc.perform(post("/api/v1/events/" + id2 + "/facts")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"date\": \"" + today + "\", \"factAmount\": 500}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String partialFactId = objectMapper.readTree(partialResp).get("id").asText();

        // DELETE scope=THIS on partially paid plan -> 409 CONFLICT
        mockMvc.perform(delete("/api/v1/events/" + id2).param("scope", "THIS"))
                .andExpect(status().isConflict());

        // DELETE scope=FOLLOWING on partially paid 2nd occurrence:
        // keeps 1st open plan, removes open remainder of 2nd + 3rd plan, keeps recorded partialFact!
        mockMvc.perform(delete("/api/v1/events/" + id2).param("scope", "FOLLOWING"))
                .andExpect(status().isNoContent());

        List<Map<String, Object>> remaining = eventsOfRule(ruleId, start, end);
        assertThat(remaining).extracting(e -> (String) e.get("id")).containsExactly(id1);
        assertThat(eventRepository.findPlannedEventsByDateRange(start, end))
                .extracting(ru.selfin.backend.model.FinancialEvent::getId)
                .contains(UUID.fromString(id1))
                .doesNotContain(UUID.fromString(id2), UUID.fromString(id3));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_deleted FROM financial_events WHERE id = ?::uuid",
                Boolean.class, partialFactId)).isFalse();

        // Deleting partialFact later must NOT resurrect soft-deleted 2nd plan
        mockMvc.perform(delete("/api/v1/events/" + partialFactId).param("scope", "THIS"))
                .andExpect(status().isNoContent());
        assertThat(eventRepository.findById(UUID.fromString(id2)).orElseThrow().isDeleted()).isTrue();
    }

    @Test
    void categoryChange_rejectsIncompatibleAndDeletedCategories_withoutMutatingRule() throws Exception {
        String subsCat = createCategory("Подписки-валидация", "EXPENSE");
        String incomeCat = createCategory("Доход-валидация", "INCOME");
        String deletedCat = createCategory("Удалённая-валидация", "EXPENSE");
        mockMvc.perform(delete("/api/v1/categories/" + deletedCat)).andExpect(status().isNoContent());

        LocalDate start = LocalDate.now().plusDays(2);
        LocalDate end = start.plusMonths(2);
        JsonNode created = createSchedule(subsCat, start, end, "MONTHLY", "Связь");
        String headId = created.get("id").asText();
        UUID ruleId = UUID.fromString(created.get("recurringRuleId").asText());

        // Incompatible INCOME category on EXPENSE series -> 400
        putSeriesCategory(headId, "FOLLOWING", start, incomeCat, end).andExpect(status().isBadRequest());
        putSeriesCategory(headId, "ALL", start, incomeCat, end).andExpect(status().isBadRequest());
        putSeriesCategory(headId, "THIS", start, incomeCat, end).andExpect(status().isBadRequest());

        // Deleted (other) category -> 404
        putSeriesCategory(headId, "FOLLOWING", start, deletedCat, end).andExpect(status().isNotFound());
        putSeriesCategory(headId, "ALL", start, deletedCat, end).andExpect(status().isNotFound());

        // System FUND_TRANSFER category -> 400 (if present in DB)
        List<String> transferCats = jdbcTemplate.queryForList(
                "SELECT id::text FROM categories WHERE system_kind = 'FUND_TRANSFER' AND is_deleted = false",
                String.class);
        if (!transferCats.isEmpty()) {
            putSeriesCategory(headId, "ALL", start, transferCats.get(0), end).andExpect(status().isBadRequest());
        }

        // Rule and all occurrences remain untouched with subsCat
        assertThat(ruleRepository.findById(ruleId).orElseThrow().getCategory().getId())
                .isEqualTo(UUID.fromString(subsCat));
        assertThat(eventsOfRule(ruleId, start, end))
                .allSatisfy(e -> assertThat(e.get("categoryId")).isEqualTo(subsCat));
    }

    private org.springframework.test.web.servlet.ResultActions putSeriesCategory(
            String eventId, String scope, LocalDate date, String categoryId, LocalDate endDate) throws Exception {
        String body = """
            {
              "date": "%s",
              "categoryId": "%s",
              "type": "EXPENSE",
              "plannedAmount": 2300,
              "priority": "HIGH",
              "description": "Яндекс Плюс",
              "recurring": {
                "frequency": "MONTHLY",
                "dayOfMonth": %d,
                "endDate": "%s"
              }
            }
            """.formatted(date, categoryId, date.getDayOfMonth(), endDate);
        return mockMvc.perform(put("/api/v1/events/" + eventId)
                .param("scope", scope)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    // ─────────────────────────────────────────────────────────────────────────
    // П4 (решение 84, ANO-266): серия помнит пропуск, сдвиг и оплаченный месяц
    // ─────────────────────────────────────────────────────────────────────────

    /** Правка серии формой карточки с другой датой: число — из даты, как шлёт фронт ({@code planEditDto}). */
    private void putSeries(String eventId, String scope, LocalDate date, String categoryId, long amount,
                           LocalDate endDate) throws Exception {
        putSeries(eventId, scope, date, date.getDayOfMonth(), categoryId, amount, endDate);
    }

    /** Дату не трогали — фронт шлёт прежнее число серии, а дата — та, на которой стоит строка. */
    private void putSeries(String eventId, String scope, LocalDate date, int dayOfMonth, String categoryId, long amount,
                           LocalDate endDate) throws Exception {
        mockMvc.perform(put("/api/v1/events/" + eventId).param("scope", scope)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"date": "%s", "categoryId": "%s", "type": "EXPENSE", "plannedAmount": %d,
                             "priority": "HIGH", "description": "Аренда",
                             "recurring": {"frequency": "MONTHLY", "dayOfMonth": %d, "endDate": "%s"}}
                            """.formatted(date, categoryId, amount, dayOfMonth, endDate)))
                .andExpect(status().isOk());
    }

    /** «Изменить этот»: только эта строка, на другую дату. */
    private void shift(String eventId, LocalDate to, String categoryId) throws Exception {
        mockMvc.perform(put("/api/v1/events/" + eventId).param("scope", "THIS")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"date": "%s", "categoryId": "%s", "type": "EXPENSE", "plannedAmount": 2300,
                             "priority": "HIGH", "description": "Аренда"}
                            """.formatted(to, categoryId)))
                .andExpect(status().isOk());
    }

    /** «Свободно» на полгода вперёд: все строки серии внутри срока. */
    private java.math.BigDecimal free() throws Exception {
        String body = mockMvc.perform(get("/api/v1/pocket").param("scope", "MONTHS:6"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return new java.math.BigDecimal(objectMapper.readTree(body).get("pocket").asText());
    }

    private List<String> datesOfRule(UUID ruleId, LocalDate from, LocalDate to) throws Exception {
        return eventsOfRule(ruleId, from, to).stream().map(e -> (String) e.get("date")).toList();
    }

    @Test
    void editSeries_remembersSkipShiftAndPaidMonth_freeMoneyUnchanged() throws Exception {
        String cat = createCategory("Аренда-П4", "EXPENSE");
        LocalDate m1 = LocalDate.now().plusMonths(1).withDayOfMonth(10);
        LocalDate m2 = m1.plusMonths(1), m3 = m1.plusMonths(2), m4 = m1.plusMonths(3);
        LocalDate from = m1.withDayOfMonth(1), to = m4.plusMonths(1);
        UUID ruleId = UUID.fromString(createSchedule(cat, m1, m4, "MONTHLY", "Аренда").get("recurringRuleId").asText());
        List<Map<String, Object>> rows = eventsOfRule(ruleId, from, to);
        String id1 = (String) rows.get(0).get("id"), id2 = (String) rows.get(1).get("id"), id3 = (String) rows.get(2).get("id");

        // Пропуск m1, сдвиг m2 на 13-е, 800 из 2 300 по m3.
        mockMvc.perform(delete("/api/v1/events/" + id1).param("scope", "THIS")).andExpect(status().isNoContent());
        shift(id2, m2.plusDays(3), cat);
        mockMvc.perform(post("/api/v1/events/" + id3 + "/facts").header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"date\": \"" + LocalDate.now() + "\", \"factAmount\": 800}"))
                .andExpect(status().isOk());
        java.math.BigDecimal before = free();

        // 1. «Изменить серию» — те же число и сумма: строки, которые человек трогал, остаются, как он их оставил.
        putSeries((String) eventsOfRule(ruleId, from, to).get(2).get("id"), "ALL", m4, cat, 2300, m4);
        assertThat(datesOfRule(ruleId, from, to)).as("пропуск не вернулся, сдвинутая — на своей дате")
                .containsExactly(m2.plusDays(3).toString(), m3.toString(), m4.toString());
        assertThat(eventsOfRule(ruleId, from, to).get(1)).containsEntry("id", id3).containsEntry("linkedFactsCount", 1);
        assertThat(eventsOfRule(ruleId, from, to).get(0)).as("у сдвинутой — дата правила: по ней фронт считает конец серии")
                .containsEntry("ruleDate", m2.toString());
        assertThat(free()).isEqualByComparingTo(before);

        // 2. «Этот и дальше» с частично оплаченной строки, число 10 → 20: в её месяце второй строки нет.
        putSeries(id3, "FOLLOWING", m3.withDayOfMonth(20), cat, 2300, m4.withDayOfMonth(20));
        assertThat(datesOfRule(ruleId, from, to))
                .containsExactly(m2.plusDays(3).toString(), m3.toString(), m4.withDayOfMonth(20).toString());
        assertThat(free()).isEqualByComparingTo(before);

        // 3. «Изменить серию» суммой 2 500 и числом 25: сдвинутая остаётся на своей дате с новой суммой,
        //    оплаченная частью — как была; «Свободно» меньше на 200 у двух открытых строк.
        String id4 = (String) eventsOfRule(ruleId, from, to).get(2).get("id");
        putSeries(id4, "ALL", m4.withDayOfMonth(25), cat, 2500, m4.withDayOfMonth(25));
        List<Map<String, Object>> after = eventsOfRule(ruleId, from, to);
        assertThat(after).extracting(e -> (String) e.get("date"))
                .containsExactly(m2.plusDays(3).toString(), m3.toString(), m4.withDayOfMonth(25).toString());
        assertThat(after).extracting(e -> ((Number) e.get("plannedAmount")).intValue()).containsExactly(2500, 2300, 2500);
        assertThat(free()).isEqualByComparingTo(before.subtract(new java.math.BigDecimal("400")));
    }

    @Test
    void rowsShiftedIntoNextMonth_stayPaymentsOfTheirOwnMonth() throws Exception {
        String cat = createCategory("Кружок-П4", "EXPENSE");
        LocalDate m1 = LocalDate.now().plusMonths(1).withDayOfMonth(10);
        LocalDate m2 = m1.plusMonths(1), m3 = m1.plusMonths(2), m4 = m1.plusMonths(3);
        LocalDate from = m1.withDayOfMonth(1), to = m4.plusMonths(1);
        UUID ruleId = UUID.fromString(createSchedule(cat, m1, m4, "MONTHLY", "Кружок").get("recurringRuleId").asText());
        List<Map<String, Object>> rows = eventsOfRule(ruleId, from, to);
        String id3 = (String) rows.get(2).get("id");
        // Платёж m2 перенесён на 2-е число m3, платёж m3 — на 2-е число m4 и оплачен частью.
        shift((String) rows.get(1).get("id"), m3.withDayOfMonth(2), cat);
        shift(id3, m4.withDayOfMonth(2), cat);
        mockMvc.perform(post("/api/v1/events/" + id3 + "/facts").header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"date\": \"" + LocalDate.now() + "\", \"factAmount\": 800}"))
                .andExpect(status().isOk());

        // «Этот и дальше» с оплаченной частью строки m3 (стоит уже в m4): перестройка — с m3, по дате правила.
        putSeries(id3, "FOLLOWING", m4.withDayOfMonth(2), 10, cat, 2400, m4);
        List<Map<String, Object>> after = eventsOfRule(ruleId, from, to);
        assertThat(after).extracting(e -> (String) e.get("date")).as("m2 — в m3 на своей дате; в m3 своей строки нет: "
                        + "его платёж оплачен частью в m4; у m4 — своя строка")
                .containsExactly(m1.toString(), m3.withDayOfMonth(2).toString(), m4.withDayOfMonth(2).toString(), m4.toString());
        assertThat(after.get(2)).containsEntry("id", id3).containsEntry("linkedFactsCount", 1);
    }

    @Test
    void indefiniteYearlySeries_skippedLastRow_notBroughtBackByExtension() throws Exception {
        // У ежегодной бессрочной серии в горизонте 36 месяцев три строки; продление идёт при каждом расчёте кармашка.
        LocalDate start = LocalDate.now().plusMonths(1).withDayOfMonth(15);
        UUID ruleId = UUID.fromString(createSchedule(createCategory("Страховка-П4", "EXPENSE"), start, null, "YEARLY",
                "Страховка").get("recurringRuleId").asText());
        LocalDate to = start.plusYears(4);
        List<Map<String, Object>> rows = eventsOfRule(ruleId, start, to);
        String last = (String) rows.getLast().get("date");
        mockMvc.perform(delete("/api/v1/events/" + rows.getLast().get("id")).param("scope", "THIS"))
                .andExpect(status().isNoContent());

        // Вторая такая же серия: последнюю строку сдвинули на 5 дней раньше — продление не ставит вторую в её год.
        String cat2 = createCategory("Взнос-П4", "EXPENSE");
        UUID rule2 = UUID.fromString(createSchedule(cat2, start, null, "YEARLY", "Взнос").get("recurringRuleId").asText());
        List<Map<String, Object>> rows2 = eventsOfRule(rule2, start, to);
        LocalDate last2 = LocalDate.parse((String) rows2.getLast().get("date"));
        shift((String) rows2.getLast().get("id"), last2.minusDays(5), cat2);

        mockMvc.perform(get("/api/v1/pocket")).andExpect(status().isOk());

        assertThat(datesOfRule(ruleId, start, to)).hasSize(rows.size() - 1).doesNotContain(last);
        assertThat(datesOfRule(rule2, start, to)).hasSize(rows2.size()).contains(last2.minusDays(5).toString())
                .doesNotContain(last2.toString());
    }

    @Test
    void endedSeries_extendedAgain_returnsEndedRowsOnRuleDay() throws Exception {
        String cat = createCategory("Связь-П4", "EXPENSE");
        LocalDate m1 = LocalDate.now().plusMonths(1).withDayOfMonth(10);
        LocalDate m2 = m1.plusMonths(1), m3 = m1.plusMonths(2), m4 = m1.plusMonths(3);
        LocalDate from = m1.withDayOfMonth(1), to = m4.plusMonths(1);
        UUID ruleId = UUID.fromString(createSchedule(cat, m1, m4, "MONTHLY", "Связь").get("recurringRuleId").asText());
        List<Map<String, Object>> rows = eventsOfRule(ruleId, from, to);
        shift((String) rows.get(2).get("id"), m3.plusDays(2), cat);
        shift((String) rows.get(3).get("id"), m4.plusDays(2), cat);

        // «Закончить серию» со сдвинутой m3 (конец — её дата, как шлёт endSeriesDto): m4 снята перестройкой.
        putSeries((String) rows.get(2).get("id"), "FOLLOWING", m3.plusDays(2), 10, cat, 2300, m3.plusDays(2));
        assertThat(datesOfRule(ruleId, from, to)).containsExactly(m1.toString(), m2.toString(), m3.plusDays(2).toString());
        // «Удалить этот и дальше» с неё же: снята удалением серии.
        String id3 = (String) eventsOfRule(ruleId, from, to).get(2).get("id");
        mockMvc.perform(delete("/api/v1/events/" + id3).param("scope", "FOLLOWING")).andExpect(status().isNoContent());
        assertThat(datesOfRule(ruleId, from, to)).containsExactly(m1.toString(), m2.toString());

        // Серию продлили снова — снятые с концом серии месяцы не пропуски: строки встают на число правила.
        putSeries((String) eventsOfRule(ruleId, from, to).get(0).get("id"), "ALL", m1, cat, 2300, m4);
        assertThat(datesOfRule(ruleId, from, to))
                .containsExactly(m1.toString(), m2.toString(), m3.toString(), m4.toString());
    }

    /** «Закончить серию» со строки, перенесённой в соседний месяц: конец — как шлёт {@code endSeriesDto} по {@code ruleDate}. */
    @Test
    void endSeries_fromRowShiftedIntoNeighbourMonth_endsOnThatPayment() throws Exception {
        String cat = createCategory("Кружок-П4", "EXPENSE");
        LocalDate m1 = LocalDate.now().plusMonths(1).withDayOfMonth(10);
        LocalDate m2 = m1.plusMonths(1), m3 = m1.plusMonths(2), m4 = m1.plusMonths(3);
        LocalDate from = m1.withDayOfMonth(1), to = m4.plusMonths(1);

        // Платёж m2 перенесён на 2-е число m3: конец — его дата, платёж m3 после «последнего» не встаёт.
        UUID later = UUID.fromString(createSchedule(cat, m1, m4, "MONTHLY", "Кружок").get("recurringRuleId").asText());
        String id2 = (String) eventsOfRule(later, from, to).get(1).get("id");
        LocalDate to2 = m3.withDayOfMonth(2);
        shift(id2, to2, cat);
        putSeries(id2, "FOLLOWING", to2, 10, cat, 2300, to2);
        assertThat(datesOfRule(later, from, to)).containsExactly(m1.toString(), to2.toString());

        // Платёж m3 перенесён на 27-е число m2: конец — число правила m3, сам перенесённый платёж на месте.
        UUID earlier = UUID.fromString(createSchedule(cat, m1, m4, "MONTHLY", "Кружок").get("recurringRuleId").asText());
        String id3 = (String) eventsOfRule(earlier, from, to).get(2).get("id");
        LocalDate to3 = m2.withDayOfMonth(27);
        shift(id3, to3, cat);
        putSeries(id3, "FOLLOWING", to3, 10, cat, 2300, m3);
        assertThat(datesOfRule(earlier, from, to)).containsExactly(m1.toString(), m2.toString(), to3.toString());
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> eventsOfRule(UUID ruleId, LocalDate from, LocalDate to) throws Exception {
        String listJson = mockMvc.perform(get("/api/v1/events")
                        .param("startDate", from.toString())
                        .param("endDate", to.toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<Map<String, Object>> all = objectMapper.readValue(listJson, List.class);
        return all.stream()
                .filter(e -> ruleId.toString().equals(e.get("recurringRuleId")))
                .toList();
    }
}
