package pk.nagare.app.feature.vault;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.chip.Chip;
import com.google.android.material.datepicker.MaterialDatePicker;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import pk.nagare.app.R;
import pk.nagare.app.bridge.NagareBridge;
import pk.nagare.app.data.UserPreferences;
import pk.nagare.app.databinding.SheetIouPaymentBinding;
import pk.nagare.app.ui.BaseNagareBottomSheet;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.database.dao.AccountWithBalanceRow;
import pk.nagare.core.database.dao.OpenIouRow;
import pk.nagare.core.database.dao.PersonBalanceRow;
import pk.nagare.core.database.entity.CategoryEntity;
import pk.nagare.core.database.entity.IouInstallmentEntity;
import pk.nagare.core.model.InstallmentPlanSummary;
import pk.nagare.core.model.InstallmentScheduleCalculator;
import pk.nagare.core.model.KarachiCalendar;
import pk.nagare.core.model.Money;
import pk.nagare.core.model.PlannedInstallment;
import pk.nagare.core.model.TransactionType;

/**
 * Dedicated bottom sheet for recording partial, installment, full, or bill-offset loan payments.
 * Handles async target/installment loading cleanly, respects privacy masking everywhere,
 * and validates live without dismissing on error.
 */
public final class RecordIouPaymentBottomSheet extends BaseNagareBottomSheet {

    private static final String ARG_PERSON_ID = "person_id";
    private static final String ARG_TARGET_ORIGIN_ID = "target_origin_id";
    private static final String TAG_PICK_DATE = "iou_pay_date";

    public static RecordIouPaymentBottomSheet newInstance(@NonNull String personId, @Nullable String targetOriginId) {
        RecordIouPaymentBottomSheet sheet = new RecordIouPaymentBottomSheet();
        Bundle args = new Bundle();
        args.putString(ARG_PERSON_ID, personId);
        if (targetOriginId != null) {
            args.putString(ARG_TARGET_ORIGIN_ID, targetOriginId);
        }
        sheet.setArguments(args);
        return sheet;
    }

    private SheetIouPaymentBinding binding;
    @Nullable private String personId;
    @Nullable private String selectedTargetOriginId;
    private boolean receivingRepayment = true;
    private boolean offsetWithExpense = false;
    private boolean feeVisible = false;
    @Nullable private String selectedAccountId = null;
    @Nullable private String selectedCategoryId = null;
    private long occurredEpochMs = System.currentTimeMillis();
    private boolean customDateChosen = false;
    private boolean directionInitialized = false;
    private boolean userEditedAmount = false;
    private boolean openIousLoaded = false;
    private boolean installmentsLoaded = false;
    private boolean suppressAmountWatch = false;
    private boolean isSaving = false;
    private String activeCommandId = NagareBridge.nextUlid();

    @Nullable private PersonBalanceRow balanceRow;
    private List<OpenIouRow> allOpenIous = Collections.emptyList();
    private List<IouInstallmentEntity> allInstallments = Collections.emptyList();
    private List<AccountWithBalanceRow> accounts = Collections.emptyList();
    private List<CategoryEntity> categories = Collections.emptyList();

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getArguments() != null) {
            personId = getArguments().getString(ARG_PERSON_ID);
            selectedTargetOriginId = getArguments().getString(ARG_TARGET_ORIGIN_ID);
        }
        if (savedInstanceState != null) {
            selectedTargetOriginId = savedInstanceState.getString("selectedTargetOriginId");
            receivingRepayment = savedInstanceState.getBoolean("receivingRepayment", true);
            offsetWithExpense = savedInstanceState.getBoolean("offsetWithExpense", false);
            feeVisible = savedInstanceState.getBoolean("feeVisible", false);
            selectedAccountId = savedInstanceState.getString("selectedAccountId");
            selectedCategoryId = savedInstanceState.getString("selectedCategoryId");
            occurredEpochMs = savedInstanceState.getLong("occurredEpochMs", System.currentTimeMillis());
            customDateChosen = savedInstanceState.getBoolean("customDateChosen", false);
            directionInitialized = savedInstanceState.getBoolean("directionInitialized", false);
            userEditedAmount = savedInstanceState.getBoolean("userEditedAmount", false);
            activeCommandId = savedInstanceState.getString("activeCommandId", NagareBridge.nextUlid());
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("selectedTargetOriginId", selectedTargetOriginId);
        outState.putBoolean("receivingRepayment", receivingRepayment);
        outState.putBoolean("offsetWithExpense", offsetWithExpense);
        outState.putBoolean("feeVisible", feeVisible);
        outState.putString("selectedAccountId", selectedAccountId);
        outState.putString("selectedCategoryId", selectedCategoryId);
        outState.putLong("occurredEpochMs", occurredEpochMs);
        outState.putBoolean("customDateChosen", customDateChosen);
        outState.putBoolean("directionInitialized", directionInitialized);
        outState.putBoolean("userEditedAmount", userEditedAmount);
        outState.putString("activeCommandId", activeCommandId);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = SheetIouPaymentBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (host == null || personId == null) {
            dismissAllowingStateLoss();
            return;
        }
        configureSheetKeyboard(binding.iouPaymentScroll, null);

        MaterialDatePicker<Long> existingPicker = (MaterialDatePicker<Long>) getChildFragmentManager().findFragmentByTag(TAG_PICK_DATE);
        if (existingPicker != null) {
            existingPicker.clearOnPositiveButtonClickListeners();
            existingPicker.addOnPositiveButtonClickListener(this::onDatePicked);
        }

        binding.etIouPayAmount.setKeyListener(NagareUiUtils.createDecimalKeyListener(false));
        binding.etIouPayFee.setKeyListener(NagareUiUtils.createDecimalKeyListener(false));

        // Sync toggles to restored state BEFORE attaching listeners
        binding.toggleIouPayDir.check(receivingRepayment ? R.id.btnIouPayReceive : R.id.btnIouPaySend);
        binding.toggleIouPayMethod.check(offsetWithExpense ? R.id.btnMethodExpense : R.id.btnMethodAccount);

        binding.toggleIouPayDir.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            boolean nextRec = (id == R.id.btnIouPayReceive);
            if (nextRec != receivingRepayment) {
                receivingRepayment = nextRec;
                selectedTargetOriginId = null;
                userEditedAmount = false;
                activeCommandId = NagareBridge.nextUlid();
                if (!receivingRepayment && offsetWithExpense) {
                    offsetWithExpense = false;
                    binding.toggleIouPayMethod.check(R.id.btnMethodAccount);
                }
                updateHeaderSubtitle();
                rebuildTargetChips();
                prefillSuggestedAmountIfAllowed();
                updateVisibilityAndPreview();
            }
        });

        binding.toggleIouPayMethod.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            offsetWithExpense = (id == R.id.btnMethodExpense);
            updateVisibilityAndPreview();
        });

        binding.etIouPayAmount.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (!suppressAmountWatch) {
                    userEditedAmount = true;
                }
                hideError();
                updateImpactPreview();
            }
        });

        binding.etIouPayFee.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) { hideError(); }
        });

        binding.chipIouPayDate.setOnClickListener(v -> openDatePicker());
        binding.chipIouPayFee.setOnClickListener(v -> {
            feeVisible = !feeVisible;
            if (!feeVisible && binding.etIouPayFee.getText() != null) binding.etIouPayFee.setText("");
            updateVisibilityAndPreview();
            if (feeVisible) {
                NagareUiUtils.showKeyboard(binding.etIouPayFee);
                scrollViewIntoSight(binding.iouPaymentScroll, binding.tilIouPayFee);
            }
        });

        binding.btnIouPayCancel.setOnClickListener(v -> {
            hideKeyboard(getView());
            dismissAllowingStateLoss();
        });
        binding.btnIouPaySave.setOnClickListener(v -> performSave());

        host.getPeopleBalancesLive().observe(getViewLifecycleOwner(), list -> {
            if (list == null) return;
            for (PersonBalanceRow r : list) {
                if (personId.equals(r.getId())) {
                    balanceRow = r;
                    syncInitialDirectionAndHeader();
                    rebuildTargetChips();
                    prefillSuggestedAmountIfAllowed();
                    updateVisibilityAndPreview();
                    break;
                }
            }
        });

        host.getBridge().observeOpenIousWithRemaining(personId).observe(getViewLifecycleOwner(), list -> {
            allOpenIous = list != null ? list : Collections.emptyList();
            openIousLoaded = true;
            syncInitialDirectionAndHeader();
            // Clear stale target if settled/deleted concurrently
            if (selectedTargetOriginId != null && selectedTargetRow() == null) {
                selectedTargetOriginId = null;
            }
            rebuildTargetChips();
            prefillSuggestedAmountIfAllowed();
            updateVisibilityAndPreview();
        });

        host.getBridge().observeInstallmentsForPerson(personId).observe(getViewLifecycleOwner(), list -> {
            allInstallments = list != null ? list : Collections.emptyList();
            installmentsLoaded = true;
            rebuildQuickAmountChips();
            prefillSuggestedAmountIfAllowed();
            updateImpactPreview();
        });

        host.getAccountsLive().observe(getViewLifecycleOwner(), list -> {
            accounts = list != null ? list : Collections.emptyList();
            rebuildAccountChips();
        });

        host.getCategoriesLive().observe(getViewLifecycleOwner(), list -> {
            categories = list != null ? list : Collections.emptyList();
            rebuildCategoryChips();
        });

        host.getPrefsLive().observe(getViewLifecycleOwner(), p -> refreshFormattedUi());
        host.getPrivacyMaskedLive().observe(getViewLifecycleOwner(), m -> refreshFormattedUi());

        updateDateChip();
        updateVisibilityAndPreview();
    }

    private void refreshFormattedUi() {
        updateHeaderSubtitle();
        rebuildTargetChips();
        rebuildQuickAmountChips();
        updateImpactPreview();
    }

    private void syncInitialDirectionAndHeader() {
        if (binding == null || host == null) return;
        String name = balanceRow != null ? balanceRow.getDisplayName() : "Person";
        binding.tvIouPayTitle.setText("Payment with " + name);

        long rec = balanceRow != null ? balanceRow.getReceivablePaisa() : 0L;
        long pay = balanceRow != null ? balanceRow.getPayablePaisa() : 0L;

        if (!directionInitialized) {
            if (selectedTargetOriginId != null) {
                // Wait for openIousLoaded so targeted payable IOUs are never locked into receive mode
                if (openIousLoaded) {
                    boolean matched = false;
                    for (OpenIouRow r : allOpenIous) {
                        if (selectedTargetOriginId.equals(r.getOriginTransactionId())) {
                            receivingRepayment = TransactionType.IOU_GIVEN.name().equals(r.getType());
                            directionInitialized = true;
                            matched = true;
                            break;
                        }
                    }
                    if (!matched) {
                        selectedTargetOriginId = null;
                    }
                }
            }
            if (!directionInitialized && selectedTargetOriginId == null && balanceRow != null) {
                if (rec > 0L && pay == 0L) {
                    receivingRepayment = true;
                    directionInitialized = true;
                } else if (pay > 0L && rec == 0L) {
                    receivingRepayment = false;
                    directionInitialized = true;
                } else if (rec > 0L) {
                    receivingRepayment = true;
                    directionInitialized = true;
                }
            }
        }

        boolean bothOpen = rec > 0L && pay > 0L;
        binding.toggleIouPayDir.setVisibility(bothOpen ? View.VISIBLE : View.GONE);
        binding.toggleIouPayDir.check(receivingRepayment ? R.id.btnIouPayReceive : R.id.btnIouPaySend);
        updateHeaderSubtitle();
    }

    private void updateHeaderSubtitle() {
        if (binding == null || host == null) return;
        String name = balanceRow != null ? balanceRow.getDisplayName() : "Person";
        long rec = balanceRow != null ? balanceRow.getReceivablePaisa() : 0L;
        long pay = balanceRow != null ? balanceRow.getPayablePaisa() : 0L;
        long held = balanceRow != null ? balanceRow.getHeldForBillsPaisa() : 0L;
        UserPreferences prefs = host.currentPrefs();
        boolean masked = host.isPrivacyMasked();

        if (rec <= 0L && pay <= 0L) {
            if (held > 0L) {
                binding.tvIouPaySubtitle.setText("Nothing owed · Holding " + NagareUiUtils.formatMoney(held, prefs, masked, false, false) + " for bills");
            } else {
                binding.tvIouPaySubtitle.setText("Nothing to settle with " + name);
            }
            return;
        }
        String base = receivingRepayment
                ? (name + " owes you " + NagareUiUtils.formatMoney(rec, prefs, masked, false, false))
                : ("You owe " + name + " " + NagareUiUtils.formatMoney(pay, prefs, masked, false, false));
        if (rec > 0L && pay > 0L) {
            binding.tvIouPaySubtitle.setText(base + " · You can also cancel out opposing amounts from their profile");
        } else {
            binding.tvIouPaySubtitle.setText(base);
        }
    }

    @NonNull
    private List<OpenIouRow> matchingOpenIous() {
        String wanted = receivingRepayment ? TransactionType.IOU_GIVEN.name() : TransactionType.IOU_RECEIVED.name();
        List<OpenIouRow> out = new ArrayList<>();
        for (OpenIouRow r : allOpenIous) {
            if (wanted.equals(r.getType())) out.add(r);
        }
        return out;
    }

    @Nullable
    private OpenIouRow selectedTargetRow() {
        if (selectedTargetOriginId == null) return null;
        for (OpenIouRow r : matchingOpenIous()) {
            if (selectedTargetOriginId.equals(r.getOriginTransactionId())) return r;
        }
        return null;
    }

    @Nullable
    private InstallmentPlanSummary planSummaryFor(@Nullable OpenIouRow target) {
        if (target == null) return null;
        List<PlannedInstallment> planned = new ArrayList<>();
        for (IouInstallmentEntity e : allInstallments) {
            if (target.getOriginTransactionId().equals(e.getOriginTransactionId())) {
                planned.add(new PlannedInstallment(e.getInstallmentNo(), e.getDueEpochDay(), e.getPrincipalPaisa(), e.getNotes()));
            }
        }
        if (planned.isEmpty()) return null;
        long allocated = Math.max(0L, target.getSettledPaisa());
        return InstallmentScheduleCalculator.INSTANCE.computeProgress(planned, allocated);
    }

    private long currentMaxPaisa() {
        OpenIouRow target = selectedTargetRow();
        if (target != null) return target.getRemainingPaisa();
        if (balanceRow != null) {
            return receivingRepayment ? balanceRow.getReceivablePaisa() : balanceRow.getPayablePaisa();
        }
        long sum = 0L;
        for (OpenIouRow r : matchingOpenIous()) sum += r.getRemainingPaisa();
        return sum;
    }

    private void prefillSuggestedAmountIfAllowed() {
        if (binding == null || host == null) return;
        if (userEditedAmount || !openIousLoaded || !installmentsLoaded) return;
        if (host.isPrivacyMasked()) return; // Do not expose raw balance in editable field while privacy is active
        prefillSuggestedAmountNow();
    }

    private void prefillSuggestedAmountNow() {
        if (binding == null) return;
        OpenIouRow target = selectedTargetRow();
        if (target == null && matchingOpenIous().size() == 1) {
            target = matchingOpenIous().get(0);
        }
        InstallmentPlanSummary summary = planSummaryFor(target);
        long max = currentMaxPaisa();
        long suggested = (summary != null && summary.getNextRemainingPaisa() > 0L)
                ? Math.min(summary.getNextRemainingPaisa(), max)
                : max;
        if (suggested > 0L) {
            suppressAmountWatch = true;
            binding.etIouPayAmount.setText(NagareUiUtils.formatPlainDecimal(suggested));
            suppressAmountWatch = false;
        }
    }

    private void setAmountFromQuickChip(long paisa) {
        if (binding == null) return;
        userEditedAmount = true;
        suppressAmountWatch = true;
        binding.etIouPayAmount.setText(NagareUiUtils.formatPlainDecimal(paisa));
        suppressAmountWatch = false;
        updateImpactPreview();
    }

    private void rebuildTargetChips() {
        if (binding == null || host == null) return;
        List<OpenIouRow> list = matchingOpenIous();
        if (list.size() <= 1 && selectedTargetOriginId == null) {
            binding.layoutIouTarget.setVisibility(View.GONE);
            rebuildQuickAmountChips();
            return;
        }
        binding.layoutIouTarget.setVisibility(list.isEmpty() ? View.GONE : View.VISIBLE);
        binding.chipGroupIouTarget.removeAllViews();

        Chip autoChip = NagareUiUtils.createFilterChip(requireContext(), "Oldest first", selectedTargetOriginId == null);
        autoChip.setOnClickListener(v -> {
            if (selectedTargetOriginId == null) return;
            selectedTargetOriginId = null;
            userEditedAmount = false;
            prefillSuggestedAmountIfAllowed();
            rebuildQuickAmountChips();
            updateImpactPreview();
        });
        binding.chipGroupIouTarget.addView(autoChip);

        for (OpenIouRow r : list) {
            String base = r.getNote() != null && !r.getNote().trim().isEmpty()
                    ? r.getNote().trim()
                    : NagareUiUtils.formatEpochDay(KarachiCalendar.INSTANCE.localDate(r.getOccurredAtEpochMs()).toEpochDay());
            String rem = NagareUiUtils.formatMoney(r.getRemainingPaisa(), host.currentPrefs(), host.isPrivacyMasked(), true, false);
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), base + " (" + rem + ")", r.getOriginTransactionId().equals(selectedTargetOriginId));
            chip.setOnClickListener(v -> {
                if (r.getOriginTransactionId().equals(selectedTargetOriginId)) return;
                selectedTargetOriginId = r.getOriginTransactionId();
                userEditedAmount = false;
                prefillSuggestedAmountIfAllowed();
                rebuildQuickAmountChips();
                updateImpactPreview();
            });
            binding.chipGroupIouTarget.addView(chip);
        }
        rebuildQuickAmountChips();
    }

    private void rebuildQuickAmountChips() {
        if (binding == null || host == null) return;
        binding.chipGroupQuickAmounts.removeAllViews();
        long max = currentMaxPaisa();
        if (max <= 0L) return;

        OpenIouRow target = selectedTargetRow();
        if (target == null && matchingOpenIous().size() == 1) {
            target = matchingOpenIous().get(0);
        }
        InstallmentPlanSummary summary = planSummaryFor(target);
        if (summary != null && summary.getNextInstallmentNo() != null && summary.getNextRemainingPaisa() > 0L) {
            long next = Math.min(summary.getNextRemainingPaisa(), max);
            String label = "Payment " + summary.getNextInstallmentNo() + " (" + NagareUiUtils.formatMoney(next, host.currentPrefs(), host.isPrivacyMasked(), false, false) + ")";
            Chip c = NagareUiUtils.createFilterChip(requireContext(), label, false);
            c.setCheckable(false);
            c.setOnClickListener(v -> setAmountFromQuickChip(next));
            binding.chipGroupQuickAmounts.addView(c);
        }

        if (max >= 200L) {
            long half = max / 2L;
            Chip cHalf = NagareUiUtils.createFilterChip(requireContext(), "Half", false);
            cHalf.setCheckable(false);
            cHalf.setOnClickListener(v -> setAmountFromQuickChip(half));
            binding.chipGroupQuickAmounts.addView(cHalf);
        }

        Chip cFull = NagareUiUtils.createFilterChip(
                requireContext(),
                "Full (" + NagareUiUtils.formatMoney(max, host.currentPrefs(), host.isPrivacyMasked(), false, false) + ")",
                false
        );
        cFull.setCheckable(false);
        cFull.setOnClickListener(v -> setAmountFromQuickChip(max));
        binding.chipGroupQuickAmounts.addView(cFull);
    }

    private void rebuildAccountChips() {
        if (binding == null) return;
        binding.chipGroupIouPayAccount.removeAllViews();
        if (accounts.isEmpty()) return;
        boolean found = false;
        for (AccountWithBalanceRow a : accounts) {
            if (a.getId().equals(selectedAccountId)) { found = true; break; }
        }
        if (!found) selectedAccountId = accounts.get(0).getId();
        for (AccountWithBalanceRow a : accounts) {
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), a.getName(), a.getId().equals(selectedAccountId));
            chip.setOnClickListener(v -> selectedAccountId = a.getId());
            binding.chipGroupIouPayAccount.addView(chip);
        }
    }

    private void rebuildCategoryChips() {
        if (binding == null) return;
        binding.chipGroupIouPayCategory.removeAllViews();
        boolean valid = false;
        for (CategoryEntity c : categories) {
            if ("EXPENSE".equals(c.getKind()) && c.getId().equals(selectedCategoryId)) {
                valid = true;
                break;
            }
        }
        if (!valid) selectedCategoryId = null;

        for (CategoryEntity c : categories) {
            if (!"EXPENSE".equals(c.getKind())) continue;
            if (selectedCategoryId == null) selectedCategoryId = c.getId();
            Chip chip = NagareUiUtils.createFilterChip(requireContext(), c.getName(), c.getId().equals(selectedCategoryId));
            chip.setOnClickListener(v -> selectedCategoryId = c.getId());
            binding.chipGroupIouPayCategory.addView(chip);
        }
    }

    private void updateVisibilityAndPreview() {
        if (binding == null) return;
        binding.layoutIouPayMethod.setVisibility(receivingRepayment ? View.VISIBLE : View.GONE);
        boolean isExpenseOffset = receivingRepayment && offsetWithExpense;
        binding.layoutIouPayAccount.setVisibility(isExpenseOffset ? View.GONE : View.VISIBLE);
        binding.layoutIouPayCategory.setVisibility(isExpenseOffset ? View.VISIBLE : View.GONE);
        binding.tvIouPayAccountLabel.setText(receivingRepayment ? "RECEIVED INTO" : "PAID FROM");

        boolean allowFee = !receivingRepayment && !isExpenseOffset;
        binding.chipIouPayFee.setVisibility(allowFee ? View.VISIBLE : View.GONE);
        binding.tilIouPayFee.setVisibility(allowFee && feeVisible ? View.VISIBLE : View.GONE);
        binding.chipIouPayFee.setText(feeVisible ? "Hide fee" : "+ Fee");
        if (!allowFee && binding.etIouPayFee.getText() != null) {
            binding.etIouPayFee.setText("");
            feeVisible = false;
        }
        updateImpactPreview();
    }

    private void updateImpactPreview() {
        if (binding == null || host == null) return;
        long max = currentMaxPaisa();
        String name = balanceRow != null ? balanceRow.getDisplayName() : "them";
        if (max <= 0L) {
            binding.etIouPayAmount.setEnabled(false);
            binding.btnIouPaySave.setEnabled(false);
            binding.btnIouPaySave.setText("Save payment");
            binding.tvIouPayImpact.setText("Nothing open to settle with " + name);
            return;
        }
        binding.etIouPayAmount.setEnabled(true);
        binding.btnIouPaySave.setEnabled(!isSaving);

        String raw = binding.etIouPayAmount.getText() != null ? binding.etIouPayAmount.getText().toString().trim() : "";
        if (raw.isEmpty()) {
            binding.tvIouPayImpact.setText("Enter an amount up to " + NagareUiUtils.formatMoney(max, host.currentPrefs(), host.isPrivacyMasked(), false, false));
            binding.btnIouPaySave.setText(receivingRepayment ? ("Receive from " + name) : ("Pay " + name));
            return;
        }
        try {
            long amt = Money.Companion.parseUserInput(raw, "PKR").getAmountPaisa();
            if (amt <= 0L) {
                binding.tvIouPayImpact.setText("Enter an amount greater than 0");
                binding.btnIouPaySave.setText("Save payment");
                return;
            }
            if (amt > max) {
                binding.tvIouPayImpact.setText("Exceeds remaining balance of " + NagareUiUtils.formatMoney(max, host.currentPrefs(), host.isPrivacyMasked(), false, false));
                binding.btnIouPaySave.setText("Save payment");
                return;
            }
            long left = max - amt;
            String amtFmt = NagareUiUtils.formatMoney(amt, host.currentPrefs(), host.isPrivacyMasked(), false, false);
            binding.btnIouPaySave.setText((receivingRepayment ? "Receive " : "Pay ") + amtFmt);
            if (left == 0L) {
                binding.tvIouPayImpact.setText("Settles this balance in full");
            } else {
                binding.tvIouPayImpact.setText("Leaves " + NagareUiUtils.formatMoney(left, host.currentPrefs(), host.isPrivacyMasked(), false, false) + " remaining");
            }
        } catch (Throwable t) {
            binding.tvIouPayImpact.setText("Enter an amount like 500 or 0.47");
            binding.btnIouPaySave.setText("Save payment");
        }
    }

    private void openDatePicker() {
        if (getChildFragmentManager().findFragmentByTag(TAG_PICK_DATE) != null) return;
        LocalDate cur = KarachiCalendar.INSTANCE.localDate(occurredEpochMs);
        MaterialDatePicker<Long> picker = MaterialDatePicker.Builder.datePicker()
                .setTitleText("Payment date")
                .setSelection(cur.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
                .build();
        picker.addOnPositiveButtonClickListener(this::onDatePicked);
        picker.show(getChildFragmentManager(), TAG_PICK_DATE);
    }

    private void onDatePicked(Long utcMillis) {
        if (utcMillis == null) return;
        LocalDate picked = Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate();
        LocalTime nowTime = ZonedDateTime.now(KarachiCalendar.INSTANCE.getZONE()).toLocalTime();
        occurredEpochMs = picked.atTime(nowTime).atZone(KarachiCalendar.INSTANCE.getZONE()).toInstant().toEpochMilli();
        customDateChosen = !picked.equals(LocalDate.now(KarachiCalendar.INSTANCE.getZONE()));
        updateDateChip();
    }

    private void updateDateChip() {
        if (binding == null) return;
        LocalDate d = KarachiCalendar.INSTANCE.localDate(occurredEpochMs);
        LocalDate today = LocalDate.now(KarachiCalendar.INSTANCE.getZONE());
        if (d.equals(today)) binding.chipIouPayDate.setText("Today");
        else if (d.equals(today.minusDays(1))) binding.chipIouPayDate.setText("Yesterday");
        else binding.chipIouPayDate.setText(NagareUiUtils.formatEpochDay(d.toEpochDay()));
    }

    private void performSave() {
        if (isSaving || host == null || personId == null) return;
        hideError();

        long amountPaisa;
        try {
            String raw = binding.etIouPayAmount.getText() != null ? binding.etIouPayAmount.getText().toString().trim() : "";
            amountPaisa = Money.Companion.parseUserInput(raw, "PKR").getAmountPaisa();
            if (amountPaisa <= 0L) {
                showError("Enter an amount like 500 or 0.47.");
                return;
            }
        } catch (Throwable t) {
            showError("Enter an amount like 500 or 0.47.");
            return;
        }

        long max = currentMaxPaisa();
        if (amountPaisa > max) {
            showError("Amount can't be more than the remaining balance.");
            return;
        }

        boolean isExpenseOffset = receivingRepayment && offsetWithExpense;
        if (!isExpenseOffset && selectedAccountId == null) {
            showError("Choose an account first.");
            return;
        }
        if (isExpenseOffset && selectedCategoryId == null) {
            showError("Choose an expense category.");
            return;
        }

        long feePaisa = 0L;
        if (!receivingRepayment && feeVisible && binding.etIouPayFee.getText() != null) {
            String rawFee = binding.etIouPayFee.getText().toString().trim();
            if (!rawFee.isEmpty()) {
                try {
                    feePaisa = Money.Companion.parseUserInput(rawFee, "PKR").getAmountPaisa();
                    if (feePaisa < 0L) {
                        showError("Fee can't be negative.");
                        return;
                    }
                } catch (Throwable t) {
                    showError("Enter a valid fee amount.");
                    return;
                }
            }
        }

        String noteStr = binding.etIouPayNote.getText() != null ? binding.etIouPayNote.getText().toString().trim() : "";
        String note = noteStr.isEmpty() ? null : noteStr;
        long ts = customDateChosen ? occurredEpochMs : System.currentTimeMillis();

        isSaving = true;
        binding.btnIouPaySave.setEnabled(false);

        String name = balanceRow != null ? balanceRow.getDisplayName() : "Person";
        host.getBridge().recordIouSettlementTargeted(
                isExpenseOffset ? null : selectedAccountId,
                personId,
                receivingRepayment,
                selectedTargetOriginId,
                isExpenseOffset,
                isExpenseOffset ? selectedCategoryId : null,
                amountPaisa,
                feePaisa,
                note,
                ts,
                activeCommandId,
                id -> {
                    isSaving = false;
                    if (!isAdded() || host == null) return;
                    dismissWithMessage("Recorded payment with " + name);
                },
                err -> {
                    isSaving = false;
                    if (!isAdded() || binding == null) return;
                    binding.btnIouPaySave.setEnabled(true);
                    showError(err);
                }
        );
    }

    private void showError(@NonNull String msg) {
        if (binding == null) return;
        binding.tvIouPayError.setText(msg);
        binding.tvIouPayError.setVisibility(View.VISIBLE);
        scrollViewIntoSight(binding.iouPaymentScroll, binding.tvIouPayError);
    }

    private void hideError() {
        if (binding == null) return;
        binding.tvIouPayError.setVisibility(View.GONE);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
