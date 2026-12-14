package pk.nagare.app.feature.ledger

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import pk.nagare.app.ui.components.NagareEmptyState

@Composable
fun LedgerScreen(
    onOpenQuickAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selectedFilter by rememberSaveable { mutableStateOf("All") }
    val filters = listOf("All", "Outflow", "Inflow", "Transfer", "IOU", "Needs Note")

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "search_box", contentType = "search") {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Search notes, merchants, people, amounts...") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
            )
        }

        item(key = "filter_chips", contentType = "filters") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filters, key = { it }, contentType = { "chip" }) { label ->
                    FilterChip(
                        selected = selectedFilter == label,
                        onClick = { selectedFilter = label },
                        label = { Text(label) },
                    )
                }
            }
        }

        item(key = "ledger_empty", contentType = "empty") {
            Column(modifier = Modifier.padding(top = 8.dp)) {
                NagareEmptyState(
                    icon = Icons.AutoMirrored.Outlined.ReceiptLong,
                    title = if (query.isBlank() && selectedFilter == "All") {
                        "No statement entries yet"
                    } else {
                        "No entries match \"$selectedFilter\""
                    },
                    subtitle = "All manual cash logs and auto-captured JazzCash/bank SMS statements will appear here with running balances and inline notes.",
                    primaryLabel = if (query.isNotBlank() || selectedFilter != "All") {
                        "Reset Filters"
                    } else {
                        "Add First Entry"
                    },
                    onPrimaryClick = {
                        if (query.isNotBlank() || selectedFilter != "All") {
                            query = ""
                            selectedFilter = "All"
                        } else {
                            onOpenQuickAdd()
                        }
                    },
                )
            }
        }
    }
}
