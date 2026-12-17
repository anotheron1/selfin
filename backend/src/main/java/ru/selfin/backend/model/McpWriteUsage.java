package ru.selfin.backend.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.TenantId;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "mcp_write_usage")
public class McpWriteUsage {
    @Id
    private UUID id;

    @TenantId
    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(nullable = false)
    private LocalDate usageDay;

    @Column(nullable = false)
    private int rowCount;

    @Column(nullable = false)
    private Instant updatedAt;
}
