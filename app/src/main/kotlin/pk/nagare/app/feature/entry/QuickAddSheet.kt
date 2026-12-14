package pk.nagare.app.feature.entry

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import pk.nagare.app.ui.components.NagareMoneyText
import pk.nagare.app.ui.theme.NagareThemeTokens
import pk.nagare.core.model.NumberGroupingStyle

enum class QuickAddType(val label: String) {
    OUTFLOW("Outflow"),
    INFLOW("Inflow"),
    TRANSFER("Transfer"),
    IOU("IOU"),
}

private val QuickAddTypes = QuickAddType.entries

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickAddSheet(
    initialType: QuickAddType = QuickAddType.OUTFLOW,
    groupingStyle: NumberGroupingStyle = NumberGroupingStyle.STANDARD,
    onDismiss: () -> Unit,
    onPreviewSave: (QuickAddType) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedType by rememberSaveable(initialType) { mutableStateOf(initialType) }
    val semantic = NagareThemeTokens.semantic
    val isDark = NagareThemeTokens.isDark

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        // Keep status/nav bar icon luminance synced with Nagare's theme inside the sheet Dialog window.
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !isDark
                controller.isAppearanceLightNavigationBars = !isDark
            }
        }

        val accentColor = when (selectedType) {
            QuickAddType.OUTFLOW -> semantic.outflow
            QuickAddType.INFLOW -> semantic.inflow
            QuickAddType.TRANSFER -> semantic.transfer
            QuickAddType.IOU -> semantic.iouReceivable
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                QuickAddTypes.forEachIndexed { idx, type ->
                    val (activeBg, activeFg) = when (type) {
                        QuickAddType.OUTFLOW -> semantic.outflowContainer to semantic.outflow
                        QuickAddType.INFLOW -> semantic.inflowContainer to semantic.inflow
                        QuickAddType.TRANSFER -> semantic.transferContainer to semantic.transfer
                        QuickAddType.IOU -> semantic.iouReceivableContainer to semantic.iouReceivable
                    }
                    SegmentedButton(
                        selected = selectedType == type,
                        onClick = { selectedType = type },
                        shape = SegmentedButtonDefaults.itemShape(idx, QuickAddTypes.size),
                        colors = NagareThemeTokens.segmentedButtonColors(
                            activeContainerColor = activeBg,
                            activeContentColor = activeFg,
                        ),
                        icon = {},
                    ) {
                        Text(
                            text = type.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            NagareMoneyText(
                amountPaisa = 0L,
                style = NagareThemeTokens.numeric.moneyHero,
                color = accentColor,
                minorFontSize = 20.sp,
                groupingStyle = groupingStyle,
            )

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = "Custom keypad with inline math and local SQLite saving will be enabled next.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(22.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Close")
                }
                Button(
                    onClick = { onPreviewSave(selectedType) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Log ${selectedType.label}")
                }
            }
        }
    }
}
