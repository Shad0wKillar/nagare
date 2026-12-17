package pk.nagare.app.ui;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Immutable navigation request to jump into Activity (Ledger) with exact filters.
 */
public final class LedgerJumpRequest {
    public final long token;
    @Nullable public final String accountId;
    @Nullable public final String categoryId;
    @Nullable public final String categoryName;
    @Nullable public final String personId;
    @Nullable public final String personName;
    @NonNull public final String typeFilter;
    @NonNull public final String dateFilter;
    @Nullable public final Long customStartEpochMs;
    @Nullable public final Long customEndExclusiveEpochMs;
    @Nullable public final String customDateLabel;
    public final boolean includeAdjustments;
    public final boolean includeInternalAllocations;

    public LedgerJumpRequest(
            long token,
            @Nullable String accountId,
            @Nullable String categoryId,
            @Nullable String categoryName,
            @NonNull String typeFilter,
            @NonNull String dateFilter,
            @Nullable Long customStartEpochMs,
            @Nullable Long customEndExclusiveEpochMs,
            @Nullable String customDateLabel
    ) {
        this(
                token,
                accountId,
                categoryId,
                categoryName,
                null,
                null,
                typeFilter,
                dateFilter,
                customStartEpochMs,
                customEndExclusiveEpochMs,
                customDateLabel,
                accountId != null,
                false
        );
    }

    public LedgerJumpRequest(
            long token,
            @Nullable String accountId,
            @Nullable String categoryId,
            @Nullable String categoryName,
            @Nullable String personId,
            @Nullable String personName,
            @NonNull String typeFilter,
            @NonNull String dateFilter,
            @Nullable Long customStartEpochMs,
            @Nullable Long customEndExclusiveEpochMs,
            @Nullable String customDateLabel,
            boolean includeAdjustments,
            boolean includeInternalAllocations
    ) {
        this.token = token;
        this.accountId = accountId;
        this.categoryId = categoryId;
        this.categoryName = categoryName;
        this.personId = personId;
        this.personName = personName;
        this.typeFilter = typeFilter;
        this.dateFilter = dateFilter;
        this.customStartEpochMs = customStartEpochMs;
        this.customEndExclusiveEpochMs = customEndExclusiveEpochMs;
        this.customDateLabel = customDateLabel;
        this.includeAdjustments = includeAdjustments;
        this.includeInternalAllocations = includeInternalAllocations;
    }
}
