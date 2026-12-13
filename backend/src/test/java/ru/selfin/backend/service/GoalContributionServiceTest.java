package ru.selfin.backend.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import ru.selfin.backend.model.TargetFund;
import ru.selfin.backend.model.enums.FundPurchaseType;
import ru.selfin.backend.model.enums.WishlistStatus;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Срез 6, п. 2: у какой цели взносы считаются, и отказ словами — до любой записи. Запись — {@code GoalContributionsIT}. */
class GoalContributionServiceTest {

    /** Отказ — до обращения к базе: зависимости не нужны. */
    private final GoalContributionService service = new GoalContributionService(null, null, null, null, null, null);

    private static TargetFund.TargetFundBuilder goal() {
        return TargetFund.builder().name("Отпуск").targetAmount(new BigDecimal("64000"))
                .targetDate(LocalDate.of(2027, 7, 1)).purchaseType(FundPurchaseType.SAVINGS);
    }

    @Test
    @DisplayName("взносы — у накопительной цели в плане со сроком и суммой; решённая хотелка — тоже")
    void schedulable_savingsGoalInPlan() {
        assertThat(GoalContributionService.schedulable(goal().build())).isTrue();
        assertThat(GoalContributionService.schedulable(goal().wishlistStatus(WishlistStatus.FIXED).build())).isTrue();
    }

    @Test
    @DisplayName("без срока, без суммы или с нулём, кредит, НЗ, хотелка в обсуждении или отложенная — взносов нет")
    void notSchedulable() {
        assertThat(GoalContributionService.schedulable(goal().targetDate(null).build())).isFalse();
        assertThat(GoalContributionService.schedulable(goal().targetAmount(null).build())).isFalse();
        assertThat(GoalContributionService.schedulable(goal().targetAmount(BigDecimal.ZERO).build())).isFalse();
        assertThat(GoalContributionService.schedulable(goal().purchaseType(FundPurchaseType.CREDIT).build())).isFalse();
        assertThat(GoalContributionService.schedulable(goal().reserve(true).build())).isFalse();
        assertThat(GoalContributionService.schedulable(goal().wishlistStatus(WishlistStatus.OPEN).build())).isFalse();
        assertThat(GoalContributionService.schedulable(goal().wishlistStatus(WishlistStatus.DISMISSED).build())).isFalse();
    }

    @Test
    @DisplayName("«Поставить взносы»: без срока — «без срока взносы не посчитать», без суммы — «без суммы…», 400")
    void schedule_refusesInWords() {
        assertThatThrownBy(() -> service.schedule(goal().targetDate(null).build()))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode().value()).isEqualTo(400);
                    assertThat(e.getReason()).isEqualTo("без срока взносы не посчитать");
                });
        assertThatThrownBy(() -> service.schedule(goal().targetAmount(BigDecimal.ZERO).build()))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getReason()).isEqualTo("без суммы взносы не посчитать"));
        assertThatThrownBy(() -> service.schedule(goal().purchaseType(FundPurchaseType.CREDIT).build()))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
    }
}
