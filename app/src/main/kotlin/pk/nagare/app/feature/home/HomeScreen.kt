package pk.nagare.app.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pk.nagare.app.data.UserPreferences
import pk.nagare.app.feature.entry.QuickAddType
import pk.nagare.app.ui.components.NagareCard
import pk.nagare.app.ui.components.NagareEmptyState
import pk.nagare.app.ui.components.NagareMoneyText
import pk.nagare.app.ui.components.NagareSectionHeader
import pk.nagare.app.ui.components.NagareStatusPill
import pk.nagare.app.ui.theme.NagareThemeTokens

@Immutable
private data class AccountPreviewPill(
    val id: String,
    val name: String,
    val balancePaisa: Long,
)

private val HomePeriods = listOf("Week", "Month", "Year")
private val PlaceholderAccounts = listOf(
    AccountPreviewPill("cash", "Cash", 0L),
    AccountPreviewPill("jazzcash", "JazzCash", 0L),
    AccountPreviewPill("bank", "Bank", 0L),
)

@Composable
fun HomeScreen(
    listState: LazyListState,
    prefs: UserPreferences,
    privacyMasked: Boolean,
    onOpenQuickAdd: (QuickAddType) -> Unit,
    onOpenCaptureHub: () -> Unit,
    onNavigateToLedger: () -> Unit,
    onNavigateToVault: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = NagareThemeTokens.semantic
    var selectedPeriodIndex by rememberSaveable { mutableIntStateOf(1) }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "hero", contentType = "hero") {
            NagareCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Text(
                    text = "TOTAL LIQUID PKR",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(4.dp))
                NagareMoneyText(
                    amountPaisa = 0L,
                    style = NagareThemeTokens.numeric.moneyHero,
                    minorFontSize = 20.sp,
                    showZeroDecimals = prefs.showZeroDecimalsOnSummary,
                    groupingStyle = prefs.groupingStyle,
                    privacyMasked = privacyMasked,
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NagareStatusPill(
                        text = "100% Local Ledger",
                        containerColor = semantic.inflowContainer,
                        contentColor = semantic.inflow,
                    )
                    NagareStatusPill(
                        text = "Exact Paisa",
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }

        item(key = "account_pills", contentType = "accounts") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                NagareSectionHeader(
                    title = "ACCOUNTS",
                    modifier = Modifier.padding(start = 16.dp, end = 8.dp),
                    trailing = {
                        TextButton(
                            onClick = onNavigateToVault,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("Manage")
                        }
                    },
                )
                // Full-bleed horizontal carousel so edge cards scroll smoothly to the screen border
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(PlaceholderAccounts, key = { it.id }, contentType = { "acct_pill" }) { account ->
                        NagareCard(
                            modifier = Modifier.widthIn(min = 128.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                            onClick = onNavigateToVault,
                        ) {
                            Text(
                                text = account.name,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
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

        item(key = "period_flow", contentType = "flow_card") {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    HomePeriods.forEachIndexed { index, label ->
                        SegmentedButton(
                            selected = selectedPeriodIndex == index,
                            onClick = { selectedPeriodIndex = index },
                            shape = SegmentedButtonDefaults.itemShape(index, HomePeriods.size),
                            colors = NagareThemeTokens.segmentedButtonColors(),
                            icon = {},
                        ) {
                            Text(label)
                        }
                    }
                }
                NagareCard {
                    Text(
                        text = "${HomePeriods[selectedPeriodIndex]} Cashflow",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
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
                                amountPaisa = 0L,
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
                                amountPaisa = 0L,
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
                                amountPaisa = 0L,
                                style = NagareThemeTokens.numeric.moneyRow,
                                showZeroDecimals = prefs.showZeroDecimalsOnSummary,
                                groupingStyle = prefs.groupingStyle,
                                privacyMasked = privacyMasked,
                            )
                        }
                    }
                }
            }
        }

        item(key = "onboarding_empty", contentType = "empty") {
            NagareEmptyState(
                modifier = Modifier.padding(horizontal = 16.dp),
                icon = Icons.Outlined.AccountBalanceWallet,
                title = "Ready to track every paisa",
                subtitle = "Set up your Cash, JazzCash, and Bank accounts or test Pakistani SMS auto-capture.",
                primaryLabel = "Log First Entry",
                onPrimaryClick = { onOpenQuickAdd(QuickAddType.OUTFLOW) },
                secondaryLabel = "SMS Hub",
                onSecondaryClick = onOpenCaptureHub,
            )
        }

        item(key = "view_ledger", contentType = "footer") {
            NagareCard(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                onClick = onNavigateToLedger,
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
                                text = "Search, filter, inline notes & CSV export",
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
