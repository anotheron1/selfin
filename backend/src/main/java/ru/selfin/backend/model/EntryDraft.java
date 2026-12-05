
package ru.selfin.backend.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.TenantId;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "entry_drafts")
@Getter
@Setter
public class EntryDraft {
    @Id
    private UUID id;

    @TenantId
    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    private UUID attempt;

    @Column(name = "request_hash")
    private String requestHash;

    private UUID canonicalId;
    private Instant createdAt;
    private Instant expiresAt;
    private String status;

    @JdbcTypeCode(SqlTypes.JSON)
    private String snapshot;

    @JdbcTypeCode(SqlTypes.JSON)
    private String receipt;

    @JdbcTypeCode(SqlTypes.JSON)
    private String undoReceipts;

    @JdbcTypeCode(SqlTypes.ARRAY)
    private UUID[] refs = {};
}
