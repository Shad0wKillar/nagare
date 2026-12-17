package pk.nagare.app.feature.insights;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.LiveData;

import com.google.android.material.chip.Chip;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import pk.nagare.app.BuildConfig;
import pk.nagare.app.R;
import pk.nagare.app.data.UserPreferences;
import pk.nagare.app.databinding.FragmentInsightsBinding;
import pk.nagare.app.ui.LedgerJumpRequest;
import pk.nagare.app.ui.NagareHost;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.database.dao.AccountWithBalanceRow;
import pk.nagare.core.database.dao.CategoryTotalRow;
import pk.nagare.core.database.dao.FlowBucketRow;
import pk.nagare.core.database.dao.MerchantTotalRow;
import pk.nagare.core.database.dao.PeriodFlowTotalsRow;
import pk.nagare.core.database.dao.PersonPeriodSummaryRow;
import pk.nagare.core.ledger.PostingEngine;
import pk.nagare.core.model.BookClass;
import pk.nagare.core.model.KarachiCalendar;
import pk.nagare.core.model.PeriodKind;
import pk.nagare.core.model.PeriodRange;

public final class InsightsFragment extends Fragment {

    private FragmentInsightsBinding binding;
    private NagareHost host;

    private PeriodKind periodKind = PeriodKind.MONTH;
    private int periodOffset = 0;
    @Nullable private String selectedAccountId = null;
    private boolean netLineMode = false;
    private boolean inflowCategories = false;
    private boolean showPeopleTop = false;
    @Nullable private String selectedCategoryKey = null;
    private int scrubbedBucketIdx = -1;

    private List<AccountWithBalanceRow> accounts = Collections.emptyList();
    private PeriodFlowTotalsRow flowTotals = new PeriodFlowTotalsRow(0L, 0L, 0L);
    private List<CashflowChartView.Bucket> chartBuckets = Collections.emptyList();
    private List<CategoryTotalRow> categoryRows = Collections.emptyList();
    private List<MerchantTotalRow> topMerchants = Collections.emptyList();
    private List<PersonPeriodSummaryRow> topPeople = Collections.emptyList();

    @Nullable private LiveData<PeriodFlowTotalsRow> flowTotalsLive;
    @Nullable private LiveData<List<FlowBucketRow>> bucketsLive;
    @Nullable private LiveData<List<CategoryTotalRow>> catLive;
    @Nullable private LiveData<List<MerchantTotalRow>> merchLive;
    @Nullable private LiveData<List<PersonPeriodSummaryRow>> peopleLive;

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        host = (NagareHost) context;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = FragmentInsightsBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        binding.toggleInsightsPeriod.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            if (id == R.id.btnInsWeek) periodKind = PeriodKind.WEEK;
            else if (id == R.id.btnInsYear) periodKind = PeriodKind.YEAR;
            else periodKind = PeriodKind.MONTH;
            periodOffset = 0;
            selectedCategoryKey = null;
            scrubbedBucketIdx = -1;
            rebindPeriodQueries();
        });

        binding.btnInsPrev.setOnClickListener(v -> {
            periodOffset -= 1;
            selectedCategoryKey = null;
            scrubbedBucketIdx = -1;
            rebindPeriodQueries();
        });
        binding.btnInsNext.setOnClickListener(v -> {
            if (periodOffset < 0) {
                periodOffset += 1;
                selectedCategoryKey = null;
                scrubbedBucketIdx = -1;
                rebindPeriodQueries();
            }
        });

        binding.toggleChartMode.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            netLineMode = (id == R.id.btnChartNet);
            binding.cashflowChartView.setData(chartBuckets, netLineMode);
        });

        binding.cashflowChartView.setOnScrubListener(idx -> {
            scrubbedBucketIdx = idx;
            renderChartHeader();
        });
        binding.tvChartHint.setOnClickListener(v -> binding.cashflowChartView.clearSelection());

        binding.toggleCategoryMode.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            inflowCategories = (id == R.id.btnCatInflow);
            selectedCategoryKey = null;
            rebindCategoryQuery();
        });

        binding.categoryDonutView.setOnSliceSelectedListener(key -> {
            selectedCategoryKey = key;
            renderCategories();
        });

        binding.toggleTopMode.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            showPeopleTop = (id == R.id.btnTopPeople);
            renderTopActivity();
        });

        binding.btnInsAddFirst.setOnClickListener(v -> host.openQuickAdd("OUTFLOW"));
        if (!BuildConfig.AUTO_CAPTURE_ENABLED) {
            binding.tvInsEmptySub.setText("Add an expense or income to see your spending charts and breakdowns.");
        }

        host.getAccountsLive().observe(getViewLifecycleOwner(), list -> {
            accounts = list != null ? list : Collections.emptyList();
            rebuildAccountChips();
            renderAccountDistribution();
        });

        host.getPrefsLive().observe(getViewLifecycleOwner(), prefs -> renderAll());
        host.getPrivacyMaskedLive().observe(getViewLifecycleOwner(), masked -> renderAll());

        rebindPeriodQueries();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (binding != null) renderKpis();
    }

    public void scrollToTop() {
        if (binding != null) binding.insightsScroll.smoothScrollTo(0, 0);
    }

    private PeriodRange currentRange() {
        LocalDate today = LocalDate.now(KarachiCalendar.INSTANCE.getZONE());
        return KarachiCalendar.INSTANCE.rangeFor(periodKind, today, periodOffset);
    }

    private void rebuildAccountChips() {
        if (binding == null) return;
        binding.chipGroupInsAccounts.removeAllViews();
        Chip all = NagareUiUtils.createFilterChip(requireContext(), "All Accounts", selectedAccountId == null);
        all.setOnClickListener(v -> {
            selectedAccountId = null;
            rebindPeriodQueries();
        });
        binding.chipGroupInsAccounts.addView(all);

        for (AccountWithBalanceRow acct : accounts) {
            Chip c = NagareUiUtils.createFilterChip(requireContext(), acct.getName(), acct.getId().equals(selectedAccountId));
            c.setOnClickListener(v -> {
                selectedAccountId = acct.getId().equals(selectedAccountId) ? null : acct.getId();
                rebuildAccountChips();
                rebindPeriodQueries();
            });
            binding.chipGroupInsAccounts.addView(c);
        }
    }

    private void rebindPeriodQueries() {
        if (binding == null || getViewLifecycleOwnerLiveData().getValue() == null) return;
        PeriodRange range = currentRange();
        binding.tvInsPeriodLabel.setText(range.getLabel());
        binding.btnInsNext.setEnabled(periodOffset < 0);
        binding.btnInsNext.setAlpha(periodOffset < 0 ? 1f : 0.35f);

        if (flowTotalsLive != null) flowTotalsLive.removeObservers(getViewLifecycleOwner());
        if (bucketsLive != null) bucketsLive.removeObservers(getViewLifecycleOwner());
        if (merchLive != null) merchLive.removeObservers(getViewLifecycleOwner());
        if (peopleLive != null) peopleLive.removeObservers(getViewLifecycleOwner());

        flowTotalsLive = host.getBridge().observePeriodFlowTotals(range.getStartEpochMs(), range.getEndExclusiveEpochMs(), selectedAccountId);
        flowTotalsLive.observe(getViewLifecycleOwner(), totals -> {
            flowTotals = totals != null ? totals : new PeriodFlowTotalsRow(0L, 0L, 0L);
            renderVisibilityAndKpis();
            renderChartHeader();
        });

        bucketsLive = periodKind == PeriodKind.YEAR
                ? host.getBridge().observeMonthlyFlowBuckets(range.getStartEpochMs(), range.getEndExclusiveEpochMs(), selectedAccountId)
                : host.getBridge().observeDailyFlowBuckets(range.getStartEpochMs(), range.getEndExclusiveEpochMs(), selectedAccountId);
        bucketsLive.observe(getViewLifecycleOwner(), rows -> {
            chartBuckets = buildContinuousBuckets(periodKind, range, rows != null ? rows : Collections.emptyList());
            scrubbedBucketIdx = -1;
            binding.cashflowChartView.setData(chartBuckets, netLineMode);
            renderChartHeader();
        });

        merchLive = host.getBridge().observeTopMerchants(range.getStartEpochMs(), range.getEndExclusiveEpochMs(), selectedAccountId, 6);
        merchLive.observe(getViewLifecycleOwner(), rows -> {
            topMerchants = rows != null ? rows : Collections.emptyList();
            renderTopActivity();
        });

        peopleLive = host.getBridge().observeTopPeople(range.getStartEpochMs(), range.getEndExclusiveEpochMs(), selectedAccountId, 6);
        peopleLive.observe(getViewLifecycleOwner(), rows -> {
            topPeople = rows != null ? rows : Collections.emptyList();
            renderTopActivity();
        });

        rebindCategoryQuery();
    }

    private void rebindCategoryQuery() {
        if (binding == null || getViewLifecycleOwnerLiveData().getValue() == null) return;
        PeriodRange range = currentRange();
        if (catLive != null) catLive.removeObservers(getViewLifecycleOwner());
        BookClass bc = inflowCategories ? BookClass.INCOME : BookClass.EXPENSE;
        catLive = host.getBridge().observeCategoryBreakdown(bc, range.getStartEpochMs(), range.getEndExclusiveEpochMs(), selectedAccountId);
        catLive.observe(getViewLifecycleOwner(), rows -> {
            categoryRows = rows != null ? rows : Collections.emptyList();
            renderVisibilityAndKpis();
            renderCategories();
        });
    }

    private void renderAll() {
        if (binding == null) return;
        renderVisibilityAndKpis();
        renderChartHeader();
        renderCategories();
        renderTopActivity();
        renderAccountDistribution();
    }

    private void renderVisibilityAndKpis() {
        renderKpis();
        boolean hasData = flowTotals.getInflowPaisa() > 0L || flowTotals.getOutflowPaisa() > 0L || !categoryRows.isEmpty();
        binding.cardInsEmpty.setVisibility(hasData ? View.GONE : View.VISIBLE);
        binding.cardCashflowChart.setVisibility(hasData ? View.VISIBLE : View.GONE);
        binding.cardCategoryDonut.setVisibility(hasData ? View.VISIBLE : View.GONE);
        binding.cardTopActivity.setVisibility(hasData && (!topMerchants.isEmpty() || !topPeople.isEmpty()) ? View.VISIBLE : View.GONE);
    }

    private void renderKpis() {
        if (binding == null) return;
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();
        PeriodRange range = currentRange();
        LocalDate today = LocalDate.now(KarachiCalendar.INSTANCE.getZONE());
        LocalDate start = KarachiCalendar.INSTANCE.localDate(range.getStartEpochMs());
        LocalDate end = KarachiCalendar.INSTANCE.localDate(range.getEndExclusiveEpochMs());
        LocalDate effEnd = (!today.isBefore(start) && today.isBefore(end)) ? today.plusDays(1) : end;
        long elapsedDays = Math.max(1L, ChronoUnit.DAYS.between(start, effEnd));

        long inPaisa = flowTotals.getInflowPaisa();
        long outPaisa = flowTotals.getOutflowPaisa();
        long dailyAvg = outPaisa / elapsedDays;

        if (masked) {
            binding.tvKpiSavings.setText("•••%");
            binding.tvKpiSavings.setTextColor(ContextCompat.getColor(requireContext(), R.color.nagare_text_primary));
            binding.tvKpiSavingsSub.setText("Net / Inflow");
        } else if (inPaisa <= 0L) {
            binding.tvKpiSavings.setText("—");
            binding.tvKpiSavings.setTextColor(ContextCompat.getColor(requireContext(), R.color.nagare_text_primary));
            binding.tvKpiSavingsSub.setText("Need inflow");
        } else {
            double pct = ((double) (inPaisa - outPaisa) / (double) inPaisa) * 100.0;
            binding.tvKpiSavings.setText(String.format(Locale.US, "%+.1f%%", pct));
            binding.tvKpiSavings.setTextColor(ContextCompat.getColor(requireContext(), pct >= 0.0 ? R.color.nagare_inflow : R.color.nagare_outflow));
            binding.tvKpiSavingsSub.setText("Net / Inflow");
        }

        binding.tvKpiDailyAvg.setText(NagareUiUtils.formatMoney(dailyAvg, prefs, masked, true, false));
        binding.tvKpiDailyAvg.setTextColor(ContextCompat.getColor(
                requireContext(),
                dailyAvg > 0L ? R.color.nagare_outflow : R.color.nagare_text_primary
        ));
        binding.tvKpiDailySub.setText("Across " + elapsedDays + (elapsedDays == 1L ? " day" : " days"));
    }

    private void renderChartHeader() {
        if (binding == null) return;
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();
        CashflowChartView.Bucket b = (scrubbedBucketIdx >= 0 && scrubbedBucketIdx < chartBuckets.size())
                ? chartBuckets.get(scrubbedBucketIdx)
                : null;

        long inP = b != null ? b.inflowPaisa : flowTotals.getInflowPaisa();
        long outP = b != null ? b.outflowPaisa : flowTotals.getOutflowPaisa();
        long netP = inP - outP;

        binding.tvChartTitle.setText(b != null ? b.detailLabel : "Period Cashflow");
        binding.tvChartHint.setText(b != null ? "Reset selection" : "Drag or tap to inspect");
        binding.tvChartHint.setTextColor(ContextCompat.getColor(
                requireContext(),
                b != null ? R.color.nagare_primary : R.color.nagare_text_secondary
        ));

        binding.tvChartIn.setText(NagareUiUtils.formatMoney(inP, prefs, masked, true, true));
        binding.tvChartOut.setText(NagareUiUtils.formatMoney(outP, prefs, masked, true, false));
        binding.tvChartNet.setText(NagareUiUtils.formatMoney(netP, prefs, masked, true, true));
        binding.tvChartNet.setTextColor(ContextCompat.getColor(
                requireContext(),
                netP >= 0L ? R.color.nagare_inflow : R.color.nagare_outflow
        ));
    }

    private void renderCategories() {
        if (binding == null) return;
        Context ctx = requireContext();
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();
        boolean isDark = NagareUiUtils.isDarkTheme(ctx);
        PeriodRange range = currentRange();

        binding.layoutCategoryList.removeAllViews();
        long total = 0L;
        for (CategoryTotalRow r : categoryRows) total += r.getTotalPaisa();

        if (total <= 0L || categoryRows.isEmpty()) {
            binding.categoryDonutView.setVisibility(View.GONE);
            TextView tv = new TextView(ctx);
            tv.setText("No " + (inflowCategories ? "inflow" : "outflow") + " categories in this period.");
            tv.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
            tv.setTextSize(13f);
            binding.layoutCategoryList.addView(tv);
            return;
        }

        binding.categoryDonutView.setVisibility(View.VISIBLE);
        float[] rawSweeps = new float[categoryRows.size()];
        float sweepSum = 0f;
        for (int i = 0; i < categoryRows.size(); i++) {
            float s = Math.max(4f, (float) (((double) categoryRows.get(i).getTotalPaisa() / total) * 360.0));
            rawSweeps[i] = s;
            sweepSum += s;
        }

        List<CategoryDonutView.Slice> slices = new ArrayList<>(categoryRows.size());
        float cursor = 0f;
        for (int i = 0; i < categoryRows.size(); i++) {
            CategoryTotalRow r = categoryRows.get(i);
            float sweep = (rawSweeps[i] / Math.max(1f, sweepSum)) * 360f;
            int color = NagareUiUtils.tokenColor(r.getColorToken(), i, isDark);
            int pct = (int) Math.round(((double) r.getTotalPaisa() / total) * 100.0);
            String amtLabel = NagareUiUtils.formatMoney(r.getTotalPaisa(), prefs, masked, true, false);
            String shareLabel = (masked ? "••%" : pct + "%") + " · " + r.getTxnCount();
            slices.add(new CategoryDonutView.Slice(r.getBucketKey(), r.getCategoryName(), color, cursor, sweep, amtLabel, shareLabel));
            cursor += sweep;

            // Ranked row with >=48dp drill-down button
            boolean sel = r.getBucketKey().equals(selectedCategoryKey);
            LinearLayout rowView = new LinearLayout(ctx);
            rowView.setOrientation(LinearLayout.HORIZONTAL);
            rowView.setGravity(Gravity.CENTER_VERTICAL);
            rowView.setPadding(NagareUiUtils.dp(ctx, 8), NagareUiUtils.dp(ctx, 4), 0, NagareUiUtils.dp(ctx, 4));
            if (sel) {
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(ContextCompat.getColor(ctx, R.color.nagare_surface_elevated));
                bg.setCornerRadius(NagareUiUtils.dp(ctx, 12));
                rowView.setBackground(bg);
            }
            rowView.setOnClickListener(v -> {
                selectedCategoryKey = sel ? null : r.getBucketKey();
                renderCategories();
            });

            View dot = new View(ctx);
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(color);
            dot.setBackground(circle);
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(NagareUiUtils.dp(ctx, 12), NagareUiUtils.dp(ctx, 12));
            dotLp.setMarginEnd(NagareUiUtils.dp(ctx, 10));
            rowView.addView(dot, dotLp);

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView tvName = new TextView(ctx);
            tvName.setText(r.getCategoryName());
            tvName.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_primary));
            tvName.setTextSize(14f);
            tvName.setMaxLines(1);
            tvName.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(tvName);

            TextView tvSub = new TextView(ctx);
            tvSub.setText((masked ? "••%" : pct + "%") + " · " + r.getTxnCount() + (r.getTxnCount() == 1 ? " entry" : " entries"));
            tvSub.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
            tvSub.setTextSize(11f);
            col.addView(tvSub);
            rowView.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvAmt = new TextView(ctx);
            tvAmt.setText(amtLabel);
            tvAmt.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_primary));
            tvAmt.setTextSize(13f);
            tvAmt.setFontFeatureSettings("tnum");
            tvAmt.setPadding(NagareUiUtils.dp(ctx, 8), 0, 0, 0);
            rowView.addView(tvAmt);

            if (r.getCategoryId() != null) {
                ImageButton btnDrill = new ImageButton(ctx);
                btnDrill.setImageResource(R.drawable.ic_chevron_right);
                btnDrill.setColorFilter(ContextCompat.getColor(ctx, R.color.nagare_primary));
                btnDrill.setBackgroundColor(0);
                btnDrill.setContentDescription("View " + r.getCategoryName() + " in Activity");
                btnDrill.setOnClickListener(v -> {
                    String typeFilter = PostingEngine.FEE_CATEGORY_ID.equals(r.getCategoryId())
                            ? "All"
                            : (inflowCategories ? "Income" : "All");
                    host.navigateToLedger(
                            new LedgerJumpRequest(
                                    System.nanoTime(),
                                    selectedAccountId,
                                    r.getCategoryId(),
                                    r.getCategoryName(),
                                    null,
                                    null,
                                    typeFilter,
                                    "This Month",
                                    range.getStartEpochMs(),
                                    range.getEndExclusiveEpochMs(),
                                    range.getLabel(),
                                    false,
                                    true
                            ),
                            true
                    );
                });
                rowView.addView(btnDrill, new LinearLayout.LayoutParams(NagareUiUtils.dp(ctx, 48), NagareUiUtils.dp(ctx, 48)));
            } else {
                rowView.addView(new View(ctx), new LinearLayout.LayoutParams(NagareUiUtils.dp(ctx, 48), NagareUiUtils.dp(ctx, 48)));
            }

            binding.layoutCategoryList.addView(rowView);
        }

        binding.categoryDonutView.setData(
                slices,
                selectedCategoryKey,
                inflowCategories ? "Total Inflow" : "Total Outflow",
                NagareUiUtils.formatMoney(total, prefs, masked, true, false)
        );
    }

    private void renderTopActivity() {
        if (binding == null) return;
        boolean hasData = flowTotals.getInflowPaisa() > 0L || flowTotals.getOutflowPaisa() > 0L || !categoryRows.isEmpty();
        binding.cardTopActivity.setVisibility(hasData && (!topMerchants.isEmpty() || !topPeople.isEmpty()) ? View.VISIBLE : View.GONE);
        Context ctx = requireContext();
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();
        binding.layoutTopActivityList.removeAllViews();

        if (!showPeopleTop) {
            if (topMerchants.isEmpty()) {
                addEmptySubtext(binding.layoutTopActivityList, "No merchant expenses in this period.");
                return;
            }
            long maxVal = 1L;
            for (MerchantTotalRow r : topMerchants) maxVal = Math.max(maxVal, r.getTotalPaisa());
            int barColor = ContextCompat.getColor(ctx, R.color.nagare_outflow);
            for (MerchantTotalRow r : topMerchants) {
                addRankedBarRow(binding.layoutTopActivityList, r.getDisplayName(),
                        r.getTxnCount() + (r.getTxnCount() == 1 ? " entry" : " entries"),
                        NagareUiUtils.formatMoney(r.getTotalPaisa(), prefs, masked, true, false),
                        Math.max(0.04f, (float) r.getTotalPaisa() / maxVal), barColor);
            }
        } else {
            if (topPeople.isEmpty()) {
                addEmptySubtext(binding.layoutTopActivityList, "No person / IOU activity in this period.");
                return;
            }
            long maxVal = 1L;
            for (PersonPeriodSummaryRow r : topPeople) maxVal = Math.max(maxVal, r.getTotalVolumePaisa());
            int barColor = ContextCompat.getColor(ctx, R.color.nagare_transfer);
            for (PersonPeriodSummaryRow r : topPeople) {
                addRankedBarRow(binding.layoutTopActivityList, r.getDisplayName(),
                        r.getTxnCount() + (r.getTxnCount() == 1 ? " entry" : " entries"),
                        NagareUiUtils.formatMoney(r.getTotalVolumePaisa(), prefs, masked, true, false),
                        Math.max(0.04f, (float) r.getTotalVolumePaisa() / maxVal), barColor);
            }
        }
    }

    private void renderAccountDistribution() {
        if (binding == null) return;
        Context ctx = requireContext();
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();
        boolean isDark = NagareUiUtils.isDarkTheme(ctx);

        binding.cardAccountDist.setVisibility(accounts.isEmpty() ? View.GONE : View.VISIBLE);
        binding.layoutAccountDistBar.removeAllViews();
        binding.layoutAccountDistRows.removeAllViews();

        Map<String, Integer> colorMap = new HashMap<>();
        long positiveTotal = 0L;
        for (int i = 0; i < accounts.size(); i++) {
            AccountWithBalanceRow a = accounts.get(i);
            colorMap.put(a.getId(), NagareUiUtils.tokenColor(a.getColorToken(), i, isDark));
            if (a.getBalancePaisa() > 0L) positiveTotal += a.getBalancePaisa();
        }

        binding.layoutAccountDistBar.setVisibility(positiveTotal > 0L ? View.VISIBLE : View.GONE);
        if (positiveTotal > 0L) {
            for (AccountWithBalanceRow a : accounts) {
                if (a.getBalancePaisa() <= 0L) continue;
                View seg = new View(ctx);
                seg.setBackgroundColor(colorMap.get(a.getId()));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT,
                        Math.max(0.03f, (float) a.getBalancePaisa() / positiveTotal)
                );
                lp.setMarginEnd(NagareUiUtils.dp(ctx, 2));
                binding.layoutAccountDistBar.addView(seg, lp);
            }
        }

        for (AccountWithBalanceRow a : accounts) {
            int color = a.getBalancePaisa() < 0L ? ContextCompat.getColor(ctx, R.color.nagare_outflow) : colorMap.get(a.getId());
            String share;
            if (masked) share = "••% share";
            else if (a.getBalancePaisa() < 0L) share = "CARD".equals(a.getKind()) ? "Owed" : "Overdrawn";
            else if (positiveTotal <= 0L) share = "0% share";
            else share = Math.round(((double) a.getBalancePaisa() / positiveTotal) * 100.0) + "% share";

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, NagareUiUtils.dp(ctx, 5), 0, NagareUiUtils.dp(ctx, 5));

            View dot = new View(ctx);
            GradientDrawable c = new GradientDrawable();
            c.setShape(GradientDrawable.OVAL);
            c.setColor(color);
            dot.setBackground(c);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(NagareUiUtils.dp(ctx, 10), NagareUiUtils.dp(ctx, 10));
            dlp.setMarginEnd(NagareUiUtils.dp(ctx, 10));
            row.addView(dot, dlp);

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView tvName = new TextView(ctx);
            tvName.setText(a.getName());
            tvName.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_primary));
            tvName.setTextSize(14f);
            col.addView(tvName);

            TextView tvShare = new TextView(ctx);
            tvShare.setText(share);
            tvShare.setTextColor(ContextCompat.getColor(ctx, a.getBalancePaisa() < 0L && !masked ? R.color.nagare_outflow : R.color.nagare_text_secondary));
            tvShare.setTextSize(11f);
            col.addView(tvShare);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvAmt = new TextView(ctx);
            tvAmt.setText(NagareUiUtils.formatMoney(a.getBalancePaisa(), prefs, masked, true, false));
            tvAmt.setTextColor(ContextCompat.getColor(ctx, a.getBalancePaisa() < 0L ? R.color.nagare_outflow : R.color.nagare_text_primary));
            tvAmt.setTextSize(13f);
            tvAmt.setFontFeatureSettings("tnum");
            row.addView(tvAmt);

            binding.layoutAccountDistRows.addView(row);
        }
    }

    private void addEmptySubtext(LinearLayout parent, String text) {
        TextView tv = new TextView(requireContext());
        tv.setText(text);
        tv.setTextColor(ContextCompat.getColor(requireContext(), R.color.nagare_text_secondary));
        tv.setTextSize(13f);
        parent.addView(tv);
    }

    private void addRankedBarRow(LinearLayout parent, String label, String sub, String amt, float frac, int barColor) {
        Context ctx = requireContext();
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, 0, 0, NagareUiUtils.dp(ctx, 10));

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout left = new LinearLayout(ctx);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView tvL = new TextView(ctx);
        tvL.setText(label);
        tvL.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_primary));
        tvL.setTextSize(14f);
        tvL.setMaxLines(1);
        tvL.setEllipsize(TextUtils.TruncateAt.END);
        left.addView(tvL);

        TextView tvS = new TextView(ctx);
        tvS.setText(sub);
        tvS.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
        tvS.setTextSize(11f);
        left.addView(tvS);
        top.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvA = new TextView(ctx);
        tvA.setText(amt);
        tvA.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_primary));
        tvA.setTextSize(13f);
        tvA.setFontFeatureSettings("tnum");
        top.addView(tvA);
        col.addView(top);

        LinearLayout track = new LinearLayout(ctx);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackgroundColor(ContextCompat.getColor(ctx, R.color.nagare_surface_elevated));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, NagareUiUtils.dp(ctx, 6));
        tlp.topMargin = NagareUiUtils.dp(ctx, 5);
        View fill = new View(ctx);
        fill.setBackgroundColor(barColor);
        track.addView(fill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, frac));
        track.addView(new View(ctx), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, Math.max(0f, 1f - frac)));
        col.addView(track, tlp);

        parent.addView(col);
    }

    private static List<CashflowChartView.Bucket> buildContinuousBuckets(
            PeriodKind kind,
            PeriodRange range,
            List<FlowBucketRow> raw
    ) {
        LocalDate start = KarachiCalendar.INSTANCE.localDate(range.getStartEpochMs());
        LocalDate end = KarachiCalendar.INSTANCE.localDate(range.getEndExclusiveEpochMs());
        Map<String, FlowBucketRow> byKey = new HashMap<>();
        for (FlowBucketRow r : raw) byKey.put(r.getBucketKey(), r);

        List<CashflowChartView.Bucket> out = new ArrayList<>();
        if (kind == PeriodKind.WEEK) {
            for (int d = 0; d < 7; d++) {
                LocalDate date = start.plusDays(d);
                FlowBucketRow row = byKey.get(String.valueOf(date.toEpochDay()));
                String dow = cap3(date.getDayOfWeek().name());
                String mon = cap3(date.getMonth().name());
                out.add(new CashflowChartView.Bucket(
                        dow,
                        dow + ", " + date.getDayOfMonth() + " " + mon,
                        row != null ? row.getInflowPaisa() : 0L,
                        row != null ? row.getOutflowPaisa() : 0L
                ));
            }
        } else if (kind == PeriodKind.MONTH) {
            LocalDate cursor = start;
            int idx = 1;
            while (cursor.isBefore(end)) {
                LocalDate next = cursor.plusDays(7).isBefore(end) ? cursor.plusDays(7) : end;
                long sumIn = 0L;
                long sumOut = 0L;
                LocalDate day = cursor;
                while (day.isBefore(next)) {
                    FlowBucketRow row = byKey.get(String.valueOf(day.toEpochDay()));
                    if (row != null) {
                        sumIn += row.getInflowPaisa();
                        sumOut += row.getOutflowPaisa();
                    }
                    day = day.plusDays(1);
                }
                String mon = cap3(cursor.getMonth().name());
                out.add(new CashflowChartView.Bucket(
                        "W" + idx,
                        cursor.getDayOfMonth() + "–" + next.minusDays(1).getDayOfMonth() + " " + mon,
                        sumIn,
                        sumOut
                ));
                cursor = next;
                idx++;
            }
        } else {
            for (int m = 0; m < 12; m++) {
                LocalDate date = start.plusMonths(m);
                String key = String.format(Locale.US, "%04d-%02d", date.getYear(), date.getMonthValue());
                FlowBucketRow row = byKey.get(key);
                String mon = cap3(date.getMonth().name());
                out.add(new CashflowChartView.Bucket(
                        mon.substring(0, 1),
                        mon + " " + date.getYear(),
                        row != null ? row.getInflowPaisa() : 0L,
                        row != null ? row.getOutflowPaisa() : 0L
                ));
            }
        }
        return out;
    }

    private static String cap3(String upper) {
        String s = upper.substring(0, Math.min(3, upper.length())).toLowerCase(Locale.US);
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        flowTotalsLive = null;
        bucketsLive = null;
        catLive = null;
        merchLive = null;
        peopleLive = null;
        binding = null;
    }
}
