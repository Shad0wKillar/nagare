package pk.nagare.app.feature.vault

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import kotlinx.coroutines.launch
import pk.nagare.app.data.UserPreferences
import pk.nagare.app.feature.entry.QuickAddType
import pk.nagare.app.ui.components.NagareCard
import pk.nagare.app.ui.components.NagareEmptyState
import pk.nagare.app.ui.components.NagareMoneyText
import pk.nagare.app.ui.components.NagareStatusPill
import pk.nagare.app.ui.theme.NagareThemeTokens
import pk.nagare.core.database.dao.AccountWithBalanceRow
import pk.nagare.core.database.dao.PersonBalanceRow
import pk.nagare.core.database.repository.NagareLedgerRepository
import pk.nagare.core.model.AccountKind
import pk.nagare.core.model.Money
import pk.nagare.core.model.MoneyFormatter
import pk.nagare.core.model.NumberGroupingStyle
import pk.nagare.core.model.UlidGenerator
import java.math.BigDecimal

private val VaultSegments = listOf("Accounts", "People & IOUs")
private val AccountKinds = AccountKind.entries

private fun accountKindDisplayName(kind: String): String = when (kind) {
    AccountKind.CASH.name -> "Cash"
    AccountKind.JAZZCASH.name -> "JazzCash"
    AccountKind.EASYPAISA.name -> "Easypaisa"
    AccountKind.BANK.name -> "Bank"
    AccountKind.CARD.name -> "Card"
    AccountKind.SAVINGS.name -> "Savings"
    else -> kind.lowercase().replaceFirstChar { it.uppercase() }
}

@Composable
fun VaultScreen(
    listState: LazyListState,
    ledgerRepo: NagareLedgerRepository,
    accounts: List<AccountWithBalanceRow>,
    peopleBalances: List<PersonBalanceRow>,
    initialShowPeople: Boolean,
    onConsumedInitialTab: () -> Unit,
    prefs: UserPreferences,
    privacyMasked: Boolean,
    onOpenQuickAdd: (QuickAddType) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = NagareThemeTokens.semantic
    val scope = rememberCoroutineScope()
    var segmentIndex by rememberSaveable { mutableIntStateOf(0) }
    var showAddAccountSheet by rememberSaveable { mutableStateOf(false) }
    var editingAccount by remember { mutableStateOf<AccountWithBalanceRow?>(null) }
    var settlingPerson by remember { mutableStateOf<PersonBalanceRow?>(null) }

    LaunchedEffect(initialShowPeople) {
        if (initialShowPeople) {
            segmentIndex = 1
            onConsumedInitialTab()
        }
    }

    val totalLiquid = remember(accounts) { accounts.sumOf { it.balancePaisa } }
    val totalOwedToYou = remember(peopleBalances) { peopleBalances.filter { it.netPaisa > 0L }.sumOf { it.netPaisa } }
    val totalYouOwe = remember(peopleBalances) { peopleBalances.filter { it.netPaisa < 0L }.sumOf { -it.netPaisa } }
    val sortedPeople = remember(peopleBalances) {
        peopleBalances.sortedByDescending { kotlin.math.abs(it.netPaisa) }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "vault_toggle", contentType = "toggle") {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                VaultSegments.forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = segmentIndex == idx,
                        onClick = { segmentIndex = idx },
                        shape = SegmentedButtonDefaults.itemShape(idx, VaultSegments.size),
                        colors = NagareThemeTokens.segmentedButtonColors(),
                        icon = {},
                    ) {
                        Text(label)
                    }
                }
            }
        }

        if (segmentIndex == 0) {
            // Accounts Summary + Actions
            item(key = "accounts_header", contentType = "summary") {
                NagareCard {
                    Text(
                        text = "TOTAL LIQUID ASSETS",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    NagareMoneyText(
                        amountPaisa = totalLiquid,
                        style = NagareThemeTokens.numeric.moneyCard,
                        groupingStyle = prefs.groupingStyle,
                        privacyMasked = privacyMasked,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = { onOpenQuickAdd(QuickAddType.TRANSFER) },
                            modifier = Modifier.weight(1f).height(48.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Outlined.SwapHoriz, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("Transfer")
                        }
                        OutlinedButton(
                            onClick = { showAddAccountSheet = true },
                            modifier = Modifier.weight(1f).height(48.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(4.dp))
                            Text("Account")
                        }
                    }
                }
            }

            items(accounts, key = { it.id }, contentType = { "account_card" }) { acct ->
                val icon = when (acct.kind) {
                    AccountKind.CASH.name -> Icons.Outlined.Payments
                    AccountKind.JAZZCASH.name, AccountKind.EASYPAISA.name -> Icons.Outlined.PhoneAndroid
                    else -> Icons.Outlined.AccountBalance
                }
                val drift = acct.driftPaisa
                NagareCard(
                    onClick = { editingAccount = acct },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(42.dp),
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = acct.name,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = buildString {
                                    append(accountKindDisplayName(acct.kind))
                                    acct.maskedIdentifier?.let { append(" · ••$it") }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        NagareMoneyText(
                            amountPaisa = acct.balancePaisa,
                            style = NagareThemeTokens.numeric.moneyCard,
                            groupingStyle = prefs.groupingStyle,
                            privacyMasked = privacyMasked,
                        )
                    }

                    if (drift != null) {
                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = semantic.hairlineBorder)
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    when {
                        drift != null && drift != 0L -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.WarningAmber,
                                        contentDescription = null,
                                        tint = semantic.attention,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    val driftStr = if (privacyMasked) {
                                        "Rs.\u00A0•••••"
                                    } else {
                                        MoneyFormatter.format(drift, showPlusForPositive = true, groupingStyle = prefs.groupingStyle)
                                    }
                                    Text(
                                        text = "SMS Δ $driftStr",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = semantic.attention,
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        val target = acct.lastBankReportedBalancePaisa ?: return@TextButton
                                        scope.launch {
                                            runCatching { ledgerRepo.reconcileAccountBalance(acct.id, target) }
                                                .onSuccess { onShowMessage("Reconciled ${acct.name} to bank SMS balance") }
                                                .onFailure { err -> onShowMessage(err.message ?: "Reconcile failed") }
                                        }
                                    },
                                ) {
                                    Text("Reconcile")
                                }
                            }
                        }
                        drift == 0L -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.CheckCircleOutline,
                                    contentDescription = null,
                                    tint = semantic.inflow,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "Matches latest bank SMS balance",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = semantic.inflow,
                                )
                            }
                        }
                        else -> Unit
                    }
                }
            }
        } else {
            // People & IOUs Summary
            item(key = "iou_summary", contentType = "iou_summary") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    NagareCard(
                        modifier = Modifier.weight(1f),
                        containerColor = semantic.iouReceivableContainer,
                        borderColor = semantic.iouReceivable.copy(alpha = 0.3f),
                    ) {
                        Text(
                            text = "OWED TO YOU",
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.iouReceivable,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        NagareMoneyText(
                            amountPaisa = totalOwedToYou,
                            style = NagareThemeTokens.numeric.moneyCard,
                            color = semantic.iouReceivable,
                            showZeroDecimals = false,
                            groupingStyle = prefs.groupingStyle,
                            privacyMasked = privacyMasked,
                        )
                    }
                    NagareCard(
                        modifier = Modifier.weight(1f),
                        containerColor = semantic.iouPayableContainer,
                        borderColor = semantic.iouPayable.copy(alpha = 0.3f),
                    ) {
                        Text(
                            text = "YOU OWE",
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.iouPayable,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        NagareMoneyText(
                            amountPaisa = totalYouOwe,
                            style = NagareThemeTokens.numeric.moneyCard,
                            color = semantic.iouPayable,
                            showZeroDecimals = false,
                            groupingStyle = prefs.groupingStyle,
                            privacyMasked = privacyMasked,
                        )
                    }
                }
            }

            if (sortedPeople.isEmpty()) {
                item(key = "people_empty", contentType = "empty") {
                    NagareEmptyState(
                        icon = Icons.Outlined.Group,
                        title = "No open IOUs",
                        subtitle = "Track who owes you and whom you owe from split cash or JazzCash payments, with 1-tap partial or full settlements.",
                        primaryLabel = "Record IOU",
                        onPrimaryClick = { onOpenQuickAdd(QuickAddType.IOU) },
                    )
                }
            } else {
                items(sortedPeople, key = { it.id }, contentType = { "person_card" }) { person ->
                    val net = person.netPaisa
                    NagareCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = if (net >= 0L) semantic.iouReceivableContainer else semantic.iouPayableContainer,
                                modifier = Modifier.size(42.dp),
                            ) {
                                BoxCenterText(
                                    text = person.displayName.take(1).uppercase(),
                                    color = if (net >= 0L) semantic.iouReceivable else semantic.iouPayable,
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(person.displayName, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = when {
                                        net > 0L -> "Owes you"
                                        net < 0L -> "You owe"
                                        else -> "All settled"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = when {
                                        net > 0L -> semantic.iouReceivable
                                        net < 0L -> semantic.iouPayable
                                        else -> semantic.inflow
                                    },
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                NagareMoneyText(
                                    amountPaisa = kotlin.math.abs(net),
                                    style = NagareThemeTokens.numeric.moneyRow,
                                    color = when {
                                        net > 0L -> semantic.iouReceivable
                                        net < 0L -> semantic.iouPayable
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    groupingStyle = prefs.groupingStyle,
                                    privacyMasked = privacyMasked,
                                )
                                if (person.receivablePaisa > 0L || person.payablePaisa > 0L) {
                                    TextButton(
                                        onClick = { settlingPerson = person },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text("Settle Up")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddAccountSheet) {
        AddAccountSheet(
            onDismiss = { showAddAccountSheet = false },
            onCreate = { name, kind, openingPaisa, maskedId ->
                scope.launch {
                    ledgerRepo.createAccount(
                        name = name,
                        kind = kind,
                        openingBalancePaisa = openingPaisa,
                        maskedIdentifier = maskedId,
                    )
                    showAddAccountSheet = false
                    onShowMessage("Added account: $name")
                }
            },
        )
    }

    editingAccount?.let { acct ->
        EditAccountSheet(
            account = acct,
            canArchive = accounts.size > 1,
            groupingStyle = prefs.groupingStyle,
            onDismiss = { editingAccount = null },
            onSave = { newName, maskedId, adjustedBalancePaisa ->
                scope.launch {
                    runCatching {
                        ledgerRepo.updateAccount(acct.id, newName, acct.institutionCode, maskedId)
                        if (adjustedBalancePaisa != null && adjustedBalancePaisa != acct.balancePaisa) {
                            ledgerRepo.reconcileAccountBalance(
                                accountId = acct.id,
                                targetBalancePaisa = adjustedBalancePaisa,
                                note = "Manual balance adjustment for $newName",
                            )
                        }
                    }.onSuccess {
                        editingAccount = null
                        onShowMessage("Updated $newName")
                    }.onFailure { err ->
                        onShowMessage(err.message ?: "Failed to update account")
                    }
                }
            },
            onArchive = {
                scope.launch {
                    runCatching { ledgerRepo.setAccountArchived(acct.id, archived = true) }
                        .onSuccess {
                            editingAccount = null
                            onShowMessage("Archived ${acct.name}")
                        }
                        .onFailure { err -> onShowMessage(err.message ?: "Archive failed") }
                }
            },
        )
    }

    settlingPerson?.let { person ->
        SettleIouSheet(
            person = person,
            accounts = accounts,
            groupingStyle = prefs.groupingStyle,
            onDismiss = { settlingPerson = null },
            onConfirmSettle = { accountId, amountPaisa, receiving, commandId ->
                scope.launch {
                    runCatching {
                        ledgerRepo.recordIouSettlement(
                            accountId = accountId,
                            personId = person.id,
                            amountPaisa = amountPaisa,
                            receivingRepayment = receiving,
                            commandId = commandId,
                        )
                    }.onSuccess {
                        settlingPerson = null
                        onShowMessage("Settled ${MoneyFormatter.format(amountPaisa, groupingStyle = prefs.groupingStyle)} with ${person.displayName}")
                    }.onFailure { err ->
                        onShowMessage(err.message ?: "Settlement failed")
                    }
                }
            },
        )
    }
}

@Composable
private fun BoxCenterText(text: String, color: androidx.compose.ui.graphics.Color) {
    Row(
        modifier = Modifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(text = text, style = MaterialTheme.typography.titleMedium, color = color)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AddAccountSheet(
    onDismiss: () -> Unit,
    onCreate: (name: String, kind: AccountKind, openingPaisa: Long, maskedId: String?) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isDark = NagareThemeTokens.isDark
    var name by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(AccountKind.BANK) }
    var openingText by rememberSaveable { mutableStateOf("") }
    var maskedId by rememberSaveable { mutableStateOf("") }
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
                val c = WindowCompat.getInsetsController(window, view)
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
            Text("Add Account / Wallet", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = name,
                onValueChange = { name = it; error = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Account Name (e.g., Meezan Bank, SadaPay)") },
                singleLine = true,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AccountKinds.forEach { k ->
                    FilterChip(
                        selected = kind == k,
                        onClick = { kind = k },
                        colors = NagareThemeTokens.filterChipColors(),
                        label = { Text(accountKindDisplayName(k.name)) },
                    )
                }
            }
            OutlinedTextField(
                value = openingText,
                onValueChange = { openingText = it; error = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Opening Balance PKR (optional)") },
                placeholder = { Text("0.00") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            OutlinedTextField(
                value = maskedId,
                onValueChange = { maskedId = it.take(4) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Last 4 digits (optional, helps SMS matching)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            error?.let { Text(it, color = NagareThemeTokens.semantic.outflow, style = MaterialTheme.typography.bodySmall) }
            Button(
                onClick = {
                    if (name.isBlank()) {
                        error = "Enter an account name"
                        return@Button
                    }
                    val openingPaisa = if (openingText.isBlank()) {
                        0L
                    } else {
                        runCatching { Money.parseDecimal(openingText.trim()).amountPaisa }.getOrElse {
                            error = "Invalid opening balance format"
                            return@Button
                        }
                    }
                    onCreate(name.trim(), kind, openingPaisa, maskedId.trim().ifEmpty { null })
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("Create Account")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditAccountSheet(
    account: AccountWithBalanceRow,
    canArchive: Boolean,
    groupingStyle: NumberGroupingStyle,
    onDismiss: () -> Unit,
    onSave: (name: String, maskedId: String?, adjustedBalancePaisa: Long?) -> Unit,
    onArchive: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isDark = NagareThemeTokens.isDark
    var name by rememberSaveable(account.id) { mutableStateOf(account.name) }
    var maskedId by rememberSaveable(account.id) { mutableStateOf(account.maskedIdentifier.orEmpty()) }
    var targetBalanceText by rememberSaveable(account.id) {
        mutableStateOf(BigDecimal.valueOf(account.balancePaisa, 2).toPlainString())
    }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmArchive by rememberSaveable { mutableStateOf(false) }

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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Edit ${account.name}", style = MaterialTheme.typography.titleMedium)
                if (canArchive) {
                    TextButton(onClick = { confirmArchive = true }) {
                        Text("Archive", color = NagareThemeTokens.semantic.outflow)
                    }
                }
            }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it; error = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Account Name") },
                singleLine = true,
            )
            OutlinedTextField(
                value = maskedId,
                onValueChange = { maskedId = it.take(4) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Last 4 digits (optional)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            OutlinedTextField(
                value = targetBalanceText,
                onValueChange = { targetBalanceText = it; error = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Current Actual Balance (PKR)") },
                supportingText = {
                    Text("Changing this posts a clean reconciliation adjustment. Current: ${MoneyFormatter.format(account.balancePaisa, groupingStyle = groupingStyle)}")
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            error?.let { Text(it, color = NagareThemeTokens.semantic.outflow, style = MaterialTheme.typography.bodySmall) }
            Button(
                onClick = {
                    if (name.isBlank()) {
                        error = "Account name cannot be blank"
                        return@Button
                    }
                    val targetPaisa = runCatching { Money.parseDecimal(targetBalanceText.trim()).amountPaisa }.getOrElse {
                        error = "Invalid balance amount"
                        return@Button
                    }
                    onSave(name.trim(), maskedId.trim().ifEmpty { null }, targetPaisa)
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("Save Account")
            }
        }
    }

    if (confirmArchive) {
        AlertDialog(
            onDismissRequest = { confirmArchive = false },
            title = { Text("Archive ${account.name}?") },
            text = {
                Text(
                    "History stays intact, but ${account.name} will be hidden from Quick-Add pickers." +
                        if (account.balancePaisa != 0L) " Current balance is ${MoneyFormatter.format(account.balancePaisa, groupingStyle = groupingStyle)}." else "",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmArchive = false
                    onArchive()
                }) {
                    Text("Archive", color = NagareThemeTokens.semantic.outflow)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmArchive = false }) { Text("Cancel") }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SettleIouSheet(
    person: PersonBalanceRow,
    accounts: List<AccountWithBalanceRow>,
    groupingStyle: NumberGroupingStyle,
    onDismiss: () -> Unit,
    onConfirmSettle: (accountId: String, amountPaisa: Long, receivingRepayment: Boolean, commandId: String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isDark = NagareThemeTokens.isDark
    val hasBothDirections = person.receivablePaisa > 0L && person.payablePaisa > 0L
    var receiving by rememberSaveable(person.id) { mutableStateOf(person.receivablePaisa >= person.payablePaisa) }
    val openPaisa = if (receiving) person.receivablePaisa else person.payablePaisa

    val commandId = rememberSaveable(person.id, receiving) { UlidGenerator().nextId() }
    var amountText by rememberSaveable(person.id, receiving) {
        mutableStateOf(BigDecimal.valueOf(openPaisa, 2).toPlainString())
    }
    var selectedAccountId by rememberSaveable(person.id) {
        mutableStateOf(accounts.firstOrNull()?.id.orEmpty())
    }
    var isSaving by remember { mutableStateOf(false) }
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
            Text(
                text = if (receiving) "${person.displayName} is paying you" else "You are paying ${person.displayName}",
                style = MaterialTheme.typography.titleMedium,
            )
            if (hasBothDirections) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = receiving,
                        onClick = { receiving = true },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                        colors = NagareThemeTokens.segmentedButtonColors(),
                        icon = {},
                    ) { Text("They pay you") }
                    SegmentedButton(
                        selected = !receiving,
                        onClick = { receiving = false },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                        colors = NagareThemeTokens.segmentedButtonColors(),
                        icon = {},
                    ) { Text("You pay them") }
                }
            }
            OutlinedTextField(
                value = amountText,
                onValueChange = { amountText = it; error = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Settlement Amount (PKR)") },
                supportingText = {
                    Text("Open principal: ${MoneyFormatter.format(openPaisa, groupingStyle = groupingStyle)} (editable for partial settlement)")
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            Text(
                text = if (receiving) "Deposit into account:" else "Pay from account:",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                accounts.forEach { acct ->
                    FilterChip(
                        selected = selectedAccountId == acct.id,
                        onClick = { selectedAccountId = acct.id },
                        colors = NagareThemeTokens.filterChipColors(),
                        label = { Text(acct.name) },
                    )
                }
            }
            error?.let { Text(it, color = NagareThemeTokens.semantic.outflow, style = MaterialTheme.typography.bodySmall) }
            Button(
                enabled = !isSaving,
                onClick = {
                    if (isSaving) return@Button
                    val paisa = runCatching { Money.parseDecimal(amountText.trim()).amountPaisa }.getOrElse {
                        error = "Invalid amount"
                        return@Button
                    }
                    if (paisa <= 0L || paisa > openPaisa) {
                        error = "Enter an amount between Rs. 0.01 and ${MoneyFormatter.format(openPaisa, groupingStyle = groupingStyle)}"
                        return@Button
                    }
                    if (selectedAccountId.isEmpty()) {
                        error = "Select an account"
                        return@Button
                    }
                    isSaving = true
                    onConfirmSettle(selectedAccountId, paisa, receiving, commandId)
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("Confirm Settlement")
            }
        }
    }
}
