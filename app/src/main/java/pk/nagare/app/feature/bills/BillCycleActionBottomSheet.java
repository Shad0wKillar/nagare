package pk.nagare.app.feature.bills;

import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;

import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import pk.nagare.app.R;
import pk.nagare.app.bridge.NagareBridge;
import pk.nagare.app.data.UserPreferences;
import pk.nagare.app.databinding.SheetBillCycleActionBinding;
import pk.nagare.app.ui.BaseNagareBottomSheet;
import pk.nagare.app.ui.NagareHost;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.database.dao.AccountWithBalanceRow;
import pk.nagare.core.database.dao.BillCycleSummaryRow;
import pk.nagare.core.database.dao.BillShareDetailRow;
import pk.nagare.core.database.entity.PersonEntity;
import pk.nagare.core.model.Money;

/**
 * Adaptive single-question bill cycle action sheet:
 * - Variable bill needing amount -> "How much was the [Month] bill?" + [Save amount]
 * - Unpaid bill -> Summary + collapsible "Someone's helping pay?" (Family/Landlord/Renters) + [Pay Rs. X]
 * - Paid/Skipped bill -> Calm breakdown + optional late reimbursements
 */
public final class BillCycleActionBottomSheet extends BaseNagareBottomSheet {

    private static final String ARG_CYCLE_ID = "cycle_id";
    private static final DateTimeFormatter MONTH_FMT = DateTimeFormatter.ofPattern("MMM", Locale.US);

    public static BillCycleActionBottomSheet newInstance(@NonNull String cycleId) {
        BillCycleActionBottomSheet sheet = new BillCycleActionBottomSheet();
        Bundle args = new Bundle();
        args.putString(ARG_CYCLE_ID, cycleId);
        sheet.setArguments(args);
        return sheet;
    }

    private SheetBillCycleActionBinding binding;
    @Nullable private String cycleId;
    @Nullable private BillCycleSummaryRow liveCycle;
    private List<BillShareDetailRow> shares = Collections.emptyList();
    private List<AccountWithBalanceRow> accounts = Collections.emptyList();
    private List<PersonEntity> people = Collections.emptyList();

    private boolean editingAmountOverride = false;
    private boolean helpingPayExpanded = false;
    private boolean helpingPayUserToggled = false;
    private boolean externalPaidExpanded = false;
    private boolean userEditedPayAmount = false;
    private boolean userEditedCycleAmount = false;
    private boolean userPickedPayAccount = false;
    private boolean sharesLoaded = false;
    private boolean contribDispatched = false;
    private boolean suppressPayWatch = false;
    private boolean suppressCycleWatch = false;
    private boolean suppressContribNameWatch = false;
    private boolean isBusy = false;
    private boolean isNavigatingAway = false;
    @Nullable private AlertDialog activeDialog = null;

    @Nullable private String selectedPayAccountId = null;
    @Nullable private String selectedContribAccountId = null;
    @Nullable private String selectedContribPersonId = null;
    private String payCommandId = NagareBridge.nextUlid();
    private String contribCommandId = NagareBridge.nextUlid();
    private String refundCommandId = NagareBridge.nextUlid();
    private String externalCommandId = NagareBridge.nextUlid();

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getArguments() != null) {
            cycleId = getArguments().getString(ARG_CYCLE_ID);
        }
        if (savedInstanceState != null) {
            editingAmountOverride = savedInstanceState.getBoolean("editingAmountOverride", false);
            helpingPayExpanded = savedInstanceState.getBoolean("helpingPayExpanded", false);
            helpingPayUserToggled = savedInstanceState.getBoolean("helpingPayUserToggled", false);
            externalPaidExpanded = savedInstanceState.getBoolean("externalPaidExpanded", false);
            userEditedPayAmount = savedInstanceState.getBoolean("userEditedPayAmount", false);
            userEditedCycleAmount = savedInstanceState.getBoolean("userEditedCycleAmount", false);
            userPickedPayAccount = savedInstanceState.getBoolean("userPickedPayAccount", false);
            contribDispatched = savedInstanceState.getBoolean("contribDispatched", false);
            selectedPayAccountId = savedInstanceState.getString("selectedPayAccountId");
            selectedContribAccountId = savedInstanceState.getString("selectedContribAccountId");
            selectedContribPersonId = savedInstanceState.getString("selectedContribPersonId");
            payCommandId = savedInstanceState.getString("payCommandId", NagareBridge.nextUlid());
            contribCommandId = savedInstanceState.getString("contribCommandId", NagareBridge.nextUlid());
            refundCommandId = savedInstanceState.getString("refundCommandId", NagareBridge.nextUlid());
            externalCommandId = savedInstanceState.getString("externalCommandId", NagareBridge.nextUlid());
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("editingAmountOverride", editingAmountOverride);
        outState.putBoolean("helpingPayExpanded", helpingPayExpanded);
        outState.putBoolean("helpingPayUserToggled", helpingPayUserToggled);
        outState.putBoolean("externalPaidExpanded", externalPaidExpanded);
        outState.putBoolean("userEditedPayAmount", userEditedPayAmount);
        outState.putBoolean("userEditedCycleAmount", userEditedCycleAmount);
        outState.putBoolean("userPickedPayAccount", userPickedPayAccount);
        outState.putBoolean("contribDispatched", contribDispatched);
        outState.putString("selectedPayAccountId", selectedPayAccountId);
        outState.putString("selectedContribAccountId", selectedContribAccountId);
        outState.putString("selectedContribPersonId", selectedContribPersonId);
        outState.putString("payCommandId", payCommandId);
        outState.putString("contribCommandId", contribCommandId);
        outState.putString("refundCommandId", refundCommandId);
        outState.putString("externalCommandId", externalCommandId);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = SheetBillCycleActionBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (host == null || cycleId == null) {
            dismissAllowingStateLoss();
            return;
        }
        configureSheetKeyboard(binding.billCycleScroll, null);
        pairFieldWithCompanion(binding.etCycleAmount, binding.btnSaveCycleAmount);
        pairFieldWithCompanion(binding.etContribAmount, binding.btnAddContribution);
        pairFieldWithCompanion(binding.etPayBillNote, binding.btnPayBillPrimary);
        pairFieldWithCompanion(binding.etExternalUserShare, binding.btnMarkExternalPaid);

        binding.etCycleAmount.setKeyListener(NagareUiUtils.createDecimalKeyListener(false));
        binding.etContribAmount.setKeyListener(NagareUiUtils.createDecimalKeyListener(false));
        binding.etPayBillAmount.setKeyListener(NagareUiUtils.createDecimalKeyListener(false));
        binding.etExternalUserShare.setKeyListener(NagareUiUtils.createDecimalKeyListener(false));

        binding.btnCycleHistory.setOnClickListener(v -> {
            if (isNavigatingAway || liveCycle == null || host == null) return;
            isNavigatingAway = true;
            NagareHost h = host;
            String bid = liveCycle.getBillId();
            dismissAllowingStateLoss();
            h.openBillDetail(bid);
        });

        binding.btnSaveCycleAmount.setOnClickListener(v -> saveBillAmount());
        binding.btnChangeBillAmount.setOnClickListener(v -> {
            if (isBusy || liveCycle == null || host == null) return;
            Runnable openEdit = () -> {
                editingAmountOverride = true;
                userEditedCycleAmount = false;
                suppressCycleWatch = true;
                if (liveCycle.getAmountPaisa() != null && !host.isPrivacyMasked()) {
                    binding.etCycleAmount.setText(NagareUiUtils.formatPlainDecimal(liveCycle.getAmountPaisa()));
                } else {
                    binding.etCycleAmount.setText("");
                }
                suppressCycleWatch = false;
                renderCycle();
            };
            if (liveCycle.getTotalContributionsReceivedPaisa() > 0L) {
                if (activeDialog != null && activeDialog.isShowing()) return;
                activeDialog = new MaterialAlertDialogBuilder(requireContext())
                        .setTitle("Edit bill amount?")
                        .setMessage("Contributions are already recorded. Changing the total will recalculate your share.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Edit amount", (d, w) -> openEdit.run())
                        .setOnDismissListener(d -> activeDialog = null)
                        .show();
            } else {
                openEdit.run();
            }
        });

        binding.btnToggleHelpingPay.setOnClickListener(v -> {
            helpingPayUserToggled = true;
            helpingPayExpanded = !helpingPayExpanded;
            applyExpandables();
            if (helpingPayExpanded) {
                scrollViewIntoSight(binding.billCycleScroll, binding.layoutHelpingPaySection);
            }
        });

        binding.btnAddContribution.setOnClickListener(v -> submitContribution());
        binding.btnRefundSurplus.setOnClickListener(v -> refundSurplus());
        binding.btnPayBillPrimary.setOnClickListener(v -> submitBillPayment());
        binding.btnExternalPaidToggle.setOnClickListener(v -> {
            externalPaidExpanded = !externalPaidExpanded;
            applyExpandables();
            if (externalPaidExpanded) {
                scrollViewIntoSight(binding.billCycleScroll, binding.layoutExternalPaid);
            }
        });
        binding.btnMarkExternalPaid.setOnClickListener(v -> submitExternalSettlement());
        binding.btnSkipCycle.setOnClickListener(v -> toggleSkip());

        host.getAccountsLive().observe(getViewLifecycleOwner(), list -> {
            accounts = list != null ? list : Collections.emptyList();
            rebuildAccountChips();
        });

        host.getPeopleLive().observe(getViewLifecycleOwner(), list -> {
            people = list != null ? list : Collections.emptyList();
            rebuildContribPersonChips();
        });

        host.getBridge().observeBillCycles(null, cycleId, null, null, true).observe(getViewLifecycleOwner(), list -> {
            if (list == null || list.isEmpty()) {
                dismissAllowingStateLoss();
                return;
            }
            liveCycle = list.get(0);
            if (!userPickedPayAccount && liveCycle.getDefaultAccountId() != null) {
                selectedPayAccountId = liveCycle.getDefaultAccountId();
            }
            if (!helpingPayUserToggled && (liveCycle.isSharedFunded() || liveCycle.getTotalContributionsReceivedPaisa() > 0L)) {
                helpingPayExpanded = true;
            }
            rebuildAccountChips();
            rebuildContribPersonChips();
            renderCycle();
        });

        host.getBridge().observeBillShares(cycleId).observe(getViewLifecycleOwner(), list -> {
            shares = list != null ? list : Collections.emptyList();
            sharesLoaded = true;
            renderShares();
            renderCycle();
        });

        host.getPrefsLive().observe(getViewLifecycleOwner(), p -> {
            renderCycle();
            renderShares();
        });
        host.getPrivacyMaskedLive().observe(getViewLifecycleOwner(), m -> {
            renderCycle();
            renderShares();
        });
    }

    @Override
    public void onViewStateRestored(@Nullable Bundle savedInstanceState) {
        super.onViewStateRestored(savedInstanceState);
        if (binding == null) return;
        binding.etCycleAmount.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (!suppressCycleWatch) userEditedCycleAmount = true;
                hideError();
            }
        });

        binding.etPayBillAmount.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (!suppressPayWatch) userEditedPayAmount = true;
                hideError();
                updatePayButtonLabel();
            }
        });

        binding.etContribPersonName.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (!suppressContribNameWatch) {
                    rotateContribCommandIfDispatched();
                    if (s != null && !s.toString().trim().isEmpty() && selectedContribPersonId != null) {
                        selectedContribPersonId = null;
                        binding.chipGroupContribPerson.clearCheck();
                    }
                }
                hideError();
            }
        });

        binding.etContribAmount.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                rotateContribCommandIfDispatched();
                hideError();
            }
        });
    }

    private void rotateContribCommandIfDispatched() {
        if (contribDispatched && !isBusy) {
            contribCommandId = NagareBridge.nextUlid();
            contribDispatched = false;
        }
    }

    private boolean hasOpenShareReceivables() {
        for (BillShareDetailRow s : shares) {
            if (s.getRemainingExpectedPaisa() > 0L) return true;
        }
        return false;
    }

    private void renderCycle() {
        if (binding == null || liveCycle == null || host == null) return;
        BillCycleSummaryRow c = liveCycle;
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();

        binding.tvCycleBillName.setText(c.getBillName());
        binding.tvCycleDueMeta.setText("Due " + NagareUiUtils.formatEpochDay(c.getDueEpochDay()) + " · " + BillDetailBottomSheet.friendlyStatus(c));

        boolean needsAmount = !c.isSkipped() && (c.getAmountPaisa() == null || editingAmountOverride);
        binding.layoutEnterAmount.setVisibility(needsAmount ? View.VISIBLE : View.GONE);
        binding.layoutCycleActive.setVisibility(needsAmount ? View.GONE : View.VISIBLE);

        boolean canSkip = !c.isSkipped()
                && c.getTotalPaidPaisa() == 0L
                && c.getTotalContributionsReceivedPaisa() == 0L
                && (c.getAmountPaisa() == null || c.getRemainingToPayPaisa() > 0L);
        boolean showSkipOrRestore = c.isSkipped() || canSkip;
        binding.btnSkipCycle.setVisibility(showSkipOrRestore ? View.VISIBLE : View.GONE);
        binding.btnSkipCycle.setText(c.isSkipped() ? "Restore this bill" : "Skip this month");

        if (needsAmount) {
            String mon = MONTH_FMT.format(LocalDate.ofEpochDay(c.getDueEpochDay()));
            binding.tvEnterAmountPrompt.setText("How much was the " + mon + " " + c.getBillName() + "?");
            binding.etCycleAmount.setHint(masked ? "Hidden — type the new total" : "0.00");
            if (masked && !userEditedCycleAmount && binding.etCycleAmount.getText() != null && binding.etCycleAmount.getText().length() > 0) {
                suppressCycleWatch = true;
                binding.etCycleAmount.setText("");
                suppressCycleWatch = false;
            }
            if (c.getEstimatedAmountPaisa() != null && c.getEstimatedAmountPaisa() > 0L) {
                binding.tvEnterAmountEstimate.setText("Usual estimate: " + NagareUiUtils.formatMoney(c.getEstimatedAmountPaisa(), prefs, masked, true, false));
                binding.tvEnterAmountEstimate.setVisibility(View.VISIBLE);
            } else {
                binding.tvEnterAmountEstimate.setVisibility(View.GONE);
            }
            return;
        }

        Long totalAmtObj = c.getAmountPaisa();
        long fromOthers = c.getTotalContributionsReceivedPaisa();
        long yourShare = c.getPersonalSharePaisa();
        long remaining = c.getRemainingToPayPaisa();
        long surplus = c.getSurplusPaisa();

        binding.tvCycleTotalBill.setText(totalAmtObj != null
                ? NagareUiUtils.formatMoney(totalAmtObj, prefs, masked, false, false)
                : "—");
        binding.btnChangeBillAmount.setVisibility(c.getTotalPaidPaisa() == 0L && !c.isSkipped() ? View.VISIBLE : View.GONE);

        if (fromOthers > 0L) {
            binding.rowCycleFromOthers.setVisibility(View.VISIBLE);
            binding.tvCycleFromOthers.setText(NagareUiUtils.formatMoney(fromOthers, prefs, masked, false, false));
        } else {
            binding.rowCycleFromOthers.setVisibility(View.GONE);
        }
        binding.tvCycleYourShare.setText(totalAmtObj != null
                ? NagareUiUtils.formatMoney(yourShare, prefs, masked, false, false)
                : "—");

        boolean isPaidOrSkipped = c.isSkipped() || (totalAmtObj != null && remaining <= 0L);
        binding.rowCycleRemaining.setVisibility(isPaidOrSkipped ? View.GONE : View.VISIBLE);
        binding.tvCycleRemaining.setText(NagareUiUtils.formatMoney(remaining, prefs, masked, false, false));

        if (c.isSkipped()) {
            binding.tvCycleStatusBanner.setText("Skipped for this cycle");
            binding.tvCycleStatusBanner.setTextColor(ContextCompat.getColor(requireContext(), R.color.nagare_text_secondary));
            binding.tvCycleStatusBanner.setVisibility(View.VISIBLE);
        } else if (remaining <= 0L) {
            binding.tvCycleStatusBanner.setText("Paid in full");
            binding.tvCycleStatusBanner.setTextColor(ContextCompat.getColor(requireContext(), R.color.nagare_inflow));
            binding.tvCycleStatusBanner.setVisibility(View.VISIBLE);
        } else {
            binding.tvCycleStatusBanner.setVisibility(View.GONE);
        }

        if (surplus > 0L) {
            binding.cardCycleSurplus.setVisibility(View.VISIBLE);
            binding.tvCycleSurplus.setText("Extra money from others: " + NagareUiUtils.formatMoney(surplus, prefs, masked, false, false));
            binding.btnRefundSurplus.setEnabled(!isBusy && (sharesLoaded || c.getTotalContributionsReceivedPaisa() == 0L));
        } else {
            binding.cardCycleSurplus.setVisibility(View.GONE);
        }

        binding.layoutPayBillSection.setVisibility(isPaidOrSkipped ? View.GONE : View.VISIBLE);
        boolean canMarkExternal = !isPaidOrSkipped && c.getTotalPaidPaisa() == 0L;
        binding.btnExternalPaidToggle.setVisibility(canMarkExternal ? View.VISIBLE : View.GONE);
        if (!canMarkExternal) {
            externalPaidExpanded = false;
            binding.layoutExternalPaid.setVisibility(View.GONE);
        }

        boolean canAddContrib = !c.isSkipped() && (remaining > 0L || hasOpenShareReceivables());
        boolean showHelpingRow = !c.isSkipped() && (canAddContrib || !shares.isEmpty());
        binding.btnToggleHelpingPay.setVisibility(showHelpingRow ? View.VISIBLE : View.GONE);
        binding.layoutContribForm.setVisibility(canAddContrib ? View.VISIBLE : View.GONE);
        if (!showHelpingRow) {
            binding.layoutHelpingPaySection.setVisibility(View.GONE);
        }

        if (!isPaidOrSkipped && !userEditedPayAmount) {
            suppressPayWatch = true;
            if (masked) {
                binding.etPayBillAmount.setText("");
                binding.etPayBillAmount.setHint("Hidden — type amount");
            } else {
                binding.etPayBillAmount.setText(NagareUiUtils.formatPlainDecimal(remaining));
                binding.etPayBillAmount.setHint(null);
            }
            suppressPayWatch = false;
        }
        updatePayButtonLabel();
        applyExpandables();
    }

    private void applyExpandables() {
        if (binding == null) return;
        boolean showHelpingRow = binding.btnToggleHelpingPay.getVisibility() == View.VISIBLE;
        binding.layoutHelpingPaySection.setVisibility(showHelpingRow && helpingPayExpanded ? View.VISIBLE : View.GONE);
        boolean canAddContrib = binding.layoutContribForm.getVisibility() == View.VISIBLE;
        if (helpingPayExpanded) {
            binding.btnToggleHelpingPay.setText("Hide contributions ▴");
        } else {
            binding.btnToggleHelpingPay.setText(canAddContrib ? "Someone's helping pay? +" : "View contributions ▾");
        }
        boolean canMarkExternal = binding.btnExternalPaidToggle.getVisibility() == View.VISIBLE;
        binding.layoutExternalPaid.setVisibility(canMarkExternal && externalPaidExpanded ? View.VISIBLE : View.GONE);
    }

    private void updatePayButtonLabel() {
        if (binding == null || host == null) return;
        String raw = binding.etPayBillAmount.getText() != null ? binding.etPayBillAmount.getText().toString().trim() : "";
        if (raw.isEmpty()) {
            binding.btnPayBillPrimary.setText("Pay bill");
            return;
        }
        try {
            long amt = Money.Companion.parseUserInput(raw, "PKR").getAmountPaisa();
            if (amt > 0L) {
                binding.btnPayBillPrimary.setText("Pay " + NagareUiUtils.formatMoney(amt, host.currentPrefs(), host.isPrivacyMasked(), false, false));
                return;
            }
        } catch (Throwable ignored) {}
        binding.btnPayBillPrimary.setText("Pay bill");
    }

    private void renderShares() {
        if (binding == null || host == null) return;
        binding.layoutExistingShares.removeAllViews();
        if (shares.isEmpty()) return;
        Context ctx = requireContext();
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();

        for (BillShareDetailRow s : shares) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, NagareUiUtils.dp(ctx, 4), 0, NagareUiUtils.dp(ctx, 4));

            TextView tvName = new TextView(ctx);
            tvName.setText(s.getPersonName());
            tvName.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_primary));
            tvName.setTextSize(13f);
            tvName.setTypeface(null, android.graphics.Typeface.BOLD);
            row.addView(tvName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvDetail = new TextView(ctx);
            long given = s.getTotalContributedPaisa();
            long stillOwed = s.getRemainingExpectedPaisa();
            StringBuilder sb = new StringBuilder();
            if (given > 0L) {
                sb.append("Gave ").append(NagareUiUtils.formatMoney(given, prefs, masked, true, false));
            }
            if (stillOwed > 0L) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(NagareUiUtils.formatMoney(stillOwed, prefs, masked, true, false)).append(" left");
            }
            if (sb.length() == 0) sb.append("Share planned");
            tvDetail.setText(sb.toString());
            tvDetail.setTextColor(ContextCompat.getColor(ctx, given > 0L ? R.color.nagare_inflow : R.color.nagare_text_secondary));
            tvDetail.setTextSize(12f);
            tvDetail.setFontFeatureSettings("tnum");
            row.addView(tvDetail);

            binding.layoutExistingShares.addView(row);
        }
    }

    private void rebuildAccountChips() {
        if (binding == null) return;
        binding.chipGroupPayBillAccount.removeAllViews();
        binding.chipGroupContribAccount.removeAllViews();
        if (accounts.isEmpty()) return;

        boolean payFound = false;
        boolean contribFound = false;
        for (AccountWithBalanceRow a : accounts) {
            if (a.getId().equals(selectedPayAccountId)) payFound = true;
            if (a.getId().equals(selectedContribAccountId)) contribFound = true;
        }
        if (!payFound) selectedPayAccountId = accounts.get(0).getId();
        if (!contribFound) selectedContribAccountId = accounts.get(0).getId();

        for (AccountWithBalanceRow a : accounts) {
            Chip pChip = NagareUiUtils.createFilterChip(requireContext(), a.getName(), a.getId().equals(selectedPayAccountId));
            pChip.setOnClickListener(v -> {
                selectedPayAccountId = a.getId();
                userPickedPayAccount = true;
            });
            binding.chipGroupPayBillAccount.addView(pChip);

            Chip cChip = NagareUiUtils.createFilterChip(requireContext(), a.getName(), a.getId().equals(selectedContribAccountId));
            cChip.setOnClickListener(v -> {
                selectedContribAccountId = a.getId();
                rotateContribCommandIfDispatched();
            });
            binding.chipGroupContribAccount.addView(cChip);
        }
    }

    private void rebuildContribPersonChips() {
        if (binding == null) return;
        binding.chipGroupContribPerson.removeAllViews();

        // Quick preset tags from bill config (e.g. Family, Landlord, Renters)
        Set<String> quickTags = new LinkedHashSet<>();
        if (liveCycle != null && liveCycle.getDefaultContributorsCsv() != null) {
            for (String part : liveCycle.getDefaultContributorsCsv().split(",")) {
                String t = part.trim();
                if (!t.isEmpty()) quickTags.add(t);
            }
        }
        if (quickTags.isEmpty()) {
            quickTags.add("Family");
            quickTags.add("Landlord");
            quickTags.add("Renters");
        }

        // First add matching existing people so selecting them links directly by ID
        Set<String> addedNamesLower = new LinkedHashSet<>();
        for (PersonEntity p : people) {
            addedNamesLower.add(p.getDisplayName().trim().toLowerCase(Locale.US));
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), p.getDisplayName(), p.getId().equals(selectedContribPersonId));
            chip.setOnClickListener(v -> {
                rotateContribCommandIfDispatched();
                if (chip.isChecked()) {
                    selectedContribPersonId = p.getId();
                    suppressContribNameWatch = true;
                    if (binding.etContribPersonName.getText() != null) binding.etContribPersonName.setText("");
                    suppressContribNameWatch = false;
                } else if (p.getId().equals(selectedContribPersonId)) {
                    selectedContribPersonId = null;
                }
            });
            binding.chipGroupContribPerson.addView(chip);
        }

        // Then add quick preset tags not yet created as PersonEntity
        for (String tag : quickTags) {
            if (addedNamesLower.contains(tag.toLowerCase(Locale.US))) continue;
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), tag, false);
            chip.setCheckable(false);
            chip.setOnClickListener(v -> {
                selectedContribPersonId = null;
                binding.chipGroupContribPerson.clearCheck();
                suppressContribNameWatch = true;
                binding.etContribPersonName.setText(tag);
                suppressContribNameWatch = false;
            });
            binding.chipGroupContribPerson.addView(chip);
        }
    }

    private void saveBillAmount() {
        if (isBusy || host == null || cycleId == null) return;
        hideError();
        long amt;
        try {
            String raw = binding.etCycleAmount.getText() != null ? binding.etCycleAmount.getText().toString().trim() : "";
            amt = Money.Companion.parseUserInput(raw, "PKR").getAmountPaisa();
            if (amt <= 0L) {
                showError("Enter an amount greater than 0.");
                return;
            }
        } catch (Throwable t) {
            showError("Enter a valid amount like 4500 or 1250.50.");
            return;
        }
        isBusy = true;
        binding.btnSaveCycleAmount.setEnabled(false);
        host.getBridge().enterBillAmount(
                cycleId,
                amt,
                null,
                u -> {
                    isBusy = false;
                    editingAmountOverride = false;
                    userEditedPayAmount = false;
                    if (binding != null) binding.btnSaveCycleAmount.setEnabled(true);
                    hideKeyboard(binding != null ? binding.getRoot() : null);
                    showSheetMessage("Bill amount saved");
                    renderCycle();
                },
                err -> {
                    isBusy = false;
                    if (binding != null) binding.btnSaveCycleAmount.setEnabled(true);
                    showError(err);
                }
        );
    }

    private void submitContribution() {
        if (isBusy || host == null || cycleId == null) return;
        hideError();

        String typedName = binding.etContribPersonName.getText() != null ? binding.etContribPersonName.getText().toString().trim() : "";
        boolean isExisting = selectedContribPersonId != null && typedName.isEmpty();
        String personRef = isExisting ? selectedContribPersonId : typedName;
        if (personRef.isEmpty()) {
            showError("Pick or type who gave money (for example, Family or Renters).");
            return;
        }
        if (selectedContribAccountId == null) {
            showError("Choose the account that received the money.");
            return;
        }
        long amt;
        try {
            String raw = binding.etContribAmount.getText() != null ? binding.etContribAmount.getText().toString().trim() : "";
            amt = Money.Companion.parseUserInput(raw, "PKR").getAmountPaisa();
            if (amt <= 0L) {
                showError("Enter an amount greater than 0.");
                return;
            }
        } catch (Throwable t) {
            showError("Enter a valid contribution amount.");
            return;
        }

        isBusy = true;
        contribDispatched = true;
        binding.btnAddContribution.setEnabled(false);
        host.getBridge().recordBillContribution(
                cycleId,
                personRef,
                isExisting,
                selectedContribAccountId,
                amt,
                null,
                contribCommandId,
                id -> {
                    isBusy = false;
                    contribCommandId = NagareBridge.nextUlid();
                    contribDispatched = false;
                    if (!isAdded() || binding == null) return;
                    binding.btnAddContribution.setEnabled(true);
                    binding.etContribAmount.setText("");
                    showSheetMessage("Recorded contribution");
                },
                err -> {
                    isBusy = false;
                    contribDispatched = false;
                    if (binding != null) binding.btnAddContribution.setEnabled(true);
                    showError(err);
                }
        );
    }

    private void refundSurplus() {
        if (isBusy || host == null || cycleId == null || liveCycle == null) return;
        long surplus = liveCycle.getSurplusPaisa();
        if (surplus <= 0L) return;
        if (!sharesLoaded && liveCycle.getTotalContributionsReceivedPaisa() > 0L) return;
        if (accounts.isEmpty()) {
            showError("Add an account first to return the extra money.");
            return;
        }

        List<BillShareDetailRow> eligible = new ArrayList<>();
        for (BillShareDetailRow s : shares) {
            if (s.getNetAdvancePaisa() > 0L) {
                eligible.add(s);
            }
        }
        // Prefer contributors who overpaid above their expected share first
        eligible.sort((a, b) -> {
            long overA = a.getNetAdvancePaisa() - a.getExpectedPaisa();
            long overB = b.getNetAdvancePaisa() - b.getExpectedPaisa();
            int cmp = Long.compare(overB, overA);
            if (cmp != 0) return cmp;
            return Long.compare(b.getNetAdvancePaisa(), a.getNetAdvancePaisa());
        });

        if (eligible.isEmpty() && !shares.isEmpty()) {
            showError("No contributor has an unspent advance left to refund.");
            return;
        }
        if (activeDialog != null && activeDialog.isShowing()) return;

        Context ctx = requireContext();
        final int[] chosenShareIdx = {0};
        final int[] chosenAcctIdx = {0};
        for (int i = 0; i < accounts.size(); i++) {
            if (accounts.get(i).getId().equals(selectedPayAccountId)) {
                chosenAcctIdx[0] = i;
                break;
            }
        }

        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = NagareUiUtils.dp(ctx, 20);
        content.setPadding(pad, NagareUiUtils.dp(ctx, 8), pad, 0);

        TextView tvSummary = new TextView(ctx);
        tvSummary.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_primary));
        tvSummary.setTextSize(14f);
        content.addView(tvSummary);

        Runnable updateSummary = () -> {
            BillShareDetailRow s = eligible.isEmpty() ? null : eligible.get(chosenShareIdx[0]);
            AccountWithBalanceRow a = accounts.get(chosenAcctIdx[0]);
            long amt = s != null ? Math.min(surplus, s.getNetAdvancePaisa()) : surplus;
            String amtFmt = NagareUiUtils.formatMoney(amt, host.currentPrefs(), host.isPrivacyMasked(), false, false);
            String who = s != null ? s.getPersonName() : "contributor";
            tvSummary.setText("Return " + amtFmt + " of extra bill money to " + who + " from " + a.getName() + ".");
        };

        if (eligible.size() > 1) {
            TextView lblP = new TextView(ctx);
            lblP.setText("RETURN TO");
            lblP.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
            lblP.setTextSize(11f);
            lblP.setTypeface(null, android.graphics.Typeface.BOLD);
            lblP.setPadding(0, NagareUiUtils.dp(ctx, 12), 0, NagareUiUtils.dp(ctx, 4));
            content.addView(lblP);

            ChipGroup cgP = new ChipGroup(ctx);
            cgP.setSingleSelection(true);
            cgP.setSelectionRequired(true);
            for (int i = 0; i < eligible.size(); i++) {
                final int idx = i;
                Chip ch = NagareUiUtils.createFilterChip(ctx, eligible.get(i).getPersonName(), i == 0);
                ch.setOnClickListener(v -> {
                    chosenShareIdx[0] = idx;
                    updateSummary.run();
                });
                cgP.addView(ch);
            }
            content.addView(cgP);
        }

        if (accounts.size() > 1) {
            TextView lblA = new TextView(ctx);
            lblA.setText("FROM ACCOUNT");
            lblA.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
            lblA.setTextSize(11f);
            lblA.setTypeface(null, android.graphics.Typeface.BOLD);
            lblA.setPadding(0, NagareUiUtils.dp(ctx, 12), 0, NagareUiUtils.dp(ctx, 4));
            content.addView(lblA);

            ChipGroup cgA = new ChipGroup(ctx);
            cgA.setSingleSelection(true);
            cgA.setSelectionRequired(true);
            for (int i = 0; i < accounts.size(); i++) {
                final int idx = i;
                Chip ch = NagareUiUtils.createFilterChip(ctx, accounts.get(i).getName(), i == chosenAcctIdx[0]);
                ch.setOnClickListener(v -> {
                    chosenAcctIdx[0] = idx;
                    updateSummary.run();
                });
                cgA.addView(ch);
            }
            content.addView(cgA);
        }

        updateSummary.run();

        activeDialog = new MaterialAlertDialogBuilder(ctx)
                .setTitle("Return extra bill money?")
                .setView(content)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Return", (d, w) -> {
                    if (isBusy || host == null || cycleId == null) return;
                    BillShareDetailRow targetShare = eligible.isEmpty() ? null : eligible.get(chosenShareIdx[0]);
                    AccountWithBalanceRow acct = accounts.get(chosenAcctIdx[0]);
                    final String targetPersonId = targetShare != null ? targetShare.getPersonId() : null;
                    final String targetPersonName = targetShare != null ? targetShare.getPersonName() : "contributor";
                    final long refundAmt = targetShare != null ? Math.min(surplus, targetShare.getNetAdvancePaisa()) : surplus;
                    if (refundAmt <= 0L) return;
                    final String amtFmt = NagareUiUtils.formatMoney(refundAmt, host.currentPrefs(), host.isPrivacyMasked(), false, false);

                    isBusy = true;
                    if (binding != null) binding.btnRefundSurplus.setEnabled(false);
                    host.getBridge().refundBillSurplus(
                            cycleId,
                            targetPersonId,
                            acct.getId(),
                            refundAmt,
                            "Returned extra bill money",
                            refundCommandId,
                            id -> {
                                isBusy = false;
                                refundCommandId = NagareBridge.nextUlid();
                                if (binding != null) binding.btnRefundSurplus.setEnabled(true);
                                showSheetMessage("Returned " + amtFmt + " to " + targetPersonName);
                            },
                            err -> {
                                isBusy = false;
                                if (binding != null) binding.btnRefundSurplus.setEnabled(true);
                                showError(err);
                            }
                    );
                })
                .setOnDismissListener(d -> activeDialog = null)
                .show();
    }

    private void submitBillPayment() {
        if (isBusy || host == null || cycleId == null || liveCycle == null) return;
        hideError();
        if (selectedPayAccountId == null) {
            showError("Choose an account to pay from.");
            return;
        }
        long payAmt;
        try {
            String raw = binding.etPayBillAmount.getText() != null ? binding.etPayBillAmount.getText().toString().trim() : "";
            payAmt = Money.Companion.parseUserInput(raw, "PKR").getAmountPaisa();
            if (payAmt <= 0L) {
                showError("Enter an amount greater than 0.");
                return;
            }
        } catch (Throwable t) {
            showError("Enter a valid payment amount.");
            return;
        }
        if (payAmt > liveCycle.getRemainingToPayPaisa()) {
            showError("Amount is higher than what's left on this bill.");
            return;
        }
        String noteStr = binding.etPayBillNote.getText() != null ? binding.etPayBillNote.getText().toString().trim() : "";
        String note = noteStr.isEmpty() ? null : noteStr;

        isBusy = true;
        binding.btnPayBillPrimary.setEnabled(false);
        host.getBridge().payBillCycle(
                cycleId,
                selectedPayAccountId,
                payAmt,
                0L,
                note,
                System.currentTimeMillis(),
                payCommandId,
                id -> {
                    isBusy = false;
                    if (!isAdded() || host == null) return;
                    dismissWithMessage("Paid " + liveCycle.getBillName());
                },
                err -> {
                    isBusy = false;
                    if (binding != null) binding.btnPayBillPrimary.setEnabled(true);
                    showError(err);
                }
        );
    }

    private void submitExternalSettlement() {
        if (isBusy || host == null || cycleId == null || liveCycle == null) return;
        hideError();
        String payer = binding.etExternalPayerName.getText() != null ? binding.etExternalPayerName.getText().toString().trim() : "";
        long userShare = 0L;
        String shareRaw = binding.etExternalUserShare.getText() != null ? binding.etExternalUserShare.getText().toString().trim() : "";
        if (!shareRaw.isEmpty()) {
            try {
                userShare = Money.Companion.parseUserInput(shareRaw, "PKR").getAmountPaisa();
                if (userShare < 0L) {
                    showError("Your share can't be negative.");
                    return;
                }
            } catch (Throwable t) {
                showError("Enter a valid amount for your share.");
                return;
            }
        }
        if (userShare > 0L && payer.isEmpty()) {
            showError("Type who paid the bill so we know who you owe.");
            return;
        }
        if (activeDialog != null && activeDialog.isShowing()) return;
        final String finalPayer = payer.isEmpty() ? null : payer;
        final long finalShare = userShare;
        String payerLabel = finalPayer != null ? finalPayer : "Someone else";
        String shareMsg = finalShare > 0L
                ? (" You'll owe " + payerLabel + " " + NagareUiUtils.formatMoney(finalShare, host.currentPrefs(), host.isPrivacyMasked(), false, false) + ".")
                : " You won't owe anything back.";
        activeDialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Mark " + liveCycle.getBillName() + " as paid?")
                .setMessage("No money will leave your accounts. " + payerLabel + " covered this bill." + shareMsg)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Mark as paid", (d, w) -> {
                    if (isBusy || host == null || cycleId == null || liveCycle == null) return;
                    isBusy = true;
                    if (binding != null) binding.btnMarkExternalPaid.setEnabled(false);
                    host.getBridge().markBillExternallySettled(
                            cycleId,
                            finalPayer,
                            false,
                            finalShare,
                            null,
                            externalCommandId,
                            u -> {
                                isBusy = false;
                                if (!isAdded() || host == null) return;
                                dismissWithMessage("Marked " + liveCycle.getBillName() + " as paid");
                            },
                            err -> {
                                isBusy = false;
                                if (binding != null) binding.btnMarkExternalPaid.setEnabled(true);
                                showError(err);
                            }
                    );
                })
                .setOnDismissListener(d -> activeDialog = null)
                .show();
    }

    private void toggleSkip() {
        if (isBusy || host == null || cycleId == null || liveCycle == null) return;
        final boolean nextSkipped = !liveCycle.isSkipped();
        if (!nextSkipped) {
            runSkip(false);
            return;
        }
        if (activeDialog != null && activeDialog.isShowing()) return;
        String mon = MONTH_FMT.format(LocalDate.ofEpochDay(liveCycle.getDueEpochDay()));
        activeDialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Skip " + mon + " " + liveCycle.getBillName() + "?")
                .setMessage("You won't be asked to pay this cycle. You can restore it anytime.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Skip", (d, w) -> runSkip(true))
                .setOnDismissListener(d -> activeDialog = null)
                .show();
    }

    private void runSkip(boolean nextSkipped) {
        if (isBusy || host == null || cycleId == null) return;
        isBusy = true;
        host.getBridge().skipBillCycle(
                cycleId,
                nextSkipped,
                u -> {
                    isBusy = false;
                    if (!isAdded() || host == null) return;
                    dismissWithMessage(nextSkipped ? "Skipped this bill cycle" : "Restored bill cycle");
                },
                err -> {
                    isBusy = false;
                    showError(err);
                }
        );
    }

    private void showError(@NonNull String msg) {
        if (binding == null) return;
        binding.tvCycleError.setText(msg);
        binding.tvCycleError.setVisibility(View.VISIBLE);
        scrollViewIntoSight(binding.billCycleScroll, binding.tvCycleError);
    }

    private void hideError() {
        if (binding == null) return;
        binding.tvCycleError.setVisibility(View.GONE);
    }

    @Override
    public void onDestroyView() {
        if (activeDialog != null && activeDialog.isShowing()) {
            activeDialog.dismiss();
        }
        activeDialog = null;
        super.onDestroyView();
        binding = null;
    }
}
