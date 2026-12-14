package pk.nagare.app.feature.entry;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.chip.Chip;

import java.util.ArrayList;
import java.util.List;

import pk.nagare.app.databinding.SheetTransactionDetailBinding;
import pk.nagare.app.ui.NagareHost;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.database.dao.TransactionSummaryRow;
import pk.nagare.core.database.entity.CategoryEntity;
import pk.nagare.core.model.TransactionType;

public final class TransactionDetailBottomSheet extends BottomSheetDialogFragment {

    private SheetTransactionDetailBinding binding;
    private NagareHost host;
    @Nullable private TransactionSummaryRow txn;
    @Nullable private String selectedCategoryId;

    public static TransactionDetailBottomSheet newInstance(@NonNull TransactionSummaryRow row) {
        TransactionDetailBottomSheet sheet = new TransactionDetailBottomSheet();
        sheet.txn = row;
        return sheet;
    }

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        host = (NagareHost) context;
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
        if (txn == null) {
            dismissAllowingStateLoss();
            return;
        }

        selectedCategoryId = txn.getCategoryId();
        String title = NagareUiUtils.titleFor(txn);
        binding.tvDetailTitle.setText(title);
        binding.tvDetailMeta.setText(txn.getAccountName() + " · " + txn.getSource() + " · " + NagareUiUtils.formatDayTime(txn.getOccurredAtEpochMs()));

        long disp = NagareUiUtils.displayAmountPaisa(txn);
        boolean showPlus = TransactionType.INFLOW.name().equals(txn.getType());
        binding.tvDetailAmount.setText(NagareUiUtils.formatMoney(disp, host.currentPrefs(), host.isPrivacyMasked(), false, showPlus));
        binding.tvDetailAmount.setTextColor(NagareUiUtils.amountColor(requireContext(), txn));

        StringBuilder extra = new StringBuilder();
        if (txn.getFeePaisa() > 0L) {
            extra.append("Fee: ").append(NagareUiUtils.formatMoney(txn.getFeePaisa(), host.currentPrefs(), host.isPrivacyMasked(), false, false));
        }
        if (txn.getExternalRefId() != null && !txn.getExternalRefId().isEmpty()) {
            if (extra.length() > 0) extra.append("  ·  ");
            extra.append("TID: ").append(txn.getExternalRefId());
        }
        if (extra.length() > 0) {
            binding.tvDetailExtra.setText(extra.toString());
            binding.tvDetailExtra.setVisibility(View.VISIBLE);
        }

        if (txn.getNote() != null) {
            binding.etDetailNote.setText(txn.getNote());
        }

        boolean supportsCategory = TransactionType.OUTFLOW.name().equals(txn.getType())
                || TransactionType.INFLOW.name().equals(txn.getType());
        binding.scrollDetailCategories.setVisibility(supportsCategory ? View.VISIBLE : View.GONE);

        if (supportsCategory) {
            String targetKind = TransactionType.INFLOW.name().equals(txn.getType()) ? "INCOME" : "EXPENSE";
            host.getCategoriesLive().observe(getViewLifecycleOwner(), cats -> {
                binding.chipGroupDetailCategory.removeAllViews();
                if (cats == null) return;
                List<CategoryEntity> sorted = new ArrayList<>();
                for (CategoryEntity c : cats) {
                    if (targetKind.equals(c.getKind())) sorted.add(c);
                }
                sorted.sort((a, b) -> Boolean.compare(b.getId().equals(selectedCategoryId), a.getId().equals(selectedCategoryId)));
                for (CategoryEntity c : sorted) {
                    Chip chip = NagareUiUtils.createFilterChip(requireContext(), c.getName(), c.getId().equals(selectedCategoryId));
                    chip.setOnClickListener(v -> selectedCategoryId = c.getId());
                    binding.chipGroupDetailCategory.addView(chip);
                }
            });
        }

        binding.btnDetailSave.setOnClickListener(v -> {
            String noteText = binding.etDetailNote.getText() != null ? binding.etDetailNote.getText().toString().trim() : "";
            host.getBridge().updateTransactionNote(
                    txn.getId(),
                    noteText.isEmpty() ? null : noteText,
                    selectedCategoryId,
                    supportsCategory,
                    true,
                    u -> {
                        host.showMessage("Updated note & category");
                        dismissAllowingStateLoss();
                    },
                    err -> host.showMessage(err)
            );
        });

        binding.btnDetailDelete.setOnClickListener(v -> {
            TransactionSummaryRow target = txn;
            dismissAllowingStateLoss();
            host.deleteTransactionWithUndo(target, null);
        });
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
