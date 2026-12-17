package pk.nagare.app.feature.settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import java.util.List;

import pk.nagare.app.bridge.NagareBridge;

/**
 * Pure Java ViewModel retaining in-flight setup probe/derivation state, user mode selection,
 * status/warning banners, and any unacknowledged 256-bit Recovery Key across Activity
 * configuration changes (rotation, dark-mode toggle, font scale, multi-window).
 */
public final class CloudSetupWizardViewModel extends ViewModel {

    public static final class UiState {
        public final boolean busy;
        @NonNull
        public final String r2ButtonLabel;
        @NonNull
        public final String workerButtonLabel;
        @NonNull
        public final String passButtonLabel;
        @Nullable
        public final String statusMessage;
        @Nullable
        public final String warningMessage;
        @Nullable
        public final String pendingRecoveryKey;
        @Nullable
        public final Boolean selectedDirectR2;
        @Nullable
        public final String snackbarEvent;
        public final boolean clearR2SecretsEvent;
        public final boolean clearWorkerSecretsEvent;

        public UiState(
                boolean busy,
                @NonNull String r2ButtonLabel,
                @NonNull String workerButtonLabel,
                @NonNull String passButtonLabel,
                @Nullable String statusMessage,
                @Nullable String warningMessage,
                @Nullable String pendingRecoveryKey,
                @Nullable Boolean selectedDirectR2,
                @Nullable String snackbarEvent,
                boolean clearR2SecretsEvent,
                boolean clearWorkerSecretsEvent
        ) {
            this.busy = busy;
            this.r2ButtonLabel = r2ButtonLabel;
            this.workerButtonLabel = workerButtonLabel;
            this.passButtonLabel = passButtonLabel;
            this.statusMessage = statusMessage;
            this.warningMessage = warningMessage;
            this.pendingRecoveryKey = pendingRecoveryKey;
            this.selectedDirectR2 = selectedDirectR2;
            this.snackbarEvent = snackbarEvent;
            this.clearR2SecretsEvent = clearR2SecretsEvent;
            this.clearWorkerSecretsEvent = clearWorkerSecretsEvent;
        }

        public static UiState initial() {
            return new UiState(
                    false,
                    "Connect storage",
                    "Connect server",
                    "Save password",
                    null,
                    null,
                    null,
                    null,
                    null,
                    false,
                    false
            );
        }
    }

    private final MutableLiveData<UiState> uiState = new MutableLiveData<>(UiState.initial());
    private boolean cleared = false;

    @NonNull
    public LiveData<UiState> getUiState() {
        return uiState;
    }

    @NonNull
    private UiState current() {
        UiState s = uiState.getValue();
        return s != null ? s : UiState.initial();
    }

    public boolean isBusy() {
        return current().busy;
    }

    public void setSelectedDirectR2(boolean isDirectR2) {
        UiState c = current();
        if (c.selectedDirectR2 != null && c.selectedDirectR2 == isDirectR2) return;
        uiState.setValue(new UiState(
                c.busy,
                c.r2ButtonLabel,
                c.workerButtonLabel,
                c.passButtonLabel,
                c.statusMessage,
                c.warningMessage,
                c.pendingRecoveryKey,
                isDirectR2,
                c.snackbarEvent,
                c.clearR2SecretsEvent,
                c.clearWorkerSecretsEvent
        ));
    }

    public void initDefaultModeIfUnset(boolean isDirectR2) {
        UiState c = current();
        if (c.selectedDirectR2 == null) {
            setSelectedDirectR2(isDirectR2);
        }
    }

    public void consumeOneShotEvents() {
        UiState c = current();
        if (c.snackbarEvent == null && !c.clearR2SecretsEvent && !c.clearWorkerSecretsEvent) return;
        uiState.setValue(new UiState(
                c.busy,
                c.r2ButtonLabel,
                c.workerButtonLabel,
                c.passButtonLabel,
                c.statusMessage,
                c.warningMessage,
                c.pendingRecoveryKey,
                c.selectedDirectR2,
                null,
                false,
                false
        ));
    }

    public void acknowledgeRecoveryKey() {
        UiState c = current();
        if (c.pendingRecoveryKey == null) return;
        uiState.setValue(new UiState(
                c.busy,
                c.r2ButtonLabel,
                c.workerButtonLabel,
                c.passButtonLabel,
                c.statusMessage,
                c.warningMessage,
                null,
                c.selectedDirectR2,
                c.snackbarEvent,
                c.clearR2SecretsEvent,
                c.clearWorkerSecretsEvent
        ));
    }

    public void verifyAndConnectR2(
            @NonNull NagareBridge bridge,
            @NonNull String endpoint,
            @NonNull String bucket,
            @NonNull String accessKeyId,
            @NonNull String secretKey
    ) {
        UiState c = current();
        if (c.busy) return;
        uiState.setValue(new UiState(
                true,
                "Checking connection...",
                "Connect server",
                "Save password",
                null,
                null,
                c.pendingRecoveryKey,
                true,
                null,
                false,
                false
        ));

        bridge.saveDirectR2AndVerify(
                endpoint,
                bucket,
                accessKeyId,
                secretKey,
                probe -> {
                    if (cleared) return;
                    UiState cur = current();
                    int count = probe.getUsage().getSnapshots().getCommitted();
                    String status = "Connected to '" + bucket + "' (" + count
                            + (count == 1 ? " backup found)." : " backups found).");
                    List<String> warnings = probe.getWarnings();
                    String warn = warnings.isEmpty() ? null : "Notice: " + String.join("\n", warnings);
                    uiState.setValue(new UiState(
                            false,
                            "Connect storage",
                            "Connect server",
                            "Save password",
                            status,
                            warn,
                            cur.pendingRecoveryKey,
                            cur.selectedDirectR2,
                            "Cloud storage connected",
                            true,
                            false
                    ));
                },
                err -> {
                    if (cleared) return;
                    UiState cur = current();
                    uiState.setValue(new UiState(
                            false,
                            "Connect storage",
                            "Connect server",
                            "Save password",
                            null,
                            err,
                            cur.pendingRecoveryKey,
                            cur.selectedDirectR2,
                            err,
                            false,
                            false
                    ));
                }
        );
    }

    public void verifyAndConnectWorker(
            @NonNull NagareBridge bridge,
            @NonNull String workerUrl,
            @NonNull String token
    ) {
        UiState c = current();
        if (c.busy) return;
        uiState.setValue(new UiState(
                true,
                "Connect storage",
                "Checking server...",
                "Save password",
                null,
                null,
                c.pendingRecoveryKey,
                false,
                null,
                false,
                false
        ));

        bridge.saveCloudEndpointAndTest(
                workerUrl,
                token,
                usage -> {
                    if (cleared) return;
                    UiState cur = current();
                    int count = usage.getSnapshots().getCommitted();
                    String status = "Connected to your backup server (" + count
                            + (count == 1 ? " backup stored)." : " backups stored).");
                    uiState.setValue(new UiState(
                            false,
                            "Connect storage",
                            "Connect server",
                            "Save password",
                            status,
                            null,
                            cur.pendingRecoveryKey,
                            cur.selectedDirectR2,
                            "Backup server connected",
                            false,
                            true
                    ));
                },
                err -> {
                    if (cleared) return;
                    UiState cur = current();
                    uiState.setValue(new UiState(
                            false,
                            "Connect storage",
                            "Connect server",
                            "Save password",
                            null,
                            err,
                            cur.pendingRecoveryKey,
                            cur.selectedDirectR2,
                            err,
                            false,
                            false
                    ));
                }
        );
    }

    public void deriveAndSavePassphrase(@NonNull NagareBridge bridge, @NonNull String passphrase) {
        UiState c = current();
        if (c.busy) return;
        uiState.setValue(new UiState(
                true,
                "Connect storage",
                "Connect server",
                "Saving password...",
                c.statusMessage,
                c.warningMessage,
                null,
                c.selectedDirectR2,
                null,
                false,
                false
        ));

        bridge.setCloudPassphrase(
                passphrase,
                recoveryKey -> {
                    if (cleared) return;
                    UiState cur = current();
                    uiState.setValue(new UiState(
                            false,
                            "Connect storage",
                            "Connect server",
                            "Save password",
                            cur.statusMessage,
                            cur.warningMessage,
                            recoveryKey,
                            cur.selectedDirectR2,
                            null,
                            false,
                            false
                    ));
                },
                err -> {
                    if (cleared) return;
                    UiState cur = current();
                    uiState.setValue(new UiState(
                            false,
                            "Connect storage",
                            "Connect server",
                            "Save password",
                            cur.statusMessage,
                            cur.warningMessage,
                            null,
                            cur.selectedDirectR2,
                            err,
                            false,
                            false
                    ));
                }
        );
    }

    @Override
    protected void onCleared() {
        cleared = true;
        // Clear any pending unacknowledged recovery key from memory when wizard exits
        uiState.setValue(UiState.initial());
        super.onCleared();
    }
}
