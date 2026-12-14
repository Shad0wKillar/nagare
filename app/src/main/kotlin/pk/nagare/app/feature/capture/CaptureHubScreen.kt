package pk.nagare.app.feature.capture

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import pk.nagare.app.ui.components.NagareEmptyState
import pk.nagare.app.ui.theme.NagareThemeTokens

private val CaptureTabs = listOf("Review", "Rules", "Simulator")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptureHubScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                title = { Text("SMS Capture Hub") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = innerPadding.calculateTopPadding() + 8.dp,
                bottom = innerPadding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "capture_tabs", contentType = "tabs") {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    CaptureTabs.forEachIndexed { idx, label ->
                        SegmentedButton(
                            selected = tabIndex == idx,
                            onClick = { tabIndex = idx },
                            shape = SegmentedButtonDefaults.itemShape(idx, CaptureTabs.size),
                            colors = NagareThemeTokens.segmentedButtonColors(),
                            icon = {},
                        ) {
                            Text(label)
                        }
                    }
                }
            }

            item(key = "capture_content", contentType = "empty") {
                when (tabIndex) {
                    0 -> NagareEmptyState(
                        icon = Icons.Outlined.MarkEmailRead,
                        title = "All caught up",
                        subtitle = "Auto-captured JazzCash, EasyPaisa, SadaPay, NayaPay, and bank SMS entries waiting for notes will appear here.",
                    )
                    1 -> NagareEmptyState(
                        icon = Icons.AutoMirrored.Outlined.Rule,
                        title = "Pakistani Bank & Wallet Rules",
                        subtitle = "Built-in rules for JazzCash, EasyPaisa, Meezan, HBL, UBL, Alfalah, MCB, ABL, SadaPay, and NayaPay plus custom user rules.",
                    )
                    else -> NagareEmptyState(
                        icon = Icons.Outlined.Science,
                        title = "SMS Parser Simulator",
                        subtitle = "Paste any bank or JazzCash SMS to inspect extracted paisa, fees, balance, and TID live before importing.",
                    )
                }
            }
        }
    }
}
