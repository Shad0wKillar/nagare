package pk.nagare.app.feature.vault;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import pk.nagare.app.R;
import pk.nagare.app.data.UserPreferences;
import pk.nagare.app.databinding.FragmentVaultBinding;
import pk.nagare.app.feature.bills.BillDetailBottomSheet;
import pk.nagare.app.ui.NagareHost;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.database.dao.AccountWithBalanceRow;
import pk.nagare.core.database.dao.BillCycleSummaryRow;
import pk.nagare.core.database.dao.PersonBalanceRow;
import pk.nagare.core.database.entity.BillEntity;
import pk.nagare.core.model.KarachiCalendar;

public final class VaultFragment extends Fragment {

    private FragmentVaultBinding binding;
    private NagareHost host;
    private int activeSegment = NagareHost.VAULT_ACCOUNTS;
    private boolean showHiddenAccounts = false;
    private boolean showHiddenBills = false;

    private List<AccountWithBalanceRow> allAccounts = Collections.emptyList();
    private List<PersonBalanceRow> peopleBalances = Collections.emptyList();
    private List<BillEntity> allBills = Collections.emptyList();
    private List<BillCycleSummaryRow> billCycles = Collections.emptyList();

    private VaultAccountsAdapter accountsAdapter;
    private VaultPeopleAdapter peopleAdapter;
    private VaultBillsAdapter billsAdapter;

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        host = (NagareHost) context;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            activeSegment = savedInstanceState.getInt("activeSegment", NagareHost.VAULT_ACCOUNTS);
            showHiddenAccounts = savedInstanceState.getBoolean("showHiddenAccounts", false);
            showHiddenBills = savedInstanceState.getBoolean("showHiddenBills", false);
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("activeSegment", activeSegment);
        outState.putBoolean("showHiddenAccounts", showHiddenAccounts);
        outState.putBoolean("showHiddenBills", showHiddenBills);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = FragmentVaultBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        accountsAdapter = new VaultAccountsAdapter(acct -> host.openAccountEditor(acct));
        peopleAdapter = new VaultPeopleAdapter(
                person -> host.openPersonDetail(person.getId()),
                person -> host.openRecordIouPayment(person.getId(), null)
        );
        billsAdapter = new VaultBillsAdapter(
                item -> host.openBillDetail(item.bill.getId()),
                item -> {
                    if (item.cycle != null) {
                        host.openBillCycleAction(item.cycle.getCycleId());
                    } else {
                        host.openBillEditor(item.bill.getId());
                    }
                }
        );

        binding.rvVault.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.rvVault.setAdapter(accountsAdapter);

        syncSegmentButton();
        binding.toggleVaultSegment.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            if (id == R.id.btnVaultPeople) activeSegment = NagareHost.VAULT_PEOPLE;
            else if (id == R.id.btnVaultBills) activeSegment = NagareHost.VAULT_BILLS;
            else activeSegment = NagareHost.VAULT_ACCOUNTS;
            refreshView();
        });

        binding.btnVaultShowHidden.setOnClickListener(v -> {
            if (activeSegment == NagareHost.VAULT_BILLS) {
                showHiddenBills = !showHiddenBills;
            } else {
                showHiddenAccounts = !showHiddenAccounts;
            }
            refreshView();
        });

        binding.btnVaultAddAction.setOnClickListener(v -> {
            if (activeSegment == NagareHost.VAULT_PEOPLE) {
                host.openQuickAdd("IOU");
            } else if (activeSegment == NagareHost.VAULT_BILLS) {
                host.openBillEditor(null);
            } else {
                host.openAccountEditor(null);
            }
        });

        host.getBridge().observeAccountsWithBalances(true).observe(getViewLifecycleOwner(), list -> {
            allAccounts = list != null ? list : Collections.emptyList();
            refreshView();
        });

        host.getPeopleBalancesLive().observe(getViewLifecycleOwner(), list -> {
            peopleBalances = list != null ? list : Collections.emptyList();
            refreshView();
        });

        host.getBridge().observeBills(true).observe(getViewLifecycleOwner(), list -> {
            allBills = list != null ? list : Collections.emptyList();
            refreshView();
        });

        host.getBridge().observeBillCycles(null, null, null, null, true).observe(getViewLifecycleOwner(), list -> {
            billCycles = list != null ? list : Collections.emptyList();
            refreshView();
        });

        host.getPrefsLive().observe(getViewLifecycleOwner(), prefs -> refreshView());
        host.getPrivacyMaskedLive().observe(getViewLifecycleOwner(), masked -> refreshView());

        refreshView();
    }

    private void syncSegmentButton() {
        if (binding == null) return;
        if (activeSegment == NagareHost.VAULT_PEOPLE) {
            binding.toggleVaultSegment.check(R.id.btnVaultPeople);
        } else if (activeSegment == NagareHost.VAULT_BILLS) {
            binding.toggleVaultSegment.check(R.id.btnVaultBills);
        } else {
            binding.toggleVaultSegment.check(R.id.btnVaultAccounts);
        }
    }

    public void selectSegment(boolean people) {
        selectSegment(people ? NagareHost.VAULT_PEOPLE : NagareHost.VAULT_ACCOUNTS);
    }

    public void selectSegment(int segment) {
        activeSegment = segment;
        syncSegmentButton();
        refreshView();
    }

    public void scrollToTop() {
        if (binding != null) binding.rvVault.smoothScrollToPosition(0);
    }

    private static final class VaultBillItem {
        @NonNull final BillEntity bill;
        @Nullable final BillCycleSummaryRow cycle;

        VaultBillItem(@NonNull BillEntity bill, @Nullable BillCycleSummaryRow cycle) {
            this.bill = bill;
            this.cycle = cycle;
        }

        long sortDueDay() {
            return cycle != null ? cycle.getDueEpochDay() : bill.getFirstDueEpochDay();
        }

        boolean isOpen() {
            if (bill.isArchived()) return false;
            if (cycle == null) return true;
            return !cycle.isSkipped() && (cycle.getAmountPaisa() == null || cycle.getRemainingToPayPaisa() > 0L);
        }
    }

    @NonNull
    private List<VaultBillItem> buildVisibleBillItems() {
        Map<String, BillCycleSummaryRow> chosen = new LinkedHashMap<>();
        for (BillCycleSummaryRow c : billCycles) {
            BillCycleSummaryRow existing = chosen.get(c.getBillId());
            if (existing == null) {
                chosen.put(c.getBillId(), c);
                continue;
            }
            boolean cOpen = !c.isSkipped() && (c.getAmountPaisa() == null || c.getRemainingToPayPaisa() > 0L);
            boolean eOpen = !existing.isSkipped() && (existing.getAmountPaisa() == null || existing.getRemainingToPayPaisa() > 0L);
            if (cOpen && !eOpen) {
                chosen.put(c.getBillId(), c);
            } else if (cOpen && eOpen && c.getDueEpochDay() < existing.getDueEpochDay()) {
                chosen.put(c.getBillId(), c);
            } else if (!cOpen && !eOpen && c.getDueEpochDay() > existing.getDueEpochDay()) {
                chosen.put(c.getBillId(), c);
            }
        }
        List<VaultBillItem> out = new ArrayList<>();
        for (BillEntity b : allBills) {
            if (b.isArchived() && !showHiddenBills) continue;
            out.add(new VaultBillItem(b, chosen.get(b.getId())));
        }
        out.sort((a, b) -> {
            if (a.bill.isArchived() != b.bill.isArchived()) return a.bill.isArchived() ? 1 : -1;
            if (a.isOpen() != b.isOpen()) return a.isOpen() ? -1 : 1;
            return Long.compare(a.sortDueDay(), b.sortDueDay());
        });
        return out;
    }

    private void refreshView() {
        if (binding == null) return;
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();

        if (activeSegment == NagareHost.VAULT_ACCOUNTS) {
            List<AccountWithBalanceRow> visible = new ArrayList<>();
            int hiddenCount = 0;
            for (AccountWithBalanceRow a : allAccounts) {
                if (a.isArchived()) {
                    hiddenCount++;
                    if (showHiddenAccounts) visible.add(a);
                } else {
                    visible.add(a);
                }
            }
            binding.tvVaultSectionHeader.setText("ACCOUNTS (" + visible.size() + ")");
            binding.btnVaultAddAction.setText("+ Add account");
            binding.btnVaultShowHidden.setVisibility(hiddenCount > 0 ? View.VISIBLE : View.GONE);
            binding.btnVaultShowHidden.setText(showHiddenAccounts ? "Hide archived" : ("Hidden (" + hiddenCount + ")"));
            if (binding.rvVault.getAdapter() != accountsAdapter) {
                binding.rvVault.setAdapter(accountsAdapter);
            }
            accountsAdapter.submit(visible, prefs, masked);
            binding.tvVaultEmpty.setVisibility(visible.isEmpty() ? View.VISIBLE : View.GONE);
            binding.tvVaultEmpty.setText("No accounts yet. Tap + Add account to start.");
        } else if (activeSegment == NagareHost.VAULT_PEOPLE) {
            binding.tvVaultSectionHeader.setText("PEOPLE (" + peopleBalances.size() + ")");
            binding.btnVaultAddAction.setText("+ Lend / borrow");
            binding.btnVaultShowHidden.setVisibility(View.GONE);
            if (binding.rvVault.getAdapter() != peopleAdapter) {
                binding.rvVault.setAdapter(peopleAdapter);
            }
            peopleAdapter.submit(peopleBalances, prefs, masked);
            binding.tvVaultEmpty.setVisibility(peopleBalances.isEmpty() ? View.VISIBLE : View.GONE);
            binding.tvVaultEmpty.setText("No people yet. Tap + Lend / borrow to track money shared with someone.");
        } else {
            int hiddenBillsCount = 0;
            for (BillEntity b : allBills) {
                if (b.isArchived()) hiddenBillsCount++;
            }
            List<VaultBillItem> rep = buildVisibleBillItems();
            binding.tvVaultSectionHeader.setText("BILLS (" + rep.size() + ")");
            binding.btnVaultAddAction.setText("+ Add bill");
            binding.btnVaultShowHidden.setVisibility(hiddenBillsCount > 0 ? View.VISIBLE : View.GONE);
            binding.btnVaultShowHidden.setText(showHiddenBills ? "Hide archived" : ("Hidden (" + hiddenBillsCount + ")"));
            if (binding.rvVault.getAdapter() != billsAdapter) {
                binding.rvVault.setAdapter(billsAdapter);
            }
            billsAdapter.submit(rep, prefs, masked);
            binding.tvVaultEmpty.setVisibility(rep.isEmpty() ? View.VISIBLE : View.GONE);
            binding.tvVaultEmpty.setText("Track recurring bills like electricity, gas, internet, or rent. Tap + Add bill to set one up.");
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    // ==================== VAULT ADAPTERS ====================

    private static final class VaultAccountsAdapter extends RecyclerView.Adapter<VaultAccountsAdapter.VH> {
        interface OnClick { void onClick(@NonNull AccountWithBalanceRow acct); }

        private final OnClick onClick;
        private List<AccountWithBalanceRow> list = Collections.emptyList();
        private UserPreferences prefs = new UserPreferences();
        private boolean masked = false;

        VaultAccountsAdapter(OnClick onClick) { this.onClick = onClick; }

        void submit(List<AccountWithBalanceRow> list, UserPreferences prefs, boolean masked) {
            this.list = list;
            this.prefs = prefs;
            this.masked = masked;
            notifyDataSetChanged();
        }

        @Override public int getItemCount() { return list.size(); }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_vault_account, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int pos) {
            Context ctx = h.itemView.getContext();
            AccountWithBalanceRow a = list.get(pos);
            h.tvName.setText(a.isArchived() ? (a.getName() + " (Hidden)") : a.getName());
            String meta = NagareUiUtils.accountKindLabel(a.getKind(), a.getProviderLabel()) + " · " + a.getCurrencyCode();
            if (a.getMaskedIdentifier() != null && !a.getMaskedIdentifier().isEmpty()) {
                meta += " · ••" + a.getMaskedIdentifier();
            }
            h.tvMeta.setText(meta);
            h.tvBal.setText(NagareUiUtils.formatMoney(a.getBalancePaisa(), prefs, masked, false, false));
            h.tvBal.setTextColor(ContextCompat.getColor(ctx, a.getBalancePaisa() < 0L ? R.color.nagare_outflow : R.color.nagare_text_primary));
            h.itemView.setAlpha(a.isArchived() ? 0.6f : 1f);

            if (a.getDriftPaisa() != null && a.getDriftPaisa() != 0L) {
                h.tvDrift.setVisibility(View.VISIBLE);
                h.tvDrift.setText("Differs from SMS by " + NagareUiUtils.formatMoney(Math.abs(a.getDriftPaisa()), prefs, masked, false, false) + " · Tap to fix");
            } else {
                h.tvDrift.setVisibility(View.GONE);
            }
            h.itemView.setOnClickListener(v -> onClick.onClick(a));
        }

        static final class VH extends RecyclerView.ViewHolder {
            final TextView tvName, tvMeta, tvBal, tvDrift;
            VH(@NonNull View v) {
                super(v);
                tvName = v.findViewById(R.id.tvVaultAcctName);
                tvMeta = v.findViewById(R.id.tvVaultAcctMeta);
                tvBal = v.findViewById(R.id.tvVaultAcctBalance);
                tvDrift = v.findViewById(R.id.tvVaultDriftBadge);
            }
        }
    }

    private static final class VaultPeopleAdapter extends RecyclerView.Adapter<VaultPeopleAdapter.VH> {
        interface OnPersonClick { void onClick(@NonNull PersonBalanceRow person); }
        interface OnSettle { void onSettle(@NonNull PersonBalanceRow person); }

        private final OnPersonClick onPersonClick;
        private final OnSettle onSettle;
        private List<PersonBalanceRow> list = Collections.emptyList();
        private UserPreferences prefs = new UserPreferences();
        private boolean masked = false;

        VaultPeopleAdapter(OnPersonClick onPersonClick, OnSettle onSettle) {
            this.onPersonClick = onPersonClick;
            this.onSettle = onSettle;
        }

        void submit(List<PersonBalanceRow> list, UserPreferences prefs, boolean masked) {
            this.list = list;
            this.prefs = prefs;
            this.masked = masked;
            notifyDataSetChanged();
        }

        @Override public int getItemCount() { return list.size(); }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_vault_person, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int pos) {
            Context ctx = h.itemView.getContext();
            PersonBalanceRow p = list.get(pos);
            h.tvName.setText(p.getDisplayName());
            boolean hasOpen = p.getReceivablePaisa() > 0L || p.getPayablePaisa() > 0L;
            StringBuilder sb = new StringBuilder();
            if (!hasOpen) {
                sb.append(p.getHeldForBillsPaisa() > 0L ? "Nothing owed" : "All settled");
                h.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
                h.btnSettle.setVisibility(View.GONE);
            } else {
                if (p.getReceivablePaisa() > 0L) {
                    sb.append("Owes you ").append(NagareUiUtils.formatMoney(p.getReceivablePaisa(), prefs, masked, true, false));
                }
                if (p.getPayablePaisa() > 0L) {
                    if (sb.length() > 0) sb.append(" · ");
                    sb.append("You owe ").append(NagareUiUtils.formatMoney(p.getPayablePaisa(), prefs, masked, true, false));
                }
                h.tvStatus.setTextColor(ContextCompat.getColor(ctx, p.getNetPaisa() >= 0L ? R.color.nagare_inflow : R.color.nagare_outflow));
                h.btnSettle.setVisibility(View.VISIBLE);
                h.btnSettle.setOnClickListener(v -> onSettle.onSettle(p));
            }
            if (p.getHeldForBillsPaisa() > 0L) {
                sb.append(" · Holding for bills: ").append(NagareUiUtils.formatMoney(p.getHeldForBillsPaisa(), prefs, masked, true, false));
            }
            h.tvStatus.setText(sb.toString());
            h.itemView.setOnClickListener(v -> onPersonClick.onClick(p));
        }

        static final class VH extends RecyclerView.ViewHolder {
            final TextView tvName, tvStatus;
            final MaterialButton btnSettle;
            VH(@NonNull View v) {
                super(v);
                tvName = v.findViewById(R.id.tvVaultPersonName);
                tvStatus = v.findViewById(R.id.tvVaultPersonStatus);
                btnSettle = v.findViewById(R.id.btnVaultSettle);
            }
        }
    }

    private static final class VaultBillsAdapter extends RecyclerView.Adapter<VaultBillsAdapter.VH> {
        interface OnBillClick { void onClick(@NonNull VaultBillItem item); }
        interface OnCycleAction { void onAction(@NonNull VaultBillItem item); }

        private final OnBillClick onBillClick;
        private final OnCycleAction onCycleAction;
        private List<VaultBillItem> list = Collections.emptyList();
        private UserPreferences prefs = new UserPreferences();
        private boolean masked = false;

        VaultBillsAdapter(OnBillClick onBillClick, OnCycleAction onCycleAction) {
            this.onBillClick = onBillClick;
            this.onCycleAction = onCycleAction;
        }

        void submit(List<VaultBillItem> list, UserPreferences prefs, boolean masked) {
            this.list = list;
            this.prefs = prefs;
            this.masked = masked;
            notifyDataSetChanged();
        }

        @Override public int getItemCount() { return list.size(); }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new VH(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_vault_bill, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int pos) {
            Context ctx = h.itemView.getContext();
            VaultBillItem item = list.get(pos);
            BillEntity b = item.bill;
            BillCycleSummaryRow c = item.cycle;

            h.tvName.setText(b.isArchived() ? (b.getName() + " (Hidden)") : b.getName());
            h.itemView.setAlpha(b.isArchived() ? 0.6f : 1f);

            if (c == null) {
                h.tvMeta.setText("Due " + NagareUiUtils.formatEpochDay(b.getFirstDueEpochDay()) + " · Upcoming");
                h.tvMeta.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
                h.tvFunding.setVisibility(View.GONE);
                if ("FIXED".equals(b.getAmountMode()) && b.getFixedAmountPaisa() != null) {
                    h.tvAmt.setText(NagareUiUtils.formatMoney(b.getFixedAmountPaisa(), prefs, masked, true, false));
                    h.tvAmt.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_primary));
                } else {
                    h.tvAmt.setText("Variable");
                    h.tvAmt.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_attention));
                }
                h.btnAction.setVisibility(View.VISIBLE);
                h.btnAction.setText(b.isArchived() ? "Edit" : "View");
                h.btnAction.setOnClickListener(v -> onCycleAction.onAction(item));
                h.itemView.setOnClickListener(v -> onBillClick.onClick(item));
                return;
            }

            String status = BillDetailBottomSheet.friendlyStatus(c);
            h.tvMeta.setText("Due " + NagareUiUtils.formatEpochDay(c.getDueEpochDay()) + " · " + status);

            long todayDay = LocalDate.now(KarachiCalendar.INSTANCE.getZONE()).toEpochDay();
            boolean overdue = !b.isArchived() && !c.isSkipped() && (c.getAmountPaisa() == null || c.getRemainingToPayPaisa() > 0L) && c.getDueEpochDay() < todayDay;
            h.tvMeta.setTextColor(ContextCompat.getColor(ctx, overdue ? R.color.nagare_outflow : R.color.nagare_text_secondary));

            if (c.getTotalContributionsReceivedPaisa() > 0L) {
                h.tvFunding.setVisibility(View.VISIBLE);
                String contrib = NagareUiUtils.formatMoney(c.getTotalContributionsReceivedPaisa(), prefs, masked, true, false);
                if (c.getAmountPaisa() != null) {
                    String share = NagareUiUtils.formatMoney(c.getPersonalSharePaisa(), prefs, masked, true, false);
                    h.tvFunding.setText("From others: " + contrib + " · Your share: " + share);
                } else {
                    h.tvFunding.setText("From others: " + contrib);
                }
            } else {
                h.tvFunding.setVisibility(View.GONE);
            }

            if (c.isSkipped()) {
                h.tvAmt.setText("Skipped");
                h.tvAmt.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
                h.btnAction.setVisibility(View.VISIBLE);
                h.btnAction.setText("Restore");
            } else if (c.getAmountPaisa() == null) {
                h.tvAmt.setText("Variable");
                h.tvAmt.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_attention));
                h.btnAction.setVisibility(View.VISIBLE);
                h.btnAction.setText("Enter");
            } else if (c.getRemainingToPayPaisa() == 0L) {
                h.tvAmt.setText(NagareUiUtils.formatMoney(c.getAmountPaisa(), prefs, masked, true, false));
                h.tvAmt.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_inflow));
                h.btnAction.setVisibility(View.VISIBLE);
                h.btnAction.setText("View");
            } else {
                h.tvAmt.setText(NagareUiUtils.formatMoney(c.getRemainingToPayPaisa(), prefs, masked, true, false));
                h.tvAmt.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_primary));
                h.btnAction.setVisibility(View.VISIBLE);
                h.btnAction.setText("Pay");
            }

            h.btnAction.setOnClickListener(v -> onCycleAction.onAction(item));
            h.itemView.setOnClickListener(v -> onBillClick.onClick(item));
        }

        static final class VH extends RecyclerView.ViewHolder {
            final TextView tvName, tvMeta, tvFunding, tvAmt;
            final MaterialButton btnAction;
            VH(@NonNull View v) {
                super(v);
                tvName = v.findViewById(R.id.tvVaultBillName);
                tvMeta = v.findViewById(R.id.tvVaultBillMeta);
                tvFunding = v.findViewById(R.id.tvVaultBillFunding);
                tvAmt = v.findViewById(R.id.tvVaultBillAmount);
                btnAction = v.findViewById(R.id.btnVaultBillAction);
            }
        }
    }
}
