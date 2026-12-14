package pk.nagare.app.feature.entry;

import android.content.Context;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.chip.Chip;

import java.util.Collections;
import java.util.List;

import pk.nagare.app.R;
import pk.nagare.app.bridge.NagareBridge;
import pk.nagare.app.databinding.SheetQuickAddBinding;
import pk.nagare.app.ui.NagareHost;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.database.dao.AccountWithBalanceRow;
import pk.nagare.core.database.entity.CategoryEntity;
import pk.nagare.core.database.entity.PersonEntity;
import pk.nagare.core.model.Money;
import pk.nagare.core.model.MoneyFormatter;

public final class QuickAddBottomSheet extends BottomSheetDialogFragment {

    private static final String ARG_INITIAL_TYPE = "initial_type";

    public static QuickAddBottomSheet newInstance(@NonNull String initialType) {
        QuickAddBottomSheet sheet = new QuickAddBottomSheet();
        Bundle args = new Bundle();
        args.putString(ARG_INITIAL_TYPE, initialType);
        sheet.setArguments(args);
        return sheet;
    }

    private SheetQuickAddBinding binding;
    private NagareHost host;

    private String entryType = "OUTFLOW"; // OUTFLOW, INFLOW, TRANSFER, IOU
    private boolean iouLentByMe = true;
    private String expression = "";
    private String selectedAccountId = null;
    private String selectedToAccountId = null;
    private String selectedCategoryId = null;
    private String selectedPersonId = null;
    private boolean isSaving = false;
    private String activeCommandId = NagareBridge.nextUlid();

    private List<AccountWithBalanceRow> accounts = Collections.emptyList();
    private List<CategoryEntity> categories = Collections.emptyList();
    private List<PersonEntity> people = Collections.emptyList();

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        host = (NagareHost) context;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = SheetQuickAddBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onStart() {
        super.onStart();
        if (getDialog() instanceof BottomSheetDialog) {
            BottomSheetDialog d = (BottomSheetDialog) getDialog();
            d.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
            d.getBehavior().setSkipCollapsed(true);
        }
    }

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
            activeCommandId = savedInstanceState.getString("activeCommandId", NagareBridge.nextUlid());
        } else if (getArguments() != null) {
            entryType = getArguments().getString(ARG_INITIAL_TYPE, "OUTFLOW");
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
        outState.putString("activeCommandId", activeCommandId);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        NagareUiUtils.applyBottomSheetInsets(binding.quickAddContent, 24);

        switch (entryType) {
            case "INFLOW": binding.toggleEntryType.check(R.id.btnTypeInflow); break;
            case "TRANSFER": binding.toggleEntryType.check(R.id.btnTypeTransfer); break;
            case "IOU": binding.toggleEntryType.check(R.id.btnTypeIou); break;
            default: binding.toggleEntryType.check(R.id.btnTypeOutflow); break;
        }
        binding.toggleIouDirection.check(iouLentByMe ? R.id.btnIouLent : R.id.btnIouBorrowed);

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
            updateModeVisibility();
            updateAmountDisplay();
        });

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

        wireKeypad();
        updateModeVisibility();
        updateAmountDisplay();
    }

    private void wireKeypad() {
        View.OnClickListener digitClick = v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            String token = ((android.widget.Button) v).getText().toString();
            if ("−".equals(token)) token = "-";
            if ("×".equals(token)) token = "*";
            expression = KeypadMath.INSTANCE.appendToken(expression, token);
            binding.tvQuickError.setVisibility(View.GONE);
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
            binding.tvQuickError.setVisibility(View.GONE);
            updateAmountDisplay();
        });
        binding.keyBack.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            expression = "";
            binding.tvQuickError.setVisibility(View.GONE);
            updateAmountDisplay();
            return true;
        });

        binding.keySave.setOnClickListener(v -> performSave());
    }

    private void updateModeVisibility() {
        boolean isTransfer = "TRANSFER".equals(entryType);
        boolean isIou = "IOU".equals(entryType);
        boolean hideFee = isIou && !iouLentByMe;
        binding.toggleIouDirection.setVisibility(isIou ? View.VISIBLE : View.GONE);
        binding.layoutToAccount.setVisibility(isTransfer ? View.VISIBLE : View.GONE);
        binding.layoutCategory.setVisibility(!isTransfer && !isIou ? View.VISIBLE : View.GONE);
        binding.layoutPerson.setVisibility(isIou ? View.VISIBLE : View.GONE);
        binding.tvFromAccountLabel.setText(isTransfer ? "FROM ACCOUNT" : "ACCOUNT");
        binding.tilQuickFee.setVisibility(hideFee ? View.GONE : View.VISIBLE);
        if (hideFee && binding.etQuickFee.getText() != null) {
            binding.etQuickFee.setText("");
        }
    }

    private void updateAmountDisplay() {
        KeypadMath.Evaluation eval = KeypadMath.INSTANCE.evaluate(expression);
        Long paisa = eval.getPaisa();
        if (eval.getHasOperator()) {
            binding.tvExprPreview.setVisibility(View.VISIBLE);
            binding.tvExprPreview.setText(expression.replace("-", "−"));
        } else {
            binding.tvExprPreview.setVisibility(View.GONE);
        }

        if (eval.isError() || paisa == null) {
            binding.tvAmountDisplay.setText("Invalid");
            binding.tvAmountDisplay.setTextColor(ContextCompat.getColor(requireContext(), R.color.nagare_outflow));
            return;
        }

        String formatted = MoneyFormatter.INSTANCE.format(
                paisa,
                false,
                false,
                host.currentPrefs().getGroupingStyle(),
                "PKR"
        );
        binding.tvAmountDisplay.setText(formatted);

        int colorRes;
        if ("INFLOW".equals(entryType) || ("IOU".equals(entryType) && !iouLentByMe)) {
            colorRes = R.color.nagare_inflow;
        } else if ("TRANSFER".equals(entryType)) {
            colorRes = R.color.nagare_transfer;
        } else {
            colorRes = R.color.nagare_outflow;
        }
        binding.tvAmountDisplay.setTextColor(ContextCompat.getColor(requireContext(), colorRes));
    }

    private void rebuildAccountChips() {
        binding.chipGroupAccount.removeAllViews();
        binding.chipGroupToAccount.removeAllViews();
        if (accounts.isEmpty()) return;

        if (selectedAccountId == null) selectedAccountId = accounts.get(0).getId();
        if (selectedToAccountId == null || selectedToAccountId.equals(selectedAccountId)) {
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
        binding.chipGroupPerson.removeAllViews();
        for (PersonEntity p : people) {
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), p.getDisplayName(), p.getId().equals(selectedPersonId));
            chip.setOnClickListener(v -> {
                selectedPersonId = p.getId();
                if (binding.etNewPerson.getText() != null) binding.etNewPerson.setText("");
            });
            binding.chipGroupPerson.addView(chip);
        }
    }

    private void performSave() {
        if (isSaving) return;
        Long amountPaisa = KeypadMath.INSTANCE.evaluate(expression).getPaisa();
        if (amountPaisa == null || amountPaisa <= 0L) {
            showError("Enter an amount greater than Rs. 0");
            return;
        }
        if (selectedAccountId == null) {
            showError("Select an account first");
            return;
        }

        long feePaisa = 0L;
        String feeStr = binding.etQuickFee.getText() != null ? binding.etQuickFee.getText().toString().trim() : "";
        if (!feeStr.isEmpty()) {
            try {
                feePaisa = Money.Companion.parseDecimal(feeStr, "PKR").getAmountPaisa();
                if (feePaisa < 0L) {
                    showError("Fee cannot be negative");
                    return;
                }
            } catch (Throwable t) {
                showError("Invalid fee amount");
                return;
            }
        }

        String noteStr = binding.etQuickNote.getText() != null ? binding.etQuickNote.getText().toString().trim() : "";
        String note = noteStr.isEmpty() ? null : noteStr;

        isSaving = true;
        binding.keySave.setEnabled(false);

        NagareBridge.ResultCallback<String> onSaved = id -> {
            isSaving = false;
            if (!isAdded() || host == null) return;
            host.showMessage("Saved " + MoneyFormatter.INSTANCE.format(amountPaisa, false, false, host.currentPrefs().getGroupingStyle(), "PKR"));
            dismissAllowingStateLoss();
        };
        NagareBridge.ErrorCallback onErr = msg -> {
            isSaving = false;
            if (!isAdded() || binding == null) return;
            binding.keySave.setEnabled(true);
            showError(msg);
        };

        switch (entryType) {
            case "INFLOW":
                host.getBridge().recordInflow(selectedAccountId, amountPaisa, feePaisa, selectedCategoryId, note, activeCommandId, onSaved, onErr);
                break;
            case "TRANSFER":
                if (selectedToAccountId == null || selectedToAccountId.equals(selectedAccountId)) {
                    isSaving = false;
                    binding.keySave.setEnabled(true);
                    showError("Choose two different accounts for transfer");
                    return;
                }
                host.getBridge().recordTransfer(selectedAccountId, selectedToAccountId, amountPaisa, feePaisa, note, activeCommandId, onSaved, onErr);
                break;
            case "IOU":
                String newName = binding.etNewPerson.getText() != null ? binding.etNewPerson.getText().toString().trim() : "";
                String targetPersonId = !newName.isEmpty() ? null : selectedPersonId;
                if (targetPersonId == null && newName.isEmpty()) {
                    isSaving = false;
                    binding.keySave.setEnabled(true);
                    showError("Select a person or type a new name");
                    return;
                }
                host.getBridge().recordIou(selectedAccountId, targetPersonId, newName.isEmpty() ? null : newName, iouLentByMe, amountPaisa, feePaisa, note, activeCommandId, onSaved, onErr);
                break;
            default:
                host.getBridge().recordOutflow(selectedAccountId, amountPaisa, feePaisa, selectedCategoryId, note, activeCommandId, onSaved, onErr);
                break;
        }
    }

    private void showError(@NonNull String msg) {
        binding.tvQuickError.setText(msg);
        binding.tvQuickError.setVisibility(View.VISIBLE);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
