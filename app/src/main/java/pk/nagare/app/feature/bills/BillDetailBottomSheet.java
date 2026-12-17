package pk.nagare.app.feature.bills;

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

import com.google.android.material.card.MaterialCardView;

import java.util.Collections;
import java.util.List;

import pk.nagare.app.R;
import pk.nagare.app.data.UserPreferences;
import pk.nagare.app.databinding.SheetBillDetailBinding;
import pk.nagare.app.ui.BaseNagareBottomSheet;
import pk.nagare.app.ui.NagareHost;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.database.dao.BillCycleSummaryRow;
import pk.nagare.core.database.entity.BillEntity;

/**
 * Displays a bill's setup summary and monthly cycle history (total, from others, your share, status).
 */
public final class BillDetailBottomSheet extends BaseNagareBottomSheet {

    private static final String ARG_BILL_ID = "bill_id";

    public static BillDetailBottomSheet newInstance(@NonNull String billId) {
        BillDetailBottomSheet sheet = new BillDetailBottomSheet();
        Bundle args = new Bundle();
        args.putString(ARG_BILL_ID, billId);
        sheet.setArguments(args);
        return sheet;
    }

    private SheetBillDetailBinding binding;
    @Nullable private String billId;
    @Nullable private BillEntity liveBill;
    private List<BillCycleSummaryRow> cycles = Collections.emptyList();
    private boolean isNavigatingAway = false;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getArguments() != null) {
            billId = getArguments().getString(ARG_BILL_ID);
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = SheetBillDetailBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (host == null || billId == null) {
            dismissAllowingStateLoss();
            return;
        }
        applySheetBottomInsets(binding.billDetailContent, 24, null);

        binding.btnBillDetailEdit.setOnClickListener(v -> {
            if (isNavigatingAway || host == null || billId == null) return;
            isNavigatingAway = true;
            NagareHost h = host;
            String bid = billId;
            dismissAllowingStateLoss();
            h.openBillEditor(bid);
        });

        host.getBridge().observeBills(true).observe(getViewLifecycleOwner(), list -> {
            if (list == null) return;
            for (BillEntity b : list) {
                if (billId.equals(b.getId())) {
                    liveBill = b;
                    renderHeader();
                    break;
                }
            }
        });

        host.getBridge().observeBillCycles(billId, null, null, null, true).observe(getViewLifecycleOwner(), list -> {
            cycles = list != null ? list : Collections.emptyList();
            renderCycles();
        });

        host.getPrefsLive().observe(getViewLifecycleOwner(), p -> renderCycles());
        host.getPrivacyMaskedLive().observe(getViewLifecycleOwner(), m -> renderCycles());
    }

    private void renderHeader() {
        if (binding == null || liveBill == null) return;
        binding.tvBillDetailName.setText(liveBill.getName());
        String freq = "WEEK".equals(liveBill.getIntervalUnit()) ? "Weekly" : "Monthly";
        String mode = "FIXED".equals(liveBill.getAmountMode()) ? "Fixed amount" : "Changes each month";
        String meta = freq + " · " + mode;
        if (liveBill.isSharedFunded()) {
            meta += " · Shared";
        }
        binding.tvBillDetailMeta.setText(meta);

        if (liveBill.getNotes() != null && !liveBill.getNotes().trim().isEmpty()) {
            binding.tvBillDetailNotes.setText(liveBill.getNotes().trim());
            binding.tvBillDetailNotes.setVisibility(View.VISIBLE);
        } else {
            binding.tvBillDetailNotes.setVisibility(View.GONE);
        }
    }

    private void renderCycles() {
        if (binding == null || host == null) return;
        binding.layoutBillCyclesList.removeAllViews();
        binding.tvBillCyclesEmpty.setVisibility(cycles.isEmpty() ? View.VISIBLE : View.GONE);
        if (cycles.isEmpty()) return;

        Context ctx = requireContext();
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();

        for (BillCycleSummaryRow c : cycles) {
            MaterialCardView card = new MaterialCardView(ctx);
            card.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.nagare_surface));
            card.setStrokeColor(ContextCompat.getColor(ctx, R.color.nagare_border));
            card.setStrokeWidth(NagareUiUtils.dp(ctx, 1));
            card.setRadius(NagareUiUtils.dp(ctx, 12));
            card.setCardElevation(0f);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.bottomMargin = NagareUiUtils.dp(ctx, 8);

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(NagareUiUtils.dp(ctx, 12), NagareUiUtils.dp(ctx, 10), NagareUiUtils.dp(ctx, 12), NagareUiUtils.dp(ctx, 10));

            LinearLayout left = new LinearLayout(ctx);
            left.setOrientation(LinearLayout.VERTICAL);

            TextView tvDate = new TextView(ctx);
            tvDate.setText("Due " + NagareUiUtils.formatEpochDay(c.getDueEpochDay()));
            tvDate.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_primary));
            tvDate.setTextSize(14f);
            tvDate.setTypeface(null, android.graphics.Typeface.BOLD);
            left.addView(tvDate);

            TextView tvSub = new TextView(ctx);
            StringBuilder sb = new StringBuilder();
            sb.append(friendlyStatus(c));
            if (c.getTotalContributionsReceivedPaisa() > 0L) {
                sb.append(" · From others: ").append(NagareUiUtils.formatMoney(c.getTotalContributionsReceivedPaisa(), prefs, masked, true, false));
            }
            if (c.getAmountPaisa() != null && c.getTotalContributionsReceivedPaisa() > 0L) {
                sb.append(" · Your share: ").append(NagareUiUtils.formatMoney(c.getPersonalSharePaisa(), prefs, masked, true, false));
            }
            tvSub.setText(sb.toString());
            tvSub.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
            tvSub.setTextSize(12f);
            left.addView(tvSub);

            row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvAmt = new TextView(ctx);
            if (c.isSkipped()) {
                tvAmt.setText("Skipped");
                tvAmt.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
            } else if (c.getAmountPaisa() != null) {
                tvAmt.setText(NagareUiUtils.formatMoney(c.getAmountPaisa(), prefs, masked, true, false));
                tvAmt.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_primary));
            } else {
                tvAmt.setText("Enter amount");
                tvAmt.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_attention));
            }
            tvAmt.setTextSize(13f);
            tvAmt.setFontFeatureSettings("tnum");
            tvAmt.setTypeface(null, android.graphics.Typeface.BOLD);
            row.addView(tvAmt);

            card.addView(row);
            card.setOnClickListener(v -> {
                if (isNavigatingAway || host == null) return;
                isNavigatingAway = true;
                NagareHost h = host;
                String cid = c.getCycleId();
                dismissAllowingStateLoss();
                h.openBillCycleAction(cid);
            });
            binding.layoutBillCyclesList.addView(card, clp);
        }
    }

    @NonNull
    public static String friendlyStatus(@NonNull BillCycleSummaryRow c) {
        if (c.isSkipped()) return "Skipped";
        if (c.getAmountPaisa() == null) return "Needs amount";
        if (c.getRemainingToPayPaisa() == 0L) return "Paid";
        if (c.getTotalPaidPaisa() > 0L) return "Partially paid";
        long todayDay = java.time.LocalDate.now(pk.nagare.core.model.KarachiCalendar.INSTANCE.getZONE()).toEpochDay();
        long diff = c.getDueEpochDay() - todayDay;
        if (diff < 0L) return "Overdue by " + Math.abs(diff) + (Math.abs(diff) == 1L ? " day" : " days");
        if (diff == 0L) return "Due today";
        if (diff == 1L) return "Due tomorrow";
        return "Due in " + diff + " days";
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
