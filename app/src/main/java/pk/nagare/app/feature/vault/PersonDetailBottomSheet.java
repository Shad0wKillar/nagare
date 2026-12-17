package pk.nagare.app.feature.vault;

import android.content.Context;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import pk.nagare.app.R;
import pk.nagare.app.bridge.NagareBridge;
import pk.nagare.app.data.UserPreferences;
import pk.nagare.app.databinding.SheetPersonDetailBinding;
import pk.nagare.app.ui.BaseNagareBottomSheet;
import pk.nagare.app.ui.LedgerJumpRequest;
import pk.nagare.app.ui.NagareHost;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.database.dao.OpenIouRow;
import pk.nagare.core.database.dao.PersonBalanceRow;
import pk.nagare.core.database.dao.TransactionSummaryRow;
import pk.nagare.core.database.entity.IouInstallmentEntity;
import pk.nagare.core.database.entity.PersonEntity;
import pk.nagare.core.database.entity.PersonNoteEntity;
import pk.nagare.core.model.InstallmentPlanSummary;
import pk.nagare.core.model.InstallmentScheduleCalculator;
import pk.nagare.core.model.PlannedInstallment;
import pk.nagare.core.model.TransactionType;

/**
 * Full Person & Installment Hub bottom sheet.
 * Shows live balances, opposing balance offset, installment plans with progress bars and 1-tap next-payment,
 * dated personal notes, and clickable recent history in a single NestedScrollView (zero nested-RV drag fights).
 */
public final class PersonDetailBottomSheet extends BaseNagareBottomSheet {

    private static final String ARG_PERSON_ID = "person_id";

    public static PersonDetailBottomSheet newInstance(@NonNull String personId) {
        PersonDetailBottomSheet sheet = new PersonDetailBottomSheet();
        Bundle args = new Bundle();
        args.putString(ARG_PERSON_ID, personId);
        sheet.setArguments(args);
        return sheet;
    }

    private SheetPersonDetailBinding binding;
    @Nullable private String personId;
    @Nullable private PersonEntity personEntity;
    @Nullable private PersonBalanceRow balanceRow;
    private List<OpenIouRow> openIous = Collections.emptyList();
    private List<IouInstallmentEntity> allInstallments = Collections.emptyList();
    private List<PersonNoteEntity> personNotes = Collections.emptyList();
    private List<TransactionSummaryRow> historyRows = Collections.emptyList();
    private boolean isOffsetting = false;
    private boolean isNavigatingAway = false;
    @Nullable private AlertDialog activeDialog = null;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getArguments() != null) {
            personId = getArguments().getString(ARG_PERSON_ID);
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = SheetPersonDetailBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (host == null || personId == null) {
            dismissAllowingStateLoss();
            return;
        }
        configureSheetKeyboard(binding.personDetailScroll, null);
        binding.etNewPersonNote.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (binding != null) binding.tilNewPersonNote.setError(null);
            }
        });

        binding.btnEditPerson.setOnClickListener(v -> showEditPersonDialog());
        binding.btnPersonLendBorrow.setOnClickListener(v -> {
            if (isNavigatingAway || host == null || personId == null) return;
            isNavigatingAway = true;
            NagareHost h = host;
            String pid = personId;
            dismissAllowingStateLoss();
            h.openQuickAddForPerson(pid);
        });
        binding.btnPersonRecordPayment.setOnClickListener(v -> {
            if (isNavigatingAway || host == null || personId == null) return;
            isNavigatingAway = true;
            NagareHost h = host;
            String pid = personId;
            dismissAllowingStateLoss();
            h.openRecordIouPayment(pid, null);
        });
        binding.btnAddPersonNote.setOnClickListener(v -> addNewNote());
        binding.btnViewAllPersonActivity.setOnClickListener(v -> {
            if (isNavigatingAway || host == null || personId == null) return;
            isNavigatingAway = true;
            NagareHost h = host;
            String pid = personId;
            String pname = personEntity != null ? personEntity.getDisplayName()
                    : (balanceRow != null ? balanceRow.getDisplayName() : "Person");
            dismissAllowingStateLoss();
            h.navigateToLedger(
                    new LedgerJumpRequest(
                            System.nanoTime(),
                            null,
                            null,
                            null,
                            pid,
                            pname,
                            "All",
                            "All Time",
                            null,
                            null,
                            null,
                            true,
                            false
                    ),
                    false
            );
        });

        host.getPeopleLive().observe(getViewLifecycleOwner(), list -> {
            if (list == null) return;
            for (PersonEntity p : list) {
                if (personId.equals(p.getId())) {
                    personEntity = p;
                    renderHeader();
                    break;
                }
            }
        });

        host.getPeopleBalancesLive().observe(getViewLifecycleOwner(), list -> {
            if (list == null) return;
            for (PersonBalanceRow r : list) {
                if (personId.equals(r.getId())) {
                    balanceRow = r;
                    renderBalanceSummary();
                    break;
                }
            }
        });

        host.getBridge().observeOpenIousWithRemaining(personId).observe(getViewLifecycleOwner(), list -> {
            openIous = list != null ? list : Collections.emptyList();
            renderOpenLoans();
        });

        host.getBridge().observeInstallmentsForPerson(personId).observe(getViewLifecycleOwner(), list -> {
            allInstallments = list != null ? list : Collections.emptyList();
            renderOpenLoans();
        });

        host.getBridge().observePersonNotes(personId).observe(getViewLifecycleOwner(), list -> {
            personNotes = list != null ? list : Collections.emptyList();
            renderNotes();
        });

        host.getBridge().observeTransactionsExtended(
                null, null, null, personId, false, false, false, null, null, null, 15
        ).observe(getViewLifecycleOwner(), list -> {
            historyRows = list != null ? list : Collections.emptyList();
            renderHistory();
        });

        host.getPrefsLive().observe(getViewLifecycleOwner(), p -> renderAll());
        host.getPrivacyMaskedLive().observe(getViewLifecycleOwner(), m -> renderAll());
    }

    private void renderAll() {
        renderHeader();
        renderBalanceSummary();
        renderOpenLoans();
        renderNotes();
        renderHistory();
    }

    private void renderHeader() {
        if (binding == null) return;
        String name = personEntity != null ? personEntity.getDisplayName()
                : (balanceRow != null ? balanceRow.getDisplayName() : "Person");
        binding.tvPersonName.setText(name);

        StringBuilder meta = new StringBuilder();
        if (personEntity != null && personEntity.getNormalizedPhone() != null && !personEntity.getNormalizedPhone().trim().isEmpty()) {
            meta.append(personEntity.getNormalizedPhone().trim());
        }
        if (personEntity != null && personEntity.getNotes() != null && !personEntity.getNotes().trim().isEmpty()) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append(personEntity.getNotes().trim());
        }
        if (meta.length() > 0) {
            binding.tvPersonContactMeta.setText(meta.toString());
            binding.tvPersonContactMeta.setVisibility(View.VISIBLE);
        } else {
            binding.tvPersonContactMeta.setVisibility(View.GONE);
        }
    }

    private void renderBalanceSummary() {
        if (binding == null || host == null) return;
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();
        long rec = balanceRow != null ? balanceRow.getReceivablePaisa() : 0L;
        long pay = balanceRow != null ? balanceRow.getPayablePaisa() : 0L;
        long held = balanceRow != null ? balanceRow.getHeldForBillsPaisa() : 0L;
        String name = personEntity != null ? personEntity.getDisplayName()
                : (balanceRow != null ? balanceRow.getDisplayName() : "They");

        boolean hasOpen = rec > 0L || pay > 0L;
        binding.btnPersonRecordPayment.setVisibility(hasOpen ? View.VISIBLE : View.GONE);

        if (!hasOpen) {
            binding.tvPersonBalancePrimary.setText(held > 0L ? "Nothing owed" : "All settled");
            binding.tvPersonBalancePrimary.setTextColor(ContextCompat.getColor(requireContext(), R.color.nagare_text_secondary));
            binding.tvPersonBalanceSecondary.setVisibility(View.GONE);
        } else if (rec > 0L && pay == 0L) {
            binding.tvPersonBalancePrimary.setText("Owes you " + NagareUiUtils.formatMoney(rec, prefs, masked, false, false));
            binding.tvPersonBalancePrimary.setTextColor(ContextCompat.getColor(requireContext(), R.color.nagare_inflow));
            binding.tvPersonBalanceSecondary.setVisibility(View.GONE);
        } else if (pay > 0L && rec == 0L) {
            binding.tvPersonBalancePrimary.setText("You owe " + NagareUiUtils.formatMoney(pay, prefs, masked, false, false));
            binding.tvPersonBalancePrimary.setTextColor(ContextCompat.getColor(requireContext(), R.color.nagare_outflow));
            binding.tvPersonBalanceSecondary.setVisibility(View.GONE);
        } else {
            long net = rec - pay;
            String netText = net >= 0L
                    ? "Net: Owes you " + NagareUiUtils.formatMoney(net, prefs, masked, false, false)
                    : "Net: You owe " + NagareUiUtils.formatMoney(-net, prefs, masked, false, false);
            binding.tvPersonBalancePrimary.setText(netText);
            binding.tvPersonBalancePrimary.setTextColor(ContextCompat.getColor(requireContext(), net >= 0L ? R.color.nagare_inflow : R.color.nagare_outflow));
            binding.tvPersonBalanceSecondary.setText(
                    "Owes you " + NagareUiUtils.formatMoney(rec, prefs, masked, false, false)
                            + " · You owe " + NagareUiUtils.formatMoney(pay, prefs, masked, false, false)
            );
            binding.tvPersonBalanceSecondary.setVisibility(View.VISIBLE);
        }

        if (held > 0L) {
            binding.tvPersonHeldForBills.setText("Holding " + NagareUiUtils.formatMoney(held, prefs, masked, false, false) + " from " + name + " for bills");
            binding.tvPersonHeldForBills.setVisibility(View.VISIBLE);
        } else {
            binding.tvPersonHeldForBills.setVisibility(View.GONE);
        }

        // Opposing balance offset card
        if (rec > 0L && pay > 0L) {
            long offsetAmt = Math.min(rec, pay);
            String recFmt = NagareUiUtils.formatMoney(rec, prefs, masked, false, false);
            String payFmt = NagareUiUtils.formatMoney(pay, prefs, masked, false, false);
            String offFmt = NagareUiUtils.formatMoney(offsetAmt, prefs, masked, false, false);
            binding.tvPersonOffsetPrompt.setText(name + " owes you " + recFmt + " and you owe " + name + " " + payFmt + ".");
            binding.btnPersonOffset.setText("Cancel out " + offFmt);
            binding.btnPersonOffset.setEnabled(!isOffsetting);
            binding.cardPersonOffset.setVisibility(View.VISIBLE);
            binding.btnPersonOffset.setOnClickListener(v -> confirmOffset(offsetAmt, offFmt));
        } else {
            binding.cardPersonOffset.setVisibility(View.GONE);
        }
    }

    private void confirmOffset(long offsetAmtPaisa, @NonNull String offsetFmt) {
        if (isOffsetting || host == null || personId == null) return;
        if (activeDialog != null && activeDialog.isShowing()) return;
        final String commandId = NagareBridge.nextUlid();
        activeDialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Cancel out " + offsetFmt + "?")
                .setMessage("This lowers both balances by " + offsetFmt + " without moving cash between accounts.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Cancel out", (d, w) -> {
                    if (isOffsetting || host == null || personId == null) return;
                    isOffsetting = true;
                    if (binding != null) binding.btnPersonOffset.setEnabled(false);
                    host.getBridge().offsetOpposingIous(
                            personId,
                            offsetAmtPaisa,
                            "Balanced out opposing amounts",
                            commandId,
                            id -> {
                                isOffsetting = false;
                                if (binding != null) binding.btnPersonOffset.setEnabled(true);
                                showSheetMessage("Cancelled out " + offsetFmt);
                            },
                            err -> {
                                isOffsetting = false;
                                if (binding != null) binding.btnPersonOffset.setEnabled(true);
                                showSheetMessage(err);
                            }
                    );
                })
                .setOnDismissListener(d -> activeDialog = null)
                .show();
    }

    private void renderOpenLoans() {
        if (binding == null || host == null) return;
        binding.layoutOpenLoans.removeAllViews();
        if (openIous.isEmpty()) {
            binding.tvOpenLoansHeader.setVisibility(View.GONE);
            binding.layoutOpenLoans.setVisibility(View.GONE);
            return;
        }
        binding.tvOpenLoansHeader.setVisibility(View.VISIBLE);
        binding.layoutOpenLoans.setVisibility(View.VISIBLE);

        // Group installments by originTransactionId
        Map<String, List<PlannedInstallment>> planMap = new HashMap<>();
        for (IouInstallmentEntity e : allInstallments) {
            planMap.computeIfAbsent(e.getOriginTransactionId(), k -> new ArrayList<>())
                    .add(new PlannedInstallment(e.getInstallmentNo(), e.getDueEpochDay(), e.getPrincipalPaisa(), e.getNotes()));
        }

        Context ctx = requireContext();
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();

        for (OpenIouRow iou : openIous) {
            MaterialCardView card = new MaterialCardView(ctx);
            card.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.nagare_surface));
            card.setStrokeColor(ContextCompat.getColor(ctx, R.color.nagare_border));
            card.setStrokeWidth(NagareUiUtils.dp(ctx, 1));
            card.setRadius(NagareUiUtils.dp(ctx, 14));
            card.setCardElevation(0f);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.bottomMargin = NagareUiUtils.dp(ctx, 8);

            LinearLayout box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(NagareUiUtils.dp(ctx, 12), NagareUiUtils.dp(ctx, 12), NagareUiUtils.dp(ctx, 12), NagareUiUtils.dp(ctx, 12));

            boolean theyOwe = TransactionType.IOU_GIVEN.name().equals(iou.getType());
            String dirLabel = theyOwe ? "Owes you" : "You owe";
            String note = iou.getNote() != null && !iou.getNote().trim().isEmpty() ? iou.getNote().trim() : dirLabel;

            LinearLayout top = new LinearLayout(ctx);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            TextView tvTitle = new TextView(ctx);
            tvTitle.setText(note);
            tvTitle.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_primary));
            tvTitle.setTextSize(14f);
            tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);
            top.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvRem = new TextView(ctx);
            tvRem.setText(NagareUiUtils.formatMoney(iou.getRemainingPaisa(), prefs, masked, false, false) + " left");
            tvRem.setTextColor(ContextCompat.getColor(ctx, theyOwe ? R.color.nagare_inflow : R.color.nagare_outflow));
            tvRem.setTextSize(13f);
            tvRem.setFontFeatureSettings("tnum");
            tvRem.setTypeface(null, android.graphics.Typeface.BOLD);
            top.addView(tvRem);
            box.addView(top);

            List<PlannedInstallment> planned = planMap.get(iou.getOriginTransactionId());
            long suggestedPayPaisa = iou.getRemainingPaisa();
            String actionLabel;

            if (planned != null && !planned.isEmpty()) {
                long allocated = Math.max(0L, iou.getSettledPaisa());
                InstallmentPlanSummary summary = InstallmentScheduleCalculator.INSTANCE.computeProgress(planned, allocated);

                LinearProgressIndicator bar = new LinearProgressIndicator(ctx);
                bar.setMax(Math.max(1, summary.getTotalCount()));
                bar.setProgress(summary.getPaidCount());
                bar.setTrackCornerRadius(NagareUiUtils.dp(ctx, 4));
                bar.setIndicatorColor(ContextCompat.getColor(ctx, theyOwe ? R.color.nagare_inflow : R.color.nagare_primary));
                bar.setTrackColor(ContextCompat.getColor(ctx, R.color.nagare_surface_elevated));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                blp.topMargin = NagareUiUtils.dp(ctx, 8);
                box.addView(bar, blp);

                TextView tvProg = new TextView(ctx);
                StringBuilder progText = new StringBuilder();
                progText.append(summary.getPaidCount()).append(" of ").append(summary.getTotalCount()).append(" payments done");
                if (summary.getNextInstallmentNo() != null) {
                    suggestedPayPaisa = Math.min(summary.getNextRemainingPaisa(), iou.getRemainingPaisa());
                    String nextFmt = NagareUiUtils.formatMoney(suggestedPayPaisa, prefs, masked, false, false);
                    progText.append(" · ").append(nextFmt).append(" due on payment ").append(summary.getNextInstallmentNo());
                    if (summary.getNextDueEpochDay() != null) {
                        progText.append(" (").append(NagareUiUtils.formatEpochDay(summary.getNextDueEpochDay())).append(")");
                    }
                }
                tvProg.setText(progText.toString());
                tvProg.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
                tvProg.setTextSize(12f);
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                plp.topMargin = NagareUiUtils.dp(ctx, 6);
                box.addView(tvProg, plp);

                actionLabel = (theyOwe ? "Receive " : "Pay ") + NagareUiUtils.formatMoney(suggestedPayPaisa, prefs, masked, false, false);
            } else {
                TextView tvSub = new TextView(ctx);
                String totalFmt = NagareUiUtils.formatMoney(iou.getAmountPaisa(), prefs, masked, false, false);
                tvSub.setText(dirLabel + " · Originally " + totalFmt + " · " + NagareUiUtils.formatRelativeDayTime(iou.getOccurredAtEpochMs()));
                tvSub.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
                tvSub.setTextSize(12f);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                slp.topMargin = NagareUiUtils.dp(ctx, 4);
                box.addView(tvSub, slp);

                actionLabel = theyOwe ? "Receive payment" : "Pay back";
            }

            MaterialButton btnPay = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            btnPay.setText(actionLabel);
            btnPay.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_primary));
            btnPay.setInsetTop(0);
            btnPay.setInsetBottom(0);
            btnPay.setMinHeight(NagareUiUtils.dp(ctx, 38));
            btnPay.setTextSize(12f);
            LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            btnLp.topMargin = NagareUiUtils.dp(ctx, 8);
            btnPay.setOnClickListener(v -> {
                if (isNavigatingAway || host == null || personId == null) return;
                isNavigatingAway = true;
                NagareHost h = host;
                String pid = personId;
                String oid = iou.getOriginTransactionId();
                dismissAllowingStateLoss();
                h.openRecordIouPayment(pid, oid);
            });
            box.addView(btnPay, btnLp);

            card.addView(box);
            binding.layoutOpenLoans.addView(card, clp);
        }
    }

    private void addNewNote() {
        if (binding == null || host == null || personId == null) return;
        String body = binding.etNewPersonNote.getText() != null ? binding.etNewPersonNote.getText().toString().trim() : "";
        if (body.isEmpty()) {
            binding.tilNewPersonNote.setError("Write a note first.");
            binding.etNewPersonNote.requestFocus();
            scrollViewIntoSight(binding.personDetailScroll, binding.tilNewPersonNote);
            return;
        }
        binding.tilNewPersonNote.setError(null);
        binding.btnAddPersonNote.setEnabled(false);
        host.getBridge().addPersonNote(
                personId,
                body,
                id -> {
                    if (!isAdded() || binding == null) return;
                    binding.btnAddPersonNote.setEnabled(true);
                    binding.etNewPersonNote.setText("");
                    hideKeyboard(binding.etNewPersonNote);
                },
                err -> {
                    if (!isAdded() || binding == null) return;
                    binding.btnAddPersonNote.setEnabled(true);
                    showSheetMessage(err);
                }
        );
    }

    private void renderNotes() {
        if (binding == null) return;
        binding.layoutPersonNotesList.removeAllViews();
        Context ctx = requireContext();
        for (PersonNoteEntity note : personNotes) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(NagareUiUtils.dp(ctx, 10), NagareUiUtils.dp(ctx, 8), NagareUiUtils.dp(ctx, 6), NagareUiUtils.dp(ctx, 8));
            row.setBackgroundColor(ContextCompat.getColor(ctx, R.color.nagare_surface_elevated));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = NagareUiUtils.dp(ctx, 6);

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);

            TextView tvBody = new TextView(ctx);
            tvBody.setText(note.getBody());
            tvBody.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_primary));
            tvBody.setTextSize(13f);
            col.addView(tvBody);

            TextView tvDate = new TextView(ctx);
            tvDate.setText(NagareUiUtils.formatRelativeDayTime(note.getCreatedAtEpochMs()));
            tvDate.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_muted));
            tvDate.setTextSize(11f);
            col.addView(tvDate);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            MaterialButton btnDel = new MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            btnDel.setBackgroundColor(Color.TRANSPARENT);
            btnDel.setStrokeWidth(0);
            btnDel.setInsetTop(0);
            btnDel.setInsetBottom(0);
            btnDel.setText("Remove");
            btnDel.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_outflow));
            btnDel.setTextSize(12f);
            btnDel.setMinWidth(0);
            btnDel.setMinimumWidth(0);
            btnDel.setPadding(NagareUiUtils.dp(ctx, 8), 0, NagareUiUtils.dp(ctx, 8), 0);
            btnDel.setOnClickListener(v -> {
                if (activeDialog != null && activeDialog.isShowing()) return;
                activeDialog = new MaterialAlertDialogBuilder(ctx)
                        .setTitle("Remove note?")
                        .setMessage("This note will be permanently removed.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Remove", (d, w) -> {
                            btnDel.setEnabled(false);
                            host.getBridge().deletePersonNote(
                                    note.getId(),
                                    u -> {},
                                    err -> {
                                        btnDel.setEnabled(true);
                                        showSheetMessage(err);
                                    }
                            );
                        })
                        .setOnDismissListener(d -> activeDialog = null)
                        .show();
            });
            row.addView(btnDel);

            binding.layoutPersonNotesList.addView(row, rlp);
        }
    }

    private void renderHistory() {
        if (binding == null || host == null) return;
        binding.layoutPersonHistory.removeAllViews();
        binding.tvPersonHistoryEmpty.setVisibility(historyRows.isEmpty() ? View.VISIBLE : View.GONE);
        if (historyRows.isEmpty()) return;

        Context ctx = requireContext();
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();

        for (TransactionSummaryRow row : historyRows) {
            LinearLayout item = new LinearLayout(ctx);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(0, NagareUiUtils.dp(ctx, 10), 0, NagareUiUtils.dp(ctx, 10));

            LinearLayout left = new LinearLayout(ctx);
            left.setOrientation(LinearLayout.VERTICAL);

            String title = NagareUiUtils.titleFor(row);
            TextView tvT = new TextView(ctx);
            tvT.setText(title);
            tvT.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_primary));
            tvT.setTextSize(14f);
            tvT.setTypeface(null, android.graphics.Typeface.BOLD);
            left.addView(tvT);

            TextView tvSub = new TextView(ctx);
            tvSub.setText(NagareUiUtils.subtitleFor(row, title, prefs, masked) + " · " + NagareUiUtils.formatRelativeDayTime(row.getOccurredAtEpochMs()));
            tvSub.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
            tvSub.setTextSize(12f);
            left.addView(tvSub);
            item.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            long disp = NagareUiUtils.displayAmountPaisa(row);
            TextView tvAmt = new TextView(ctx);
            tvAmt.setText(NagareUiUtils.formatMoney(disp, prefs, masked, false, disp > 0L));
            tvAmt.setTextColor(NagareUiUtils.amountColor(ctx, row));
            tvAmt.setTextSize(14f);
            tvAmt.setFontFeatureSettings("tnum");
            tvAmt.setTypeface(null, android.graphics.Typeface.BOLD);
            item.addView(tvAmt);

            item.setOnClickListener(v -> {
                if (isNavigatingAway || host == null) return;
                isNavigatingAway = true;
                NagareHost h = host;
                String tid = row.getId();
                dismissAllowingStateLoss();
                h.openTransactionDetailById(tid);
            });
            binding.layoutPersonHistory.addView(item);
        }
    }

    private void showEditPersonDialog() {
        if (personEntity == null || host == null) return;
        if (activeDialog != null && activeDialog.isShowing()) return;
        Context ctx = requireContext();
        LinearLayout form = new LinearLayout(ctx);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = NagareUiUtils.dp(ctx, 20);
        form.setPadding(pad, NagareUiUtils.dp(ctx, 10), pad, 0);

        EditText etName = new EditText(ctx);
        etName.setHint("Name");
        etName.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        etName.setText(personEntity.getDisplayName());
        form.addView(etName);

        EditText etPhone = new EditText(ctx);
        etPhone.setHint("Phone (optional)");
        etPhone.setInputType(InputType.TYPE_CLASS_PHONE);
        if (personEntity.getNormalizedPhone() != null) etPhone.setText(personEntity.getNormalizedPhone());
        form.addView(etPhone);

        EditText etInfo = new EditText(ctx);
        etInfo.setHint("About / relationship (optional)");
        etInfo.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        if (personEntity.getNotes() != null) etInfo.setText(personEntity.getNotes());
        form.addView(etInfo);

        ScrollView scroll = new ScrollView(ctx);
        scroll.addView(form);

        AlertDialog dialog = new MaterialAlertDialogBuilder(ctx)
                .setTitle("Edit person")
                .setView(scroll)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", null)
                .setOnDismissListener(d -> activeDialog = null)
                .create();
        activeDialog = dialog;
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = etName.getText().toString().trim();
            if (name.isEmpty()) {
                etName.setError("Name can't be empty");
                return;
            }
            String phone = etPhone.getText().toString().trim();
            String notes = etInfo.getText().toString().trim();
            v.setEnabled(false);
            host.getBridge().updatePerson(
                    personEntity.getId(),
                    name,
                    phone.isEmpty() ? null : phone,
                    notes.isEmpty() ? null : notes,
                    u -> {
                        dialog.dismiss();
                        showSheetMessage("Saved " + name);
                    },
                    err -> {
                        v.setEnabled(true);
                        etName.setError(err);
                    }
            );
        });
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
