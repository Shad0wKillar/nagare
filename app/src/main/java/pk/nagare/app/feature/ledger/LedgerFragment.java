package pk.nagare.app.feature.ledger;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.LiveData;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.chip.Chip;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import pk.nagare.app.data.UserPreferences;
import pk.nagare.app.databinding.FragmentLedgerBinding;
import pk.nagare.app.ui.LedgerJumpRequest;
import pk.nagare.app.ui.NagareHost;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.app.ui.TransactionListAdapter;
import pk.nagare.core.database.dao.AccountLedgerEntryRow;
import pk.nagare.core.database.dao.AccountWithBalanceRow;
import pk.nagare.core.database.dao.TransactionSummaryRow;
import pk.nagare.core.database.entity.CategoryEntity;
import pk.nagare.core.ledger.PostingEngine;
import pk.nagare.core.model.KarachiCalendar;
import pk.nagare.core.model.PeriodKind;
import pk.nagare.core.model.PeriodRange;
import pk.nagare.core.model.TransactionType;

public final class LedgerFragment extends Fragment {

    private static final String[] TYPE_FILTERS = {"All", "Outflow", "Inflow", "Transfer", "IOU", "Needs Note"};
    private static final String[] DATE_FILTERS = {"This Month", "Last Month", "This Year", "All Time"};

    private FragmentLedgerBinding binding;
    private NagareHost host;
    private TransactionListAdapter adapter;

    private String query = "";
    private String selectedTypeFilter = "All";
    private String selectedDateFilter = "This Month";
    @Nullable private String selectedAccountId = null;
    @Nullable private String selectedCategoryId = null;
    @Nullable private String selectedCategoryFallbackName = null;
    @Nullable private Long customStartEpochMs = null;
    @Nullable private Long customEndExclusiveEpochMs = null;
    @Nullable private String customDateLabel = null;
    @Nullable private LedgerJumpRequest pendingJump = null;

    private List<AccountWithBalanceRow> accounts = Collections.emptyList();
    private List<CategoryEntity> categories = Collections.emptyList();
    private List<TransactionSummaryRow> currentRawTxns = Collections.emptyList();
    private List<TransactionSummaryRow> currentFilteredTxns = Collections.emptyList();
    private long openingBeforePaisa = 0L;
    private List<AccountLedgerEntryRow> accountEntries = Collections.emptyList();
    private Map<String, Long> runningBalances = Collections.emptyMap();

    @Nullable private LiveData<List<TransactionSummaryRow>> activeTxnsLive = null;
    @Nullable private LiveData<Long> activeOpeningLive = null;
    @Nullable private LiveData<List<AccountLedgerEntryRow>> activeEntriesLive = null;

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        host = (NagareHost) context;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = FragmentLedgerBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        adapter = new TransactionListAdapter(row -> host.openTransactionDetail(row));
        binding.rvLedger.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.rvLedger.setAdapter(adapter);

        // Safe swipe-left-to-delete with red destructive background, trash icon, and ID-based failure recovery
        ColorDrawable deleteBg = new ColorDrawable(ContextCompat.getColor(requireContext(), pk.nagare.app.R.color.nagare_outflow_container));
        Drawable deleteIcon = ContextCompat.getDrawable(requireContext(), pk.nagare.app.R.drawable.ic_delete);
        if (deleteIcon != null) {
            deleteIcon.setTint(ContextCompat.getColor(requireContext(), pk.nagare.app.R.color.nagare_outflow));
        }

        ItemTouchHelper swipeHelper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT) {
            @Override
            public boolean onMove(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder vh, @NonNull RecyclerView.ViewHolder target) {
                return false;
            }

            @Override
            public int getSwipeDirs(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder vh) {
                if (vh.getItemViewType() != TransactionListAdapter.VIEW_TYPE_TXN) return 0;
                return super.getSwipeDirs(rv, vh);
            }

            @Override
            public void onChildDraw(@NonNull Canvas c, @NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder vh, float dX, float dY, int actionState, boolean isCurrentlyActive) {
                View iv = vh.itemView;
                if (dX < 0f) {
                    deleteBg.setBounds(iv.getRight() + (int) dX, iv.getTop(), iv.getRight(), iv.getBottom());
                    deleteBg.draw(c);
                    if (deleteIcon != null) {
                        int iconSize = NagareUiUtils.dp(requireContext(), 24);
                        int margin = NagareUiUtils.dp(requireContext(), 20);
                        int top = iv.getTop() + (iv.getHeight() - iconSize) / 2;
                        int right = iv.getRight() - margin;
                        deleteIcon.setBounds(right - iconSize, top, right, top + iconSize);
                        deleteIcon.draw(c);
                    }
                }
                super.onChildDraw(c, rv, vh, dX, dY, actionState, isCurrentlyActive);
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder vh, int direction) {
                int pos = vh.getBindingAdapterPosition();
                if (pos == RecyclerView.NO_POSITION) return;
                TransactionSummaryRow row = adapter.getTransactionAt(pos);
                if (row == null) return;
                String rowId = row.getId();
                host.deleteTransactionWithUndo(row, () -> {
                    int idx = adapter.indexOfTransactionId(rowId);
                    if (idx >= 0) adapter.notifyItemChanged(idx);
                });
            }
        });
        swipeHelper.attachToRecyclerView(binding.rvLedger);

        binding.etLedgerSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                String next = s != null ? s.toString() : "";
                if (!next.equals(query)) {
                    query = next;
                    rebindQueries();
                }
            }
        });

        binding.btnLedgerExportCsv.setOnClickListener(v -> {
            if (currentFilteredTxns.isEmpty()) {
                host.showMessage("No entries to export in current filter");
                return;
            }
            host.getBridge().exportCsvAndShare(
                    requireContext(),
                    currentFilteredTxns,
                    runningBalances,
                    count -> host.showMessage("Prepared CSV with " + count + " entries"),
                    err -> host.showMessage("Export failed: " + err)
            );
        });

        binding.btnLedgerEmptyAction.setOnClickListener(v -> {
            if (hasActiveFilter()) {
                resetFilters();
            } else {
                host.openQuickAdd("OUTFLOW");
            }
        });

        host.getAccountsLive().observe(getViewLifecycleOwner(), list -> {
            accounts = list != null ? list : Collections.emptyList();
            // Auto-clear stale account filter if a Backup Restore or Archive removed it
            if (selectedAccountId != null) {
                boolean found = false;
                for (AccountWithBalanceRow a : accounts) {
                    if (selectedAccountId.equals(a.getId())) { found = true; break; }
                }
                if (!found) {
                    selectedAccountId = null;
                    rebindQueries();
                }
            }
            rebuildScopeChips();
            rebindRunningBalanceQueries();
        });

        host.getCategoriesLive().observe(getViewLifecycleOwner(), list -> {
            categories = list != null ? list : Collections.emptyList();
            if (selectedCategoryId != null) {
                boolean found = false;
                for (CategoryEntity c : categories) {
                    if (selectedCategoryId.equals(c.getId())) { found = true; break; }
                }
                if (!found) {
                    selectedCategoryId = null;
                    selectedCategoryFallbackName = null;
                    rebindQueries();
                }
            }
            rebuildScopeChips();
        });

        host.getPrefsLive().observe(getViewLifecycleOwner(), prefs -> refreshList());
        host.getPrivacyMaskedLive().observe(getViewLifecycleOwner(), masked -> refreshList());

        if (pendingJump != null) {
            applyJumpInternal(pendingJump);
            pendingJump = null;
        }

        rebuildTypeChips();
        rebuildScopeChips();
        rebindQueries();
    }

    public void applyJumpRequest(@NonNull LedgerJumpRequest request) {
        if (binding == null) {
            pendingJump = request;
            return;
        }
        applyJumpInternal(request);
    }

    private void applyJumpInternal(@NonNull LedgerJumpRequest req) {
        query = "";
        if (binding.etLedgerSearch.getText() != null && binding.etLedgerSearch.getText().length() > 0) {
            binding.etLedgerSearch.setText("");
        }
        selectedAccountId = req.accountId;
        selectedCategoryId = req.categoryId;
        selectedCategoryFallbackName = req.categoryName;
        selectedTypeFilter = req.typeFilter;
        selectedDateFilter = req.dateFilter;
        customStartEpochMs = req.customStartEpochMs;
        customEndExclusiveEpochMs = req.customEndExclusiveEpochMs;
        customDateLabel = req.customDateLabel;
        rebuildTypeChips();
        rebuildScopeChips();
        rebindQueries();
    }

    public void scrollToTop() {
        if (binding != null) {
            binding.rvLedger.smoothScrollToPosition(0);
        }
    }

    private void resetFilters() {
        query = "";
        if (binding.etLedgerSearch.getText() != null) binding.etLedgerSearch.setText("");
        selectedTypeFilter = "All";
        selectedAccountId = null;
        selectedCategoryId = null;
        selectedCategoryFallbackName = null;
        customStartEpochMs = null;
        customEndExclusiveEpochMs = null;
        customDateLabel = null;
        selectedDateFilter = "This Month";
        rebuildTypeChips();
        rebuildScopeChips();
        rebindQueries();
    }

    private boolean hasActiveFilter() {
        return !query.trim().isEmpty()
                || !"All".equals(selectedTypeFilter)
                || selectedAccountId != null
                || selectedCategoryId != null
                || customStartEpochMs != null
                || !"This Month".equals(selectedDateFilter);
    }

    @Nullable
    private String resolveCategoryName() {
        if (selectedCategoryId == null) return null;
        for (CategoryEntity c : categories) {
            if (selectedCategoryId.equals(c.getId())) return c.getName();
        }
        return selectedCategoryFallbackName != null ? selectedCategoryFallbackName : "Category";
    }

    @Nullable
    private PeriodRange resolveDateRange() {
        if (customStartEpochMs != null && customEndExclusiveEpochMs != null) {
            return new PeriodRange(customStartEpochMs, customEndExclusiveEpochMs, customDateLabel != null ? customDateLabel : selectedDateFilter);
        }
        LocalDate today = LocalDate.now(KarachiCalendar.INSTANCE.getZONE());
        switch (selectedDateFilter) {
            case "This Month": return KarachiCalendar.INSTANCE.rangeFor(PeriodKind.MONTH, today, 0);
            case "Last Month": return KarachiCalendar.INSTANCE.rangeFor(PeriodKind.MONTH, today, -1);
            case "This Year": return KarachiCalendar.INSTANCE.rangeFor(PeriodKind.YEAR, today, 0);
            default: return null;
        }
    }

    private void rebuildScopeChips() {
        if (binding == null) return;
        binding.chipGroupLedgerScope.removeAllViews();

        // Date cycle chip with visual dropdown cue
        String dateText = (customDateLabel != null ? customDateLabel : selectedDateFilter) + " ▾";
        Chip dateChip = NagareUiUtils.createFilterChip(requireContext(), dateText, true);
        dateChip.setOnClickListener(v -> {
            if (customStartEpochMs != null) {
                customStartEpochMs = null;
                customEndExclusiveEpochMs = null;
                customDateLabel = null;
                selectedDateFilter = "This Month";
            } else {
                int idx = 0;
                for (int i = 0; i < DATE_FILTERS.length; i++) {
                    if (DATE_FILTERS[i].equals(selectedDateFilter)) { idx = i; break; }
                }
                selectedDateFilter = DATE_FILTERS[(idx + 1) % DATE_FILTERS.length];
            }
            rebuildScopeChips();
            rebindQueries();
        });
        binding.chipGroupLedgerScope.addView(dateChip);

        // Active Category chip (clearable)
        if (selectedCategoryId != null) {
            Chip catChip = NagareUiUtils.createFilterChip(requireContext(), resolveCategoryName() + " ×", true);
            catChip.setOnClickListener(v -> {
                selectedCategoryId = null;
                selectedCategoryFallbackName = null;
                rebuildScopeChips();
                rebindQueries();
            });
            binding.chipGroupLedgerScope.addView(catChip);
        }

        // Account filter chips
        for (AccountWithBalanceRow acct : accounts) {
            boolean selected = acct.getId().equals(selectedAccountId);
            Chip acctChip = NagareUiUtils.createFilterChip(requireContext(), acct.getName(), selected);
            acctChip.setOnClickListener(v -> {
                selectedAccountId = selected ? null : acct.getId();
                rebuildScopeChips();
                rebindQueries();
            });
            binding.chipGroupLedgerScope.addView(acctChip);
        }
    }

    private void rebuildTypeChips() {
        if (binding == null) return;
        binding.chipGroupLedgerType.removeAllViews();
        for (String label : TYPE_FILTERS) {
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), label, label.equals(selectedTypeFilter));
            chip.setOnClickListener(v -> {
                selectedTypeFilter = label;
                if (selectedCategoryId != null && !PostingEngine.FEE_CATEGORY_ID.equals(selectedCategoryId)) {
                    String catKind = null;
                    for (CategoryEntity c : categories) {
                        if (selectedCategoryId.equals(c.getId())) { catKind = c.getKind(); break; }
                    }
                    boolean incompatible = "Transfer".equals(label) || "IOU".equals(label)
                            || ("Inflow".equals(label) && "EXPENSE".equals(catKind))
                            || ("Outflow".equals(label) && "INCOME".equals(catKind));
                    if (incompatible) {
                        selectedCategoryId = null;
                        selectedCategoryFallbackName = null;
                        rebuildScopeChips();
                    }
                }
                rebindQueries();
            });
            binding.chipGroupLedgerType.addView(chip);
        }
    }

    private void rebindQueries() {
        if (binding == null || getViewLifecycleOwnerLiveData().getValue() == null) return;

        PeriodRange range = resolveDateRange();
        String typeParam = null;
        if ("Outflow".equals(selectedTypeFilter)) typeParam = TransactionType.OUTFLOW.name();
        else if ("Inflow".equals(selectedTypeFilter)) typeParam = TransactionType.INFLOW.name();
        else if ("Transfer".equals(selectedTypeFilter)) typeParam = TransactionType.TRANSFER.name();
        boolean needsNoteOnly = "Needs Note".equals(selectedTypeFilter);

        if (activeTxnsLive != null) activeTxnsLive.removeObservers(getViewLifecycleOwner());
        activeTxnsLive = host.getBridge().observeTransactions(
                selectedAccountId,
                typeParam,
                selectedCategoryId,
                null,
                needsNoteOnly,
                range != null ? range.getStartEpochMs() : null,
                range != null ? range.getEndExclusiveEpochMs() : null,
                query,
                500
        );
        activeTxnsLive.observe(getViewLifecycleOwner(), rows -> {
            currentRawTxns = rows != null ? rows : Collections.emptyList();
            refreshList();
        });

        rebindRunningBalanceQueries();
    }

    private void rebindRunningBalanceQueries() {
        if (binding == null || getViewLifecycleOwnerLiveData().getValue() == null) return;
        if (activeOpeningLive != null) activeOpeningLive.removeObservers(getViewLifecycleOwner());
        if (activeEntriesLive != null) activeEntriesLive.removeObservers(getViewLifecycleOwner());
        activeOpeningLive = null;
        activeEntriesLive = null;

        AccountWithBalanceRow selAcct = null;
        if (selectedAccountId != null) {
            for (AccountWithBalanceRow a : accounts) {
                if (selectedAccountId.equals(a.getId())) { selAcct = a; break; }
            }
        }
        if (selAcct == null) {
            openingBeforePaisa = 0L;
            accountEntries = Collections.emptyList();
            runningBalances = Collections.emptyMap();
            refreshList();
            return;
        }

        PeriodRange range = resolveDateRange();
        if (range != null) {
            activeOpeningLive = host.getBridge().observeAccountBalanceBefore(selAcct.getLedgerAccountId(), range.getStartEpochMs());
            activeOpeningLive.observe(getViewLifecycleOwner(), v -> {
                openingBeforePaisa = v != null ? v : 0L;
                recomputeRunningBalances();
                refreshList();
            });
        } else {
            openingBeforePaisa = 0L;
        }

        activeEntriesLive = host.getBridge().observeAccountLedgerEntries(
                selAcct.getLedgerAccountId(),
                range != null ? range.getStartEpochMs() : null,
                range != null ? range.getEndExclusiveEpochMs() : null
        );
        activeEntriesLive.observe(getViewLifecycleOwner(), list -> {
            accountEntries = list != null ? list : Collections.emptyList();
            recomputeRunningBalances();
            refreshList();
        });
    }

    private void recomputeRunningBalances() {
        if (selectedAccountId == null || accountEntries.isEmpty()) {
            runningBalances = Collections.emptyMap();
            return;
        }
        Map<String, Long> map = new LinkedHashMap<>(accountEntries.size());
        long running = openingBeforePaisa;
        for (AccountLedgerEntryRow e : accountEntries) {
            running += e.getAccountSignedDeltaPaisa();
            map.put(e.getTransactionId(), running);
        }
        runningBalances = map;
    }

    private void refreshList() {
        if (binding == null) return;
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();
        adapter.updateDisplayConfig(prefs, masked);

        List<TransactionSummaryRow> filtered = new ArrayList<>();
        for (TransactionSummaryRow r : currentRawTxns) {
            if ("IOU".equals(selectedTypeFilter)) {
                String t = r.getType();
                if (!TransactionType.IOU_GIVEN.name().equals(t)
                        && !TransactionType.IOU_RECEIVED.name().equals(t)
                        && !TransactionType.IOU_SETTLEMENT.name().equals(t)) {
                    continue;
                }
            }
            filtered.add(r);
        }
        currentFilteredTxns = filtered;

        long totalIn = 0L;
        long totalOut = 0L;
        for (TransactionSummaryRow r : filtered) {
            long attributedFee = feeAttributedToSelection(r);
            if (TransactionType.INFLOW.name().equals(r.getType())) {
                totalIn += r.getAmountPaisa();
                totalOut += attributedFee;
            } else if (TransactionType.OUTFLOW.name().equals(r.getType())) {
                totalOut += r.getAmountPaisa() + attributedFee;
            } else {
                totalOut += attributedFee;
            }
        }

        binding.tvLedgerCount.setText(filtered.size() + (filtered.size() == 1 ? " entry" : " entries"));
        binding.tvLedgerFilteredIn.setVisibility(totalIn > 0L ? View.VISIBLE : View.GONE);
        binding.tvLedgerFilteredIn.setText(NagareUiUtils.formatMoney(totalIn, prefs, masked, true, true));
        binding.tvLedgerFilteredOut.setVisibility(totalOut > 0L ? View.VISIBLE : View.GONE);
        binding.tvLedgerFilteredOut.setText(NagareUiUtils.formatMoney(-totalOut, prefs, masked, true, false));

        if (filtered.isEmpty()) {
            adapter.submitList(Collections.emptyList());
            binding.layoutLedgerEmpty.setVisibility(View.VISIBLE);
            String dateLabel = customDateLabel != null ? customDateLabel : selectedDateFilter;
            String title;
            if (selectedCategoryId != null) title = "No " + resolveCategoryName() + " entries in " + dateLabel;
            else if (!query.trim().isEmpty()) title = "No entries match \"" + query.trim() + "\"";
            else if (!"All".equals(selectedTypeFilter)) title = "No " + selectedTypeFilter + " entries in " + dateLabel;
            else title = "No statement entries in " + dateLabel;
            binding.tvLedgerEmptyTitle.setText(title);
            binding.btnLedgerEmptyAction.setText(hasActiveFilter() ? "Reset Filters" : "Add First Entry");
            return;
        }

        binding.layoutLedgerEmpty.setVisibility(View.GONE);
        LocalDate today = LocalDate.now(KarachiCalendar.INSTANCE.getZONE());
        Map<LocalDate, List<TransactionSummaryRow>> byDay = new LinkedHashMap<>();
        for (TransactionSummaryRow r : filtered) {
            LocalDate d = KarachiCalendar.INSTANCE.localDate(r.getOccurredAtEpochMs());
            byDay.computeIfAbsent(d, k -> new ArrayList<>()).add(r);
        }

        List<TransactionListAdapter.Item> items = new ArrayList<>(filtered.size() + byDay.size());
        for (Map.Entry<LocalDate, List<TransactionSummaryRow>> entry : byDay.entrySet()) {
            LocalDate d = entry.getKey();
            List<TransactionSummaryRow> dayRows = entry.getValue();
            long dayIn = 0L;
            long dayOut = 0L;
            for (TransactionSummaryRow r : dayRows) {
                long attributedFee = feeAttributedToSelection(r);
                if (TransactionType.INFLOW.name().equals(r.getType())) {
                    dayIn += r.getAmountPaisa();
                    dayOut += attributedFee;
                } else if (TransactionType.OUTFLOW.name().equals(r.getType())) {
                    dayOut += r.getAmountPaisa() + attributedFee;
                } else {
                    dayOut += attributedFee;
                }
            }
            String dayLabel = d.equals(today) ? "Today"
                    : (d.equals(today.minusDays(1)) ? "Yesterday" : NagareUiUtils.DAY_HEADER_FMT.format(d));
            items.add(new TransactionListAdapter.DayHeaderItem(d.toString(), dayLabel, dayIn - dayOut));
            for (TransactionSummaryRow r : dayRows) {
                items.add(new TransactionListAdapter.TransactionItem(r, runningBalances.get(r.getId())));
            }
        }
        adapter.submitList(items);
    }

    private long feeAttributedToSelection(@NonNull TransactionSummaryRow r) {
        if (r.getFeePaisa() <= 0L) return 0L;
        if (selectedAccountId == null) return r.getFeePaisa();
        boolean withheld = "WITHHELD_FROM_DESTINATION".equals(r.getFeeTreatment());
        String payerAccountId = withheld
                ? (r.getCounterAccountId() != null ? r.getCounterAccountId() : r.getAccountId())
                : r.getAccountId();
        return selectedAccountId.equals(payerAccountId) ? r.getFeePaisa() : 0L;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        activeTxnsLive = null;
        activeOpeningLive = null;
        activeEntriesLive = null;
        binding = null;
    }
}
