package ru.selfin.backend.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.TenantId;
import ru.selfin.backend.model.enums.CapitalItemKind;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Единица капитала — актив или обязательство.
 * <p>Симметричная сущность: дискриминатор {@code kind} различает активы (вклад в капитал со знаком +)
 * и обязательства (со знаком −). История стоимости — в {@link CapitalRevaluation}.
 *
 * <p>Soft-delete: {@code deleted = true} (колонка {@code is_deleted}) скрывает item из всех расчётов
 * целиком — это «удалить безвозвратно, ошибся при создании». Для «продал актив / закрыл кредит»
 * добавляется переоценка с {@code value=0}, item остаётся, но уходит в архивные.
 */
@Entity
@Table(name = "capital_items")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CapitalItem {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @TenantId
    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private CapitalItemKind kind;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(columnDefinition = "TEXT")
    private String description;

    /**
     * Годовая ставка долга, % (V45). С {@link #paymentRuleId} долг тает на тело платежей ({@code DebtPaydown});
     * без неё — стоит до переоценки. У имущества — null.
     */
    @Column(precision = 5, scale = 2)
    private BigDecimal rate;

    /** Бронь с повтором, которая гасит этот долг (V45). Привязывает человек; null — не привязан. */
    @Column(name = "payment_rule_id")
    private UUID paymentRuleId;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at", nullable = false)
    @Builder.Default
    private LocalDateTime updatedAt = LocalDateTime.now();

    @Column(name = "is_deleted", nullable = false)
    @Builder.Default
    private boolean deleted = false;

    @PreUpdate
    public void onUpdate() {
        this.updatedAt = LocalDateTime.now();
    }
}
