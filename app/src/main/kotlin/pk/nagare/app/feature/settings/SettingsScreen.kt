package pk.nagare.app.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.MicNone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import pk.nagare.app.data.UserPreferences
import pk.nagare.app.ui.components.NagareCard
import pk.nagare.app.ui.components.NagareSectionHeader
import pk.nagare.app.ui.components.NagareStatusPill
import pk.nagare.app.ui.theme.NagareThemeTokens
import pk.nagare.app.ui.theme.ThemeMode
import pk.nagare.core.model.NumberGroupingStyle

private val ThemeOptions = listOf(
    ThemeMode.DARK to "Dark",
    ThemeMode.LIGHT to "Light",
    ThemeMode.SYSTEM to "System",
)

private val GroupingOptions = listOf(
    NumberGroupingStyle.STANDARD to "145,000",
    NumberGroupingStyle.SOUTH_ASIAN to "1,45,000",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    prefs: UserPreferences,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetPrivacyOnLaunch: (Boolean) -> Unit,
    onSetGroupingStyle: (NumberGroupingStyle) -> Unit,
    onSetShowZeroDecimals: (Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var roadmapDialogTopic by rememberSaveable { mutableStateOf<String?>(null) }
    val semantic = NagareThemeTokens.semantic

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                title = { Text("Settings") },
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
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "appearance", contentType = "appearance") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    NagareSectionHeader(title = "APPEARANCE & FORMATTING")
                    NagareCard {
                        Text(
                            text = "Theme",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            ThemeOptions.forEachIndexed { idx, (mode, label) ->
                                SegmentedButton(
                                    selected = prefs.themeMode == mode,
                                    onClick = { onSetThemeMode(mode) },
                                    shape = SegmentedButtonDefaults.itemShape(idx, ThemeOptions.size),
                                    colors = NagareThemeTokens.segmentedButtonColors(),
                                    icon = {},
                                ) {
                                    Text(label)
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "Number Grouping",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            GroupingOptions.forEachIndexed { idx, (style, label) ->
                                SegmentedButton(
                                    selected = prefs.groupingStyle == style,
                                    onClick = { onSetGroupingStyle(style) },
                                    shape = SegmentedButtonDefaults.itemShape(idx, GroupingOptions.size),
                                    colors = NagareThemeTokens.segmentedButtonColors(),
                                    icon = {},
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontFeatureSettings = "tnum",
                                        ),
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        SettingsToggleRow(
                            title = "Hide balances on launch",
                            subtitle = "Start in Privacy Mode (Rs.\u00A0•••••) until toggled",
                            checked = prefs.privacyOnLaunch,
                            onCheckedChange = onSetPrivacyOnLaunch,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        SettingsToggleRow(
                            title = "Show .00 paisa on summaries",
                            subtitle = "Ledger statements always keep exact paisa",
                            checked = prefs.showZeroDecimalsOnSummary,
                            onCheckedChange = onSetShowZeroDecimals,
                        )
                    }
                }
            }

            item(key = "roadmap", contentType = "roadmap") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    NagareSectionHeader(title = "EXTENSIBLE MODULES (PHASE 2)")
                    NagareCard(
                        onClick = { roadmapDialogTopic = "Cloud Sync" },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CloudSync,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Cloud Sync (Cloudflare / VPS)", style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "Local-only right now · Persistent sync outbox ready",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            NagareStatusPill(
                                text = "Soon",
                                containerColor = semantic.transferContainer,
                                contentColor = semantic.transfer,
                            )
                        }
                    }

                    NagareCard(
                        onClick = { roadmapDialogTopic = "Voice Quick-Add" },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.MicNone,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Zero-Touch Voice Entry", style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "Hands-free English/Urdu logging with offline audio queue",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            NagareStatusPill(
                                text = "Soon",
                                containerColor = semantic.transferContainer,
                                contentColor = semantic.transfer,
                            )
                        }
                    }
                }
            }
        }
    }

    roadmapDialogTopic?.let { topic ->
        AlertDialog(
            onDismissRequest = { roadmapDialogTopic = null },
            title = { Text("$topic — Phase 2 Ready") },
            text = {
                Text(
                    if (topic == "Cloud Sync") {
                        "Nagare is currently 100% offline and local-only. Every ledger write is architected with an extensible SyncGateway & persistent outbox seam so Cloudflare Workers/D1 or your own VPS can plug in cleanly later."
                    } else {
                        "Voice capture is paused for Phase 1 while we perfect SMS parsing and ledger tracking. The database and VoiceCapturePort contracts are reserved so offline voice queuing and Sherpa-ONNX wake-word can be added without breaking your ledger."
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = { roadmapDialogTopic = null }) {
                    Text("Got it")
                }
            },
        )
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}
