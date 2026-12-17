package pk.nagare.app.feature.entry;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.google.android.material.chip.Chip;
import com.google.android.material.datepicker.MaterialDatePicker;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.List;

import pk.nagare.app.R;
import pk.nagare.app.bridge.NagareBridge;
import pk.nagare.app.databinding.SheetQuickAddBinding;
import pk.nagare.app.ui.BaseNagareBottomSheet;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.database.dao.AccountWithBalanceRow;
import pk.nagare.core.database.entity.CategoryEntity;
import pk.nagare.core.database.entity.PersonEntity;
import pk.nagare.core.model.InstallmentScheduleCalculator;
import pk.nagare.core.model.KarachiCalendar;
import pk.nagare.core.model.Money;
import pk.nagare.core.model.MoneyFormatter;
import pk.nagare.core.model.RecurrenceUnit;

/**
 * 3-zone quick entry sheet:
 * 1) Pinned header with clickable Amount Hero (tapping returns cleanly from keyboard to keypad).
 * 2) Scrollable middle body for accounts, category/person, date, fee, multi-line note, and Lend options.
 * 3) Pinned bottom dock swapping cleanly between the 4x4 numeric keypad and the IME action bar.
 */
public final class QuickAddBottomSheet extends BaseNagareBottomSheet {

    private static final String ARG_INITIAL_TYPE = "initial_type";
    private static final String ARG_PERSON_ID = "person_id";
    private static final String TAG_PICK_TXN_DATE = "quick_pick_txn_date";
    private static final String TAG_PICK_DUE_DATE = "quick_pick_due_date";
    private static final int[] INSTALLMENT_PRESETS = {2, 3, 4, 6, 12};

    public static QuickAddBottomSheet newInstance(@NonNull String initialType) {
        return newInstance(initialType, null);
    }

    public static QuickAddBottomSheet newInstance(@NonNull String initialType, @Nullable String preselectedPersonId) {
        QuickAddBottomSheet sheet = new QuickAddBottomSheet();
        Bundle args = new Bundle();
        args.putString(ARG_INITIAL_TYPE, initialType);
        if (preselectedPersonId != null) {
            args.putString(ARG_PERSON_ID, preselectedPersonId);
        }
        sheet.setArguments(args);
        return sheet;
    }

    private SheetQuickAddBinding binding;

    private String entryType = "OUTFLOW"; // OUTFLOW, INFLOW, TRANSFER, IOU
    private boolean iouLentByMe = true;
    private String expression = "";
    @Nullable private String selectedAccountId = null;
    @Nullable private String selectedToAccountId = null;
    @Nullable private String selectedCategoryId = null;
    @Nullable private String selectedPersonId = null;
    private long selectedOccurredEpochMs = System.currentTimeMillis();
    private boolean customDateChosen = false;
    private boolean feeVisible = false;
    private boolean moreOptionsExpanded = false;
    private boolean nonCashExpense = false;
    private boolean installmentsEnabled = false;
    private int installmentCount = 3;
    private RecurrenceUnit installmentUnit = RecurrenceUnit.MONTH;
    private long firstDueEpochDay = LocalDate.now(KarachiCalendar.INSTANCE.getZONE()).plusMonths(1).toEpochDay();

    private boolean isSaving = false;
    private boolean suppressPersonTextWatch = false;
    private boolean wasImeVisible = false;
    private String activeCommandId = NagareBridge.nextUlid();

    private List<AccountWithBalanceRow> accounts = Collections.emptyList();
    private List<CategoryEntity> categories = Collections.emptyList();
    private List<PersonEntity> people = Collections.emptyList();

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            entryType = savedInstanceState.getString("entryType", "OUTFLOW");
            iouLentByMe = savedInstanceState.getBoolean("iouLentByMe", true);
            expression = savedInstanceState.getString("expression", "");
            selectedAccountId = savedInstanceState.getString("selectedAccountId");
            selectedToAccountId = savedInstanceState.getString("selectedToAccountId");
            selectedCategoryId = savedInstanceState.getString("selectedCategoryId");
            selectedPersonId = savedInstanceState.getString("selectedPersonId");
            selectedOccurredEpochMs = savedInstanceState.getLong("selectedOccurredEpochMs", System.currentTimeMillis());
            customDateChosen = savedInstanceState.getBoolean("customDateChosen", false);
            feeVisible = savedInstanceState.getBoolean("feeVisible", false);
            moreOptionsExpanded = savedInstanceState.getBoolean("moreOptionsExpanded", false);
            nonCashExpense = savedInstanceState.getBoolean("nonCashExpense", false);
            installmentsEnabled = savedInstanceState.getBoolean("installmentsEnabled", false);
            installmentCount = savedInstanceState.getInt("installmentCount", 3);
            installmentUnit = RecurrenceUnit.valueOf(savedInstanceState.getString("installmentUnit", RecurrenceUnit.MONTH.name()));
            firstDueEpochDay = savedInstanceState.getLong("firstDueEpochDay", firstDueEpochDay);
            activeCommandId = savedInstanceState.getString("activeCommandId", NagareBridge.nextUlid());
        } else if (getArguments() != null) {
            entryType = getArguments().getString(ARG_INITIAL_TYPE, "OUTFLOW");
            selectedPersonId = getArguments().getString(ARG_PERSON_ID);
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("entryType", entryType);
        outState.putBoolean("iouLentByMe", iouLentByMe);
        outState.putString("expression", expression);
        outState.putString("selectedAccountId", selectedAccountId);
        outState.putString("selectedToAccountId", selectedToAccountId);
        outState.putString("selectedCategoryId", selectedCategoryId);
        outState.putString("selectedPersonId", selectedPersonId);
        outState.putLong("selectedOccurredEpochMs", selectedOccurredEpochMs);
        outState.putBoolean("customDateChosen", customDateChosen);
        outState.putBoolean("feeVisible", feeVisible);
        outState.putBoolean("moreOptionsExpanded", moreOptionsExpanded);
        outState.putBoolean("nonCashExpense", nonCashExpense);
        outState.putBoolean("installmentsEnabled", installmentsEnabled);
        outState.putInt("installmentCount", installmentCount);
        outState.putString("installmentUnit", installmentUnit.name());
        outState.putLong("firstDueEpochDay", firstDueEpochDay);
        outState.putString("activeCommandId", activeCommandId);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = SheetQuickAddBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (host == null) {
            dismissAllowingStateLoss();
            return;
        }

        configureSheetKeyboard(binding.quickAddScroll, this::handleImeVisibilityChanged);

        // Re-attach date picker listeners across rotation
        attachExistingDatePickers();

        binding.etQuickFee.setKeyListener(NagareUiUtils.createDecimalKeyListener(false));

        switch (entryType) {
            case "INFLOW": binding.toggleEntryType.check(R.id.btnTypeInflow); break;
            case "TRANSFER": binding.toggleEntryType.check(R.id.btnTypeTransfer); break;
            case "IOU": binding.toggleEntryType.check(R.id.btnTypeIou); break;
            default: binding.toggleEntryType.check(R.id.btnTypeOutflow); break;
        }
        binding.toggleIouDirection.check(iouLentByMe ? R.id.btnIouLent : R.id.btnIouBorrowed);
        binding.toggleInstallmentFreq.check(installmentUnit == RecurrenceUnit.WEEK ? R.id.btnFreqWeekly : R.id.btnFreqMonthly);
        binding.switchNonCashExpense.setChecked(nonCashExpense);
        binding.switchInstallments.setChecked(installmentsEnabled);

        binding.toggleEntryType.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            if (id == R.id.btnTypeInflow) entryType = "INFLOW";
            else if (id == R.id.btnTypeTransfer) entryType = "TRANSFER";
            else if (id == R.id.btnTypeIou) entryType = "IOU";
            else entryType = "OUTFLOW";
            activeCommandId = NagareBridge.nextUlid();
            updateModeVisibility();
            rebuildCategoryChips();
            updateAmountDisplay();
        });

        binding.toggleIouDirection.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            iouLentByMe = (id == R.id.btnIouLent);
            if (iouLentByMe && nonCashExpense) {
                nonCashExpense = false;
                binding.switchNonCashExpense.setChecked(false);
            }
            updateModeVisibility();
            rebuildCategoryChips();
            updateAmountDisplay();
        });

        // Clicking Amount Hero ALWAYS returns focus cleanly from Gboard to the numeric keypad
        binding.cardAmountHero.setOnClickListener(v -> returnToKeypad());
        binding.btnBackToKeypad.setOnClickListener(v -> returnToKeypad());
        binding.btnImeSave.setOnClickListener(v -> performSave());

        // Bidirectional Person text <-> Person chip sync
        binding.etNewPerson.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (!suppressPersonTextWatch && s != null && !s.toString().trim().isEmpty()) {
                    if (selectedPersonId != null) {
                        selectedPersonId = null;
                        binding.chipGroupPerson.clearCheck();
                    }
                }
                hideError();
            }
        });

        binding.chipQuickDate.setOnClickListener(v -> openTxnDatePicker());
        binding.chipQuickFeeToggle.setOnClickListener(v -> {
            feeVisible = !feeVisible;
            if (!feeVisible && binding.etQuickFee.getText() != null) {
                binding.etQuickFee.setText("");
            }
            updateModeVisibility();
            if (feeVisible) {
                NagareUiUtils.showKeyboard(binding.etQuickFee);
                scrollViewIntoSight(binding.quickAddScroll, binding.tilQuickFee);
            }
        });

        binding.btnQuickMoreOptions.setOnClickListener(v -> {
            moreOptionsExpanded = !moreOptionsExpanded;
            updateModeVisibility();
            if (moreOptionsExpanded) {
                scrollViewIntoSight(binding.quickAddScroll, binding.layoutIouMoreOptions);
            }
        });

        binding.switchNonCashExpense.setOnCheckedChangeListener((btn, checked) -> {
            nonCashExpense = checked;
            updateModeVisibility();
            rebuildCategoryChips();
            updateAmountDisplay();
        });

        binding.switchInstallments.setOnCheckedChangeListener((btn, checked) -> {
            installmentsEnabled = checked;
            updateModeVisibility();
            updateInstallmentPreview();
        });

        binding.toggleInstallmentFreq.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            installmentUnit = (id == R.id.btnFreqWeekly) ? RecurrenceUnit.WEEK : RecurrenceUnit.MONTH;
            LocalDate today = LocalDate.now(KarachiCalendar.INSTANCE.getZONE());
            firstDueEpochDay = (installmentUnit == RecurrenceUnit.WEEK ? today.plusWeeks(1) : today.plusMonths(1)).toEpochDay();
            updateDateChips();
            updateInstallmentPreview();
        });

        binding.chipFirstDueDate.setOnClickListener(v -> openDueDatePicker());

        host.getAccountsLive().observe(getViewLifecycleOwner(), list -> {
            accounts = list != null ? list : Collections.emptyList();
            rebuildAccountChips();
        });
        host.getCategoriesLive().observe(getViewLifecycleOwner(), list -> {
            categories = list != null ? list : Collections.emptyList();
            rebuildCategoryChips();
        });
        host.getPeopleLive().observe(getViewLifecycleOwner(), list -> {
            people = list != null ? list : Collections.emptyList();
            rebuildPersonChips();
        });

        rebuildInstallmentCountChips();
        wireKeypad();
        updateDateChips();
        updateModeVisibility();
        updateAmountDisplay();
    }

    private void handleImeVisibilityChanged(boolean imeVisible) {
        if (binding == null) return;
        binding.toggleEntryType.setVisibility(imeVisible ? View.GONE : View.VISIBLE);
        binding.gridKeypad.setVisibility(imeVisible ? View.GONE : View.VISIBLE);
        binding.imeActionBar.setVisibility(imeVisible ? View.VISIBLE : View.GONE);

        int strokeColor = ContextCompat.getColor(
                requireContext(),
                imeVisible ? R.color.nagare_border : R.color.nagare_primary
        );
        binding.cardAmountHero.setStrokeColor(strokeColor);
        binding.tvAmountTapHint.setText(imeVisible ? "Tap amount to edit" : "Amount");

        // Only clear text focus when transitioning from keyboard visible -> hidden
        if (wasImeVisible && !imeVisible) {
            clearTextFieldFocus();
        }
        wasImeVisible = imeVisible;
    }

    private void returnToKeypad() {
        if (binding == null) return;
        boolean imeWasVisible = isImeCurrentlyVisible(binding.getRoot());
        clearTextFieldFocus();
        hideKeyboard(binding.getRoot());
        if (!imeWasVisible) {
            binding.gridKeypad.setVisibility(View.VISIBLE);
            binding.imeActionBar.setVisibility(View.GONE);
            binding.cardAmountHero.setStrokeColor(ContextCompat.getColor(requireContext(), R.color.nagare_primary));
            binding.tvAmountTapHint.setText("Amount");
        }
    }

    private void clearTextFieldFocus() {
        if (binding == null) return;
        binding.etQuickNote.clearFocus();
        binding.etQuickFee.clearFocus();
        binding.etNewPerson.clearFocus();
        binding.focusSink.requestFocus();
    }

    private void wireKeypad() {
        View.OnClickListener digitClick = v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (binding != null && (binding.etQuickNote.hasFocus() || binding.etQuickFee.hasFocus() || binding.etNewPerson.hasFocus())) {
                clearTextFieldFocus();
                hideKeyboard(binding.getRoot());
            }
            String token = ((android.widget.Button) v).getText().toString();
            if ("−".equals(token)) token = "-";
            if ("×".equals(token)) token = "*";
            expression = KeypadMath.INSTANCE.appendToken(expression, token);
            hideError();
            updateAmountDisplay();
        };

        binding.key0.setOnClickListener(digitClick);
        binding.key1.setOnClickListener(digitClick);
        binding.key2.setOnClickListener(digitClick);
        binding.key3.setOnClickListener(digitClick);
        binding.key4.setOnClickListener(digitClick);
        binding.key5.setOnClickListener(digitClick);
        binding.key6.setOnClickListener(digitClick);
        binding.key7.setOnClickListener(digitClick);
        binding.key8.setOnClickListener(digitClick);
        binding.key9.setOnClickListener(digitClick);
        binding.keyDot.setOnClickListener(digitClick);
        binding.keyPlus.setOnClickListener(digitClick);
        binding.keyMinus.setOnClickListener(digitClick);
        binding.keyMul.setOnClickListener(digitClick);

        binding.keyBack.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            expression = KeypadMath.INSTANCE.backspace(expression);
            hideError();
            updateAmountDisplay();
        });
        binding.keyBack.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            expression = "";
            hideError();
            updateAmountDisplay();
            return true;
        });

        binding.keySave.setOnClickListener(v -> performSave());
    }

    private void attachExistingDatePickers() {
        MaterialDatePicker<Long> txnPicker = (MaterialDatePicker<Long>) getChildFragmentManager().findFragmentByTag(TAG_PICK_TXN_DATE);
        if (txnPicker != null) {
            txnPicker.clearOnPositiveButtonClickListeners();
            txnPicker.addOnPositiveButtonClickListener(this::onTxnDatePicked);
        }
        MaterialDatePicker<Long> duePicker = (MaterialDatePicker<Long>) getChildFragmentManager().findFragmentByTag(TAG_PICK_DUE_DATE);
        if (duePicker != null) {
            duePicker.clearOnPositiveButtonClickListeners();
            duePicker.addOnPositiveButtonClickListener(this::onDueDatePicked);
        }
    }

    private void openTxnDatePicker() {
        if (getChildFragmentManager().findFragmentByTag(TAG_PICK_TXN_DATE) != null) return;
        LocalDate current = KarachiCalendar.INSTANCE.localDate(selectedOccurredEpochMs);
        long utcSelection = current.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        MaterialDatePicker<Long> picker = MaterialDatePicker.Builder.datePicker()
                .setTitleText("Pick date")
                .setSelection(utcSelection)
                .build();
        picker.addOnPositiveButtonClickListener(this::onTxnDatePicked);
        picker.show(getChildFragmentManager(), TAG_PICK_TXN_DATE);
    }

    private void onTxnDatePicked(Long utcMillis) {
        if (utcMillis == null) return;
        LocalDate picked = Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate();
        LocalTime nowTime = ZonedDateTime.now(KarachiCalendar.INSTANCE.getZONE()).toLocalTime();
        selectedOccurredEpochMs = picked.atTime(nowTime).atZone(KarachiCalendar.INSTANCE.getZONE()).toInstant().toEpochMilli();
        customDateChosen = !picked.equals(LocalDate.now(KarachiCalendar.INSTANCE.getZONE()));
        updateDateChips();
    }

    private void openDueDatePicker() {
        if (getChildFragmentManager().findFragmentByTag(TAG_PICK_DUE_DATE) != null) return;
        long utcSelection = LocalDate.ofEpochDay(firstDueEpochDay).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        MaterialDatePicker<Long> picker = MaterialDatePicker.Builder.datePicker()
                .setTitleText("First payment date")
                .setSelection(utcSelection)
                .build();
        picker.addOnPositiveButtonClickListener(this::onDueDatePicked);
        picker.show(getChildFragmentManager(), TAG_PICK_DUE_DATE);
    }

    private void onDueDatePicked(Long utcMillis) {
        if (utcMillis == null) return;
        firstDueEpochDay = Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay();
        updateDateChips();
        updateInstallmentPreview();
    }

    private void updateDateChips() {
        if (binding == null) return;
        LocalDate d = KarachiCalendar.INSTANCE.localDate(selectedOccurredEpochMs);
        LocalDate today = LocalDate.now(KarachiCalendar.INSTANCE.getZONE());
        if (d.equals(today)) {
            binding.chipQuickDate.setText("Today");
        } else if (d.equals(today.minusDays(1))) {
            binding.chipQuickDate.setText("Yesterday");
        } else {
            binding.chipQuickDate.setText(NagareUiUtils.formatEpochDay(d.toEpochDay()));
        }
        binding.chipFirstDueDate.setText("Starts " + NagareUiUtils.formatEpochDay(firstDueEpochDay));
    }

    private void updateModeVisibility() {
        if (binding == null) return;
        boolean isTransfer = "TRANSFER".equals(entryType);
        boolean isIou = "IOU".equals(entryType);
        boolean isNonCashBorrow = isIou && !iouLentByMe && nonCashExpense;
        boolean allowFee = !(isIou && !iouLentByMe);

        binding.toggleIouDirection.setVisibility(isIou ? View.VISIBLE : View.GONE);
        binding.layoutPerson.setVisibility(isIou ? View.VISIBLE : View.GONE);
        binding.layoutFromAccount.setVisibility(isNonCashBorrow ? View.GONE : View.VISIBLE);
        binding.layoutToAccount.setVisibility(isTransfer ? View.VISIBLE : View.GONE);
        binding.layoutCategory.setVisibility((!isTransfer && !isIou) || isNonCashBorrow ? View.VISIBLE : View.GONE);

        if (isTransfer) {
            binding.tvFromAccountLabel.setText("FROM ACCOUNT");
        } else if ("INFLOW".equals(entryType) || (isIou && !iouLentByMe)) {
            binding.tvFromAccountLabel.setText("PAID INTO");
        } else {
            binding.tvFromAccountLabel.setText("PAID FROM");
        }

        binding.chipQuickFeeToggle.setVisibility(allowFee ? View.VISIBLE : View.GONE);
        binding.tilQuickFee.setVisibility(allowFee && feeVisible ? View.VISIBLE : View.GONE);
        binding.chipQuickFeeToggle.setText(feeVisible ? "Hide fee" : "+ Fee");
        if (!allowFee && binding.etQuickFee.getText() != null) {
            binding.etQuickFee.setText("");
            feeVisible = false;
        }

        binding.btnQuickMoreOptions.setVisibility(isIou ? View.VISIBLE : View.GONE);
        binding.btnQuickMoreOptions.setText(moreOptionsExpanded ? "More options ▴" : "More options ▾");
        binding.layoutIouMoreOptions.setVisibility(isIou && moreOptionsExpanded ? View.VISIBLE : View.GONE);
        binding.switchNonCashExpense.setVisibility(isIou && !iouLentByMe ? View.VISIBLE : View.GONE);
        binding.layoutInstallmentConfig.setVisibility(isIou && moreOptionsExpanded && installmentsEnabled ? View.VISIBLE : View.GONE);

        updateInstallmentPreview();
    }

    private void updateAmountDisplay() {
        if (binding == null || host == null) return;
        KeypadMath.Evaluation eval = KeypadMath.INSTANCE.evaluate(expression);
        Long paisa = eval.getPaisa();
        if (eval.getHasOperator()) {
            binding.tvExprPreview.setVisibility(View.VISIBLE);
            binding.tvExprPreview.setText(expression.replace("-", "−"));
        } else {
            binding.tvExprPreview.setVisibility(View.GONE);
        }

        if (eval.isError() || paisa == null) {
            binding.tvAmountDisplay.setText("Check math");
            binding.tvAmountDisplay.setTextColor(ContextCompat.getColor(requireContext(), R.color.nagare_outflow));
            binding.btnImeSave.setText("Save");
            updateInstallmentPreview();
            return;
        }

        String liveFormatted = KeypadMath.INSTANCE.formatLiveDisplay(expression, host.currentPrefs().getGroupingStyle());
        binding.tvAmountDisplay.setText(liveFormatted);

        int colorRes;
        if ("INFLOW".equals(entryType) || ("IOU".equals(entryType) && !iouLentByMe && !nonCashExpense)) {
            colorRes = R.color.nagare_inflow;
        } else if ("TRANSFER".equals(entryType)) {
            colorRes = R.color.nagare_transfer;
        } else {
            colorRes = R.color.nagare_outflow;
        }
        binding.tvAmountDisplay.setTextColor(ContextCompat.getColor(requireContext(), colorRes));

        String saveText = paisa > 0L
                ? "Save " + MoneyFormatter.INSTANCE.format(paisa, false, false, host.currentPrefs().getGroupingStyle(), "PKR")
                : "Save";
        binding.btnImeSave.setText(saveText);
        updateInstallmentPreview();
    }

    private void updateInstallmentPreview() {
        if (binding == null || host == null || !installmentsEnabled || !"IOU".equals(entryType)) return;
        Long paisa = KeypadMath.INSTANCE.evaluate(expression).getPaisa();
        if (paisa == null || paisa < installmentCount) {
            binding.tvInstallmentPreview.setText(installmentCount + " payments · Enter amount above to see breakdown");
            return;
        }
        LocalDate firstDue = LocalDate.ofEpochDay(firstDueEpochDay);
        List<pk.nagare.core.model.PlannedInstallment> specs = InstallmentScheduleCalculator.INSTANCE.generateRegularSchedule(
                paisa,
                installmentCount,
                firstDue,
                installmentUnit,
                1,
                firstDue.getDayOfMonth()
        );
        if (specs.isEmpty()) return;
        long firstAmt = specs.get(0).getPrincipalPaisa();
        long lastAmt = specs.get(specs.size() - 1).getPrincipalPaisa();
        String firstFmt = MoneyFormatter.INSTANCE.format(firstAmt, false, false, host.currentPrefs().getGroupingStyle(), "PKR");
        String startLabel = NagareUiUtils.formatEpochDay(firstDueEpochDay);
        if (firstAmt == lastAmt) {
            binding.tvInstallmentPreview.setText(installmentCount + " × " + firstFmt + ", starting " + startLabel);
        } else {
            String lastFmt = MoneyFormatter.INSTANCE.format(lastAmt, false, false, host.currentPrefs().getGroupingStyle(), "PKR");
            binding.tvInstallmentPreview.setText((installmentCount - 1) + " × " + firstFmt + " + final " + lastFmt + ", starting " + startLabel);
        }
    }

    private void rebuildInstallmentCountChips() {
        binding.chipGroupInstallmentCount.removeAllViews();
        for (int count : INSTALLMENT_PRESETS) {
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), count + "×", count == installmentCount);
            chip.setOnClickListener(v -> {
                installmentCount = count;
                updateInstallmentPreview();
            });
            binding.chipGroupInstallmentCount.addView(chip);
        }
    }

    private void rebuildAccountChips() {
        if (binding == null) return;
        binding.chipGroupAccount.removeAllViews();
        binding.chipGroupToAccount.removeAllViews();
        if (accounts.isEmpty()) return;

        boolean fromFound = false;
        boolean toFound = false;
        for (AccountWithBalanceRow a : accounts) {
            if (a.getId().equals(selectedAccountId)) fromFound = true;
            if (a.getId().equals(selectedToAccountId)) toFound = true;
        }
        if (!fromFound) selectedAccountId = accounts.get(0).getId();
        if (!toFound || selectedToAccountId == null || selectedToAccountId.equals(selectedAccountId)) {
            selectedToAccountId = accounts.size() > 1 ? accounts.get(1).getId() : accounts.get(0).getId();
        }

        for (AccountWithBalanceRow acct : accounts) {
            Chip fromChip = NagareUiUtils.createFilterChip(requireContext(), acct.getName(), acct.getId().equals(selectedAccountId));
            fromChip.setOnClickListener(v -> {
                selectedAccountId = acct.getId();
                if (selectedAccountId.equals(selectedToAccountId) && accounts.size() > 1) {
                    for (AccountWithBalanceRow other : accounts) {
                        if (!other.getId().equals(selectedAccountId)) {
                            selectedToAccountId = other.getId();
                            rebuildAccountChips();
                            break;
                        }
                    }
                }
            });
            binding.chipGroupAccount.addView(fromChip);

            Chip toChip = NagareUiUtils.createFilterChip(requireContext(), acct.getName(), acct.getId().equals(selectedToAccountId));
            toChip.setOnClickListener(v -> selectedToAccountId = acct.getId());
            binding.chipGroupToAccount.addView(toChip);
        }
    }

    private void rebuildCategoryChips() {
        if (binding == null) return;
        binding.chipGroupCategory.removeAllViews();
        String targetKind = "INFLOW".equals(entryType) ? "INCOME" : "EXPENSE";
        boolean stillValid = false;
        for (CategoryEntity c : categories) {
            if (targetKind.equals(c.getKind()) && c.getId().equals(selectedCategoryId)) {
                stillValid = true;
                break;
            }
        }
        if (!stillValid) selectedCategoryId = null;

        for (CategoryEntity cat : categories) {
            if (!targetKind.equals(cat.getKind())) continue;
            if (selectedCategoryId == null) selectedCategoryId = cat.getId();
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), cat.getName(), cat.getId().equals(selectedCategoryId));
            chip.setOnClickListener(v -> selectedCategoryId = cat.getId());
            binding.chipGroupCategory.addView(chip);
        }
    }

    private void rebuildPersonChips() {
        if (binding == null) return;
        binding.chipGroupPerson.removeAllViews();
        for (PersonEntity p : people) {
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), p.getDisplayName(), p.getId().equals(selectedPersonId));
            chip.setOnClickListener(v -> {
                if (chip.isChecked()) {
                    selectedPersonId = p.getId();
                    suppressPersonTextWatch = true;
                    if (binding.etNewPerson.getText() != null) binding.etNewPerson.setText("");
                    suppressPersonTextWatch = false;
                } else if (p.getId().equals(selectedPersonId)) {
                    selectedPersonId = null;
                }
                hideError();
            });
            binding.chipGroupPerson.addView(chip);
        }
    }

    private void performSave() {
        if (isSaving || host == null) return;
        hideError();
        Long amountPaisa = KeypadMath.INSTANCE.evaluate(expression).getPaisa();
        if (amountPaisa == null || amountPaisa <= 0L) {
            showError("Enter an amount like 250 or 0.47.");
            return;
        }

        boolean isNonCashBorrow = "IOU".equals(entryType) && !iouLentByMe && nonCashExpense;
        if (!isNonCashBorrow && selectedAccountId == null) {
            showError("Choose an account first.");
            return;
        }

        long feePaisa = 0L;
        if (feeVisible && binding.etQuickFee.getText() != null) {
            String feeStr = binding.etQuickFee.getText().toString().trim();
            if (!feeStr.isEmpty()) {
                try {
                    feePaisa = Money.Companion.parseUserInput(feeStr, "PKR").getAmountPaisa();
                    if (feePaisa < 0L) {
                        showError("Fee can't be negative.");
                        return;
                    }
                } catch (Throwable t) {
                    showError("Enter a valid fee like 15 or 2.50.");
                    return;
                }
            }
        }

        String noteStr = binding.etQuickNote.getText() != null ? binding.etQuickNote.getText().toString().trim() : "";
        String note = noteStr.isEmpty() ? null : noteStr;
        long occurredAt = customDateChosen ? selectedOccurredEpochMs : System.currentTimeMillis();

        isSaving = true;
        binding.keySave.setEnabled(false);
        binding.btnImeSave.setEnabled(false);

        NagareBridge.ResultCallback<String> onSaved = id -> {
            isSaving = false;
            if (!isAdded() || host == null) return;
            dismissWithMessage("Saved " + MoneyFormatter.INSTANCE.format(amountPaisa, false, false, host.currentPrefs().getGroupingStyle(), "PKR"));
        };
        NagareBridge.ErrorCallback onErr = msg -> {
            isSaving = false;
            if (!isAdded() || binding == null) return;
            binding.keySave.setEnabled(true);
            binding.btnImeSave.setEnabled(true);
            showError(msg);
        };

        switch (entryType) {
            case "INFLOW":
                host.getBridge().recordInflowWithDate(selectedAccountId, amountPaisa, feePaisa, selectedCategoryId, note, occurredAt, activeCommandId, onSaved, onErr);
                break;
            case "TRANSFER":
                if (selectedToAccountId == null || selectedToAccountId.equals(selectedAccountId)) {
                    resetSaving();
                    showError("Pick two different accounts for a transfer.");
                    return;
                }
                host.getBridge().recordTransferWithDate(selectedAccountId, selectedToAccountId, amountPaisa, feePaisa, note, occurredAt, activeCommandId, onSaved, onErr);
                break;
            case "IOU":
                String newName = binding.etNewPerson.getText() != null ? binding.etNewPerson.getText().toString().trim() : "";
                String targetPersonId = !newName.isEmpty() ? null : selectedPersonId;
                if (targetPersonId == null && newName.isEmpty()) {
                    resetSaving();
                    showError("Pick a person or type a new name.");
                    return;
                }
                if (installmentsEnabled && amountPaisa < installmentCount) {
                    resetSaving();
                    showError("Amount is too small to split into " + installmentCount + " payments.");
                    return;
                }
                host.getBridge().recordIouWithPlan(
                        isNonCashBorrow ? null : selectedAccountId,
                        targetPersonId,
                        newName.isEmpty() ? null : newName,
                        iouLentByMe,
                        isNonCashBorrow,
                        isNonCashBorrow ? selectedCategoryId : null,
                        amountPaisa,
                        iouLentByMe ? feePaisa : 0L,
                        note,
                        installmentsEnabled ? installmentCount : null,
                        installmentUnit,
                        1,
                        installmentsEnabled ? firstDueEpochDay : null,
                        occurredAt,
                        activeCommandId,
                        onSaved,
                        onErr
                );
                break;
            default:
                host.getBridge().recordOutflowWithDate(selectedAccountId, amountPaisa, feePaisa, selectedCategoryId, note, occurredAt, activeCommandId, onSaved, onErr);
                break;
        }
    }

    private void resetSaving() {
        isSaving = false;
        if (binding != null) {
            binding.keySave.setEnabled(true);
            binding.btnImeSave.setEnabled(true);
        }
    }

    private void showError(@NonNull String msg) {
        if (binding == null) return;
        binding.tvQuickError.setText(msg);
        binding.tvQuickError.setVisibility(View.VISIBLE);
        scrollViewIntoSight(binding.quickAddScroll, binding.tvQuickError);
    }

    private void hideError() {
        if (binding == null) return;
        binding.tvQuickError.setVisibility(View.GONE);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
