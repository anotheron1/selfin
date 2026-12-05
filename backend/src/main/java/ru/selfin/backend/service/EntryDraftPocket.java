
package ru.selfin.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.selfin.backend.dto.pocket.PocketResultDto;
import ru.selfin.backend.dto.pocket.PocketScope;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

import static ru.selfin.backend.service.EntryDraftRows.money;

@Component
@RequiredArgsConstructor
class EntryDraftPocket {
    private final ObjectMapper json;
    private final PocketService pockets;
    private final RecurringRuleService recurring;
    private final EntryDraftSavepoint savepoint;

    record Forecast(PocketResultDto result, Map<UUID, UUID> generated) {
        BigDecimal amount() { return result.pocket(); }
    }

    Forecast at(LocalDate today) {
        // The regular pocket read can commit generated recurring rows in REQUIRES_NEW.
        return savepoint.preview(() -> {
            var generated = recurring.extendForDraft(PocketScope.maxEnd(today)).stream()
                    .collect(Collectors.toMap(e -> e.getId(), e -> UUID.nameUUIDFromBytes(
                            (e.getRecurringRule().getId() + "/" + e.getDate()).getBytes(StandardCharsets.UTF_8))));
            return new Forecast(pockets.fromOccurrences(today), generated);
        });
    }

    ObjectNode effect(LocalDate today, Forecast beforeForecast, Forecast afterForecast, Map<UUID, UUID> stableIds) {
        var before = beforeForecast.result();
        var after = afterForecast.result();
        boolean comparable = Objects.equals(before.horizon(), after.horizon());
        ObjectNode result = json.createObjectNode().put("comparable", comparable)
                .put("delta", comparable ? money(after.pocket().subtract(before.pocket())) : null);
        var remapped = new java.util.HashMap<>(afterForecast.generated());
        remapped.putAll(stableIds);
        result.set("before", view(today, before, beforeForecast.generated()));
        result.set("after", view(today, after, remapped));
        return result;
    }

    private ObjectNode view(LocalDate today, PocketResultDto value, Map<UUID, UUID> stableIds) {
        ObjectNode view = json.createObjectNode().put("date", today.toString()).put("currency", "RUB")
                .put("pocket", money(value.pocket())).put("buffer", money(value.buffer()))
                .put("pocketAfterCreditRestore", money(value.pocketAfterCreditRestore()))
                .put("pocketWithDeposits", money(value.pocketWithDeposits()))
                .put("pocketWithForecast", money(value.pocketWithForecast()))
                .put("checkpointDate", value.checkpointDate() == null ? null : value.checkpointDate().toString())
                .put("planHasExpectations", value.planHasExpectations())
                .put("free_text", freeText(value));
        view.set("horizon", json.createObjectNode().put("type", value.horizon().type().name())
                .put("endDate", value.horizon().endDate().toString()).put("label", value.horizon().label())
                .put("fallback", value.horizon().fallback()));
        view.set("minPoint", minimum(value.minPoint()));
        view.set("minPointWithForecast", minimum(value.minPointWithForecast()));
        var trajectory = view.putArray("trajectory");
        if (!value.trajectory().isEmpty()) {
            // PocketView needs only the first day to label today's minimum.
            trajectory.addObject().put("date", value.trajectory().getFirst().date().toString());
        }
        var breakdown = view.putArray("breakdown");
        value.breakdown().forEach(line -> {
            ObjectNode node = breakdown.addObject().put("type", line.type().name()).put("label", line.label())
                    .put("amount", money(line.amount()));
            node.set("details", json.valueToTree(line.details()));
        });
        var upcoming = view.putArray("upcoming");
        value.upcoming().forEach(line -> upcoming.addObject()
                .put("id", line.id() == null ? null : stableIds.getOrDefault(line.id(), line.id()).toString())
                .put("date", line.date() == null ? null : line.date().toString())
                .put("description", line.description()).put("categoryName", line.categoryName())
                .put("amount", money(line.amount())).put("overdue", line.overdue()));
        return view;
    }

    private JsonNode minimum(PocketResultDto.MinPoint point) {
        return point == null ? json.nullNode() : json.createObjectNode().put("date", point.date().toString())
                .put("balance", money(point.balance())).put("drivenBy", point.drivenBy());
    }

    private static String freeText(PocketResultDto value) {
        BigDecimal minimum = value.minPoint().balance();
        String label = "Свободно";
        BigDecimal amount = value.pocket();
        if (minimum.signum() < 0) {
            label = "Не хватает";
            amount = minimum.negate();
        } else if (minimum.compareTo(value.buffer()) < 0) {
            label = "Придётся взять из НЗ";
            amount = value.buffer().subtract(minimum);
        }
        BigDecimal whole = amount.add(new BigDecimal("0.5")).setScale(0, RoundingMode.FLOOR);
        return label + " " + NumberFormat.getIntegerInstance(Locale.forLanguageTag("ru-RU")).format(whole) + "\u00a0₽";
    }
}
