package pk.nagare.app.feature.settings;

import android.net.Uri;
import android.os.Bundle;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import pk.nagare.app.R;
import pk.nagare.app.app.NagareApplication;
import pk.nagare.app.bridge.NagareBridge;
import pk.nagare.app.data.ThemeMode;
import pk.nagare.app.databinding.ActivitySettingsBinding;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.model.NumberGroupingStyle;

public final class SettingsActivity extends AppCompatActivity {

    private static final DateTimeFormatter BACKUP_DATE_FMT =
            DateTimeFormatter.ofPattern("dd MMM yyyy · hh:mm a", Locale.US).withZone(ZoneId.of("Asia/Karachi"));

    private ActivitySettingsBinding binding;
    private NagareBridge bridge;
    private boolean bindingPrefs = false;
    private boolean backupBusy = false;
    private int outboxCount = 0;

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
            if (prefs == null) return;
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
            outboxCount = count != null ? count : 0;
            binding.tvOutboxSubtitle.setText(
                    "Local-only · " + outboxCount + (outboxCount == 1 ? " queued mutation ready for sync" : " queued mutations ready for sync")
            );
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
            if (backupBusy) return;
            restoreLauncher.launch(new String[]{"application/json", "text/plain", "*/*"});
        });

        binding.cardCloudSync.setOnClickListener(v -> new MaterialAlertDialogBuilder(this)
                .setTitle("Cloud Sync — Phase 2 Ready")
                .setMessage("Nagare is 100% offline and local-only (" + outboxCount + " outbox mutations recorded). Every ledger write uses an extensible SyncGateway & persistent outbox seam so Cloudflare Workers/D1 or your own VPS can plug in cleanly later.")
                .setPositiveButton("Got it", null)
                .show());

        binding.cardVoiceFuture.setOnClickListener(v -> new MaterialAlertDialogBuilder(this)
                .setTitle("Zero-Touch Voice Entry — Phase 2 Ready")
                .setMessage("Voice capture is paused for Phase 1 while perfecting SMS parsing and ledger speed. The VoiceCapturePort and pending_voice_jobs seams are ready so offline voice logging can plug in cleanly later.")
                .setPositiveButton("Got it", null)
                .show());
    }

    private void handleSelectedBackupUri(@Nullable Uri uri) {
        if (uri == null || backupBusy) return;
        setBackupBusy(true, "Export JSON", "Checking...");
        bridge.parseBackupJson(
                this,
                uri,
                preview -> {
                    setBackupBusy(false, "Export JSON", "Restore JSON");
                    confirmRestore(preview);
                },
                err -> {
                    setBackupBusy(false, "Export JSON", "Restore JSON");
                    showMsg(err);
                }
        );
    }

    private void confirmRestore(@NonNull BackupPreview preview) {
        String dateLabel = BACKUP_DATE_FMT.format(Instant.ofEpochMilli(preview.getSnapshot().getExportedAtEpochMs()));
        String msg = "Backup date: " + dateLabel + "\n\n"
                + "Verified balanced snapshot with " + preview.getActiveAccountCount() + " accounts, "
                + preview.getActiveTransactionCount() + " transactions, "
                + preview.getPeopleCount() + " people, and "
                + preview.getCustomRuleCount() + " custom SMS rules.\n\n"
                + "Restoring will replace all local ledger data on this device.";

        new MaterialAlertDialogBuilder(this)
                .setTitle("Restore Local Backup?")
                .setMessage(msg)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Restore", (d, w) -> {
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
                })
                .show();
    }

    private void setBackupBusy(boolean busy, @NonNull String exportLabel, @NonNull String restoreLabel) {
        backupBusy = busy;
        if (isFinishing() || isDestroyed() || binding == null) return;
        binding.btnExportJson.setEnabled(!busy);
        binding.btnRestoreJson.setEnabled(!busy);
        binding.btnThemeDark.setEnabled(!busy);
        binding.btnThemeLight.setEnabled(!busy);
        binding.btnThemeSystem.setEnabled(!busy);
        binding.btnExportJson.setText(exportLabel);
        binding.btnRestoreJson.setText(restoreLabel);
    }

    private void showMsg(@NonNull String msg) {
        if (isFinishing() || isDestroyed() || binding == null) return;
        NagareUiUtils.showSnackbar(binding.settingsRoot, msg);
    }
}
