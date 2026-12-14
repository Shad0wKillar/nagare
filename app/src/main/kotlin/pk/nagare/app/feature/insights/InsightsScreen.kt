package pk.nagare.app.feature.insights

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import pk.nagare.app.data.UserPreferences
import pk.nagare.app.ui.components.NagareCard
import pk.nagare.app.ui.components.NagareEmptyState
import pk.nagare.app.ui.components.NagareMoneyText
import pk.nagare.app.ui.theme.NagareThemeTokens

@Composable
fun InsightsScreen(
    prefs: UserPreferences,
    privacyMasked: Boolean,
    onOpenQuickAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var periodIndex by rememberSaveable { mutableIntStateOf(1) }
    val periods = listOf("Week", "Month", "Year")

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "insights_period", contentType = "period") {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                periods.forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = periodIndex == idx,
                        onClick = { periodIndex = idx },
                        shape = SegmentedButtonDefaults.itemShape(idx, periods.size),
                    ) {
                        Text(label)
                    }
                }
            }
        }

        item(key = "kpi_row", contentType = "kpi") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                NagareCard(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "SAVINGS RATE",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "—",
                        style = NagareThemeTokens.numeric.moneyCard,
                        color = MaterialTheme.colorScheme.onSurface,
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
                        amountPaisa = 0L,
                        style = NagareThemeTokens.numeric.moneyCard,
                        showZeroDecimals = false,
                        groupingStyle = prefs.groupingStyle,
                        privacyMasked = privacyMasked,
                    )
                }
            }
        }

        item(key = "insights_empty", contentType = "empty") {
            NagareEmptyState(
                icon = Icons.Outlined.BarChart,
                title = "No ${periods[periodIndex].lowercase()} analytics yet",
                subtitle = "Once you record transactions or capture bank SMS, interactive cashflow bars, net trend lines, and category drill-down charts appear here.",
                primaryLabel = "Record a Transaction",
                onPrimaryClick = onOpenQuickAdd,
            )
        }
    }
}
