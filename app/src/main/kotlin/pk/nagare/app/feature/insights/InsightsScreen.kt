package pk.nagare.app.feature.insights

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pk.nagare.app.data.UserPreferences
import pk.nagare.app.feature.entry.QuickAddType
import pk.nagare.app.ui.components.NagareCard
import pk.nagare.app.ui.components.NagareEmptyState
import pk.nagare.app.ui.components.NagareMoneyText
import pk.nagare.app.ui.components.NagareSectionHeader
import pk.nagare.app.ui.theme.NagareThemeTokens
import pk.nagare.core.database.dao.AccountWithBalanceRow
import pk.nagare.core.database.dao.CategoryTotalRow
import pk.nagare.core.database.dao.FlowBucketRow
import pk.nagare.core.database.dao.PeriodFlowTotalsRow
import pk.nagare.core.database.repository.NagareLedgerRepository
import pk.nagare.core.ledger.PostingEngine
import pk.nagare.core.model.BookClass
import pk.nagare.core.model.KarachiCalendar
import pk.nagare.core.model.PeriodKind
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

private val InsightPeriods = listOf(
    PeriodKind.WEEK to "Week",
    PeriodKind.MONTH to "Month",
    PeriodKind.YEAR to "Year",
)

private data class ChartBucket(
    val shortLabel: String,
    val detailLabel: String,
    val inflowPaisa: Long,
    val outflowPaisa: Long,
) {
    val netPaisa: Long get() = inflowPaisa - outflowPaisa
    val hasActivity: Boolean get() = inflowPaisa != 0L || outflowPaisa != 0L
}

data class InsightsDrillDownRequest(
    val categoryId: String?,
    val categoryName: String,
    val typeFilter: String,
    val accountId: String?,
    val startEpochMs: Long,
    val endExclusiveEpochMs: Long,
    val periodLabel: String,
)

@Composable
fun InsightsScreen(
    listState: LazyListState,
    ledgerRepo: NagareLedgerRepository,
    accounts: List<AccountWithBalanceRow>,
    prefs: UserPreferences,
    privacyMasked: Boolean,
    onOpenQuickAdd: (QuickAddType) -> Unit,
    onDrillDownToLedger: (InsightsDrillDownRequest) -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = NagareThemeTokens.semantic
    val isDark = NagareThemeTokens.isDark
    val lifecycleOwner = LocalLifecycleOwner.current

    var periodIndex by rememberSaveable { mutableIntStateOf(1) } // Default Month
    var periodOffset by rememberSaveable { mutableIntStateOf(0) }
    var selectedAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    var chartModeIndex by rememberSaveable { mutableIntStateOf(0) } // 0 = Bars, 1 = Net Trend
    var categoryModeIndex by rememberSaveable { mutableIntStateOf(0) } // 0 = Outflow, 1 = Inflow
    var topListModeIndex by rememberSaveable { mutableIntStateOf(0) } // 0 = Merchants, 1 = People
    var selectedCategoryBucketKey by rememberSaveable { mutableStateOf<String?>(null) }
    var today by remember { mutableStateOf(LocalDate.now(KarachiCalendar.ZONE)) }

    // Refresh "today" on ON_RESUME so elapsed days never go stale across midnight
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                today = LocalDate.now(KarachiCalendar.ZONE)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val periodKind = InsightPeriods[periodIndex].first
    val periodRange = remember(periodKind, today, periodOffset) {
        KarachiCalendar.rangeFor(periodKind, today, periodOffset)
    }

    // Live reactive analytics flows
    val flowTotalsFlow = remember(periodRange, selectedAccountId) {
        ledgerRepo.observePeriodFlowTotals(periodRange.startEpochMs, periodRange.endExclusiveEpochMs, selectedAccountId)
    }
    val flowTotals by flowTotalsFlow.collectAsStateWithLifecycle(initialValue = PeriodFlowTotalsRow(0L, 0L, 0L))

    val rawBucketsFlow = remember(periodKind, periodRange, selectedAccountId) {
        if (periodKind == PeriodKind.YEAR) {
            ledgerRepo.observeMonthlyFlowBuckets(periodRange.startEpochMs, periodRange.endExclusiveEpochMs, selectedAccountId)
        } else {
            ledgerRepo.observeDailyFlowBuckets(periodRange.startEpochMs, periodRange.endExclusiveEpochMs, selectedAccountId)
        }
    }
    val rawBuckets by rawBucketsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    val categoryBookClass = if (categoryModeIndex == 0) BookClass.EXPENSE else BookClass.INCOME
    val categoryBreakdownFlow = remember(categoryBookClass, periodRange, selectedAccountId) {
        ledgerRepo.observeCategoryBreakdown(categoryBookClass, periodRange.startEpochMs, periodRange.endExclusiveEpochMs, selectedAccountId)
    }
    val categoryBreakdown by categoryBreakdownFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    val topMerchantsFlow = remember(periodRange, selectedAccountId) {
        ledgerRepo.observeTopMerchants(periodRange.startEpochMs, periodRange.endExclusiveEpochMs, selectedAccountId, limit = 6)
    }
    val topMerchants by topMerchantsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    val topPeopleFlow = remember(periodRange, selectedAccountId) {
        ledgerRepo.observeTopPeople(periodRange.startEpochMs, periodRange.endExclusiveEpochMs, selectedAccountId, limit = 6)
    }
    val topPeople by topPeopleFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    val chartBuckets = remember(periodKind, periodRange, rawBuckets) {
        buildContinuousBuckets(periodKind, periodRange.startEpochMs, periodRange.endExclusiveEpochMs, rawBuckets)
    }

    val elapsedDays = remember(periodRange, today) {
        val startDate = KarachiCalendar.localDate(periodRange.startEpochMs)
        val endDate = KarachiCalendar.localDate(periodRange.endExclusiveEpochMs)
        val effectiveEnd = if (!today.isBefore(startDate) && today.isBefore(endDate)) today.plusDays(1) else endDate
        ChronoUnit.DAYS.between(startDate, effectiveEnd).coerceAtLeast(1L)
    }
    val dailyAvgOutflowPaisa = flowTotals.outflowPaisa / elapsedDays
    val savingsRatePct: Double? = if (flowTotals.inflowPaisa > 0L) {
        ((flowTotals.inflowPaisa - flowTotals.outflowPaisa).toDouble() / flowTotals.inflowPaisa.toDouble()) * 100.0
    } else {
        null
    }

    val hasAnyPeriodFlow = flowTotals.inflowPaisa > 0L || flowTotals.outflowPaisa > 0L || categoryBreakdown.isNotEmpty()

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Period Switcher + Stepper
        item(key = "insights_period", contentType = "period") {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    InsightPeriods.forEachIndexed { idx, (_, label) ->
                        SegmentedButton(
                            selected = periodIndex == idx,
                            onClick = {
                                periodIndex = idx
                                periodOffset = 0
                                selectedCategoryBucketKey = null
                            },
                            shape = SegmentedButtonDefaults.itemShape(idx, InsightPeriods.size),
                            colors = NagareThemeTokens.segmentedButtonColors(),
                            icon = {},
                        ) {
                            Text(label)
                        }
                    }
                }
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
            }
        }

        // 2. Account Filter Chips (full-bleed horizontal scroll)
        if (accounts.isNotEmpty()) {
            item(key = "insights_accounts", contentType = "account_chips") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = "acct_all") {
                        FilterChip(
                            selected = selectedAccountId == null,
                            onClick = { selectedAccountId = null },
                            colors = NagareThemeTokens.filterChipColors(),
                            label = { Text("All Accounts") },
                        )
                    }
                    items(accounts, key = { it.id }) { acct ->
                        FilterChip(
                            selected = selectedAccountId == acct.id,
                            onClick = { selectedAccountId = if (selectedAccountId == acct.id) null else acct.id },
                            colors = NagareThemeTokens.filterChipColors(),
                            label = { Text(acct.name) },
                        )
                    }
                }
            }
        }

        // 3. KPI Pulse Row (Savings Rate & Daily Avg Spend)
        item(key = "kpi_row", contentType = "kpi") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                NagareCard(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "SAVINGS RATE",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    val rateColor = when {
                        privacyMasked || savingsRatePct == null -> MaterialTheme.colorScheme.onSurface
                        savingsRatePct >= 0.0 -> semantic.inflow
                        else -> semantic.outflow
                    }
                    val rateText = when {
                        privacyMasked -> "•••%"
                        savingsRatePct == null -> "—"
                        else -> String.format(Locale.US, "%+.1f%%", savingsRatePct)
                    }
                    Text(
                        text = rateText,
                        style = NagareThemeTokens.numeric.moneyCard,
                        color = rateColor,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (savingsRatePct == null) "Need inflow" else "Net / Inflow",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                NagareCard(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "DAILY AVG SPEND",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    NagareMoneyText(
                        amountPaisa = dailyAvgOutflowPaisa,
                        style = NagareThemeTokens.numeric.moneyCard,
                        color = if (dailyAvgOutflowPaisa > 0L) semantic.outflow else MaterialTheme.colorScheme.onSurface,
                        showZeroDecimals = prefs.showZeroDecimalsOnSummary,
                        groupingStyle = prefs.groupingStyle,
                        privacyMasked = privacyMasked,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Across $elapsedDays ${if (elapsedDays == 1L) "day" else "days"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (!hasAnyPeriodFlow) {
            item(key = "insights_empty", contentType = "empty") {
                NagareEmptyState(
                    icon = Icons.Outlined.BarChart,
                    title = "No ${InsightPeriods[periodIndex].second.lowercase()} activity yet",
                    subtitle = "Record an outflow, inflow, or import bank SMS to unlock interactive cashflow bars, net trend lines, and category drill-downs.",
                    primaryLabel = "Record a Transaction",
                    onPrimaryClick = { onOpenQuickAdd(QuickAddType.OUTFLOW) },
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        } else {
            // 4. Interactive Cashflow Canvas Chart (Paired Bars vs Net Trend Line)
            item(key = "cashflow_chart", contentType = "cashflow_chart") {
                CashflowChartCard(
                    buckets = chartBuckets,
                    totals = flowTotals,
                    chartModeIndex = chartModeIndex,
                    onChartModeChange = { chartModeIndex = it },
                    prefs = prefs,
                    privacyMasked = privacyMasked,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }

            // 5. Interactive Category Breakdown Donut + Ranked Drill-Down List
            item(key = "category_donut", contentType = "category_donut") {
                CategoryBreakdownCard(
                    categories = categoryBreakdown,
                    categoryModeIndex = categoryModeIndex,
                    onCategoryModeChange = {
                        categoryModeIndex = it
                        selectedCategoryBucketKey = null
                    },
                    selectedBucketKey = selectedCategoryBucketKey,
                    onSelectBucketKey = { key ->
                        selectedCategoryBucketKey = if (selectedCategoryBucketKey == key) null else key
                    },
                    onClearSelection = { selectedCategoryBucketKey = null },
                    isDark = isDark,
                    prefs = prefs,
                    privacyMasked = privacyMasked,
                    onDrillDown = { row ->
                        // Bank Fees & Tax can appear on Transfers, Inflows & IOUs — don't restrict to OUTFLOW!
                        val targetType = when {
                            row.categoryId == PostingEngine.FEE_CATEGORY_ID -> "All"
                            categoryModeIndex == 1 -> "Inflow"
                            else -> "Outflow"
                        }
                        onDrillDownToLedger(
                            InsightsDrillDownRequest(
                                categoryId = row.categoryId,
                                categoryName = row.categoryName,
                                typeFilter = targetType,
                                accountId = selectedAccountId,
                                startEpochMs = periodRange.startEpochMs,
                                endExclusiveEpochMs = periodRange.endExclusiveEpochMs,
                                periodLabel = periodRange.label,
                            ),
                        )
                    },
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }

            // 6. Top Merchants & Top People Card
            if (topMerchants.isNotEmpty() || topPeople.isNotEmpty()) {
                item(key = "top_entities", contentType = "top_entities") {
                    NagareCard(modifier = Modifier.padding(horizontal = 16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Top Activity",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            SingleChoiceSegmentedButtonRow {
                                listOf("Merchants", "People").forEachIndexed { idx, label ->
                                    SegmentedButton(
                                        selected = topListModeIndex == idx,
                                        onClick = { topListModeIndex = idx },
                                        shape = SegmentedButtonDefaults.itemShape(idx, 2),
                                        colors = NagareThemeTokens.segmentedButtonColors(),
                                        icon = {},
                                    ) {
                                        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        if (topListModeIndex == 0) {
                            if (topMerchants.isEmpty()) {
                                Text(
                                    text = "No merchant expenses in this period.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                val maxVal = topMerchants.maxOf { it.totalPaisa }.coerceAtLeast(1L)
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    topMerchants.forEach { row ->
                                        RankedBarRow(
                                            label = row.displayName,
                                            sublabel = "${row.txnCount} ${if (row.txnCount == 1) "entry" else "entries"}",
                                            amountPaisa = row.totalPaisa,
                                            fraction = (row.totalPaisa.toFloat() / maxVal.toFloat()).coerceIn(0.04f, 1f),
                                            barColor = semantic.outflow,
                                            prefs = prefs,
                                            privacyMasked = privacyMasked,
                                        )
                                    }
                                }
                            }
                        } else {
                            if (topPeople.isEmpty()) {
                                Text(
                                    text = "No person / IOU activity in this period.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                val maxVal = topPeople.maxOf { it.totalVolumePaisa }.coerceAtLeast(1L)
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    topPeople.forEach { row ->
                                        RankedBarRow(
                                            label = row.displayName,
                                            sublabel = "${row.txnCount} ${if (row.txnCount == 1) "entry" else "entries"}",
                                            amountPaisa = row.totalVolumePaisa,
                                            fraction = (row.totalVolumePaisa.toFloat() / maxVal.toFloat()).coerceIn(0.04f, 1f),
                                            barColor = semantic.transfer,
                                            prefs = prefs,
                                            privacyMasked = privacyMasked,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 7. Account Balance Distribution Card (always useful even if period has no flow)
        if (accounts.isNotEmpty()) {
            item(key = "account_distribution", contentType = "account_dist") {
                AccountDistributionCard(
                    accounts = accounts,
                    isDark = isDark,
                    prefs = prefs,
                    privacyMasked = privacyMasked,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
    }
}

@Composable
private fun CashflowChartCard(
    buckets: List<ChartBucket>,
    totals: PeriodFlowTotalsRow,
    chartModeIndex: Int,
    onChartModeChange: (Int) -> Unit,
    prefs: UserPreferences,
    privacyMasked: Boolean,
    modifier: Modifier = Modifier,
) {
    val semantic = NagareThemeTokens.semantic
    val view = LocalView.current
    var scrubbedIndex by remember(buckets) { mutableStateOf<Int?>(null) }

    val activeBucket = scrubbedIndex?.let { buckets.getOrNull(it) }
    val displayTitle = activeBucket?.detailLabel ?: "Period Cashflow"
    val displayInflow = activeBucket?.inflowPaisa ?: totals.inflowPaisa
    val displayOutflow = activeBucket?.outflowPaisa ?: totals.outflowPaisa
    val displayNet = displayInflow - displayOutflow

    val inflowColor = semantic.inflow
    val outflowColor = semantic.outflow
    val netColor = MaterialTheme.colorScheme.primary
    val neutralDotColor = MaterialTheme.colorScheme.outline
    val gridColor = semantic.hairlineBorder
    val cursorColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)

    NagareCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (activeBucket != null) {
                    Text(
                        text = "Reset selection",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { scrubbedIndex = null },
                    )
                } else {
                    Text(
                        text = "Drag or tap to inspect",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            SingleChoiceSegmentedButtonRow {
                listOf("Bars", "Net").forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = chartModeIndex == idx,
                        onClick = { onChartModeChange(idx) },
                        shape = SegmentedButtonDefaults.itemShape(idx, 2),
                        colors = NagareThemeTokens.segmentedButtonColors(),
                        icon = {},
                    ) {
                        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Live exact scrub readout strip with weighted columns so large PKR numbers auto-size cleanly
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FlowReadoutMini(
                label = "In",
                amountPaisa = displayInflow,
                color = inflowColor,
                showPlus = true,
                prefs = prefs,
                privacyMasked = privacyMasked,
                alignment = Alignment.Start,
                modifier = Modifier.weight(1f),
            )
            FlowReadoutMini(
                label = "Out",
                amountPaisa = displayOutflow,
                color = outflowColor,
                showPlus = false,
                prefs = prefs,
                privacyMasked = privacyMasked,
                alignment = Alignment.CenterHorizontally,
                modifier = Modifier.weight(1f),
            )
            FlowReadoutMini(
                label = "Net",
                amountPaisa = displayNet,
                color = if (displayNet >= 0L) inflowColor else outflowColor,
                showPlus = true,
                prefs = prefs,
                privacyMasked = privacyMasked,
                alignment = Alignment.End,
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Pure Compose Canvas Chart with Drag-Scrub + CLOCK_TICK Haptic
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(188.dp)
                .pointerInput(buckets) {
                    detectTapGestures { offset ->
                        if (buckets.isEmpty()) return@detectTapGestures
                        val idx = ((offset.x / size.width.coerceAtLeast(1)) * buckets.size)
                            .toInt()
                            .coerceIn(0, buckets.lastIndex)
                        scrubbedIndex = if (scrubbedIndex == idx) null else idx
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
                .pointerInput(buckets) {
                    detectHorizontalDragGestures(
                        onDragStart = { startOffset ->
                            if (buckets.isEmpty()) return@detectHorizontalDragGestures
                            val idx = ((startOffset.x / size.width.coerceAtLeast(1)) * buckets.size)
                                .toInt()
                                .coerceIn(0, buckets.lastIndex)
                            scrubbedIndex = idx
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        },
                        onDragCancel = { },
                        onDragEnd = { },
                        onHorizontalDrag = { change, _ ->
                            if (buckets.isEmpty()) return@detectHorizontalDragGestures
                            change.consume()
                            val idx = ((change.position.x / size.width.coerceAtLeast(1)) * buckets.size)
                                .toInt()
                                .coerceIn(0, buckets.lastIndex)
                            if (scrubbedIndex != idx) {
                                scrubbedIndex = idx
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                        },
                    )
                },
        ) {
            if (buckets.isEmpty()) return@Canvas
            val topPad = 10.dp.toPx()
            val bottomPad = 10.dp.toPx()
            val plotHeight = (size.height - topPad - bottomPad).coerceAtLeast(1f)
            val slotW = size.width / buckets.size.toFloat()

            // Horizontal reference hairlines
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
            drawLine(gridColor, Offset(0f, topPad), Offset(size.width, topPad), strokeWidth = 1f, pathEffect = dashEffect)
            drawLine(gridColor, Offset(0f, topPad + plotHeight / 2f), Offset(size.width, topPad + plotHeight / 2f), strokeWidth = 1f, pathEffect = dashEffect)
            drawLine(gridColor, Offset(0f, topPad + plotHeight), Offset(size.width, topPad + plotHeight), strokeWidth = 1.2f)

            if (chartModeIndex == 0) {
                // Paired Rounded Bars (Inflow Emerald, Outflow Coral)
                val maxPaisa = buckets.maxOf { maxOf(it.inflowPaisa, it.outflowPaisa) }.coerceAtLeast(1L)
                val groupWidth = (slotW * 0.68f).coerceAtMost(36.dp.toPx())
                val barGap = (groupWidth * 0.14f).coerceAtLeast(2.dp.toPx())
                val barW = ((groupWidth - barGap) / 2f).coerceAtLeast(3.dp.toPx())
                val cornerR = CornerRadius(barW / 2.2f, barW / 2.2f)

                buckets.forEachIndexed { idx, bucket ->
                    val centerX = slotW * idx + slotW / 2f
                    val isDimmed = scrubbedIndex != null && scrubbedIndex != idx
                    val alpha = if (isDimmed) 0.32f else 1f

                    if (scrubbedIndex == idx) {
                        drawLine(
                            color = cursorColor,
                            start = Offset(centerX, 0f),
                            end = Offset(centerX, size.height),
                            strokeWidth = 1.5.dp.toPx(),
                        )
                    }

                    val inH = if (bucket.inflowPaisa > 0L) {
                        ((bucket.inflowPaisa.toFloat() / maxPaisa.toFloat()) * plotHeight).coerceAtLeast(4.dp.toPx())
                    } else {
                        0f
                    }
                    val outH = if (bucket.outflowPaisa > 0L) {
                        ((bucket.outflowPaisa.toFloat() / maxPaisa.toFloat()) * plotHeight).coerceAtLeast(4.dp.toPx())
                    } else {
                        0f
                    }

                    val inLeft = centerX - groupWidth / 2f
                    val outLeft = inLeft + barW + barGap

                    if (inH > 0f) {
                        drawRoundRect(
                            color = inflowColor.copy(alpha = alpha),
                            topLeft = Offset(inLeft, topPad + plotHeight - inH),
                            size = Size(barW, inH),
                            cornerRadius = cornerR,
                        )
                    }
                    if (outH > 0f) {
                        drawRoundRect(
                            color = outflowColor.copy(alpha = alpha),
                            topLeft = Offset(outLeft, topPad + plotHeight - outH),
                            size = Size(barW, outH),
                            cornerRadius = cornerR,
                        )
                    }
                }
            } else {
                // Net Cashflow Trend Line with sign-aware Gradient Fill & Zero Baseline
                val nets = buckets.map { it.netPaisa }
                val minVal = minOf(0L, nets.minOrNull() ?: 0L)
                val maxVal = maxOf(0L, nets.maxOrNull() ?: 0L)
                val span = (maxVal - minVal).coerceAtLeast(1L).toFloat()

                fun yFor(value: Long): Float {
                    val ratio = (value - minVal).toFloat() / span
                    return topPad + plotHeight * (1f - ratio)
                }

                val zeroY = yFor(0L)
                drawLine(
                    color = cursorColor.copy(alpha = 0.45f),
                    start = Offset(0f, zeroY),
                    end = Offset(size.width, zeroY),
                    strokeWidth = 1.2.dp.toPx(),
                )

                val points = buckets.mapIndexed { idx, bucket ->
                    Offset(slotW * idx + slotW / 2f, yFor(bucket.netPaisa))
                }

                val allNonPositive = maxVal == 0L && minVal < 0L
                val curveTint = if (allNonPositive) outflowColor else netColor

                if (points.size >= 2) {
                    val linePath = Path().apply {
                        moveTo(points.first().x, points.first().y)
                        for (i in 1 until points.size) {
                            val prev = points[i - 1]
                            val curr = points[i]
                            val midX = (prev.x + curr.x) / 2f
                            cubicTo(midX, prev.y, midX, curr.y, curr.x, curr.y)
                        }
                    }
                    val fillPath = Path().apply {
                        addPath(linePath)
                        lineTo(points.last().x, zeroY)
                        lineTo(points.first().x, zeroY)
                        close()
                    }
                    val fillBrush = if (allNonPositive) {
                        Brush.verticalGradient(
                            colors = listOf(outflowColor.copy(alpha = 0.02f), outflowColor.copy(alpha = 0.28f)),
                            startY = zeroY,
                            endY = topPad + plotHeight,
                        )
                    } else {
                        Brush.verticalGradient(
                            colors = listOf(netColor.copy(alpha = 0.28f), netColor.copy(alpha = 0.02f)),
                            startY = topPad,
                            endY = zeroY.coerceAtLeast(topPad + 1f),
                        )
                    }
                    drawPath(path = fillPath, brush = fillBrush)
                    drawPath(
                        path = linePath,
                        color = curveTint,
                        style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }

                points.forEachIndexed { idx, pt ->
                    val bucket = buckets[idx]
                    val isSelected = scrubbedIndex == idx
                    if (isSelected) {
                        drawLine(
                            color = cursorColor,
                            start = Offset(pt.x, 0f),
                            end = Offset(pt.x, size.height),
                            strokeWidth = 1.5.dp.toPx(),
                        )
                    }
                    val dotColor = when {
                        !bucket.hasActivity -> neutralDotColor
                        bucket.netPaisa >= 0L -> inflowColor
                        else -> outflowColor
                    }
                    drawCircle(
                        color = dotColor,
                        radius = if (isSelected) 5.5.dp.toPx() else if (bucket.hasActivity) 3.4.dp.toPx() else 2.2.dp.toPx(),
                        center = pt,
                    )
                }
            }
        }

        // Evenly spaced X-axis tick labels (all 12 single-letter months fit cleanly in Year mode)
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            buckets.forEachIndexed { idx, bucket ->
                Text(
                    text = bucket.shortLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (scrubbedIndex == idx) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun FlowReadoutMini(
    label: String,
    amountPaisa: Long,
    color: Color,
    showPlus: Boolean,
    prefs: UserPreferences,
    privacyMasked: Boolean,
    alignment: Alignment.Horizontal,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, horizontalAlignment = alignment) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        NagareMoneyText(
            amountPaisa = amountPaisa,
            style = NagareThemeTokens.numeric.moneyMicro,
            color = color,
            showPlusForPositive = showPlus,
            showZeroDecimals = prefs.showZeroDecimalsOnSummary,
            groupingStyle = prefs.groupingStyle,
            privacyMasked = privacyMasked,
        )
    }
}

@Composable
private fun CategoryBreakdownCard(
    categories: List<CategoryTotalRow>,
    categoryModeIndex: Int,
    onCategoryModeChange: (Int) -> Unit,
    selectedBucketKey: String?,
    onSelectBucketKey: (String) -> Unit,
    onClearSelection: () -> Unit,
    isDark: Boolean,
    prefs: UserPreferences,
    privacyMasked: Boolean,
    onDrillDown: (CategoryTotalRow) -> Unit,
    modifier: Modifier = Modifier,
) {
    val totalPaisa = remember(categories) { categories.sumOf { it.totalPaisa } }
    val selectedRow = remember(categories, selectedBucketKey) {
        categories.firstOrNull { it.bucketKey == selectedBucketKey }
    }
    val slices = remember(categories, totalPaisa, isDark) {
        if (totalPaisa <= 0L) {
            emptyList()
        } else {
            val rawSweeps = categories.map { row ->
                ((row.totalPaisa.toDouble() / totalPaisa.toDouble()) * 360.0).toFloat().coerceAtLeast(4f)
            }
            val sweepSum = rawSweeps.sum().coerceAtLeast(1f)
            var cursor = 0f
            categories.mapIndexed { idx, row ->
                val sweep = (rawSweeps[idx] / sweepSum) * 360f
                val start = cursor
                cursor += sweep
                DonutSlice(
                    row = row,
                    color = categoryTokenColor(row.colorToken, idx, isDark),
                    startDeg = start,
                    sweepDeg = sweep,
                    pct = ((row.totalPaisa.toDouble() / totalPaisa.toDouble()) * 100.0).roundToInt(),
                )
            }
        }
    }

    NagareCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Categories",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            SingleChoiceSegmentedButtonRow {
                listOf("Outflow", "Inflow").forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = categoryModeIndex == idx,
                        onClick = { onCategoryModeChange(idx) },
                        shape = SegmentedButtonDefaults.itemShape(idx, 2),
                        colors = NagareThemeTokens.segmentedButtonColors(),
                        icon = {},
                    ) {
                        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    }
                }
            }
        }

        if (slices.isEmpty()) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "No ${if (categoryModeIndex == 0) "outflow" else "inflow"} categories recorded in this period.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@NagareCard
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Centered Interactive Donut Canvas with strictly bounded inner-hole readout
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier.size(196.dp),
                contentAlignment = Alignment.Center,
            ) {
                val view = LocalView.current
                Canvas(
                    modifier = Modifier
                        .size(196.dp)
                        .pointerInput(slices, selectedBucketKey) {
                            detectTapGestures { tap ->
                                val cx = size.width / 2f
                                val cy = size.height / 2f
                                val dx = tap.x - cx
                                val dy = tap.y - cy
                                val dist = hypot(dx, dy)
                                val outerR = minOf(cx, cy)
                                val selectedStrokePx = 30.dp.toPx()
                                val innerR = (outerR - selectedStrokePx - 6.dp.toPx()).coerceAtLeast(outerR * 0.52f)
                                if (dist < innerR) {
                                    if (selectedBucketKey != null) {
                                        onClearSelection()
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                } else if (dist <= outerR) {
                                    // 0 deg at 12 o'clock, clockwise, normalized [0, 360)
                                    val rawDeg = (atan2(dy.toDouble(), dx.toDouble()) * 180.0 / PI + 90.0).toFloat()
                                    val deg = ((rawDeg % 360f) + 360f) % 360f
                                    val hit = slices.firstOrNull { deg >= it.startDeg && deg < it.startDeg + it.sweepDeg }
                                        ?: slices.lastOrNull()
                                    if (hit != null) {
                                        onSelectBucketKey(hit.row.bucketKey)
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                }
                            }
                        },
                ) {
                    val baseStroke = 24.dp.toPx()
                    val selectedStroke = 30.dp.toPx()
                    val gapDeg = if (slices.size > 1) 2.5f else 0f
                    val inset = selectedStroke / 2f + 2.dp.toPx()
                    val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                    val topLeft = Offset(inset, inset)

                    slices.forEach { slice ->
                        val isSelected = selectedBucketKey == slice.row.bucketKey
                        val isDimmed = selectedBucketKey != null && !isSelected
                        val strokeW = if (isSelected) selectedStroke else baseStroke
                        val drawSweep = (slice.sweepDeg - gapDeg).coerceAtLeast(1.5f)
                        drawArc(
                            color = slice.color.copy(alpha = if (isDimmed) 0.30f else 1f),
                            startAngle = slice.startDeg - 90f + gapDeg / 2f,
                            sweepAngle = drawSweep,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = strokeW, cap = StrokeCap.Butt),
                        )
                    }
                }

                // Strictly constrained within the donut inner hole (<= 112.dp)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.widthIn(max = 112.dp),
                ) {
                    Text(
                        text = selectedRow?.categoryName ?: if (categoryModeIndex == 0) "Total Outflow" else "Total Inflow",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    NagareMoneyText(
                        amountPaisa = selectedRow?.totalPaisa ?: totalPaisa,
                        style = NagareThemeTokens.numeric.moneyRow,
                        color = MaterialTheme.colorScheme.onSurface,
                        showZeroDecimals = prefs.showZeroDecimalsOnSummary,
                        groupingStyle = prefs.groupingStyle,
                        privacyMasked = privacyMasked,
                    )
                    selectedRow?.let { sel ->
                        val pct = ((sel.totalPaisa.toDouble() / totalPaisa.coerceAtLeast(1L).toDouble()) * 100.0).roundToInt()
                        Text(
                            text = if (privacyMasked) "••% · ${sel.txnCount}" else "$pct% · ${sel.txnCount}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Ranked Category Breakdown Rows with >=48dp Drill-Down to Ledger
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            slices.forEach { slice ->
                val isSelected = selectedBucketKey == slice.row.bucketKey
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelectBucketKey(slice.row.bucketKey) },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 8.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(slice.color),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = slice.row.categoryName,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (privacyMasked) {
                                    "••% · ${slice.row.txnCount} ${if (slice.row.txnCount == 1) "entry" else "entries"}"
                                } else {
                                    "${slice.pct}% · ${slice.row.txnCount} ${if (slice.row.txnCount == 1) "entry" else "entries"}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        NagareMoneyText(
                            amountPaisa = slice.row.totalPaisa,
                            style = NagareThemeTokens.numeric.moneyMicro,
                            color = MaterialTheme.colorScheme.onSurface,
                            showZeroDecimals = prefs.showZeroDecimalsOnSummary,
                            groupingStyle = prefs.groupingStyle,
                            privacyMasked = privacyMasked,
                        )
                        if (slice.row.categoryId != null) {
                            IconButton(
                                onClick = { onDrillDown(slice.row) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ChevronRight,
                                    contentDescription = "View ${slice.row.categoryName} in Ledger",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.size(48.dp))
                        }
                    }
                }
            }
        }
    }
}

private data class DonutSlice(
    val row: CategoryTotalRow,
    val color: Color,
    val startDeg: Float,
    val sweepDeg: Float,
    val pct: Int,
)

@Composable
private fun RankedBarRow(
    label: String,
    sublabel: String,
    amountPaisa: Long,
    fraction: Float,
    barColor: Color,
    prefs: UserPreferences,
    privacyMasked: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(sublabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            NagareMoneyText(
                amountPaisa = amountPaisa,
                style = NagareThemeTokens.numeric.moneyMicro,
                color = MaterialTheme.colorScheme.onSurface,
                showZeroDecimals = prefs.showZeroDecimalsOnSummary,
                groupingStyle = prefs.groupingStyle,
                privacyMasked = privacyMasked,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(barColor.copy(alpha = 0.85f)),
            )
        }
    }
}

@Composable
private fun AccountDistributionCard(
    accounts: List<AccountWithBalanceRow>,
    isDark: Boolean,
    prefs: UserPreferences,
    privacyMasked: Boolean,
    modifier: Modifier = Modifier,
) {
    val semantic = NagareThemeTokens.semantic
    // Precompute stable account->color mapping so bar segment and legend dot ALWAYS match
    val colorByAccountId = remember(accounts, isDark) {
        accounts.mapIndexed { idx, acct ->
            acct.id to categoryTokenColor(acct.colorToken, idx, isDark)
        }.toMap()
    }
    val positiveAccounts = remember(accounts) { accounts.filter { it.balancePaisa > 0L } }
    val positiveTotal = remember(positiveAccounts) { positiveAccounts.sumOf { it.balancePaisa } }

    NagareCard(modifier = modifier) {
        NagareSectionHeader(title = "ACCOUNT DISTRIBUTION")
        Spacer(modifier = Modifier.height(10.dp))

        if (positiveTotal > 0L) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(999.dp)),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                positiveAccounts.forEach { acct ->
                    val weight = (acct.balancePaisa.toFloat() / positiveTotal.toFloat()).coerceAtLeast(0.03f)
                    val segColor = colorByAccountId[acct.id] ?: MaterialTheme.colorScheme.primary
                    Box(
                        modifier = Modifier
                            .weight(weight)
                            .height(10.dp)
                            .background(segColor),
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            accounts.forEach { acct ->
                val color = if (acct.balancePaisa < 0L) semantic.outflow else (colorByAccountId[acct.id] ?: MaterialTheme.colorScheme.primary)
                val shareText = when {
                    privacyMasked -> "••% share"
                    acct.balancePaisa < 0L -> "Overdrawn"
                    positiveTotal <= 0L -> "0% share"
                    else -> "${((acct.balancePaisa.toDouble() / positiveTotal.toDouble()) * 100.0).roundToInt()}% share"
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(color))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = acct.name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = shareText,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (acct.balancePaisa < 0L && !privacyMasked) semantic.outflow else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    NagareMoneyText(
                        amountPaisa = acct.balancePaisa,
                        style = NagareThemeTokens.numeric.moneyMicro,
                        color = if (acct.balancePaisa < 0L) semantic.outflow else MaterialTheme.colorScheme.onSurface,
                        showZeroDecimals = prefs.showZeroDecimalsOnSummary,
                        groupingStyle = prefs.groupingStyle,
                        privacyMasked = privacyMasked,
                    )
                }
            }
        }
    }
}

private fun buildContinuousBuckets(
    kind: PeriodKind,
    startEpochMs: Long,
    endExclusiveEpochMs: Long,
    raw: List<FlowBucketRow>,
): List<ChartBucket> {
    val startDate = KarachiCalendar.localDate(startEpochMs)
    val endDate = KarachiCalendar.localDate(endExclusiveEpochMs)
    val byKey = raw.associateBy { it.bucketKey }

    return when (kind) {
        PeriodKind.WEEK -> (0L until 7L).map { d ->
            val date = startDate.plusDays(d)
            val row = byKey[date.toEpochDay().toString()]
            val dow = date.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }
            ChartBucket(
                shortLabel = dow.take(3),
                detailLabel = "$dow, ${date.dayOfMonth} ${date.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }}",
                inflowPaisa = row?.inflowPaisa ?: 0L,
                outflowPaisa = row?.outflowPaisa ?: 0L,
            )
        }
        PeriodKind.MONTH -> {
            val result = mutableListOf<ChartBucket>()
            var cursor = startDate
            var idx = 1
            while (cursor.isBefore(endDate)) {
                val next = minOf(cursor.plusDays(7), endDate)
                var sumIn = 0L
                var sumOut = 0L
                var day = cursor
                while (day.isBefore(next)) {
                    val row = byKey[day.toEpochDay().toString()]
                    if (row != null) {
                        sumIn += row.inflowPaisa
                        sumOut += row.outflowPaisa
                    }
                    day = day.plusDays(1)
                }
                val monthAbbr = cursor.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }
                result += ChartBucket(
                    shortLabel = "W$idx",
                    detailLabel = "${cursor.dayOfMonth}–${next.minusDays(1).dayOfMonth} $monthAbbr",
                    inflowPaisa = sumIn,
                    outflowPaisa = sumOut,
                )
                cursor = next
                idx++
            }
            result
        }
        PeriodKind.YEAR -> (0L until 12L).map { m ->
            val date = startDate.plusMonths(m)
            val key = String.format(Locale.US, "%04d-%02d", date.year, date.monthValue)
            val row = byKey[key]
            val abbr = date.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }
            ChartBucket(
                shortLabel = abbr.take(1),
                detailLabel = "$abbr ${date.year}",
                inflowPaisa = row?.inflowPaisa ?: 0L,
                outflowPaisa = row?.outflowPaisa ?: 0L,
            )
        }
    }
}

private fun categoryTokenColor(token: String, fallbackIndex: Int, isDark: Boolean): Color {
    val palette = if (isDark) {
        listOf(
            Color(0xFFFB7185), // coral
            Color(0xFF34D399), // emerald
            Color(0xFF38BDF8), // cyan
            Color(0xFFFBBF24), // amber
            Color(0xFFA78BFA), // violet
            Color(0xFF818CF8), // indigo
            Color(0xFF2DD4BF), // teal
            Color(0xFF94A3B8), // slate
        )
    } else {
        listOf(
            Color(0xFFE11D48), // coral
            Color(0xFF059669), // emerald
            Color(0xFF0284C7), // cyan
            Color(0xFFD97706), // amber
            Color(0xFF7C3AED), // violet
            Color(0xFF4F46E5), // indigo
            Color(0xFF0D9488), // teal
            Color(0xFF64748B), // slate
        )
    }
    return when (token.lowercase()) {
        "coral" -> palette[0]
        "emerald" -> palette[1]
        "cyan" -> palette[2]
        "amber" -> palette[3]
        "violet" -> palette[4]
        "indigo" -> palette[5]
        "teal" -> palette[6]
        "slate" -> palette[7]
        else -> palette[abs(fallbackIndex) % palette.size]
    }
}
