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
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentTransaction;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.google.android.material.badge.BadgeDrawable;
import com.google.android.material.badge.BadgeUtils;
import com.google.android.material.badge.ExperimentalBadgeUtils;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import pk.nagare.app.app.NagareApplication;
import pk.nagare.app.bridge.NagareBridge;
import pk.nagare.app.data.UserPreferences;
import pk.nagare.app.databinding.ActivityMainBinding;
import pk.nagare.app.feature.capture.CaptureHubActivity;
import pk.nagare.app.feature.entry.QuickAddBottomSheet;
import pk.nagare.app.feature.entry.TransactionDetailBottomSheet;
import pk.nagare.app.feature.home.HomeFragment;
import pk.nagare.app.feature.insights.InsightsFragment;
import pk.nagare.app.feature.ledger.LedgerFragment;
import pk.nagare.app.feature.settings.SettingsActivity;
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

    private final MutableLiveData<Boolean> privacyMaskedLive = new MutableLiveData<>(false);
    private LiveData<UserPreferences> prefsLive;
    private LiveData<List<AccountWithBalanceRow>> accountsLive;
    private LiveData<List<CategoryEntity>> categoriesLive;
    private LiveData<List<PersonEntity>> peopleLive;
    private LiveData<List<PersonBalanceRow>> peopleBalancesLive;
    private LiveData<Integer> needsNoteCountLive;
    @NonNull private UserPreferences cachedPrefs = new UserPreferences();
    @Nullable private BadgeDrawable captureBadge;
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

        // Zero-flash privacy boot state from synchronous SharedPreferences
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

        prefsLive.observe(this, prefs -> {
            if (prefs != null) {
                cachedPrefs = prefs;
            }
        });

        setupFragments(savedInstanceState);
        setupToolbar();
        setupBottomNav();
        setupBackNavigation();

        binding.fabAdd.setOnClickListener(v -> openQuickAdd("OUTFLOW"));
    }

    private void setupEdgeToEdgeInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootCoordinator, (v, insets) -> {
            Insets sys = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            binding.appBarLayout.setPadding(0, sys.top, 0, 0);
            binding.bottomNav.setPadding(0, 0, 0, sys.bottom);
            return insets;
        });

        int fabGapPx = NagareUiUtils.dp(this, 16);
        binding.bottomNav.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int navH = b - t;
            if (navH <= 0) return;
            ViewGroup.MarginLayoutParams flp = (ViewGroup.MarginLayoutParams) binding.fragmentContainer.getLayoutParams();
            if (flp.bottomMargin != navH) {
                flp.bottomMargin = navH;
                binding.fragmentContainer.setLayoutParams(flp);
            }
            ViewGroup.MarginLayoutParams fabLp = (ViewGroup.MarginLayoutParams) binding.fabAdd.getLayoutParams();
            int targetFabBottom = navH + fabGapPx;
            if (fabLp.bottomMargin != targetFabBottom) {
                fabLp.bottomMargin = targetFabBottom;
                binding.fabAdd.setLayoutParams(fabLp);
            }
        });
    }

    @Override
    protected void onDestroy() {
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

        captureBadge = BadgeDrawable.create(this);
        captureBadge.setBackgroundColor(ContextCompat.getColor(this, R.color.nagare_attention));
        captureBadge.setBadgeTextColor(ContextCompat.getColor(this, R.color.nagare_on_attention));
        captureBadge.setVisible(false);
        BadgeUtils.attachBadgeDrawable(captureBadge, binding.toolbar, R.id.action_capture);

        needsNoteCountLive.observe(this, count -> {
            int c = count != null ? count : 0;
            if (captureBadge != null) {
                captureBadge.setVisible(c > 0);
                if (c > 0) captureBadge.setNumber(c);
            }
        });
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
        else if (tabId == R.id.nav_ledger) binding.toolbar.setTitle("Ledger");
        else if (tabId == R.id.nav_insights) binding.toolbar.setTitle("Insights");
        else if (tabId == R.id.nav_vault) binding.toolbar.setTitle("Vault");

        binding.fabAdd.setVisibility(tabId == R.id.nav_insights ? View.GONE : View.VISIBLE);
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
    public void openTransactionDetail(@NonNull TransactionSummaryRow txn) {
        if (getSupportFragmentManager().findFragmentByTag("txn_detail") != null) return;
        TransactionDetailBottomSheet.newInstance(txn).show(getSupportFragmentManager(), "txn_detail");
    }

    @Override
    public void openCaptureHub() {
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
        vaultFragment.selectSegment(showPeople);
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

    @Override
    public void showUndoMessage(@NonNull String message, @NonNull Runnable onUndo) {
        if (isFinishing() || isDestroyed()) return;
        NagareUiUtils.showUndoSnackbar(binding.rootCoordinator, message, binding.bottomNav, onUndo);
    }

    @Override
    public void showMessage(@NonNull String message) {
        if (isFinishing() || isDestroyed()) return;
        NagareUiUtils.showSnackbar(binding.rootCoordinator, message, binding.bottomNav);
    }
}
