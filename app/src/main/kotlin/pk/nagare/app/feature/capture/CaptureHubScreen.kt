package pk.nagare.app.feature.capture

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import pk.nagare.app.app.AppContainer
import pk.nagare.app.platform.capture.CaptureOutcome
import pk.nagare.app.platform.sms.BackfillScanSummary
import pk.nagare.app.platform.sms.SmsInboxBackfillScanner
import pk.nagare.app.ui.components.NagareCard
import pk.nagare.app.ui.components.NagareEmptyState
import pk.nagare.app.ui.components.NagareMoneyText
import pk.nagare.app.ui.components.NagareSectionHeader
import pk.nagare.app.ui.components.NagareStatusPill
import pk.nagare.app.ui.theme.NagareThemeTokens
import pk.nagare.core.database.dao.TransactionSummaryRow
import pk.nagare.core.database.entity.CategoryEntity
import pk.nagare.core.database.entity.SmsRuleEntity
import pk.nagare.core.model.CaptureSource
import pk.nagare.core.model.MoneyFormatter
import pk.nagare.core.model.NumberGroupingStyle
import pk.nagare.core.model.TransactionType
import pk.nagare.core.model.UlidGenerator
import pk.nagare.core.sms.CustomRuleSpec
import pk.nagare.core.sms.PakistaniSmsParser
import pk.nagare.core.sms.ProviderCode
import pk.nagare.core.sms.RawSmsInput
import pk.nagare.core.sms.SmsParseResult

private val CaptureTabs = listOf("Review", "Rules", "Simulator")
private val KarachiZone = ZoneId.of("Asia/Karachi")
private val ReviewTimeFormatter = DateTimeFormatter.ofPattern("dd MMM · hh:mm a")

private data class SimulatorPreset(
    val label: String,
    val sender: String,
    val body: String,
)

private val SimulatorPresets = listOf(
    SimulatorPreset(
        label = "Meezan Internet",
        sender = "8079",
        body = "PKR 5,600.00 charged at OPENAI CHATGPT as internet purchase, from A/C xxx1475 on 14-Dec-26 at 10:13",
    ),
    SimulatorPreset(
        label = "Meezan IBFT + Fee",
        sender = "8079",
        body = "PKR 8,500 sent to BILAL AHMED JAZZCASH-xxx3590 from A/C xxx1475 on 14-Dec-26 at 09:15 Fee: Rs. 23.44 TID:44556677",
    ),
    SimulatorPreset(
        label = "JazzCash Send",
        sender = "8558",
        body = "Rs 3,450 sent to USMAN TARIQ, A/C: 03001234567 on 14/12/2026 at 14:19:56. Fee: Rs 10.50, TID:998877665544 via IBFT",
    ),
    SimulatorPreset(
        label = "JazzCash Receive",
        sender = "8558",
        body = "Rs 12,000 received from ALI ZAHID, A/C: *******1234 on 14/12/2026 at 13:42:58. TID:776655443322 via JazzCash",
    ),
    SimulatorPreset(
        label = "Easypaisa (3737)",
        sender = "3737",
        body = "Rs. 2,400.00 paid to K-Electric Bill via Easypaisa. Fee: Rs. 0.00. New Balance: Rs. 15,820.00. TID: 5544332211",
    ),
    SimulatorPreset(
        label = "SadaPay Alert",
        sender = "SadaPay",
        body = "You spent Rs. 1,850 at Foodpanda using your SadaPay card. Available Balance: Rs. 9,420",
    ),
    SimulatorPreset(
        label = "HBL ATM",
        sender = "HBL",
        body = "PKR 10,000.00 withdrawn at ATM Gulberg from A/C XXXX4821. Fee: Rs. 23.44. Avl Bal: PKR 42,310.50. Ref: 889900",
    ),
    SimulatorPreset(
        label = "JazzCash Promo",
        sender = "8558",
        body = "Rs. 50,000 tak ka loan hasil karein! Aasani se cash loan ke liye JazzCash App use karein ya *786*4# dial karein!",
    ),
)

private data class BuiltInProviderSummary(
    val title: String,
    val description: String,
    val requiresNotificationAccess: Boolean = false,
)

private val BuiltInProviderSummaries = listOf(
    BuiltInProviderSummary(
        title = "Meezan Bank (8079)",
        description = "Internet/POS purchases, Raast in/out, IBFT + fees, debits, reversals & app push",
    ),
    BuiltInProviderSummary(
        title = "JazzCash (8558)",
        description = "IBFT/Raast/JazzCash send & receive, fees, TIDs, Urdu/English, ReadyCash promo rejection",
    ),
    BuiltInProviderSummary(
        title = "Easypaisa (3737)",
        description = "Send, receive, bill pay, mobile load, till payments & balance extraction",
    ),
    BuiltInProviderSummary(
        title = "HBL · UBL · Alfalah · MCB · ABL · SCB",
        description = "POS card swipes, ATM Bank→Cash transfers, IBFT/Raast, WHT/FED fees, FX spends",
    ),
    BuiltInProviderSummary(
        title = "SadaPay & NayaPay",
        description = "Real-time app push notifications (requires Notification Access)",
        requiresNotificationAccess = true,
    ),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptureHubScreen(
    container: AppContainer,
    categories: List<CategoryEntity>,
    groupingStyle: NumberGroupingStyle,
    snackbarHostState: SnackbarHostState,
    onDeleteWithUndo: (TransactionSummaryRow) -> Unit,
    onShowMessage: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val clipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val semantic = NagareThemeTokens.semantic

    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    var showAddRuleSheet by rememberSaveable { mutableStateOf(false) }

    val needsNoteTxns by remember { container.ledgerRepository.observeTransactions(needsNoteOnly = true, limit = 100) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val customRules by remember { container.database.captureDao().observeSmsRules() }
        .collectAsStateWithLifecycle(initialValue = emptyList())

    // Live permission states refreshed on every ON_RESUME (e.g. returning from Android Settings / App Info)
    var hasReceiveSms by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var hasReadSms by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var hasNotifAccess by remember {
        mutableStateOf(
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName),
        )
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasReceiveSms = ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
                hasReadSms = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
                hasNotifAccess = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val smsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        hasReceiveSms = results[Manifest.permission.RECEIVE_SMS] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
        hasReadSms = results[Manifest.permission.READ_SMS] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
        if (hasReceiveSms) {
            onShowMessage("SMS capture permission granted")
        } else {
            onShowMessage("If greyed out on Android 14+, tap App Info → ⋮ → Allow restricted settings")
        }
    }

    // Backfill & Simulator in-flight guards
    var isScanningBackfill by remember { mutableStateOf(false) }
    var isImportingBackfill by remember { mutableStateOf(false) }
    var isImportingSim by remember { mutableStateOf(false) }
    var backfillSummary by remember { mutableStateOf<BackfillScanSummary?>(null) }

    // Simulator state
    var simSender by rememberSaveable { mutableStateOf(SimulatorPresets.first().sender) }
    var simBody by rememberSaveable { mutableStateOf(SimulatorPresets.first().body) }
    val customRuleSpecs = remember(customRules) {
        customRules.filter { it.enabled }.mapNotNull { r ->
            val t = runCatching { TransactionType.valueOf(r.transactionType) }.getOrNull() ?: return@mapNotNull null
            CustomRuleSpec(r.id, r.name, r.providerCode, r.senderPattern, r.bodyRegex, t, r.defaultAccountId, r.defaultCategoryId, r.defaultNote)
        }
    }
    val simResult = remember(simSender, simBody, customRuleSpecs) {
        if (simBody.isBlank()) {
            null
        } else {
            PakistaniSmsParser.parse(
                RawSmsInput(simSender, simBody, System.currentTimeMillis(), CaptureSource.SIMULATOR),
                customRuleSpecs,
            )
        }
    }

    val liveStatusLabel = when {
        hasReceiveSms && hasNotifAccess -> "SMS + Alerts"
        hasReceiveSms -> "SMS Active"
        hasNotifAccess -> "Alerts Active"
        else -> "Setup Needed"
    }
    val liveStatusActive = hasReceiveSms || hasNotifAccess

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                title = { Text("SMS Capture Hub") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding()),
        ) {
            // Pinned 3-tab segmented switcher
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                CaptureTabs.forEachIndexed { idx, label ->
                    val title = if (idx == 0 && needsNoteTxns.isNotEmpty()) "$label (${needsNoteTxns.size})" else label
                    SegmentedButton(
                        selected = tabIndex == idx,
                        onClick = { tabIndex = idx },
                        shape = SegmentedButtonDefaults.itemShape(idx, CaptureTabs.size),
                        colors = NagareThemeTokens.segmentedButtonColors(),
                        icon = {},
                    ) {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding(),
                contentPadding = PaddingValues(
                    top = 6.dp,
                    bottom = innerPadding.calculateBottomPadding() + 28.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (tabIndex) {
                    // ==================== TAB 1: REVIEW & CAPTURE SETUP ====================
                    0 -> {
                        // Show pending Needs Note items FIRST so the user can annotate & tap Done immediately!
                        if (needsNoteTxns.isNotEmpty()) {
                            item(key = "queue_hdr", contentType = "header") {
                                NagareSectionHeader(
                                    title = "NEEDS NOTE (${needsNoteTxns.size})",
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                            items(needsNoteTxns, key = { it.id }, contentType = { "review_card" }) { txn ->
                                NeedsNoteReviewCard(
                                    txn = txn,
                                    categories = categories,
                                    groupingStyle = groupingStyle,
                                    onSave = { note, catId ->
                                        scope.launch {
                                            container.ledgerRepository.updateTransactionNote(
                                                transactionId = txn.id,
                                                note = note,
                                                categoryId = catId,
                                                updateCategory = true,
                                                clearNeedsNote = true,
                                            )
                                            onShowMessage("Annotated ${txn.merchant ?: txn.accountName}")
                                        }
                                    },
                                    onDelete = { onDeleteWithUndo(txn) },
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                        }

                        item(key = "perm_card", contentType = "permissions") {
                            NagareCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(Icons.Outlined.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        Text("Live Capture Status", style = MaterialTheme.typography.titleSmall)
                                    }
                                    NagareStatusPill(
                                        text = liveStatusLabel,
                                        containerColor = if (liveStatusActive) semantic.inflowContainer else semantic.attentionContainer,
                                        contentColor = if (liveStatusActive) semantic.inflow else semantic.attention,
                                    )
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            smsPermissionLauncher.launch(
                                                arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS),
                                            )
                                        },
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                        shape = RoundedCornerShape(12.dp),
                                    ) {
                                        Icon(Icons.Outlined.Sms, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.size(6.dp))
                                        Text(if (hasReceiveSms) "SMS Granted" else "Allow SMS", maxLines = 1)
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            runCatching {
                                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                            }
                                        },
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                        shape = RoundedCornerShape(12.dp),
                                    ) {
                                        Icon(Icons.Outlined.NotificationsActive, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.size(6.dp))
                                        Text(if (hasNotifAccess) "Notifs On" else "App Alerts", maxLines = 1)
                                    }
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "Realme / Android 14+: allow Restricted Settings & Battery Unrestricted in App Info.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = {
                                            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                                data = Uri.fromParts("package", context.packageName, null)
                                            }
                                            runCatching { context.startActivity(intent) }
                                        },
                                    ) {
                                        Text("App Info")
                                    }
                                }
                            }
                        }

                        // Historical SMS Backfill Scanner Card
                        item(key = "backfill_card", contentType = "backfill") {
                            NagareCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(Icons.Outlined.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Scan Old SMS Inbox", style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            "Dry-run preview before importing (skips OTPs, promos & duplicates)",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(7 to "7 Days", 30 to "30 Days", 90 to "90 Days").forEach { (days, label) ->
                                        OutlinedButton(
                                            enabled = !isScanningBackfill && !isImportingBackfill,
                                            onClick = {
                                                if (!hasReadSms) {
                                                    smsPermissionLauncher.launch(
                                                        arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS),
                                                    )
                                                    return@OutlinedButton
                                                }
                                                isScanningBackfill = true
                                                scope.launch {
                                                    runCatching {
                                                        SmsInboxBackfillScanner.scanDryRun(
                                                            context = context,
                                                            db = container.database,
                                                            daysBack = days,
                                                            customRules = customRuleSpecs,
                                                        )
                                                    }.onSuccess { summary ->
                                                        backfillSummary = summary
                                                    }.onFailure { err ->
                                                        onShowMessage(err.message ?: "Scan failed")
                                                    }
                                                    isScanningBackfill = false
                                                }
                                            },
                                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                                            shape = RoundedCornerShape(10.dp),
                                            contentPadding = PaddingValues(horizontal = 6.dp),
                                        ) {
                                            Text(label, maxLines = 1)
                                        }
                                    }
                                }

                                if (isScanningBackfill) {
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                        Text("Scanning inbox...", style = MaterialTheme.typography.bodySmall)
                                    }
                                }

                                backfillSummary?.let { summary ->
                                    Spacer(modifier = Modifier.height(12.dp))
                                    HorizontalDivider(color = semantic.hairlineBorder)
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Text(
                                        text = "Scanned ${summary.totalScanned} SMS · ${summary.newCandidates.size} new · ${summary.duplicateCount} duplicate · ${summary.rejectedCount} filtered noise",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (summary.newCandidates.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(10.dp))
                                        Button(
                                            enabled = !isImportingBackfill,
                                            onClick = {
                                                if (isImportingBackfill) return@Button
                                                isImportingBackfill = true
                                                scope.launch {
                                                    runCatching {
                                                        var imported = 0
                                                        for (cand in summary.newCandidates) {
                                                            val res = container.captureIngestionService.ingestNow(cand.input)
                                                            if (res is CaptureOutcome.Imported) imported++
                                                        }
                                                        imported
                                                    }.onSuccess { imported ->
                                                        backfillSummary = null
                                                        onShowMessage("Imported $imported transactions from SMS inbox")
                                                    }.onFailure { err ->
                                                        onShowMessage(err.message ?: "Import failed")
                                                    }
                                                    isImportingBackfill = false
                                                }
                                            },
                                            modifier = Modifier.fillMaxWidth().height(48.dp),
                                            shape = RoundedCornerShape(12.dp),
                                        ) {
                                            if (isImportingBackfill) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(18.dp),
                                                    strokeWidth = 2.dp,
                                                    color = MaterialTheme.colorScheme.onPrimary,
                                                )
                                                Spacer(modifier = Modifier.size(8.dp))
                                                Text("Importing...")
                                            } else {
                                                Text("Import ${summary.newCandidates.size} New Transactions")
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (needsNoteTxns.isEmpty()) {
                            item(key = "inbox_zero", contentType = "empty") {
                                NagareEmptyState(
                                    icon = Icons.Outlined.MarkEmailRead,
                                    title = "All caught up",
                                    subtitle = "Every auto-captured SMS transaction has been annotated. Try the Simulator tab to test Meezan or JazzCash alerts.",
                                    primaryLabel = "Open Simulator",
                                    onPrimaryClick = { tabIndex = 2 },
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                        }
                    }

                    // ==================== TAB 2: RULES ====================
                    1 -> {
                        item(key = "builtin_hdr", contentType = "header") {
                            NagareSectionHeader(
                                title = "BUILT-IN PAKISTANI PACK (V1)",
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                        items(BuiltInProviderSummaries, key = { it.title }, contentType = { "provider_row" }) { provider ->
                            val needsNotif = provider.requiresNotificationAccess && !hasNotifAccess
                            NagareCard(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                contentPadding = PaddingValues(14.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = provider.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (needsNotif) {
                                        NagareStatusPill(
                                            text = "Needs Access",
                                            containerColor = semantic.attentionContainer,
                                            contentColor = semantic.attention,
                                            modifier = Modifier.clickable {
                                                runCatching {
                                                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                                }
                                            },
                                        )
                                    } else {
                                        NagareStatusPill("Active", semantic.inflowContainer, semantic.inflow)
                                    }
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = provider.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        item(key = "custom_hdr", contentType = "header") {
                            NagareSectionHeader(
                                title = "CUSTOM RULES (${customRules.size})",
                                modifier = Modifier.padding(horizontal = 16.dp),
                                trailing = {
                                    TextButton(onClick = { showAddRuleSheet = true }) {
                                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.size(4.dp))
                                        Text("Add Rule")
                                    }
                                },
                            )
                        }
                        if (customRules.isEmpty()) {
                            item(key = "custom_empty", contentType = "empty") {
                                NagareCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                                    Text(
                                        text = "No custom rules yet. Built-in rules cover Meezan, JazzCash, Easypaisa, HBL, UBL, Alfalah, MCB, ABL, SCB, SadaPay, and NayaPay. Add a custom regex rule anytime for any other bank.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        } else {
                            items(customRules, key = { it.id }, contentType = { "custom_rule" }) { rule ->
                                NagareCard(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    contentPadding = PaddingValues(14.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(rule.name, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                text = "Sender: ${rule.senderPattern.ifBlank { "Any" }} · ${rule.transactionType}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Text(
                                                text = rule.bodyRegex,
                                                style = NagareThemeTokens.numeric.smsMono,
                                                color = semantic.textMuted,
                                            )
                                        }
                                        IconButton(onClick = {
                                            scope.launch {
                                                container.database.captureDao().deleteSmsRule(rule.id)
                                                onShowMessage("Deleted rule: ${rule.name}")
                                            }
                                        }) {
                                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete rule", tint = semantic.outflow)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // ==================== TAB 3: LIVE SIMULATOR ====================
                    else -> {
                        item(key = "sim_presets", contentType = "presets") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                NagareSectionHeader(
                                    title = "LOAD PAKISTANI SAMPLE",
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    items(SimulatorPresets, key = { it.label }) { preset ->
                                        FilterChip(
                                            selected = simBody == preset.body,
                                            onClick = {
                                                simSender = preset.sender
                                                simBody = preset.body
                                            },
                                            colors = NagareThemeTokens.filterChipColors(),
                                            label = { Text(preset.label) },
                                        )
                                    }
                                }
                            }
                        }

                        item(key = "sim_inputs", contentType = "inputs") {
                            NagareCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                                OutlinedTextField(
                                    value = simSender,
                                    onValueChange = { simSender = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("Sender ID (e.g., 8079, 8558, 3737)") },
                                    singleLine = true,
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                OutlinedTextField(
                                    value = simBody,
                                    onValueChange = { simBody = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("Raw SMS / Notification Body") },
                                    minLines = 3,
                                    maxLines = 6,
                                    textStyle = NagareThemeTokens.numeric.smsMono,
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    TextButton(
                                        onClick = {
                                            val clip = clipboardManager.getText()?.text?.trim()
                                            if (!clip.isNullOrEmpty()) {
                                                simBody = clip
                                                onShowMessage("Pasted SMS from clipboard")
                                            } else {
                                                onShowMessage("Clipboard is empty")
                                            }
                                        },
                                    ) {
                                        Icon(Icons.Outlined.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.size(4.dp))
                                        Text("Paste")
                                    }
                                    TextButton(
                                        enabled = simBody.isNotEmpty(),
                                        onClick = { simBody = "" },
                                    ) {
                                        Icon(Icons.Outlined.Clear, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.size(4.dp))
                                        Text("Clear")
                                    }
                                }
                            }
                        }

                        simResult?.let { result ->
                            item(key = "sim_trace", contentType = "trace") {
                                NagareCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                                    when (result) {
                                        is SmsParseResult.Matched -> {
                                            val tx = result.transaction
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text("Parse Trace", style = MaterialTheme.typography.titleSmall)
                                                NagareStatusPill(
                                                    text = "Matched · ${tx.provider.displayName}",
                                                    containerColor = semantic.inflowContainer,
                                                    contentColor = semantic.inflow,
                                                )
                                            }
                                            Spacer(modifier = Modifier.height(10.dp))
                                            TraceRow("Type", tx.type.name)
                                            TraceRow("Amount", MoneyFormatter.format(tx.amountPaisa, groupingStyle = groupingStyle))
                                            if (tx.feePaisa > 0L) {
                                                TraceRow("Fee", MoneyFormatter.format(tx.feePaisa, groupingStyle = groupingStyle))
                                            }
                                            tx.reportedBalancePaisa?.let {
                                                TraceRow("Reported Balance", MoneyFormatter.format(it, groupingStyle = groupingStyle))
                                            }
                                            tx.merchantOrCounterparty?.let { TraceRow("Merchant / Person", it) }
                                            tx.externalRefId?.let { TraceRow("TID / Ref", it) }
                                            tx.accountHintLast4?.let { TraceRow("Account Last 4", "••$it") }
                                            TraceRow("Rule ID", tx.ruleId)

                                            Spacer(modifier = Modifier.height(14.dp))
                                            Button(
                                                enabled = !isImportingSim,
                                                onClick = {
                                                    if (isImportingSim) return@Button
                                                    isImportingSim = true
                                                    scope.launch {
                                                        runCatching {
                                                            container.captureIngestionService.ingestNow(
                                                                RawSmsInput(
                                                                    sender = simSender,
                                                                    body = simBody,
                                                                    receivedAtEpochMs = System.currentTimeMillis(),
                                                                    source = CaptureSource.SIMULATOR,
                                                                ),
                                                                allowDuplicateHash = true,
                                                            )
                                                        }.onSuccess { outcome ->
                                                            when (outcome) {
                                                                is CaptureOutcome.Imported ->
                                                                    onShowMessage("Imported ${MoneyFormatter.format(outcome.parsed.amountPaisa, groupingStyle = groupingStyle)} into ${outcome.accountName}")
                                                                is CaptureOutcome.Duplicate -> onShowMessage(outcome.reason)
                                                                is CaptureOutcome.Rejected -> onShowMessage("Rejected: ${outcome.reason}")
                                                                is CaptureOutcome.Unrecognized -> onShowMessage("Unrecognized SMS")
                                                            }
                                                        }.onFailure { err ->
                                                            onShowMessage(err.message ?: "Import failed")
                                                        }
                                                        isImportingSim = false
                                                    }
                                                },
                                                modifier = Modifier.fillMaxWidth().height(48.dp),
                                                shape = RoundedCornerShape(12.dp),
                                            ) {
                                                if (isImportingSim) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(18.dp),
                                                        strokeWidth = 2.dp,
                                                        color = MaterialTheme.colorScheme.onPrimary,
                                                    )
                                                    Spacer(modifier = Modifier.size(8.dp))
                                                    Text("Importing...")
                                                } else {
                                                    Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                                                    Spacer(modifier = Modifier.size(6.dp))
                                                    Text("Import to Live Ledger")
                                                }
                                            }
                                        }
                                        is SmsParseResult.Rejected -> {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text("Noise Filter Result", style = MaterialTheme.typography.titleSmall)
                                                NagareStatusPill("Rejected", semantic.outflowContainer, semantic.outflow)
                                            }
                                            Spacer(modifier = Modifier.height(8.dp))
                                            Text(
                                                text = "Reason: ${result.reason}",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = semantic.outflow,
                                            )
                                        }
                                        is SmsParseResult.Unrecognized -> {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text("Parse Trace", style = MaterialTheme.typography.titleSmall)
                                                NagareStatusPill("Unrecognized", semantic.attentionContainer, semantic.attention)
                                            }
                                            Spacer(modifier = Modifier.height(8.dp))
                                            Text(
                                                text = "Did not match a built-in rule. You can add a Custom Rule in the Rules tab.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddRuleSheet) {
        AddCustomRuleSheet(
            onDismiss = { showAddRuleSheet = false },
            onSave = { name, senderPat, bodyRegex, txnType ->
                scope.launch {
                    val now = System.currentTimeMillis()
                    container.database.captureDao().upsertSmsRule(
                        SmsRuleEntity(
                            id = UlidGenerator().nextId(),
                            name = name,
                            providerCode = ProviderCode.GENERIC_BANK.name,
                            enabled = true,
                            priority = 10,
                            senderPattern = senderPat,
                            bodyRegex = bodyRegex,
                            transactionType = txnType.name,
                            createdAtEpochMs = now,
                            updatedAtEpochMs = now,
                        ),
                    )
                    showAddRuleSheet = false
                    onShowMessage("Saved custom SMS rule: $name")
                }
            },
        )
    }
}

@Composable
private fun NeedsNoteReviewCard(
    txn: TransactionSummaryRow,
    categories: List<CategoryEntity>,
    groupingStyle: NumberGroupingStyle,
    onSave: (note: String?, categoryId: String?) -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = NagareThemeTokens.semantic
    // Keep note blank by default unless already set; merchant stays visible in title + placeholder
    var noteText by rememberSaveable(txn.id) { mutableStateOf(txn.note.orEmpty()) }
    var selectedCategoryId by rememberSaveable(txn.id) { mutableStateOf(txn.categoryId) }
    val relevantCats = remember(categories, txn.type, selectedCategoryId) {
        val kind = if (txn.type == TransactionType.INFLOW.name) "INCOME" else "EXPENSE"
        val filtered = categories.filter { it.kind == kind }
        // Place pre-selected category first so user immediately sees it selected without scrolling
        if (selectedCategoryId != null) {
            filtered.sortedByDescending { it.id == selectedCategoryId }
        } else {
            filtered
        }
    }
    val timeLabel = remember(txn.occurredAtEpochMs) {
        Instant.ofEpochMilli(txn.occurredAtEpochMs).atZone(KarachiZone).format(ReviewTimeFormatter)
    }
    val amountColor = when (txn.type) {
        TransactionType.INFLOW.name -> semantic.inflow
        TransactionType.TRANSFER.name -> semantic.transfer
        else -> semantic.outflow
    }
    val displayPaisa = when (txn.type) {
        TransactionType.OUTFLOW.name -> -(txn.amountPaisa + txn.feePaisa)
        else -> txn.amountPaisa
    }

    NagareCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${txn.accountName} · $timeLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = semantic.attention,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = txn.merchant ?: txn.type ?: "Captured Entry",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            NagareMoneyText(
                amountPaisa = displayPaisa,
                style = NagareThemeTokens.numeric.moneyRow,
                color = amountColor,
                showPlusForPositive = txn.type == TransactionType.INFLOW.name,
                groupingStyle = groupingStyle,
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedTextField(
            value = noteText,
            onValueChange = { noteText = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Add note / reason") },
            placeholder = { Text(txn.merchant ?: "What was this for?") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(
                onDone = { onSave(noteText.trim().ifEmpty { null }, selectedCategoryId) },
            ),
        )
        if ((txn.type == TransactionType.OUTFLOW.name || txn.type == TransactionType.INFLOW.name) && relevantCats.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(relevantCats, key = { it.id }) { cat ->
                    FilterChip(
                        selected = selectedCategoryId == cat.id,
                        onClick = { selectedCategoryId = cat.id },
                        colors = NagareThemeTokens.filterChipColors(),
                        label = { Text(cat.name) },
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onDelete) {
                Text("Delete", color = semantic.outflow)
            }
            Button(
                onClick = { onSave(noteText.trim().ifEmpty { null }, selectedCategoryId) },
                shape = RoundedCornerShape(10.dp),
            ) {
                Icon(Icons.Outlined.CheckCircleOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.size(6.dp))
                Text("Done")
            }
        }
    }
}

@Composable
private fun TraceRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = NagareThemeTokens.numeric.moneyMicro, color = MaterialTheme.colorScheme.onSurface)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddCustomRuleSheet(
    onDismiss: () -> Unit,
    onSave: (name: String, senderPattern: String, bodyRegex: String, type: TransactionType) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isDark = NagareThemeTokens.isDark
    var name by rememberSaveable { mutableStateOf("") }
    var senderPattern by rememberSaveable { mutableStateOf("") }
    var bodyRegex by rememberSaveable { mutableStateOf("""PKR (?<amount>[\d,.]+)""") }
    var txnType by rememberSaveable { mutableStateOf(TransactionType.OUTFLOW) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                val c = WindowCompat.getInsetsController(window, window.decorView)
                c.isAppearanceLightStatusBars = !isDark
                c.isAppearanceLightNavigationBars = !isDark
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Add Custom SMS Rule", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = name,
                onValueChange = { name = it; error = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Rule Name (e.g., Askari Bank Spend)") },
                singleLine = true,
            )
            OutlinedTextField(
                value = senderPattern,
                onValueChange = { senderPattern = it; error = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Sender Pattern (optional, e.g., ASKARI|8899)") },
                singleLine = true,
            )
            OutlinedTextField(
                value = bodyRegex,
                onValueChange = { bodyRegex = it; error = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Body Regex (use (?<amount>...) group)") },
                textStyle = NagareThemeTokens.numeric.smsMono,
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                listOf(TransactionType.OUTFLOW, TransactionType.INFLOW, TransactionType.TRANSFER).forEachIndexed { idx, t ->
                    SegmentedButton(
                        selected = txnType == t,
                        onClick = { txnType = t },
                        shape = SegmentedButtonDefaults.itemShape(idx, 3),
                        colors = NagareThemeTokens.segmentedButtonColors(),
                        icon = {},
                    ) { Text(t.name.lowercase().replaceFirstChar { it.uppercase() }) }
                }
            }
            error?.let { Text(it, color = NagareThemeTokens.semantic.outflow, style = MaterialTheme.typography.bodySmall) }
            Button(
                onClick = {
                    if (name.isBlank()) {
                        error = "Enter a rule name"
                        return@Button
                    }
                    if (senderPattern.isNotBlank() && runCatching { Regex(senderPattern) }.isFailure) {
                        error = "Invalid sender regex syntax"
                        return@Button
                    }
                    if (bodyRegex.isBlank() || runCatching { Regex(bodyRegex) }.isFailure) {
                        error = "Invalid body regex syntax"
                        return@Button
                    }
                    onSave(name.trim(), senderPattern.trim(), bodyRegex.trim(), txnType)
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("Save Rule")
            }
        }
    }
}
