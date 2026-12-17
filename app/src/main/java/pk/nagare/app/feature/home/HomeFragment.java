package pk.nagare.app.feature.home;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.LiveData;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import pk.nagare.app.BuildConfig;
import pk.nagare.app.R;
import pk.nagare.app.data.UserPreferences;
import pk.nagare.app.databinding.FragmentHomeBinding;
import pk.nagare.app.feature.bills.BillDetailBottomSheet;
import pk.nagare.app.ui.LedgerJumpRequest;
import pk.nagare.app.ui.NagareHost;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.app.ui.TransactionListAdapter;
import pk.nagare.core.database.dao.AccountWithBalanceRow;
import pk.nagare.core.database.dao.BillCycleSummaryRow;
import pk.nagare.core.database.dao.PeriodFlowTotalsRow;
import pk.nagare.core.database.dao.TransactionSummaryRow;
import pk.nagare.core.model.KarachiCalendar;
import pk.nagare.core.model.PeriodKind;
import pk.nagare.core.model.PeriodRange;

public final class HomeFragment extends Fragment {

    private FragmentHomeBinding binding;
    private NagareHost host;
    private AccountRailAdapter accountsAdapter;
    private TransactionListAdapter recentAdapter;

    private PeriodKind periodKind = PeriodKind.MONTH;
    private int periodOffset = 0;
    private long latestHeroPaisa = 0L;
    private int latestNeedsNoteCount = 0;
    @Nullable private TransactionSummaryRow latestNeedsNotePreview = null;
    private List<BillCycleSummaryRow> latestBillCycles = Collections.emptyList();
    @NonNull private PeriodFlowTotalsRow latestFlowTotals = new PeriodFlowTotalsRow(0L, 0L, 0L);
    @Nullable private LiveData<PeriodFlowTotalsRow> activeFlowLive = null;

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        host = (NagareHost) context;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = FragmentHomeBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        accountsAdapter = new AccountRailAdapter(
                acct -> host.navigateToLedger(
                        new LedgerJumpRequest(System.nanoTime(), acct.getId(), null, null, "All", "This Month", null, null, null),
                        false
                ),
                () -> host.openQuickAdd("TRANSFER")
        );
        binding.rvAccountsRail.setLayoutManager(new LinearLayoutManager(requireContext(), RecyclerView.HORIZONTAL, false));
        binding.rvAccountsRail.setHasFixedSize(true);
        binding.rvAccountsRail.setAdapter(accountsAdapter);

        recentAdapter = new TransactionListAdapter(row -> host.openTransactionDetail(row));
        recentAdapter.setShowDateInTime(true);
        binding.rvHomeRecent.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.rvHomeRecent.setAdapter(recentAdapter);

        binding.btnManageAccounts.setOnClickListener(v -> host.navigateToVault(false));
        binding.btnHomeStartSetup.setOnClickListener(v -> host.openWelcomeSetup());
        binding.btnHomeDismissSetup.setOnClickListener(v -> host.getBridge().markOnboardingCompleted());
        if (BuildConfig.AUTO_CAPTURE_ENABLED) {
            binding.cardNeedsNoteBanner.setOnClickListener(v -> host.openCaptureHub());
        } else {
            binding.cardNeedsNoteBanner.setVisibility(View.GONE);
            binding.tvHomeEmptyRecent.setText("No entries yet. Tap + to add one.");
        }
        binding.btnViewAllLedger.setOnClickListener(v -> host.navigateToLedger(
                new LedgerJumpRequest(System.nanoTime(), null, null, null, "All", "This Month", null, null, null),
                false
        ));

        binding.toggleHomePeriod.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            if (checkedId == R.id.btnPeriodWeek) periodKind = PeriodKind.WEEK;
            else if (checkedId == R.id.btnPeriodYear) periodKind = PeriodKind.YEAR;
            else periodKind = PeriodKind.MONTH;
            periodOffset = 0;
            rebindPeriodFlow();
        });

        binding.btnHomePrevPeriod.setOnClickListener(v -> {
            periodOffset -= 1;
            rebindPeriodFlow();
        });
        binding.btnHomeNextPeriod.setOnClickListener(v -> {
            if (periodOffset < 0) {
                periodOffset += 1;
                rebindPeriodFlow();
            }
        });

        host.getBridge().observeTotalLiquidPaisa().observe(getViewLifecycleOwner(), total -> {
            latestHeroPaisa = total != null ? total : 0L;
            renderHero();
        });

        host.getAccountsLive().observe(getViewLifecycleOwner(), accounts -> {
            List<AccountWithBalanceRow> safe = accounts != null ? accounts : Collections.emptyList();
            accountsAdapter.submit(safe, host.currentPrefs(), host.isPrivacyMasked());
            binding.tvActiveAccountsBadge.setText(safe.size() + (safe.size() == 1 ? " account" : " accounts"));
        });

        host.getOnboardingStateLive().observe(getViewLifecycleOwner(), state -> {
            boolean show = state != null && state.getReady() && state.getShowHomePromptCard();
            binding.cardFirstTimeSetup.setVisibility(show ? View.VISIBLE : View.GONE);
        });

        if (BuildConfig.AUTO_CAPTURE_ENABLED) {
            host.getNeedsNoteCountLive().observe(getViewLifecycleOwner(), count -> {
                latestNeedsNoteCount = count != null ? count : 0;
                renderNeedsNoteBanner();
            });

            host.getBridge().observeLatestNeedsNoteTransaction().observe(getViewLifecycleOwner(), row -> {
                latestNeedsNotePreview = row;
                renderNeedsNoteBanner();
            });
        }

        host.getBridge().observeBillCycles(null, null, null, null, false).observe(getViewLifecycleOwner(), cycles -> {
            latestBillCycles = cycles != null ? cycles : Collections.emptyList();
            renderBillsAttention();
        });

        host.getBridge().observeTransactions(null, null, null, null, false, null, null, null, 8)
                .observe(getViewLifecycleOwner(), txns -> {
                    List<TransactionListAdapter.Item> items = new ArrayList<>();
                    if (txns != null) {
                        for (TransactionSummaryRow r : txns) {
                            items.add(new TransactionListAdapter.TransactionItem(r, null));
                        }
                    }
                    recentAdapter.submitList(items);
                    binding.tvHomeEmptyRecent.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
                });

        host.getPrefsLive().observe(getViewLifecycleOwner(), prefs -> refreshDisplayFormatting());
        host.getPrivacyMaskedLive().observe(getViewLifecycleOwner(), masked -> refreshDisplayFormatting());

        rebindPeriodFlow();
    }

    public void scrollToTop() {
        if (binding != null) {
            binding.homeScroll.smoothScrollTo(0, 0);
        }
    }

    private void refreshDisplayFormatting() {
        if (binding == null) return;
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();
        renderHero();
        renderNeedsNoteBanner();
        renderBillsAttention();
        renderFlowTotals();
        recentAdapter.updateDisplayConfig(prefs, masked);
        List<AccountWithBalanceRow> accts = host.getAccountsLive().getValue();
        accountsAdapter.submit(accts != null ? accts : Collections.emptyList(), prefs, masked);
    }

    private void rebindPeriodFlow() {
        if (binding == null) return;
        LocalDate today = LocalDate.now(KarachiCalendar.INSTANCE.getZONE());
        PeriodRange range = KarachiCalendar.INSTANCE.rangeFor(periodKind, today, periodOffset);
        binding.tvHomePeriodLabel.setText(range.getLabel());
        binding.btnHomeNextPeriod.setEnabled(periodOffset < 0);
        binding.btnHomeNextPeriod.setAlpha(periodOffset < 0 ? 1f : 0.35f);

        if (activeFlowLive != null) {
            activeFlowLive.removeObservers(getViewLifecycleOwner());
        }
        activeFlowLive = host.getBridge().observePeriodFlowTotals(
                range.getStartEpochMs(),
                range.getEndExclusiveEpochMs(),
                null
        );
        activeFlowLive.observe(getViewLifecycleOwner(), totals -> {
            latestFlowTotals = totals != null ? totals : new PeriodFlowTotalsRow(0L, 0L, 0L);
            renderFlowTotals();
        });
    }

    private void renderHero() {
        if (binding == null) return;
        binding.tvHeroBalance.setText(
                NagareUiUtils.formatMoney(latestHeroPaisa, host.currentPrefs(), host.isPrivacyMasked(), true, false)
        );
    }

    private void renderNeedsNoteBanner() {
        if (binding == null) return;
        if (!BuildConfig.AUTO_CAPTURE_ENABLED || latestNeedsNoteCount <= 0) {
            binding.cardNeedsNoteBanner.setVisibility(View.GONE);
            return;
        }
        binding.cardNeedsNoteBanner.setVisibility(View.VISIBLE);
        binding.tvNeedsNoteTitle.setText(
                latestNeedsNoteCount + (latestNeedsNoteCount == 1 ? " entry needs a note" : " entries need a note")
        );
        if (latestNeedsNotePreview != null) {
            String amt = NagareUiUtils.formatMoney(
                    latestNeedsNotePreview.getAmountPaisa(),
                    host.currentPrefs(),
                    host.isPrivacyMasked(),
                    true,
                    false
            );
            String merchant = latestNeedsNotePreview.getMerchant();
            String acctLabel = NagareUiUtils.accountDisplayName(
                    latestNeedsNotePreview.getAccountId(),
                    latestNeedsNotePreview.getAccountName()
            );
            String sub = (merchant != null && !merchant.trim().isEmpty())
                    ? merchant + " · " + amt + " · " + acctLabel
                    : acctLabel + " · " + amt;
            binding.tvNeedsNoteSubtitle.setText(sub);
            binding.tvNeedsNoteSubtitle.setVisibility(View.VISIBLE);
        } else {
            binding.tvNeedsNoteSubtitle.setVisibility(View.GONE);
        }
    }

    private void renderBillsAttention() {
        if (binding == null || host == null) return;
        long todayDay = LocalDate.now(KarachiCalendar.INSTANCE.getZONE()).toEpochDay();
        List<BillCycleSummaryRow> matching = new ArrayList<>();
        for (BillCycleSummaryRow c : latestBillCycles) {
            if (c.isSkipped()) continue;
            boolean unpaid = c.getAmountPaisa() == null || c.getRemainingToPayPaisa() > 0L;
            if (!unpaid) continue;
            if (c.getDueEpochDay() <= todayDay + 7L) {
                matching.add(c);
            }
        }
        if (matching.isEmpty()) {
            binding.cardBillsAttention.setVisibility(View.GONE);
            return;
        }
        matching.sort((a, b) -> Long.compare(a.getDueEpochDay(), b.getDueEpochDay()));
        Map<String, BillCycleSummaryRow> deduped = new LinkedHashMap<>();
        for (BillCycleSummaryRow c : matching) {
            if (!deduped.containsKey(c.getBillId())) {
                deduped.put(c.getBillId(), c);
            }
        }
        List<BillCycleSummaryRow> urgent = new ArrayList<>(deduped.values());
        binding.cardBillsAttention.setVisibility(View.VISIBLE);
        BillCycleSummaryRow first = urgent.get(0);
        if (urgent.size() == 1) {
            if (first.getAmountPaisa() == null) {
                binding.tvBillsAttentionTitle.setText(first.getBillName() + " · Amount needed");
                binding.tvBillsAttentionSub.setText("Due " + NagareUiUtils.formatEpochDay(first.getDueEpochDay()) + " · Tap to enter this month's bill");
                binding.tvBillsAttentionCta.setText("Enter");
            } else {
                String amt = NagareUiUtils.formatMoney(first.getRemainingToPayPaisa(), host.currentPrefs(), host.isPrivacyMasked(), true, false);
                binding.tvBillsAttentionTitle.setText(first.getBillName() + " · " + amt);
                binding.tvBillsAttentionSub.setText(BillDetailBottomSheet.friendlyStatus(first));
                binding.tvBillsAttentionCta.setText("Pay");
            }
            binding.cardBillsAttention.setOnClickListener(v -> host.openBillCycleAction(first.getCycleId()));
        } else {
            binding.tvBillsAttentionTitle.setText(urgent.size() + " bills need attention");
            binding.tvBillsAttentionSub.setText("Next: " + first.getBillName() + " (" + BillDetailBottomSheet.friendlyStatus(first) + ")");
            binding.tvBillsAttentionCta.setText("View");
            binding.cardBillsAttention.setOnClickListener(v -> host.navigateToVault(NagareHost.VAULT_BILLS));
        }
    }

    private void renderFlowTotals() {
        if (binding == null) return;
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();
        long inPaisa = latestFlowTotals.getInflowPaisa();
        long outPaisa = latestFlowTotals.getOutflowPaisa();
        long netPaisa = inPaisa - outPaisa;

        binding.tvHomeInflow.setText(NagareUiUtils.formatMoney(inPaisa, prefs, masked, true, true));
        binding.tvHomeOutflow.setText(NagareUiUtils.formatMoney(-outPaisa, prefs, masked, true, false));
        binding.tvHomeNet.setText(NagareUiUtils.formatMoney(netPaisa, prefs, masked, true, true));
        binding.tvHomeNet.setTextColor(ContextCompat.getColor(
                requireContext(),
                netPaisa >= 0L ? R.color.nagare_inflow : R.color.nagare_outflow
        ));

        long total = inPaisa + outPaisa;
        LinearLayout.LayoutParams inLp = (LinearLayout.LayoutParams) binding.viewInflowBar.getLayoutParams();
        LinearLayout.LayoutParams outLp = (LinearLayout.LayoutParams) binding.viewOutflowBar.getLayoutParams();
        if (total <= 0L) {
            inLp.weight = 1f;
            outLp.weight = 1f;
            binding.viewInflowBar.setAlpha(0.25f);
            binding.viewOutflowBar.setAlpha(0.25f);
        } else {
            inLp.weight = Math.max(0.02f, (float) inPaisa / (float) total);
            outLp.weight = Math.max(0.02f, (float) outPaisa / (float) total);
            binding.viewInflowBar.setAlpha(inPaisa > 0L ? 1f : 0.05f);
            binding.viewOutflowBar.setAlpha(outPaisa > 0L ? 1f : 0.05f);
        }
        binding.viewInflowBar.setLayoutParams(inLp);
        binding.viewOutflowBar.setLayoutParams(outLp);

        long transfers = latestFlowTotals.getTransferVolumePaisa();
        if (transfers > 0L) {
            binding.tvHomeTransfersNote.setVisibility(View.VISIBLE);
            binding.tvHomeTransfersNote.setText(
                    "Transfers: " + NagareUiUtils.formatMoney(transfers, prefs, masked, true, false) + " · Excluded from spend"
            );
        } else {
            binding.tvHomeTransfersNote.setVisibility(View.GONE);
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        activeFlowLive = null;
        binding = null;
    }

    // ==================== HORIZONTAL ACCOUNT PILLS ADAPTER ====================

    private static final class AccountRailAdapter extends RecyclerView.Adapter<AccountRailAdapter.PillVH> {
        interface OnAccountClick { void onClick(@NonNull AccountWithBalanceRow acct); }

        private final OnAccountClick onAccountClick;
        private final Runnable onTransferClick;
        private List<AccountWithBalanceRow> accounts = Collections.emptyList();
        private UserPreferences prefs = new UserPreferences();
        private boolean masked = false;

        AccountRailAdapter(@NonNull OnAccountClick onAccountClick, @NonNull Runnable onTransferClick) {
            this.onAccountClick = onAccountClick;
            this.onTransferClick = onTransferClick;
        }

        void submit(@NonNull List<AccountWithBalanceRow> accounts, @NonNull UserPreferences prefs, boolean masked) {
            this.accounts = accounts;
            this.prefs = prefs;
            this.masked = masked;
            notifyDataSetChanged();
        }

        @Override
        public int getItemCount() {
            return accounts.size() + 1; // +1 Transfer action card at end
        }

        @NonNull
        @Override
        public PillVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_account_pill, parent, false);
            return new PillVH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull PillVH holder, int position) {
            Context ctx = holder.itemView.getContext();
            if (position < accounts.size()) {
                AccountWithBalanceRow acct = accounts.get(position);
                holder.tvName.setText(acct.getName());
                holder.tvName.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
                holder.tvBalance.setText(NagareUiUtils.formatMoney(acct.getBalancePaisa(), prefs, masked, true, false));
                holder.tvBalance.setTextColor(ContextCompat.getColor(
                        ctx,
                        acct.getBalancePaisa() < 0L ? R.color.nagare_outflow : R.color.nagare_text_primary
                ));
                holder.itemView.setOnClickListener(v -> onAccountClick.onClick(acct));
            } else {
                holder.tvName.setText("⇄ Transfer");
                holder.tvName.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_transfer));
                holder.tvBalance.setText("ATM / Wallet");
                holder.tvBalance.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
                holder.itemView.setOnClickListener(v -> onTransferClick.run());
            }
        }

        static final class PillVH extends RecyclerView.ViewHolder {
            final TextView tvName;
            final TextView tvBalance;

            PillVH(@NonNull View itemView) {
                super(itemView);
                tvName = itemView.findViewById(R.id.tvAccountPillName);
                tvBalance = itemView.findViewById(R.id.tvAccountPillBalance);
            }
        }
    }
}
