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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pk.nagare.app.data.UserPreferences
import pk.nagare.app.ui.components.NagareCard
import pk.nagare.app.ui.components.NagareEmptyState
import pk.nagare.app.ui.components.NagareMoneyText
import pk.nagare.app.ui.components.NagareSectionHeader
import pk.nagare.app.ui.components.NagareStatusPill
import pk.nagare.app.ui.theme.NagareThemeTokens

private data class AccountPreviewPill(
    val id: String,
    val name: String,
    val balancePaisa: Long,
)

@Composable
fun HomeScreen(
    prefs: UserPreferences,
    privacyMasked: Boolean,
    onOpenQuickAdd: () -> Unit,
    onOpenCaptureHub: () -> Unit,
    onNavigateToLedger: () -> Unit,
    onNavigateToVault: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = NagareThemeTokens.semantic
    val haptics = LocalHapticFeedback.current
    var selectedPeriodIndex by rememberSaveable { mutableIntStateOf(1) } // 0=Week, 1=Month, 2=Year
    val periods = listOf("Week", "Month", "Year")
    val placeholderAccounts = listOf(
        AccountPreviewPill("cash", "Cash", 0L),
        AccountPreviewPill("jazzcash", "JazzCash", 0L),
        AccountPreviewPill("bank", "Bank", 0L),
    )

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "hero", contentType = "hero") {
            NagareCard {
                Text(
                    text = "TOTAL LIQUID PKR",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(6.dp))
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
                        contentColor = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        item(key = "account_pills", contentType = "accounts") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NagareSectionHeader(
                    title = "ACCOUNTS",
                    trailing = {
                        TextButton(onClick = onNavigateToVault) {
                            Text("Manage")
                        }
                    },
                )
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(placeholderAccounts, key = { it.id }, contentType = { "acct_pill" }) { account ->
                        NagareCard(
                            modifier = Modifier.widthIn(min = 132.dp),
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
                                showZeroDecimals = false,
                                groupingStyle = prefs.groupingStyle,
                                privacyMasked = privacyMasked,
                            )
                        }
                    }
                    item(key = "transfer_shortcut", contentType = "action_pill") {
                        FilterChip(
                            selected = false,
                            onClick = onOpenQuickAdd,
                            label = { Text("Transfer") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.SwapHoriz,
                                    contentDescription = null,
                                )
                            },
                            modifier = Modifier.height(64.dp),
                        )
                    }
                }
            }
        }

        item(key = "period_flow", contentType = "flow_card") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    periods.forEachIndexed { index, label ->
                        SegmentedButton(
                            selected = selectedPeriodIndex == index,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                selectedPeriodIndex = index
                            },
                            shape = SegmentedButtonDefaults.itemShape(index, periods.size),
                        ) {
                            Text(label)
                        }
                    }
                }
                NagareCard {
                    Text(
                        text = "${periods[selectedPeriodIndex]} Cashflow",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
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
                        Column {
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
                        Column(horizontalAlignment = Alignment.End) {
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
                icon = Icons.Outlined.AccountBalanceWallet,
                title = "Ready to track every paisa",
                subtitle = "Set up your Cash, JazzCash, and Bank accounts or test Pakistani SMS auto-capture.",
                primaryLabel = "Log First Entry",
                onPrimaryClick = onOpenQuickAdd,
                secondaryLabel = "SMS Hub",
                onSecondaryClick = onOpenCaptureHub,
            )
        }

        item(key = "view_ledger", contentType = "footer") {
            NagareCard(
                onClick = onNavigateToLedger,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.MarkEmailUnread,
                            contentDescription = null,
                            tint = semantic.attention,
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
                        imageVector = Icons.Outlined.Add,
                        contentDescription = "Open Ledger",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}
