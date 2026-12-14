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

    private static final String ARG_ID = "id";
    private static final String ARG_TYPE = "type";
    private static final String ARG_TITLE = "title";
    private static final String ARG_META = "meta";
    private static final String ARG_DISP_PAISA = "disp_paisa";
    private static final String ARG_FEE_PAISA = "fee_paisa";
    private static final String ARG_EXT_REF = "ext_ref";
    private static final String ARG_NOTE = "note";
    private static final String ARG_CAT_ID = "cat_id";
    private static final String ARG_ACCOUNT_NAME = "acct_name";
    private static final String ARG_MERCHANT = "merchant";
    private static final String ARG_AMOUNT_PAISA = "amount_paisa";
    private static final String ARG_SIGNED_DELTA = "signed_delta";
    private static final String ARG_OCCURRED_MS = "occurred_ms";
    private static final String ARG_SOURCE = "source";

    private SheetTransactionDetailBinding binding;
    private NagareHost host;
    @Nullable private TransactionSummaryRow originalRow;
    @Nullable private String selectedCategoryId;

    public static TransactionDetailBottomSheet newInstance(@NonNull TransactionSummaryRow row) {
        TransactionDetailBottomSheet sheet = new TransactionDetailBottomSheet();
        sheet.originalRow = row;
        Bundle b = new Bundle();
        b.putString(ARG_ID, row.getId());
        b.putString(ARG_TYPE, row.getType());
        b.putString(ARG_TITLE, NagareUiUtils.titleFor(row));
        b.putString(ARG_META, row.getAccountName() + " · " + row.getSource() + " · " + NagareUiUtils.formatDayTime(row.getOccurredAtEpochMs()));
        b.putLong(ARG_DISP_PAISA, NagareUiUtils.displayAmountPaisa(row));
        b.putLong(ARG_FEE_PAISA, row.getFeePaisa());
        b.putString(ARG_EXT_REF, row.getExternalRefId());
        b.putString(ARG_NOTE, row.getNote());
        b.putString(ARG_CAT_ID, row.getCategoryId());
        b.putString(ARG_ACCOUNT_NAME, row.getAccountName());
        b.putString(ARG_MERCHANT, row.getMerchant());
        b.putLong(ARG_AMOUNT_PAISA, row.getAmountPaisa());
        b.putLong(ARG_SIGNED_DELTA, row.getAccountSignedDeltaPaisa());
        b.putLong(ARG_OCCURRED_MS, row.getOccurredAtEpochMs());
        b.putString(ARG_SOURCE, row.getSource());
        sheet.setArguments(b);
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
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(ARG_CAT_ID, selectedCategoryId);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        NagareUiUtils.applyBottomSheetInsets(binding.getRoot(), 24);

        Bundle args = getArguments();
        if (args == null || args.getString(ARG_ID) == null) {
            dismissAllowingStateLoss();
            return;
        }

        String txnId = args.getString(ARG_ID);
        String type = args.getString(ARG_TYPE);
        String title = args.getString(ARG_TITLE, "Transaction");
        String meta = args.getString(ARG_META, "");
        long disp = args.getLong(ARG_DISP_PAISA, 0L);
        long feePaisa = args.getLong(ARG_FEE_PAISA, 0L);
        String extRef = args.getString(ARG_EXT_REF);
        String initNote = args.getString(ARG_NOTE);

        selectedCategoryId = savedInstanceState != null
                ? savedInstanceState.getString(ARG_CAT_ID)
                : args.getString(ARG_CAT_ID);

        binding.tvDetailTitle.setText(title);
        binding.tvDetailMeta.setText(meta);

        boolean showPlus = TransactionType.INFLOW.name().equals(type);
        binding.tvDetailAmount.setText(NagareUiUtils.formatMoney(disp, host.currentPrefs(), host.isPrivacyMasked(), false, showPlus));
        int colorRes = TransactionType.INFLOW.name().equals(type)
                ? pk.nagare.app.R.color.nagare_inflow
                : (TransactionType.TRANSFER.name().equals(type)
                    ? pk.nagare.app.R.color.nagare_transfer
                    : (disp < 0L ? pk.nagare.app.R.color.nagare_outflow : pk.nagare.app.R.color.nagare_inflow));
        binding.tvDetailAmount.setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(), colorRes));

        StringBuilder extra = new StringBuilder();
        if (feePaisa > 0L) {
            extra.append("Fee: ").append(NagareUiUtils.formatMoney(feePaisa, host.currentPrefs(), host.isPrivacyMasked(), false, false));
        }
        if (extRef != null && !extRef.isEmpty()) {
            if (extra.length() > 0) extra.append("  ·  ");
            extra.append("TID: ").append(extRef);
        }
        if (extra.length() > 0) {
            binding.tvDetailExtra.setText(extra.toString());
            binding.tvDetailExtra.setVisibility(View.VISIBLE);
        }

        if (savedInstanceState == null && initNote != null) {
            binding.etDetailNote.setText(initNote);
        }

        boolean supportsCategory = TransactionType.OUTFLOW.name().equals(type)
                || TransactionType.INFLOW.name().equals(type);
        binding.scrollDetailCategories.setVisibility(supportsCategory ? View.VISIBLE : View.GONE);

        if (supportsCategory) {
            String targetKind = TransactionType.INFLOW.name().equals(type) ? "INCOME" : "EXPENSE";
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
                    txnId,
                    noteText.isEmpty() ? null : noteText,
                    selectedCategoryId,
                    supportsCategory,
                    true,
                    u -> {
                        if (!isAdded() || host == null) return;
                        host.showMessage("Updated note & category");
                        dismissAllowingStateLoss();
                    },
                    err -> {
                        if (isAdded() && host != null) host.showMessage(err);
                    }
            );
        });

        binding.btnDetailDelete.setOnClickListener(v -> {
            if (originalRow != null) {
                TransactionSummaryRow target = originalRow;
                dismissAllowingStateLoss();
                host.deleteTransactionWithUndo(target, null);
            } else {
                // After process/config recreation, delete directly by txnId with undo
                NagareHost h = host;
                dismissAllowingStateLoss();
                h.getBridge().softDeleteTransaction(
                        txnId,
                        u -> h.showUndoMessage("Deleted " + title, () -> h.getBridge().restoreTransaction(txnId, r -> {}, h::showMessage)),
                        h::showMessage
                );
            }
        });
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
