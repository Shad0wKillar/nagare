package pk.nagare.app.feature.vault

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.Group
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
import pk.nagare.app.feature.entry.QuickAddType
import pk.nagare.app.ui.components.NagareEmptyState
import pk.nagare.app.ui.theme.NagareThemeTokens

private val VaultSegments = listOf("Accounts", "People & IOUs")

@Composable
fun VaultScreen(
    listState: LazyListState,
    onOpenQuickAdd: (QuickAddType) -> Unit,
    modifier: Modifier = Modifier,
) {
    var segmentIndex by rememberSaveable { mutableIntStateOf(0) }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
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
            item(key = "accounts_empty", contentType = "empty") {
                NagareEmptyState(
                    icon = Icons.Outlined.AccountBalance,
                    title = "Cash, JazzCash & Bank Accounts",
                    subtitle = "Manage opening balances, ATM Bank → Cash transfers, and live SMS balance reconciliation here.",
                    primaryLabel = "New Transfer",
                    onPrimaryClick = { onOpenQuickAdd(QuickAddType.TRANSFER) },
                )
            }
        } else {
            item(key = "people_empty", contentType = "empty") {
                NagareEmptyState(
                    icon = Icons.Outlined.Group,
                    title = "No open IOUs",
                    subtitle = "Track who owes you and whom you owe from split cash or JazzCash payments, with 1-tap partial or full settlements.",
                    primaryLabel = "Record IOU",
                    onPrimaryClick = { onOpenQuickAdd(QuickAddType.IOU) },
                )
            }
        }
    }
}
