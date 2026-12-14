package pk.nagare.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import pk.nagare.app.app.AppContainer
import pk.nagare.app.app.NagareApplication
import pk.nagare.app.data.UserPreferences
import pk.nagare.app.feature.capture.CaptureHubScreen
import pk.nagare.app.feature.entry.QuickAddSheet
import pk.nagare.app.feature.entry.QuickAddType
import pk.nagare.app.feature.home.HomeScreen
import pk.nagare.app.feature.insights.InsightsScreen
import pk.nagare.app.feature.ledger.LedgerJumpRequest
import pk.nagare.app.feature.ledger.LedgerScreen
import pk.nagare.app.feature.settings.SettingsScreen
import pk.nagare.app.feature.vault.VaultScreen
import pk.nagare.app.ui.components.TransactionDetailSheet
import pk.nagare.app.ui.theme.NagareTheme
import pk.nagare.app.ui.theme.NagareThemeTokens
import pk.nagare.app.ui.theme.ThemeMode
import pk.nagare.core.database.dao.TransactionSummaryRow
import pk.nagare.core.model.NumberGroupingStyle

enum class NagareTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
) {
    HOME("Home", Icons.Filled.Home, Icons.Outlined.Home),
    LEDGER("Ledger", Icons.AutoMirrored.Filled.ReceiptLong, Icons.AutoMirrored.Outlined.ReceiptLong),
    INSIGHTS("Insights", Icons.Filled.BarChart, Icons.Outlined.BarChart),
    VAULT("Vault", Icons.Filled.AccountBalanceWallet, Icons.Outlined.AccountBalanceWallet),
}

enum class OverlayRoute {
    NONE,
    CAPTURE_HUB,
    SETTINGS,
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as NagareApplication).appContainer
        setContent {
            NagareRoot(
                container = container,
                onThemeResolved = { isDark ->
                    enableEdgeToEdge(
                        statusBarStyle = if (isDark) {
                            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                        } else {
                            SystemBarStyle.light(
                                android.graphics.Color.TRANSPARENT,
                                android.graphics.Color.TRANSPARENT,
                            )
                        },
                        navigationBarStyle = if (isDark) {
                            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                        } else {
                            SystemBarStyle.light(
                                android.graphics.Color.TRANSPARENT,
                                android.graphics.Color.TRANSPARENT,
                            )
                        },
                    )
                },
            )
        }
    }
}

@Composable
fun NagareRoot(
    container: AppContainer,
    onThemeResolved: (Boolean) -> Unit = {},
) {
    val prefsRepo = container.userPreferencesRepository
    val loadedPrefs by prefsRepo.preferences.collectAsStateWithLifecycle(initialValue = null)
    val isSeeded by container.isSeeded.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    val prefs = loadedPrefs
    if (prefs == null || !isSeeded) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0B0F14)),
        )
        return
    }

    val systemDark = isSystemInDarkTheme()
    val isDark = when (prefs.themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> systemDark
    }
    DisposableEffect(isDark) {
        onThemeResolved(isDark)
        onDispose {}
    }

    var privacyMasked by rememberSaveable { mutableStateOf(prefs.privacyOnLaunch) }
    var privacyInitialized by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!privacyInitialized) {
            privacyMasked = prefs.privacyOnLaunch
            privacyInitialized = true
        }
    }

    NagareTheme(themeMode = prefs.themeMode) {
        NagareAppShell(
            container = container,
            prefs = prefs,
            privacyMasked = privacyMasked,
            onTogglePrivacy = { privacyMasked = !privacyMasked },
            onSetThemeMode = { mode -> scope.launch { prefsRepo.setThemeMode(mode) } },
            onSetPrivacyOnLaunch = { enabled -> scope.launch { prefsRepo.setPrivacyOnLaunch(enabled) } },
            onSetGroupingStyle = { style -> scope.launch { prefsRepo.setGroupingStyle(style) } },
            onSetShowZeroDecimals = { show -> scope.launch { prefsRepo.setShowZeroDecimalsOnSummary(show) } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NagareAppShell(
    container: AppContainer,
    prefs: UserPreferences,
    privacyMasked: Boolean,
    onTogglePrivacy: () -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetPrivacyOnLaunch: (Boolean) -> Unit,
    onSetGroupingStyle: (NumberGroupingStyle) -> Unit,
    onSetShowZeroDecimals: (Boolean) -> Unit,
) {
    val ledgerRepo = container.ledgerRepository
    val accounts by remember { ledgerRepo.observeAccountsWithBalances() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val categories by remember { ledgerRepo.observeActiveCategories() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val people by remember { ledgerRepo.observeActivePeople() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val peopleBalances by remember { ledgerRepo.observePeopleBalances() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val needsNoteCount by remember { ledgerRepo.observeNeedsNoteCount() }
        .collectAsStateWithLifecycle(initialValue = 0)

    var activeTab by rememberSaveable { mutableStateOf(NagareTab.HOME) }
    var overlayRoute by rememberSaveable { mutableStateOf(OverlayRoute.NONE) }
    var quickAddInitialType by rememberSaveable { mutableStateOf<QuickAddType?>(null) }
    var selectedTransaction by remember { mutableStateOf<TransactionSummaryRow?>(null) }
    var ledgerJumpNonce by rememberSaveable { mutableStateOf(0L) }
    var ledgerJumpRequest by remember { mutableStateOf<LedgerJumpRequest?>(null) }
    var returnTabAfterJump by rememberSaveable { mutableStateOf<NagareTab?>(null) }
    var vaultJumpToPeople by rememberSaveable { mutableStateOf(false) }

    val saveableStateHolder = rememberSaveableStateHolder()
    val homeListState = rememberLazyListState()
    val ledgerListState = rememberLazyListState()
    val insightsListState = rememberLazyListState()
    val vaultListState = rememberLazyListState()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun showToast(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
        }
    }

    fun handleDeleteWithUndo(txn: TransactionSummaryRow) {
        scope.launch {
            runCatching {
                ledgerRepo.softDeleteTransaction(txn.id)
            }.onSuccess {
                snackbarHostState.currentSnackbarData?.dismiss()
                val res = snackbarHostState.showSnackbar(
                    message = "Deleted ${txn.note ?: txn.merchant ?: txn.type ?: "entry"}",
                    actionLabel = "UNDO",
                    duration = SnackbarDuration.Long,
                )
                if (res == SnackbarResult.ActionPerformed) {
                    runCatching { ledgerRepo.restoreTransaction(txn.id) }
                        .onFailure { err -> showToast(err.message ?: "Restore failed") }
                }
            }.onFailure { err ->
                showToast(err.message ?: "Cannot delete transaction")
            }
        }
    }

    BackHandler(enabled = overlayRoute != OverlayRoute.NONE) {
        overlayRoute = OverlayRoute.NONE
    }
    BackHandler(enabled = overlayRoute == OverlayRoute.NONE && activeTab != NagareTab.HOME) {
        val popTarget = returnTabAfterJump
        if (popTarget != null && activeTab == NagareTab.LEDGER) {
            returnTabAfterJump = null
            activeTab = popTarget
        } else {
            returnTabAfterJump = null
            activeTab = NagareTab.HOME
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                    title = {
                        Text(
                            text = if (activeTab == NagareTab.HOME) "Nagare" else activeTab.label,
                            modifier = Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleLarge,
                        )
                    },
                    actions = {
                        IconButton(
                            onClick = onTogglePrivacy,
                            modifier = Modifier.semantics {
                                stateDescription = if (privacyMasked) "Balances hidden" else "Balances visible"
                            },
                        ) {
                            Icon(
                                imageVector = if (privacyMasked) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = if (privacyMasked) "Show balances" else "Hide balances",
                            )
                        }
                        IconButton(onClick = { overlayRoute = OverlayRoute.CAPTURE_HUB }) {
                            if (needsNoteCount > 0) {
                                BadgedBox(
                                    badge = {
                                        Badge(
                                            containerColor = NagareThemeTokens.semantic.attention,
                                            contentColor = Color(0xFF0B0F14),
                                        ) {
                                            Text(needsNoteCount.toString())
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.MarkEmailUnread,
                                        contentDescription = "SMS Capture Hub, $needsNoteCount pending",
                                    )
                                }
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.MailOutline,
                                    contentDescription = "SMS Capture Hub",
                                )
                            }
                        }
                        IconButton(onClick = { overlayRoute = OverlayRoute.SETTINGS }) {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = "Settings",
                            )
                        }
                    },
                )
            },
            floatingActionButton = {
                if (activeTab != NagareTab.INSIGHTS) {
                    FloatingActionButton(
                        onClick = { quickAddInitialType = QuickAddType.OUTFLOW },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = "Add transaction",
                        )
                    }
                }
            },
            bottomBar = {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    val navItemColors = NagareThemeTokens.navigationBarItemColors()
                    NagareTab.entries.forEach { tab ->
                        val selected = activeTab == tab
                        NavigationBarItem(
                            selected = selected,
                            colors = navItemColors,
                            onClick = {
                                returnTabAfterJump = null
                                if (activeTab != tab) {
                                    activeTab = tab
                                } else {
                                    scope.launch {
                                        when (tab) {
                                            NagareTab.HOME -> homeListState.animateScrollToItem(0)
                                            NagareTab.LEDGER -> ledgerListState.animateScrollToItem(0)
                                            NagareTab.INSIGHTS -> insightsListState.animateScrollToItem(0)
                                            NagareTab.VAULT -> vaultListState.animateScrollToItem(0)
                                        }
                                    }
                                }
                            },
                            icon = {
                                Icon(
                                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                    contentDescription = tab.label,
                                )
                            },
                            label = { Text(tab.label) },
                        )
                    }
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                Crossfade(
                    targetState = activeTab,
                    animationSpec = tween(durationMillis = 120),
                    label = "nagare_tab_crossfade",
                ) { tab ->
                    saveableStateHolder.SaveableStateProvider(key = tab) {
                        when (tab) {
                            NagareTab.HOME -> HomeScreen(
                                listState = homeListState,
                                ledgerRepo = ledgerRepo,
                                accounts = accounts,
                                peopleBalances = peopleBalances,
                                needsNoteCount = needsNoteCount,
                                prefs = prefs,
                                privacyMasked = privacyMasked,
                                onOpenQuickAdd = { quickAddInitialType = it },
                                onOpenCaptureHub = { overlayRoute = OverlayRoute.CAPTURE_HUB },
                                onNavigateToLedger = { acctId ->
                                    ledgerJumpNonce += 1L
                                    ledgerJumpRequest = LedgerJumpRequest(
                                        nonce = ledgerJumpNonce,
                                        accountId = acctId,
                                    )
                                    returnTabAfterJump = NagareTab.HOME
                                    activeTab = NagareTab.LEDGER
                                },
                                onNavigateToVault = { showPeople ->
                                    vaultJumpToPeople = showPeople
                                    activeTab = NagareTab.VAULT
                                },
                                onSelectTransaction = { selectedTransaction = it },
                            )
                            NagareTab.LEDGER -> LedgerScreen(
                                listState = ledgerListState,
                                ledgerRepo = ledgerRepo,
                                accounts = accounts,
                                categories = categories,
                                jumpRequest = ledgerJumpRequest,
                                onClearExternalFilter = { ledgerJumpRequest = null },
                                prefs = prefs,
                                privacyMasked = privacyMasked,
                                onOpenQuickAdd = { quickAddInitialType = it },
                                onSelectTransaction = { selectedTransaction = it },
                                onDeleteWithUndo = ::handleDeleteWithUndo,
                                onShowMessage = ::showToast,
                            )
                            NagareTab.INSIGHTS -> InsightsScreen(
                                listState = insightsListState,
                                ledgerRepo = ledgerRepo,
                                accounts = accounts,
                                prefs = prefs,
                                privacyMasked = privacyMasked,
                                onOpenQuickAdd = { quickAddInitialType = it },
                                onDrillDownToLedger = { req ->
                                    ledgerJumpNonce += 1L
                                    ledgerJumpRequest = LedgerJumpRequest(
                                        nonce = ledgerJumpNonce,
                                        accountId = req.accountId,
                                        categoryId = req.categoryId,
                                        categoryName = req.categoryName,
                                        typeFilter = req.typeFilter,
                                        customStartEpochMs = req.startEpochMs,
                                        customEndExclusiveEpochMs = req.endExclusiveEpochMs,
                                        customDateLabel = req.periodLabel,
                                    )
                                    returnTabAfterJump = NagareTab.INSIGHTS
                                    activeTab = NagareTab.LEDGER
                                },
                            )
                            NagareTab.VAULT -> VaultScreen(
                                listState = vaultListState,
                                ledgerRepo = ledgerRepo,
                                accounts = accounts,
                                peopleBalances = peopleBalances,
                                initialShowPeople = vaultJumpToPeople,
                                onConsumedInitialTab = { vaultJumpToPeople = false },
                                prefs = prefs,
                                privacyMasked = privacyMasked,
                                onOpenQuickAdd = { quickAddInitialType = it },
                                onShowMessage = ::showToast,
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = overlayRoute == OverlayRoute.CAPTURE_HUB,
            enter = slideInHorizontally(tween(180)) { it / 4 } + fadeIn(tween(150)),
            exit = slideOutHorizontally(tween(160)) { it / 4 } + fadeOut(tween(120)),
        ) {
            CaptureHubScreen(
                container = container,
                categories = categories,
                groupingStyle = prefs.groupingStyle,
                snackbarHostState = snackbarHostState,
                onDeleteWithUndo = ::handleDeleteWithUndo,
                onShowMessage = ::showToast,
                onBack = { overlayRoute = OverlayRoute.NONE },
            )
        }

        AnimatedVisibility(
            visible = overlayRoute == OverlayRoute.SETTINGS,
            enter = slideInHorizontally(tween(180)) { it / 4 } + fadeIn(tween(150)),
            exit = slideOutHorizontally(tween(160)) { it / 4 } + fadeOut(tween(120)),
        ) {
            SettingsScreen(
                container = container,
                prefs = prefs,
                snackbarHostState = snackbarHostState,
                onSetThemeMode = onSetThemeMode,
                onSetPrivacyOnLaunch = onSetPrivacyOnLaunch,
                onSetGroupingStyle = onSetGroupingStyle,
                onSetShowZeroDecimals = onSetShowZeroDecimals,
                onShowMessage = ::showToast,
                onDataRestored = {
                    ledgerJumpNonce += 1L
                    ledgerJumpRequest = LedgerJumpRequest(nonce = ledgerJumpNonce)
                },
                onBack = { overlayRoute = OverlayRoute.NONE },
            )
        }
    }

    quickAddInitialType?.let { initialType ->
        QuickAddSheet(
            initialType = initialType,
            accounts = accounts,
            categories = categories,
            people = people,
            ledgerRepo = ledgerRepo,
            groupingStyle = prefs.groupingStyle,
            onDismiss = { quickAddInitialType = null },
            onSaved = { msg ->
                quickAddInitialType = null
                showToast(msg)
            },
        )
    }

    selectedTransaction?.let { txn ->
        TransactionDetailSheet(
            txn = txn,
            categories = categories,
            groupingStyle = prefs.groupingStyle,
            privacyMasked = privacyMasked,
            onDismiss = { selectedTransaction = null },
            onSaveNoteAndCategory = { txnId, note, catId ->
                scope.launch {
                    ledgerRepo.updateTransactionNote(
                        transactionId = txnId,
                        note = note,
                        categoryId = catId,
                        updateCategory = true,
                        clearNeedsNote = true,
                    )
                    selectedTransaction = null
                    showToast("Updated note & category")
                }
            },
            onDelete = { txnId ->
                val target = selectedTransaction
                selectedTransaction = null
                if (target != null && target.id == txnId) {
                    handleDeleteWithUndo(target)
                }
            },
        )
    }
}
