package pk.nagare.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallMade
import androidx.compose.material.icons.automirrored.outlined.CallReceived
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Handshake
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import pk.nagare.app.ui.theme.NagareThemeTokens
import pk.nagare.core.database.dao.TransactionSummaryRow
import pk.nagare.core.database.entity.CategoryEntity
import pk.nagare.core.model.KarachiCalendar
import pk.nagare.core.model.NumberGroupingStyle
import pk.nagare.core.model.TransactionType
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

private val TimeFormatter = DateTimeFormatter.ofPattern("hh:mm a", Locale.US)
private val DateTimeFullFormatter = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy · hh:mm a", Locale.US)

@Immutable
data class TransactionRowModel(
    val raw: TransactionSummaryRow,
    val title: String,
    val subtitle: String,
    val timeLabel: String,
    val signedDisplayPaisa: Long,
    val runningBalancePaisa: Long? = null,
)

fun TransactionSummaryRow.toRowModel(runningBalancePaisa: Long? = null): TransactionRowModel {
    val timeStr = Instant.ofEpochMilli(occurredAtEpochMs).atZone(KarachiCalendar.ZONE).format(TimeFormatter)
    val titleText = when {
        !note.isNullOrBlank() -> note!!
        !merchant.isNullOrBlank() -> merchant!!
        type == TransactionType.TRANSFER.name -> "$accountName → ${counterAccountName ?: "Account"}"
        type == TransactionType.IOU_GIVEN.name -> "Lent to ${personName ?: "Person"}"
        type == TransactionType.IOU_RECEIVED.name -> "Borrowed from ${personName ?: "Person"}"
        type == TransactionType.IOU_SETTLEMENT.name -> {
            if (accountSignedDeltaPaisa >= 0L) "Repaid by ${personName ?: "Person"}" else "Paid back ${personName ?: "Person"}"
        }
        !categoryName.isNullOrBlank() -> categoryName!!
        else -> type ?: entryKind
    }
    val acctPart = if (type == TransactionType.TRANSFER.name && counterAccountName != null) {
        "$accountName → $counterAccountName"
    } else {
        accountName
    }
    val metaParts = buildList {
        if (!categoryName.isNullOrBlank() && !categoryName.equals(titleText, ignoreCase = true)) {
            add(categoryName!!)
        }
        if (acctPart != titleText) {
            add(acctPart)
        } else {
            add("Transfer")
        }
        if (personName != null && !titleText.contains(personName!!, ignoreCase = true)) {
            add(personName!!)
        }
    }
    val signedPaisa = when (type) {
        TransactionType.INFLOW.name -> amountPaisa
        TransactionType.OUTFLOW.name -> -(amountPaisa + feePaisa)
        TransactionType.TRANSFER.name -> amountPaisa
        TransactionType.IOU_GIVEN.name -> -(amountPaisa + feePaisa)
        TransactionType.IOU_RECEIVED.name -> amountPaisa
        TransactionType.IOU_SETTLEMENT.name -> accountSignedDeltaPaisa
        else -> accountSignedDeltaPaisa
    }
    return TransactionRowModel(
        raw = this,
        title = titleText,
        subtitle = metaParts.joinToString(" · "),
        timeLabel = timeStr,
        signedDisplayPaisa = signedPaisa,
        runningBalancePaisa = runningBalancePaisa,
    )
}

@Composable
fun TransactionItemRow(
    model: TransactionRowModel,
    groupingStyle: NumberGroupingStyle,
    privacyMasked: Boolean,
    onClick: () -> Unit,
    onQuickNoteClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val semantic = NagareThemeTokens.semantic
    val txn = model.raw

    val (icon, iconFg, iconBg, amountColor, showPlus) = remember(txn.type, model.signedDisplayPaisa, semantic) {
        when (txn.type) {
            TransactionType.INFLOW.name -> Quintuple(
                Icons.AutoMirrored.Outlined.CallReceived,
                semantic.inflow,
                semantic.inflowContainer,
                semantic.inflow,
                true,
            )
            TransactionType.OUTFLOW.name -> Quintuple(
                Icons.AutoMirrored.Outlined.CallMade,
                semantic.outflow,
                semantic.outflowContainer,
                semantic.outflow,
                false,
            )
            TransactionType.TRANSFER.name -> Quintuple(
                Icons.Outlined.SwapHoriz,
                semantic.transfer,
                semantic.transferContainer,
                semantic.transfer,
                false,
            )
            TransactionType.IOU_GIVEN.name -> Quintuple(
                Icons.Outlined.Handshake,
                semantic.iouReceivable,
                semantic.iouReceivableContainer,
                semantic.iouReceivable,
                false,
            )
            TransactionType.IOU_RECEIVED.name -> Quintuple(
                Icons.Outlined.Handshake,
                semantic.iouPayable,
                semantic.iouPayableContainer,
                semantic.iouPayable,
                true,
            )
            TransactionType.IOU_SETTLEMENT.name -> {
                val incoming = model.signedDisplayPaisa >= 0L
                Quintuple(
                    Icons.Outlined.Handshake,
                    if (incoming) semantic.inflow else semantic.iouPayable,
                    if (incoming) semantic.inflowContainer else semantic.iouPayableContainer,
                    if (incoming) semantic.inflow else semantic.outflow,
                    incoming,
                )
            }
            else -> Quintuple(
                Icons.Outlined.SwapHoriz,
                semantic.textMuted,
                semantic.transferContainer,
                semantic.textMuted,
                model.signedDisplayPaisa > 0L,
            )
        }
    }

    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, semantic.hairlineBorder),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = iconBg,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconFg,
                    modifier = Modifier.padding(9.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = model.title,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (txn.source == "SMS" || txn.source == "NOTIFICATION") {
                        NagareStatusPill(
                            text = txn.source,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = model.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        text = "· ${model.timeLabel}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = semantic.textMuted,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                if (txn.needsNote) {
                    Surface(
                        onClick = onQuickNoteClick,
                        shape = CircleShape,
                        color = semantic.attentionContainer,
                        border = BorderStroke(1.dp, semantic.attention.copy(alpha = 0.45f)),
                        modifier = Modifier.padding(top = 4.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.EditNote,
                                contentDescription = null,
                                tint = semantic.attention,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "Add note",
                                style = MaterialTheme.typography.labelSmall,
                                color = semantic.attention,
                            )
                        }
                    }
                }
            }

            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                NagareMoneyText(
                    amountPaisa = model.signedDisplayPaisa,
                    style = NagareThemeTokens.numeric.moneyRow,
                    color = amountColor,
                    showPlusForPositive = showPlus,
                    showZeroDecimals = true,
                    groupingStyle = groupingStyle,
                    privacyMasked = privacyMasked,
                )
                if (txn.feePaisa > 0L) {
                    Text(
                        text = "incl. fee",
                        style = MaterialTheme.typography.labelSmall,
                        color = semantic.textMuted,
                    )
                }
                model.runningBalancePaisa?.let { bal ->
                    NagareMoneyText(
                        amountPaisa = bal,
                        style = NagareThemeTokens.numeric.moneyMicro,
                        color = semantic.textMuted,
                        showZeroDecimals = true,
                        groupingStyle = groupingStyle,
                        privacyMasked = privacyMasked,
                    )
                }
            }
        }
    }
}

private data class Quintuple<A, B, C, D, E>(
    val a: A,
    val b: B,
    val c: C,
    val d: D,
    val e: E,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TransactionDetailSheet(
    txn: TransactionSummaryRow,
    categories: List<CategoryEntity>,
    groupingStyle: NumberGroupingStyle,
    privacyMasked: Boolean,
    onDismiss: () -> Unit,
    onSaveNoteAndCategory: (transactionId: String, note: String?, categoryId: String?) -> Unit,
    onDelete: (transactionId: String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val semantic = NagareThemeTokens.semantic
    val isDark = NagareThemeTokens.isDark

    var noteText by rememberSaveable(txn.id) { mutableStateOf(txn.note.orEmpty()) }
    var selectedCategoryId by rememberSaveable(txn.id) { mutableStateOf(txn.categoryId) }
    val showCategories = txn.type == TransactionType.OUTFLOW.name || txn.type == TransactionType.INFLOW.name
    val filteredCategories = remember(categories, txn.type) {
        val kind = if (txn.type == TransactionType.INFLOW.name) "INCOME" else "EXPENSE"
        categories.filter { it.kind == kind }
    }
    val dateStr = remember(txn.occurredAtEpochMs) {
        Instant.ofEpochMilli(txn.occurredAtEpochMs).atZone(KarachiCalendar.ZONE).format(DateTimeFullFormatter)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = !isDark
                controller.isAppearanceLightNavigationBars = !isDark
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val friendlyType = when (txn.type) {
                        TransactionType.OUTFLOW.name -> "Outflow"
                        TransactionType.INFLOW.name -> "Inflow"
                        TransactionType.TRANSFER.name -> "Transfer"
                        TransactionType.IOU_GIVEN.name -> "IOU · Lent"
                        TransactionType.IOU_RECEIVED.name -> "IOU · Borrowed"
                        TransactionType.IOU_SETTLEMENT.name -> if (txn.accountSignedDeltaPaisa >= 0L) "IOU Repayment" else "IOU Payment"
                        else -> txn.entryKind.lowercase().replaceFirstChar { it.uppercase() }
                    }
                    val detailColor = when (txn.type) {
                        TransactionType.INFLOW.name -> semantic.inflow
                        TransactionType.OUTFLOW.name -> semantic.outflow
                        TransactionType.TRANSFER.name -> semantic.transfer
                        else -> MaterialTheme.colorScheme.onSurface
                    }
                    Text(
                        text = friendlyType,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    NagareMoneyText(
                        amountPaisa = if (txn.type == TransactionType.OUTFLOW.name) -(txn.amountPaisa + txn.feePaisa) else txn.amountPaisa,
                        style = NagareThemeTokens.numeric.moneyCard,
                        color = detailColor,
                        showPlusForPositive = txn.type == TransactionType.INFLOW.name,
                        groupingStyle = groupingStyle,
                        privacyMasked = privacyMasked,
                    )
                }
                TextButton(
                    onClick = { onDelete(txn.id) },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = null,
                        tint = semantic.outflow,
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Text("Delete", color = semantic.outflow)
                }
            }

            HorizontalDivider(color = semantic.hairlineBorder)

            DetailMetaRow("Date & Time", dateStr)
            DetailMetaRow(
                "Account",
                if (txn.counterAccountName != null) "${txn.accountName} → ${txn.counterAccountName}" else txn.accountName,
            )
            if (txn.feePaisa > 0L) {
                DetailMetaRow(
                    "Fee",
                    if (privacyMasked) "Rs.\u00A0•••••" else pk.nagare.core.model.MoneyFormatter.format(txn.feePaisa, groupingStyle = groupingStyle),
                )
            }
            txn.merchant?.let { DetailMetaRow("Merchant / Counterparty", it) }
            txn.personName?.let { DetailMetaRow("Person", it) }
            txn.externalRefId?.let { DetailMetaRow("Reference / TID", it) }
            DetailMetaRow("Source", txn.source)

            HorizontalDivider(color = semantic.hairlineBorder)

            OutlinedTextField(
                value = noteText,
                onValueChange = { noteText = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Note / Reason") },
                placeholder = { Text("What was this for?") },
                minLines = 2,
                maxLines = 4,
            )

            if (showCategories && filteredCategories.isNotEmpty()) {
                Text(
                    text = "Category",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    filteredCategories.forEach { cat ->
                        FilterChip(
                            selected = selectedCategoryId == cat.id,
                            onClick = { selectedCategoryId = if (selectedCategoryId == cat.id) null else cat.id },
                            colors = NagareThemeTokens.filterChipColors(),
                            label = { Text(cat.name) },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = {
                        onSaveNoteAndCategory(txn.id, noteText.trim().ifEmpty { null }, selectedCategoryId)
                    },
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Save Changes")
                }
            }
        }
    }
}

@Composable
private fun DetailMetaRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
