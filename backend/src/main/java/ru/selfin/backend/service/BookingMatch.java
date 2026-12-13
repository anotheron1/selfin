package ru.selfin.backend.service;

import ru.selfin.backend.model.EventKind;
import ru.selfin.backend.model.FinancialEvent;
import ru.selfin.backend.model.enums.EventStatus;
import ru.selfin.backend.model.enums.EventType;
import ru.selfin.backend.model.enums.Priority;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * На какую бронь похожа запись (П3 спринта 9, решение 83, ANO-267). Единственное место правила: им пользуются подсказка
 * формы «+» и карточка записи. Само ничего не привязывает — решает человек (решение 52).
 *
 * <ul>
 *   <li>кандидаты — живые брони расхода с остатком: сколько к ним записано, меньше суммы. Доход не подсказывается: в
 *       постановке — трата, и просроченную доходную бронь «Свободно» не держит;</li>
 *   <li>дата брони — не дальше {@value #WINDOW_DAYS} дней от записи в обе стороны: платят и заранее, и с опозданием.
 *       Окно короче половины месяца — из помесячной серии в него попадает одна строка, соседний месяц не путается;</li>
 *   <li>признаки — категория, сумма и название; похожа, если совпали хотя бы {@value #MIN_SIGNALS}: одной категории мало,
 *       лампочки в «Жильё» — не аренда. Сумма — не дальше 10 % от остатка брони: у брони сумма известна заранее.
 *       Название — одно содержит другое, без регистра, «ё» как «е», короче {@value #MIN_NAME} букв — не признак;</li>
 *   <li>порядок — больше признаков, потом ближе по дате, потом раньше по дате и по id.</li>
 * </ul>
 */
public final class BookingMatch {

    static final int WINDOW_DAYS = 10;
    static final int MIN_SIGNALS = 2;
    static final int MIN_NAME = 3;
    static final BigDecimal AMOUNT_TOLERANCE = new BigDecimal("0.10");

    private BookingMatch() {}

    /**
     * @param rows    строки-кандидаты; лишние отсеиваются здесь же
     * @param settled сколько к строке уже записано, по id строки; нет — ничего
     * @return похожие брони, самая похожая первой
     */
    public static List<FinancialEvent> pick(LocalDate date, UUID categoryId, EventType type, BigDecimal amount,
                                            String description, List<FinancialEvent> rows, Map<UUID, BigDecimal> settled) {
        if (type != EventType.EXPENSE || date == null || amount == null) return List.of();
        String name = norm(description);
        record Hit(FinancialEvent row, int signals, long distance) {}
        return rows.stream()
                .filter(r -> isCandidate(r, date))
                .map(r -> {
                    BigDecimal rest = PlanRemainder.of(r.getPlannedAmount(), settled.get(r.getId()));
                    if (rest.signum() <= 0) return null;
                    int signals = (r.getCategory() != null && r.getCategory().getId().equals(categoryId) ? 1 : 0)
                            + (amount.subtract(rest).abs().compareTo(rest.multiply(AMOUNT_TOLERANCE)) <= 0 ? 1 : 0)
                            + (sameName(name, norm(r.getDescription())) ? 1 : 0);
                    return new Hit(r, signals, Math.abs(ChronoUnit.DAYS.between(date, r.getDate())));
                })
                .filter(h -> h != null && h.signals() >= MIN_SIGNALS)
                // Равные — раньше по дате, потом по id: выдача базы порядка не задаёт, подсказка не должна прыгать.
                .sorted(Comparator.comparingInt(Hit::signals).reversed().thenComparingLong(Hit::distance)
                        .thenComparing(h -> h.row().getDate()).thenComparing(h -> h.row().getId()))
                .map(Hit::row)
                .toList();
    }

    private static boolean isCandidate(FinancialEvent r, LocalDate date) {
        return !r.isDeleted()
                && r.getStatus() != EventStatus.CANCELLED   // ручка к отменённой не привяжет — подсказка её не называет
                && r.getEventKind() == EventKind.PLAN
                && r.getPriority() == Priority.HIGH
                && r.getType() == EventType.EXPENSE
                && r.getFactAmount() == null   // сумма в самой строке — старый путь: строка уже закрыта
                && r.getPlannedAmount() != null && r.getPlannedAmount().signum() > 0
                && r.getDate() != null
                && Math.abs(ChronoUnit.DAYS.between(date, r.getDate())) <= WINDOW_DAYS;
    }

    // ponytail: «одно содержит другое» не знает падежей — «аренду» и «аренда» не совпадут; тогда держат категория и сумма.
    private static boolean sameName(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return false;
        String shorter = a.length() <= b.length() ? a : b;
        String longer = shorter == a ? b : a;
        return shorter.length() >= MIN_NAME && longer.contains(shorter);
    }

    private static String norm(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }
}
