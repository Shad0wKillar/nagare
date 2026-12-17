package pk.nagare.app.feature.home;

import android.content.DialogInterface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.chip.Chip;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.ArrayList;
import java.util.List;

import pk.nagare.app.R;
import pk.nagare.app.databinding.SheetWelcomeSetupBinding;
import pk.nagare.app.ui.BaseNagareBottomSheet;
import pk.nagare.app.ui.NagareHost;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.database.dao.AccountWithBalanceRow;
import pk.nagare.core.database.repository.InitialAccountSetupItem;
import pk.nagare.core.model.AccountKind;
import pk.nagare.core.model.Money;
import pk.nagare.core.model.MoneyFormatter;

/**
 * Frictionless first-time wallet & starting-balance setup sheet.
 * Lets a brand-new user enter starting balances for Cash, JazzCash, and Bank Account
 * plus 1-tap optional Pakistani wallets (NayaPay, SadaPay, Easypaisa, Savings, Custom)
 * in a single atomic transaction.
 */
public final class WelcomeSetupBottomSheet extends BaseNagareBottomSheet {

    public static WelcomeSetupBottomSheet newInstance() {
        return new WelcomeSetupBottomSheet();
    }

    private static final class SetupRow {
        @Nullable final String existingAccountId;
        @Nullable final String chipKey;
        final AccountKind kind;
        @Nullable final String providerLabel;
        @Nullable final String institutionCode;
        final String colorToken;
        final String iconToken;
        final boolean editableName;
        String name;
        String balanceText;
        boolean archived;

        SetupRow(
                @Nullable String existingAccountId,
                @Nullable String chipKey,
                @NonNull AccountKind kind,
                @Nullable String providerLabel,
                @Nullable String institutionCode,
                @NonNull String colorToken,
                @NonNull String iconToken,
                boolean editableName,
                @NonNull String name,
                @NonNull String balanceText,
                boolean archived
        ) {
            this.existingAccountId = existingAccountId;
            this.chipKey = chipKey;
            this.kind = kind;
            this.providerLabel = providerLabel;
            this.institutionCode = institutionCode;
            this.colorToken = colorToken;
            this.iconToken = iconToken;
            this.editableName = editableName;
            this.name = name;
            this.balanceText = balanceText;
            this.archived = archived;
        }
    }

    private static final class QuickChipSpec {
        final String key;
        final String label;
        final String defaultName;
        final AccountKind kind;
        @Nullable final String providerLabel;
        @Nullable final String institutionCode;
        final String colorToken;
        final String iconToken;
        final boolean editableName;
        final boolean repeatable;

        QuickChipSpec(
                String key,
                String label,
                String defaultName,
                AccountKind kind,
                @Nullable String providerLabel,
                @Nullable String institutionCode,
                String colorToken,
                String iconToken,
                boolean editableName,
                boolean repeatable
        ) {
            this.key = key;
            this.label = label;
            this.defaultName = defaultName;
            this.kind = kind;
            this.providerLabel = providerLabel;
            this.institutionCode = institutionCode;
            this.colorToken = colorToken;
            this.iconToken = iconToken;
            this.editableName = editableName;
            this.repeatable = repeatable;
        }
    }

    private static final QuickChipSpec[] QUICK_CHIPS = {
            new QuickChipSpec("NAYAPAY", "+ NayaPay", "NayaPay", AccountKind.MOBILE_WALLET, "NayaPay", "NAYAPAY", "amber", "wallet", false, false),
            new QuickChipSpec("SADAPAY", "+ SadaPay", "SadaPay", AccountKind.MOBILE_WALLET, "SadaPay", "SADAPAY", "cyan", "wallet", false, false),
            new QuickChipSpec("EASYPAISA", "+ Easypaisa", "Easypaisa", AccountKind.EASYPAISA, null, "EASYPAISA", "teal", "phone_android", false, false),
            new QuickChipSpec("SAVINGS", "+ Savings", "Savings", AccountKind.SAVINGS, null, null, "emerald", "savings", false, false),
            new QuickChipSpec("CUSTOM", "+ Custom…", "", AccountKind.BANK, null, null, "indigo", "account_balance", true, true)
    };

    private SheetWelcomeSetupBinding binding;
    private final List<SetupRow> rows = new ArrayList<>();
    private final List<TextInputEditText> activeBalanceInputs = new ArrayList<>();
    private boolean initializedRows = false;
    private boolean isSaving = false;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null && savedInstanceState.getBoolean("initializedRows", false)) {
            initializedRows = true;
            ArrayList<Bundle> saved = savedInstanceState.getParcelableArrayList("setupRows");
            if (saved != null) {
                rows.clear();
                for (Bundle b : saved) {
                    AccountKind kind;
                    try {
                        kind = AccountKind.valueOf(b.getString("kind", AccountKind.CASH.name()));
                    } catch (IllegalArgumentException e) {
                        kind = AccountKind.OTHER;
                    }
                    rows.add(new SetupRow(
                            b.getString("existingAccountId"),
                            b.getString("chipKey"),
                            kind,
                            b.getString("providerLabel"),
                            b.getString("institutionCode"),
                            b.getString("colorToken", "cyan"),
                            b.getString("iconToken", "wallet"),
                            b.getBoolean("editableName", false),
                            b.getString("name", ""),
                            b.getString("balanceText", ""),
                            b.getBoolean("archived", false)
                    ));
                }
            }
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("initializedRows", initializedRows);
        ArrayList<Bundle> list = new ArrayList<>(rows.size());
        for (SetupRow r : rows) {
            Bundle b = new Bundle();
            b.putString("existingAccountId", r.existingAccountId);
            b.putString("chipKey", r.chipKey);
            b.putString("kind", r.kind.name());
            b.putString("providerLabel", r.providerLabel);
            b.putString("institutionCode", r.institutionCode);
            b.putString("colorToken", r.colorToken);
            b.putString("iconToken", r.iconToken);
            b.putBoolean("editableName", r.editableName);
            b.putString("name", r.name);
            b.putString("balanceText", r.balanceText);
            b.putBoolean("archived", r.archived);
            list.add(b);
        }
        outState.putParcelableArrayList("setupRows", list);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = SheetWelcomeSetupBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (host == null) {
            dismissAllowingStateLoss();
            return;
        }
        configureSheetKeyboard(binding.welcomeSetupScroll, null);

        binding.btnSetupSkip.setOnClickListener(v -> {
            if (isSaving) return;
            if (host != null) {
                host.getBridge().markOnboardingAutoPrompted();
            }
            hideKeyboard(getView());
            dismissAllowingStateLoss();
        });

        binding.btnSetupSave.setOnClickListener(v -> performSave());

        binding.btnSetupRestoreBackup.setOnClickListener(v -> {
            if (isSaving || host == null) return;
            NagareHost h = host;
            h.getBridge().markOnboardingAutoPrompted();
            hideKeyboard(getView());
            dismissAllowingStateLoss();
            h.openSettings();
        });

        if (initializedRows) {
            rebuildAllRows(null);
            rebuildQuickChips();
            updateTotalPreview();
        } else {
            host.getAccountsLive().observe(getViewLifecycleOwner(), accounts -> {
                if (initializedRows || accounts == null || accounts.isEmpty()) return;
                initializedRows = true;
                rows.clear();
                for (AccountWithBalanceRow acct : accounts) {
                    if (acct.isArchived()) continue;
                    AccountKind kind;
                    try {
                        kind = AccountKind.valueOf(acct.getKind());
                    } catch (IllegalArgumentException e) {
                        kind = AccountKind.OTHER;
                    }
                    boolean editableName = (kind == AccountKind.BANK || kind == AccountKind.OTHER);
                    String bal = acct.getBalancePaisa() == 0L
                            ? ""
                            : NagareUiUtils.formatPlainDecimal(acct.getBalancePaisa());
                    rows.add(new SetupRow(
                            acct.getId(),
                            null,
                            kind,
                            acct.getProviderLabel(),
                            acct.getInstitutionCode(),
                            acct.getColorToken() != null ? acct.getColorToken() : "cyan",
                            acct.getIconToken() != null ? acct.getIconToken() : "wallet",
                            editableName,
                            acct.getName(),
                            bal,
                            false
                    ));
                }
                rebuildAllRows(null);
                rebuildQuickChips();
                updateTotalPreview();
            });
        }
    }

    @Override
    public void onCancel(@NonNull DialogInterface dialog) {
        super.onCancel(dialog);
        if (host != null) {
            host.getBridge().markOnboardingAutoPrompted();
        }
    }

    private int activeRowCount() {
        int count = 0;
        for (SetupRow r : rows) {
            if (!r.archived) count++;
        }
        return count;
    }

    private void rebuildAllRows(@Nullable SetupRow focusRow) {
        if (binding == null) return;
        binding.layoutSetupWalletRows.removeAllViews();
        activeBalanceInputs.clear();

        LayoutInflater inflater = LayoutInflater.from(requireContext());
        boolean isDark = NagareUiUtils.isDarkTheme(requireContext());
        int activeTotal = activeRowCount();
        int activeIdx = 0;
        TextInputEditText targetToFocus = null;
        View rowViewToScroll = null;

        for (int i = 0; i < rows.size(); i++) {
            final SetupRow row = rows.get(i);
            if (row.archived) continue;

            View itemView = inflater.inflate(R.layout.item_setup_wallet_row, binding.layoutSetupWalletRows, false);
            View dot = itemView.findViewById(R.id.viewSetupDot);
            TextView tvName = itemView.findViewById(R.id.tvSetupRowName);
            TextInputLayout tilName = itemView.findViewById(R.id.tilSetupRowName);
            TextInputEditText etName = itemView.findViewById(R.id.etSetupRowName);
            TextInputEditText etBal = itemView.findViewById(R.id.etSetupRowBalance);
            ImageButton btnRemove = itemView.findViewById(R.id.btnSetupRowRemove);

            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(NagareUiUtils.tokenColor(row.colorToken, activeIdx, isDark));
            dot.setBackground(circle);

            if (row.editableName) {
                tvName.setVisibility(View.GONE);
                tilName.setVisibility(View.VISIBLE);
                tilName.setHint(row.kind == AccountKind.BANK ? "Bank name" : "Account name");
                etName.setText(row.name);
                etName.addTextChangedListener(new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                    @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                    @Override
                    public void afterTextChanged(Editable s) {
                        row.name = s != null ? s.toString() : "";
                        hideError();
                    }
                });
                registerDynamicEditText(etName);
            } else {
                tvName.setVisibility(View.VISIBLE);
                tilName.setVisibility(View.GONE);
                tvName.setText(row.name);
            }

            etBal.setKeyListener(NagareUiUtils.createDecimalKeyListener(row.kind == AccountKind.CARD));
            etBal.setText(row.balanceText);
            boolean isLast = (activeIdx == activeTotal - 1);
            etBal.setImeOptions(isLast ? EditorInfo.IME_ACTION_DONE : EditorInfo.IME_ACTION_NEXT);
            etBal.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    hideKeyboard(v);
                    return true;
                }
                return false;
            });
            etBal.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override
                public void afterTextChanged(Editable s) {
                    row.balanceText = s != null ? s.toString() : "";
                    hideError();
                    updateTotalPreview();
                }
            });
            registerDynamicEditText(etBal);
            activeBalanceInputs.add(etBal);

            boolean canRemove = activeTotal > 1;
            btnRemove.setEnabled(canRemove);
            btnRemove.setAlpha(canRemove ? 0.7f : 0.2f);
            btnRemove.setOnClickListener(v -> {
                if (activeRowCount() <= 1 || isSaving) return;
                if (row.existingAccountId != null) {
                    row.archived = true;
                    row.balanceText = "";
                } else {
                    rows.remove(row);
                }
                rebuildAllRows(null);
                rebuildQuickChips();
                updateTotalPreview();
            });

            binding.layoutSetupWalletRows.addView(itemView);
            if (row == focusRow) {
                targetToFocus = (row.editableName && row.name.trim().isEmpty()) ? etName : etBal;
                rowViewToScroll = itemView;
            }
            activeIdx++;
        }

        if (targetToFocus != null && rowViewToScroll != null) {
            final TextInputEditText focusTarget = targetToFocus;
            final View scrollTarget = rowViewToScroll;
            binding.welcomeSetupScroll.post(() -> {
                if (!isAdded() || binding == null) return;
                NagareUiUtils.showKeyboard(focusTarget);
                scrollViewIntoSight(binding.welcomeSetupScroll, scrollTarget);
            });
        }
    }

    private void rebuildQuickChips() {
        if (binding == null) return;
        binding.chipGroupAddWallets.removeAllViews();

        for (QuickChipSpec spec : QUICK_CHIPS) {
            if (!spec.repeatable && hasActiveChip(spec.key)) {
                continue;
            }
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), spec.label, false);
            chip.setCheckable(false);
            chip.setOnClickListener(v -> {
                if (isSaving) return;
                SetupRow added = new SetupRow(
                        null,
                        spec.key,
                        spec.kind,
                        spec.providerLabel,
                        spec.institutionCode,
                        spec.colorToken,
                        spec.iconToken,
                        spec.editableName,
                        spec.defaultName,
                        "",
                        false
                );
                rows.add(added);
                rebuildAllRows(added);
                rebuildQuickChips();
                updateTotalPreview();
            });
            binding.chipGroupAddWallets.addView(chip);
        }
    }

    private boolean hasActiveChip(@NonNull String chipKey) {
        for (SetupRow r : rows) {
            if (!r.archived && chipKey.equals(r.chipKey)) {
                return true;
            }
            // Also check seeded accounts by provider/kind
            if (!r.archived && "EASYPAISA".equals(chipKey) && r.kind == AccountKind.EASYPAISA) return true;
            if (!r.archived && "NAYAPAY".equals(chipKey) && "NayaPay".equalsIgnoreCase(r.name.trim())) return true;
            if (!r.archived && "SADAPAY".equals(chipKey) && "SadaPay".equalsIgnoreCase(r.name.trim())) return true;
            if (!r.archived && "SAVINGS".equals(chipKey) && r.kind == AccountKind.SAVINGS) return true;
        }
        return false;
    }

    private void updateTotalPreview() {
        if (binding == null || host == null) return;
        long totalPaisa = 0L;
        int active = 0;
        for (SetupRow r : rows) {
            if (r.archived) continue;
            active++;
            String raw = r.balanceText.trim();
            if (!raw.isEmpty()) {
                try {
                    totalPaisa += Money.Companion.parseUserInput(raw, "PKR").getAmountPaisa();
                } catch (Throwable ignored) {
                    // Wait until save or user finishes typing
                }
            }
        }
        binding.tvSetupTotalBalance.setText(
                NagareUiUtils.formatMoney(totalPaisa, host.currentPrefs(), false, false, false)
        );
        binding.tvSetupAccountCount.setText(active + (active == 1 ? " account" : " accounts"));
    }

    private void performSave() {
        if (isSaving || host == null) return;
        hideError();

        List<InitialAccountSetupItem> items = new ArrayList<>();
        long totalPaisa = 0L;
        int active = 0;

        for (SetupRow r : rows) {
            if (r.archived) {
                if (r.existingAccountId != null) {
                    items.add(new InitialAccountSetupItem(
                            r.existingAccountId,
                            r.name.trim().isEmpty() ? "Account" : r.name.trim(),
                            r.kind,
                            r.providerLabel,
                            r.institutionCode,
                            r.colorToken,
                            r.iconToken,
                            0L,
                            true
                    ));
                }
                continue;
            }
            active++;
            String trimmedName = r.name.trim();
            if (trimmedName.isEmpty()) {
                showError("Enter a name for each custom account (or tap × to remove it).");
                return;
            }
            long balPaisa = 0L;
            String raw = r.balanceText.trim();
            if (!raw.isEmpty()) {
                try {
                    balPaisa = Money.Companion.parseUserInput(raw, "PKR").getAmountPaisa();
                } catch (Throwable t) {
                    showError("Check the amount for " + trimmedName + " — try a number like 5000 or 0.47.");
                    return;
                }
            }
            totalPaisa += balPaisa;
            items.add(new InitialAccountSetupItem(
                    r.existingAccountId,
                    trimmedName,
                    r.kind,
                    r.providerLabel,
                    r.institutionCode,
                    r.colorToken,
                    r.iconToken,
                    balPaisa,
                    false
            ));
        }

        if (active == 0) {
            showError("Keep at least one account.");
            return;
        }

        isSaving = true;
        binding.btnSetupSave.setEnabled(false);
        binding.btnSetupSave.setText("Saving…");
        binding.btnSetupSkip.setEnabled(false);

        final long finalTotal = totalPaisa;
        host.getBridge().applyInitialSetup(
                items,
                u -> {
                    isSaving = false;
                    if (!isAdded() || host == null) return;
                    String msg = finalTotal != 0L
                            ? ("All set · Balance " + MoneyFormatter.INSTANCE.format(
                                    finalTotal, false, false, host.currentPrefs().getGroupingStyle(), "PKR"))
                            : "Accounts ready";
                    dismissWithMessage(msg);
                },
                err -> {
                    isSaving = false;
                    if (!isAdded() || binding == null) return;
                    binding.btnSetupSave.setEnabled(true);
                    binding.btnSetupSave.setText("Save & start");
                    binding.btnSetupSkip.setEnabled(true);
                    showError(err);
                }
        );
    }

    private void showError(@NonNull String msg) {
        if (binding == null) return;
        binding.tvSetupError.setText(msg);
        binding.tvSetupError.setVisibility(View.VISIBLE);
        scrollViewIntoSight(binding.welcomeSetupScroll, binding.tvSetupError);
    }

    private void hideError() {
        if (binding == null) return;
        binding.tvSetupError.setVisibility(View.GONE);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        activeBalanceInputs.clear();
        binding = null;
    }
}
