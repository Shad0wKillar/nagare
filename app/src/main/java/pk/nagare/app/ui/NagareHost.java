package pk.nagare.app.ui;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;

import java.util.List;

import pk.nagare.app.bridge.NagareBridge;
import pk.nagare.app.bridge.OnboardingUiState;
import pk.nagare.app.data.UserPreferences;
import pk.nagare.core.database.dao.AccountWithBalanceRow;
import pk.nagare.core.database.dao.PersonBalanceRow;
import pk.nagare.core.database.dao.TransactionSummaryRow;
import pk.nagare.core.database.entity.CategoryEntity;
import pk.nagare.core.database.entity.PersonEntity;

public interface NagareHost {
    int VAULT_ACCOUNTS = 0;
    int VAULT_PEOPLE = 1;
    int VAULT_BILLS = 2;

    @NonNull NagareBridge getBridge();
    @NonNull LiveData<UserPreferences> getPrefsLive();
    @NonNull LiveData<Boolean> getPrivacyMaskedLive();
    @NonNull LiveData<List<AccountWithBalanceRow>> getAccountsLive();
    @NonNull LiveData<List<CategoryEntity>> getCategoriesLive();
    @NonNull LiveData<List<PersonEntity>> getPeopleLive();
    @NonNull LiveData<List<PersonBalanceRow>> getPeopleBalancesLive();
    @NonNull LiveData<Integer> getNeedsNoteCountLive();
    @NonNull LiveData<OnboardingUiState> getOnboardingStateLive();

    @NonNull UserPreferences currentPrefs();
    boolean isPrivacyMasked();

    void openQuickAdd(@NonNull String initialType);
    void openQuickAddForPerson(@NonNull String personId);
    void openTransactionDetail(@NonNull TransactionSummaryRow txn);
    void openTransactionDetailById(@NonNull String transactionId);
    void openAccountEditor(@Nullable AccountWithBalanceRow account);
    void openWelcomeSetup();
    void openPersonDetail(@NonNull String personId);
    void openRecordIouPayment(@NonNull String personId, @Nullable String targetOriginId);
    void openBillEditor(@Nullable String billId);
    void openBillCycleAction(@NonNull String cycleId);
    void openBillDetail(@NonNull String billId);
    void openCaptureHub();
    void openSettings();
    void navigateToLedger(@NonNull LedgerJumpRequest request, boolean fromInsights);
    void navigateToVault(boolean showPeople);
    void navigateToVault(int segment);
    void deleteTransactionWithUndo(@NonNull TransactionSummaryRow txn, @Nullable Runnable onFailure);
    void showUndoMessage(@NonNull String message, @NonNull Runnable onUndo);
    void showMessage(@NonNull String message);
}
