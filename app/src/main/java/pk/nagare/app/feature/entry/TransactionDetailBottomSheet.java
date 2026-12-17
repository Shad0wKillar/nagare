package pk.nagare.app.feature.entry;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LiveData;

import com.google.android.material.chip.Chip;
import com.google.android.material.datepicker.MaterialDatePicker;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;

import pk.nagare.app.R;
import pk.nagare.app.databinding.SheetTransactionDetailBinding;
import pk.nagare.app.ui.BaseNagareBottomSheet;
import pk.nagare.app.ui.LedgerJumpRequest;
import pk.nagare.app.ui.NagareHost;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.database.dao.AccountWithBalanceRow;
import pk.nagare.core.database.dao.TransactionSummaryRow;
import pk.nagare.core.database.entity.CategoryEntity;
import pk.nagare.core.database.entity.IouInstallmentEntity;
import pk.nagare.core.model.KarachiCalendar;
import pk.nagare.core.model.Money;
import pk.nagare.core.model.MoneyFormatter;
import pk.nagare.core.model.TransactionType;

/**
 * Live-observed Transaction Detail sheet.
 * Opens in calm read-only mode showing full selectable multi-line notes, interactive links
 * (Account, Person, Bill, Installment Plan), and collapsible More details (Fee, Ref, Original SMS).
 * Tapping Edit switches cleanly into in-place editing backed by atomic editTransaction.
 */
public final class TransactionDetailBottomSheet extends BaseNagareBottomSheet {

    private static final String ARG_ID = "id";
    private static final String TAG_PICK_EDIT_DATE = "txn_edit_date";

    public static TransactionDetailBottomSheet newInstance(@NonNull TransactionSummaryRow row) {
        return newInstance(row.getId());
    }

    public static TransactionDetailBottomSheet newInstance(@NonNull String transactionId) {
        TransactionDetailBottomSheet sheet = new TransactionDetailBottomSheet();
        Bundle b = new Bundle();
        b.putString(ARG_ID, transactionId);
        sheet.setArguments(b);
        return sheet;
    }

    private SheetTransactionDetailBinding binding;
    @Nullable private String txnId;
    @Nullable private TransactionSummaryRow liveRow;

    private boolean editMode = false;
    private boolean moreExpanded = false;
    private boolean editInitialized = false;
    private boolean isSaving = false;
    @Nullable private String loadedRawSmsForId = null;

    @Nullable private String editAccountId = null;
    @Nullable private String editCounterAccountId = null;
    @Nullable private String editCategoryId = null;
    private long editOccurredEpochMs = 0L;

    private List<AccountWithBalanceRow> accounts = Collections.emptyList();
    private List<CategoryEntity> categories = Collections.emptyList();
    @Nullable private LiveData<List<IouInstallmentEntity>> planInstallmentsLive = null;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getArguments() != null) {
            txnId = getArguments().getString(ARG_ID);
        }
        if (savedInstanceState != null) {
            editMode = savedInstanceState.getBoolean("editMode", false);
            moreExpanded = savedInstanceState.getBoolean("moreExpanded", false);
            editInitialized = savedInstanceState.getBoolean("editInitialized", false);
            editAccountId = savedInstanceState.getString("editAccountId");
            editCounterAccountId = savedInstanceState.getString("editCounterAccountId");
            editCategoryId = savedInstanceState.getString("editCategoryId");
            editOccurredEpochMs = savedInstanceState.getLong("editOccurredEpochMs", 0L);
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("editMode", editMode);
        outState.putBoolean("moreExpanded", moreExpanded);
        outState.putBoolean("editInitialized", editInitialized);
        outState.putString("editAccountId", editAccountId);
        outState.putString("editCounterAccountId", editCounterAccountId);
        outState.putString("editCategoryId", editCategoryId);
        outState.putLong("editOccurredEpochMs", editOccurredEpochMs);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = SheetTransactionDetailBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (host == null || txnId == null) {
            dismissAllowingStateLoss();
            return;
        }
        configureSheetKeyboard(binding.txnDetailScroll, null);

        MaterialDatePicker<Long> existingPicker = (MaterialDatePicker<Long>) getChildFragmentManager().findFragmentByTag(TAG_PICK_EDIT_DATE);
        if (existingPicker != null) {
            existingPicker.clearOnPositiveButtonClickListeners();
            existingPicker.addOnPositiveButtonClickListener(this::onEditDatePicked);
        }

        binding.etEditAmount.setKeyListener(NagareUiUtils.createDecimalKeyListener(false));
        binding.etEditFee.setKeyListener(NagareUiUtils.createDecimalKeyListener(false));

        binding.btnDetailEditToggle.setOnClickListener(v -> enterEditMode());
        binding.btnDetailCancelEdit.setOnClickListener(v -> {
            editMode = false;
            editInitialized = false;
            hideKeyboard(binding.getRoot());
            applyModeVisibility();
        });
        binding.btnDetailSave.setOnClickListener(v -> performSave());
        binding.btnDetailDelete.setOnClickListener(v -> confirmAndDelete());
        binding.btnDetailMoreToggle.setOnClickListener(v -> {
            moreExpanded = !moreExpanded;
            applyMoreVisibility();
        });
        binding.chipEditDate.setOnClickListener(v -> openEditDatePicker());

        host.getAccountsLive().observe(getViewLifecycleOwner(), list -> {
            accounts = list != null ? list : Collections.emptyList();
            if (editMode) rebuildEditChips();
        });
        host.getCategoriesLive().observe(getViewLifecycleOwner(), list -> {
            categories = list != null ? list : Collections.emptyList();
            if (editMode) rebuildEditChips();
        });

        host.getBridge().observeTransactionSummaryById(txnId).observe(getViewLifecycleOwner(), row -> {
            if (row == null) {
                dismissAllowingStateLoss();
                return;
            }
            liveRow = row;
            renderViewMode(row);
            if (editMode) {
                if (!editInitialized) {
                    populateEditFields(row);
                } else {
                    updateEditDateChip();
                }
            }
            applyModeVisibility();
        });
    }

    private void renderViewMode(@NonNull TransactionSummaryRow row) {
        if (binding == null || host == null) return;

        binding.tvDetailTypeLabel.setText(friendlyTypeLabel(row));
        boolean isSms = "SMS_REGEX".equals(row.getSource()) || "NOTIFICATION".equals(row.getSource());
        binding.tvDetailSmsTag.setVisibility(isSms ? View.VISIBLE : View.GONE);

        long disp = NagareUiUtils.displayAmountPaisa(row);
        boolean showPlus = TransactionType.INFLOW.name().equals(row.getType())
                || (disp > 0L && !TransactionType.TRANSFER.name().equals(row.getType()));
        binding.tvDetailAmount.setText(NagareUiUtils.formatMoney(disp, host.currentPrefs(), host.isPrivacyMasked(), false, showPlus));
        binding.tvDetailAmount.setTextColor(NagareUiUtils.amountColor(requireContext(), row));
        binding.tvDetailDateTime.setText(NagareUiUtils.formatRelativeDayTime(row.getOccurredAtEpochMs()));

        String note = row.getNote() != null ? row.getNote().trim() : "";
        if (!note.isEmpty()) {
            binding.tvDetailNoteBody.setText(note);
            binding.tvDetailNoteBody.setTextColor(ContextCompat.getColor(requireContext(), R.color.nagare_text_primary));
            binding.tvDetailNoteBody.setTextIsSelectable(true);
            binding.tvDetailNoteBody.setOnClickListener(null);
            binding.cardDetailNote.setOnClickListener(null);
        } else {
            binding.tvDetailNoteBody.setText("No note added · Tap to add one");
            binding.tvDetailNoteBody.setTextColor(ContextCompat.getColor(requireContext(), R.color.nagare_text_secondary));
            binding.tvDetailNoteBody.setTextIsSelectable(false);
            binding.tvDetailNoteBody.setOnClickListener(v -> enterEditMode(true));
            binding.cardDetailNote.setOnClickListener(v -> enterEditMode(true));
        }

        // Interactive details rows
        binding.layoutDetailRows.removeAllViews();
        if (row.getAccountId() != null) {
            String acctLabel = TransactionType.TRANSFER.name().equals(row.getType()) ? "From account" : "Account";
            addDetailRow(acctLabel, NagareUiUtils.accountDisplayName(row.getAccountId(), row.getAccountName()), true, v -> {
                String aid = row.getAccountId();
                NagareHost h = host;
                dismissAllowingStateLoss();
                h.navigateToLedger(
                        new LedgerJumpRequest(System.nanoTime(), aid, null, null, null, null, "All", "All Time", null, null, null, true, false),
                        false
                );
            });
        } else {
            addDetailRow("Account", "No account (paid directly)", false, null);
        }

        if (row.getCounterAccountId() != null && row.getCounterAccountName() != null) {
            addDetailRow("To account", row.getCounterAccountName(), true, v -> {
                String cid = row.getCounterAccountId();
                NagareHost h = host;
                dismissAllowingStateLoss();
                h.navigateToLedger(
                        new LedgerJumpRequest(System.nanoTime(), cid, null, null, null, null, "All", "All Time", null, null, null, true, false),
                        false
                );
            });
        }

        if (row.getCategoryName() != null && !row.getCategoryName().trim().isEmpty()) {
            addDetailRow("Category", row.getCategoryName().trim(), false, null);
        }

        if (row.getMerchant() != null && !row.getMerchant().trim().isEmpty()) {
            addDetailRow("Merchant", row.getMerchant().trim(), false, null);
        }

        if (row.getPersonId() != null && row.getPersonName() != null) {
            addDetailRow("Person", row.getPersonName(), true, v -> {
                String pid = row.getPersonId();
                NagareHost h = host;
                dismissAllowingStateLoss();
                h.openPersonDetail(pid);
            });
        }

        if (row.getBillName() != null && !row.getBillName().trim().isEmpty()) {
            addDetailRow("Bill", row.getBillName().trim(), row.getBillCycleId() != null, v -> {
                if (row.getBillCycleId() == null) return;
                String cid = row.getBillCycleId();
                NagareHost h = host;
                dismissAllowingStateLoss();
                h.openBillCycleAction(cid);
            });
        }

        // Installment plan observer if present
        if (row.getHasInstallmentPlan()) {
            binding.cardDetailPlan.setVisibility(View.VISIBLE);
            if (planInstallmentsLive == null) {
                planInstallmentsLive = host.getBridge().observeInstallmentsForOrigin(row.getId());
                planInstallmentsLive.observe(getViewLifecycleOwner(), list -> {
                    if (binding == null || list == null || list.isEmpty()) return;
                    long firstAmt = list.get(0).getPrincipalPaisa();
                    long firstDay = list.get(0).getDueEpochDay();
                    String amtFmt = NagareUiUtils.formatMoney(firstAmt, host.currentPrefs(), host.isPrivacyMasked(), false, false);
                    binding.tvDetailPlanSummary.setText(list.size() + " payments · " + amtFmt + " each, starting " + NagareUiUtils.formatEpochDay(firstDay));
                });
            }
        } else {
            binding.cardDetailPlan.setVisibility(View.GONE);
        }

        // More details section (Fee, Reference, Original SMS, Revision)
        boolean hasFee = row.getFeePaisa() > 0L;
        boolean hasRef = row.getExternalRefId() != null && !row.getExternalRefId().trim().isEmpty();
        boolean hasRaw = row.getRawMessageId() != null && !row.getRawMessageId().trim().isEmpty();
        boolean hasRevision = row.getRevision() > 1;
        boolean hasAnyMore = hasFee || hasRef || hasRaw || hasRevision;

        binding.btnDetailMoreToggle.setVisibility(hasAnyMore ? View.VISIBLE : View.GONE);
        if (hasFee) {
            binding.tvDetailFeeLine.setVisibility(View.VISIBLE);
            binding.tvDetailFeeLine.setText("Fee: " + NagareUiUtils.formatMoney(row.getFeePaisa(), host.currentPrefs(), host.isPrivacyMasked(), false, false));
        } else {
            binding.tvDetailFeeLine.setVisibility(View.GONE);
        }

        if (hasRef) {
            String ref = row.getExternalRefId().trim();
            binding.layoutDetailRefRow.setVisibility(View.VISIBLE);
            binding.tvDetailRef.setText("Reference: " + ref);
            binding.btnCopyRef.setOnClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Reference", ref));
                    showSheetMessage("Copied reference");
                }
            });
        } else {
            binding.layoutDetailRefRow.setVisibility(View.GONE);
        }

        if (hasRaw && !row.getRawMessageId().equals(loadedRawSmsForId)) {
            loadedRawSmsForId = row.getRawMessageId();
            if (host.isPrivacyMasked()) {
                binding.tvDetailRawSmsLabel.setVisibility(View.VISIBLE);
                binding.tvDetailRawSms.setVisibility(View.VISIBLE);
                binding.tvDetailRawSms.setText("Hidden while privacy mode is on");
            } else {
                host.getBridge().loadRawSmsBody(row.getRawMessageId(), body -> {
                    if (!isAdded() || binding == null) return;
                    if (body != null && !body.trim().isEmpty()) {
                        binding.tvDetailRawSmsLabel.setVisibility(View.VISIBLE);
                        binding.tvDetailRawSms.setVisibility(View.VISIBLE);
                        binding.tvDetailRawSms.setText(body.trim());
                    }
                });
            }
        }

        if (hasRevision) {
            binding.tvDetailRevisionNote.setVisibility(View.VISIBLE);
            binding.tvDetailRevisionNote.setText("Edited (" + (row.getRevision() - 1) + (row.getRevision() == 2 ? " time)" : " times)"));
        } else {
            binding.tvDetailRevisionNote.setVisibility(View.GONE);
        }

        applyMoreVisibility();
    }

    private void addDetailRow(@NonNull String label, @NonNull String value, boolean clickable, @Nullable View.OnClickListener listener) {
        Context ctx = requireContext();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, NagareUiUtils.dp(ctx, 10), 0, NagareUiUtils.dp(ctx, 10));

        TextView tvLabel = new TextView(ctx);
        tvLabel.setText(label);
        tvLabel.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
        tvLabel.setTextSize(13f);
        row.addView(tvLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvValue = new TextView(ctx);
        tvValue.setText(clickable ? value + " ›" : value);
        tvValue.setTextColor(ContextCompat.getColor(ctx, clickable ? R.color.nagare_primary : R.color.nagare_text_primary));
        tvValue.setTextSize(14f);
        row.addView(tvValue);

        if (clickable && listener != null) {
            row.setOnClickListener(listener);
        }
        binding.layoutDetailRows.addView(row);
    }

    private void applyMoreVisibility() {
        if (binding == null) return;
        binding.layoutDetailMore.setVisibility(moreExpanded ? View.VISIBLE : View.GONE);
        binding.btnDetailMoreToggle.setText(moreExpanded ? "More details ▴" : "More details ▾");
    }

    private void enterEditMode() {
        enterEditMode(false);
    }

    private void enterEditMode(boolean focusNote) {
        if (liveRow == null) return;
        editMode = true;
        editInitialized = false;
        populateEditFields(liveRow);
        applyModeVisibility();
        if (focusNote && binding != null) {
            NagareUiUtils.showKeyboard(binding.etDetailNote);
            scheduleScrollFocusedFieldIntoView(binding.etDetailNote);
        }
    }

    private boolean isBillManagedRow(@NonNull TransactionSummaryRow row) {
        String type = row.getType();
        return "BILL_ALLOCATION".equals(row.getEntryKind())
                || row.getBillCycleId() != null
                || (row.getBillName() != null && !row.getBillName().trim().isEmpty())
                || TransactionType.BILL_PAYMENT.name().equals(type)
                || TransactionType.BILL_EXPENSE.name().equals(type)
                || TransactionType.BILL_ADVANCE.name().equals(type);
    }

    private void populateEditFields(@NonNull TransactionSummaryRow row) {
        editInitialized = true;
        editAccountId = row.getAccountId();
        editCounterAccountId = row.getCounterAccountId();
        editCategoryId = row.getCategoryId();
        editOccurredEpochMs = row.getOccurredAtEpochMs();

        binding.etDetailNote.setText(row.getNote() != null ? row.getNote() : "");
        binding.etEditAmount.setText(NagareUiUtils.formatPlainDecimal(row.getAmountPaisa()));
        binding.etEditFee.setText(row.getFeePaisa() > 0L ? NagareUiUtils.formatPlainDecimal(row.getFeePaisa()) : "");
        binding.tvDetailEditError.setVisibility(View.GONE);

        updateEditDateChip();
        rebuildEditChips();
    }

    private void applyModeVisibility() {
        if (binding == null || liveRow == null) return;
        binding.layoutDetailViewMode.setVisibility(editMode ? View.GONE : View.VISIBLE);
        binding.layoutDetailEditMode.setVisibility(editMode ? View.VISIBLE : View.GONE);
        binding.layoutDetailEditFooter.setVisibility(editMode ? View.VISIBLE : View.GONE);
        binding.btnDetailEditToggle.setVisibility(editMode ? View.GONE : View.VISIBLE);

        if (editMode) {
            boolean locked = isBillManagedRow(liveRow);
            binding.tvEditLockedHint.setVisibility(locked ? View.VISIBLE : View.GONE);
            binding.layoutEditFinancialFields.setVisibility(locked ? View.GONE : View.VISIBLE);
            if (!locked) {
                String type = liveRow.getType();
                boolean isOpeningOrAdj = "OPENING".equals(liveRow.getEntryKind()) || "ADJUSTMENT".equals(liveRow.getEntryKind());
                boolean isTransfer = TransactionType.TRANSFER.name().equals(type);
                boolean hasAccount = liveRow.getAccountId() != null;
                boolean supportsFee = !isOpeningOrAdj && hasAccount && !TransactionType.IOU_RECEIVED.name().equals(type);
                boolean supportsCat = TransactionType.OUTFLOW.name().equals(type)
                        || TransactionType.INFLOW.name().equals(type)
                        || (TransactionType.IOU_RECEIVED.name().equals(type) && !hasAccount)
                        || (TransactionType.IOU_SETTLEMENT.name().equals(type) && !hasAccount && liveRow.getCategoryId() != null);

                binding.tilEditFee.setVisibility(supportsFee ? View.VISIBLE : View.GONE);
                binding.layoutEditAccount.setVisibility(hasAccount && !isOpeningOrAdj ? View.VISIBLE : View.GONE);
                binding.layoutEditCounterAccount.setVisibility(isTransfer ? View.VISIBLE : View.GONE);
                binding.layoutEditCategory.setVisibility(supportsCat ? View.VISIBLE : View.GONE);
                binding.tvEditAccountLabel.setText(isTransfer ? "FROM ACCOUNT" : "ACCOUNT");
            }
        }
    }

    private void rebuildEditChips() {
        if (binding == null || liveRow == null) return;
        binding.chipGroupEditAccount.removeAllViews();
        binding.chipGroupEditCounterAccount.removeAllViews();
        for (AccountWithBalanceRow acct : accounts) {
            Chip from = NagareUiUtils.createFilterChip(requireContext(), acct.getName(), acct.getId().equals(editAccountId));
            from.setOnClickListener(v -> editAccountId = acct.getId());
            binding.chipGroupEditAccount.addView(from);

            Chip to = NagareUiUtils.createFilterChip(requireContext(), acct.getName(), acct.getId().equals(editCounterAccountId));
            to.setOnClickListener(v -> editCounterAccountId = acct.getId());
            binding.chipGroupEditCounterAccount.addView(to);
        }

        binding.chipGroupEditCategory.removeAllViews();
        String targetKind = TransactionType.INFLOW.name().equals(liveRow.getType()) ? "INCOME" : "EXPENSE";
        for (CategoryEntity cat : categories) {
            if (!targetKind.equals(cat.getKind())) continue;
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), cat.getName(), cat.getId().equals(editCategoryId));
            chip.setOnClickListener(v -> editCategoryId = cat.getId());
            binding.chipGroupEditCategory.addView(chip);
        }
    }

    private void openEditDatePicker() {
        LocalDate current = KarachiCalendar.INSTANCE.localDate(editOccurredEpochMs > 0L ? editOccurredEpochMs : System.currentTimeMillis());
        long utc = current.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        MaterialDatePicker<Long> picker = MaterialDatePicker.Builder.datePicker()
                .setTitleText("Change date")
                .setSelection(utc)
                .build();
        picker.addOnPositiveButtonClickListener(this::onEditDatePicked);
        picker.show(getChildFragmentManager(), TAG_PICK_EDIT_DATE);
    }

    private void onEditDatePicked(Long utcMillis) {
        if (utcMillis == null) return;
        LocalDate picked = Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate();
        LocalTime keepTime = Instant.ofEpochMilli(editOccurredEpochMs > 0L ? editOccurredEpochMs : System.currentTimeMillis())
                .atZone(KarachiCalendar.INSTANCE.getZONE())
                .toLocalTime();
        editOccurredEpochMs = picked.atTime(keepTime).atZone(KarachiCalendar.INSTANCE.getZONE()).toInstant().toEpochMilli();
        updateEditDateChip();
    }

    private void updateEditDateChip() {
        if (binding == null) return;
        long ms = editOccurredEpochMs > 0L ? editOccurredEpochMs : System.currentTimeMillis();
        LocalDate d = KarachiCalendar.INSTANCE.localDate(ms);
        binding.chipEditDate.setText("Date: " + NagareUiUtils.formatEpochDay(d.toEpochDay()));
    }

    private void performSave() {
        if (isSaving || liveRow == null || host == null) return;
        binding.tvDetailEditError.setVisibility(View.GONE);

        String noteStr = binding.etDetailNote.getText() != null ? binding.etDetailNote.getText().toString().trim() : "";
        String note = noteStr.isEmpty() ? null : noteStr;

        if (isBillManagedRow(liveRow)) {
            isSaving = true;
            binding.btnDetailSave.setEnabled(false);
            host.getBridge().updateTransactionNote(
                    liveRow.getId(),
                    note,
                    liveRow.getCategoryId(),
                    false,
                    true,
                    u -> {
                        isSaving = false;
                        editMode = false;
                        editInitialized = false;
                        if (!isAdded() || binding == null) return;
                        binding.btnDetailSave.setEnabled(true);
                        applyModeVisibility();
                        showSheetMessage("Saved note");
                    },
                    err -> {
                        isSaving = false;
                        if (!isAdded() || binding == null) return;
                        binding.btnDetailSave.setEnabled(true);
                        showEditError(err);
                    }
            );
            return;
        }

        long amountPaisa;
        try {
            String rawAmt = binding.etEditAmount.getText() != null ? binding.etEditAmount.getText().toString().trim() : "";
            amountPaisa = Money.Companion.parseUserInput(rawAmt, "PKR").getAmountPaisa();
            if (amountPaisa <= 0L) {
                showEditError("Enter an amount like 250 or 0.47.");
                return;
            }
        } catch (Throwable t) {
            showEditError("Enter an amount like 250 or 0.47.");
            return;
        }

        long feePaisa = 0L;
        if (binding.tilEditFee.getVisibility() == View.VISIBLE && binding.etEditFee.getText() != null) {
            String rawFee = binding.etEditFee.getText().toString().trim();
            if (!rawFee.isEmpty()) {
                try {
                    feePaisa = Money.Companion.parseUserInput(rawFee, "PKR").getAmountPaisa();
                    if (feePaisa < 0L) {
                        showEditError("Fee can't be negative.");
                        return;
                    }
                } catch (Throwable t) {
                    showEditError("Enter a valid fee like 15 or 2.50.");
                    return;
                }
            }
        }

        if (TransactionType.TRANSFER.name().equals(liveRow.getType())
                && editAccountId != null && editAccountId.equals(editCounterAccountId)) {
            showEditError("Pick two different accounts for a transfer.");
            return;
        }

        isSaving = true;
        binding.btnDetailSave.setEnabled(false);
        host.getBridge().editTransaction(
                liveRow.getId(),
                amountPaisa,
                feePaisa,
                editAccountId,
                editCounterAccountId,
                editCategoryId,
                note,
                editOccurredEpochMs > 0L ? editOccurredEpochMs : liveRow.getOccurredAtEpochMs(),
                u -> {
                    isSaving = false;
                    editMode = false;
                    editInitialized = false;
                    if (!isAdded() || binding == null) return;
                    binding.btnDetailSave.setEnabled(true);
                    hideKeyboard(binding.getRoot());
                    applyModeVisibility();
                    showSheetMessage("Saved changes");
                },
                err -> {
                    isSaving = false;
                    if (!isAdded() || binding == null) return;
                    binding.btnDetailSave.setEnabled(true);
                    showEditError(err);
                }
        );
    }

    private void confirmAndDelete() {
        if (liveRow == null || host == null) return;
        TransactionSummaryRow target = liveRow;
        String entryKind = target.getEntryKind();
        String type = target.getType();
        boolean needsConfirm = "OPENING".equals(entryKind)
                || "ADJUSTMENT".equals(entryKind)
                || isBillManagedRow(target)
                || TransactionType.IOU_GIVEN.name().equals(type)
                || TransactionType.IOU_RECEIVED.name().equals(type)
                || TransactionType.IOU_SETTLEMENT.name().equals(type);

        if (!needsConfirm) {
            NagareHost h = host;
            dismissAllowingStateLoss();
            h.deleteTransactionWithUndo(target, null);
            return;
        }

        String msg;
        if ("OPENING".equals(entryKind)) {
            msg = "Removing this starting balance will shift your account balance. You can undo right after.";
        } else if ("ADJUSTMENT".equals(entryKind)) {
            msg = "Removing this balance fix will change your account balance back.";
        } else if (isBillManagedRow(target)) {
            msg = "Deleting this bill entry will reverse its linked payment and restore balances.";
        } else {
            msg = "Deleting this entry will remove it from this person's balance.";
        }

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Delete this entry?")
                .setMessage(msg)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (d, w) -> {
                    NagareHost h = host;
                    dismissAllowingStateLoss();
                    h.deleteTransactionWithUndo(target, null);
                })
                .show();
    }

    @NonNull
    private String friendlyTypeLabel(@NonNull TransactionSummaryRow row) {
        if ("OPENING".equals(row.getEntryKind())) return "Starting balance";
        if ("ADJUSTMENT".equals(row.getEntryKind())) return "Balance fix";
        String type = row.getType();
        if (TransactionType.OUTFLOW.name().equals(type)) return "Expense";
        if (TransactionType.INFLOW.name().equals(type)) return "Income";
        if (TransactionType.TRANSFER.name().equals(type)) return "Transfer";
        if (TransactionType.IOU_GIVEN.name().equals(type)) return "Lent";
        if (TransactionType.IOU_RECEIVED.name().equals(type)) {
            String person = row.getPersonName() != null && !row.getPersonName().trim().isEmpty()
                    ? row.getPersonName().trim() : "someone";
            return row.getAccountId() == null ? ("Paid by " + person) : "Borrowed";
        }
        if (TransactionType.IOU_SETTLEMENT.name().equals(type)) return "Loan payment";
        if (TransactionType.BILL_PAYMENT.name().equals(type)) return "Bill payment";
        if (TransactionType.BILL_EXPENSE.name().equals(type)) return "Your bill share";
        if (TransactionType.BILL_ADVANCE.name().equals(type)) return "Bill advance";
        return "Entry";
    }

    private void showEditError(@NonNull String msg) {
        if (binding == null) return;
        binding.tvDetailEditError.setText(msg);
        binding.tvDetailEditError.setVisibility(View.VISIBLE);
        scrollViewIntoSight(binding.txnDetailScroll, binding.tvDetailEditError);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        planInstallmentsLive = null;
        binding = null;
    }
}
