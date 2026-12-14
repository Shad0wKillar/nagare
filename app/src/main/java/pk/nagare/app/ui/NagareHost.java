package pk.nagare.app.ui;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;

import java.util.List;

import pk.nagare.app.bridge.NagareBridge;
import pk.nagare.app.data.UserPreferences;
import pk.nagare.core.database.dao.AccountWithBalanceRow;
import pk.nagare.core.database.dao.PersonBalanceRow;
import pk.nagare.core.database.dao.TransactionSummaryRow;
import pk.nagare.core.database.entity.CategoryEntity;
import pk.nagare.core.database.entity.PersonEntity;

public interface NagareHost {
    @NonNull NagareBridge getBridge();
    @NonNull LiveData<UserPreferences> getPrefsLive();
    @NonNull LiveData<Boolean> getPrivacyMaskedLive();
    @NonNull LiveData<List<AccountWithBalanceRow>> getAccountsLive();
    @NonNull LiveData<List<CategoryEntity>> getCategoriesLive();
    @NonNull LiveData<List<PersonEntity>> getPeopleLive();
    @NonNull LiveData<List<PersonBalanceRow>> getPeopleBalancesLive();
    @NonNull LiveData<Integer> getNeedsNoteCountLive();

    @NonNull UserPreferences currentPrefs();
    boolean isPrivacyMasked();

    void openQuickAdd(@NonNull String initialType);
    void openTransactionDetail(@NonNull TransactionSummaryRow txn);
    void openCaptureHub();
    void openSettings();
    void navigateToLedger(@NonNull LedgerJumpRequest request, boolean fromInsights);
    void navigateToVault(boolean showPeople);
    void deleteTransactionWithUndo(@NonNull TransactionSummaryRow txn, @Nullable Runnable onFailure);
    void showUndoMessage(@NonNull String message, @NonNull Runnable onUndo);
    void showMessage(@NonNull String message);
}
