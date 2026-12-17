package pk.nagare.app.feature.bills;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.chip.Chip;
import com.google.android.material.datepicker.MaterialDatePicker;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import pk.nagare.app.R;
import pk.nagare.app.databinding.SheetBillEditorBinding;
import pk.nagare.app.ui.BaseNagareBottomSheet;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.database.dao.AccountWithBalanceRow;
import pk.nagare.core.database.entity.BillEntity;
import pk.nagare.core.database.entity.CategoryEntity;
import pk.nagare.core.model.BillAmountMode;
import pk.nagare.core.model.BillKind;
import pk.nagare.core.model.KarachiCalendar;
import pk.nagare.core.model.Money;
import pk.nagare.core.model.RecurrenceUnit;

/**
 * Create or edit a recurring bill (Fixed or Variable, Personal or Shared/Funded by Family/Landlord/Renters).
 */
public final class BillEditorBottomSheet extends BaseNagareBottomSheet {

    private static final String ARG_BILL_ID = "bill_id";
    private static final String TAG_PICK_DUE = "bill_pick_due";

    private static final BillKind[] BILL_KINDS = {
            BillKind.ELECTRICITY, BillKind.GAS, BillKind.INTERNET, BillKind.RENT,
            BillKind.WATER, BillKind.SCHOOL_FEE, BillKind.MOBILE, BillKind.OTHER
    };
    private static final String[] BILL_KIND_LABELS = {
            "Electricity", "Gas", "Internet", "Rent", "Water", "School fee", "Mobile", "Other"
    };
    private static final String[] CONTRIBUTOR_PRESETS = {"Family", "Landlord", "Renters", "Roommates"};

    public static BillEditorBottomSheet newInstance(@Nullable String billId) {
        BillEditorBottomSheet sheet = new BillEditorBottomSheet();
        Bundle args = new Bundle();
        if (billId != null) args.putString(ARG_BILL_ID, billId);
        sheet.setArguments(args);
        return sheet;
    }

    private SheetBillEditorBinding binding;
    @Nullable private String editingBillId;
    @Nullable private BillEntity liveBill;
    @Nullable private AlertDialog activeDialog;

    private BillKind selectedKind = BillKind.ELECTRICITY;
    private BillAmountMode amountMode = BillAmountMode.VARIABLE;
    private RecurrenceUnit recurrenceUnit = RecurrenceUnit.MONTH;
    private long firstDueEpochDay = LocalDate.now(KarachiCalendar.INSTANCE.getZONE()).toEpochDay();
    @Nullable private String selectedAccountId = null;
    @Nullable private String selectedCategoryId = null;
    private boolean isSharedFunded = false;
    private boolean userEditedName = false;
    private boolean suppressNameWatch = false;
    private boolean initializedFromDb = false;
    private boolean isSaving = false;

    private List<AccountWithBalanceRow> accounts = Collections.emptyList();
    private List<CategoryEntity> categories = Collections.emptyList();

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getArguments() != null) {
            editingBillId = getArguments().getString(ARG_BILL_ID);
        }
        if (savedInstanceState != null) {
            selectedKind = BillKind.valueOf(savedInstanceState.getString("selectedKind", BillKind.ELECTRICITY.name()));
            amountMode = BillAmountMode.valueOf(savedInstanceState.getString("amountMode", BillAmountMode.VARIABLE.name()));
            recurrenceUnit = RecurrenceUnit.valueOf(savedInstanceState.getString("recurrenceUnit", RecurrenceUnit.MONTH.name()));
            firstDueEpochDay = savedInstanceState.getLong("firstDueEpochDay", firstDueEpochDay);
            selectedAccountId = savedInstanceState.getString("selectedAccountId");
            selectedCategoryId = savedInstanceState.getString("selectedCategoryId");
            isSharedFunded = savedInstanceState.getBoolean("isSharedFunded", false);
            userEditedName = savedInstanceState.getBoolean("userEditedName", false);
            initializedFromDb = savedInstanceState.getBoolean("initializedFromDb", false);
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("selectedKind", selectedKind.name());
        outState.putString("amountMode", amountMode.name());
        outState.putString("recurrenceUnit", recurrenceUnit.name());
        outState.putLong("firstDueEpochDay", firstDueEpochDay);
        outState.putString("selectedAccountId", selectedAccountId);
        outState.putString("selectedCategoryId", selectedCategoryId);
        outState.putBoolean("isSharedFunded", isSharedFunded);
        outState.putBoolean("userEditedName", userEditedName);
        outState.putBoolean("initializedFromDb", initializedFromDb);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = SheetBillEditorBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (host == null) {
            dismissAllowingStateLoss();
            return;
        }
        configureSheetKeyboard(binding.billEditorScroll, null);

        MaterialDatePicker<Long> existing = (MaterialDatePicker<Long>) getChildFragmentManager().findFragmentByTag(TAG_PICK_DUE);
        if (existing != null) {
            existing.clearOnPositiveButtonClickListeners();
            existing.addOnPositiveButtonClickListener(this::onDueDatePicked);
        }

        binding.etBillAmount.setKeyListener(NagareUiUtils.createDecimalKeyListener(false));

        boolean isEdit = editingBillId != null;
        binding.tvBillEditorTitle.setText(isEdit ? "Edit bill" : "Add bill");
        binding.btnBillSave.setText(isEdit ? "Save changes" : "Add bill");
        binding.btnBillArchive.setVisibility(isEdit ? View.VISIBLE : View.GONE);

        // Sync toggles before listeners
        binding.toggleBillAmountMode.check(amountMode == BillAmountMode.FIXED ? R.id.btnBillFixed : R.id.btnBillVariable);
        binding.toggleBillFreq.check(recurrenceUnit == RecurrenceUnit.WEEK ? R.id.btnBillWeekly : R.id.btnBillMonthly);
        binding.switchBillShared.setChecked(isSharedFunded);

        binding.etBillAmount.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { hideError(); }
        });

        binding.toggleBillAmountMode.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            amountMode = (id == R.id.btnBillFixed) ? BillAmountMode.FIXED : BillAmountMode.VARIABLE;
            updateModeUi();
        });

        binding.toggleBillFreq.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            recurrenceUnit = (id == R.id.btnBillWeekly) ? RecurrenceUnit.WEEK : RecurrenceUnit.MONTH;
            updateDueChip();
        });

        binding.chipBillDueDate.setOnClickListener(v -> openDuePicker());

        binding.switchBillShared.setOnCheckedChangeListener((btn, checked) -> {
            isSharedFunded = checked;
            binding.layoutBillContributors.setVisibility(checked ? View.VISIBLE : View.GONE);
            if (checked) {
                scrollViewIntoSight(binding.billEditorScroll, binding.layoutBillContributors);
            }
        });

        binding.btnBillCancel.setOnClickListener(v -> {
            hideKeyboard(getView());
            dismissAllowingStateLoss();
        });
        binding.btnBillSave.setOnClickListener(v -> performSave());
        binding.btnBillArchive.setOnClickListener(v -> confirmArchiveOrRestore());

        rebuildKindChips();
        rebuildContributorPresets();
        updateModeUi();
        updateDueChip();

        if (!isEdit && savedInstanceState == null) {
            suppressNameWatch = true;
            binding.etBillName.setText("Electricity");
            suppressNameWatch = false;
        }

        host.getAccountsLive().observe(getViewLifecycleOwner(), list -> {
            accounts = list != null ? list : Collections.emptyList();
            rebuildAccountChips();
        });

        host.getCategoriesLive().observe(getViewLifecycleOwner(), list -> {
            categories = list != null ? list : Collections.emptyList();
            rebuildCategoryChips();
        });

        if (editingBillId != null) {
            host.getBridge().observeBills(true).observe(getViewLifecycleOwner(), list -> {
                if (list == null) return;
                for (BillEntity b : list) {
                    if (editingBillId.equals(b.getId())) {
                        liveBill = b;
                        bindLiveBill(b);
                        break;
                    }
                }
            });
        }
    }

    @Override
    public void onViewStateRestored(@Nullable Bundle savedInstanceState) {
        super.onViewStateRestored(savedInstanceState);
        if (binding == null) return;
        binding.etBillName.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (!suppressNameWatch) {
                    userEditedName = s != null && !s.toString().trim().isEmpty();
                }
                hideError();
            }
        });
    }

    private void bindLiveBill(@NonNull BillEntity b) {
        if (!initializedFromDb) {
            initializedFromDb = true;
            try { selectedKind = BillKind.valueOf(b.getBillKind()); } catch (Throwable ignored) {}
            try { amountMode = BillAmountMode.valueOf(b.getAmountMode()); } catch (Throwable ignored) {}
            try { recurrenceUnit = RecurrenceUnit.valueOf(b.getIntervalUnit()); } catch (Throwable ignored) {}
            firstDueEpochDay = b.getFirstDueEpochDay();
            selectedAccountId = b.getDefaultAccountId();
            selectedCategoryId = b.getCategoryId();
            isSharedFunded = b.isSharedFunded();
            userEditedName = true;

            suppressNameWatch = true;
            binding.etBillName.setText(b.getName());
            suppressNameWatch = false;

            Long amt = amountMode == BillAmountMode.FIXED ? b.getFixedAmountPaisa() : b.getEstimatedAmountPaisa();
            if (amt != null && amt > 0L) {
                if (host != null && host.isPrivacyMasked()) {
                    binding.tilBillAmount.setPlaceholderText("Amount hidden — type to change");
                } else {
                    binding.etBillAmount.setText(NagareUiUtils.formatPlainDecimal(amt));
                }
            }
            if (b.getDefaultContributorsCsv() != null) {
                binding.etBillContributors.setText(b.getDefaultContributorsCsv());
            }
            if (b.getNotes() != null) {
                binding.etBillNotes.setText(b.getNotes());
            }

            binding.toggleBillAmountMode.check(amountMode == BillAmountMode.FIXED ? R.id.btnBillFixed : R.id.btnBillVariable);
            binding.toggleBillFreq.check(recurrenceUnit == RecurrenceUnit.WEEK ? R.id.btnBillWeekly : R.id.btnBillMonthly);
            binding.switchBillShared.setChecked(isSharedFunded);
            rebuildKindChips();
            rebuildAccountChips();
            rebuildCategoryChips();
            updateModeUi();
            updateDueChip();
        }
        binding.btnBillArchive.setText(b.isArchived() ? "Restore bill" : "Hide bill");
    }

    private void rebuildKindChips() {
        if (binding == null) return;
        binding.chipGroupBillKind.removeAllViews();
        for (int i = 0; i < BILL_KINDS.length; i++) {
            BillKind kind = BILL_KINDS[i];
            String label = BILL_KIND_LABELS[i];
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), label, kind == selectedKind);
            chip.setOnClickListener(v -> {
                selectedKind = kind;
                if (editingBillId == null && !userEditedName) {
                    suppressNameWatch = true;
                    binding.etBillName.setText(kind == BillKind.OTHER ? "" : label);
                    suppressNameWatch = false;
                }
                // Sensible default: Electricity/Gas/Water usually vary; Rent/Internet/School fee usually fixed
                if (editingBillId == null) {
                    boolean usuallyFixed = kind == BillKind.RENT || kind == BillKind.INTERNET || kind == BillKind.SCHOOL_FEE;
                    amountMode = usuallyFixed ? BillAmountMode.FIXED : BillAmountMode.VARIABLE;
                    binding.toggleBillAmountMode.check(usuallyFixed ? R.id.btnBillFixed : R.id.btnBillVariable);
                    updateModeUi();
                }
            });
            binding.chipGroupBillKind.addView(chip);
        }
    }

    private void rebuildContributorPresets() {
        if (binding == null) return;
        binding.chipGroupContributorPresets.removeAllViews();
        for (String tag : CONTRIBUTOR_PRESETS) {
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), "+ " + tag, false);
            chip.setCheckable(false);
            chip.setOnClickListener(v -> {
                String current = binding.etBillContributors.getText() != null ? binding.etBillContributors.getText().toString().trim() : "";
                if (current.toLowerCase(Locale.US).contains(tag.toLowerCase(Locale.US))) return;
                String next = current.isEmpty() ? tag : (current + ", " + tag);
                binding.etBillContributors.setText(next);
            });
            binding.chipGroupContributorPresets.addView(chip);
        }
    }

    private void rebuildAccountChips() {
        if (binding == null) return;
        binding.chipGroupBillAccount.removeAllViews();
        for (AccountWithBalanceRow a : accounts) {
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), a.getName(), a.getId().equals(selectedAccountId));
            chip.setOnClickListener(v -> {
                if (chip.isChecked()) selectedAccountId = a.getId();
                else if (a.getId().equals(selectedAccountId)) selectedAccountId = null;
            });
            binding.chipGroupBillAccount.addView(chip);
        }
    }

    private void rebuildCategoryChips() {
        if (binding == null) return;
        binding.chipGroupBillCategory.removeAllViews();
        if (categories.isEmpty()) return;
        boolean valid = false;
        String billsPreferred = null;
        String firstExpense = null;
        for (CategoryEntity c : categories) {
            if (!"EXPENSE".equals(c.getKind())) continue;
            if (firstExpense == null) firstExpense = c.getId();
            String lower = c.getName().toLowerCase(Locale.US);
            if (billsPreferred == null && (lower.contains("bill") || lower.contains("utilit") || lower.contains("rent") || lower.contains("home"))) {
                billsPreferred = c.getId();
            }
            if (c.getId().equals(selectedCategoryId)) valid = true;
        }
        if (!valid) {
            selectedCategoryId = billsPreferred != null ? billsPreferred : firstExpense;
        }
        for (CategoryEntity c : categories) {
            if (!"EXPENSE".equals(c.getKind())) continue;
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), c.getName(), c.getId().equals(selectedCategoryId));
            chip.setOnClickListener(v -> selectedCategoryId = c.getId());
            binding.chipGroupBillCategory.addView(chip);
        }
    }

    private void updateModeUi() {
        if (binding == null) return;
        boolean fixed = amountMode == BillAmountMode.FIXED;
        binding.tilBillAmount.setHint(fixed ? "Fixed bill amount" : "Usual estimate (optional)");
        binding.layoutBillContributors.setVisibility(isSharedFunded ? View.VISIBLE : View.GONE);
    }

    private void updateDueChip() {
        if (binding == null) return;
        LocalDate d = LocalDate.ofEpochDay(firstDueEpochDay);
        if (recurrenceUnit == RecurrenceUnit.MONTH) {
            binding.chipBillDueDate.setText("Due " + NagareUiUtils.formatEpochDay(firstDueEpochDay) + " (day " + d.getDayOfMonth() + ")");
        } else {
            binding.chipBillDueDate.setText("Due " + NagareUiUtils.formatEpochDay(firstDueEpochDay));
        }
    }

    private void openDuePicker() {
        if (getChildFragmentManager().findFragmentByTag(TAG_PICK_DUE) != null) return;
        LocalDate d = LocalDate.ofEpochDay(firstDueEpochDay);
        MaterialDatePicker<Long> picker = MaterialDatePicker.Builder.datePicker()
                .setTitleText("Next due date")
                .setSelection(d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
                .build();
        picker.addOnPositiveButtonClickListener(this::onDueDatePicked);
        picker.show(getChildFragmentManager(), TAG_PICK_DUE);
    }

    private void onDueDatePicked(Long utcMillis) {
        if (utcMillis == null) return;
        firstDueEpochDay = Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay();
        updateDueChip();
    }

    private void performSave() {
        if (isSaving || host == null) return;
        if (editingBillId != null && liveBill == null) return;
        hideError();

        String name = binding.etBillName.getText() != null ? binding.etBillName.getText().toString().trim() : "";
        if (name.isEmpty()) {
            showError("Enter a bill name (for example, Electricity).");
            binding.etBillName.requestFocus();
            return;
        }
        if (selectedCategoryId == null) {
            showError("Pick a category for this bill.");
            return;
        }

        String rawAmt = binding.etBillAmount.getText() != null ? binding.etBillAmount.getText().toString().trim() : "";
        Long fixedPaisa = null;
        Long estPaisa = null;
        if (amountMode == BillAmountMode.FIXED) {
            if (rawAmt.isEmpty()) {
                if (liveBill != null && host.isPrivacyMasked() && liveBill.getFixedAmountPaisa() != null) {
                    fixedPaisa = liveBill.getFixedAmountPaisa();
                } else {
                    showError("Enter the fixed bill amount.");
                    binding.etBillAmount.requestFocus();
                    return;
                }
            } else {
                try {
                    fixedPaisa = Money.Companion.parseUserInput(rawAmt, "PKR").getAmountPaisa();
                    if (fixedPaisa <= 0L) {
                        showError("Enter an amount greater than 0.");
                        return;
                    }
                } catch (Throwable t) {
                    showError("Enter a valid amount like 4500 or 1250.50.");
                    return;
                }
            }
        } else if (!rawAmt.isEmpty()) {
            try {
                estPaisa = Money.Companion.parseUserInput(rawAmt, "PKR").getAmountPaisa();
                if (estPaisa <= 0L) estPaisa = null;
            } catch (Throwable t) {
                showError("Enter a valid estimate or leave it blank.");
                return;
            }
        } else if (liveBill != null && host.isPrivacyMasked()) {
            estPaisa = liveBill.getEstimatedAmountPaisa();
        }

        String contribRaw = isSharedFunded && binding.etBillContributors.getText() != null
                ? binding.etBillContributors.getText().toString().trim()
                : "";
        String notesRaw = binding.etBillNotes.getText() != null ? binding.etBillNotes.getText().toString().trim() : "";
        Integer anchorDay = recurrenceUnit == RecurrenceUnit.MONTH
                ? LocalDate.ofEpochDay(firstDueEpochDay).getDayOfMonth()
                : null;

        isSaving = true;
        binding.btnBillSave.setEnabled(false);
        binding.btnBillArchive.setEnabled(false);

        final String finalName = name;
        host.getBridge().saveBill(
                editingBillId,
                finalName,
                selectedKind,
                amountMode,
                fixedPaisa,
                estPaisa,
                selectedCategoryId,
                selectedAccountId,
                recurrenceUnit,
                1,
                firstDueEpochDay,
                anchorDay,
                3,
                isSharedFunded,
                contribRaw.isEmpty() ? null : contribRaw,
                notesRaw.isEmpty() ? null : notesRaw,
                id -> {
                    isSaving = false;
                    if (!isAdded() || host == null) return;
                    dismissWithMessage(editingBillId == null ? ("Added " + finalName) : ("Saved " + finalName));
                },
                err -> {
                    isSaving = false;
                    if (!isAdded() || binding == null) return;
                    binding.btnBillSave.setEnabled(true);
                    binding.btnBillArchive.setEnabled(true);
                    showError(err);
                }
        );
    }

    private void confirmArchiveOrRestore() {
        if (isSaving || liveBill == null || host == null) return;
        if (activeDialog != null && activeDialog.isShowing()) return;
        BillEntity b = liveBill;
        if (b.isArchived()) {
            isSaving = true;
            binding.btnBillSave.setEnabled(false);
            binding.btnBillArchive.setEnabled(false);
            host.getBridge().setBillArchived(
                    b.getId(),
                    false,
                    u -> {
                        isSaving = false;
                        if (!isAdded() || host == null) return;
                        dismissWithMessage("Restored " + b.getName());
                    },
                    err -> {
                        isSaving = false;
                        if (binding != null) {
                            binding.btnBillSave.setEnabled(true);
                            binding.btnBillArchive.setEnabled(true);
                        }
                        showError(err);
                    }
            );
            return;
        }
        activeDialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Hide " + b.getName() + "?")
                .setMessage("Future cycles will stop appearing. Your past payments stay safe.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Hide bill", (d, w) -> {
                    if (isSaving || host == null) return;
                    isSaving = true;
                    if (binding != null) {
                        binding.btnBillSave.setEnabled(false);
                        binding.btnBillArchive.setEnabled(false);
                    }
                    final pk.nagare.app.ui.NagareHost h = host;
                    h.getBridge().setBillArchived(
                            b.getId(),
                            true,
                            u -> {
                                isSaving = false;
                                if (!isAdded()) return;
                                dismissWithUndoMessage(
                                        "Hid " + b.getName(),
                                        () -> h.getBridge().setBillArchived(b.getId(), false, r -> {}, h::showMessage)
                                );
                            },
                            err -> {
                                isSaving = false;
                                if (binding != null) {
                                    binding.btnBillSave.setEnabled(true);
                                    binding.btnBillArchive.setEnabled(true);
                                }
                                showError(err);
                            }
                    );
                })
                .setOnDismissListener(d -> activeDialog = null)
                .show();
    }

    private void showError(@NonNull String msg) {
        if (binding == null) return;
        binding.tvBillEditorError.setText(msg);
        binding.tvBillEditorError.setVisibility(View.VISIBLE);
        scrollViewIntoSight(binding.billEditorScroll, binding.tvBillEditorError);
    }

    private void hideError() {
        if (binding == null) return;
        binding.tvBillEditorError.setVisibility(View.GONE);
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
