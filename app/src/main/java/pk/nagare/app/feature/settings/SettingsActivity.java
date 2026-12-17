package pk.nagare.app.feature.settings;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import pk.nagare.app.BuildConfig;
import pk.nagare.app.R;
import pk.nagare.app.app.NagareApplication;
import pk.nagare.app.bridge.NagareBridge;
import pk.nagare.app.data.CloudBackupConfig;
import pk.nagare.app.data.ThemeMode;
import pk.nagare.app.databinding.ActivitySettingsBinding;
import pk.nagare.app.feature.capture.CaptureHubActivity;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.model.NumberGroupingStyle;

public final class SettingsActivity extends AppCompatActivity {

    private static final DateTimeFormatter BACKUP_DATE_FMT =
            DateTimeFormatter.ofPattern("dd MMM yyyy · hh:mm a", Locale.US).withZone(ZoneId.of("Asia/Karachi"));
    private static final DateTimeFormatter SHORT_DATE_FMT =
            DateTimeFormatter.ofPattern("dd MMM", Locale.US).withZone(ZoneId.of("Asia/Karachi"));

    private ActivitySettingsBinding binding;
    private NagareBridge bridge;
    private boolean bindingPrefs = false;
    private boolean backupBusy = false;
    @Nullable private AlertDialog activeDialog = null;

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
            Insets sys = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout()
            );
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        bridge = ((NagareApplication) getApplication()).getAppContainer().getBridge();
        binding.toolbarSettings.setNavigationOnClickListener(v -> finish());
        binding.tvAboutVersion.setText(
                "Nagare " + BuildConfig.VERSION_NAME + (BuildConfig.AUTO_CAPTURE_ENABLED ? " (Auto-SMS)" : "")
        );
        if (!BuildConfig.AUTO_CAPTURE_ENABLED) {
            binding.tvBackupFileDesc.setText(
                    "Save a copy of your accounts, entries, people, and bills to your phone, or restore from a saved file."
            );
            binding.tvSettingsAutoLoggingHeader.setVisibility(View.GONE);
            binding.cardMessagesRow.setVisibility(View.GONE);
        }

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

        bridge.observeCloudBackupConfig().observe(this, cfg -> {
            if (cfg == null || !isUiAlive()) return;
            binding.tvCloudRowSummary.setText(formatCloudSummary(cfg));
        });

        binding.toggleTheme.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked || bindingPrefs || backupBusy) return;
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
            if (backupBusy) return;
            setBackupBusy(true, "Saving...", "Restore file");
            bridge.exportBackupJson(
                    this,
                    count -> {
                        setBackupBusy(false, "Save backup", "Restore file");
                        showMsg("Saved backup (" + count + " entries)");
                    },
                    err -> {
                        setBackupBusy(false, "Save backup", "Restore file");
                        showMsg(err);
                    }
            );
        });

        binding.btnRestoreJson.setOnClickListener(v -> {
            if (backupBusy) return;
            restoreLauncher.launch(new String[]{"application/json", "text/plain", "*/*"});
        });

        binding.cardCloudBackupRow.setOnClickListener(v -> {
            if (!backupBusy && isUiAlive()) {
                startActivity(new Intent(this, CloudBackupActivity.class));
            }
        });

        binding.cardMessagesRow.setOnClickListener(v -> {
            if (BuildConfig.AUTO_CAPTURE_ENABLED && !backupBusy && isUiAlive()) {
                startActivity(new Intent(this, CaptureHubActivity.class));
            }
        });
    }

    @NonNull
    private String formatCloudSummary(@NonNull CloudBackupConfig cfg) {
        if (cfg.getKeyNeedsReentry()) {
            return "Paused · Enter backup password";
        }
        if (cfg.isReadyForAutoBackup()) {
            if (cfg.getLastBackupEpochMs() != null) {
                return "On · Last backup " + SHORT_DATE_FMT.format(Instant.ofEpochMilli(cfg.getLastBackupEpochMs()));
            }
            return "On · Automatic backups enabled";
        }
        if (cfg.isEndpointConfigured() && cfg.getHasCachedMasterKey()) {
            if (cfg.getLastBackupEpochMs() != null) {
                return "Ready · Last backup " + SHORT_DATE_FMT.format(Instant.ofEpochMilli(cfg.getLastBackupEpochMs()));
            }
            return "Ready · Tap to back up";
        }
        if (cfg.isEndpointConfigured()) {
            return "Almost ready · Set a backup password";
        }
        return "Off · Tap to set up";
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

    private void showTrackedDialog(@NonNull AlertDialog dialog) {
        if (!isUiAlive()) return;
        if (activeDialog != null && activeDialog.isShowing()) {
            activeDialog.dismiss();
        }
        activeDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (activeDialog == dialog) {
                activeDialog = null;
            }
        });
        dialog.show();
    }

    private void handleSelectedBackupUri(@Nullable Uri uri) {
        if (uri == null || backupBusy || !isUiAlive()) return;
        setBackupBusy(true, "Save backup", "Checking...");
        bridge.parseBackupJson(
                getApplicationContext(),
                uri,
                preview -> {
                    setBackupBusy(false, "Save backup", "Restore file");
                    confirmRestore(preview);
                },
                err -> {
                    setBackupBusy(false, "Save backup", "Restore file");
                    showMsg(err);
                }
        );
    }

    private void confirmRestore(@NonNull BackupPreview preview) {
        if (!isUiAlive() || backupBusy) return;
        long snapshotEpochMs = preview.getSnapshot().getExportedAtEpochMs();
        String dateLabel = BACKUP_DATE_FMT.format(Instant.ofEpochMilli(snapshotEpochMs));
        StringBuilder msg = new StringBuilder();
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
                .setTitle("Restore Backup File?")
                .setMessage(msg.toString())
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Restore", (d, w) -> {
                    if (backupBusy || !isUiAlive()) return;
                    setBackupBusy(true, "Save backup", "Restoring...");
                    bridge.restoreBackupJson(
                            getApplicationContext(),
                            preview.getSnapshot(),
                            u -> {
                                setBackupBusy(false, "Save backup", "Restore file");
                                showMsg("Restored " + preview.getActiveTransactionCount() + " entries");
                            },
                            err -> {
                                setBackupBusy(false, "Save backup", "Restore file");
                                showMsg(err);
                            }
                    );
                })
                .create();
        showTrackedDialog(dialog);
    }

    private void setBackupBusy(boolean busy, @NonNull String exportLabel, @NonNull String restoreLabel) {
        backupBusy = busy;
        if (!isUiAlive()) return;
        binding.btnExportJson.setText(exportLabel);
        binding.btnRestoreJson.setText(restoreLabel);
        boolean idle = !backupBusy;
        binding.btnExportJson.setEnabled(idle);
        binding.btnRestoreJson.setEnabled(idle);
        binding.btnThemeDark.setEnabled(idle);
        binding.btnThemeLight.setEnabled(idle);
        binding.btnThemeSystem.setEnabled(idle);
        binding.cardCloudBackupRow.setEnabled(idle);
        binding.cardMessagesRow.setEnabled(idle);
    }

    private void showMsg(@NonNull String msg) {
        if (!isUiAlive()) return;
        NagareUiUtils.showSnackbar(binding.settingsRoot, msg);
    }
}
