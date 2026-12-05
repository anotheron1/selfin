
package ru.selfin.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import ru.selfin.backend.exception.FundMovementRefusedException;
import ru.selfin.backend.exception.ResourceNotFoundException;
import ru.selfin.backend.model.BalanceCheckpoint;
import ru.selfin.backend.model.FinancialEvent;
import ru.selfin.backend.model.FundTransaction;
import ru.selfin.backend.model.enums.AccountKind;
import ru.selfin.backend.model.enums.EventType;
import ru.selfin.backend.model.enums.ScopeEnum;
import ru.selfin.backend.repository.BalanceCheckpointRepository;
import ru.selfin.backend.repository.FinancialEventRepository;
import ru.selfin.backend.repository.FundTransactionRepository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.Set;
import java.util.UUID;

@Component
@RequiredArgsConstructor
class EntryDraftUndo {
    private final ObjectMapper json;
    private final EntryDraftStore store;
    private final EntryDraftRows rows;
    private final FinancialEventRepository events;
    private final BalanceCheckpointRepository checkpoints;
    private final FundTransactionRepository movements;
    private final FinancialEventService eventService;
    private final BalanceCheckpointService balanceService;
    private final AccountBalanceService accounts;

    ObjectNode tracked(UUID id, UUID ref, boolean balance, int number) {
        ObjectNode item = json.createObjectNode().put("id", id.toString()).put("ref", ref.toString())
                .put("number", number).put("balance", balance);
        item.put("fingerprint", fingerprint(id, balance));
        if (balance) {
            var cp = checkpoints.findById(id).orElseThrow();
            item.put("account", rows.fingerprint("accounts", cp.getAccount().getId()));
            item.put("links", rows.linksForCard(cp.getAccount().getId()));
        } else {
            var event = events.findById(id).orElseThrow();
            if (event.getParentEventId() != null) {
                item.put("parent", planFingerprint(event.getParentEventId()));
            }
            if (event.getType() == EventType.FUND_TRANSFER) {
                var movement = movements.findByIdempotencyKey(event.getIdempotencyKey()).orElseThrow();
                item.put("movement", rows.fingerprint("fund_transactions", movement.getId()))
                        .put("links", rows.linksForFund(event.getTargetFundId()));
            }
        }
        return item;
    }

    void remove(JsonNode item, LocalDate today, Set<UUID> removedEvents) {
        UUID id = UUID.fromString(item.path("id").asText());
        boolean balance = item.path("balance").asBoolean();
        try {
            require(fingerprint(id, balance), item.path("fingerprint"), item, "entry_changed");
            if (balance) {
                var cp = checkpoints.findById(id).orElseThrow();
                var account = cp.getAccount();
                require(rows.fingerprint("accounts", account.getId()), item.path("account"), item, "card_changed");
                require(rows.linksForCard(account.getId()), item.path("links"), item, "card_links_changed");
                UUID latest = store.jdbc().queryForObject("""
                        SELECT id FROM balance_checkpoints WHERE user_id = ? AND account_id = ?
                        ORDER BY date DESC, created_at DESC, id DESC LIMIT 1
                        """, UUID.class, OwnerContext.get(), account.getId());
                if (!id.equals(latest) || hasLaterMovement(cp, today, removedEvents)) {
                    throw conflict(item, "card_has_later_activity");
                }
                balanceService.delete(id);
                checkpoints.flush();
            } else {
                var event = events.findById(id).orElseThrow();
                if (event.getParentEventId() != null) {
                    require(planFingerprint(event.getParentEventId()), item.path("parent"), item, "booking_changed");
                }
                if (event.getType() == EventType.FUND_TRANSFER) {
                    require(rows.linksForFund(event.getTargetFundId()), item.path("links"), item, "fund_links_changed");
                    var movement = movements.findByIdempotencyKey(event.getIdempotencyKey()).orElse(null);
                    require(movement == null ? null : rows.fingerprint("fund_transactions", movement.getId()),
                            item.path("movement"), item, "fund_movement_changed");
                    var links = accounts.fundLinks();
                    UUID linked = links.accountOn(event.getTargetFundId(), event.getDate());
                    if (linked == null && !envelopeKeepsMoney(movement, links)) {
                        throw conflict(item, "fund_withdrawal_depends_on_transfer");
                    }
                    if (linked != null && !linked.equals(links.defaultAccountId()) && accounts.active().stream()
                            .filter(a -> a.getId().equals(linked))
                            .flatMap(a -> accounts.anchorAt(a, today).stream())
                            .anyMatch(anchor -> anchor.getCreatedAt().isAfter(event.getCreatedAt())
                                    && !anchor.getDate().isBefore(event.getDate()))) {
                        throw conflict(item, "fund_card_checked_since_transfer");
                    }
                }
                eventService.delete(id, ScopeEnum.THIS);
            }
        } catch (FundMovementRefusedException e) {
            throw conflict(item, e.code());
        } catch (ResourceNotFoundException | ResponseStatusException e) {
            throw conflict(item, "cannot_remove_entry");
        }
    }

    private boolean envelopeKeepsMoney(FundTransaction removed, FundLinks links) {
        UUID fund = removed.getFund().getId();
        var history = movements.findByFundIdAndDeletedFalse(fund).stream()
                .filter(tx -> links.accountOn(fund, tx.getTransactionDate()) == null)
                .sorted(Comparator.comparing(FundTransaction::getTransactionDate)
                        .thenComparing(FundTransaction::getCreatedAt).thenComparing(FundTransaction::getId)).toList();
        BigDecimal balance = BigDecimal.ZERO;
        boolean removedPassed = false;
        for (var tx : history) {
            if (tx.getId().equals(removed.getId())) {
                removedPassed = true;
            } else {
                balance = balance.add(tx.getAmount());
                if (removedPassed && balance.signum() < 0) return false;
            }
        }
        return true;
    }

    private boolean hasLaterMovement(BalanceCheckpoint cp, LocalDate today, Set<UUID> removedEvents) {
        var account = cp.getAccount();
        var links = accounts.fundLinks();
        // Backdated additions/edits can also change what the previous anchor would count.
        var changed = store.jdbc().queryForList("""
                SELECT id FROM financial_events WHERE user_id = ? AND fact_amount IS NOT NULL
                  AND (created_at >= ? OR updated_at >= ?)
                """, UUID.class, OwnerContext.get(), cp.getCreatedAt(), cp.getCreatedAt());
        var relevant = changed.stream().filter(id -> !removedEvents.contains(id)).toList();
        return events.findAllById(relevant).stream().anyMatch(event -> affectsCard(event, account.getId(),
                account.isDefaultAccount(), account.getKind(), links, today));
    }

    private static boolean affectsCard(FinancialEvent event, UUID accountId, boolean isDefault,
                                       AccountKind kind, FundLinks links, LocalDate today) {
        if (event.getDate() == null || event.getWishlistStatus() != null || event.getDate().isAfter(today)) return false;
        if (kind == AccountKind.CREDIT) return event.isOnCredit();
        if (event.getType() == EventType.FUND_TRANSFER) {
            return isDefault ? links.leavesCard(event) :
                    accountId.equals(links.accountOn(event.getTargetFundId(), event.getDate()));
        }
        return isDefault && !event.isOnCredit();
    }

    private String fingerprint(UUID id, boolean balance) {
        if (balance) return rows.fingerprint("balance_checkpoints", id);
        return eventFingerprint(id, false);
    }

    private String planFingerprint(UUID id) { return eventFingerprint(id, true); }

    private String eventFingerprint(UUID id, boolean plan) {
        // Partial undo can resettle an untouched plan, changing its derived status and updated_at.
        String expression = plan ? "to_jsonb(e) - 'status' - 'updated_at'" :
                "CASE WHEN event_kind = 'PLAN' THEN to_jsonb(e) - 'status' - 'updated_at' ELSE to_jsonb(e) END";
        return store.jdbc().query("SELECT md5((" + expression + ")::text) FROM financial_events e"
                        + " WHERE user_id = ? AND id = ? AND status <> 'CANCELLED' AND NOT is_deleted",
                (rs, n) -> rs.getString(1), OwnerContext.get(), id).stream().findFirst().orElse(null);
    }

    private static void require(String actual, JsonNode expected, JsonNode item, String reason) {
        if (actual == null || !actual.equals(expected.asText())) throw conflict(item, reason);
    }

    private static EntryDraftService.Outcome conflict(JsonNode item, String reason) {
        return new EntryDraftService.Outcome(409, "conflict", reason, item.path("number").asInt(),
                item.path("balance").asBoolean() ? "balance" : "row");
    }
}
