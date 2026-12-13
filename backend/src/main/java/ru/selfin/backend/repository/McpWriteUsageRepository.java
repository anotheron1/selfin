package ru.selfin.backend.repository;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import ru.selfin.backend.model.McpWriteUsage;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public interface McpWriteUsageRepository extends Repository<McpWriteUsage, UUID> {
    @Modifying(flushAutomatically = true)
    @Query(value = """
            INSERT INTO mcp_write_usage (user_id, usage_day, row_count, updated_at)
            VALUES (current_owner(), :day, :rows, :updatedAt)
            ON CONFLICT (user_id, usage_day) DO UPDATE
            SET row_count = mcp_write_usage.row_count + EXCLUDED.row_count,
                updated_at = EXCLUDED.updated_at
            WHERE mcp_write_usage.row_count + EXCLUDED.row_count <= :limit
            """, nativeQuery = true)
    int reserve(@Param("day") LocalDate day, @Param("rows") int rows,
                @Param("updatedAt") Instant updatedAt, @Param("limit") int limit);
}
