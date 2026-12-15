package pk.nagare.app.feature.settings;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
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
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import pk.nagare.app.R;
import pk.nagare.app.app.NagareApplication;
import pk.nagare.app.bridge.NagareBridge;
import pk.nagare.app.data.CloudBackendMode;
import pk.nagare.app.data.CloudBackupConfig;
import pk.nagare.app.databinding.ActivityCloudSetupWizardBinding;
import pk.nagare.app.ui.NagareUiUtils;

/**
 * Guided Pure Java setup wizard for Bring Your Own Cloudflare (BYOC):
 * - Mode 1 (Recommended): Direct BYO Cloudflare R2 via AWS SigV4 (zero code deploy, zero GitHub).
 * - Mode 2 (Advanced): Self-Hosted Cloudflare Sync Worker with hard server-side 5% D1 caps.
 *
 * Security & Lifecycle Invariants:
 * - Window has [WindowManager.LayoutParams.FLAG_SECURE] to prevent screenshots / Recents leakage.
 * - All secret inputs disable state saving (`setSaveEnabled(false)`), suggestions, personalized
 *   learning, and autofill, and clear buffers on success/submit and `onDestroy()`.
 * - In-flight operations, mode selection, banners, and unacknowledged 256-bit Recovery Key live
 *   in [CloudSetupWizardViewModel] so rotation/recreation never drops busy state or recovery key.
 */
public final class CloudSetupWizardActivity extends AppCompatActivity {

    private static final String CLOUDFLARE_R2_DASHBOARD_URL =
            "https://dash.cloudflare.com/?to=/:account/r2/overview";

    private ActivityCloudSetupWizardBinding binding;
    private NagareBridge bridge;
    private CloudSetupWizardViewModel viewModel;
    private boolean bindingModeToggle = false;
    private boolean prefilledEndpoints = false;
    private CloudBackupConfig currentConfig = new CloudBackupConfig();
    @Nullable
    private AlertDialog activeDialog = null;
    @Nullable
    private String shownDialogRecoveryKey = null;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Protect pasted R2 keys, Sync Tokens, Passphrases, and Recovery Keys from screenshots/Recents
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        NagareUiUtils.configureSystemBars(this);

        binding = ActivityCloudSetupWizardBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        ViewCompat.setOnApplyWindowInsetsListener(binding.wizardRoot, (v, insets) -> {
            Insets sys = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime()
            );
            v.setPadding(0, sys.top, 0, sys.bottom);
            return insets;
        });

        bridge = ((NagareApplication) getApplication()).getAppContainer().getBridge();
        viewModel = new ViewModelProvider(this).get(CloudSetupWizardViewModel.class);
        binding.toolbarWizard.setNavigationOnClickListener(v -> finish());

        hardenSecretInput(binding.etR2AccessKeyId);
        hardenSecretInput(binding.etR2SecretAccessKey);
        hardenSecretInput(binding.etWorkerToken);
        hardenSecretInput(binding.etWizardPass);
        hardenSecretInput(binding.etWizardPassConfirm);

        binding.toggleCloudMode.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked || bindingModeToggle || !isUiAlive()) return;
            viewModel.setSelectedDirectR2(checkedId == R.id.btnModeDirectR2);
        });

        binding.btnOpenCloudflareR2.setOnClickListener(v -> openCloudflareDashboard());
        binding.btnVerifyConnectR2.setOnClickListener(v -> handleVerifyAndConnectR2());
        binding.btnVerifyConnectWorker.setOnClickListener(v -> handleVerifyAndConnectWorker());
        binding.btnSaveWizardPassphrase.setOnClickListener(v -> handleSavePassphrase());
        binding.btnWizardDone.setOnClickListener(v -> finish());

        viewModel.getUiState().observe(this, state -> {
            if (state == null || !isUiAlive()) return;
            renderWizardState(state);
        });

        bridge.observeCloudBackupConfig().observe(this, cfg -> {
            if (cfg == null || !isUiAlive()) return;
            currentConfig = cfg;
            boolean defaultDirectR2 = cfg.getBackendMode() != CloudBackendMode.WORKER;
            viewModel.initDefaultModeIfUnset(defaultDirectR2);
            if (!prefilledEndpoints) {
                prefilledEndpoints = true;
                if (!cfg.getR2EndpointUrl().isEmpty() && binding.etR2Endpoint.getText().length() == 0) {
                    binding.etR2Endpoint.setText(cfg.getR2EndpointUrl());
                }
                if (!cfg.getR2BucketName().isEmpty() && binding.etR2Bucket.getText().length() == 0) {
                    binding.etR2Bucket.setText(cfg.getR2BucketName());
                }
                if (!cfg.getWorkerUrl().isEmpty() && binding.etWorkerUrl.getText().length() == 0) {
                    binding.etWorkerUrl.setText(cfg.getWorkerUrl());
                }
            }
            CloudSetupWizardViewModel.UiState s = viewModel.getUiState().getValue();
            renderPassphraseStep(cfg, s != null && s.pendingRecoveryKey != null);
            updateInteractiveControls(s != null && s.busy);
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
        if (binding != null) {
            clearEditTextSafely(binding.etR2AccessKeyId);
            clearEditTextSafely(binding.etR2SecretAccessKey);
            clearEditTextSafely(binding.etWorkerToken);
            clearEditTextSafely(binding.etWizardPass);
            clearEditTextSafely(binding.etWizardPassConfirm);
        }
        binding = null;
        super.onDestroy();
    }

    private boolean isUiAlive() {
        return !isFinishing() && !isDestroyed() && binding != null;
    }

    private void renderWizardState(@NonNull CloudSetupWizardViewModel.UiState state) {
        if (!isUiAlive()) return;

        boolean isDirectR2 = state.selectedDirectR2 == null || state.selectedDirectR2;
        int desiredBtn = isDirectR2 ? R.id.btnModeDirectR2 : R.id.btnModeWorker;
        if (binding.toggleCloudMode.getCheckedButtonId() != desiredBtn) {
            bindingModeToggle = true;
            binding.toggleCloudMode.check(desiredBtn);
            bindingModeToggle = false;
        }
        renderModeUi(isDirectR2);

        binding.btnVerifyConnectR2.setText(state.r2ButtonLabel);
        binding.btnVerifyConnectWorker.setText(state.workerButtonLabel);
        binding.btnSaveWizardPassphrase.setText(state.passButtonLabel);

        if (state.statusMessage != null && !state.statusMessage.isEmpty()) {
            binding.tvWizardStatus.setVisibility(View.VISIBLE);
            binding.tvWizardStatus.setText(state.statusMessage);
        } else {
            binding.tvWizardStatus.setVisibility(View.GONE);
        }

        if (state.warningMessage != null && !state.warningMessage.isEmpty()) {
            binding.tvWizardWarning.setVisibility(View.VISIBLE);
            binding.tvWizardWarning.setText(state.warningMessage);
        } else {
            binding.tvWizardWarning.setVisibility(View.GONE);
        }

        if (state.clearR2SecretsEvent) {
            clearEditTextSafely(binding.etR2AccessKeyId);
            clearEditTextSafely(binding.etR2SecretAccessKey);
        }
        if (state.clearWorkerSecretsEvent) {
            clearEditTextSafely(binding.etWorkerToken);
        }
        if (state.snackbarEvent != null) {
            showMsg(state.snackbarEvent);
        }
        if (state.snackbarEvent != null || state.clearR2SecretsEvent || state.clearWorkerSecretsEvent) {
            viewModel.consumeOneShotEvents();
        }

        renderPassphraseStep(currentConfig, state.pendingRecoveryKey != null);
        updateInteractiveControls(state.busy);

        // Automatically display (or re-display after rotation) any unacknowledged Recovery Key
        if (state.pendingRecoveryKey != null) {
            if (activeDialog == null || !activeDialog.isShowing()
                    || !state.pendingRecoveryKey.equals(shownDialogRecoveryKey)) {
                showRecoveryKeyDialog(state.pendingRecoveryKey);
            }
        }
    }

    private void renderModeUi(boolean isDirectR2) {
        if (!isUiAlive()) return;
        binding.layoutDirectR2.setVisibility(isDirectR2 ? View.VISIBLE : View.GONE);
        binding.layoutWorker.setVisibility(isDirectR2 ? View.GONE : View.VISIBLE);
        if (isDirectR2) {
            binding.tvModeDisclosure.setText(
                    "Zero-knowledge AES-256-GCM encryption runs on your phone before upload; Cloudflare only stores ciphertext.\n\n"
                            + "Billing disclosure: Cloudflare requires a payment method on file to activate R2, even though the monthly free tier includes 10 GB Standard storage, 1M Class A ops, 10M Class B ops, and $0 egress. "
                            + "Direct R2 mode enforces conservative per-device client safeguards (500 MB Nagare prefix cap, 15 snapshots, 5% monthly device op cap) — not an account-wide server circuit breaker. Overages beyond Cloudflare's free tier are usage-billed. Local JSON backup is always 100% free and account-free."
            );
        } else {
            binding.tvModeDisclosure.setText(
                    "Connect your own self-hosted Nagare Cloudflare Sync Worker (cloud/cloudflare-worker/). "
                            + "The Worker enforces hard server-side 5% free-tier circuit breakers on all Worker-routed traffic.\n\n"
                            + "Billing disclosure: Cloudflare requires a payment method on file to activate R2. Worker caps govern traffic through that Worker only, not other buckets or dashboard operations on your account. Local JSON backup is always 100% free and account-free."
            );
        }
    }

    private void renderPassphraseStep(@NonNull CloudBackupConfig cfg, boolean hasPendingRecoveryAck) {
        if (!isUiAlive()) return;
        boolean hasValidKey = cfg.getHasCachedMasterKey() && !cfg.getKeyNeedsReentry();
        boolean vaultConnected = cfg.isEndpointConfigured();
        if (hasValidKey && !hasPendingRecoveryAck) {
            binding.tvPassphraseStepSummary.setText(
                    "Encryption key ready! Your existing Sync Passphrase and 52-char Recovery Key are preserved across Cloudflare vault changes."
            );
            binding.layoutPassphraseInputs.setVisibility(View.GONE);
            binding.btnWizardDone.setVisibility(vaultConnected ? View.VISIBLE : View.GONE);
        } else {
            binding.tvPassphraseStepSummary.setText(
                    cfg.getKeyNeedsReentry()
                            ? "Your device Keystore was reset. Re-enter your Sync Passphrase below to re-enable encrypted backups."
                            : "Zero-knowledge encryption: your passphrase never leaves this device. Save the generated 52-char Recovery Key offline so you can always restore on a new phone."
            );
            binding.layoutPassphraseInputs.setVisibility(hasPendingRecoveryAck ? View.GONE : View.VISIBLE);
            binding.btnWizardDone.setVisibility(View.GONE);
        }
    }

    private void openCloudflareDashboard() {
        if (!isUiAlive()) return;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(CLOUDFLARE_R2_DASHBOARD_URL));
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            showMsg("No web browser found to open Cloudflare Dashboard");
        }
    }

    private void handleVerifyAndConnectR2() {
        if (viewModel.isBusy() || !isUiAlive()) return;
        String endpoint = binding.etR2Endpoint.getText().toString().trim();
        String bucket = binding.etR2Bucket.getText().toString().trim();
        String accessKeyId = binding.etR2AccessKeyId.getText().toString().trim();
        String secretKey = binding.etR2SecretAccessKey.getText().toString().trim();

        if (endpoint.isEmpty() || bucket.isEmpty() || accessKeyId.isEmpty() || secretKey.isEmpty()) {
            showMsg("Fill in Endpoint/Account ID, Bucket Name, Access Key ID, and Secret Access Key");
            return;
        }

        viewModel.verifyAndConnectR2(bridge, endpoint, bucket, accessKeyId, secretKey);
    }

    private void handleVerifyAndConnectWorker() {
        if (viewModel.isBusy() || !isUiAlive()) return;
        String workerUrl = binding.etWorkerUrl.getText().toString().trim();
        String token = binding.etWorkerToken.getText().toString().trim();

        if (workerUrl.isEmpty() || token.isEmpty()) {
            showMsg("Enter both your Worker HTTPS URL and Sync API Token");
            return;
        }

        viewModel.verifyAndConnectWorker(bridge, workerUrl, token);
    }

    private void handleSavePassphrase() {
        if (viewModel.isBusy() || !isUiAlive()) return;
        String p1 = binding.etWizardPass.getText().toString();
        String p2 = binding.etWizardPassConfirm.getText().toString();

        if (p1.length() < 8) {
            showMsg("Passphrase must be at least 8 characters");
            return;
        }
        if (!p1.equals(p2)) {
            showMsg("Passphrases do not match");
            return;
        }

        clearEditTextSafely(binding.etWizardPass);
        clearEditTextSafely(binding.etWizardPassConfirm);
        viewModel.deriveAndSavePassphrase(bridge, p1);
    }

    private void showRecoveryKeyDialog(@NonNull String recoveryKey) {
        if (!isUiAlive()) return;
        if (activeDialog != null && activeDialog.isShowing()) {
            activeDialog.dismiss();
        }
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Save Your 256-Bit Recovery Key")
                .setMessage("Your encryption key is ready! Save this Recovery Key in a safe offline place (password manager or paper). It lets you restore cloud backups on a new phone even if you forget your passphrase:\n\n" + recoveryKey)
                .setCancelable(false)
                .setNeutralButton("Copy Key", null)
                .setPositiveButton("I Saved It", (d, w) -> {
                    viewModel.acknowledgeRecoveryKey();
                    if (!isUiAlive()) return;
                    if (currentConfig.isEndpointConfigured()) {
                        finish();
                    } else {
                        showMsg("Encryption key saved. Connect your Cloudflare vault above to finish setup.");
                    }
                })
                .create();
        activeDialog = dialog;
        shownDialogRecoveryKey = recoveryKey;
        dialog.setOnDismissListener(d -> {
            if (activeDialog == dialog) {
                activeDialog = null;
                shownDialogRecoveryKey = null;
            }
        });
        Window win = dialog.getWindow();
        if (win != null) {
            win.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
        dialog.show();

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

    private void updateInteractiveControls(boolean busy) {
        if (!isUiAlive()) return;
        boolean idle = !busy;
        binding.btnModeDirectR2.setEnabled(idle);
        binding.btnModeWorker.setEnabled(idle);
        binding.btnOpenCloudflareR2.setEnabled(idle);
        binding.btnVerifyConnectR2.setEnabled(idle);
        binding.btnVerifyConnectR2.setAlpha(idle ? 1.0f : 0.42f);
        binding.btnVerifyConnectWorker.setEnabled(idle);
        binding.btnVerifyConnectWorker.setAlpha(idle ? 1.0f : 0.42f);
        binding.btnSaveWizardPassphrase.setEnabled(idle);
        binding.btnSaveWizardPassphrase.setAlpha(idle ? 1.0f : 0.42f);
        binding.btnWizardDone.setEnabled(idle);
        binding.etR2Endpoint.setEnabled(idle);
        binding.etR2Bucket.setEnabled(idle);
        binding.etR2AccessKeyId.setEnabled(idle);
        binding.etR2SecretAccessKey.setEnabled(idle);
        binding.etWorkerUrl.setEnabled(idle);
        binding.etWorkerToken.setEnabled(idle);
        binding.etWizardPass.setEnabled(idle);
        binding.etWizardPassConfirm.setEnabled(idle);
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

    private void showMsg(@NonNull String msg) {
        if (!isUiAlive()) return;
        NagareUiUtils.showSnackbar(binding.wizardRoot, msg);
    }
}
