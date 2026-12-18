package ru.selfin.backend.service;

import ru.selfin.backend.dto.pocket.EventSnapshot;
import ru.selfin.backend.dto.pocket.SyntheticKind;
import ru.selfin.backend.model.EventKind;
import ru.selfin.backend.model.enums.EventStatus;
import ru.selfin.backend.model.enums.EventType;
import ru.selfin.backend.model.enums.Priority;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

/**
 * Раскладка «item → дневные синтетические события» (спека sandbox §5). Pure, без Spring.
 *
 * <p>Единые правила для примерки (ANO-16, чанк 2) и резервирования FIXED-копилок
 * в реальном кармашке (§6): одна раскладка, два потребителя.
 */
public final class SandboxLayout {

    private SandboxLayout() {}

    /**
     * Максимум месяцев растяжки: следующий месяц..месяц цели включительно.
     * ≤ 0, если цель в текущем месяце или в прошлом (раскладывать некуда).
     */
    public static int maxStretchMonths(LocalDate asOf, LocalDate target) {
        YearMonth from = YearMonth.from(asOf);
        YearMonth to = YearMonth.from(target);
        return (int) from.until(to, java.time.temporal.ChronoUnit.MONTHS);
    }

    /**
     * Дата цели, обратная растяжке: последний день месяца ПОСЛЕДНЕГО взноса (ANO-34 §1).
     * Обратна {@link #maxStretchMonths}: {@code maxStretchMonths(asOf, stretchTargetDate(asOf, n)) == n}
     * при n ≥ 1, поэтому резерв §6 воспроизводит ровно ту раскладку, что была в примерке.
     *
     * <p>Живёт на сервере, а не на клиенте, чтобы у фиксации хотелки и фиксации копилки
     * было одно правило: ползунок задаёт дату (решение Кирилла 2026-07-31).
     */
    public static LocalDate stretchTargetDate(LocalDate asOf, int stretch) {
        return YearMonth.from(asOf).plusMonths(Math.max(1, stretch)).atEndOfMonth();
    }

    /**
     * n равных взносов amount/n (HALF_UP, последний добирает остаток копеек) в первые n
     * подряд месяцев начиная со следующего после asOf («начинаю копить сейчас»).
     * День взноса = первый плановый доход месяца из {@code incomeDates}; нет дохода → 1-е;
     * месяц взноса совпал с месяцем цели → не позже target.
     *
     * @param incomeDates отсортированные даты плановых доходов (PLAN PLANNED INCOME, без хотелок)
     */
    public static List<EventSnapshot> layoutSavings(String description, BigDecimal amount,
            LocalDate target, int n, LocalDate asOf, List<LocalDate> incomeDates,
            SyntheticKind kind) {
        if (n < 1) return List.of();
        BigDecimal monthly = share(amount, n);
        YearMonth targetMonth = YearMonth.from(target);

        List<EventSnapshot> out = new ArrayList<>(n);
        YearMonth month = YearMonth.from(asOf).plusMonths(1);
        for (int i = 0; i < n; i++, month = month.plusMonths(1)) {
            BigDecimal chunk = (i == n - 1) ? lastShare(amount, n) : monthly; // добор копеек
            LocalDate day = contributionDay(month, incomeDates);
            if (month.equals(targetMonth) && day.isAfter(target)) {
                day = target; // взнос не позже покупки (§5)
            }
            out.add(synthetic(description, chunk, day, kind));
        }
        return out;
    }

    /**
     * Взносы цели планом (срез 6, п. 1, решение 79): остаток — поровну на взносы в день основного дохода
     * с {@code from} до срока включительно. Деление и добор копеек — те же, что у {@link #layoutSavings}.
     *
     * @param day         число месяца взноса: первый доход месяца после {@code from}; в нём дохода нет — ближайший не
     *                    раньше {@code from}; дохода нет вовсе — 1-е. В коротком месяце — его последний день, как у повтора
     * @param onIncomeDay взнос — в день дохода («в день зарплаты»), а не 1-го за неимением дохода
     * @param count       число взносов; 0 — копить нечего или до срока ни одного дня взноса
     * @param lastAmount  последний взнос — с остатком копеек: сумма взносов равна остатку
     */
    public record GoalContributions(BigDecimal monthly, int day, boolean onIncomeDay, int count,
                                    LocalDate first, LocalDate last, BigDecimal lastAmount) {}

    /**
     * @param remaining   сколько осталось накопить
     * @param incomeDates отсортированные даты плановых доходов — та же выборка, что у шага 2а
     */
    public static GoalContributions goalContributions(BigDecimal remaining, LocalDate target,
            LocalDate from, List<LocalDate> incomeDates) {
        // День — первый доход месяца, как у layoutSavings: первый доход месяца после начала, а без него — ближайший.
        // Ближайший сам по себе не годится: у двух доходов в месяц день прыгал бы при каждом пересчёте.
        YearMonth next = YearMonth.from(from).plusMonths(1);
        LocalDate income = incomeDates.stream().filter(d -> YearMonth.from(d).equals(next)).findFirst()
                .or(() -> incomeDates.stream().filter(d -> !d.isBefore(from)).findFirst())
                .orElse(null);
        int day = income != null ? income.getDayOfMonth() : 1;
        List<LocalDate> days = new ArrayList<>();
        for (YearMonth m = YearMonth.from(from); ; m = m.plusMonths(1)) {
            LocalDate d = m.atDay(Math.min(day, m.lengthOfMonth()));
            if (d.isAfter(target)) break;
            if (d.isBefore(from)) continue;
            days.add(d);
        }
        int count = days.size();
        remaining = remaining.setScale(2, RoundingMode.DOWN); // меньше копейки — копить нечего, не деление на ноль
        if (remaining.signum() <= 0 || count == 0) {
            return new GoalContributions(BigDecimal.ZERO, day, income != null, 0, null, null, BigDecimal.ZERO);
        }
        // Ревью #270: копеек меньше, чем дней, — взносов по копейке, нулевых строк нет.
        if (remaining.compareTo(BigDecimal.valueOf(count, 2)) < 0) count = remaining.movePointRight(2).intValue();
        BigDecimal monthly = share(remaining, count);
        // Округление вверх на многих взносах съело бы остаток, и последний стал бы отрицательным: тогда — вниз.
        if (monthly.multiply(BigDecimal.valueOf(count - 1)).compareTo(remaining) >= 0) {
            monthly = remaining.divide(BigDecimal.valueOf(count), 2, RoundingMode.DOWN);
        }
        BigDecimal lastAmount = remaining.subtract(monthly.multiply(BigDecimal.valueOf(count - 1)));
        return new GoalContributions(monthly, day, income != null, count, days.get(0), days.get(count - 1), lastAmount);
    }

    /** Разовая примерочная трата: один расход в дату. */
    public static List<EventSnapshot> layoutOneOff(String description, BigDecimal amount,
            LocalDate date) {
        return List.of(synthetic(description, amount, date, SyntheticKind.TRY_ON));
    }

    /**
     * Аннуитетный платёж — единственная формула PMT в проекте
     * ({@link WishlistSimulationService#computeCreditDelta} делегирует сюда).
     *
     * <p>Точной дробью: ставка месяца r = N ⁄ D (годовая — N ⁄ 10ˢ процентов, D = 1200 · 10ˢ), и платёж
     * P·r·(1+r)ⁿ ⁄ ((1+r)ⁿ − 1) = P·N·Mⁿ ⁄ (D·(Mⁿ − Dⁿ)), M = D + N, — целыми числами. До копеек округляется точное
     * частное, по правилам математики, как проценты месяца ({@link DebtPaydown#monthlyInterest}) и взносы ({@link #share}):
     * ровная полукопейка — вверх, хотя ставка месяца — бесконечная дробь (98 ⁄ 1200). Ставка 0 — сумма на срок.
     */
    public static BigDecimal monthlyPmt(BigDecimal amount, BigDecimal annualRatePct, int termMonths) {
        BigDecimal rate = annualRatePct.setScale(Math.max(annualRatePct.scale(), 0));
        BigInteger n = rate.unscaledValue();
        BigInteger d = BigInteger.valueOf(1200).multiply(BigInteger.TEN.pow(rate.scale()));
        BigInteger m = d.add(n);
        if ((long) m.bitLength() * termMonths > EXACT_BITS) return monthlyPmtDecimal128(amount, annualRatePct, termMonths);
        BigInteger mn = m.pow(termMonths);
        BigInteger dn = d.pow(termMonths);
        if (mn.equals(dn)) return share(amount, termMonths);
        return amount.multiply(new BigDecimal(n.multiply(mn)))
                .divide(new BigDecimal(d.multiply(mn.subtract(dn))), 2, RoundingMode.HALF_UP);
    }

    /** Предел точной дроби: Mⁿ в битах. У кредита на 30 лет под 99,99 % — 6 тыс., миллион — это срок в сотни лет. */
    private static final long EXACT_BITS = 1L << 20;

    /**
     * Сверх {@link #EXACT_BITS} — степень с {@link MathContext#DECIMAL128}: точная дробь из миллионов знаков заняла бы поток.
     * ponytail: здесь ровная полукопейка может уйти вниз; таких сроков у кредита не бывает — у копилки до 360 мес., без
     * предела только примерка и «Что с капиталом» с ручным вводом.
     */
    private static BigDecimal monthlyPmtDecimal128(BigDecimal amount, BigDecimal annualRatePct, int termMonths) {
        BigDecimal r = annualRatePct.divide(DebtPaydown.MONTHS_PERCENT, MathContext.DECIMAL128);
        BigDecimal f = BigDecimal.ONE.add(r).pow(termMonths, MathContext.DECIMAL128);
        // Ставка 0 или исчезающе малая — (1+r)ⁿ в 34 знаках ровно 1: сумма на срок, делить на ноль нельзя (ревью Codex на #304).
        if (f.compareTo(BigDecimal.ONE) == 0) return share(amount, termMonths);
        return amount.multiply(r).multiply(f).divide(f.subtract(BigDecimal.ONE), 2, RoundingMode.HALF_UP);
    }

    /**
     * Кредит по оси счёта: выдача и покупка взаимно гасятся (нетто 0), остаётся серия
     * PMT-расходов с месяца после покупки, в день числа покупки (кламп по длине месяца,
     * правило day-of-month как в recurring).
     */
    public static List<EventSnapshot> layoutCredit(String description, BigDecimal amount,
            LocalDate date, BigDecimal annualRatePct, int termMonths) {
        if (termMonths <= 0) return List.of();
        BigDecimal pmt = monthlyPmt(amount, annualRatePct, termMonths);
        int day = date.getDayOfMonth();

        List<EventSnapshot> out = new ArrayList<>(termMonths);
        for (int p = 1; p <= termMonths; p++) {
            YearMonth month = YearMonth.from(date).plusMonths(p);
            LocalDate payDay = month.atDay(Math.min(day, month.lengthOfMonth()));
            out.add(synthetic(description, pmt, payDay, SyntheticKind.TRY_ON));
        }
        return out;
    }

    // ── внутреннее ──────────────────────────────────────────────────────────

    /** Равный взнос: amount/n, HALF_UP до копеек. */
    private static BigDecimal share(BigDecimal amount, int n) {
        return amount.divide(BigDecimal.valueOf(n), 2, RoundingMode.HALF_UP);
    }

    /** Последний взнос добирает остаток копеек: n−1 равных и он вместе дают ровно amount. */
    private static BigDecimal lastShare(BigDecimal amount, int n) {
        return amount.subtract(share(amount, n).multiply(BigDecimal.valueOf(n - 1)));
    }

    /** Первый плановый доход месяца; нет дохода → 1-е число (консервативно). */
    private static LocalDate contributionDay(YearMonth month, List<LocalDate> incomeDates) {
        return incomeDates.stream()
                .filter(d -> YearMonth.from(d).equals(month))
                .min(LocalDate::compareTo)
                .orElse(month.atDay(1));
    }

    /** Синтетика обязана проходить фильтры движка: PLAN(PLANNED), без факта, без wishlist. */
    private static EventSnapshot synthetic(String description, BigDecimal amount,
            LocalDate date, SyntheticKind kind) {
        return new EventSnapshot(null, date, EventType.EXPENSE, EventKind.PLAN,
                EventStatus.PLANNED, Priority.MEDIUM, amount, null, null, false,
                description, kind);
    }
}
