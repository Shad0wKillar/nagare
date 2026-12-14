package pk.nagare.app.feature.ledger

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import pk.nagare.app.feature.entry.QuickAddType
import pk.nagare.app.ui.components.NagareEmptyState
import pk.nagare.app.ui.theme.NagareThemeTokens

private val LedgerFilters = listOf("All", "Outflow", "Inflow", "Transfer", "IOU", "Needs Note")

@Composable
fun LedgerScreen(
    listState: LazyListState,
    onOpenQuickAdd: (QuickAddType) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selectedFilter by rememberSaveable { mutableStateOf("All") }

    val hasActiveFilter = query.isNotBlank() || selectedFilter != "All"
    val emptyTitle = when {
        query.isNotBlank() && selectedFilter != "All" -> "No $selectedFilter entries match \"$query\""
        query.isNotBlank() -> "No entries match \"$query\""
        selectedFilter != "All" -> "No $selectedFilter entries yet"
        else -> "No statement entries yet"
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "search_box", contentType = "search") {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                placeholder = {
                    Text(
                        text = "Search notes, merchants, amounts...",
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
                shape = MaterialTheme.shapes.medium,
            )
        }

        item(key = "filter_chips", contentType = "filters") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(LedgerFilters, key = { it }, contentType = { "chip" }) { label ->
                    FilterChip(
                        selected = selectedFilter == label,
                        onClick = { selectedFilter = label },
                        colors = NagareThemeTokens.filterChipColors(),
                        label = { Text(label) },
                    )
                }
            }
        }

        item(key = "ledger_empty", contentType = "empty") {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                NagareEmptyState(
                    icon = Icons.AutoMirrored.Outlined.ReceiptLong,
                    title = emptyTitle,
                    subtitle = "All manual cash logs and auto-captured JazzCash/bank SMS statements will appear here with running balances and inline notes.",
                    primaryLabel = if (hasActiveFilter) "Reset Filters" else "Add First Entry",
                    onPrimaryClick = {
                        if (hasActiveFilter) {
                            query = ""
                            selectedFilter = "All"
                        } else {
                            onOpenQuickAdd(QuickAddType.OUTFLOW)
                        }
                    },
                )
            }
        }
    }
}
