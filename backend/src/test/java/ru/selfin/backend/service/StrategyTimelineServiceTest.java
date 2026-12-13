package ru.selfin.backend.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.selfin.backend.dto.strategy.StrategyPointPhase;
import ru.selfin.backend.dto.strategy.StrategyTimelineDto;
import ru.selfin.backend.dto.strategy.StrategyTimelinePointDto;
import ru.selfin.backend.dto.wishlist.TimelineSnapshot;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the thin {@link StrategyTimelineService} coordinator.
 * The heavy timeline-building logic is tested in {@link BaselineTimelineBuilderTest}.
 */
class StrategyTimelineServiceTest {

    private final BaselineTimelineBuilder baselineBuilder = mock(BaselineTimelineBuilder.class);
    private final StrategyTimelineService service = new StrategyTimelineService(baselineBuilder);

    @Test
    void getTimeline_delegates_to_baselineBuilder_and_maps_fields() {
        YearMonth first = YearMonth.of(2026, 1);
        YearMonth current = YearMonth.of(2026, 6);
        YearMonth horizon = YearMonth.of(2026, 9);
        List<StrategyTimelinePointDto> points = List.of();

        TimelineSnapshot snap = new TimelineSnapshot(first, current, horizon, 6, false, points);
        when(baselineBuilder.build(3, true)).thenReturn(snap);

        StrategyTimelineDto dto = service.getTimeline(3, true);

        assertThat(dto.firstActivityMonth()).isEqualTo(first);
        assertThat(dto.currentMonth()).isEqualTo(current);
        assertThat(dto.horizonEnd()).isEqualTo(horizon);
        assertThat(dto.predictionWindowMonths()).isEqualTo(6);
        assertThat(dto.fanEnabled()).isFalse();
        assertThat(dto.points()).isEmpty();
    }

    /**
     * Срез 6, ANO-131: будущий капитал — сегодняшний плюс движение денег по ядру. Прошлое и текущий месяц («сейчас»)
     * — как есть. Зафиксированная хотелка сверху не накладывается: её держит ядро, она уже в движении (ANO-108 —
     * один раз, не дважды).
     */
    @Test
    @DisplayName("Срез 6: будущий капитал — сегодняшний плюс движение по ядру; прошлое и «сейчас» не двигаются")
    void getTimeline_futureCapital_movesByCapitalFlow() {
        YearMonth current = YearMonth.of(2026, 6);
        List<StrategyTimelinePointDto> points = List.of(
                point(current.minusMonths(1), StrategyPointPhase.PAST, "500"),
                point(current, StrategyPointPhase.CURRENT, "1000"),
                point(current.plusMonths(1), StrategyPointPhase.FUTURE, "1000"),
                point(current.plusMonths(2), StrategyPointPhase.FUTURE, "1000"),
                point(current.plusMonths(3), StrategyPointPhase.FUTURE, "1000"));
        Map<YearMonth, BigDecimal> flow = Map.of(
                current.minusMonths(1), new BigDecimal("-1"),
                current, new BigDecimal("-10"),
                current.plusMonths(1), new BigDecimal("200"),
                current.plusMonths(2), new BigDecimal("-300"));
        when(baselineBuilder.build(3, true)).thenReturn(new TimelineSnapshot(
                current.minusMonths(1), current, current.plusMonths(3), 6, false, points, Map.of(), flow, Map.of()));

        List<StrategyTimelinePointDto> out = service.getTimeline(3, true).points();

        assertThat(out.get(0).capital()).as("прошлое").isEqualByComparingTo("500");
        assertThat(out.get(1).capital()).as("сейчас").isEqualByComparingTo("1000");
        assertThat(out.get(2).capital()).isEqualByComparingTo("1200");
        assertThat(out.get(3).capital()).isEqualByComparingTo("700");
        assertThat(out.get(4).capital()).as("ядро месяца не знает — капитал как есть").isEqualByComparingTo("1000");
        assertThat(out.get(2).balance()).as("остаток не трогается").isEqualByComparingTo("7");
    }

    private static StrategyTimelinePointDto point(YearMonth ym, StrategyPointPhase phase, String capital) {
        BigDecimal seven = new BigDecimal("7");
        return new StrategyTimelinePointDto(ym, phase, seven, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                phase == StrategyPointPhase.PAST ? null : seven, null, null,
                new BigDecimal(capital), BigDecimal.ZERO, BigDecimal.ZERO, null);
    }
}
