package pk.nagare.app.feature.settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import pk.nagare.app.bridge.NagareBridge;

/**
 * Retains in-flight busy state, button labels, and unacknowledged Recovery Code across Activity
 * configuration changes (rotation, dark-mode toggle, font scale) in CloudBackupActivity.
 */
public final class CloudBackupViewModel extends ViewModel {

    public static final class UiState {
        public final boolean busy;
        @NonNull public final String backupLabel;
        @NonNull public final String restoreLabel;
        @Nullable public final String pendingRecoveryKey;
        @Nullable public final String snackbarEvent;

        public UiState(
                boolean busy,
                @NonNull String backupLabel,
                @NonNull String restoreLabel,
                @Nullable String pendingRecoveryKey,
                @Nullable String snackbarEvent
        ) {
            this.busy = busy;
            this.backupLabel = backupLabel;
            this.restoreLabel = restoreLabel;
            this.pendingRecoveryKey = pendingRecoveryKey;
            this.snackbarEvent = snackbarEvent;
        }

        public static UiState initial() {
            return new UiState(false, "Back up now", "Restore", null, null);
        }
    }

    private final MutableLiveData<UiState> uiState = new MutableLiveData<>(UiState.initial());
    private boolean cleared = false;

    @NonNull
    public LiveData<UiState> getUiState() {
        return uiState;
    }

    @NonNull
    public UiState current() {
        UiState s = uiState.getValue();
        return s != null ? s : UiState.initial();
    }

    public boolean isBusy() {
        return current().busy;
    }

    public void setBusy(boolean busy, @NonNull String backupLabel, @NonNull String restoreLabel) {
        if (cleared) return;
        UiState c = current();
        uiState.setValue(new UiState(busy, backupLabel, restoreLabel, c.pendingRecoveryKey, c.snackbarEvent));
    }

    public void consumeSnackbar() {
        if (cleared) return;
        UiState c = current();
        if (c.snackbarEvent == null) return;
        uiState.setValue(new UiState(c.busy, c.backupLabel, c.restoreLabel, c.pendingRecoveryKey, null));
    }

    public void acknowledgeRecoveryKey() {
        if (cleared) return;
        UiState c = current();
        if (c.pendingRecoveryKey == null) return;
        uiState.setValue(new UiState(c.busy, c.backupLabel, c.restoreLabel, null, c.snackbarEvent));
    }

    public void setPassphrase(@NonNull NagareBridge bridge, @NonNull String passphrase) {
        UiState c = current();
        if (c.busy || cleared) return;
        uiState.setValue(new UiState(true, "Locking...", "Restore", null, null));
        bridge.setCloudPassphrase(
                passphrase,
                recoveryKey -> {
                    if (cleared) return;
                    uiState.setValue(new UiState(false, "Back up now", "Restore", recoveryKey, null));
                },
                err -> {
                    if (cleared) return;
                    uiState.setValue(new UiState(false, "Back up now", "Restore", null, err));
                }
        );
    }

    public void fetchCachedRecoveryKey(@NonNull NagareBridge bridge) {
        UiState c = current();
        if (c.busy || cleared) return;
        uiState.setValue(new UiState(true, "Back up now", "Restore", null, null));
        bridge.getCachedRecoveryKey(
                recoveryKey -> {
                    if (cleared) return;
                    uiState.setValue(new UiState(false, "Back up now", "Restore", recoveryKey, null));
                },
                err -> {
                    if (cleared) return;
                    uiState.setValue(new UiState(false, "Back up now", "Restore", null, err));
                }
        );
    }

    @Override
    protected void onCleared() {
        cleared = true;
        uiState.setValue(UiState.initial());
        super.onCleared();
    }
}
