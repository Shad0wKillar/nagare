package pk.nagare.app.feature.vault;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;

import com.google.android.material.chip.Chip;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

import pk.nagare.app.BuildConfig;
import pk.nagare.app.R;
import pk.nagare.app.databinding.SheetAccountEditorBinding;
import pk.nagare.app.ui.BaseNagareBottomSheet;
import pk.nagare.app.ui.LedgerJumpRequest;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.database.dao.AccountWithBalanceRow;
import pk.nagare.core.model.AccountKind;
import pk.nagare.core.model.Money;
import pk.nagare.core.model.MoneyFormatter;

/**
 * Clean Material 3 bottom sheet for creating or editing/adjusting an account.
 * Supports arbitrary decimals (e.g. 0.47, .47, 14,850.50), NayaPay/SadaPay/custom providers,
 * SMS balance sync, and starting balance updates without dismissing on validation errors.
 */
public final class AccountEditorBottomSheet extends BaseNagareBottomSheet {

    private static final String ARG_ACCOUNT_ID = "account_id";

    private static final class Preset {
        final String key;
        final String label;
        final AccountKind kind;
        @Nullable final String providerLabel;
        @Nullable final String institutionCode;
        final String defaultColor;

        Preset(String key, String label, AccountKind kind, @Nullable String providerLabel, @Nullable String institutionCode, String defaultColor) {
            this.key = key;
            this.label = label;
            this.kind = kind;
            this.providerLabel = providerLabel;
            this.institutionCode = institutionCode;
            this.defaultColor = defaultColor;
        }
    }

    private static final Preset[] PRESETS = {
            new Preset("CASH", "Cash", AccountKind.CASH, null, null, "emerald"),
            new Preset("JAZZCASH", "JazzCash", AccountKind.JAZZCASH, null, "JAZZCASH", "coral"),
            new Preset("EASYPAISA", "Easypaisa", AccountKind.EASYPAISA, null, "EASYPAISA", "teal"),
            new Preset("NAYAPAY", "NayaPay", AccountKind.MOBILE_WALLET, "NayaPay", "NAYAPAY", "amber"),
            new Preset("SADAPAY", "SadaPay", AccountKind.MOBILE_WALLET, "SadaPay", "SADAPAY", "cyan"),
            new Preset("BANK", "Bank", AccountKind.BANK, null, null, "indigo"),
            new Preset("CARD", "Card", AccountKind.CARD, null, null, "violet"),
            new Preset("SAVINGS", "Savings", AccountKind.SAVINGS, null, null, "emerald"),
            new Preset("OTHER", "Other…", AccountKind.OTHER, null, null, "slate")
    };

    private static final String[] COLOR_TOKENS = {"emerald", "coral", "cyan", "amber", "violet", "indigo", "teal", "slate"};
    private static final String[] COLOR_LABELS = {"Emerald", "Coral", "Cyan", "Amber", "Violet", "Indigo", "Teal", "Slate"};

    public static AccountEditorBottomSheet newInstance(@Nullable AccountWithBalanceRow account) {
        AccountEditorBottomSheet sheet = new AccountEditorBottomSheet();
        Bundle args = new Bundle();
        if (account != null) {
            args.putString(ARG_ACCOUNT_ID, account.getId());
        }
        sheet.setArguments(args);
        return sheet;
    }

    private SheetAccountEditorBinding binding;
    @Nullable private String editingAccountId;
    @Nullable private AccountWithBalanceRow liveAccount;
    private int activeAccountCount = 0;

    private String selectedPresetKey = "CASH";
    @Nullable private String initialPresetKey = null;
    private String selectedColorToken = "emerald";
    private boolean userEditedName = false;
    private boolean userEditedBalance = false;
    private boolean moreExpanded = false;
    private boolean openingExpanded = false;
    private boolean initializedFromDb = false;
    private boolean isSaving = false;
    private boolean suppressNameWatch = false;
    private boolean suppressBalanceWatch = false;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getArguments() != null) {
            editingAccountId = getArguments().getString(ARG_ACCOUNT_ID);
        }
        if (savedInstanceState != null) {
            selectedPresetKey = savedInstanceState.getString("selectedPresetKey", "CASH");
            initialPresetKey = savedInstanceState.getString("initialPresetKey");
            selectedColorToken = savedInstanceState.getString("selectedColorToken", "emerald");
            userEditedName = savedInstanceState.getBoolean("userEditedName", false);
            userEditedBalance = savedInstanceState.getBoolean("userEditedBalance", false);
            moreExpanded = savedInstanceState.getBoolean("moreExpanded", false);
            openingExpanded = savedInstanceState.getBoolean("openingExpanded", false);
            initializedFromDb = savedInstanceState.getBoolean("initializedFromDb", false);
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("selectedPresetKey", selectedPresetKey);
        outState.putString("initialPresetKey", initialPresetKey);
        outState.putString("selectedColorToken", selectedColorToken);
        outState.putBoolean("userEditedName", userEditedName);
        outState.putBoolean("userEditedBalance", userEditedBalance);
        outState.putBoolean("moreExpanded", moreExpanded);
        outState.putBoolean("openingExpanded", openingExpanded);
        outState.putBoolean("initializedFromDb", initializedFromDb);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = SheetAccountEditorBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (host == null) {
            dismissAllowingStateLoss();
            return;
        }
        applySheetBottomInsets(binding.accountEditorContent, 24, null);

        // Allow typing/pasting decimals like 0.47, .47, 14,850.50, -500
        binding.etAccountBalance.setKeyListener(NagareUiUtils.createDecimalKeyListener(true));
        binding.etOpeningBalanceEdit.setKeyListener(NagareUiUtils.createDecimalKeyListener(true));

        boolean isEdit = editingAccountId != null;
        binding.tvAccountEditorTitle.setText(isEdit ? "Edit account" : "Add account");
        binding.tilAccountBalance.setHint(isEdit ? "Current balance" : "Starting balance");
        binding.btnAccountSave.setText(isEdit ? "Save changes" : "Add account");
        binding.btnToggleOpeningEdit.setVisibility(isEdit ? View.VISIBLE : View.GONE);
        binding.layoutAccountEditActions.setVisibility(isEdit ? View.VISIBLE : View.GONE);
        binding.etAccountBalance.setSelectAllOnFocus(isEdit);
        if (!BuildConfig.AUTO_CAPTURE_ENABLED) {
            binding.tilAccountLast4.setHint("Last 4 digits (optional)");
        }

        binding.etAccountName.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (!suppressNameWatch) {
                    userEditedName = s != null && s.toString().trim().length() > 0;
                }
                hideError();
            }
        });

        binding.etAccountBalance.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (!suppressBalanceWatch) {
                    userEditedBalance = true;
                }
                hideError();
                updateBalancePreview();
            }
        });

        binding.etOpeningBalanceEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                hideError();
                updateBalancePreview();
            }
        });

        binding.btnToggleAccountMore.setOnClickListener(v -> {
            moreExpanded = !moreExpanded;
            applyExpandableSections();
        });

        binding.btnToggleOpeningEdit.setOnClickListener(v -> {
            openingExpanded = !openingExpanded;
            applyExpandableSections();
            updateBalancePreview();
        });

        binding.btnAccountCancel.setOnClickListener(v -> dismissAllowingStateLoss());
        binding.btnAccountSave.setOnClickListener(v -> performSave());

        binding.btnAccountHistory.setOnClickListener(v -> {
            if (liveAccount == null || host == null) return;
            String acctId = liveAccount.getId();
            dismissAllowingStateLoss();
            host.navigateToLedger(
                    new LedgerJumpRequest(
                            System.nanoTime(),
                            acctId,
                            null,
                            null,
                            null,
                            null,
                            "All",
                            "All Time",
                            null,
                            null,
                            null,
                            true,
                            false
                    ),
                    false
            );
        });

        binding.btnAccountArchive.setOnClickListener(v -> confirmArchiveOrRestore());

        rebuildKindChips();
        rebuildColorChips();
        applyExpandableSections();
        updateBalancePreview();

        // Observe all accounts (including archived when editing) so we stay live without wiping user edits
        LiveData<List<AccountWithBalanceRow>> allAccountsLive = host.getBridge().observeAccountsWithBalances(true);
        allAccountsLive.observe(getViewLifecycleOwner(), list -> {
            List<AccountWithBalanceRow> safe = list != null ? list : Collections.emptyList();
            int active = 0;
            AccountWithBalanceRow found = null;
            for (AccountWithBalanceRow row : safe) {
                if (!row.isArchived()) active++;
                if (editingAccountId != null && editingAccountId.equals(row.getId())) {
                    found = row;
                }
            }
            activeAccountCount = active;
            if (editingAccountId != null) {
                if (found == null) {
                    dismissAllowingStateLoss();
                    return;
                }
                liveAccount = found;
                bindLiveAccount(found);
            }
        });
    }

    private void bindLiveAccount(@NonNull AccountWithBalanceRow acct) {
        if (!initializedFromDb) {
            initializedFromDb = true;
            initialPresetKey = detectPresetKey(acct);
            selectedPresetKey = initialPresetKey;
            selectedColorToken = acct.getColorToken() != null && !acct.getColorToken().isEmpty()
                    ? acct.getColorToken()
                    : "emerald";
            userEditedName = true;
            userEditedBalance = false;

            suppressNameWatch = true;
            binding.etAccountName.setText(acct.getName());
            suppressNameWatch = false;

            if ("OTHER".equals(selectedPresetKey) && acct.getProviderLabel() != null) {
                binding.etCustomProvider.setText(acct.getProviderLabel());
            }
            suppressBalanceWatch = true;
            binding.etAccountBalance.setText(NagareUiUtils.formatPlainDecimal(acct.getBalancePaisa()));
            suppressBalanceWatch = false;
            if (acct.getMaskedIdentifier() != null) {
                binding.etAccountLast4.setText(acct.getMaskedIdentifier());
            }
            rebuildKindChips();
            rebuildColorChips();
            applyExpandableSections();
        } else if (!userEditedBalance) {
            suppressBalanceWatch = true;
            binding.etAccountBalance.setText(NagareUiUtils.formatPlainDecimal(acct.getBalancePaisa()));
            suppressBalanceWatch = false;
        }
        updateBalancePreview();

        // Update SMS drift banner live
        if (acct.getDriftPaisa() != null && acct.getDriftPaisa() != 0L && acct.getLastBankReportedBalancePaisa() != null) {
            long smsBal = acct.getLastBankReportedBalancePaisa();
            String smsFormatted = MoneyFormatter.INSTANCE.format(
                    smsBal, false, true, host.currentPrefs().getGroupingStyle(), "PKR"
            );
            String driftFormatted = MoneyFormatter.INSTANCE.format(
                    Math.abs(acct.getDriftPaisa()), false, true, host.currentPrefs().getGroupingStyle(), "PKR"
            );
            binding.tvSmsDriftInfo.setText("Differs from SMS (" + smsFormatted + ") by " + driftFormatted);
            binding.cardSmsDrift.setVisibility(View.VISIBLE);
            binding.btnUseSmsBalance.setOnClickListener(v -> {
                if (binding.etOpeningBalanceEdit.getText() != null) {
                    binding.etOpeningBalanceEdit.setText("");
                }
                openingExpanded = false;
                applyExpandableSections();
                userEditedBalance = true;
                suppressBalanceWatch = true;
                binding.etAccountBalance.setText(NagareUiUtils.formatPlainDecimal(smsBal));
                suppressBalanceWatch = false;
                binding.etAccountBalance.setSelection(binding.etAccountBalance.getText() != null ? binding.etAccountBalance.getText().length() : 0);
                updateBalancePreview();
            });
        } else {
            binding.cardSmsDrift.setVisibility(View.GONE);
        }

        binding.btnAccountArchive.setText(acct.isArchived() ? "Restore account" : "Hide account");
    }

    @NonNull
    private String detectPresetKey(@NonNull AccountWithBalanceRow acct) {
        String label = acct.getProviderLabel();
        if (label != null) {
            if ("NayaPay".equalsIgnoreCase(label.trim())) return "NAYAPAY";
            if ("SadaPay".equalsIgnoreCase(label.trim())) return "SADAPAY";
        }
        String inst = acct.getInstitutionCode();
        boolean isWalletOrOther = AccountKind.MOBILE_WALLET.name().equals(acct.getKind())
                || AccountKind.OTHER.name().equals(acct.getKind());
        if (isWalletOrOther) {
            if ("NAYAPAY".equalsIgnoreCase(inst)) return "NAYAPAY";
            if ("SADAPAY".equalsIgnoreCase(inst)) return "SADAPAY";
        }
        for (Preset p : PRESETS) {
            if (p.kind.name().equals(acct.getKind()) && p.providerLabel == null) {
                return p.key;
            }
        }
        return "OTHER";
    }

    @NonNull
    private Preset currentPreset() {
        for (Preset p : PRESETS) {
            if (p.key.equals(selectedPresetKey)) return p;
        }
        return PRESETS[0];
    }

    private void rebuildKindChips() {
        binding.chipGroupAccountKind.removeAllViews();
        for (Preset p : PRESETS) {
            boolean checked = p.key.equals(selectedPresetKey);
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), p.label, checked);
            chip.setOnClickListener(v -> {
                selectedPresetKey = p.key;
                if (editingAccountId == null) {
                    selectedColorToken = p.defaultColor;
                    rebuildColorChips();
                    if (!userEditedName && !"OTHER".equals(p.key)) {
                        suppressNameWatch = true;
                        binding.etAccountName.setText(p.label);
                        suppressNameWatch = false;
                    }
                }
                applyExpandableSections();
                hideError();
            });
            binding.chipGroupAccountKind.addView(chip);
        }
    }

    private void rebuildColorChips() {
        binding.chipGroupAccountColor.removeAllViews();
        for (int i = 0; i < COLOR_TOKENS.length; i++) {
            String token = COLOR_TOKENS[i];
            String label = COLOR_LABELS[i];
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), label, token.equalsIgnoreCase(selectedColorToken));
            chip.setOnClickListener(v -> selectedColorToken = token);
            binding.chipGroupAccountColor.addView(chip);
        }
    }

    private void applyExpandableSections() {
        boolean isOther = "OTHER".equals(selectedPresetKey);
        binding.tilCustomProvider.setVisibility(isOther ? View.VISIBLE : View.GONE);

        binding.layoutAccountMore.setVisibility(moreExpanded ? View.VISIBLE : View.GONE);
        binding.btnToggleAccountMore.setText(moreExpanded ? "More options ▴" : "More options ▾");

        binding.layoutOpeningEditSection.setVisibility(openingExpanded ? View.VISIBLE : View.GONE);
        binding.btnToggleOpeningEdit.setText(openingExpanded ? "Change starting balance ▴" : "Change starting balance ▾");
    }

    private void updateBalancePreview() {
        if (binding == null || host == null) return;
        String raw = binding.etAccountBalance.getText() != null ? binding.etAccountBalance.getText().toString().trim() : "";
        boolean isEdit = editingAccountId != null;
        if (raw.isEmpty()) {
            binding.tvBalancePreview.setText(isEdit ? "Leave blank to keep current balance" : "Starting balance: Rs. 0");
            return;
        }
        try {
            long paisa = Money.Companion.parseUserInput(raw, "PKR").getAmountPaisa();
            String formatted = MoneyFormatter.INSTANCE.format(
                    paisa, false, true, host.currentPrefs().getGroupingStyle(), "PKR"
            );
            if (isEdit && liveAccount != null) {
                long diff = paisa - liveAccount.getBalancePaisa();
                if (diff == 0L) {
                    binding.tvBalancePreview.setText("Matches current balance (" + formatted + ")");
                } else {
                    String diffFmt = MoneyFormatter.INSTANCE.format(
                            diff, true, true, host.currentPrefs().getGroupingStyle(), "PKR"
                    );
                    binding.tvBalancePreview.setText("Will record a " + diffFmt + " balance fix to reach " + formatted);
                }
            } else {
                binding.tvBalancePreview.setText("Starting balance: " + formatted);
            }
        } catch (Throwable t) {
            binding.tvBalancePreview.setText("Enter an amount like 250 or 0.47");
        }
    }

    private void performSave() {
        if (isSaving || host == null) return;
        hideError();

        Preset preset = currentPreset();
        String customProvider = binding.etCustomProvider.getText() != null
                ? binding.etCustomProvider.getText().toString().trim()
                : "";
        String providerLabel = "OTHER".equals(preset.key)
                ? (customProvider.isEmpty() ? null : customProvider)
                : preset.providerLabel;

        String name = binding.etAccountName.getText() != null
                ? binding.etAccountName.getText().toString().trim()
                : "";
        if (name.isEmpty()) {
            if (providerLabel != null) {
                name = providerLabel;
            } else {
                showError("Enter an account name (for example, NayaPay or Cash).");
                binding.etAccountName.requestFocus();
                return;
            }
        }

        String last4Raw = binding.etAccountLast4.getText() != null
                ? binding.etAccountLast4.getText().toString().trim()
                : "";
        String last4 = last4Raw.isEmpty() ? null : last4Raw;

        String balRaw = binding.etAccountBalance.getText() != null
                ? binding.etAccountBalance.getText().toString().trim()
                : "";

        if (editingAccountId == null) {
            // ADD MODE
            long openingPaisa = 0L;
            if (!balRaw.isEmpty()) {
                try {
                    openingPaisa = Money.Companion.parseUserInput(balRaw, "PKR").getAmountPaisa();
                } catch (Throwable t) {
                    showError("Enter a valid starting balance like 250 or 0.47.");
                    binding.etAccountBalance.requestFocus();
                    return;
                }
            }
            // PostingEngine negates LIABILITY (Card) opening balances; UI uses negative for owed card balances
            long repoOpeningPaisa = (preset.kind == AccountKind.CARD) ? -openingPaisa : openingPaisa;
            isSaving = true;
            binding.btnAccountSave.setEnabled(false);
            final String finalName = name;
            host.getBridge().createAccountFull(
                    finalName,
                    preset.kind,
                    providerLabel,
                    repoOpeningPaisa,
                    preset.institutionCode,
                    last4,
                    selectedColorToken,
                    id -> {
                        isSaving = false;
                        if (!isAdded() || host == null) return;
                        host.showMessage("Added " + finalName);
                        dismissAllowingStateLoss();
                    },
                    err -> {
                        isSaving = false;
                        if (!isAdded() || binding == null) return;
                        binding.btnAccountSave.setEnabled(true);
                        showError(err);
                    }
            );
        } else {
            // EDIT MODE
            if (liveAccount == null) return;
            boolean presetUnchanged = selectedPresetKey.equals(initialPresetKey);
            AccountKind resolvedKind = presetUnchanged
                    ? AccountKind.valueOf(liveAccount.getKind())
                    : preset.kind;
            String resolvedProviderLabel = presetUnchanged && !"OTHER".equals(selectedPresetKey)
                    ? liveAccount.getProviderLabel()
                    : providerLabel;
            String resolvedInstitutionCode = presetUnchanged
                    ? liveAccount.getInstitutionCode()
                    : preset.institutionCode;

            Long targetCurrentPaisa = null;
            Long newOpeningPaisa = null;

            String openingEditRaw = openingExpanded && binding.etOpeningBalanceEdit.getText() != null
                    ? binding.etOpeningBalanceEdit.getText().toString().trim()
                    : "";
            if (!openingEditRaw.isEmpty()) {
                try {
                    newOpeningPaisa = Money.Companion.parseUserInput(openingEditRaw, "PKR").getAmountPaisa();
                } catch (Throwable t) {
                    showError("Enter a valid starting balance like 250 or 0.47.");
                    binding.etOpeningBalanceEdit.requestFocus();
                    return;
                }
            }
            if (userEditedBalance && !balRaw.isEmpty()) {
                try {
                    long parsed = Money.Companion.parseUserInput(balRaw, "PKR").getAmountPaisa();
                    if (parsed != liveAccount.getBalancePaisa()) {
                        targetCurrentPaisa = parsed;
                    }
                } catch (Throwable t) {
                    showError("Enter a valid balance like 250 or 0.47.");
                    binding.etAccountBalance.requestFocus();
                    return;
                }
            }
            if (newOpeningPaisa != null && targetCurrentPaisa != null) {
                showError("Update either current balance or starting balance, not both.");
                return;
            }
            Long repoNewOpening = (newOpeningPaisa != null && resolvedKind == AccountKind.CARD)
                    ? -newOpeningPaisa
                    : newOpeningPaisa;

            isSaving = true;
            binding.btnAccountSave.setEnabled(false);
            final String finalName = name;
            host.getBridge().updateAccountFull(
                    liveAccount.getId(),
                    finalName,
                    resolvedKind,
                    resolvedProviderLabel,
                    resolvedInstitutionCode,
                    last4,
                    selectedColorToken,
                    targetCurrentPaisa,
                    repoNewOpening,
                    u -> {
                        isSaving = false;
                        if (!isAdded() || host == null) return;
                        host.showMessage("Saved " + finalName);
                        dismissAllowingStateLoss();
                    },
                    err -> {
                        isSaving = false;
                        if (!isAdded() || binding == null) return;
                        binding.btnAccountSave.setEnabled(true);
                        showError(err);
                    }
            );
        }
    }

    private void confirmArchiveOrRestore() {
        if (liveAccount == null || host == null) return;
        AccountWithBalanceRow acct = liveAccount;
        if (acct.isArchived()) {
            host.getBridge().setAccountArchived(
                    acct.getId(),
                    false,
                    u -> {
                        if (!isAdded() || host == null) return;
                        host.showMessage("Restored " + acct.getName());
                        dismissAllowingStateLoss();
                    },
                    this::showError
            );
            return;
        }
        if (activeAccountCount <= 1) {
            showError("You need at least one active account.");
            return;
        }
        String msg = acct.getBalancePaisa() != 0L
                ? "This account still has a balance of " + MoneyFormatter.INSTANCE.format(
                        acct.getBalancePaisa(), false, true, host.currentPrefs().getGroupingStyle(), "PKR"
                ) + ". Hide it anyway? You can bring it back anytime."
                : "Hide this account? Your past entries stay safe and you can bring it back anytime.";
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle("Hide " + acct.getName() + "?")
                .setMessage(msg)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Hide account", (d, w) -> host.getBridge().setAccountArchived(
                        acct.getId(),
                        true,
                        u -> {
                            if (!isAdded() || host == null) return;
                            final String id = acct.getId();
                            final String label = acct.getName();
                            dismissAllowingStateLoss();
                            host.showUndoMessage(
                                    "Hid " + label,
                                    () -> host.getBridge().setAccountArchived(id, false, r -> {}, host::showMessage)
                            );
                        },
                        this::showError
                ))
                .show();
    }

    private void showError(@NonNull String msg) {
        if (binding == null) return;
        binding.tvAccountError.setText(msg);
        binding.tvAccountError.setVisibility(View.VISIBLE);
    }

    private void hideError() {
        if (binding == null) return;
        binding.tvAccountError.setVisibility(View.GONE);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
