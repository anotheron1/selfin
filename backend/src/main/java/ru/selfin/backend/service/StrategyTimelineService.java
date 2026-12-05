package ru.selfin.backend.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.selfin.backend.dto.strategy.StrategyPointPhase;
import ru.selfin.backend.dto.strategy.StrategyTimelineDto;
import ru.selfin.backend.dto.strategy.StrategyTimelinePointDto;
import ru.selfin.backend.dto.wishlist.TimelineSnapshot;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.Map;

/**
 * Координатор стратегической шкалы. Остаток по месяцам собирает {@link BaselineTimelineBuilder} из
 * ядра (Р1): зафиксированная хотелка в нём — то, что ядро держит, в остатке, расходе и разбивке
 * месяца один раз.
 *
 * <p>Срез 6, ANO-131: будущий капитал — сегодняшний плюс изменение «на картах» по ядру
 * ({@link TimelineSnapshot#capitalFlow}); взносы в цели остаются капиталом. Раньше он стоял
 * последним известным, а сверху накладывались зафиксированные хотелки — теперь они в изменении,
 * и второй раз их не вычесть (ANO-108).
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class StrategyTimelineService {

    private final BaselineTimelineBuilder baselineBuilder;

    public StrategyTimelineDto getTimeline(int horizonMonths, boolean withBreakdown) {
        TimelineSnapshot snap = baselineBuilder.build(horizonMonths, withBreakdown);
        return new StrategyTimelineDto(
                snap.firstMonth(),
                snap.currentMonth(),
                snap.horizonEnd(),
                snap.predictionWindowMonths(),
                snap.fanEnabled(),
                snap.points().stream().map(p -> forward(p, snap.capitalFlow(), snap.debtPaydown())).toList()
        );
    }

    /**
     * Будущая точка — капитал плюс изменение по ядру, долги минус тело платежей по долгу с привязанной бронью (V45);
     * прошлое и текущий месяц — как есть.
     */
    private static StrategyTimelinePointDto forward(StrategyTimelinePointDto p, Map<YearMonth, BigDecimal> flow,
                                                    Map<YearMonth, BigDecimal> paydown) {
        BigDecimal delta = flow.get(p.yearMonth());
        if (p.phase() != StrategyPointPhase.FUTURE || delta == null) return p;
        return new StrategyTimelinePointDto(
                p.yearMonth(), p.phase(),
                p.balance(), p.income(), p.expense(), p.nettoFlow(),
                p.balanceConfirmed(), p.balanceLow(), p.balanceHigh(),
                p.capital().add(delta), p.assets(),
                p.liabilities().subtract(paydown.getOrDefault(p.yearMonth(), BigDecimal.ZERO)),
                p.breakdown());
    }
}
