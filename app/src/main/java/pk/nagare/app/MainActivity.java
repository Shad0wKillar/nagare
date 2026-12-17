package pk.nagare.app;

import android.content.Intent;
import android.os.Bundle;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.ViewGroupCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentTransaction;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.google.android.material.badge.BadgeDrawable;
import com.google.android.material.badge.BadgeUtils;
import com.google.android.material.badge.ExperimentalBadgeUtils;
import com.google.android.material.snackbar.Snackbar;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import pk.nagare.app.app.NagareApplication;
import pk.nagare.app.bridge.NagareBridge;
import pk.nagare.app.bridge.OnboardingUiState;
import pk.nagare.app.data.UserPreferences;
import pk.nagare.app.databinding.ActivityMainBinding;
import pk.nagare.app.feature.bills.BillCycleActionBottomSheet;
import pk.nagare.app.feature.bills.BillDetailBottomSheet;
import pk.nagare.app.feature.bills.BillEditorBottomSheet;
import pk.nagare.app.feature.capture.CaptureHubActivity;
import pk.nagare.app.feature.entry.QuickAddBottomSheet;
import pk.nagare.app.feature.entry.TransactionDetailBottomSheet;
import pk.nagare.app.feature.home.HomeFragment;
import pk.nagare.app.feature.home.WelcomeSetupBottomSheet;
import pk.nagare.app.feature.insights.InsightsFragment;
import pk.nagare.app.feature.ledger.LedgerFragment;
import pk.nagare.app.feature.settings.SettingsActivity;
import pk.nagare.app.feature.vault.AccountEditorBottomSheet;
import pk.nagare.app.feature.vault.PersonDetailBottomSheet;
import pk.nagare.app.feature.vault.RecordIouPaymentBottomSheet;
import pk.nagare.app.feature.vault.VaultFragment;
import pk.nagare.app.ui.LedgerJumpRequest;
import pk.nagare.app.ui.NagareHost;
import pk.nagare.app.ui.NagareUiUtils;
import pk.nagare.core.database.dao.AccountWithBalanceRow;
import pk.nagare.core.database.dao.PersonBalanceRow;
import pk.nagare.core.database.dao.TransactionSummaryRow;
import pk.nagare.core.database.entity.CategoryEntity;
import pk.nagare.core.database.entity.PersonEntity;

@ExperimentalBadgeUtils
public final class MainActivity extends AppCompatActivity implements NagareHost {

    private static final String TAG_HOME = "tab_home";
    private static final String TAG_LEDGER = "tab_ledger";
    private static final String TAG_INSIGHTS = "tab_insights";
    private static final String TAG_VAULT = "tab_vault";
    private static final String KEY_ACTIVE_TAB = "active_tab";
    private static final String KEY_PRIVACY_MASKED = "privacy_masked";

    private ActivityMainBinding binding;
    private NagareBridge bridge;

    private HomeFragment homeFragment;
    private LedgerFragment ledgerFragment;
    private InsightsFragment insightsFragment;
    private VaultFragment vaultFragment;
    private int activeTabId = R.id.nav_home;
    private int returnTabId = -1;
    private boolean imeCurrentlyVisible = false;
    private boolean hasTriggeredAutoSetup = false;

    private final MutableLiveData<Boolean> privacyMaskedLive = new MutableLiveData<>(false);
    private LiveData<UserPreferences> prefsLive;
    private LiveData<List<AccountWithBalanceRow>> accountsLive;
    private LiveData<List<CategoryEntity>> categoriesLive;
    private LiveData<List<PersonEntity>> peopleLive;
    private LiveData<List<PersonBalanceRow>> peopleBalancesLive;
    private LiveData<Integer> needsNoteCountLive;
    private LiveData<OnboardingUiState> onboardingStateLive;
    @NonNull private UserPreferences cachedPrefs = new UserPreferences();
    @Nullable private BadgeDrawable captureBadge;
    @Nullable private Snackbar activeSnackbar;
    private final Set<String> deletingTxnIds = new HashSet<>();

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        NagareUiUtils.configureSystemBars(this);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        setupEdgeToEdgeInsets();

        NagareApplication app = (NagareApplication) getApplication();
        bridge = app.getAppContainer().getBridge();

        boolean initialPrivacy = savedInstanceState != null
                ? savedInstanceState.getBoolean(KEY_PRIVACY_MASKED, false)
                : NagareApplication.readBootPrivacyOnLaunch(this);
        privacyMaskedLive.setValue(initialPrivacy);

        prefsLive = bridge.observePreferences();
        accountsLive = bridge.observeAccountsWithBalances();
        categoriesLive = bridge.observeActiveCategories();
        peopleLive = bridge.observeActivePeople();
        peopleBalancesLive = bridge.observePeopleBalances();
        needsNoteCountLive = bridge.observeNeedsNoteCount();
        onboardingStateLive = bridge.observeOnboardingState();

        prefsLive.observe(this, prefs -> {
            if (prefs != null) {
                cachedPrefs = prefs;
            }
        });

        onboardingStateLive.observe(this, state -> {
            if (state != null && state.getReady() && state.getShouldAutoShowSheet() && !hasTriggeredAutoSetup) {
                hasTriggeredAutoSetup = true;
                bridge.markOnboardingAutoPrompted();
                if (!isFinishing() && !isDestroyed()) {
                    openWelcomeSetup();
                }
            }
        });

        setupFragments(savedInstanceState);
        setupToolbar();
        setupBottomNav();
        setupBackNavigation();

        binding.fabAdd.setOnClickListener(v -> openQuickAdd("OUTFLOW"));
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (bridge != null) {
            bridge.ensureBillCyclesAsync();
        }
    }

    private void setupEdgeToEdgeInsets() {
        // Ensure API 26-29 sibling dispatch still delivers insets when appBarLayout/bottomNav return CONSUMED.
        ViewGroupCompat.installCompatInsetsDispatch(binding.rootCoordinator);

        // Track IME state without hiding bottomNav or shrinking fragmentContainer
        // (avoids clipping the bottom half of the screen when a dialog or search opens IME).
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootCoordinator, (v, insets) -> {
            imeCurrentlyVisible = insets.isVisible(WindowInsetsCompat.Type.ime());
            return insets;
        });

        // Own system-bar insets directly on appBarLayout and bottomNav and consume them so
        // Material NavigationBarView never injects ime.bottom or double-pads sys.bottom.
        ViewCompat.setOnApplyWindowInsetsListener(binding.appBarLayout, (v, insets) -> {
            Insets top = insets.getInsets(
                    WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.displayCutout()
            );
            v.setPadding(top.left, top.top, top.right, 0);
            return WindowInsetsCompat.CONSUMED;
        });

        ViewCompat.setOnApplyWindowInsetsListener(binding.bottomNav, (v, insets) -> {
            Insets nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
            v.setPadding(nav.left, 0, nav.right, nav.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        final int fabGapPx = NagareUiUtils.dp(this, 16);
        binding.bottomNav.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int navH = b - t;
            if (navH <= 0) return;

            ViewGroup.MarginLayoutParams flp =
                    (ViewGroup.MarginLayoutParams) binding.fragmentContainer.getLayoutParams();
            if (flp.bottomMargin != navH) {
                flp.bottomMargin = navH;
                binding.fragmentContainer.setLayoutParams(flp);
            }

            ViewGroup.MarginLayoutParams fabLp =
                    (ViewGroup.MarginLayoutParams) binding.fabAdd.getLayoutParams();
            int targetFabBottom = navH + fabGapPx;
            if (fabLp.bottomMargin != targetFabBottom) {
                fabLp.bottomMargin = targetFabBottom;
                binding.fabAdd.setLayoutParams(fabLp);
            }
        });
    }

    private void updateFabVisibility() {
        if (binding == null) return;
        boolean show = activeTabId != R.id.nav_insights;
        binding.fabAdd.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    @Override
    protected void onDestroy() {
        if (activeSnackbar != null) {
            activeSnackbar.dismiss();
            activeSnackbar = null;
        }
        if (binding != null) {
            binding.fabAdd.animate().cancel();
        }
        if (captureBadge != null && binding != null) {
            BadgeUtils.detachBadgeDrawable(captureBadge, binding.toolbar, R.id.action_capture);
            captureBadge = null;
        }
        super.onDestroy();
    }

    private void setupFragments(@Nullable Bundle savedInstanceState) {
        if (savedInstanceState != null) {
            homeFragment = (HomeFragment) getSupportFragmentManager().findFragmentByTag(TAG_HOME);
            ledgerFragment = (LedgerFragment) getSupportFragmentManager().findFragmentByTag(TAG_LEDGER);
            insightsFragment = (InsightsFragment) getSupportFragmentManager().findFragmentByTag(TAG_INSIGHTS);
            vaultFragment = (VaultFragment) getSupportFragmentManager().findFragmentByTag(TAG_VAULT);
            activeTabId = savedInstanceState.getInt(KEY_ACTIVE_TAB, R.id.nav_home);
        }

        FragmentTransaction tx = getSupportFragmentManager().beginTransaction();
        if (homeFragment == null) {
            homeFragment = new HomeFragment();
            tx.add(R.id.fragmentContainer, homeFragment, TAG_HOME);
        }
        if (ledgerFragment == null) {
            ledgerFragment = new LedgerFragment();
            tx.add(R.id.fragmentContainer, ledgerFragment, TAG_LEDGER).hide(ledgerFragment);
        }
        if (insightsFragment == null) {
            insightsFragment = new InsightsFragment();
            tx.add(R.id.fragmentContainer, insightsFragment, TAG_INSIGHTS).hide(insightsFragment);
        }
        if (vaultFragment == null) {
            vaultFragment = new VaultFragment();
            tx.add(R.id.fragmentContainer, vaultFragment, TAG_VAULT).hide(vaultFragment);
        }
        tx.commitNow();
        switchTab(activeTabId, false);
    }

    private void setupToolbar() {
        binding.toolbar.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.id.action_privacy) {
                boolean next = !isPrivacyMasked();
                privacyMaskedLive.setValue(next);
                updatePrivacyIcon(next);
                return true;
            }
            if (id == R.id.action_capture) {
                openCaptureHub();
                return true;
            }
            if (id == R.id.action_settings) {
                openSettings();
                return true;
            }
            return false;
        });

        updatePrivacyIcon(isPrivacyMasked());

        MenuItem captureItem = binding.toolbar.getMenu().findItem(R.id.action_capture);
        if (captureItem != null) {
            captureItem.setVisible(BuildConfig.AUTO_CAPTURE_ENABLED);
        }

        if (BuildConfig.AUTO_CAPTURE_ENABLED) {
            captureBadge = BadgeDrawable.create(this);
            captureBadge.setBackgroundColor(ContextCompat.getColor(this, R.color.nagare_attention));
            captureBadge.setBadgeTextColor(ContextCompat.getColor(this, R.color.nagare_on_attention));
            captureBadge.setVisible(false);
            binding.toolbar.post(() -> {
                if (!isFinishing() && !isDestroyed() && binding != null && captureBadge != null) {
                    BadgeUtils.attachBadgeDrawable(captureBadge, binding.toolbar, R.id.action_capture);
                }
            });

            needsNoteCountLive.observe(this, count -> {
                int c = count != null ? count : 0;
                if (captureBadge != null) {
                    captureBadge.setVisible(c > 0);
                    if (c > 0) captureBadge.setNumber(c);
                }
            });
        }
    }

    private void updatePrivacyIcon(boolean masked) {
        MenuItem item = binding.toolbar.getMenu().findItem(R.id.action_privacy);
        if (item != null) {
            item.setIcon(masked ? R.drawable.ic_visibility_off : R.drawable.ic_visibility);
        }
    }

    private void setupBottomNav() {
        binding.bottomNav.setOnItemSelectedListener(item -> {
            int id = item.getItemId();
            if (id == activeTabId) {
                scrollActiveTabToTop();
                return true;
            }
            returnTabId = -1;
            switchTab(id, false);
            return true;
        });
    }

    private void setupBackNavigation() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (activeTabId != R.id.nav_home) {
                    int target = (returnTabId != -1 && activeTabId == R.id.nav_ledger)
                            ? returnTabId
                            : R.id.nav_home;
                    returnTabId = -1;
                    switchTab(target, true);
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }
            }
        });
    }

    private void switchTab(int tabId, boolean syncBottomNav) {
        Fragment target = fragmentForTab(tabId);
        FragmentTransaction tx = getSupportFragmentManager().beginTransaction();
        if (homeFragment != target) tx.hide(homeFragment);
        if (ledgerFragment != target) tx.hide(ledgerFragment);
        if (insightsFragment != target) tx.hide(insightsFragment);
        if (vaultFragment != target) tx.hide(vaultFragment);
        tx.show(target).commitNow();

        activeTabId = tabId;
        if (syncBottomNav && binding.bottomNav.getSelectedItemId() != tabId) {
            binding.bottomNav.setSelectedItemId(tabId);
        }

        if (tabId == R.id.nav_home) binding.toolbar.setTitle("Nagare");
        else if (tabId == R.id.nav_ledger) binding.toolbar.setTitle("Activity");
        else if (tabId == R.id.nav_insights) binding.toolbar.setTitle("Insights");
        else if (tabId == R.id.nav_vault) binding.toolbar.setTitle("Vault");

        updateFabVisibility();
    }

    private Fragment fragmentForTab(int tabId) {
        if (tabId == R.id.nav_ledger) return ledgerFragment;
        if (tabId == R.id.nav_insights) return insightsFragment;
        if (tabId == R.id.nav_vault) return vaultFragment;
        return homeFragment;
    }

    private void scrollActiveTabToTop() {
        if (activeTabId == R.id.nav_home) homeFragment.scrollToTop();
        else if (activeTabId == R.id.nav_ledger) ledgerFragment.scrollToTop();
        else if (activeTabId == R.id.nav_insights) insightsFragment.scrollToTop();
        else if (activeTabId == R.id.nav_vault) vaultFragment.scrollToTop();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(KEY_ACTIVE_TAB, activeTabId);
        outState.putBoolean(KEY_PRIVACY_MASKED, isPrivacyMasked());
    }

    // ==================== NAGARE HOST IMPLEMENTATION ====================

    @NonNull @Override public NagareBridge getBridge() { return bridge; }
    @NonNull @Override public LiveData<UserPreferences> getPrefsLive() { return prefsLive; }
    @NonNull @Override public LiveData<Boolean> getPrivacyMaskedLive() { return privacyMaskedLive; }
    @NonNull @Override public LiveData<List<AccountWithBalanceRow>> getAccountsLive() { return accountsLive; }
    @NonNull @Override public LiveData<List<CategoryEntity>> getCategoriesLive() { return categoriesLive; }
    @NonNull @Override public LiveData<List<PersonEntity>> getPeopleLive() { return peopleLive; }
    @NonNull @Override public LiveData<List<PersonBalanceRow>> getPeopleBalancesLive() { return peopleBalancesLive; }
    @NonNull @Override public LiveData<Integer> getNeedsNoteCountLive() { return needsNoteCountLive; }
    @NonNull @Override public LiveData<OnboardingUiState> getOnboardingStateLive() { return onboardingStateLive; }

    @NonNull @Override public UserPreferences currentPrefs() { return cachedPrefs; }

    @Override
    public boolean isPrivacyMasked() {
        Boolean v = privacyMaskedLive.getValue();
        return v != null && v;
    }

    @Override
    public void openQuickAdd(@NonNull String initialType) {
        if (getSupportFragmentManager().findFragmentByTag("quick_add") != null) return;
        QuickAddBottomSheet.newInstance(initialType).show(getSupportFragmentManager(), "quick_add");
    }

    @Override
    public void openQuickAddForPerson(@NonNull String personId) {
        if (getSupportFragmentManager().findFragmentByTag("quick_add") != null) return;
        QuickAddBottomSheet.newInstance("IOU", personId).show(getSupportFragmentManager(), "quick_add");
    }

    @Override
    public void openTransactionDetail(@NonNull TransactionSummaryRow txn) {
        openTransactionDetailById(txn.getId());
    }

    @Override
    public void openTransactionDetailById(@NonNull String transactionId) {
        if (getSupportFragmentManager().findFragmentByTag("txn_detail") != null) return;
        TransactionDetailBottomSheet.newInstance(transactionId).show(getSupportFragmentManager(), "txn_detail");
    }

    @Override
    public void openAccountEditor(@Nullable AccountWithBalanceRow account) {
        if (getSupportFragmentManager().findFragmentByTag("account_editor") != null) return;
        AccountEditorBottomSheet.newInstance(account).show(getSupportFragmentManager(), "account_editor");
    }

    @Override
    public void openWelcomeSetup() {
        if (getSupportFragmentManager().findFragmentByTag("welcome_setup") != null) return;
        WelcomeSetupBottomSheet.newInstance().show(getSupportFragmentManager(), "welcome_setup");
    }

    @Override
    public void openPersonDetail(@NonNull String personId) {
        if (getSupportFragmentManager().findFragmentByTag("person_detail") != null) return;
        PersonDetailBottomSheet.newInstance(personId).show(getSupportFragmentManager(), "person_detail");
    }

    @Override
    public void openRecordIouPayment(@NonNull String personId, @Nullable String targetOriginId) {
        if (getSupportFragmentManager().findFragmentByTag("iou_payment") != null) return;
        RecordIouPaymentBottomSheet.newInstance(personId, targetOriginId).show(getSupportFragmentManager(), "iou_payment");
    }

    @Override
    public void openBillEditor(@Nullable String billId) {
        if (getSupportFragmentManager().findFragmentByTag("bill_editor") != null) return;
        BillEditorBottomSheet.newInstance(billId).show(getSupportFragmentManager(), "bill_editor");
    }

    @Override
    public void openBillCycleAction(@NonNull String cycleId) {
        if (getSupportFragmentManager().findFragmentByTag("bill_cycle_action") != null) return;
        BillCycleActionBottomSheet.newInstance(cycleId).show(getSupportFragmentManager(), "bill_cycle_action");
    }

    @Override
    public void openBillDetail(@NonNull String billId) {
        if (getSupportFragmentManager().findFragmentByTag("bill_detail") != null) return;
        BillDetailBottomSheet.newInstance(billId).show(getSupportFragmentManager(), "bill_detail");
    }

    @Override
    public void openCaptureHub() {
        if (!BuildConfig.AUTO_CAPTURE_ENABLED) return;
        startActivity(new Intent(this, CaptureHubActivity.class));
    }

    @Override
    public void openSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    @Override
    public void navigateToLedger(@NonNull LedgerJumpRequest request, boolean fromInsights) {
        returnTabId = fromInsights ? R.id.nav_insights : R.id.nav_home;
        ledgerFragment.applyJumpRequest(request);
        switchTab(R.id.nav_ledger, true);
    }

    @Override
    public void navigateToVault(boolean showPeople) {
        navigateToVault(showPeople ? VAULT_PEOPLE : VAULT_ACCOUNTS);
    }

    @Override
    public void navigateToVault(int segment) {
        vaultFragment.selectSegment(segment);
        switchTab(R.id.nav_vault, true);
    }

    @Override
    public void deleteTransactionWithUndo(@NonNull TransactionSummaryRow txn, @Nullable Runnable onFailure) {
        if (!deletingTxnIds.add(txn.getId())) return;
        bridge.softDeleteTransaction(
                txn.getId(),
                u -> {
                    deletingTxnIds.remove(txn.getId());
                    if (isFinishing() || isDestroyed()) return;
                    showUndoMessage(
                            "Deleted " + NagareUiUtils.titleFor(txn),
                            () -> bridge.restoreTransaction(txn.getId(), r -> {}, this::showMessage)
                    );
                },
                err -> {
                    deletingTxnIds.remove(txn.getId());
                    if (isFinishing() || isDestroyed()) return;
                    if (onFailure != null) onFailure.run();
                    showMessage(err);
                }
        );
    }

    private void hideActivityKeyboard() {
        if (binding == null) return;
        View target = getCurrentFocus() != null ? getCurrentFocus() : binding.rootCoordinator;
        new WindowInsetsControllerCompat(getWindow(), target).hide(WindowInsetsCompat.Type.ime());
    }

    private void presentHostSnackbar(
            @NonNull String message,
            @Nullable String actionLabel,
            @Nullable Runnable onAction
    ) {
        if (isFinishing() || isDestroyed() || binding == null) return;
        if (imeCurrentlyVisible) {
            hideActivityKeyboard();
        }
        if (activeSnackbar != null && activeSnackbar.isShownOrQueued()) {
            activeSnackbar.dismiss();
        }

        // Always anchor above bottomNav so Snackbars never float mid-screen or hide behind bottomNav.
        Snackbar sb = NagareUiUtils.buildSnackbar(
                binding.rootCoordinator,
                message,
                binding.bottomNav,
                actionLabel,
                onAction
        );
        activeSnackbar = sb;

        final int gapPx = NagareUiUtils.dp(this, 8);
        final View sbView = sb.getView();
        final Runnable dodgeFab = () -> {
            if (binding == null || activeSnackbar != sb) return;
            int h = sbView.getHeight();
            if (h > 0 && binding.fabAdd.getVisibility() == View.VISIBLE) {
                binding.fabAdd.animate().cancel();
                binding.fabAdd.animate()
                        .translationY(-(h + gapPx))
                        .setDuration(150)
                        .start();
            }
        };
        sbView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> dodgeFab.run());
        sb.addCallback(new Snackbar.Callback() {
            @Override
            public void onShown(Snackbar transientBottomBar) {
                dodgeFab.run();
            }

            @Override
            public void onDismissed(Snackbar transientBottomBar, int event) {
                if (activeSnackbar == sb) {
                    activeSnackbar = null;
                    if (!isDestroyed() && binding != null) {
                        binding.fabAdd.animate().cancel();
                        binding.fabAdd.animate().translationY(0f).setDuration(150).start();
                    }
                }
            }
        });
        sb.show();
    }

    @Override
    public void showUndoMessage(@NonNull String message, @NonNull Runnable onUndo) {
        presentHostSnackbar(message, "UNDO", onUndo);
    }

    @Override
    public void showMessage(@NonNull String message) {
        presentHostSnackbar(message, null, null);
    }
}
