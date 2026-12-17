package pk.nagare.app.feature.capture;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import pk.nagare.app.R;
import pk.nagare.app.app.NagareApplication;
import pk.nagare.app.bridge.NagareBridge;
import pk.nagare.app.data.UserPreferences;
import pk.nagare.app.databinding.ActivityCaptureHubBinding;
import pk.nagare.app.platform.capture.CaptureOutcome;
import pk.nagare.app.platform.sms.BackfillScanSummary;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.database.dao.TransactionSummaryRow;
import pk.nagare.core.database.entity.CategoryEntity;
import pk.nagare.core.database.entity.SmsRuleEntity;
import pk.nagare.core.model.MoneyFormatter;
import pk.nagare.core.model.TransactionType;
import pk.nagare.core.sms.ParsedSmsTransaction;
import pk.nagare.core.sms.SmsParseResult;

public final class CaptureHubActivity extends AppCompatActivity {

    private static final String[][] SIM_PRESETS = {
            {"Meezan Internet", "8079", "PKR 5,600.00 charged at OPENAI CHATGPT as internet purchase, from A/C xxx1475 on 14-Dec-26 at 10:13"},
            {"Meezan IBFT + Fee", "8079", "PKR 8,500 sent to BILAL AHMED JAZZCASH-xxx3590 from A/C xxx1475 on 14-Dec-26 at 09:15 Fee: Rs. 23.44 TID:44556677"},
            {"JazzCash Send", "8558", "Rs 3,450 sent to USMAN TARIQ, A/C: 03001234567 on 14/12/2026 at 14:19:56. Fee: Rs 10.50, TID:998877665544 via IBFT"},
            {"JazzCash Receive", "8558", "Rs 12,000 received from ALI ZAHID, A/C: *******1234 on 14/12/2026 at 13:42:58. TID:776655443322 via JazzCash"},
            {"Easypaisa (3737)", "3737", "Rs. 2,400.00 paid to K-Electric Bill via Easypaisa. Fee: Rs. 0.00. New Balance: Rs. 15,820.00. TID: 5544332211"},
            {"SadaPay Alert", "SadaPay", "You spent Rs. 1,850 at Foodpanda using your SadaPay card. Available Balance: Rs. 9,420"},
            {"HBL ATM", "HBL", "PKR 10,000.00 withdrawn at ATM Gulberg from A/C XXXX4821. Fee: Rs. 23.44. Avl Bal: PKR 42,310.50. Ref: 889900"},
            {"JazzCash Promo", "8558", "Rs. 50,000 tak ka loan hasil karein! Aasani se cash loan ke liye JazzCash App use karein ya *786*4# dial karein!"}
    };

    private static final String[][] BUILTIN_PACK = {
            {"Meezan Bank (8079)", "Card purchases, Raast, IBFT transfers, fees, reversals & app alerts", "0"},
            {"JazzCash (8558)", "Send & receive, IBFT/Raast, fees, Urdu/English, skips promo ads", "0"},
            {"Easypaisa (3737)", "Send, receive, bill payments, mobile load, till payments & balance updates", "0"},
            {"HBL · UBL · Alfalah · MCB · ABL · SCB", "Card swipes, ATM withdrawals, IBFT/Raast & fees", "0"},
            {"SadaPay & NayaPay", "App alerts (needs notification access)", "1"}
    };

    private ActivityCaptureHubBinding binding;
    private NagareBridge bridge;
    private UserPreferences prefs = new UserPreferences();
    private List<CategoryEntity> categories = Collections.emptyList();
    private List<TransactionSummaryRow> needsNoteList = Collections.emptyList();
    private List<SmsRuleEntity> customRules = Collections.emptyList();

    private boolean isScanning = false;
    private boolean isImportingBackfill = false;
    private boolean isImportingSim = false;
    @Nullable private BackfillScanSummary pendingBackfill = null;
    @Nullable private AlertDialog activeDialog = null;
    private final Map<String, String> noteDrafts = new HashMap<>();
    private final Map<String, String> catDrafts = new HashMap<>();

    private final ActivityResultLauncher<String[]> smsPermLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(),
            results -> {
                if (!isUiAlive()) return;
                refreshPermissionStatus();
                if (hasReceiveSms() && hasReadSms()) {
                    showMsg("SMS permission granted");
                } else {
                    showMsg("If greyed out on Android 14+, tap App Info → ⋮ → Allow restricted settings");
                }
            }
    );

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        NagareUiUtils.configureSystemBars(this);
        binding = ActivityCaptureHubBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        ViewCompat.setOnApplyWindowInsetsListener(binding.captureRoot, (v, insets) -> {
            Insets sys = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout()
                            | WindowInsetsCompat.Type.ime()
            );
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        bridge = ((NagareApplication) getApplication()).getAppContainer().getBridge();
        binding.toolbarCapture.setNavigationOnClickListener(v -> finish());

        binding.toggleCaptureTabs.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            binding.tabCaptureReview.setVisibility(id == R.id.btnCapReview ? View.VISIBLE : View.GONE);
            binding.tabCaptureRules.setVisibility(id == R.id.btnCapRules ? View.VISIBLE : View.GONE);
            binding.tabCaptureSim.setVisibility(id == R.id.btnCapSim ? View.VISIBLE : View.GONE);
        });

        setupPermissionsAndBackfill();
        setupRules();
        setupSimulator();

        bridge.observePreferences().observe(this, p -> {
            if (p != null) {
                prefs = p;
                renderNeedsNoteQueue();
                runSimulatorPreview();
            }
        });
        bridge.observeActiveCategories().observe(this, cats -> {
            categories = cats != null ? cats : Collections.emptyList();
            renderNeedsNoteQueue();
        });
        bridge.observeTransactions(null, null, null, null, true, null, null, null, 100)
                .observe(this, txns -> {
                    needsNoteList = txns != null ? txns : Collections.emptyList();
                    binding.btnCapReview.setText(needsNoteList.isEmpty() ? "To review" : "To review (" + needsNoteList.size() + ")");
                    renderNeedsNoteQueue();
                });
        bridge.observeSmsRules().observe(this, rules -> {
            customRules = rules != null ? rules : Collections.emptyList();
            renderCustomRules();
            runSimulatorPreview();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshPermissionStatus();
        renderBuiltinRules();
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

    private boolean hasReceiveSms() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasReadSms() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasNotifAccess() {
        return NotificationManagerCompat.getEnabledListenerPackages(this).contains(getPackageName());
    }

    private void refreshPermissionStatus() {
        if (!isUiAlive()) return;
        boolean sms = hasReceiveSms();
        boolean readSms = hasReadSms();
        boolean notif = hasNotifAccess();
        String label = (sms && notif) ? "SMS + alerts on" : (sms ? "SMS on" : (notif ? "Alerts on" : "Needs setup"));
        boolean active = sms || notif;
        binding.tvLiveStatusPill.setText(label);
        ViewCompat.setBackgroundTintList(binding.tvLiveStatusPill, ColorStateList.valueOf(ContextCompat.getColor(
                this, active ? R.color.nagare_inflow_container : R.color.nagare_attention_container)));
        binding.tvLiveStatusPill.setTextColor(ContextCompat.getColor(
                this, active ? R.color.nagare_inflow : R.color.nagare_attention));
        binding.btnAllowSms.setText((sms && readSms) ? "SMS on" : "Allow SMS");
        binding.btnAllowNotif.setText(notif ? "Alerts on" : "Allow app alerts");
        binding.layoutPermTroubleshoot.setVisibility((sms && readSms && notif) ? View.GONE : View.VISIBLE);
    }

    private void setupPermissionsAndBackfill() {
        binding.btnAllowSms.setOnClickListener(v ->
                smsPermLauncher.launch(new String[]{Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS}));
        binding.btnAllowNotif.setOnClickListener(v -> {
            try { startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); }
            catch (Throwable ignored) {}
        });
        binding.btnOpenAppInfo.setOnClickListener(v -> {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null));
            try { startActivity(i); } catch (Throwable ignored) {}
        });

        binding.btnScan7.setOnClickListener(v -> runBackfillScan(7));
        binding.btnScan30.setOnClickListener(v -> runBackfillScan(30));
        binding.btnScan90.setOnClickListener(v -> runBackfillScan(90));

        binding.btnImportBackfill.setOnClickListener(v -> {
            if (isImportingBackfill || pendingBackfill == null) return;
            isImportingBackfill = true;
            binding.btnImportBackfill.setEnabled(false);
            binding.btnImportBackfill.setText("Importing...");
            bridge.importBackfillSummary(
                    pendingBackfill,
                    imported -> {
                        isImportingBackfill = false;
                        pendingBackfill = null;
                        if (!isUiAlive()) return;
                        binding.btnImportBackfill.setVisibility(View.GONE);
                        binding.tvBackfillResult.setVisibility(View.GONE);
                        showMsg("Imported " + imported + (imported == 1 ? " entry from SMS inbox" : " entries from SMS inbox"));
                    },
                    err -> {
                        isImportingBackfill = false;
                        if (!isUiAlive()) return;
                        binding.btnImportBackfill.setEnabled(true);
                        binding.btnImportBackfill.setText("Import new entries");
                        showMsg(err);
                    }
            );
        });
    }

    private void runBackfillScan(int days) {
        if (isScanning || isImportingBackfill || !isUiAlive()) return;
        if (!hasReadSms()) {
            smsPermLauncher.launch(new String[]{Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS});
            return;
        }
        isScanning = true;
        binding.tvBackfillResult.setVisibility(View.VISIBLE);
        binding.tvBackfillResult.setText("Scanning last " + days + " days...");
        binding.btnImportBackfill.setVisibility(View.GONE);
        bridge.scanBackfillDryRun(
                getApplicationContext(),
                days,
                summary -> {
                    isScanning = false;
                    if (!isUiAlive()) return;
                    pendingBackfill = summary;
                    binding.tvBackfillResult.setText(
                            "Scanned " + summary.getTotalScanned() + " SMS · "
                                    + summary.getNewCandidates().size() + " new · "
                                    + summary.getDuplicateCount() + " duplicate · "
                                    + summary.getRejectedCount() + " filtered noise"
                    );
                    if (!summary.getNewCandidates().isEmpty()) {
                        binding.btnImportBackfill.setVisibility(View.VISIBLE);
                        binding.btnImportBackfill.setEnabled(true);
                        int n = summary.getNewCandidates().size();
                        binding.btnImportBackfill.setText("Import " + n + (n == 1 ? " new entry" : " new entries"));
                    }
                },
                err -> {
                    isScanning = false;
                    if (!isUiAlive()) return;
                    binding.tvBackfillResult.setText("Scan failed: " + err);
                }
        );
    }

    private void renderNeedsNoteQueue() {
        binding.layoutNeedsNoteQueue.removeAllViews();
        if (needsNoteList.isEmpty()) {
            binding.tvNeedsNoteHdr.setVisibility(View.GONE);
            return;
        }
        binding.tvNeedsNoteHdr.setVisibility(View.VISIBLE);
        binding.tvNeedsNoteHdr.setText("NEEDS NOTE (" + needsNoteList.size() + ")");

        for (TransactionSummaryRow txn : needsNoteList) {
            MaterialCardView card = new MaterialCardView(this, null, com.google.android.material.R.attr.materialCardViewOutlinedStyle);
            card.setCardBackgroundColor(ContextCompat.getColor(this, R.color.nagare_surface));
            card.setStrokeColor(ContextCompat.getColor(this, R.color.nagare_border));
            card.setStrokeWidth(NagareUiUtils.dp(this, 1));
            card.setRadius(NagareUiUtils.dp(this, 16));
            card.setCardElevation(0f);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.bottomMargin = NagareUiUtils.dp(this, 12);

            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(NagareUiUtils.dp(this, 14), NagareUiUtils.dp(this, 14), NagareUiUtils.dp(this, 14), NagareUiUtils.dp(this, 14));

            // Header row with clean 12dp gap
            LinearLayout hdr = new LinearLayout(this);
            hdr.setOrientation(LinearLayout.HORIZONTAL);
            hdr.setGravity(Gravity.CENTER_VERTICAL);

            LinearLayout left = new LinearLayout(this);
            left.setOrientation(LinearLayout.VERTICAL);
            String acctLabel = NagareUiUtils.accountDisplayName(txn.getAccountId(), txn.getAccountName());
            TextView tvMeta = new TextView(this);
            tvMeta.setText(acctLabel + " · " + NagareUiUtils.formatDayTime(txn.getOccurredAtEpochMs()));
            tvMeta.setTextColor(ContextCompat.getColor(this, R.color.nagare_attention));
            tvMeta.setTextSize(11f);
            tvMeta.setMaxLines(1);
            left.addView(tvMeta);

            TextView tvMerchant = new TextView(this);
            tvMerchant.setText(txn.getMerchant() != null ? txn.getMerchant() : NagareUiUtils.titleFor(txn));
            tvMerchant.setTextColor(ContextCompat.getColor(this, R.color.nagare_text_primary));
            tvMerchant.setTextSize(15f);
            tvMerchant.setTypeface(null, android.graphics.Typeface.BOLD);
            left.addView(tvMerchant);

            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            llp.setMarginEnd(NagareUiUtils.dp(this, 12));
            hdr.addView(left, llp);

            TextView tvAmt = new TextView(this);
            long disp = NagareUiUtils.displayAmountPaisa(txn);
            tvAmt.setText(NagareUiUtils.formatMoney(disp, prefs, false, false, TransactionType.INFLOW.name().equals(txn.getType())));
            tvAmt.setTextColor(NagareUiUtils.amountColor(this, txn));
            tvAmt.setTextSize(15f);
            tvAmt.setTypeface(null, android.graphics.Typeface.BOLD);
            tvAmt.setFontFeatureSettings("tnum");
            hdr.addView(tvAmt);
            box.addView(hdr);

            EditText etNote = new EditText(this);
            etNote.setHint(txn.getMerchant() != null ? txn.getMerchant() : "Add note / reason");
            String initialNote = noteDrafts.containsKey(txn.getId()) ? noteDrafts.get(txn.getId()) : txn.getNote();
            if (initialNote != null) etNote.setText(initialNote);
            etNote.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    noteDrafts.put(txn.getId(), s != null ? s.toString() : "");
                }
            });
            etNote.setSingleLine(true);
            etNote.setImeOptions(EditorInfo.IME_ACTION_DONE);
            etNote.setTextColor(ContextCompat.getColor(this, R.color.nagare_text_primary));
            etNote.setHintTextColor(ContextCompat.getColor(this, R.color.nagare_text_muted));
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.topMargin = NagareUiUtils.dp(this, 8);
            box.addView(etNote, elp);

            final String[] chosenCat = {catDrafts.containsKey(txn.getId()) ? catDrafts.get(txn.getId()) : txn.getCategoryId()};
            boolean supportsCat = TransactionType.OUTFLOW.name().equals(txn.getType()) || TransactionType.INFLOW.name().equals(txn.getType());
            if (supportsCat) {
                String targetKind = TransactionType.INFLOW.name().equals(txn.getType()) ? "INCOME" : "EXPENSE";
                List<CategoryEntity> filtered = new ArrayList<>();
                for (CategoryEntity c : categories) if (targetKind.equals(c.getKind())) filtered.add(c);
                filtered.sort((a, b) -> Boolean.compare(b.getId().equals(chosenCat[0]), a.getId().equals(chosenCat[0])));

                HorizontalScrollView hsv = new HorizontalScrollView(this);
                hsv.setHorizontalScrollBarEnabled(false);
                ChipGroup cg = new ChipGroup(this);
                cg.setSingleLine(true);
                cg.setSingleSelection(true);
                cg.setSelectionRequired(true);
                for (CategoryEntity c : filtered) {
                    Chip chip = NagareUiUtils.createFilterChip(this, c.getName(), c.getId().equals(chosenCat[0]));
                    chip.setOnClickListener(v -> {
                        chosenCat[0] = c.getId();
                        catDrafts.put(txn.getId(), c.getId());
                    });
                    cg.addView(chip);
                }
                hsv.addView(cg);
                LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                hlp.topMargin = NagareUiUtils.dp(this, 6);
                box.addView(hsv, hlp);
            }

            Runnable saveAction = () -> {
                String n = etNote.getText().toString().trim();
                bridge.updateTransactionNote(
                        txn.getId(), n.isEmpty() ? null : n, chosenCat[0], supportsCat, true,
                        u -> {
                            noteDrafts.remove(txn.getId());
                            catDrafts.remove(txn.getId());
                            showMsg("Saved note for " + (txn.getMerchant() != null ? txn.getMerchant() : acctLabel));
                        },
                        this::showMsg
                );
            };
            etNote.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_DONE) { saveAction.run(); return true; }
                return false;
            });

            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            alp.topMargin = NagareUiUtils.dp(this, 8);

            MaterialButton btnDel = new MaterialButton(this, null, android.R.attr.borderlessButtonStyle);
            btnDel.setText("Delete");
            btnDel.setTextColor(ContextCompat.getColor(this, R.color.nagare_outflow));
            btnDel.setOnClickListener(v -> bridge.softDeleteTransaction(
                    txn.getId(),
                    u -> {
                        if (!isUiAlive()) return;
                        NagareUiUtils.showUndoSnackbar(
                                binding.captureRoot,
                                "Removed captured entry",
                                () -> bridge.restoreTransaction(txn.getId(), r -> {}, this::showMsg)
                        );
                    },
                    this::showMsg
            ));
            actions.addView(btnDel);

            actions.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

            MaterialButton btnDone = new MaterialButton(this);
            btnDone.setText("Done");
            btnDone.setBackgroundColor(ContextCompat.getColor(this, R.color.nagare_primary));
            btnDone.setTextColor(ContextCompat.getColor(this, R.color.nagare_on_primary));
            btnDone.setCornerRadius(NagareUiUtils.dp(this, 10));
            btnDone.setOnClickListener(v -> saveAction.run());
            actions.addView(btnDone);
            box.addView(actions, alp);

            card.addView(box);
            binding.layoutNeedsNoteQueue.addView(card, clp);
        }
    }

    private void setupRules() {
        binding.btnAddCustomRule.setOnClickListener(v -> showAddRuleDialog());
        renderBuiltinRules();
    }

    private void renderBuiltinRules() {
        binding.layoutBuiltinRules.removeAllViews();
        boolean notifOn = hasNotifAccess();
        for (String[] item : BUILTIN_PACK) {
            boolean needsNotif = "1".equals(item[2]) && !notifOn;
            MaterialCardView card = new MaterialCardView(this, null, com.google.android.material.R.attr.materialCardViewOutlinedStyle);
            card.setCardBackgroundColor(ContextCompat.getColor(this, R.color.nagare_surface));
            card.setStrokeColor(ContextCompat.getColor(this, R.color.nagare_border));
            card.setStrokeWidth(NagareUiUtils.dp(this, 1));
            card.setRadius(NagareUiUtils.dp(this, 14));
            card.setCardElevation(0f);

            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(NagareUiUtils.dp(this, 14), NagareUiUtils.dp(this, 12), NagareUiUtils.dp(this, 14), NagareUiUtils.dp(this, 12));

            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            TextView tvT = new TextView(this);
            tvT.setText(item[0]);
            tvT.setTextColor(ContextCompat.getColor(this, R.color.nagare_text_primary));
            tvT.setTextSize(14f);
            tvT.setTypeface(null, android.graphics.Typeface.BOLD);
            top.addView(tvT, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView pill = new TextView(this);
            pill.setText(needsNotif ? "Needs Access" : "Active");
            pill.setBackgroundResource(R.drawable.bg_pill);
            ViewCompat.setBackgroundTintList(pill, ColorStateList.valueOf(ContextCompat.getColor(
                    this, needsNotif ? R.color.nagare_attention_container : R.color.nagare_inflow_container)));
            pill.setTextColor(ContextCompat.getColor(this, needsNotif ? R.color.nagare_attention : R.color.nagare_inflow));
            pill.setPadding(NagareUiUtils.dp(this, 10), NagareUiUtils.dp(this, 3), NagareUiUtils.dp(this, 10), NagareUiUtils.dp(this, 3));
            pill.setTextSize(11f);
            if (needsNotif) {
                pill.setOnClickListener(v -> {
                    try { startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); }
                    catch (Throwable ignored) {}
                });
            }
            top.addView(pill);
            box.addView(top);

            TextView tvD = new TextView(this);
            tvD.setText(item[1]);
            tvD.setTextColor(ContextCompat.getColor(this, R.color.nagare_text_secondary));
            tvD.setTextSize(12f);
            tvD.setPadding(0, NagareUiUtils.dp(this, 4), 0, 0);
            box.addView(tvD);

            card.addView(box);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = NagareUiUtils.dp(this, 8);
            binding.layoutBuiltinRules.addView(card, lp);
        }
    }

    private void renderCustomRules() {
        binding.tvCustomRulesHdr.setText("CUSTOM RULES (" + customRules.size() + ")");
        binding.layoutCustomRulesList.removeAllViews();
        if (customRules.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText("No custom rules yet. Built-in pack covers major Pakistani banks & wallets.");
            tv.setTextColor(ContextCompat.getColor(this, R.color.nagare_text_secondary));
            tv.setTextSize(12f);
            binding.layoutCustomRulesList.addView(tv);
            return;
        }
        for (SmsRuleEntity r : customRules) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, NagareUiUtils.dp(this, 6), 0, NagareUiUtils.dp(this, 6));

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView tvN = new TextView(this);
            tvN.setText(r.getName() + " (" + r.getTransactionType() + ")");
            tvN.setTextColor(ContextCompat.getColor(this, R.color.nagare_text_primary));
            tvN.setTextSize(14f);
            col.addView(tvN);
            TextView tvP = new TextView(this);
            tvP.setText("Sender: " + (r.getSenderPattern().isEmpty() ? "Any" : r.getSenderPattern()) + " · " + r.getBodyRegex());
            tvP.setTextColor(ContextCompat.getColor(this, R.color.nagare_text_secondary));
            tvP.setTextSize(11f);
            col.addView(tvP);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            ImageButton btnDel = new ImageButton(this);
            btnDel.setImageResource(R.drawable.ic_delete);
            btnDel.setColorFilter(ContextCompat.getColor(this, R.color.nagare_outflow));
            btnDel.setBackgroundColor(0);
            btnDel.setOnClickListener(v -> bridge.deleteCustomSmsRule(r.getId(), u -> showMsg("Deleted rule " + r.getName()), this::showMsg));
            row.addView(btnDel, new LinearLayout.LayoutParams(NagareUiUtils.dp(this, 44), NagareUiUtils.dp(this, 44)));

            binding.layoutCustomRulesList.addView(row);
        }
    }

    private void showAddRuleDialog() {
        if (!isUiAlive()) return;
        if (activeDialog != null && activeDialog.isShowing()) {
            activeDialog.dismiss();
        }
        ScrollView scroller = new ScrollView(this);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = NagareUiUtils.dp(this, 20);
        form.setPadding(pad, NagareUiUtils.dp(this, 10), pad, 0);

        EditText etName = new EditText(this); etName.setHint("Rule name (e.g. Askari Spend)"); form.addView(etName);
        EditText etSender = new EditText(this); etSender.setHint("Sender (optional, e.g. ASKARI or 8899)"); form.addView(etSender);
        EditText etRegex = new EditText(this); etRegex.setHint("Message pattern (must include the amount)"); etRegex.setText("PKR (?<amount>[\\d,.]+)"); form.addView(etRegex);
        Spinner spType = new Spinner(this);
        TransactionType[] types = {TransactionType.OUTFLOW, TransactionType.INFLOW, TransactionType.TRANSFER};
        spType.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, new String[]{"Expense", "Income", "Transfer"}));
        form.addView(spType);
        scroller.addView(form);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Add message rule (Advanced)")
                .setView(scroller)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    String name = etName.getText().toString().trim();
                    String sender = etSender.getText().toString().trim();
                    String regex = etRegex.getText().toString().trim();
                    if (name.isEmpty() || regex.isEmpty()) { showMsg("Enter a rule name and a message pattern"); return; }
                    try {
                        if (!sender.isEmpty()) Pattern.compile(sender);
                        Pattern.compile(regex);
                    } catch (Throwable t) {
                        showMsg("That pattern isn't valid. Check it and try again.");
                        return;
                    }
                    int pos = spType.getSelectedItemPosition();
                    TransactionType selectedType = (pos >= 0 && pos < types.length) ? types[pos] : TransactionType.OUTFLOW;
                    bridge.saveCustomSmsRule(name, sender, regex, selectedType,
                            u -> showMsg("Saved custom rule: " + name), this::showMsg);
                })
                .create();
        activeDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (activeDialog == dialog) activeDialog = null;
        });
        dialog.show();
    }

    private void setupSimulator() {
        binding.etSimSender.setText(SIM_PRESETS[0][1]);
        binding.etSimBody.setText(SIM_PRESETS[0][2]);

        for (String[] preset : SIM_PRESETS) {
            Chip c = NagareUiUtils.createFilterChip(this, preset[0], false);
            c.setCheckable(false);
            c.setOnClickListener(v -> {
                binding.etSimSender.setText(preset[1]);
                binding.etSimBody.setText(preset[2]);
            });
            binding.chipGroupSimPresets.addView(c);
        }

        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { runSimulatorPreview(); }
        };
        binding.etSimSender.addTextChangedListener(watcher);
        binding.etSimBody.addTextChangedListener(watcher);

        binding.btnSimPaste.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cm != null ? cm.getPrimaryClip() : null;
            if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getText() != null) {
                binding.etSimBody.setText(clip.getItemAt(0).getText().toString().trim());
                showMsg("Pasted SMS from clipboard");
            } else {
                showMsg("Clipboard is empty");
            }
        });
        binding.btnSimClear.setOnClickListener(v -> binding.etSimBody.setText(""));

        binding.btnSimImport.setOnClickListener(v -> {
            if (isImportingSim) return;
            String sender = binding.etSimSender.getText() != null ? binding.etSimSender.getText().toString() : "";
            String body = binding.etSimBody.getText() != null ? binding.etSimBody.getText().toString() : "";
            isImportingSim = true;
            binding.btnSimImport.setEnabled(false);
            binding.btnSimImport.setText("Importing...");
            bridge.ingestSimulator(
                    sender, body,
                    outcome -> {
                        isImportingSim = false;
                        if (!isUiAlive()) return;
                        binding.btnSimImport.setEnabled(true);
                        binding.btnSimImport.setText("Add as entry");
                        if (outcome instanceof CaptureOutcome.Imported) {
                            CaptureOutcome.Imported imp = (CaptureOutcome.Imported) outcome;
                            showMsg("Imported " + MoneyFormatter.INSTANCE.format(imp.getParsed().getAmountPaisa(), false, false, prefs.getGroupingStyle(), "PKR") + " into " + imp.getAccountName());
                        } else if (outcome instanceof CaptureOutcome.Duplicate) {
                            showMsg(((CaptureOutcome.Duplicate) outcome).getReason());
                        } else if (outcome instanceof CaptureOutcome.Rejected) {
                            showMsg("Rejected: " + ((CaptureOutcome.Rejected) outcome).getReason());
                        } else {
                            showMsg("Unrecognized SMS");
                        }
                    },
                    err -> {
                        isImportingSim = false;
                        if (!isUiAlive()) return;
                        binding.btnSimImport.setEnabled(true);
                        binding.btnSimImport.setText("Add as entry");
                        showMsg(err);
                    }
            );
        });

        runSimulatorPreview();
    }

    private void runSimulatorPreview() {
        String sender = binding.etSimSender.getText() != null ? binding.etSimSender.getText().toString() : "";
        String body = binding.etSimBody.getText() != null ? binding.etSimBody.getText().toString() : "";
        if (body.trim().isEmpty()) {
            binding.cardSimTrace.setVisibility(View.GONE);
            return;
        }
        binding.cardSimTrace.setVisibility(View.VISIBLE);
        SmsParseResult res = bridge.parseSimulatorSync(sender, body, customRules);
        if (res instanceof SmsParseResult.Matched) {
            ParsedSmsTransaction tx = ((SmsParseResult.Matched) res).getTransaction();
            binding.tvSimBadge.setText("Matched · " + tx.getProvider().getDisplayName());
            ViewCompat.setBackgroundTintList(binding.tvSimBadge, ColorStateList.valueOf(ContextCompat.getColor(this, R.color.nagare_inflow_container)));
            binding.tvSimBadge.setTextColor(ContextCompat.getColor(this, R.color.nagare_inflow));

            StringBuilder sb = new StringBuilder();
            sb.append("Type: ").append(tx.getType().name()).append("\n");
            sb.append("Amount: ").append(MoneyFormatter.INSTANCE.format(tx.getAmountPaisa(), false, true, prefs.getGroupingStyle(), "PKR"));
            if (tx.getFeePaisa() > 0L) {
                sb.append("\nFee: ").append(MoneyFormatter.INSTANCE.format(tx.getFeePaisa(), false, true, prefs.getGroupingStyle(), "PKR"));
            }
            if (tx.getReportedBalancePaisa() != null) {
                sb.append("\nReported Balance: ").append(MoneyFormatter.INSTANCE.format(tx.getReportedBalancePaisa(), false, true, prefs.getGroupingStyle(), "PKR"));
            }
            if (tx.getMerchantOrCounterparty() != null) sb.append("\nMerchant: ").append(tx.getMerchantOrCounterparty());
            if (tx.getExternalRefId() != null) sb.append("\nTID / Ref: ").append(tx.getExternalRefId());
            if (tx.getAccountHintLast4() != null) sb.append("\nAccount: ••").append(tx.getAccountHintLast4());
            sb.append("\nRule: ").append(tx.getRuleId());
            binding.tvSimDetails.setText(sb.toString());
            binding.btnSimImport.setVisibility(View.VISIBLE);
        } else if (res instanceof SmsParseResult.Rejected) {
            binding.tvSimBadge.setText("Rejected");
            ViewCompat.setBackgroundTintList(binding.tvSimBadge, ColorStateList.valueOf(ContextCompat.getColor(this, R.color.nagare_outflow_container)));
            binding.tvSimBadge.setTextColor(ContextCompat.getColor(this, R.color.nagare_outflow));
            binding.tvSimDetails.setText("Skipped: " + ((SmsParseResult.Rejected) res).getReason());
            binding.btnSimImport.setVisibility(View.GONE);
        } else {
            binding.tvSimBadge.setText("Unrecognized");
            ViewCompat.setBackgroundTintList(binding.tvSimBadge, ColorStateList.valueOf(ContextCompat.getColor(this, R.color.nagare_attention_container)));
            binding.tvSimBadge.setTextColor(ContextCompat.getColor(this, R.color.nagare_attention));
            binding.tvSimDetails.setText("This message wasn't recognized. You can add a message rule in the Rules tab.");
            binding.btnSimImport.setVisibility(View.GONE);
        }
    }

    private void showMsg(@NonNull String msg) {
        if (!isUiAlive()) return;
        NagareUiUtils.showSnackbar(binding.captureRoot, msg);
    }
}
