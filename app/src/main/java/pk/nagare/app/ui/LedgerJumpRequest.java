package pk.nagare.app.ui;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public final class LedgerJumpRequest {
    public final long nonce;
    @Nullable public final String accountId;
    @Nullable public final String categoryId;
    @Nullable public final String categoryName;
    @NonNull public final String typeFilter;
    @NonNull public final String dateFilter;
    @Nullable public final Long customStartEpochMs;
    @Nullable public final Long customEndExclusiveEpochMs;
    @Nullable public final String customDateLabel;

    public LedgerJumpRequest(
            long nonce,
            @Nullable String accountId,
            @Nullable String categoryId,
            @Nullable String categoryName,
            @NonNull String typeFilter,
            @NonNull String dateFilter,
            @Nullable Long customStartEpochMs,
            @Nullable Long customEndExclusiveEpochMs,
            @Nullable String customDateLabel
    ) {
        this.nonce = nonce;
        this.accountId = accountId;
        this.categoryId = categoryId;
        this.categoryName = categoryName;
        this.typeFilter = typeFilter;
        this.dateFilter = dateFilter;
        this.customStartEpochMs = customStartEpochMs;
        this.customEndExclusiveEpochMs = customEndExclusiveEpochMs;
        this.customDateLabel = customDateLabel;
    }
}
