package ru.selfin.backend.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import ru.selfin.backend.model.enums.Priority;

import java.util.List;
import java.util.UUID;

public record EntryDraftRequest(
        @NotNull Source source, UUID replacesDraftId,
        @Size(max = 200) List<@NotNull @Valid Row> rows,
        @Size(max = 200) List<@NotNull @Valid Balance> balances) {

    public EntryDraftRequest {
        rows = rows == null ? List.of() : rows;
        balances = balances == null ? List.of() : balances;
    }

    public enum Source { text, statement, image, sms }
    public enum Kind { expense, income, fund, plan_expense, plan_income }
    public enum Decision { include, skip, separate }

    public record Row(
            Kind kind, Object amount, @Size(max = 10) String date, UUID categoryId,
            @Size(max = 120) @Pattern(regexp = "[^\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]*") String categoryHint,
            @Size(max = 120) @Pattern(regexp = "[^\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]*") String name,
            Priority character, UUID fundId, Boolean onCredit, UUID planId,
            @Size(max = 10) String planDate, Decision decision) {}

    public record Balance(UUID accountId, Object amount, @Size(max = 10) String date, Decision decision) {}

    public record Undo(UUID ref, @Pattern(regexp = "[a-f0-9]{64}") @NotNull String previewToken) {}
}
