package pk.nagare.app.feature.vault;

import android.content.Context;
import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import pk.nagare.app.R;
import pk.nagare.app.bridge.NagareBridge;
import pk.nagare.app.data.UserPreferences;
import pk.nagare.app.databinding.FragmentVaultBinding;
import pk.nagare.app.ui.NagareHost;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.database.dao.AccountWithBalanceRow;
import pk.nagare.core.database.dao.PersonBalanceRow;
import pk.nagare.core.model.AccountKind;
import pk.nagare.core.model.Money;
import pk.nagare.core.model.MoneyFormatter;

public final class VaultFragment extends Fragment {

    private FragmentVaultBinding binding;
    private NagareHost host;
    private boolean showPeople = false;

    private List<AccountWithBalanceRow> accounts = Collections.emptyList();
    private List<PersonBalanceRow> peopleBalances = Collections.emptyList();

    private VaultAccountsAdapter accountsAdapter;
    private VaultPeopleAdapter peopleAdapter;

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        host = (NagareHost) context;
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

        accountsAdapter = new VaultAccountsAdapter(this::showEditAccountDialog);
        peopleAdapter = new VaultPeopleAdapter(this::showSettleDialog);

        binding.rvVault.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.rvVault.setAdapter(accountsAdapter);

        binding.toggleVaultSegment.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            showPeople = (id == R.id.btnVaultPeople);
            refreshView();
        });

        binding.btnVaultAddAction.setOnClickListener(v -> {
            if (showPeople) {
                host.openQuickAdd("IOU");
            } else {
                showAddAccountDialog();
            }
        });

        host.getAccountsLive().observe(getViewLifecycleOwner(), list -> {
            accounts = list != null ? list : Collections.emptyList();
            refreshView();
        });

        host.getPeopleBalancesLive().observe(getViewLifecycleOwner(), list -> {
            peopleBalances = list != null ? list : Collections.emptyList();
            refreshView();
        });

        host.getPrefsLive().observe(getViewLifecycleOwner(), prefs -> refreshView());
        host.getPrivacyMaskedLive().observe(getViewLifecycleOwner(), masked -> refreshView());

        refreshView();
    }

    public void selectSegment(boolean people) {
        showPeople = people;
        if (binding != null) {
            binding.toggleVaultSegment.check(people ? R.id.btnVaultPeople : R.id.btnVaultAccounts);
            refreshView();
        }
    }

    public void scrollToTop() {
        if (binding != null) binding.rvVault.smoothScrollToPosition(0);
    }

    private void refreshView() {
        if (binding == null) return;
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();

        if (!showPeople) {
            binding.tvVaultSectionHeader.setText("ACTIVE ACCOUNTS (" + accounts.size() + ")");
            binding.btnVaultAddAction.setText("+ Add Account");
            if (binding.rvVault.getAdapter() != accountsAdapter) {
                binding.rvVault.setAdapter(accountsAdapter);
            }
            accountsAdapter.submit(accounts, prefs, masked);
            binding.tvVaultEmpty.setVisibility(accounts.isEmpty() ? View.VISIBLE : View.GONE);
            binding.tvVaultEmpty.setText("No accounts yet. Tap + Add Account to start.");
        } else {
            binding.tvVaultSectionHeader.setText("PEOPLE & IOUS (" + peopleBalances.size() + ")");
            binding.btnVaultAddAction.setText("+ Record IOU");
            if (binding.rvVault.getAdapter() != peopleAdapter) {
                binding.rvVault.setAdapter(peopleAdapter);
            }
            peopleAdapter.submit(peopleBalances, prefs, masked);
            binding.tvVaultEmpty.setVisibility(peopleBalances.isEmpty() ? View.VISIBLE : View.GONE);
            binding.tvVaultEmpty.setText("No people tracked yet. Tap + Record IOU to log lending or borrowing.");
        }
    }

    private void showAddAccountDialog() {
        Context ctx = requireContext();
        LinearLayout form = createFormLayout(ctx);

        EditText etName = addEdit(ctx, form, "Account name (e.g. Meezan Bank)", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        Spinner spKind = new Spinner(ctx);
        AccountKind[] kinds = AccountKind.values();
        String[] labels = new String[kinds.length];
        for (int i = 0; i < kinds.length; i++) labels[i] = NagareUiUtils.accountKindLabel(kinds[i].name());
        spKind.setAdapter(new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_dropdown_item, labels));
        form.addView(spKind);

        EditText etOpening = addEdit(ctx, form, "Opening balance in PKR (default 0)", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        EditText etLast4 = addEdit(ctx, form, "Last 4 digits (optional, for SMS matching)", InputType.TYPE_CLASS_NUMBER);

        new MaterialAlertDialogBuilder(ctx)
                .setTitle("Add Account")
                .setView(form)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Create", (d, w) -> {
                    String name = etName.getText().toString().trim();
                    if (name.isEmpty()) {
                        host.showMessage("Enter an account name");
                        return;
                    }
                    long openingPaisa = 0L;
                    String openStr = etOpening.getText().toString().trim();
                    if (!openStr.isEmpty()) {
                        try {
                            openingPaisa = Money.Companion.parseDecimal(openStr, "PKR").getAmountPaisa();
                        } catch (Throwable t) {
                            host.showMessage("Invalid opening balance");
                            return;
                        }
                    }
                    String last4 = etLast4.getText().toString().trim();
                    AccountKind kind = kinds[spKind.getSelectedItemPosition()];
                    String color = kind == AccountKind.CASH ? "emerald" : (kind == AccountKind.JAZZCASH ? "coral" : "cyan");
                    host.getBridge().createAccount(
                            name, kind, openingPaisa, null,
                            last4.isEmpty() ? null : last4,
                            color,
                            id -> host.showMessage("Created " + name),
                            err -> host.showMessage(err)
                    );
                })
                .show();
    }

    private void showEditAccountDialog(@NonNull AccountWithBalanceRow acct) {
        Context ctx = requireContext();
        LinearLayout form = createFormLayout(ctx);

        EditText etName = addEdit(ctx, form, "Account name", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        etName.setText(acct.getName());

        EditText etLast4 = addEdit(ctx, form, "Last 4 digits (optional)", InputType.TYPE_CLASS_NUMBER);
        if (acct.getMaskedIdentifier() != null) etLast4.setText(acct.getMaskedIdentifier());

        EditText etReconcile = addEdit(ctx, form, "Reconcile balance (PKR)", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        etReconcile.setText(NagareUiUtils.formatPlainDecimal(acct.getBalancePaisa()));

        if (acct.getDriftPaisa() != null && acct.getDriftPaisa() != 0L && acct.getLastBankReportedBalancePaisa() != null) {
            TextView tvHint = new TextView(ctx);
            tvHint.setText("Latest SMS reported: " + MoneyFormatter.INSTANCE.format(
                    acct.getLastBankReportedBalancePaisa(), false, true, host.currentPrefs().getGroupingStyle(), "PKR"));
            tvHint.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_attention));
            tvHint.setTextSize(12f);
            form.addView(tvHint);
        }

        new MaterialAlertDialogBuilder(ctx)
                .setTitle("Edit / Reconcile " + acct.getName())
                .setView(form)
                .setNeutralButton("Archive", (d, w) -> confirmArchiveAccount(acct))
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    String newName = etName.getText().toString().trim();
                    if (newName.isEmpty()) {
                        host.showMessage("Name cannot be empty");
                        return;
                    }
                    String last4 = etLast4.getText().toString().trim();
                    Long targetBalance = null;
                    String balStr = etReconcile.getText().toString().trim();
                    if (!balStr.isEmpty()) {
                        try {
                            long parsed = Money.Companion.parseDecimal(balStr, "PKR").getAmountPaisa();
                            if (parsed != acct.getBalancePaisa()) targetBalance = parsed;
                        } catch (Throwable t) {
                            host.showMessage("Invalid balance format");
                            return;
                        }
                    }
                    host.getBridge().renameAndReconcileAccount(
                            acct.getId(),
                            newName,
                            last4.isEmpty() ? null : last4,
                            targetBalance,
                            u -> host.showMessage("Updated " + newName),
                            err -> host.showMessage(err)
                    );
                })
                .show();
    }

    private void confirmArchiveAccount(@NonNull AccountWithBalanceRow acct) {
        if (accounts.size() <= 1) {
            host.showMessage("Cannot archive your only active account");
            return;
        }
        String warn = acct.getBalancePaisa() != 0L
                ? "This account still has a non-zero balance (" + MoneyFormatter.INSTANCE.format(acct.getBalancePaisa(), false, true, host.currentPrefs().getGroupingStyle(), "PKR") + "). Archive anyway?"
                : "Archive " + acct.getName() + "? Historical entries stay intact.";
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Archive " + acct.getName() + "?")
                .setMessage(warn)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Archive", (d, w) -> host.getBridge().setAccountArchived(
                        acct.getId(), true,
                        u -> NagareUiUtils.showUndoSnackbar(
                                requireView(),
                                "Archived " + acct.getName(),
                                () -> host.getBridge().setAccountArchived(acct.getId(), false, r -> {}, host::showMessage)
                        ),
                        host::showMessage
                ))
                .show();
    }

    private void showSettleDialog(@NonNull PersonBalanceRow person) {
        if (accounts.isEmpty()) {
            host.showMessage("Create an active account first");
            return;
        }
        if (person.getReceivablePaisa() <= 0L && person.getPayablePaisa() <= 0L) {
            host.showMessage(person.getDisplayName() + " is already settled");
            return;
        }
        Context ctx = requireContext();
        LinearLayout form = createFormLayout(ctx);

        // Direction picker supporting opposing IOUs explicitly!
        List<String> dirLabels = new ArrayList<>();
        List<Boolean> dirReceiving = new ArrayList<>();
        if (person.getReceivablePaisa() > 0L) {
            dirLabels.add("Receive repayment (max " + MoneyFormatter.INSTANCE.format(person.getReceivablePaisa(), false, false, host.currentPrefs().getGroupingStyle(), "PKR") + ")");
            dirReceiving.add(true);
        }
        if (person.getPayablePaisa() > 0L) {
            dirLabels.add("Pay back (max " + MoneyFormatter.INSTANCE.format(person.getPayablePaisa(), false, false, host.currentPrefs().getGroupingStyle(), "PKR") + ")");
            dirReceiving.add(false);
        }

        Spinner spDir = new Spinner(ctx);
        spDir.setAdapter(new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_dropdown_item, dirLabels));
        form.addView(spDir);

        Spinner spAcct = new Spinner(ctx);
        String[] acctNames = new String[accounts.size()];
        for (int i = 0; i < accounts.size(); i++) acctNames[i] = accounts.get(i).getName();
        spAcct.setAdapter(new ArrayAdapter<>(ctx, android.R.layout.simple_spinner_dropdown_item, acctNames));
        form.addView(spAcct);

        long defaultAmt = dirReceiving.get(0) ? person.getReceivablePaisa() : person.getPayablePaisa();
        EditText etAmt = addEdit(ctx, form, "Settlement amount (PKR)", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        etAmt.setText(NagareUiUtils.formatPlainDecimal(defaultAmt));
        EditText etNote = addEdit(ctx, form, "Note (optional)", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);

        String cmdId = NagareBridge.nextUlid();

        new MaterialAlertDialogBuilder(ctx)
                .setTitle("Settle with " + person.getDisplayName())
                .setView(form)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Confirm", (d, w) -> {
                    boolean receiving = dirReceiving.get(spDir.getSelectedItemPosition());
                    AccountWithBalanceRow acct = accounts.get(spAcct.getSelectedItemPosition());
                    long amtPaisa;
                    try {
                        amtPaisa = Money.Companion.parseDecimal(etAmt.getText().toString().trim(), "PKR").getAmountPaisa();
                    } catch (Throwable t) {
                        host.showMessage("Invalid amount");
                        return;
                    }
                    String note = etNote.getText().toString().trim();
                    host.getBridge().recordIouSettlement(
                            acct.getId(),
                            person.getId(),
                            receiving,
                            amtPaisa,
                            0L,
                            note.isEmpty() ? null : note,
                            cmdId,
                            id -> host.showMessage("Settled with " + person.getDisplayName()),
                            err -> host.showMessage(err)
                    );
                })
                .show();
    }

    private LinearLayout createFormLayout(Context ctx) {
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.VERTICAL);
        int pad = NagareUiUtils.dp(ctx, 20);
        ll.setPadding(pad, NagareUiUtils.dp(ctx, 10), pad, 0);
        return ll;
    }

    private EditText addEdit(Context ctx, LinearLayout parent, String hint, int inputType) {
        EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setInputType(inputType);
        et.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = NagareUiUtils.dp(ctx, 8);
        parent.addView(et, lp);
        return et;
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
            h.tvName.setText(a.getName());
            String meta = NagareUiUtils.accountKindLabel(a.getKind()) + " · " + a.getCurrencyCode();
            if (a.getMaskedIdentifier() != null && !a.getMaskedIdentifier().isEmpty()) {
                meta += " · ••" + a.getMaskedIdentifier();
            }
            h.tvMeta.setText(meta);
            h.tvBal.setText(NagareUiUtils.formatMoney(a.getBalancePaisa(), prefs, masked, false, false));
            h.tvBal.setTextColor(ContextCompat.getColor(ctx, a.getBalancePaisa() < 0L ? R.color.nagare_outflow : R.color.nagare_text_primary));

            if (a.getDriftPaisa() != null && a.getDriftPaisa() != 0L) {
                h.tvDrift.setVisibility(View.VISIBLE);
                h.tvDrift.setText("SMS drift " + NagareUiUtils.formatMoney(a.getDriftPaisa(), prefs, masked, false, true) + " · Tap to reconcile");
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
        interface OnSettle { void onSettle(@NonNull PersonBalanceRow person); }

        private final OnSettle onSettle;
        private List<PersonBalanceRow> list = Collections.emptyList();
        private UserPreferences prefs = new UserPreferences();
        private boolean masked = false;

        VaultPeopleAdapter(OnSettle onSettle) { this.onSettle = onSettle; }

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
            if (!hasOpen) {
                h.tvStatus.setText("All settled");
                h.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.nagare_text_secondary));
                h.btnSettle.setVisibility(View.GONE);
            } else {
                StringBuilder sb = new StringBuilder();
                if (p.getReceivablePaisa() > 0L) {
                    sb.append("Owes you ").append(NagareUiUtils.formatMoney(p.getReceivablePaisa(), prefs, masked, true, false));
                }
                if (p.getPayablePaisa() > 0L) {
                    if (sb.length() > 0) sb.append(" · ");
                    sb.append("You owe ").append(NagareUiUtils.formatMoney(p.getPayablePaisa(), prefs, masked, true, false));
                }
                h.tvStatus.setText(sb.toString());
                h.tvStatus.setTextColor(ContextCompat.getColor(ctx, p.getNetPaisa() >= 0L ? R.color.nagare_inflow : R.color.nagare_outflow));
                h.btnSettle.setVisibility(View.VISIBLE);
                h.btnSettle.setOnClickListener(v -> onSettle.onSettle(p));
            }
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
}
