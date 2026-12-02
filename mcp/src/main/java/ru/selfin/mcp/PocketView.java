package ru.selfin.mcp;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static ru.selfin.mcp.McpText.*;
import static ru.selfin.mcp.SelfinClient.Pocket;
import static ru.selfin.mcp.SelfinClient.Upcoming;

/** Presentation of GET /pocket, in step with breakdownRows.ts and gapMode.ts. */
final class PocketView {
    private PocketView() {}

    static Map<String, Object> of(Pocket p) {
        var minimum = p.minPoint();
        boolean gap = minimum.balance().signum() < 0;
        boolean hasBuffer = p.buffer().signum() > 0;
        boolean useBuffer = !gap && hasBuffer;
        boolean today = !p.trajectory().isEmpty() && minimum.date().equals(p.trajectory().getFirst().date());
        String day = dayMonth(minimum.date());
        String when = today ? TODAY_WORD : day;
        var checkpoint = p.checkpointDate();

        List<Row> calc = new ArrayList<>();
        List<Row> caveats = new ArrayList<>();
        boolean afterResult = false;
        for (var line : p.breakdown()) {
            var amount = line.amount();
            switch (line.type()) {
                case "STARTING_BALANCE" -> calc.add(row("item", BALANCE, amount, false, checkpoint == null
                        ? WITHOUT_CHECKPOINT : RECONCILED_BALANCE.formatted(dayMonth(checkpoint))));
                case "ENVELOPE_FUNDS" -> calc.add(row("item", ENVELOPES, amount, true, ENVELOPE_NOTE));
                case "OVERDUE_RESERVE" -> {
                    var overdue = p.upcoming().stream().filter(Upcoming::overdue).toList();
                    String names = namesOf(overdue);
                    String note = PAYMENTS_WITHOUT_RECORD.formatted(payments(overdue.size()));
                    calc.add(row("item", OVERDUE, amount, true, noteWithNames(note, names)));
                }
                case "PLANNED_EXPENSES" -> {
                    var upcoming = p.upcoming().stream()
                            .filter(u -> !u.overdue() && u.id() != null && u.date() != null
                                    && !u.date().isAfter(minimum.date()))
                            .toList();
                    calc.add(row("item", today ? EXPENSES_TODAY : EXPENSES_UNTIL.formatted(day), amount, true,
                            noteWithNames(AS_PLANNED, namesOf(upcoming))));
                }
                case "SAVINGS_CONTRIBUTIONS" -> {
                    String names = listNames(nonBlankNames(line.details()));
                    calc.add(row("item", CONTRIB, amount, true, names.isEmpty() ? null : names));
                }
                case "PLANNED_INCOME" -> calc.add(row("item", INCOME_UNTIL.formatted(day), amount, true, AS_PLANNED));
                case "TRAJECTORY_MIN" -> {
                    if (useBuffer) {
                        calc.add(row("subtotal", LOWEST_BALANCE.formatted(when), amount, false,
                                LOWEST_BALANCE_NOTE.formatted(when)));
                    }
                }
                case "BUFFER" -> {
                    if (useBuffer) {
                        calc.add(row("item", BUFFER, amount, true, KEEP_BUFFER));
                    } else if (gap) {
                        caveats.add(row("caveat", BUFFER, amount, false, GAP_WITH_BUFFER.formatted(rubles(p.pocket().negate()))));
                    }
                }
                case "POCKET" -> afterResult = true;
                case "UNPLANNED_FORECAST" -> {
                    var forecastMin = p.minPointWithForecast();
                    String note = forecastMin == null || forecastMin.date() == null
                            ? USUALLY_SPENT : USUALLY_SPENT_UNTIL.formatted(dayMonth(forecastMin.date()));
                    caveats.add(row("caveat", WITH_USUAL_SPENDING, amount, false,
                            noteWithNames(note, listNames(nonBlankNames(line.details())))));
                }
                case "OVERDUE_RELEASED" -> {
                    var named = nonBlankNames(line.details());
                    String note = releasedNote(checkpoint, named, line.details().size());
                    String label = checkpoint == null ? RELEASED : RELEASED_SINCE.formatted(shortDay(checkpoint));
                    caveats.add(row("caveat", label, amount, false, note));
                }
                case "CREDIT_RESTORE" -> caveats.add(row("caveat", REPAY_CREDIT, amount, false, REPAY_CREDIT_NOTE));
                case "WISHLIST_INFO" -> caveats.add(row("caveat", WISHLIST, amount, false, WISHLIST_NOTE));
                default -> {
                    // Keep unfamiliar amounts visible without showing internal type names or labels.
                    if (afterResult) {
                        caveats.add(row("caveat", OTHER_ROW, amount, false, null));
                    } else {
                        calc.add(row("item", OTHER_ROW, amount, true, null));
                    }
                }
            }
        }

        if (p.pocketWithDeposits() != null) {
            caveats.add(row("caveat", WITH_DEPOSITS, p.pocketWithDeposits(), false, WITH_DEPOSITS_NOTE));
        }
        String note = useBuffer ? null : LOWEST_BALANCE_RESULT.formatted(today ? TODAY_DATE.formatted(day) : day);

        Map<String, Object> summary = new LinkedHashMap<>();
        addResult(summary, p.pocket(), p.buffer(), minimum.balance(), note);
        summary.put("currency", "RUB");
        summary.put("horizon", Map.of(
                "endDate", p.horizon().endDate().toString(),
                "label", p.horizon().label(),
                "fallback", p.horizon().fallback()));
        if (checkpoint != null) {
            summary.put("checkpointDate", checkpoint.toString());
        }
        summary.put("planHasExpectations", p.planHasExpectations());
        if (!p.planHasExpectations() && p.pocketWithForecast() == null) {
            summary.put("noExpectationsNote", NO_EXPECTATIONS);
        }
        summary.put("breakdown", calc);
        summary.put("caveats", caveats);
        return summary;
    }

    // Same state and amount as pocketResult in gapMode.ts. A cash shortage takes precedence over НЗ.
    static void addResult(Map<String, Object> summary, BigDecimal pocket, BigDecimal buffer, BigDecimal minimum,
                          String note) {
        Row result;
        if (minimum.signum() < 0) {
            result = row("result", SHORTFALL, minimum.negate(), false, note);
        } else if (minimum.compareTo(buffer) < 0) {
            result = row("result", FROM_BUFFER, buffer.subtract(minimum), false, note);
        } else {
            result = row("result", FREE_MONEY, pocket, false, note);
        }
        summary.put("result", result);
        summary.put("free_text", result.label() + " " + result.displayAmount());
    }

    private static String namesOf(List<Upcoming> items) {
        return listNames(items.stream()
                .map(u -> {
                    String name = displayName(u.description());
                    return name == null ? displayName(u.categoryName()) : name;
                })
                .filter(Objects::nonNull).toList());
    }

    private static List<String> nonBlankNames(List<String> names) {
        return names.stream().map(McpText::displayName).filter(Objects::nonNull).toList();
    }

    private static Row row(String kind, String label, BigDecimal amount, boolean signed, String note) {
        String sign = signed && amount.signum() > 0 ? "+" : "";
        return new Row(kind, label, amount.toPlainString(), sign + rubles(amount), note);
    }

    record Row(String kind, String label, String amount, String displayAmount, String note) {}
}
