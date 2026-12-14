package pk.nagare.app.feature.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pk.nagare.app.data.UserPreferences
import pk.nagare.app.feature.entry.QuickAddType
import pk.nagare.app.ui.components.NagareCard
import pk.nagare.app.ui.components.NagareEmptyState
import pk.nagare.app.ui.components.NagareMoneyText
import pk.nagare.app.ui.components.NagareSectionHeader
import pk.nagare.app.ui.components.NagareStatusPill
import pk.nagare.app.ui.components.TransactionItemRow
import pk.nagare.app.ui.components.toRowModel
import pk.nagare.app.ui.theme.NagareThemeTokens
import pk.nagare.core.database.dao.AccountWithBalanceRow
import pk.nagare.core.database.dao.PeriodFlowTotalsRow
import pk.nagare.core.database.dao.PersonBalanceRow
import pk.nagare.core.database.dao.TransactionSummaryRow
import pk.nagare.core.database.repository.NagareLedgerRepository
import pk.nagare.core.model.KarachiCalendar
import pk.nagare.core.model.MoneyFormatter
import pk.nagare.core.model.PeriodKind
import java.time.LocalDate

private val HomePeriods = listOf(
    PeriodKind.WEEK to "Week",
    PeriodKind.MONTH to "Month",
    PeriodKind.YEAR to "Year",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    listState: LazyListState,
    ledgerRepo: NagareLedgerRepository,
    accounts: List<AccountWithBalanceRow>,
    peopleBalances: List<PersonBalanceRow>,
    needsNoteCount: Int,
    prefs: UserPreferences,
    privacyMasked: Boolean,
    onOpenQuickAdd: (QuickAddType) -> Unit,
    onOpenCaptureHub: () -> Unit,
    onNavigateToLedger: (accountId: String?) -> Unit,
    onNavigateToVault: (showPeopleTab: Boolean) -> Unit,
    onSelectTransaction: (TransactionSummaryRow) -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = NagareThemeTokens.semantic
    var selectedPeriodIndex by rememberSaveable { mutableIntStateOf(1) }
    var periodOffset by rememberSaveable { mutableIntStateOf(0) }

    val today = remember { LocalDate.now(KarachiCalendar.ZONE) }
    val periodKind = HomePeriods[selectedPeriodIndex].first
    val periodRange = remember(periodKind, today, periodOffset) {
        KarachiCalendar.rangeFor(periodKind, today, periodOffset)
    }

    val totalLiquidPaisa = remember(accounts) { accounts.sumOf { it.balancePaisa } }
    val netIouPaisa = remember(peopleBalances) { peopleBalances.sumOf { it.netPaisa } }

    val periodTotalsFlow = remember(periodRange) {
        ledgerRepo.observePeriodFlowTotals(periodRange.startEpochMs, periodRange.endExclusiveEpochMs)
    }
    val periodTotals by periodTotalsFlow.collectAsStateWithLifecycle(
        initialValue = PeriodFlowTotalsRow(0L, 0L, 0L),
    )

    val recentTxnsFlow = remember { ledgerRepo.observeTransactions(limit = 8) }
    val recentTxns by recentTxnsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val recentModels = remember(recentTxns) { recentTxns.map { it.toRowModel() } }

    val latestNeedsNoteFlow = remember { ledgerRepo.observeLatestNeedsNoteTransaction() }
    val latestNeedsNote by latestNeedsNoteFlow.collectAsStateWithLifecycle(initialValue = null)

    val netFlowPaisa = periodTotals.inflowPaisa - periodTotals.outflowPaisa
    val totalFlowSum = (periodTotals.inflowPaisa + periodTotals.outflowPaisa).coerceAtLeast(1L)
    val inflowRatio = (periodTotals.inflowPaisa.toFloat() / totalFlowSum.toFloat()).coerceIn(0f, 1f)

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Hero Liquid Net Worth Card
        item(key = "hero", contentType = "hero") {
            NagareCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Text(
                    text = "TOTAL LIQUID PKR",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(4.dp))
                NagareMoneyText(
                    amountPaisa = totalLiquidPaisa,
                    style = NagareThemeTokens.numeric.moneyHero,
                    minorFontSize = 20.sp,
                    showZeroDecimals = prefs.showZeroDecimalsOnSummary,
                    groupingStyle = prefs.groupingStyle,
                    privacyMasked = privacyMasked,
                )
                Spacer(modifier = Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (netIouPaisa != 0L) {
                        val iouColor = if (netIouPaisa > 0L) semantic.iouReceivable else semantic.iouPayable
                        val iouBg = if (netIouPaisa > 0L) semantic.iouReceivableContainer else semantic.iouPayableContainer
                        val label = if (privacyMasked) {
                            "IOU balance hidden"
                        } else if (netIouPaisa > 0L) {
                            "↗ ${MoneyFormatter.format(netIouPaisa, showPlusForPositive = true, showZeroDecimals = false, groupingStyle = prefs.groupingStyle)} owed to you"
                        } else {
                            "↙ ${MoneyFormatter.format(-netIouPaisa, showZeroDecimals = false, groupingStyle = prefs.groupingStyle)} you owe"
                        }
                        Surface(
                            onClick = { onNavigateToVault(true) },
                            shape = CircleShape,
                            color = iouBg,
                        ) {
                            Text(
                                text = label,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = iouColor,
                            )
                        }
                    } else {
                        NagareStatusPill(
                            text = "${accounts.size} Active Accounts",
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    NagareStatusPill(
                        text = "Offline-First",
                        containerColor = semantic.inflowContainer,
                        contentColor = semantic.inflow,
                    )
                }
            }
        }

        // 2. Full-bleed Live Account Pills Strip
        item(key = "account_pills", contentType = "accounts") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                NagareSectionHeader(
                    title = "ACCOUNTS",
                    modifier = Modifier.padding(start = 16.dp, end = 8.dp),
                    trailing = {
                        TextButton(
                            onClick = { onNavigateToVault(false) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("Manage")
                        }
                    },
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(accounts, key = { it.id }, contentType = { "acct_pill" }) { account ->
                        val hasDrift = (account.driftPaisa ?: 0L) != 0L
                        NagareCard(
                            modifier = Modifier.widthIn(min = 132.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                            onClick = { onNavigateToLedger(account.id) },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = account.name,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (hasDrift) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(semantic.attention),
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            NagareMoneyText(
                                amountPaisa = account.balancePaisa,
                                style = NagareThemeTokens.numeric.moneyRow,
                                showZeroDecimals = prefs.showZeroDecimalsOnSummary,
                                groupingStyle = prefs.groupingStyle,
                                privacyMasked = privacyMasked,
                            )
                        }
                    }
                    item(key = "transfer_shortcut", contentType = "action_pill") {
                        NagareCard(
                            modifier = Modifier.widthIn(min = 116.dp),
                            containerColor = semantic.transferContainer,
                            borderColor = semantic.transfer.copy(alpha = 0.35f),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                            onClick = { onOpenQuickAdd(QuickAddType.TRANSFER) },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.SwapHoriz,
                                    contentDescription = null,
                                    tint = semantic.transfer,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "Transfer",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = semantic.transfer,
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "ATM / Wallet",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        // 3. Conditional Amber "Needs Note" SMS Inbox Banner
        if (needsNoteCount > 0) {
            item(key = "needs_note_banner", contentType = "banner") {
                NagareCard(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    containerColor = semantic.attentionContainer,
                    borderColor = semantic.attention.copy(alpha = 0.5f),
                    onClick = onOpenCaptureHub,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.MarkEmailUnread,
                            contentDescription = null,
                            tint = semantic.attention,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "$needsNoteCount ${if (needsNoteCount == 1) "entry needs" else "entries need"} a note",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            latestNeedsNote?.let { preview ->
                                val amtLabel = if (privacyMasked) {
                                    "Rs.\u00A0•••••"
                                } else {
                                    MoneyFormatter.format(
                                        preview.amountPaisa,
                                        showZeroDecimals = prefs.showZeroDecimalsOnSummary,
                                        groupingStyle = prefs.groupingStyle,
                                    )
                                }
                                val subtitleText = if (!preview.merchant.isNullOrBlank()) {
                                    "${preview.merchant} · $amtLabel · ${preview.accountName}"
                                } else {
                                    "${preview.accountName} · $amtLabel"
                                }
                                Text(
                                    text = subtitleText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        NagareStatusPill(
                            text = "Review",
                            containerColor = semantic.attention,
                            contentColor = androidx.compose.ui.graphics.Color(0xFF0B0F14),
                        )
                    }
                }
            }
        }

        // 4. Period Switcher + Live Flow Summary Card
        item(key = "period_flow", contentType = "flow_card") {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    HomePeriods.forEachIndexed { index, (_, label) ->
                        SegmentedButton(
                            selected = selectedPeriodIndex == index,
                            onClick = {
                                selectedPeriodIndex = index
                                periodOffset = 0
                            },
                            shape = SegmentedButtonDefaults.itemShape(index, HomePeriods.size),
                            colors = NagareThemeTokens.segmentedButtonColors(),
                            icon = {},
                        ) {
                            Text(label)
                        }
                    }
                }

                NagareCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        IconButton(onClick = { periodOffset -= 1 }) {
                            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = "Previous period")
                        }
                        Text(
                            text = periodRange.label,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        IconButton(
                            onClick = { if (periodOffset < 0) periodOffset += 1 },
                            enabled = periodOffset < 0,
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = "Next period")
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Inflow",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            NagareMoneyText(
                                amountPaisa = periodTotals.inflowPaisa,
                                style = NagareThemeTokens.numeric.moneyRow,
                                color = semantic.inflow,
                                showPlusForPositive = true,
                                showZeroDecimals = prefs.showZeroDecimalsOnSummary,
                                groupingStyle = prefs.groupingStyle,
                                privacyMasked = privacyMasked,
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = "Outflow",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            NagareMoneyText(
                                amountPaisa = -periodTotals.outflowPaisa,
                                style = NagareThemeTokens.numeric.moneyRow,
                                color = semantic.outflow,
                                showZeroDecimals = prefs.showZeroDecimalsOnSummary,
                                groupingStyle = prefs.groupingStyle,
                                privacyMasked = privacyMasked,
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.End,
                        ) {
                            Text(
                                text = "Net Flow",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            NagareMoneyText(
                                amountPaisa = netFlowPaisa,
                                style = NagareThemeTokens.numeric.moneyRow,
                                color = when {
                                    netFlowPaisa > 0L -> semantic.inflow
                                    netFlowPaisa < 0L -> semantic.outflow
                                    else -> MaterialTheme.colorScheme.onSurface
                                },
                                showPlusForPositive = true,
                                showZeroDecimals = prefs.showZeroDecimalsOnSummary,
                                groupingStyle = prefs.groupingStyle,
                                privacyMasked = privacyMasked,
                            )
                        }
                    }

                    if (periodTotals.inflowPaisa > 0L || periodTotals.outflowPaisa > 0L) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape)
                                .background(semantic.outflow.copy(alpha = 0.25f)),
                        ) {
                            if (inflowRatio > 0f) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .weight(inflowRatio.coerceAtLeast(0.01f))
                                        .background(semantic.inflow),
                                )
                            }
                            val outflowRatio = 1f - inflowRatio
                            if (outflowRatio > 0f) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .weight(outflowRatio.coerceAtLeast(0.01f))
                                        .background(semantic.outflow),
                                )
                            }
                        }
                    }

                    if (periodTotals.transferVolumePaisa > 0L) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = if (privacyMasked) {
                                "Transfers excluded from flow"
                            } else {
                                "Transfers: ${MoneyFormatter.format(periodTotals.transferVolumePaisa, showZeroDecimals = false, groupingStyle = prefs.groupingStyle)} · Excluded from spend"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.textMuted,
                        )
                    }
                }
            }
        }

        // 5. Recent Activity or First-Run Empty State
        if (recentModels.isEmpty()) {
            item(key = "onboarding_empty", contentType = "empty") {
                NagareEmptyState(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    icon = Icons.Outlined.AccountBalanceWallet,
                    title = "Ready to track every paisa",
                    subtitle = "Tap + to log cash, JazzCash, transfers, or IOUs—or open SMS Hub to test Pakistani bank alert parsing.",
                    primaryLabel = "Log First Entry",
                    onPrimaryClick = { onOpenQuickAdd(QuickAddType.OUTFLOW) },
                    secondaryLabel = "SMS Hub",
                    onSecondaryClick = onOpenCaptureHub,
                )
            }
        } else {
            item(key = "recent_header", contentType = "section_header") {
                NagareSectionHeader(
                    title = "RECENT ACTIVITY",
                    modifier = Modifier.padding(start = 16.dp, end = 8.dp),
                    trailing = {
                        TextButton(
                            onClick = { onNavigateToLedger(null) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("View all")
                        }
                    },
                )
            }
            items(recentModels, key = { it.raw.id }, contentType = { "txn_row" }) { model ->
                TransactionItemRow(
                    model = model,
                    groupingStyle = prefs.groupingStyle,
                    privacyMasked = privacyMasked,
                    onClick = { onSelectTransaction(model.raw) },
                    onQuickNoteClick = { onSelectTransaction(model.raw) },
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }

        item(key = "view_ledger", contentType = "footer") {
            NagareCard(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                onClick = { onNavigateToLedger(null) },
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ReceiptLong,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Column {
                            Text(
                                text = "Full Statement Ledger",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = "Search, filter, running balance & CSV export",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
