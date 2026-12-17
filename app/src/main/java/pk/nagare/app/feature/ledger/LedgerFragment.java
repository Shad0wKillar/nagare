package pk.nagare.app.feature.ledger;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupMenu;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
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
import pk.nagare.core.database.entity.PersonEntity;
import pk.nagare.core.ledger.PostingEngine;
import pk.nagare.core.model.KarachiCalendar;
import pk.nagare.core.model.PeriodKind;
import pk.nagare.core.model.PeriodRange;
import pk.nagare.core.model.TransactionType;

public final class LedgerFragment extends Fragment {

    private static final String[] TYPE_FILTERS = {
            "All", "Expenses", "Income", "Transfers", "Lend & Borrow", "Bills", "Starting & Fixes", "Add a note"
    };
    private static final String[] DATE_FILTERS = {"This Month", "Last Month", "This Year", "All Time"};

    private FragmentLedgerBinding binding;
    private NagareHost host;
    private TransactionListAdapter adapter;
    private final Handler searchHandler = new Handler(Looper.getMainLooper());
    @Nullable private Runnable pendingSearchRunnable = null;

    private String query = "";
    private String selectedTypeFilter = "All";
    private String selectedDateFilter = "This Month";
    @Nullable private String selectedAccountId = null;
    @Nullable private String selectedCategoryId = null;
    @Nullable private String selectedCategoryFallbackName = null;
    @Nullable private String selectedPersonId = null;
    @Nullable private String selectedPersonFallbackName = null;
    @Nullable private Long customStartEpochMs = null;
    @Nullable private Long customEndExclusiveEpochMs = null;
    @Nullable private String customDateLabel = null;
    private boolean showEverything = false;
    private boolean includeInternalAllocations = false;
    @Nullable private LedgerJumpRequest pendingJump = null;

    private List<AccountWithBalanceRow> accounts = Collections.emptyList();
    private List<CategoryEntity> categories = Collections.emptyList();
    private List<PersonEntity> people = Collections.emptyList();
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

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            query = savedInstanceState.getString("query", "");
            selectedTypeFilter = savedInstanceState.getString("selectedTypeFilter", "All");
            selectedDateFilter = savedInstanceState.getString("selectedDateFilter", "This Month");
            selectedAccountId = savedInstanceState.getString("selectedAccountId");
            selectedCategoryId = savedInstanceState.getString("selectedCategoryId");
            selectedCategoryFallbackName = savedInstanceState.getString("selectedCategoryFallbackName");
            selectedPersonId = savedInstanceState.getString("selectedPersonId");
            selectedPersonFallbackName = savedInstanceState.getString("selectedPersonFallbackName");
            if (savedInstanceState.containsKey("customStartEpochMs")) {
                customStartEpochMs = savedInstanceState.getLong("customStartEpochMs");
            }
            if (savedInstanceState.containsKey("customEndExclusiveEpochMs")) {
                customEndExclusiveEpochMs = savedInstanceState.getLong("customEndExclusiveEpochMs");
            }
            customDateLabel = savedInstanceState.getString("customDateLabel");
            showEverything = savedInstanceState.getBoolean("showEverything", false);
            includeInternalAllocations = savedInstanceState.getBoolean("includeInternalAllocations", false);
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("query", query);
        outState.putString("selectedTypeFilter", selectedTypeFilter);
        outState.putString("selectedDateFilter", selectedDateFilter);
        outState.putString("selectedAccountId", selectedAccountId);
        outState.putString("selectedCategoryId", selectedCategoryId);
        outState.putString("selectedCategoryFallbackName", selectedCategoryFallbackName);
        outState.putString("selectedPersonId", selectedPersonId);
        outState.putString("selectedPersonFallbackName", selectedPersonFallbackName);
        if (customStartEpochMs != null) outState.putLong("customStartEpochMs", customStartEpochMs);
        if (customEndExclusiveEpochMs != null) outState.putLong("customEndExclusiveEpochMs", customEndExclusiveEpochMs);
        outState.putString("customDateLabel", customDateLabel);
        outState.putBoolean("showEverything", showEverything);
        outState.putBoolean("includeInternalAllocations", includeInternalAllocations);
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

        final int baseLedgerBottomPx = NagareUiUtils.dp(requireContext(), 96);
        ViewCompat.setOnApplyWindowInsetsListener(binding.rvLedger, (v, insets) -> {
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            Insets nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
            int extraIme = Math.max(0, ime.bottom - nav.bottom);
            int targetBottom = baseLedgerBottomPx + extraIme;
            if (v.getPaddingBottom() != targetBottom) {
                v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), targetBottom);
            }
            return insets;
        });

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
                int pos = vh.getBindingAdapterPosition();
                TransactionSummaryRow row = adapter.getTransactionAt(pos);
                if (row == null) return 0;
                // Protect starting balances, balance fixes, and bill-linked entries from accidental swipe delete
                if ("OPENING".equals(row.getEntryKind())
                        || "ADJUSTMENT".equals(row.getEntryKind())
                        || "BILL_ALLOCATION".equals(row.getEntryKind())
                        || TransactionType.BILL_PAYMENT.name().equals(row.getType())
                        || TransactionType.BILL_EXPENSE.name().equals(row.getType())
                        || TransactionType.BILL_ADVANCE.name().equals(row.getType())) {
                    return 0;
                }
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

        if (!query.isEmpty()) {
            binding.etLedgerSearch.setText(query);
        }
        binding.etLedgerSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                String next = s != null ? s.toString() : "";
                if (next.equals(query)) return;
                if (pendingSearchRunnable != null) {
                    searchHandler.removeCallbacks(pendingSearchRunnable);
                }
                pendingSearchRunnable = () -> {
                    query = next;
                    rebindQueries();
                };
                searchHandler.postDelayed(pendingSearchRunnable, 200L);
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
                    err -> host.showMessage("Couldn't export CSV: " + err)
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

        host.getPeopleLive().observe(getViewLifecycleOwner(), list -> {
            people = list != null ? list : Collections.emptyList();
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
        if (pendingSearchRunnable != null) {
            searchHandler.removeCallbacks(pendingSearchRunnable);
            pendingSearchRunnable = null;
        }
        query = "";
        if (binding.etLedgerSearch.getText() != null && binding.etLedgerSearch.getText().length() > 0) {
            binding.etLedgerSearch.setText("");
        }
        selectedAccountId = req.accountId;
        selectedCategoryId = req.categoryId;
        selectedCategoryFallbackName = req.categoryName;
        selectedPersonId = req.personId;
        selectedPersonFallbackName = req.personName;
        selectedTypeFilter = normalizeTypeFilter(req.typeFilter);
        selectedDateFilter = req.dateFilter;
        customStartEpochMs = req.customStartEpochMs;
        customEndExclusiveEpochMs = req.customEndExclusiveEpochMs;
        customDateLabel = req.customDateLabel;
        showEverything = req.includeAdjustments;
        includeInternalAllocations = req.includeInternalAllocations;
        rebuildTypeChips();
        rebuildScopeChips();
        rebindQueries();
    }

    @NonNull
    private String normalizeTypeFilter(@Nullable String raw) {
        if (raw == null) return "All";
        switch (raw) {
            case "Outflow": return "Expenses";
            case "Inflow": return "Income";
            case "Transfer": return "Transfers";
            case "IOU": return "Lend & Borrow";
            case "Needs Note": return "Add a note";
            default: return raw;
        }
    }

    public void scrollToTop() {
        if (binding != null) {
            binding.rvLedger.smoothScrollToPosition(0);
        }
    }

    private void resetFilters() {
        if (pendingSearchRunnable != null) {
            searchHandler.removeCallbacks(pendingSearchRunnable);
            pendingSearchRunnable = null;
        }
        query = "";
        if (binding.etLedgerSearch.getText() != null) binding.etLedgerSearch.setText("");
        selectedTypeFilter = "All";
        selectedAccountId = null;
        selectedCategoryId = null;
        selectedCategoryFallbackName = null;
        selectedPersonId = null;
        selectedPersonFallbackName = null;
        customStartEpochMs = null;
        customEndExclusiveEpochMs = null;
        customDateLabel = null;
        selectedDateFilter = "This Month";
        showEverything = false;
        includeInternalAllocations = false;
        rebuildTypeChips();
        rebuildScopeChips();
        rebindQueries();
    }

    private boolean hasActiveFilter() {
        return !query.trim().isEmpty()
                || !"All".equals(selectedTypeFilter)
                || selectedAccountId != null
                || selectedCategoryId != null
                || selectedPersonId != null
                || customStartEpochMs != null
                || showEverything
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
    private String resolvePersonName() {
        if (selectedPersonId == null) return null;
        for (PersonEntity p : people) {
            if (selectedPersonId.equals(p.getId())) return p.getDisplayName();
        }
        return selectedPersonFallbackName != null ? selectedPersonFallbackName : "Person";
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

    private void showDateMenu(@NonNull View anchor) {
        PopupMenu menu = new PopupMenu(requireContext(), anchor);
        for (int i = 0; i < DATE_FILTERS.length; i++) {
            menu.getMenu().add(0, i, i, DATE_FILTERS[i]);
        }
        menu.setOnMenuItemClickListener(item -> {
            int idx = item.getItemId();
            if (idx >= 0 && idx < DATE_FILTERS.length) {
                customStartEpochMs = null;
                customEndExclusiveEpochMs = null;
                customDateLabel = null;
                selectedDateFilter = DATE_FILTERS[idx];
                rebuildScopeChips();
                rebindQueries();
                return true;
            }
            return false;
        });
        menu.show();
    }

    private void rebuildScopeChips() {
        if (binding == null) return;
        binding.chipGroupLedgerScope.removeAllViews();

        // Date menu chip
        String dateText = (customDateLabel != null ? customDateLabel : selectedDateFilter) + " ▾";
        Chip dateChip = NagareUiUtils.createFilterChip(requireContext(), dateText, true);
        dateChip.setOnClickListener(this::showDateMenu);
        binding.chipGroupLedgerScope.addView(dateChip);

        // Show everything toggle chip (includes starting balances & balance fixes)
        Chip allRecChip = NagareUiUtils.createFilterChip(requireContext(), "Show everything", showEverything);
        allRecChip.setOnClickListener(v -> {
            showEverything = !showEverything;
            rebuildScopeChips();
            rebindQueries();
        });
        binding.chipGroupLedgerScope.addView(allRecChip);

        // Active Person chip (clearable)
        if (selectedPersonId != null) {
            Chip personChip = NagareUiUtils.createFilterChip(requireContext(), resolvePersonName() + " ×", true);
            personChip.setOnClickListener(v -> {
                selectedPersonId = null;
                selectedPersonFallbackName = null;
                rebuildScopeChips();
                rebindQueries();
            });
            binding.chipGroupLedgerScope.addView(personChip);
        }

        // Active Category chip (clearable)
        if (selectedCategoryId != null) {
            Chip catChip = NagareUiUtils.createFilterChip(requireContext(), resolveCategoryName() + " ×", true);
            catChip.setOnClickListener(v -> {
                selectedCategoryId = null;
                selectedCategoryFallbackName = null;
                includeInternalAllocations = false;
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
                    boolean incompatible = "Transfers".equals(label) || "Lend & Borrow".equals(label)
                            || "Starting & Fixes".equals(label)
                            || ("Income".equals(label) && "EXPENSE".equals(catKind))
                            || ("Expenses".equals(label) && "INCOME".equals(catKind));
                    if (incompatible) {
                        selectedCategoryId = null;
                        selectedCategoryFallbackName = null;
                        includeInternalAllocations = false;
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
        if ("Expenses".equals(selectedTypeFilter)) typeParam = TransactionType.OUTFLOW.name();
        else if ("Income".equals(selectedTypeFilter)) typeParam = TransactionType.INFLOW.name();
        else if ("Transfers".equals(selectedTypeFilter)) typeParam = TransactionType.TRANSFER.name();
        else if ("Lend & Borrow".equals(selectedTypeFilter)) typeParam = "IOU_ALL";
        else if ("Bills".equals(selectedTypeFilter)) typeParam = "BILLS_ALL";
        else if ("Starting & Fixes".equals(selectedTypeFilter)) typeParam = "OPENING_ADJ";
        boolean needsNoteOnly = "Add a note".equals(selectedTypeFilter);
        boolean fetchAdjustments = showEverything || "Starting & Fixes".equals(selectedTypeFilter);
        boolean fetchInternal = includeInternalAllocations || "Bills".equals(selectedTypeFilter);

        if (activeTxnsLive != null) activeTxnsLive.removeObservers(getViewLifecycleOwner());
        activeTxnsLive = host.getBridge().observeTransactionsExtended(
                selectedAccountId,
                typeParam,
                selectedCategoryId,
                selectedPersonId,
                needsNoteOnly,
                fetchAdjustments,
                fetchInternal,
                range != null ? range.getStartEpochMs() : null,
                range != null ? range.getEndExclusiveEpochMs() : null,
                query,
                2000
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
            String t = r.getType();
            if ("Lend & Borrow".equals(selectedTypeFilter)) {
                if (!TransactionType.IOU_GIVEN.name().equals(t)
                        && !TransactionType.IOU_RECEIVED.name().equals(t)
                        && !TransactionType.IOU_SETTLEMENT.name().equals(t)) {
                    continue;
                }
            } else if ("Bills".equals(selectedTypeFilter)) {
                if (!TransactionType.BILL_PAYMENT.name().equals(t)
                        && !TransactionType.BILL_EXPENSE.name().equals(t)
                        && !TransactionType.BILL_ADVANCE.name().equals(t)) {
                    continue;
                }
            } else if ("Starting & Fixes".equals(selectedTypeFilter)) {
                if (!"OPENING".equals(r.getEntryKind()) && !"ADJUSTMENT".equals(r.getEntryKind())) {
                    continue;
                }
            }
            filtered.add(r);
        }
        currentFilteredTxns = filtered;

        long totalIn = 0L;
        long totalOut = 0L;
        for (TransactionSummaryRow r : filtered) {
            totalIn += r.getIncomePaisa();
            totalOut += expenseAttributedToSelection(r);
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
            else if (selectedPersonId != null) title = "No entries with " + resolvePersonName() + " in " + dateLabel;
            else if (!query.trim().isEmpty()) title = "No entries match \"" + query.trim() + "\"";
            else if (!"All".equals(selectedTypeFilter)) title = "No " + selectedTypeFilter + " entries in " + dateLabel;
            else title = "Nothing here in " + dateLabel;
            binding.tvLedgerEmptyTitle.setText(title);
            binding.btnLedgerEmptyAction.setText(hasActiveFilter() ? "Reset filters" : "Add first entry");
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
                dayIn += r.getIncomePaisa();
                dayOut += expenseAttributedToSelection(r);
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

    private long expenseAttributedToSelection(@NonNull TransactionSummaryRow r) {
        long postingExp = r.getExpensePaisa();
        if (postingExp <= 0L) return 0L;
        if (selectedCategoryId != null) {
            if (PostingEngine.FEE_CATEGORY_ID.equals(selectedCategoryId)) {
                return feeAttributedToSelection(r);
            }
            // Non-fee category filter: exclude fee posting (belongs to FEE_CATEGORY_ID) so totals match Insights
            long principalExp = Math.max(0L, postingExp - r.getFeePaisa());
            return principalExp;
        }
        if (selectedAccountId == null) return postingExp;
        long attributedFee = feeAttributedToSelection(r);
        long principalExp = Math.max(0L, postingExp - r.getFeePaisa());
        return principalExp + attributedFee;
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
        if (pendingSearchRunnable != null) {
            searchHandler.removeCallbacks(pendingSearchRunnable);
            pendingSearchRunnable = null;
        }
        activeTxnsLive = null;
        activeOpeningLive = null;
        activeEntriesLive = null;
        binding = null;
    }
}
