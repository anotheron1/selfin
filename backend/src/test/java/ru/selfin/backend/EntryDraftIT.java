
package ru.selfin.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.selfin.backend.service.Consent;
import ru.selfin.backend.service.OwnerService;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class EntryDraftIT {
    private static final String API = "/api/v1/entry-drafts";
    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource applicationDataSource;
    @Autowired ObjectMapper json;
    @Autowired OwnerService owners;
    @Autowired Clock clock;

    UUID owner;
    UUID expense;
    UUID income;
    UUID card;
    LocalDate today;

    @BeforeEach
    void seed() {
        today = LocalDate.now(clock);
        owner = OwnerService.SYNTHETIC_OWNER;
        jdbc.update("DELETE FROM mcp_write_usage");
        jdbc.update("DELETE FROM entry_drafts");
        jdbc.update("DELETE FROM fund_transactions");
        jdbc.update("DELETE FROM financial_events");
        jdbc.update("DELETE FROM recurring_rule");
        jdbc.update("DELETE FROM fund_account_links");
        jdbc.update("DELETE FROM target_funds");
        jdbc.update("DELETE FROM balance_checkpoints");
        jdbc.update("DELETE FROM visit_days");
        expense = jdbc.queryForObject("SELECT id FROM categories WHERE user_id = ? AND name = 'Наличные'",
                UUID.class, owner);
        income = jdbc.queryForObject("SELECT id FROM categories WHERE user_id = ? AND type = 'INCOME' ORDER BY id LIMIT 1",
                UUID.class, owner);
        card = jdbc.queryForObject("SELECT id FROM accounts WHERE user_id = ? AND is_default", UUID.class, owner);
    }

    @Test
    void mixedDraftUsesSameForecastRollbackAndCommitAndUndoesInReverseOrder() throws Exception {
        anchor("50000");
        var fund = fund("Trip");
        var plan = booking("1000");
        String request = """
                {"source":"text","rows":[
                    {"kind":"expense","amount":"100.25","name":"Lunch","categoryId":"%1$s"},
                    {"kind":"income","amount":"200","categoryId":"%2$s"},
                    {"kind":"fund","amount":"300","fundId":"%3$s"},
                    {"kind":"expense","amount":"600","categoryId":"%1$s","onCredit":true},
                    {"kind":"plan_expense","amount":"220","categoryId":"%1$s","character":"HIGH","date":"%4$s"},
                    {"kind":"expense","amount":"400","categoryId":"%1$s","planId":"%5$s","planDate":"today"}
                 ],"balances":[{"accountId":"%6$s","amount":"48100"}]}
                """.formatted(expense, income, fund, today.plusDays(4), plan, card);
        jdbc.update("DELETE FROM visit_days");
        JsonNode draft = prepare(request, UUID.randomUUID(), 200);
        String id = draft.path("draftId").asText();
        assertThat(draft.path("status").asText()).isEqualTo("prepared");
        assertThat(draft.path("items").get(5).path("linkBefore").path("recorded").asText()).isEqualTo("0");
        assertThat(draft.path("items").get(5).path("linkAfter").path("remaining").asText()).isEqualTo("600");
        assertThat(draft.path("items").get(6).path("difference").asText()).isEqualTo("-1599.75");
        assertThat(financeCounts()).containsExactly(1L, 0L, 1L);
        assertThat(wrote()).isFalse();

        JsonNode receipt = read(mvc.perform(post(API + "/" + id + "/commit")), 201);
        assertThat(receipt.path("pocket")).isEqualTo(draft.path("pocket"));
        assertThat(receipt.path("savedCount").asInt()).isEqualTo(7);
        assertThat(receipt.path("items").get(0).path("amount").asText()).isEqualTo("100.25");
        assertThat(financeCounts()).containsExactly(7L, 1L, 2L);
        assertThat(wrote()).isTrue();
        assertThat(read(mvc.perform(get("/api/v1/pocket")), 200).path("pocket").decimalValue())
                .isEqualByComparingTo(receipt.path("pocket").at("/after/pocket").asText());
        jdbc.update("DELETE FROM visit_days");
        assertThat(read(mvc.perform(post(API + "/" + id + "/commit")), 200)).isEqualTo(receipt);
        assertThat(wrote()).isFalse();

        String fundRef = receipt.path("items").get(2).path("ref").asText();
        assertThat(read(mvc.perform(get(API + "/by-ref/" + fundRef)), 200)).isEqualTo(receipt);
        JsonNode one = previewUndo(id, fundRef);
        assertThat(financeCounts()).containsExactly(7L, 1L, 2L);
        JsonNode undone = undo(id, fundRef, one, 201);
        assertThat(undo(id, fundRef, one, 200)).isEqualTo(undone);
        assertThat(financeCounts()).containsExactly(6L, 0L, 2L);
        String expenseRef = receipt.path("items").get(0).path("ref").asText();
        undo(id, expenseRef, previewUndo(id, expenseRef), 201);
        JsonNode all = previewUndo(id, null);
        assertThat(undo(id, null, all, 201).path("refs").size()).isEqualTo(5);
        assertThat(financeCounts()).containsExactly(1L, 0L, 1L);
        assertThat(read(mvc.perform(get(API + "/" + id)), 200).path("items").findValues("undone")).hasSize(7);
        assertThat(jdbc.queryForObject("SELECT status FROM financial_events WHERE id = ?", String.class, plan))
                .isEqualTo("PLANNED");
    }

    @Test
    void singleFactKeepsLegacyNameLengthAndUsesTheSameReceiptAndUndo() throws Exception {
        String name = "x".repeat(255);
        String body = expenseRequest("17.01", ",\"name\":\"" + name + "\"");
        UUID key = UUID.randomUUID();
        assertThat(prepare(body, key, 400).path("reason").asText()).isEqualTo("name_too_long");
        JsonNode draft = read(mvc.perform(post(API).param("singleFact", "true")
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body)), 200);
        assertThat(draft.path("status").asText()).isEqualTo("prepared");
        assertThat(financeCounts()).containsExactly(0L, 0L, 0L);
        String id = draft.path("draftId").asText();
        JsonNode saved = read(mvc.perform(post(API + "/" + id + "/commit")), 201);
        assertThat(read(mvc.perform(post(API + "/" + id + "/commit")), 200)).isEqualTo(saved);
        JsonNode row = saved.path("items").get(0);
        assertThat(row.path("name").asText()).isEqualTo(name);
        assertThat(financeCounts()).containsExactly(1L, 0L, 0L);
        String ref = row.path("ref").asText();
        undo(id, ref, previewUndo(id, ref), 201);
        assertThat(financeCounts()).containsExactly(0L, 0L, 0L);
    }

    @Test
    void duplicatesAndConcurrentRetriesUseOneDurableReceipt() throws Exception {
        String body = expenseRequest("17.01", "");
        UUID attempt = UUID.randomUUID();
        JsonNode first = prepare(body, attempt, 200);
        String id = first.path("draftId").asText();
        assertThat(prepare(body, UUID.randomUUID(), 200)).isEqualTo(first);
        assertThat(prepare(body, attempt, 200)).isEqualTo(first);
        assertThat(prepare(expenseRequest("19", ""), attempt, 409).path("reason").asText())
                .isEqualTo("attempt_content_changed");
        String separate = prepare(expenseRequest("17.01", ",\"decision\":\"separate\""), UUID.randomUUID(), 200)
                .path("draftId").asText();

        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { start.await(); return mvc.perform(post(API + "/" + id + "/commit")).andReturn(); });
            var b = pool.submit(() -> { start.await(); return mvc.perform(post(API + "/" + id + "/commit")).andReturn(); });
            start.countDown();
            var firstReply = a.get().getResponse();
            var secondReply = b.get().getResponse();
            assertThat(List.of(firstReply.getStatus(), secondReply.getStatus())).containsExactlyInAnyOrder(200, 201);
            assertThat(json.readTree(firstReply.getContentAsByteArray()))
                    .isEqualTo(json.readTree(secondReply.getContentAsByteArray()));
        }
        assertThat(financeCounts()).containsExactly(1L, 0L, 0L);
        assertThat(read(mvc.perform(post(API + "/" + separate + "/commit")), 409).path("status").asText())
                .isEqualTo("stale");
        JsonNode again = prepare(body.replace("\"text\"", "\"sms\"").replace("\"amount\"", "\"date\":\"today\",\"amount\""),
                UUID.randomUUID(), 200);
        assertThat(again.path("status").asText()).isEqualTo("nothing_to_save");
        assertThat(again.path("items").get(0).path("reason").asText()).isEqualTo("possible_duplicate");
        assertThat(financeCounts()).containsExactly(1L, 0L, 0L);
    }

    @Test
    void contextShowsOnlyCurrentOwnedFundAccountName() throws Exception {
        UUID linked = fund("Repair");
        UUID envelope = fund("Travel");
        var account = read(mvc.perform(post("/api/v1/accounts").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"Private savings account","purpose":"SAVINGS"}
                        """)), 201);
        UUID accountId = UUID.fromString(account.path("id").asText());
        read(mvc.perform(put("/api/v1/funds/" + linked).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"Repair","targetAmount":1000,"priority":1,"accountId":"%s"}
                        """.formatted(accountId))), 200);

        var context = get(API + "/context").param("section", "funds");
        JsonNode items = read(mvc.perform(context), 200).path("funds").path("items");
        assertThat(items.findValues("linkedAccount")).containsExactly(
                json.createObjectNode().put("id", accountId.toString()).put("name", "Private savings account"));
        assertThat(items.findValuesAsText("name")).contains("Repair", "Travel");
        assertThat(items.findValuesAsText("id")).contains(linked.toString(), envelope.toString());
        JsonNode allSections = read(mvc.perform(get(API + "/context")), 200);
        assertThat(allSections.path("funds").path("items")).isEqualTo(items);
        assertThat(allSections.path("cards").path("items").findValuesAsText("id")).contains(accountId.toString());

        owners.resolve("draft-fund-elsewhere", Consent.current(clock));
        JsonNode foreign = read(mvc.perform(get(API + "/context").param("section", "funds")
                .with(jwt().jwt(j -> j.subject("draft-fund-elsewhere")))), 200);
        assertThat(foreign.findValuesAsText("id")).doesNotContain(linked.toString(), accountId.toString());
        assertThat(foreign.findValuesAsText("name")).doesNotContain("Repair", "Private savings account");

        jdbc.update("UPDATE fund_account_links SET linked_from = ? WHERE fund_id = ?", today.plusDays(1), linked);
        assertThat(read(mvc.perform(context), 200).findValues("linkedAccount")).isEmpty();
        jdbc.update("UPDATE fund_account_links SET linked_from = ? WHERE fund_id = ?", today, linked);
        jdbc.update("UPDATE accounts SET is_deleted = TRUE WHERE id = ?", accountId);
        assertThat(read(mvc.perform(context), 200).findValues("linkedAccount")).isEmpty();
    }

    @Test
    void ownerIsolationAndSingleOrWholeUndoConflictsLeaveStateUnchanged() throws Exception {
        anchor("1000");
        JsonNode draft = prepare("""
                {"source":"text","rows":[{"kind":"expense","amount":"20","categoryId":"%s"}],
                "balances":[{"accountId":"%s","amount":"950"}]}
                """.formatted(expense, card), UUID.randomUUID(), 200);
        String id = draft.path("draftId").asText();
        JsonNode receipt = read(mvc.perform(post(API + "/" + id + "/commit")), 201);
        String cardRef = receipt.path("items").get(1).path("ref").asText();
        var other = owners.resolve("draft-other", Consent.current(clock));
        assertThat(other).isNotEqualTo(owner);
        var bearer = jwt().jwt(j -> j.subject("draft-other"));
        read(mvc.perform(get(API + "/" + id).with(bearer)), 404);
        read(mvc.perform(get(API + "/by-ref/" + cardRef).with(bearer)), 404);
        read(mvc.perform(post(API + "/" + id + "/commit").with(bearer)), 404);
        read(mvc.perform(post(API + "/" + id + "/undo-preview").with(bearer)), 404);
        var foreign = read(mvc.perform(post(API).with(bearer).contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", UUID.randomUUID()).content(expenseRequest("20", ""))), 200);
        assertThat(foreign.path("status").asText()).isEqualTo("clarify");
        assertThat(foreign.path("items").get(0).has("categoryName")).isFalse();

        JsonNode undoPreview = previewUndo(id, null);
        read(mvc.perform(post("/api/v1/events/facts").contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", UUID.randomUUID()).content("""
                        {"date":"%s","type":"EXPENSE","categoryId":"%s","factAmount":7}
                        """.formatted(today, expense))), 201);
        assertThat(undo(id, null, undoPreview, 409).path("reason").asText()).isEqualTo("card_has_later_activity");
        assertThat(financeCounts()).containsExactly(2L, 0L, 2L);
        String rowRef = receipt.path("items").get(0).path("ref").asText();
        undo(id, rowRef, previewUndo(id, rowRef), 201);
        assertThat(financeCounts()).containsExactly(1L, 0L, 2L);
    }

    @Test
    void aLateDomainFailureRollsBackTheFirstRowAndTheDraft() throws Exception {
        var fund = fund("Reserve");
        jdbc.update("UPDATE target_funds SET is_reserve = true WHERE id = ?", fund);
        jdbc.update("DELETE FROM visit_days");
        JsonNode failed = prepare("""
                {"source":"text","rows":[{"kind":"expense","amount":"20","categoryId":"%s"},
                    {"kind":"fund","amount":"25","fundId":"%s"}]}
                """.formatted(expense, fund), UUID.randomUUID(), 409);
        assertThat(failed.path("status").asText()).isEqualTo("rejected");
        assertThat(financeCounts()).containsExactly(0L, 0L, 0L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM entry_drafts", Long.class)).isZero();
        assertThat(wrote()).isFalse();
    }

    @Test
    void replacedAndExpiredAttemptsCannotBeSavedOrRecreated() throws Exception {
        UUID key = UUID.randomUUID();
        String request = expenseRequest("6", "");
        String id = prepare(request, key, 200).path("draftId").asText();
        String corrected = expenseRequest("8", "").replace("\"source\"", "\"replacesDraftId\":\"" + id + "\",\"source\"");
        String replacement = prepare(corrected, UUID.randomUUID(), 200).path("draftId").asText();
        assertThat(read(mvc.perform(post(API + "/" + id + "/commit")), 409).path("status").asText())
                .isEqualTo("replaced");
        jdbc.update("UPDATE entry_drafts SET expires_at = now() - interval '1 second' WHERE id = ?::uuid", replacement);
        read(mvc.perform(post(API + "/" + replacement + "/commit")), 410);
        new JdbcTemplate(applicationDataSource).execute("SELECT expire_entry_drafts()");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM entry_drafts WHERE status = 'expired' AND snapshot IS NULL",
                Long.class)).isEqualTo(1);
        assertThat(financeCounts()).containsExactly(0L, 0L, 0L);
        assertThat(prepare(request, key, 200).path("draftId").asText()).isEqualTo(id);
    }

    @Test
    void forwardIncomeChangesHorizonAndMoneyStaysExact() throws Exception {
        anchor("50000");
        JsonNode draft = prepare("""
                {"source":"text","rows":[{"kind":"income","categoryId":"%s","date":"%s","amount":"100.01"}],
                "balances":[{"accountId":"%s","amount":"0"}]}
                """.formatted(income, today.plusDays(1), card), UUID.randomUUID(), 200);
        assertThat(draft.path("items").get(0).path("kind").asText()).isEqualTo("plan_income");
        assertThat(draft.path("items").get(1).path("amount").asText()).isEqualTo("0");
        assertThat(draft.path("pocket").path("comparable").asBoolean()).isFalse();
        assertThat(draft.path("pocket").path("delta").isNull()).isTrue();
        assertThat(draft.path("pocket").at("/after/horizon/endDate").asText()).isEqualTo(today.plusDays(1).toString());
        assertThat(financeCounts()).containsExactly(0L, 0L, 1L);
    }

    @Test
    void missingRecurringOccurrencesAffectForecastWithoutBeingCommittedByDraftRoutes() throws Exception {
        LocalDate firstIncome = today.plusDays(2);
        var rule = read(mvc.perform(post("/api/v1/events").header("Idempotency-Key", UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"date":"%1$s","type":"INCOME","categoryId":"%2$s","plannedAmount":3000,
                         "recurring":{"frequency":"MONTHLY","dayOfMonth":%3$d,"startDate":"%1$s"}}
                        """.formatted(firstIncome, income, firstIncome.getDayOfMonth()))), 200);
        assertThat(rule.path("recurringRuleId").asText()).isNotEmpty();
        jdbc.update("DELETE FROM financial_events WHERE recurring_rule_id = ?::uuid",
                rule.path("recurringRuleId").asText());

        JsonNode draft = prepare(expenseRequest("32.01", ""), UUID.randomUUID(), 200);
        assertThat(draft.path("pocket").at("/before/horizon/endDate").asText()).isEqualTo(firstIncome.toString());
        assertThat(financeCounts()).containsExactly(0L, 0L, 0L);
        String id = draft.path("draftId").asText();
        read(mvc.perform(post(API + "/" + id + "/commit")), 201);
        assertThat(financeCounts()).containsExactly(1L, 0L, 0L);
        previewUndo(id, null);
        assertThat(financeCounts()).containsExactly(1L, 0L, 0L);
    }

    @Test
    void receiptFailureRollsBackEventsAndCheckpointsInTheSameTransaction() throws Exception {
        JsonNode draft = prepare("""
                {"source":"text","rows":[{"kind":"expense","amount":"20","categoryId":"%s"}],
                "balances":[{"accountId":"%s","amount":"950"}]}
                """.formatted(expense, card), UUID.randomUUID(), 200);
        String id = draft.path("draftId").asText();
        jdbc.execute("ALTER TABLE entry_drafts ADD CONSTRAINT test_block_saved CHECK (status <> 'saved')");
        try {
            read(mvc.perform(post(API + "/" + id + "/commit")), 409);
            assertThat(financeCounts()).containsExactly(0L, 0L, 0L);
            assertThat(read(mvc.perform(get(API + "/" + id)), 200).path("status").asText()).isEqualTo("prepared");
            assertThat(wrote()).isFalse();
        } finally {
            jdbc.execute("ALTER TABLE entry_drafts DROP CONSTRAINT test_block_saved");
        }
        read(mvc.perform(post(API + "/" + id + "/commit")), 201);
        assertThat(financeCounts()).containsExactly(1L, 0L, 1L);
    }

    @Test
    void laterWithdrawalStillDependsOnTransferAfterFundIsReplenished() throws Exception {
        UUID fund = fund("Trip");
        String id = prepare("""
                {"source":"text","rows":[{"kind":"fund","amount":"100","fundId":"%s"}]}
                """.formatted(fund), UUID.randomUUID(), 200).path("draftId").asText();
        read(mvc.perform(post(API + "/" + id + "/commit")), 201);
        for (int amount : List.of(-100, 100)) {
            read(mvc.perform(post("/api/v1/funds/" + fund + "/transfer")
                    .header("Idempotency-Key", UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"amount\":" + amount + ",\"confirm\":true}")), 200);
        }
        assertThat(read(mvc.perform(post(API + "/" + id + "/undo-preview")), 409).path("reason").asText())
                .isEqualTo("fund_withdrawal_depends_on_transfer");
        assertThat(financeCounts()).containsExactly(3L, 3L, 0L);
    }

    @Test
    void conflictOnEarlierRowRollsBackOtherUndoDeletions() throws Exception {
        JsonNode draft = prepare("""
                {"source":"text","rows":[{"kind":"expense","amount":"20","categoryId":"%1$s","onCredit":true},
                {"kind":"expense","amount":"10","categoryId":"%1$s"}],
                "balances":[{"accountId":"%2$s","amount":"950"}]}
                """.formatted(expense, card), UUID.randomUUID(), 200);
        String id = draft.path("draftId").asText();
        JsonNode saved = read(mvc.perform(post(API + "/" + id + "/commit")), 201);
        JsonNode preview = previewUndo(id, null);
        String eventId = saved.path("items").get(0).path("eventId").asText();
        read(mvc.perform(patch("/api/v1/events/" + eventId + "/fact").contentType(MediaType.APPLICATION_JSON)
                .content("{\"factAmount\":30}")), 200);
        var conflict = undo(id, null, preview, 409);
        assertThat(conflict.path("reason").asText()).isEqualTo("entry_changed");
        assertThat(conflict.path("number").asInt()).isEqualTo(1);
        assertThat(financeCounts()).containsExactly(2L, 0L, 1L);
        assertThat(read(mvc.perform(get(API + "/" + id)), 200)).isEqualTo(saved);
    }

    @Test
    void overlappingDraftsCannotBothCommitConcurrently() throws Exception {
        String first = prepare(expenseRequest("10.01", ""), UUID.randomUUID(), 200).path("draftId").asText();
        String second = prepare(expenseRequest("10.01", ",\"decision\":\"separate\""),
                UUID.randomUUID(), 200).path("draftId").asText();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { start.await(); return mvc.perform(post(API + "/" + first + "/commit")).andReturn(); });
            var b = pool.submit(() -> { start.await(); return mvc.perform(post(API + "/" + second + "/commit")).andReturn(); });
            start.countDown();
            assertThat(List.of(a.get().getResponse().getStatus(), b.get().getResponse().getStatus()))
                    .containsExactlyInAnyOrder(201, 409);
        }
        assertThat(financeCounts()).containsExactly(1L, 0L, 0L);
    }

    @Test
    void remoteQuotaCountsCommittedRowsOnceAndUndoDoesNotRefund() throws Exception {
        usedAt(owner, 300, today.minusDays(1).atStartOfDay(clock.getZone()).toInstant());
        String id = prepare(expenseRequest("17.01", ""), UUID.randomUUID(), 200)
                .path("draftId").asText();
        JsonNode receipt = read(mvc.perform(post(API + "/" + id + "/commit").with(remoteMcp())), 201);
        assertThat(usage(owner)).isEqualTo(1);

        assertThat(read(mvc.perform(post(API + "/" + id + "/commit").with(remoteMcp())), 200))
                .isEqualTo(receipt);
        assertThat(usage(owner)).isEqualTo(1);

        JsonNode preview = previewUndo(id, null);
        var body = json.createObjectNode().putNull("ref")
                .put("previewToken", preview.path("previewToken").asText());
        read(mvc.perform(post(API + "/" + id + "/undo").with(remoteMcp())
                .contentType(MediaType.APPLICATION_JSON).content(body.toString())), 201);
        assertThat(usage(owner)).isEqualTo(1);

        String declined = prepare(expenseRequest("19.01", ""), UUID.randomUUID(), 200)
                .path("draftId").asText();
        read(mvc.perform(post(API + "/" + declined + "/decline").with(remoteMcp())), 200);
        assertThat(usage(owner)).isEqualTo(1);
    }

    @Test
    void remoteDraftOverRemainingQuotaRollsBackAsOneBatch() throws Exception {
        used(owner, 299);
        String id = prepare("""
                {"source":"text","rows":[
                    {"kind":"expense","amount":"20","name":"one","categoryId":"%1$s"},
                    {"kind":"expense","amount":"21","name":"two","categoryId":"%1$s"}]}
                """.formatted(expense), UUID.randomUUID(), 200).path("draftId").asText();

        JsonNode rejected = read(mvc.perform(post(API + "/" + id + "/commit").with(remoteMcp())), 429);
        assertThat(rejected.path("status").asText()).isEqualTo("rejected");
        assertThat(rejected.path("reason").asText()).isEqualTo("daily_write_quota");
        assertThat(usage(owner)).isEqualTo(299);
        assertThat(financeCounts()).containsExactly(0L, 0L, 0L);
        assertThat(read(mvc.perform(get(API + "/" + id)), 200).path("status").asText())
                .isEqualTo("prepared");
    }

    @Test
    void siteAndNonMcpBearerWritesDoNotUseRemoteQuota() throws Exception {
        used(owner, 300);
        String site = prepare(expenseRequest("20", ""), UUID.randomUUID(), 200).path("draftId").asText();
        read(mvc.perform(post(API + "/" + site + "/commit")), 201);

        String stdio = prepare(expenseRequest("21", ",\"decision\":\"separate\""), UUID.randomUUID(), 200)
                .path("draftId").asText();
        read(mvc.perform(post(API + "/" + stdio + "/commit")
                .with(jwt().jwt(j -> j.subject("user").claim("azp", "selfin-scripts")))), 201);

        String remote = prepare(expenseRequest("22", ",\"decision\":\"separate\""), UUID.randomUUID(), 200)
                .path("draftId").asText();
        read(mvc.perform(post(API + "/" + remote + "/commit").with(remoteMcp())), 429);
        assertThat(usage(owner)).isEqualTo(300);
        assertThat(financeCounts()).containsExactly(2L, 0L, 0L);
    }

    @Test
    void legacyPlanCountsGeneratedRowsAndReplayDoesNotChargeAgain() throws Exception {
        UUID other = owners.resolve("quota-other-" + UUID.randomUUID(), Consent.current(clock));
        used(other, 300);
        UUID key = UUID.randomUUID();
        LocalDate start = today.plusMonths(1).withDayOfMonth(1);
        LocalDate end = start.plusMonths(2);
        String request = """
                {"date":"%1$s","type":"EXPENSE","categoryId":"%2$s","plannedAmount":100,
                 "recurring":{"frequency":"MONTHLY","dayOfMonth":1,"startDate":"%1$s","endDate":"%3$s"}}
                """.formatted(start, expense, end);

        JsonNode created = read(mvc.perform(post("/api/v1/events").with(remoteMcp())
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(request)), 200);
        String rule = created.path("recurringRuleId").asText();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM financial_events WHERE recurring_rule_id = ?::uuid",
                Long.class, rule)).isEqualTo(3);
        assertThat(usage(owner)).isEqualTo(3);

        read(mvc.perform(post("/api/v1/events").with(remoteMcp())
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(request)), 200);
        assertThat(usage(owner)).isEqualTo(3);
        assertThat(usage(other)).isEqualTo(300);

        jdbc.update("DELETE FROM mcp_write_usage WHERE user_id = ?", owner);
        used(owner, 299);
        long events = jdbc.queryForObject("SELECT count(*) FROM financial_events", Long.class);
        long rules = jdbc.queryForObject("SELECT count(*) FROM recurring_rule", Long.class);
        read(mvc.perform(post("/api/v1/events").with(remoteMcp())
                .header("Idempotency-Key", UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
                .content(request)), 429);
        assertThat(usage(owner)).isEqualTo(299);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM financial_events", Long.class)).isEqualTo(events);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM recurring_rule", Long.class)).isEqualTo(rules);
    }

    @Test
    void ambiguousAmountsAndDatesCannotBeSavedAndPagingIncludesEveryRow() throws Exception {
        for (String invalid : List.of("0", "100.001", "100000000000000000", "-1", "1 000", "1e2")) {
            assertThat(prepare(expenseRequest(invalid, ""), UUID.randomUUID(), 200).path("status").asText())
                    .isEqualTo("clarify");
        }
        assertThat(prepare(expenseRequest("100", "").replace("\"100\"", "100"),
                UUID.randomUUID(), 200).path("status").asText()).isEqualTo("clarify");
        assertThat(prepare(expenseRequest("100", "").replace("\"text\"", "\"statement\""),
                UUID.randomUUID(), 200).path("status").asText()).isEqualTo("clarify");
        prepare("{\"source\":\"text\"}", UUID.randomUUID(), 400);
        var request = json.createObjectNode().put("source", "text");
        var rows = request.putArray("rows");
        for (int i = 0; i < 200; i++) rows.addObject().put("decision", "skip");
        JsonNode draft = prepare(request.toString(), UUID.randomUUID(), 200);
        assertThat(draft.path("total").asInt()).isEqualTo(200);
        assertThat(draft.path("nextOffset").asInt()).isEqualTo(20);
        assertThat(draft.path("status").asText()).isEqualTo("nothing_to_save");
        JsonNode last = read(mvc.perform(get(API + "/" + draft.path("draftId").asText())
                .param("offset", "199").param("limit", "100")), 200);
        assertThat(last.path("items").get(0).path("number").asInt()).isEqualTo(200);
        assertThat(last.path("truncated").asBoolean()).isFalse();
        rows.addObject().put("decision", "skip");
        prepare(request.toString(), UUID.randomUUID(), 400);
        assertThat(financeCounts()).containsExactly(0L, 0L, 0L);
    }

    private String expenseRequest(String amount, String extra) {
        return """
                {"source":"text","rows":[{"kind":"expense","amount":"%s","categoryId":"%s"%s}]}
                """.formatted(amount, expense, extra);
    }

    private JsonNode prepare(String request, UUID attempt, int code) throws Exception {
        return read(mvc.perform(post(API).contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", attempt).content(request)), code);
    }

    private JsonNode read(ResultActions action, int code) throws Exception {
        return json.readTree(action.andExpect(status().is(code)).andReturn().getResponse().getContentAsByteArray());
    }

    private JsonNode previewUndo(String id, String ref) throws Exception {
        var request = post(API + "/" + id + "/undo-preview");
        if (ref != null) request.param("ref", ref);
        return read(mvc.perform(request), 200);
    }

    private JsonNode undo(String id, String ref, JsonNode preview, int code) throws Exception {
        var body = json.createObjectNode().put("ref", ref).put("previewToken", preview.path("previewToken").asText());
        return read(mvc.perform(post(API + "/" + id + "/undo")
                .contentType(MediaType.APPLICATION_JSON).content(body.toString())), code);
    }

    private void anchor(String amount) {
        jdbc.update("INSERT INTO balance_checkpoints (id, user_id, account_id, date, amount) VALUES (?, ?, ?, ?, ?::numeric)",
                UUID.randomUUID(), owner, card, today.minusDays(1), amount);
    }

    private UUID fund(String name) throws Exception {
        var saved = read(mvc.perform(post("/api/v1/funds").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + name + "\"}")), 200);
        return UUID.fromString(saved.path("id").asText());
    }

    private UUID booking(String amount) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO financial_events (id, user_id, category_id, date, type, priority, planned_amount, event_kind)
                VALUES (?, ?, ?, ?, 'EXPENSE', 'HIGH', ?::numeric, 'PLAN')
                """, id, owner, expense, today, amount);
        return id;
    }

    private List<Long> financeCounts() {
        return List.of(jdbc.queryForObject("SELECT count(*) FROM financial_events WHERE NOT is_deleted", Long.class),
                jdbc.queryForObject("SELECT count(*) FROM fund_transactions WHERE NOT is_deleted", Long.class),
                jdbc.queryForObject("SELECT count(*) FROM balance_checkpoints", Long.class));
    }

    private boolean wrote() {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT bool_or(wrote) FROM visit_days WHERE user_id = ?",
                Boolean.class, owner));
    }

    private RequestPostProcessor remoteMcp() {
        return jwt().jwt(j -> j.subject("user").claim("azp", "selfin-mcp"));
    }

    private void used(UUID user, int rows) {
        usedAt(user, rows, clock.instant());
    }

    private void usedAt(UUID user, int rows, java.time.Instant at) {
        jdbc.update("""
                INSERT INTO mcp_write_usage (user_id, usage_day, row_count, updated_at)
                VALUES (?, ?, ?, ?)
                """, user, at.atZone(clock.getZone()).toLocalDate(), rows, Timestamp.from(at));
    }

    private long usage(UUID user) {
        return jdbc.queryForObject("""
                SELECT COALESCE(sum(row_count), 0) FROM mcp_write_usage
                WHERE user_id = ? AND usage_day = ?
                """, Long.class, user, today);
    }
}
