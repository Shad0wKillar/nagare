package pk.nagare.app.feature.ledger

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import pk.nagare.app.data.UserPreferences
import pk.nagare.app.feature.entry.QuickAddType
import pk.nagare.app.ui.components.NagareEmptyState
import pk.nagare.app.ui.components.NagareMoneyText
import pk.nagare.app.ui.components.TransactionItemRow
import pk.nagare.app.ui.components.TransactionRowModel
import pk.nagare.app.ui.components.toRowModel
import pk.nagare.app.ui.theme.NagareThemeTokens
import pk.nagare.core.database.dao.AccountWithBalanceRow
import pk.nagare.core.database.dao.TransactionSummaryRow
import pk.nagare.core.database.entity.CategoryEntity
import pk.nagare.core.database.repository.NagareLedgerRepository
import pk.nagare.core.ledger.PostingEngine
import pk.nagare.core.model.KarachiCalendar
import pk.nagare.core.model.PeriodKind
import pk.nagare.core.model.PeriodRange
import pk.nagare.core.model.TransactionType
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val LedgerTypeFilters = listOf("All", "Outflow", "Inflow", "Transfer", "IOU", "Needs Note")
private val LedgerDateFilters = listOf("This Month", "Last Month", "This Year", "All Time")
private val DayHeaderFmt = DateTimeFormatter.ofPattern("EEE, dd MMM", Locale.US)

data class LedgerJumpRequest(
    val nonce: Long,
    val accountId: String? = null,
    val categoryId: String? = null,
    val categoryName: String? = null,
    val typeFilter: String = "All",
    val dateFilter: String = "This Month",
    val customStartEpochMs: Long? = null,
    val customEndExclusiveEpochMs: Long? = null,
    val customDateLabel: String? = null,
)

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun LedgerScreen(
    listState: LazyListState,
    ledgerRepo: NagareLedgerRepository,
    accounts: List<AccountWithBalanceRow>,
    categories: List<CategoryEntity>,
    jumpRequest: LedgerJumpRequest?,
    onClearExternalFilter: () -> Unit,
    prefs: UserPreferences,
    privacyMasked: Boolean,
    onOpenQuickAdd: (QuickAddType) -> Unit,
    onSelectTransaction: (TransactionSummaryRow) -> Unit,
    onDeleteWithUndo: (TransactionSummaryRow) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val semantic = NagareThemeTokens.semantic

    var query by rememberSaveable { mutableStateOf("") }
    var selectedTypeFilter by rememberSaveable { mutableStateOf("All") }
    var selectedDateFilter by rememberSaveable { mutableStateOf("This Month") }
    var selectedAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedCategoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedCategoryFallbackName by rememberSaveable { mutableStateOf<String?>(null) }
    var customStartEpochMs by rememberSaveable { mutableStateOf<Long?>(null) }
    var customEndExclusiveEpochMs by rememberSaveable { mutableStateOf<Long?>(null) }
    var customDateLabel by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(jumpRequest?.nonce) {
        if (jumpRequest != null) {
            query = ""
            selectedAccountId = jumpRequest.accountId
            selectedCategoryId = jumpRequest.categoryId
            selectedCategoryFallbackName = jumpRequest.categoryName
            selectedTypeFilter = jumpRequest.typeFilter
            selectedDateFilter = jumpRequest.dateFilter
            customStartEpochMs = jumpRequest.customStartEpochMs
            customEndExclusiveEpochMs = jumpRequest.customEndExclusiveEpochMs
            customDateLabel = jumpRequest.customDateLabel
            onClearExternalFilter()
        }
    }

    val selectedCategoryName = remember(categories, selectedCategoryId, selectedCategoryFallbackName) {
        selectedCategoryId?.let { id ->
            categories.firstOrNull { it.id == id }?.name ?: selectedCategoryFallbackName
        }
    }

    val today = remember { LocalDate.now(KarachiCalendar.ZONE) }
    val dateRange = remember(selectedDateFilter, customStartEpochMs, customEndExclusiveEpochMs, customDateLabel, today) {
        val cStart = customStartEpochMs
        val cEnd = customEndExclusiveEpochMs
        if (cStart != null && cEnd != null) {
            PeriodRange(cStart, cEnd, customDateLabel ?: selectedDateFilter)
        } else {
            when (selectedDateFilter) {
                "This Month" -> KarachiCalendar.rangeFor(PeriodKind.MONTH, today, 0)
                "Last Month" -> KarachiCalendar.rangeFor(PeriodKind.MONTH, today, -1)
                "This Year" -> KarachiCalendar.rangeFor(PeriodKind.YEAR, today, 0)
                else -> null
            }
        }
    }

    val typeParam = when (selectedTypeFilter) {
        "Outflow" -> TransactionType.OUTFLOW.name
        "Inflow" -> TransactionType.INFLOW.name
        "Transfer" -> TransactionType.TRANSFER.name
        else -> null
    }
    val needsNoteOnly = selectedTypeFilter == "Needs Note"

    val txnsFlow = remember(selectedAccountId, selectedCategoryId, typeParam, needsNoteOnly, dateRange, query) {
        ledgerRepo.observeTransactions(
            accountId = selectedAccountId,
            type = typeParam,
            categoryId = selectedCategoryId,
            needsNoteOnly = needsNoteOnly,
            startEpochMs = dateRange?.startEpochMs,
            endExclusiveEpochMs = dateRange?.endExclusiveEpochMs,
            searchQuery = query,
            limit = 500,
        )
    }
    val rawTxns by txnsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    // Filter IOU group in memory (covers IOU_GIVEN, IOU_RECEIVED, IOU_SETTLEMENT cleanly)
    val txns = remember(rawTxns, selectedTypeFilter) {
        if (selectedTypeFilter == "IOU") {
            rawTxns.filter {
                it.type == TransactionType.IOU_GIVEN.name ||
                    it.type == TransactionType.IOU_RECEIVED.name ||
                    it.type == TransactionType.IOU_SETTLEMENT.name
            }
        } else {
            rawTxns
        }
    }

    // Running balance computation when filtered to a single account (minSdk 26 safe, O(N) on exact postings)
    val selectedAccount = remember(accounts, selectedAccountId) {
        accounts.firstOrNull { it.id == selectedAccountId }
    }
    val openingBeforeFlow = remember(selectedAccount?.ledgerAccountId, dateRange?.startEpochMs) {
        if (selectedAccount != null && dateRange != null) {
            ledgerRepo.observeAccountBalanceBefore(selectedAccount.ledgerAccountId, dateRange.startEpochMs)
        } else {
            null
        }
    }
    val openingBefore by (openingBeforeFlow?.collectAsStateWithLifecycle(initialValue = 0L)
        ?: remember { mutableStateOf(0L) })

    val accountEntriesFlow = remember(selectedAccount?.ledgerAccountId, dateRange) {
        selectedAccount?.let { acct ->
            ledgerRepo.observeAccountLedgerEntries(
                ledgerAccountId = acct.ledgerAccountId,
                startEpochMs = dateRange?.startEpochMs,
                endExclusiveEpochMs = dateRange?.endExclusiveEpochMs,
            )
        }
    }
    val accountEntries by (accountEntriesFlow?.collectAsStateWithLifecycle(initialValue = emptyList())
        ?: remember { mutableStateOf(emptyList()) })

    val runningBalances = remember(selectedAccount?.id, openingBefore, accountEntries) {
        if (selectedAccount == null) {
            emptyMap()
        } else {
            val map = LinkedHashMap<String, Long>(accountEntries.size)
            var running = openingBefore
            for (entry in accountEntries) {
                running += entry.accountSignedDeltaPaisa
                map[entry.transactionId] = running
            }
            map
        }
    }

    val groupedByDay = remember(txns, runningBalances) {
        txns.groupBy { KarachiCalendar.localDate(it.occurredAtEpochMs) }
            .entries
            .map { (date, dayList) ->
                val dayModels = dayList.map { it.toRowModel(runningBalancePaisa = runningBalances[it.id]) }
                val dayIn = dayList.filter { it.type == TransactionType.INFLOW.name }.sumOf { it.amountPaisa }
                val dayOut = dayList.sumOf { row ->
                    when (row.type) {
                        TransactionType.OUTFLOW.name -> row.amountPaisa + row.feePaisa
                        else -> row.feePaisa
                    }
                }
                DayGroup(
                    date = date,
                    label = when (date) {
                        today -> "Today"
                        today.minusDays(1) -> "Yesterday"
                        else -> DayHeaderFmt.format(date)
                    },
                    netPaisa = dayIn - dayOut,
                    items = dayModels,
                )
            }
    }

    val filteredInflow = remember(txns) {
        txns.filter { it.type == TransactionType.INFLOW.name }.sumOf { it.amountPaisa }
    }
    val filteredOutflow = remember(txns) {
        txns.sumOf { row ->
            when (row.type) {
                TransactionType.OUTFLOW.name -> row.amountPaisa + row.feePaisa
                else -> row.feePaisa
            }
        }
    }

    val activeDateLabel = customDateLabel ?: selectedDateFilter
    val hasActiveFilter = query.isNotBlank() ||
        selectedTypeFilter != "All" ||
        selectedAccountId != null ||
        selectedCategoryId != null ||
        customStartEpochMs != null ||
        selectedDateFilter != "This Month"
    val emptyTitle = when {
        selectedCategoryName != null -> "No $selectedCategoryName entries in $activeDateLabel"
        query.isNotBlank() && selectedTypeFilter != "All" -> "No $selectedTypeFilter entries match \"$query\""
        query.isNotBlank() -> "No entries match \"$query\""
        selectedTypeFilter != "All" -> "No $selectedTypeFilter entries in $activeDateLabel"
        else -> "No statement entries in $activeDateLabel"
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1. Search + CSV Export Row
        item(key = "search_box", contentType = "search") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            text = "Search notes, merchants...",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    trailingIcon = if (query.isNotEmpty()) {
                        {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Outlined.Close, contentDescription = "Clear search")
                            }
                        }
                    } else {
                        null
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    shape = MaterialTheme.shapes.medium,
                )
                IconButton(
                    onClick = {
                        if (txns.isEmpty()) {
                            onShowMessage("No entries to export in current filter")
                        } else {
                            scope.launch {
                                CsvExporter.exportAndShare(context, txns, runningBalances)
                                    .onSuccess { count -> onShowMessage("Prepared CSV with $count entries") }
                                    .onFailure { err -> onShowMessage("Export failed: ${err.message}") }
                            }
                        }
                    },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FileDownload,
                        contentDescription = "Export CSV statement",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        // 2. Date + Account Filter Chips Rail
        item(key = "scope_chips", contentType = "filters") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "date_cycle") {
                    FilterChip(
                        selected = true,
                        onClick = {
                            if (customStartEpochMs != null) {
                                customStartEpochMs = null
                                customEndExclusiveEpochMs = null
                                customDateLabel = null
                                selectedDateFilter = "This Month"
                            } else {
                                val nextIdx = (LedgerDateFilters.indexOf(selectedDateFilter) + 1) % LedgerDateFilters.size
                                selectedDateFilter = LedgerDateFilters[nextIdx]
                            }
                        },
                        colors = NagareThemeTokens.filterChipColors(),
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.CalendarMonth,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        label = { Text(activeDateLabel) },
                    )
                }
                if (selectedCategoryId != null) {
                    item(key = "cat_filter") {
                        FilterChip(
                            selected = true,
                            onClick = {
                                selectedCategoryId = null
                                selectedCategoryFallbackName = null
                            },
                            colors = NagareThemeTokens.filterChipColors(),
                            trailingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Clear category filter",
                                    modifier = Modifier.size(15.dp),
                                )
                            },
                            label = { Text(selectedCategoryName ?: "Category") },
                        )
                    }
                }
                items(accounts, key = { "acct_${it.id}" }) { acct ->
                    FilterChip(
                        selected = selectedAccountId == acct.id,
                        onClick = {
                            selectedAccountId = if (selectedAccountId == acct.id) null else acct.id
                        },
                        colors = NagareThemeTokens.filterChipColors(),
                        label = { Text(acct.name) },
                    )
                }
            }
        }

        // 3. Type Filter Chips Rail
        item(key = "type_chips", contentType = "filters") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(LedgerTypeFilters, key = { it }, contentType = { "chip" }) { label ->
                    FilterChip(
                        selected = selectedTypeFilter == label,
                        onClick = {
                            selectedTypeFilter = label
                            // Clear incompatible category when switching to Transfer/IOU or opposite kind
                            val activeCatId = selectedCategoryId
                            if (activeCatId != null && activeCatId != PostingEngine.FEE_CATEGORY_ID) {
                                val catKind = categories.firstOrNull { it.id == activeCatId }?.kind
                                val incompatible = label == "Transfer" ||
                                    label == "IOU" ||
                                    (label == "Inflow" && catKind == "EXPENSE") ||
                                    (label == "Outflow" && catKind == "INCOME")
                                if (incompatible) {
                                    selectedCategoryId = null
                                    selectedCategoryFallbackName = null
                                }
                            }
                        },
                        colors = NagareThemeTokens.filterChipColors(),
                        label = { Text(label) },
                    )
                }
            }
        }

        // 4. Filtered Period Sub-Summary Strip
        if (txns.isNotEmpty()) {
            item(key = "summary_strip", contentType = "summary") {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${txns.size} ${if (txns.size == 1) "entry" else "entries"}" +
                                if (selectedAccount != null) " · Running Bal" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (filteredInflow > 0L) {
                                NagareMoneyText(
                                    amountPaisa = filteredInflow,
                                    style = NagareThemeTokens.numeric.moneyMicro,
                                    color = semantic.inflow,
                                    showPlusForPositive = true,
                                    showZeroDecimals = false,
                                    groupingStyle = prefs.groupingStyle,
                                    privacyMasked = privacyMasked,
                                )
                            }
                            if (filteredOutflow > 0L) {
                                NagareMoneyText(
                                    amountPaisa = -filteredOutflow,
                                    style = NagareThemeTokens.numeric.moneyMicro,
                                    color = semantic.outflow,
                                    showZeroDecimals = false,
                                    groupingStyle = prefs.groupingStyle,
                                    privacyMasked = privacyMasked,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 5. Grouped Daily Statement List or Empty State
        if (groupedByDay.isEmpty()) {
            item(key = "ledger_empty", contentType = "empty") {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    NagareEmptyState(
                        icon = Icons.AutoMirrored.Outlined.ReceiptLong,
                        title = emptyTitle,
                        subtitle = "Manual cash entries and auto-captured Pakistani SMS statements appear here with exact paisa running balances.",
                        primaryLabel = if (hasActiveFilter) "Reset Filters" else "Add First Entry",
                        onPrimaryClick = {
                            if (hasActiveFilter) {
                                query = ""
                                selectedTypeFilter = "All"
                                selectedAccountId = null
                                selectedCategoryId = null
                                selectedCategoryFallbackName = null
                                customStartEpochMs = null
                                customEndExclusiveEpochMs = null
                                customDateLabel = null
                                selectedDateFilter = "This Month"
                            } else {
                                onOpenQuickAdd(QuickAddType.OUTFLOW)
                            }
                        },
                    )
                }
            }
        } else {
            groupedByDay.forEach { group ->
                stickyHeader(key = "day_${group.date}", contentType = "day_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.background)
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = group.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (group.netPaisa != 0L) {
                            NagareMoneyText(
                                amountPaisa = group.netPaisa,
                                style = NagareThemeTokens.numeric.moneyMicro,
                                color = if (group.netPaisa > 0L) semantic.inflow else semantic.outflow,
                                showPlusForPositive = true,
                                showZeroDecimals = false,
                                groupingStyle = prefs.groupingStyle,
                                privacyMasked = privacyMasked,
                            )
                        }
                    }
                }
                items(group.items, key = { it.raw.id }, contentType = { "txn_row" }) { model ->
                    @Suppress("DEPRECATION")
                    val dismissState = rememberSwipeToDismissBoxState(
                        confirmValueChange = { value ->
                            when (value) {
                                SwipeToDismissBoxValue.StartToEnd -> {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    onSelectTransaction(model.raw)
                                    false
                                }
                                SwipeToDismissBoxValue.EndToStart -> {
                                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                    onDeleteWithUndo(model.raw)
                                    // Return false so failed deletes snap back cleanly; successful deletes remove via Room Flow.
                                    false
                                }
                                SwipeToDismissBoxValue.Settled -> true
                            }
                        },
                    )

                    SwipeToDismissBox(
                        state = dismissState,
                        modifier = Modifier.padding(horizontal = 16.dp),
                        backgroundContent = {
                            val dir = dismissState.dismissDirection
                            val bgColor = when (dir) {
                                SwipeToDismissBoxValue.StartToEnd -> semantic.attentionContainer
                                SwipeToDismissBoxValue.EndToStart -> semantic.outflowContainer
                                else -> MaterialTheme.colorScheme.surfaceContainerLow
                            }
                            val alignment = if (dir == SwipeToDismissBoxValue.StartToEnd) {
                                Alignment.CenterStart
                            } else {
                                Alignment.CenterEnd
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(bgColor)
                                    .padding(horizontal = 20.dp),
                                contentAlignment = alignment,
                            ) {
                                if (dir == SwipeToDismissBoxValue.StartToEnd) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(Icons.Outlined.EditNote, contentDescription = null, tint = semantic.attention)
                                        Text("Note", style = MaterialTheme.typography.labelMedium, color = semantic.attention)
                                    }
                                } else if (dir == SwipeToDismissBoxValue.EndToStart) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text("Delete", style = MaterialTheme.typography.labelMedium, color = semantic.outflow)
                                        Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = semantic.outflow)
                                    }
                                }
                            }
                        },
                    ) {
                        TransactionItemRow(
                            model = model,
                            groupingStyle = prefs.groupingStyle,
                            privacyMasked = privacyMasked,
                            onClick = { onSelectTransaction(model.raw) },
                            onQuickNoteClick = { onSelectTransaction(model.raw) },
                        )
                    }
                }
            }
        }
    }
}

private data class DayGroup(
    val date: LocalDate,
    val label: String,
    val netPaisa: Long,
    val items: List<TransactionRowModel>,
)
