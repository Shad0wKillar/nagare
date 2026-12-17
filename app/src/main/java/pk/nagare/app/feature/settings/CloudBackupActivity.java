package pk.nagare.app.feature.settings;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.text.InputType;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import pk.nagare.app.BuildConfig;
import pk.nagare.app.R;
import pk.nagare.app.app.NagareApplication;
import pk.nagare.app.bridge.NagareBridge;
import pk.nagare.app.data.CloudBackupConfig;
import pk.nagare.app.databinding.ActivityCloudBackupBinding;
import pk.nagare.app.platform.cloud.CloudBackupMetadata;
import pk.nagare.app.platform.cloud.CloudBackupRunOutcome;
import pk.nagare.app.platform.cloud.CloudRestoreFetchOutcome;
import pk.nagare.app.platform.cloud.CloudUsageResponse;
import pk.nagare.app.ui.NagareUiUtils;

/**
 * Dedicated Cloud Backup screen extracted from Settings so main Settings stays clean and calm.
 */
public final class CloudBackupActivity extends AppCompatActivity {

    private static final DateTimeFormatter BACKUP_DATE_FMT =
            DateTimeFormatter.ofPattern("dd MMM yyyy · hh:mm a", Locale.US).withZone(ZoneId.of("Asia/Karachi"));

    private ActivityCloudBackupBinding binding;
    private NagareBridge bridge;
    private CloudBackupViewModel viewModel;
    private boolean bindingCloud = false;
    private CloudBackupConfig currentCloudConfig = new CloudBackupConfig();
    @Nullable private String lastRenderedVaultIdentity = null;
    @Nullable private AlertDialog activeDialog = null;
    @Nullable private String shownDialogRecoveryKey = null;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        NagareUiUtils.configureSystemBars(this);
        binding = ActivityCloudBackupBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        ViewCompat.setOnApplyWindowInsetsListener(binding.cloudBackupRoot, (v, insets) -> {
            Insets sys = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout()
            );
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        bridge = ((NagareApplication) getApplication()).getAppContainer().getBridge();
        viewModel = new ViewModelProvider(this).get(CloudBackupViewModel.class);
        binding.toolbarCloudBackup.setNavigationOnClickListener(v -> finish());

        viewModel.getUiState().observe(this, state -> {
            if (state == null || !isUiAlive()) return;
            binding.btnCloudBackupNow.setText(state.backupLabel);
            binding.btnCloudRestore.setText(state.restoreLabel);
            updateInteractiveControls();
            if (state.snackbarEvent != null) {
                showMsg(state.snackbarEvent);
                viewModel.consumeSnackbar();
            }
            if (state.pendingRecoveryKey != null) {
                if (activeDialog == null || !activeDialog.isShowing()
                        || !state.pendingRecoveryKey.equals(shownDialogRecoveryKey)) {
                    showRecoveryKeyDialog(state.pendingRecoveryKey);
                }
            }
        });

        bridge.observeCloudBackupConfig().observe(this, cfg -> {
            if (cfg == null || !isUiAlive()) return;
            currentCloudConfig = cfg;
            renderCloudConfig(cfg);
        });

        binding.btnCloudEndpoint.setOnClickListener(v -> {
            if (!isCloudBusy() && isUiAlive()) {
                startActivity(new Intent(this, CloudSetupWizardActivity.class));
            }
        });
        binding.btnCloudPassphrase.setOnClickListener(v -> {
            if (!isCloudBusy()) showSetPassphraseDialog();
        });
        binding.btnCloudBackupNow.setOnClickListener(v -> handleCloudBackupNow());
        binding.btnCloudRestore.setOnClickListener(v -> handleCloudRestoreList());
        binding.btnCloudUsage.setOnClickListener(v -> handleFetchCloudUsage(true));
        binding.btnCloudRecoveryKey.setOnClickListener(v -> {
            if (!isCloudBusy() && isUiAlive()) {
                viewModel.fetchCachedRecoveryKey(bridge);
            }
        });
        binding.btnCloudDisconnect.setOnClickListener(v -> {
            if (!isCloudBusy()) showDisconnectConfirmDialog();
        });

        binding.switchCloudAutoBackup.setOnCheckedChangeListener((btn, isChecked) -> {
            if (bindingCloud) return;
            if (isCloudBusy()) {
                bindingCloud = true;
                binding.switchCloudAutoBackup.setChecked(!isChecked);
                bindingCloud = false;
                return;
            }
            if (isChecked && (!currentCloudConfig.isEndpointConfigured()
                    || !currentCloudConfig.getHasCachedMasterKey()
                    || currentCloudConfig.getKeyNeedsReentry())) {
                bindingCloud = true;
                binding.switchCloudAutoBackup.setChecked(false);
                bindingCloud = false;
                showMsg(currentCloudConfig.getKeyNeedsReentry()
                        ? "Re-enter your backup password before turning on automatic backups"
                        : "Set up cloud storage and choose a backup password first");
                return;
            }
            boolean wifiOnly = binding.switchCloudWifiOnly.isChecked();
            setCloudBusy(true, "Back up now", "Restore");
            bridge.setCloudAutoBackup(
                    isChecked,
                    wifiOnly,
                    u -> {
                        setCloudBusy(false, "Back up now", "Restore");
                        showMsg(isChecked ? "Automatic cloud backups turned on" : "Automatic cloud backups turned off");
                    },
                    err -> {
                        setCloudBusy(false, "Back up now", "Restore");
                        if (isUiAlive()) {
                            bindingCloud = true;
                            binding.switchCloudAutoBackup.setChecked(!isChecked);
                            bindingCloud = false;
                        }
                        showMsg(err);
                    }
            );
        });

        binding.switchCloudWifiOnly.setOnCheckedChangeListener((btn, isChecked) -> {
            if (bindingCloud) return;
            if (isCloudBusy()) {
                bindingCloud = true;
                binding.switchCloudWifiOnly.setChecked(!isChecked);
                bindingCloud = false;
                return;
            }
            boolean autoEnabled = binding.switchCloudAutoBackup.isChecked();
            setCloudBusy(true, "Back up now", "Restore");
            bridge.setCloudAutoBackup(
                    autoEnabled,
                    isChecked,
                    u -> {
                        setCloudBusy(false, "Back up now", "Restore");
                        showMsg(isChecked ? "Cloud backups will only run on Wi-Fi" : "Cloud backups allowed on mobile data");
                    },
                    err -> {
                        setCloudBusy(false, "Back up now", "Restore");
                        if (isUiAlive()) {
                            bindingCloud = true;
                            binding.switchCloudWifiOnly.setChecked(!isChecked);
                            bindingCloud = false;
                        }
                        showMsg(err);
                    }
            );
        });
    }

    @Override
    protected void onDestroy() {
        if (activeDialog != null) {
            if (activeDialog.isShowing()) {
                activeDialog.dismiss();
            }
            activeDialog = null;
        }
        shownDialogRecoveryKey = null;
        binding = null;
        super.onDestroy();
    }

    private boolean isUiAlive() {
        return !isFinishing() && !isDestroyed() && binding != null;
    }

    private boolean isCloudBusy() {
        return viewModel != null && viewModel.isBusy();
    }

    private void showTrackedDialog(
            @NonNull AlertDialog dialog,
            boolean secureWindow,
            @Nullable Runnable onDismissCleanup
    ) {
        if (!isUiAlive()) return;
        if (activeDialog != null && activeDialog.isShowing()) {
            activeDialog.dismiss();
        }
        activeDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (activeDialog == dialog) {
                activeDialog = null;
                shownDialogRecoveryKey = null;
            }
            if (onDismissCleanup != null) {
                onDismissCleanup.run();
            }
        });
        if (secureWindow) {
            Window win = dialog.getWindow();
            if (win != null) {
                win.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            }
        }
        dialog.show();
    }

    private static void hardenSecretInput(@NonNull EditText editText) {
        editText.setSaveEnabled(false);
        editText.setInputType(
                InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_PASSWORD
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        );
        editText.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            editText.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        }
    }

    private static void clearEditTextSafely(@Nullable EditText editText) {
        if (editText != null && editText.getText() != null) {
            editText.getText().clear();
        }
    }

    private void renderCloudConfig(@NonNull CloudBackupConfig cfg) {
        if (!isUiAlive()) return;
        bindingCloud = true;
        binding.switchCloudAutoBackup.setChecked(cfg.getAutoBackupEnabled());
        binding.switchCloudWifiOnly.setChecked(cfg.getWifiOnly());
        bindingCloud = false;

        int badgeBg;
        int badgeFg;
        String badgeText;
        if (cfg.getKeyNeedsReentry()) {
            badgeText = "Enter password";
            badgeBg = R.color.nagare_attention_container;
            badgeFg = R.color.nagare_attention;
        } else if (cfg.isReadyForAutoBackup()) {
            badgeText = "Auto On";
            badgeBg = R.color.nagare_inflow_container;
            badgeFg = R.color.nagare_inflow;
        } else if (cfg.isEndpointConfigured() && cfg.getHasCachedMasterKey()) {
            badgeText = "Ready";
            badgeBg = R.color.nagare_primary_container;
            badgeFg = R.color.nagare_primary;
        } else if (cfg.isEndpointConfigured()) {
            badgeText = "Set password";
            badgeBg = R.color.nagare_attention_container;
            badgeFg = R.color.nagare_attention;
        } else {
            badgeText = "Off";
            badgeBg = R.color.nagare_transfer_container;
            badgeFg = R.color.nagare_transfer;
        }

        binding.tvCloudStatusBadge.setText(badgeText);
        binding.tvCloudStatusBadge.setBackgroundTintList(
                ColorStateList.valueOf(ContextCompat.getColor(this, badgeBg)));
        binding.tvCloudStatusBadge.setTextColor(ContextCompat.getColor(this, badgeFg));

        StringBuilder sub = new StringBuilder();
        if (!cfg.isEndpointConfigured()) {
            sub.append("Backups are locked with your password before they leave your phone. Connect your own private cloud storage to get started.");
        } else {
            sub.append("Connected to ").append(cfg.getActiveTargetDisplay());
            if (cfg.getLastBackupEpochMs() != null) {
                sub.append("\nLast backup: ")
                        .append(BACKUP_DATE_FMT.format(Instant.ofEpochMilli(cfg.getLastBackupEpochMs())));
                if (cfg.getLastBackupTxnCount() != null) {
                    sub.append(" · ").append(cfg.getLastBackupTxnCount()).append(" entries");
                }
                if (cfg.getLastBackupSizeBytes() != null) {
                    sub.append(" · ").append(formatBytes(cfg.getLastBackupSizeBytes()));
                }
            } else if (!cfg.getHasCachedMasterKey()) {
                sub.append("\nChoose a backup password to start backing up.");
            } else {
                sub.append("\nReady · No backup uploaded yet.");
            }
        }
        binding.tvCloudStatusSubtitle.setText(sub.toString());

        String lastErr = cfg.getLastError();
        if (lastErr != null && !lastErr.isEmpty()) {
            binding.tvCloudError.setVisibility(View.VISIBLE);
            String calmErr = (lastErr.contains("Exception") || lastErr.contains("HTTP ") || lastErr.contains("SQL") || lastErr.length() > 140)
                    ? "Couldn't reach your storage. Check your connection or keys."
                    : lastErr;
            binding.tvCloudError.setText("Last backup problem: " + calmErr);
        } else {
            binding.tvCloudError.setVisibility(View.GONE);
        }

        String vaultIdentity = cfg.getBackendMode().name() + "|" + cfg.getWorkerUrl()
                + "|" + cfg.getR2EndpointUrl() + "|" + cfg.getR2BucketName();
        if (!cfg.isEndpointConfigured()
                || (lastRenderedVaultIdentity != null && !lastRenderedVaultIdentity.equals(vaultIdentity))) {
            binding.tvCloudQuotaStrip.setVisibility(View.GONE);
        }
        lastRenderedVaultIdentity = vaultIdentity;

        boolean endpointReady = cfg.isEndpointConfigured();
        boolean hasKey = cfg.getHasCachedMasterKey() && !cfg.getKeyNeedsReentry();
        binding.btnCloudRecoveryKey.setVisibility(hasKey ? View.VISIBLE : View.GONE);
        binding.btnCloudDisconnect.setVisibility(endpointReady || cfg.getHasCachedMasterKey() ? View.VISIBLE : View.GONE);
        binding.btnCloudEndpoint.setText(endpointReady ? "Change storage" : "Set up storage");
        binding.btnCloudPassphrase.setText(cfg.getHasCachedMasterKey() ? "Change password" : "Backup password");

        updateInteractiveControls();
    }

    private void updateInteractiveControls() {
        if (!isUiAlive()) return;
        boolean idle = !isCloudBusy();
        boolean endpointReady = currentCloudConfig.isEndpointConfigured();
        boolean hasValidKey = currentCloudConfig.getHasCachedMasterKey() && !currentCloudConfig.getKeyNeedsReentry();
        boolean canBackup = idle && endpointReady && hasValidKey;
        boolean canRestoreOrUsage = idle && endpointReady;
        boolean canViewRecovery = idle && hasValidKey;

        binding.btnCloudEndpoint.setEnabled(idle);
        binding.btnCloudPassphrase.setEnabled(idle);
        binding.switchCloudAutoBackup.setEnabled(idle);
        binding.switchCloudWifiOnly.setEnabled(idle);

        binding.btnCloudBackupNow.setEnabled(canBackup);
        binding.btnCloudBackupNow.setAlpha(canBackup ? 1.0f : 0.42f);

        binding.btnCloudRestore.setEnabled(canRestoreOrUsage);
        binding.btnCloudRestore.setAlpha(canRestoreOrUsage ? 1.0f : 0.42f);

        binding.btnCloudUsage.setEnabled(canRestoreOrUsage);
        binding.btnCloudUsage.setAlpha(canRestoreOrUsage ? 1.0f : 0.42f);

        binding.btnCloudRecoveryKey.setEnabled(canViewRecovery);
        binding.btnCloudRecoveryKey.setAlpha(canViewRecovery ? 1.0f : 0.42f);

        binding.btnCloudDisconnect.setEnabled(idle);
        binding.btnCloudDisconnect.setAlpha(idle ? 1.0f : 0.42f);
    }

    private void showSetPassphraseDialog() {
        if (!isUiAlive() || isCloudBusy()) return;
        int pad = dp(20);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, dp(12), pad, 0);

        TextView warn = new TextView(this);
        warn.setText("Your backup password never leaves this phone. Save your recovery code in a safe place — without your password or recovery code, backups cannot be unlocked. Changing your password applies to new backups.");
        warn.setTextColor(ContextCompat.getColor(this, R.color.nagare_attention));
        warn.setTextSize(12f);
        box.addView(warn);

        EditText etPass = new EditText(this);
        etPass.setHint("Backup password (min 8 characters)");
        hardenSecretInput(etPass);
        box.addView(etPass);

        EditText etConfirm = new EditText(this);
        etConfirm.setHint("Confirm backup password");
        hardenSecretInput(etConfirm);
        box.addView(etConfirm);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(currentCloudConfig.getHasCachedMasterKey() ? "Change Backup Password" : "Set Backup Password")
                .setView(box)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save password", (d, w) -> {
                    String p1 = etPass.getText().toString();
                    String p2 = etConfirm.getText().toString();
                    clearEditTextSafely(etPass);
                    clearEditTextSafely(etConfirm);
                    if (isCloudBusy() || !isUiAlive()) return;
                    if (p1.length() < 8) {
                        showMsg("Password must be at least 8 characters");
                        return;
                    }
                    if (!p1.equals(p2)) {
                        showMsg("Passwords do not match");
                        return;
                    }
                    viewModel.setPassphrase(bridge, p1);
                })
                .create();
        showTrackedDialog(dialog, true, () -> {
            clearEditTextSafely(etPass);
            clearEditTextSafely(etConfirm);
        });
    }

    private void showRecoveryKeyDialog(@NonNull String recoveryKey) {
        if (!isUiAlive()) return;
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Save Your Recovery Code")
                .setMessage("Your backup password is set! Keep this recovery code somewhere safe (such as a password manager or paper). It lets you unlock your backups on a new phone even if you forget your password:\n\n" + recoveryKey)
                .setCancelable(false)
                .setNeutralButton("Copy code", null)
                .setPositiveButton("I Saved It", (d, w) -> viewModel.acknowledgeRecoveryKey())
                .create();
        shownDialogRecoveryKey = recoveryKey;
        showTrackedDialog(dialog, true, null);

        Button copyBtn = dialog.getButton(DialogInterface.BUTTON_NEUTRAL);
        if (copyBtn != null) {
            copyBtn.setOnClickListener(v -> {
                if (!isUiAlive()) return;
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    ClipData clip = ClipData.newPlainText("Nagare Recovery Code", recoveryKey);
                    PersistableBundle extras = new PersistableBundle();
                    extras.putBoolean(
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                                    ? ClipDescription.EXTRA_IS_SENSITIVE
                                    : "android.content.extra.IS_SENSITIVE",
                            true
                    );
                    clip.getDescription().setExtras(extras);
                    cm.setPrimaryClip(clip);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        Toast.makeText(this, "Recovery code copied", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(this, "Recovery code copied — clear clipboard after saving", Toast.LENGTH_LONG).show();
                    }
                }
            });
        }
    }

    private void handleCloudBackupNow() {
        if (isCloudBusy() || !isUiAlive()) return;
        setCloudBusy(true, "Backing up...", "Restore");
        bridge.backupToCloudNow(
                true,
                outcome -> {
                    setCloudBusy(false, "Back up now", "Restore");
                    if (outcome instanceof CloudBackupRunOutcome.Uploaded u) {
                        showMsg("Backup saved (" + u.getTxnCount() + " entries · " + formatBytes(u.getSizeBytes()) + ")");
                        handleFetchCloudUsage(false);
                    } else if (outcome instanceof CloudBackupRunOutcome.SkippedUnchanged) {
                        showMsg("Your cloud backup is already up to date");
                    } else if (outcome instanceof CloudBackupRunOutcome.SkippedStaleGeneration) {
                        showMsg("Backup skipped because a restore just finished");
                    } else if (outcome instanceof CloudBackupRunOutcome.NonRetryableFailure f) {
                        showMsg(f.getReason());
                    } else if (outcome instanceof CloudBackupRunOutcome.RetryableFailure f) {
                        showMsg(f.getReason());
                    }
                },
                err -> {
                    setCloudBusy(false, "Back up now", "Restore");
                    showMsg(err);
                }
        );
    }

    private void handleCloudRestoreList() {
        if (isCloudBusy() || !isUiAlive()) return;
        setCloudBusy(true, "Back up now", "Loading...");
        bridge.listCloudBackups(
                backups -> {
                    setCloudBusy(false, "Back up now", "Restore");
                    if (!isUiAlive()) return;
                    if (backups.isEmpty()) {
                        showMsg("No cloud backups found yet");
                        return;
                    }
                    showCloudSnapshotPicker(backups);
                },
                err -> {
                    setCloudBusy(false, "Back up now", "Restore");
                    showMsg(err);
                }
        );
    }

    private void showCloudSnapshotPicker(@NonNull List<CloudBackupMetadata> backups) {
        if (!isUiAlive() || isCloudBusy()) return;
        String[] labels = new String[backups.size()];
        for (int i = 0; i < backups.size(); i++) {
            CloudBackupMetadata b = backups.get(i);
            long ts = b.getCommittedAtEpochMs() != null ? b.getCommittedAtEpochMs() : b.getCreatedAtEpochMs();
            if (b.getCountsAvailable()) {
                labels[i] = BACKUP_DATE_FMT.format(Instant.ofEpochMilli(ts))
                        + "  (" + b.getTxnCount() + " entries · " + formatBytes(b.getSizeBytes()) + ")";
            } else {
                labels[i] = BACKUP_DATE_FMT.format(Instant.ofEpochMilli(ts))
                        + "  (" + formatBytes(b.getSizeBytes()) + ")";
            }
        }
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Choose a Cloud Backup")
                .setItems(labels, (d, which) -> downloadAndDecryptSnapshot(backups.get(which), null, null))
                .setNegativeButton("Cancel", null)
                .create();
        showTrackedDialog(dialog, false, null);
    }

    private void downloadAndDecryptSnapshot(
            @NonNull CloudBackupMetadata backup,
            @Nullable String explicitPassphrase,
            @Nullable String explicitRecoveryKey
    ) {
        if (!isUiAlive() || isCloudBusy()) return;
        setCloudBusy(true, "Back up now", "Unlocking...");
        bridge.downloadAndDecryptCloudBackup(
                backup,
                explicitPassphrase,
                explicitRecoveryKey,
                outcome -> {
                    setCloudBusy(false, "Back up now", "Restore");
                    if (!isUiAlive()) return;
                    if (outcome instanceof CloudRestoreFetchOutcome.Ready r) {
                        confirmRestore(r.getPreview(), r.getBackupId());
                    } else if (outcome instanceof CloudRestoreFetchOutcome.NeedsPassphrase np) {
                        promptPassphraseOrRecoveryKeyForRestore(backup, np.getReason());
                    } else if (outcome instanceof CloudRestoreFetchOutcome.Failed f) {
                        showMsg(f.getReason());
                    }
                },
                err -> {
                    setCloudBusy(false, "Back up now", "Restore");
                    showMsg(err);
                }
        );
    }

    private void promptPassphraseOrRecoveryKeyForRestore(
            @NonNull CloudBackupMetadata backup,
            @NonNull String reason
    ) {
        if (!isUiAlive() || isCloudBusy()) return;
        int pad = dp(20);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, dp(12), pad, 0);

        TextView msg = new TextView(this);
        msg.setText(reason);
        msg.setTextColor(ContextCompat.getColor(this, R.color.nagare_text_secondary));
        msg.setTextSize(12f);
        box.addView(msg);

        EditText etPass = new EditText(this);
        etPass.setHint("Backup password (or leave blank for recovery code)");
        hardenSecretInput(etPass);
        box.addView(etPass);

        EditText etRecovery = new EditText(this);
        etRecovery.setHint("Or Recovery code (XXXX-XXXX-...)");
        hardenSecretInput(etRecovery);
        box.addView(etRecovery);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Unlock Cloud Backup")
                .setView(box)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Unlock", (d, w) -> {
                    String pass = etPass.getText().toString();
                    String rec = etRecovery.getText().toString().trim();
                    clearEditTextSafely(etPass);
                    clearEditTextSafely(etRecovery);
                    if (isCloudBusy() || !isUiAlive()) return;
                    if (pass.isEmpty() && rec.isEmpty()) {
                        showMsg("Enter your backup password or recovery code");
                        return;
                    }
                    downloadAndDecryptSnapshot(backup, pass.isEmpty() ? null : pass, rec.isEmpty() ? null : rec);
                })
                .create();
        showTrackedDialog(dialog, true, () -> {
            clearEditTextSafely(etPass);
            clearEditTextSafely(etRecovery);
        });
    }

    private void handleFetchCloudUsage(boolean notify) {
        if (isCloudBusy() || !isUiAlive()) return;
        final String expectedVault = lastRenderedVaultIdentity;
        if (notify) setCloudBusy(true, "Back up now", "Restore");
        bridge.fetchCloudUsage(
                usage -> {
                    if (notify) setCloudBusy(false, "Back up now", "Restore");
                    if (!isUiAlive()) return;
                    if (!currentCloudConfig.isEndpointConfigured()
                            || !Objects.equals(expectedVault, lastRenderedVaultIdentity)) {
                        return;
                    }
                    renderUsageStrip(usage);
                    if (notify) {
                        showMsg(usage.getSnapshots().getCommitted()
                                + " of " + usage.getSnapshots().getRetentionLimit() + " backups kept ("
                                + formatBytes(usage.getStorageBytes().getReserved()) + " used)");
                    }
                },
                err -> {
                    if (notify) {
                        setCloudBusy(false, "Back up now", "Restore");
                        showMsg(err);
                    }
                }
        );
    }

    private void renderUsageStrip(@NonNull CloudUsageResponse usage) {
        if (!isUiAlive()) return;
        binding.tvCloudQuotaStrip.setVisibility(View.VISIBLE);
        binding.tvCloudQuotaStrip.setText(String.format(
                Locale.US,
                "Storage used: %s of %s · %d of %d backups kept",
                formatBytes(usage.getStorageBytes().getReserved()),
                formatBytes(usage.getStorageBytes().getCap()),
                usage.getSnapshots().getCommitted(),
                usage.getSnapshots().getRetentionLimit()
        ));
    }

    private void showDisconnectConfirmDialog() {
        if (!isUiAlive() || isCloudBusy()) return;
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Disconnect Cloud Backup?")
                .setMessage("This removes your cloud settings from this phone and pauses automatic backups. Existing backups in your cloud storage are not deleted.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Disconnect", (d, w) -> {
                    if (isCloudBusy() || !isUiAlive()) return;
                    setCloudBusy(true, "Back up now", "Restore");
                    bridge.clearCloudConfig(
                            u -> {
                                setCloudBusy(false, "Back up now", "Restore");
                                if (isUiAlive()) {
                                    binding.tvCloudQuotaStrip.setVisibility(View.GONE);
                                }
                                showMsg("Cloud backup disconnected from this phone");
                            },
                            err -> {
                                setCloudBusy(false, "Back up now", "Restore");
                                showMsg(err);
                            }
                    );
                })
                .create();
        showTrackedDialog(dialog, false, null);
    }

    private void confirmRestore(@NonNull BackupPreview preview, @Nullable String cloudBackupId) {
        if (!isUiAlive() || isCloudBusy()) return;
        long snapshotEpochMs = preview.getSnapshot().getExportedAtEpochMs();
        String dateLabel = BACKUP_DATE_FMT.format(Instant.ofEpochMilli(snapshotEpochMs));
        StringBuilder msg = new StringBuilder();
        Long latestExportedMs = currentCloudConfig.getLastBackupExportedAtEpochMs();
        String latestBackupId = currentCloudConfig.getLastBackupId();
        boolean isSameAsLatest = cloudBackupId != null && cloudBackupId.equals(latestBackupId);
        if (!isSameAsLatest && latestExportedMs != null && snapshotEpochMs < latestExportedMs) {
            msg.append("Note: This backup is older than your most recent backup (")
                    .append(BACKUP_DATE_FMT.format(Instant.ofEpochMilli(latestExportedMs)))
                    .append("). Restoring it will replace newer changes.\n\n");
        }
        msg.append("Backup date: ").append(dateLabel).append("\n\n")
                .append("Includes ").append(preview.getActiveAccountCount()).append(" accounts, ")
                .append(preview.getActiveTransactionCount()).append(" entries, ");
        if (BuildConfig.AUTO_CAPTURE_ENABLED || preview.getCustomRuleCount() > 0) {
            msg.append(preview.getPeopleCount()).append(" people, and ")
                    .append(preview.getCustomRuleCount()).append(" message rules.\n\n");
        } else {
            msg.append("and ").append(preview.getPeopleCount()).append(" people.\n\n");
        }
        msg.append("Restoring will replace all data currently on this phone.");

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Restore Cloud Backup?")
                .setMessage(msg.toString())
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Restore", (d, w) -> {
                    if (isCloudBusy() || !isUiAlive()) return;
                    setCloudBusy(true, "Back up now", "Restoring...");
                    bridge.restoreCloudBackupPreview(
                            preview,
                            u -> {
                                setCloudBusy(false, "Back up now", "Restore");
                                showMsg("Restored " + preview.getActiveTransactionCount() + " entries");
                            },
                            err -> {
                                setCloudBusy(false, "Back up now", "Restore");
                                showMsg(err);
                            }
                    );
                })
                .create();
        showTrackedDialog(dialog, false, null);
    }

    private void setCloudBusy(boolean busy, @NonNull String backupLabel, @NonNull String restoreLabel) {
        if (viewModel != null) {
            viewModel.setBusy(busy, backupLabel, restoreLabel);
        }
    }

    private void showMsg(@NonNull String msg) {
        if (!isUiAlive()) return;
        NagareUiUtils.showSnackbar(binding.cloudBackupRoot, msg);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @NonNull
    private static String formatBytes(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
