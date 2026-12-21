package ru.selfin.backend.dto.capital;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record CapitalTrajectoryDto(List<Point> points) {
    /**
     * @param liquid ликвид капитала — со вкладами ({@code CapitalService#liquidAt})
     * @param cards  «на картах» без вкладов ({@code CapitalService#cashLiquidAt}) — то же число, что плитка шапки;
     *               линия «на картах на конец месяца» на «По месяцам» (П8.2, спека 2026-12-18-p8-totals-design.md, п. 5)
     */
    public record Point(
            LocalDate date,
            BigDecimal capital,
            BigDecimal liquid,
            BigDecimal assets,
            BigDecimal liabilities,
            BigDecimal cards
    ) {}
}
