package pk.nagare.app.feature.settings;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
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

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import pk.nagare.app.R;
import pk.nagare.app.app.NagareApplication;
import pk.nagare.app.bridge.NagareBridge;
import pk.nagare.app.data.CloudBackupConfig;
import pk.nagare.app.data.ThemeMode;
import pk.nagare.app.databinding.ActivitySettingsBinding;
import pk.nagare.app.platform.cloud.CloudBackupMetadata;
import pk.nagare.app.platform.cloud.CloudBackupRunOutcome;
import pk.nagare.app.platform.cloud.CloudRestoreFetchOutcome;
import pk.nagare.app.platform.cloud.CloudUsageResponse;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.model.NumberGroupingStyle;

public final class SettingsActivity extends AppCompatActivity {

    private static final DateTimeFormatter BACKUP_DATE_FMT =
            DateTimeFormatter.ofPattern("dd MMM yyyy · hh:mm a", Locale.US).withZone(ZoneId.of("Asia/Karachi"));

    private ActivitySettingsBinding binding;
    private NagareBridge bridge;
    private boolean bindingPrefs = false;
    private boolean bindingCloud = false;
    private boolean backupBusy = false;
    private boolean cloudBusy = false;
    private CloudBackupConfig currentCloudConfig = new CloudBackupConfig();
    @Nullable
    private String lastRenderedVaultIdentity = null;
    @Nullable
    private AlertDialog activeDialog = null;

    private final ActivityResultLauncher<String[]> restoreLauncher = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(),
            this::handleSelectedBackupUri
    );

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        NagareUiUtils.configureSystemBars(this);
        binding = ActivitySettingsBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        ViewCompat.setOnApplyWindowInsetsListener(binding.settingsRoot, (v, insets) -> {
            Insets sys = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(0, sys.top, 0, sys.bottom);
            return insets;
        });

        bridge = ((NagareApplication) getApplication()).getAppContainer().getBridge();
        binding.toolbarSettings.setNavigationOnClickListener(v -> finish());

        bridge.observePreferences().observe(this, prefs -> {
            if (prefs == null || !isUiAlive()) return;
            bindingPrefs = true;
            if (prefs.getThemeMode() == ThemeMode.LIGHT) binding.toggleTheme.check(R.id.btnThemeLight);
            else if (prefs.getThemeMode() == ThemeMode.SYSTEM) binding.toggleTheme.check(R.id.btnThemeSystem);
            else binding.toggleTheme.check(R.id.btnThemeDark);

            binding.toggleGrouping.check(
                    prefs.getGroupingStyle() == NumberGroupingStyle.SOUTH_ASIAN ? R.id.btnGroupSouthAsian : R.id.btnGroupStd
            );
            binding.switchPrivacyLaunch.setChecked(prefs.getPrivacyOnLaunch());
            binding.switchZeroDecimals.setChecked(prefs.getShowZeroDecimalsOnSummary());
            bindingPrefs = false;
        });

        bridge.observeSyncOutboxCount().observe(this, count -> {
            if (!isUiAlive()) return;
            int outboxCount = count != null ? count : 0;
            binding.tvOutboxSubtitle.setText(
                    "Sync outbox: " + outboxCount + (outboxCount == 1 ? " queued mutation" : " queued mutations")
                            + " (Phase 2B multi-device seam)"
            );
        });

        bridge.observeCloudBackupConfig().observe(this, cfg -> {
            if (cfg == null || !isUiAlive()) return;
            currentCloudConfig = cfg;
            renderCloudConfig(cfg);
        });

        binding.toggleTheme.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked || bindingPrefs || backupBusy || cloudBusy) return;
            ThemeMode mode = id == R.id.btnThemeLight ? ThemeMode.LIGHT
                    : (id == R.id.btnThemeSystem ? ThemeMode.SYSTEM : ThemeMode.DARK);
            bridge.setThemeMode(mode);
            NagareApplication.saveBootThemeMode(this, mode);
        });

        binding.toggleGrouping.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked || bindingPrefs) return;
            bridge.setGroupingStyle(id == R.id.btnGroupSouthAsian
                    ? NumberGroupingStyle.SOUTH_ASIAN
                    : NumberGroupingStyle.STANDARD);
        });

        binding.switchPrivacyLaunch.setOnCheckedChangeListener((btn, isChecked) -> {
            if (bindingPrefs) return;
            bridge.setPrivacyOnLaunch(isChecked);
            NagareApplication.saveBootPrivacyOnLaunch(this, isChecked);
        });

        binding.switchZeroDecimals.setOnCheckedChangeListener((btn, isChecked) -> {
            if (bindingPrefs) return;
            bridge.setShowZeroDecimalsOnSummary(isChecked);
        });

        binding.btnExportJson.setOnClickListener(v -> {
            if (backupBusy || cloudBusy) return;
            setBackupBusy(true, "Exporting...", "Restore JSON");
            bridge.exportBackupJson(
                    this,
                    count -> {
                        setBackupBusy(false, "Export JSON", "Restore JSON");
                        showMsg("Exported backup (" + count + " transactions)");
                    },
                    err -> {
                        setBackupBusy(false, "Export JSON", "Restore JSON");
                        showMsg(err);
                    }
            );
        });

        binding.btnRestoreJson.setOnClickListener(v -> {
            if (backupBusy || cloudBusy) return;
            restoreLauncher.launch(new String[]{"application/json", "text/plain", "*/*"});
        });

        // Cloud Backup (Cloudflare Zero-Knowledge — Direct BYO R2 or Self-Hosted Worker)
        binding.btnCloudEndpoint.setOnClickListener(v -> {
            if (!cloudBusy && !backupBusy && isUiAlive()) {
                startActivity(new Intent(this, CloudSetupWizardActivity.class));
            }
        });
        binding.btnCloudPassphrase.setOnClickListener(v -> {
            if (!cloudBusy && !backupBusy) showSetPassphraseDialog();
        });
        binding.btnCloudBackupNow.setOnClickListener(v -> handleCloudBackupNow());
        binding.btnCloudRestore.setOnClickListener(v -> handleCloudRestoreList());
        binding.btnCloudUsage.setOnClickListener(v -> handleFetchCloudUsage(true));
        binding.btnCloudRecoveryKey.setOnClickListener(v -> handleViewRecoveryKey());
        binding.btnCloudDisconnect.setOnClickListener(v -> {
            if (!cloudBusy && !backupBusy) showDisconnectConfirmDialog();
        });

        binding.switchCloudAutoBackup.setOnCheckedChangeListener((btn, isChecked) -> {
            if (bindingCloud) return;
            if (cloudBusy || backupBusy) {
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
                        ? "Re-enter your Sync Passphrase before enabling auto-backup"
                        : "Connect your Cloud Vault and set a Sync Passphrase first");
                return;
            }
            boolean wifiOnly = binding.switchCloudWifiOnly.isChecked();
            bridge.setCloudAutoBackup(
                    isChecked,
                    wifiOnly,
                    u -> showMsg(isChecked ? "Auto-backup enabled (daily + 60m debounce)" : "Auto-backup disabled"),
                    err -> {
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
            if (cloudBusy || backupBusy) {
                bindingCloud = true;
                binding.switchCloudWifiOnly.setChecked(!isChecked);
                bindingCloud = false;
                return;
            }
            boolean autoEnabled = binding.switchCloudAutoBackup.isChecked();
            bridge.setCloudAutoBackup(
                    autoEnabled,
                    isChecked,
                    u -> showMsg(isChecked ? "Cloud backups restricted to Wi-Fi / unmetered" : "Cloud backups allowed on mobile data"),
                    err -> {
                        if (isUiAlive()) {
                            bindingCloud = true;
                            binding.switchCloudWifiOnly.setChecked(!isChecked);
                            bindingCloud = false;
                        }
                        showMsg(err);
                    }
            );
        });

        binding.cardVoiceFuture.setOnClickListener(v -> {
            if (!isUiAlive()) return;
            AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                    .setTitle("Zero-Touch Voice Entry — Phase 3")
                    .setMessage("Voice capture is reserved for Phase 3. The VoiceCapturePort and pending_voice_jobs seams are ready so offline voice logging can plug in cleanly later.")
                    .setPositiveButton("Got it", null)
                    .create();
            showTrackedDialog(dialog, false, null);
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
        binding = null;
        super.onDestroy();
    }

    private boolean isUiAlive() {
        return !isFinishing() && !isDestroyed() && binding != null;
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
            badgeText = "Re-enter Key";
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
            badgeText = "Set Passphrase";
            badgeBg = R.color.nagare_attention_container;
            badgeFg = R.color.nagare_attention;
        } else {
            badgeText = "Not Set Up";
            badgeBg = R.color.nagare_transfer_container;
            badgeFg = R.color.nagare_transfer;
        }

        binding.tvCloudStatusBadge.setText(badgeText);
        binding.tvCloudStatusBadge.setBackgroundTintList(
                ColorStateList.valueOf(ContextCompat.getColor(this, badgeBg)));
        binding.tvCloudStatusBadge.setTextColor(ContextCompat.getColor(this, badgeFg));

        StringBuilder sub = new StringBuilder();
        if (!cfg.isEndpointConfigured()) {
            sub.append("Zero-knowledge AES-256-GCM encryption on device before upload to your private Cloudflare R2 vault.");
        } else {
            sub.append(cfg.getActiveTargetDisplay());
            if (cfg.getLastBackupEpochMs() != null) {
                sub.append("\nLast backup: ")
                        .append(BACKUP_DATE_FMT.format(Instant.ofEpochMilli(cfg.getLastBackupEpochMs())));
                if (cfg.getLastBackupTxnCount() != null) {
                    sub.append(" · ").append(cfg.getLastBackupTxnCount()).append(" txns");
                }
                if (cfg.getLastBackupSizeBytes() != null) {
                    sub.append(" · ").append(formatBytes(cfg.getLastBackupSizeBytes()));
                }
            } else if (!cfg.getHasCachedMasterKey()) {
                sub.append("\nConnected. Set a Sync Passphrase to enable encrypted backups.");
            } else {
                sub.append("\nEncrypted vault ready · No backup uploaded yet.");
            }
        }
        binding.tvCloudStatusSubtitle.setText(sub.toString());

        String lastErr = cfg.getLastError();
        if (lastErr != null && !lastErr.isEmpty()) {
            binding.tvCloudError.setVisibility(View.VISIBLE);
            binding.tvCloudError.setText("Last notice: " + lastErr);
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
        binding.btnCloudEndpoint.setText(endpointReady ? "Change Vault" : "Connect Cloud");
        binding.btnCloudPassphrase.setText(cfg.getHasCachedMasterKey() ? "Rotate Key" : "Passphrase");

        updateInteractiveControls();
    }

    private void updateInteractiveControls() {
        if (!isUiAlive()) return;
        boolean idle = !cloudBusy && !backupBusy;
        boolean endpointReady = currentCloudConfig.isEndpointConfigured();
        boolean hasValidKey = currentCloudConfig.getHasCachedMasterKey() && !currentCloudConfig.getKeyNeedsReentry();
        boolean canBackup = idle && endpointReady && hasValidKey;
        boolean canRestoreOrUsage = idle && endpointReady;
        boolean canViewRecovery = idle && hasValidKey;

        binding.btnExportJson.setEnabled(idle);
        binding.btnRestoreJson.setEnabled(idle);
        binding.btnThemeDark.setEnabled(idle);
        binding.btnThemeLight.setEnabled(idle);
        binding.btnThemeSystem.setEnabled(idle);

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
        if (!isUiAlive()) return;
        int pad = dp(20);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, dp(12), pad, 0);

        TextView warn = new TextView(this);
        warn.setText("Zero-knowledge encryption: your passphrase NEVER leaves this phone. If forgotten without your Recovery Key, cloud backups cannot be decrypted. Rotating keys applies to new backups; older snapshots still use their previous passphrase.");
        warn.setTextColor(ContextCompat.getColor(this, R.color.nagare_attention));
        warn.setTextSize(12f);
        box.addView(warn);

        EditText etPass = new EditText(this);
        etPass.setHint("Sync Passphrase (min 8 chars)");
        hardenSecretInput(etPass);
        box.addView(etPass);

        EditText etConfirm = new EditText(this);
        etConfirm.setHint("Confirm Sync Passphrase");
        hardenSecretInput(etConfirm);
        box.addView(etConfirm);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(currentCloudConfig.getHasCachedMasterKey() ? "Rotate Sync Passphrase" : "Set Sync Passphrase")
                .setView(box)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Derive & Save Key", (d, w) -> {
                    String p1 = etPass.getText().toString();
                    String p2 = etConfirm.getText().toString();
                    clearEditTextSafely(etPass);
                    clearEditTextSafely(etConfirm);
                    if (p1.length() < 8) {
                        showMsg("Passphrase must be at least 8 characters");
                        return;
                    }
                    if (!p1.equals(p2)) {
                        showMsg("Passphrases do not match");
                        return;
                    }
                    setCloudBusy(true, "Deriving key...", "Cloud Restore");
                    bridge.setCloudPassphrase(
                            p1,
                            recoveryKey -> {
                                setCloudBusy(false, "Back Up Now", "Cloud Restore");
                                showRecoveryKeyDialog(recoveryKey);
                            },
                            err -> {
                                setCloudBusy(false, "Back Up Now", "Cloud Restore");
                                showMsg(err);
                            }
                    );
                })
                .create();
        showTrackedDialog(dialog, true, () -> {
            clearEditTextSafely(etPass);
            clearEditTextSafely(etConfirm);
        });
    }

    private void handleViewRecoveryKey() {
        if (cloudBusy || backupBusy || !isUiAlive()) return;
        setCloudBusy(true, "Back Up Now", "Cloud Restore");
        bridge.getCachedRecoveryKey(
                recoveryKey -> {
                    setCloudBusy(false, "Back Up Now", "Cloud Restore");
                    showRecoveryKeyDialog(recoveryKey);
                },
                err -> {
                    setCloudBusy(false, "Back Up Now", "Cloud Restore");
                    showMsg(err);
                }
        );
    }

    private void showRecoveryKeyDialog(@NonNull String recoveryKey) {
        if (!isUiAlive()) return;
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Save Your 256-Bit Recovery Key")
                .setMessage("Your encryption key is ready! Save this Recovery Key in a safe offline place (password manager or paper). It lets you restore cloud backups on a new phone even if you forget your passphrase:\n\n" + recoveryKey)
                .setCancelable(false)
                .setNeutralButton("Copy Key", null)
                .setPositiveButton("I Saved It", null)
                .create();
        showTrackedDialog(dialog, true, null);

        // Attach neutral button listener after show() so copying does NOT dismiss the dialog.
        Button copyBtn = dialog.getButton(DialogInterface.BUTTON_NEUTRAL);
        if (copyBtn != null) {
            copyBtn.setOnClickListener(v -> {
                if (!isUiAlive()) return;
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    ClipData clip = ClipData.newPlainText("Nagare Recovery Key", recoveryKey);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        PersistableBundle extras = new PersistableBundle();
                        extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
                        clip.getDescription().setExtras(extras);
                        cm.setPrimaryClip(clip);
                        Toast.makeText(this, "Recovery Key copied (marked sensitive)", Toast.LENGTH_SHORT).show();
                    } else {
                        cm.setPrimaryClip(clip);
                        Toast.makeText(this, "Recovery Key copied — clear clipboard after saving", Toast.LENGTH_LONG).show();
                    }
                }
            });
        }
    }

    private void handleCloudBackupNow() {
        if (cloudBusy || backupBusy) return;
        setCloudBusy(true, "Encrypting...", "Cloud Restore");
        bridge.backupToCloudNow(
                true,
                outcome -> {
                    setCloudBusy(false, "Back Up Now", "Cloud Restore");
                    if (outcome instanceof CloudBackupRunOutcome.Uploaded u) {
                        showMsg("Encrypted backup uploaded (" + u.getTxnCount() + " txns · " + formatBytes(u.getSizeBytes()) + ")");
                        handleFetchCloudUsage(false);
                    } else if (outcome instanceof CloudBackupRunOutcome.SkippedUnchanged) {
                        showMsg("Cloud backup already up to date (0 ops used)");
                    } else if (outcome instanceof CloudBackupRunOutcome.SkippedStaleGeneration) {
                        showMsg("Backup skipped because a restore completed concurrently");
                    } else if (outcome instanceof CloudBackupRunOutcome.NonRetryableFailure f) {
                        showMsg(f.getReason());
                    } else if (outcome instanceof CloudBackupRunOutcome.RetryableFailure f) {
                        showMsg(f.getReason());
                    }
                },
                err -> {
                    setCloudBusy(false, "Back Up Now", "Cloud Restore");
                    showMsg(err);
                }
        );
    }

    private void handleCloudRestoreList() {
        if (cloudBusy || backupBusy) return;
        setCloudBusy(true, "Back Up Now", "Loading...");
        bridge.listCloudBackups(
                backups -> {
                    setCloudBusy(false, "Back Up Now", "Cloud Restore");
                    if (!isUiAlive()) return;
                    if (backups.isEmpty()) {
                        showMsg("No encrypted backups found in Cloudflare R2");
                        return;
                    }
                    showCloudSnapshotPicker(backups);
                },
                err -> {
                    setCloudBusy(false, "Back Up Now", "Cloud Restore");
                    showMsg(err);
                }
        );
    }

    private void showCloudSnapshotPicker(@NonNull List<CloudBackupMetadata> backups) {
        if (!isUiAlive()) return;
        String[] labels = new String[backups.size()];
        for (int i = 0; i < backups.size(); i++) {
            CloudBackupMetadata b = backups.get(i);
            long ts = b.getCommittedAtEpochMs() != null ? b.getCommittedAtEpochMs() : b.getCreatedAtEpochMs();
            if (b.getCountsAvailable()) {
                labels[i] = BACKUP_DATE_FMT.format(Instant.ofEpochMilli(ts))
                        + "  (" + b.getTxnCount() + " txns · " + formatBytes(b.getSizeBytes()) + ")";
            } else {
                labels[i] = BACKUP_DATE_FMT.format(Instant.ofEpochMilli(ts))
                        + "  (" + formatBytes(b.getSizeBytes()) + " · encrypted)";
            }
        }
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Restore from Cloudflare Vault")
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
        if (!isUiAlive()) return;
        setCloudBusy(true, "Back Up Now", "Decrypting...");
        bridge.downloadAndDecryptCloudBackup(
                backup,
                explicitPassphrase,
                explicitRecoveryKey,
                outcome -> {
                    setCloudBusy(false, "Back Up Now", "Cloud Restore");
                    if (!isUiAlive()) return;
                    if (outcome instanceof CloudRestoreFetchOutcome.Ready r) {
                        confirmRestore(r.getPreview(), r.getBackupId(), true);
                    } else if (outcome instanceof CloudRestoreFetchOutcome.NeedsPassphrase np) {
                        promptPassphraseOrRecoveryKeyForRestore(backup, np.getReason());
                    } else if (outcome instanceof CloudRestoreFetchOutcome.Failed f) {
                        showMsg(f.getReason());
                    }
                },
                err -> {
                    setCloudBusy(false, "Back Up Now", "Cloud Restore");
                    showMsg(err);
                }
        );
    }

    private void promptPassphraseOrRecoveryKeyForRestore(
            @NonNull CloudBackupMetadata backup,
            @NonNull String reason
    ) {
        if (!isUiAlive()) return;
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
        etPass.setHint("Sync Passphrase (or leave blank to use Recovery Key)");
        hardenSecretInput(etPass);
        box.addView(etPass);

        EditText etRecovery = new EditText(this);
        etRecovery.setHint("Or 52-char Recovery Key (XXXX-XXXX-...)");
        hardenSecretInput(etRecovery);
        box.addView(etRecovery);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Decrypt Cloud Backup")
                .setView(box)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Decrypt", (d, w) -> {
                    String pass = etPass.getText().toString();
                    String rec = etRecovery.getText().toString().trim();
                    clearEditTextSafely(etPass);
                    clearEditTextSafely(etRecovery);
                    if (pass.isEmpty() && rec.isEmpty()) {
                        showMsg("Enter a passphrase or recovery key");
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
        if (cloudBusy || backupBusy || !isUiAlive()) return;
        if (notify) setCloudBusy(true, "Back Up Now", "Cloud Restore");
        bridge.fetchCloudUsage(
                usage -> {
                    if (notify) setCloudBusy(false, "Back Up Now", "Cloud Restore");
                    renderUsageStrip(usage);
                    if (notify) {
                        String label = "device_client_safeguard".equals(usage.getScope())
                                ? "Device 5% free-tier safeguard active ("
                                : "Worker 5% free-tier cap active (";
                        showMsg(label + usage.getSnapshots().getCommitted()
                                + "/" + usage.getSnapshots().getRetentionLimit() + " backups)");
                    }
                },
                err -> {
                    if (notify) {
                        setCloudBusy(false, "Back Up Now", "Cloud Restore");
                        showMsg(err);
                    }
                }
        );
    }

    private void renderUsageStrip(@NonNull CloudUsageResponse usage) {
        if (!isUiAlive()) return;
        binding.tvCloudQuotaStrip.setVisibility(View.VISIBLE);
        String prefix = "device_client_safeguard".equals(usage.getScope())
                ? "Device 5%% safeguard (%s · Nagare prefix): "
                : "Worker 5%% free-tier cap (%s): ";
        binding.tvCloudQuotaStrip.setText(String.format(
                Locale.US,
                prefix + "%d/%d backups · %s / %s · %d/%d writes",
                usage.getMonth(),
                usage.getSnapshots().getCommitted(),
                usage.getSnapshots().getRetentionLimit(),
                formatBytes(usage.getStorageBytes().getReserved()),
                formatBytes(usage.getStorageBytes().getCap()),
                usage.getClassA().getUsed(),
                usage.getClassA().getCap()
        ));
    }

    private void showDisconnectConfirmDialog() {
        if (!isUiAlive()) return;
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Disconnect Cloud Backup?")
                .setMessage("This removes your saved Cloudflare vault credentials and local key cache from this phone and pauses auto-backup. Existing encrypted backups in your Cloudflare R2 vault are not deleted.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Disconnect", (d, w) -> {
                    setCloudBusy(true, "Back Up Now", "Cloud Restore");
                    bridge.clearCloudConfig(
                            u -> {
                                setCloudBusy(false, "Back Up Now", "Cloud Restore");
                                if (isUiAlive()) {
                                    binding.tvCloudQuotaStrip.setVisibility(View.GONE);
                                }
                                showMsg("Cloud backup disconnected from this device");
                            },
                            err -> {
                                setCloudBusy(false, "Back Up Now", "Cloud Restore");
                                showMsg(err);
                            }
                    );
                })
                .create();
        showTrackedDialog(dialog, false, null);
    }

    private void handleSelectedBackupUri(@Nullable Uri uri) {
        if (uri == null || backupBusy || cloudBusy || !isUiAlive()) return;
        setBackupBusy(true, "Export JSON", "Checking...");
        bridge.parseBackupJson(
                this,
                uri,
                preview -> {
                    setBackupBusy(false, "Export JSON", "Restore JSON");
                    confirmRestore(preview, null, false);
                },
                err -> {
                    setBackupBusy(false, "Export JSON", "Restore JSON");
                    showMsg(err);
                }
        );
    }

    private void confirmRestore(
            @NonNull BackupPreview preview,
            @Nullable String cloudBackupId,
            boolean fromCloud
    ) {
        if (!isUiAlive()) return;
        long snapshotEpochMs = preview.getSnapshot().getExportedAtEpochMs();
        String dateLabel = BACKUP_DATE_FMT.format(Instant.ofEpochMilli(snapshotEpochMs));
        StringBuilder msg = new StringBuilder();
        Long latestExportedMs = currentCloudConfig.getLastBackupExportedAtEpochMs();
        String latestBackupId = currentCloudConfig.getLastBackupId();
        boolean isSameAsLatest = cloudBackupId != null && cloudBackupId.equals(latestBackupId);
        if (fromCloud && !isSameAsLatest && latestExportedMs != null && snapshotEpochMs < latestExportedMs) {
            msg.append("WARNING: This cloud snapshot is older than your most recent backup (")
                    .append(BACKUP_DATE_FMT.format(Instant.ofEpochMilli(latestExportedMs)))
                    .append("). Restoring it will roll back recent changes.\n\n");
        }
        msg.append("Backup date: ").append(dateLabel).append("\n\n")
                .append("Verified balanced snapshot with ").append(preview.getActiveAccountCount()).append(" accounts, ")
                .append(preview.getActiveTransactionCount()).append(" transactions, ")
                .append(preview.getPeopleCount()).append(" people, and ")
                .append(preview.getCustomRuleCount()).append(" custom SMS rules.\n\n")
                .append("Restoring will replace all local ledger data on this device.");

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(fromCloud ? "Restore Cloud Backup?" : "Restore Local Backup?")
                .setMessage(msg.toString())
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Restore", (d, w) -> {
                    if (fromCloud) {
                        setCloudBusy(true, "Back Up Now", "Restoring...");
                        bridge.restoreCloudBackupPreview(
                                preview,
                                u -> {
                                    setCloudBusy(false, "Back Up Now", "Cloud Restore");
                                    showMsg("Restored " + preview.getActiveTransactionCount() + " transactions from Cloudflare");
                                },
                                err -> {
                                    setCloudBusy(false, "Back Up Now", "Cloud Restore");
                                    showMsg(err);
                                }
                        );
                    } else {
                        setBackupBusy(true, "Export JSON", "Restoring...");
                        bridge.restoreBackupJson(
                                this,
                                preview.getSnapshot(),
                                u -> {
                                    setBackupBusy(false, "Export JSON", "Restore JSON");
                                    showMsg("Restored " + preview.getActiveTransactionCount() + " transactions");
                                },
                                err -> {
                                    setBackupBusy(false, "Export JSON", "Restore JSON");
                                    showMsg(err);
                                }
                        );
                    }
                })
                .create();
        showTrackedDialog(dialog, false, null);
    }

    private void setBackupBusy(boolean busy, @NonNull String exportLabel, @NonNull String restoreLabel) {
        backupBusy = busy;
        if (!isUiAlive()) return;
        binding.btnExportJson.setText(exportLabel);
        binding.btnRestoreJson.setText(restoreLabel);
        updateInteractiveControls();
    }

    private void setCloudBusy(boolean busy, @NonNull String backupLabel, @NonNull String restoreLabel) {
        cloudBusy = busy;
        if (!isUiAlive()) return;
        binding.btnCloudBackupNow.setText(backupLabel);
        binding.btnCloudRestore.setText(restoreLabel);
        updateInteractiveControls();
    }

    private void showMsg(@NonNull String msg) {
        if (!isUiAlive()) return;
        NagareUiUtils.showSnackbar(binding.settingsRoot, msg);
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
