package pk.nagare.app.feature.entry

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.PersonAddAlt
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import kotlinx.coroutines.launch
import pk.nagare.app.ui.components.NagareMoneyText
import pk.nagare.app.ui.theme.NagareThemeTokens
import pk.nagare.core.database.dao.AccountWithBalanceRow
import pk.nagare.core.database.entity.CategoryEntity
import pk.nagare.core.database.entity.PersonEntity
import pk.nagare.core.database.repository.NagareLedgerRepository
import pk.nagare.core.model.Money
import pk.nagare.core.model.MoneyFormatter
import pk.nagare.core.model.NumberGroupingStyle
import pk.nagare.core.model.UlidGenerator

enum class QuickAddType(val label: String) {
    OUTFLOW("Outflow"),
    INFLOW("Inflow"),
    TRANSFER("Transfer"),
    IOU("IOU"),
}

private enum class ActiveTextField {
    NONE,
    NOTE,
    FEE,
    NEW_PERSON,
}

private val QuickAddTypes = QuickAddType.entries
private val TransferPresets = listOf("ATM Withdrawal", "JazzCash Top-up", "Raast Self")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickAddSheet(
    initialType: QuickAddType = QuickAddType.OUTFLOW,
    accounts: List<AccountWithBalanceRow>,
    categories: List<CategoryEntity>,
    people: List<PersonEntity>,
    ledgerRepo: NagareLedgerRepository,
    groupingStyle: NumberGroupingStyle = NumberGroupingStyle.STANDARD,
    onDismiss: () -> Unit,
    onSaved: (summaryMessage: String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val semantic = NagareThemeTokens.semantic
    val isDark = NagareThemeTokens.isDark

    val commandId = rememberSaveable { UlidGenerator().nextId() }
    var selectedType by rememberSaveable(initialType) { mutableStateOf(initialType) }
    var expr by rememberSaveable { mutableStateOf("") }
    var selectedAccountId by rememberSaveable { mutableStateOf(accounts.firstOrNull()?.id.orEmpty()) }
    var counterAccountId by rememberSaveable {
        mutableStateOf(accounts.getOrNull(1)?.id ?: accounts.firstOrNull()?.id.orEmpty())
    }
    var selectedCategoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedPersonId by rememberSaveable { mutableStateOf<String?>(null) }
    var newPersonName by rememberSaveable { mutableStateOf("") }
    var theyOweMe by rememberSaveable { mutableStateOf(true) }
    var noteText by rememberSaveable { mutableStateOf("") }
    var feeText by rememberSaveable { mutableStateOf("") }
    var activeField by rememberSaveable { mutableStateOf(ActiveTextField.NONE) }
    var errorMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    LaunchedEffect(accounts) {
        if (selectedAccountId.isEmpty() && accounts.isNotEmpty()) {
            selectedAccountId = accounts.first().id
        }
        if ((counterAccountId.isEmpty() || counterAccountId == selectedAccountId) && accounts.size >= 2) {
            counterAccountId = accounts.firstOrNull { it.id != selectedAccountId }?.id ?: accounts.first().id
        }
    }

    val evaluation = remember(expr) { KeypadMath.evaluate(expr) }
    val activeCategories = remember(categories, selectedType) {
        val kind = if (selectedType == QuickAddType.INFLOW) "INCOME" else "EXPENSE"
        categories.filter { it.kind == kind }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        // Read LocalView INSIDE ModalBottomSheet so DialogWindowProvider resolves to the sheet Dialog window!
        val sheetView = LocalView.current
        SideEffect {
            val window = (sheetView.parent as? DialogWindowProvider)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = !isDark
                controller.isAppearanceLightNavigationBars = !isDark
            }
        }

        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(activeField) {
            if (activeField != ActiveTextField.NONE) {
                runCatching { focusRequester.requestFocus() }
            }
        }

        fun closeTextField() {
            keyboard?.hide()
            activeField = ActiveTextField.NONE
        }

        fun performSave() {
            if (isSaving) return
            val amountPaisa = evaluation.paisa
            if (amountPaisa == null || amountPaisa <= 0L) {
                errorMessage = "Enter a valid amount greater than Rs. 0"
                sheetView.performHapticFeedback(HapticFeedbackConstants.REJECT)
                return
            }
            if (selectedAccountId.isEmpty()) {
                errorMessage = "Create an account in Vault first"
                sheetView.performHapticFeedback(HapticFeedbackConstants.REJECT)
                return
            }
            // Parse fee directly from feeText (decoupled from field visibility!)
            val parsedFeePaisa = if (feeText.isNotBlank() && (selectedType != QuickAddType.IOU || theyOweMe)) {
                runCatching { Money.parseDecimal(feeText.trim()).amountPaisa }.getOrElse {
                    errorMessage = "Invalid fee format (e.g., 23.44)"
                    sheetView.performHapticFeedback(HapticFeedbackConstants.REJECT)
                    return
                }
            } else {
                0L
            }
            if (selectedType == QuickAddType.TRANSFER && selectedAccountId == counterAccountId) {
                errorMessage = "Select two different accounts for a transfer"
                sheetView.performHapticFeedback(HapticFeedbackConstants.REJECT)
                return
            }

            isSaving = true
            errorMessage = null
            scope.launch {
                try {
                    val resolvedPersonId = when {
                        newPersonName.isNotBlank() -> ledgerRepo.getOrCreatePerson(newPersonName.trim())
                        else -> selectedPersonId
                    }

                    when (selectedType) {
                        QuickAddType.OUTFLOW -> ledgerRepo.recordOutflow(
                            accountId = selectedAccountId,
                            amountPaisa = amountPaisa,
                            feePaisa = parsedFeePaisa,
                            categoryId = selectedCategoryId,
                            personId = resolvedPersonId,
                            note = noteText.trim().ifEmpty { null },
                            commandId = commandId,
                        )
                        QuickAddType.INFLOW -> ledgerRepo.recordInflow(
                            accountId = selectedAccountId,
                            amountPaisa = amountPaisa,
                            feePaisa = parsedFeePaisa,
                            categoryId = selectedCategoryId,
                            personId = resolvedPersonId,
                            note = noteText.trim().ifEmpty { null },
                            commandId = commandId,
                        )
                        QuickAddType.TRANSFER -> ledgerRepo.recordTransfer(
                            fromAccountId = selectedAccountId,
                            toAccountId = counterAccountId,
                            amountPaisa = amountPaisa,
                            feePaisa = parsedFeePaisa,
                            note = noteText.trim().ifEmpty { null },
                            commandId = commandId,
                        )
                        QuickAddType.IOU -> {
                            val pid = resolvedPersonId ?: run {
                                errorMessage = "Select or add a person for this IOU"
                                isSaving = false
                                sheetView.performHapticFeedback(HapticFeedbackConstants.REJECT)
                                return@launch
                            }
                            ledgerRepo.recordIou(
                                accountId = selectedAccountId,
                                personId = pid,
                                amountPaisa = amountPaisa,
                                theyOweMe = theyOweMe,
                                feePaisa = if (theyOweMe) parsedFeePaisa else 0L,
                                note = noteText.trim().ifEmpty { null },
                                commandId = commandId,
                            )
                        }
                    }
                    sheetView.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    val formatted = MoneyFormatter.format(amountPaisa, groupingStyle = groupingStyle)
                    onSaved("Logged ${selectedType.label} · $formatted")
                } catch (e: Exception) {
                    errorMessage = e.message ?: "Failed to save transaction"
                    isSaving = false
                    sheetView.performHapticFeedback(HapticFeedbackConstants.REJECT)
                }
            }
        }

        val accentColor = when (selectedType) {
            QuickAddType.OUTFLOW -> semantic.outflow
            QuickAddType.INFLOW -> semantic.inflow
            QuickAddType.TRANSFER -> semantic.transfer
            QuickAddType.IOU -> if (theyOweMe) semantic.iouReceivable else semantic.iouPayable
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 1. 4-Way Semantic Type Toggle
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
                        onClick = {
                            selectedType = type
                            selectedCategoryId = null
                            errorMessage = null
                            if (type != QuickAddType.IOU && activeField == ActiveTextField.NEW_PERSON) {
                                activeField = ActiveTextField.NONE
                            }
                        },
                        shape = SegmentedButtonDefaults.itemShape(idx, QuickAddTypes.size),
                        colors = NagareThemeTokens.segmentedButtonColors(
                            activeContainerColor = activeBg,
                            activeContentColor = activeFg,
                        ),
                        icon = {},
                    ) {
                        Text(type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            // 2. Hero Amount Display + Inline Math Expression
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                NagareMoneyText(
                    amountPaisa = evaluation.paisa ?: 0L,
                    style = NagareThemeTokens.numeric.moneyHero,
                    color = if (evaluation.isError) semantic.outflow else accentColor,
                    minorFontSize = 20.sp,
                    groupingStyle = groupingStyle,
                )
                if (evaluation.hasOperator || evaluation.isError) {
                    Text(
                        text = if (evaluation.isError) "Invalid expression: $expr" else expr,
                        style = NagareThemeTokens.numeric.moneyMicro,
                        color = if (evaluation.isError) semantic.outflow else semantic.textMuted,
                    )
                }
            }

            // 3. Account Selector(s)
            if (selectedType == QuickAddType.TRANSFER) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(accounts, key = { "from_${it.id}" }) { acct ->
                            FilterChip(
                                selected = selectedAccountId == acct.id,
                                onClick = {
                                    selectedAccountId = acct.id
                                    if (counterAccountId == acct.id) {
                                        counterAccountId = accounts.firstOrNull { it.id != acct.id }?.id.orEmpty()
                                    }
                                },
                                colors = NagareThemeTokens.filterChipColors(),
                                label = { Text("From: ${acct.name}", maxLines = 1) },
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            val tmp = selectedAccountId
                            selectedAccountId = counterAccountId
                            counterAccountId = tmp
                        },
                    ) {
                        Icon(Icons.Outlined.SwapHoriz, contentDescription = "Swap accounts", tint = semantic.transfer)
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(accounts.filter { it.id != selectedAccountId }, key = { "to_${it.id}" }) { acct ->
                        FilterChip(
                            selected = counterAccountId == acct.id,
                            onClick = { counterAccountId = acct.id },
                            colors = NagareThemeTokens.filterChipColors(),
                            label = { Text("To: ${acct.name}", maxLines = 1) },
                        )
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(TransferPresets, key = { it }) { preset ->
                        FilterChip(
                            selected = noteText == preset,
                            onClick = { noteText = if (noteText == preset) "" else preset },
                            colors = NagareThemeTokens.filterChipColors(),
                            label = { Text(preset) },
                        )
                    }
                }
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(accounts, key = { it.id }) { acct ->
                        FilterChip(
                            selected = selectedAccountId == acct.id,
                            onClick = { selectedAccountId = acct.id },
                            colors = NagareThemeTokens.filterChipColors(),
                            label = { Text(acct.name, maxLines = 1) },
                        )
                    }
                }
            }

            // 4. Mode-Specific Chips
            when (selectedType) {
                QuickAddType.OUTFLOW, QuickAddType.INFLOW -> {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(activeCategories, key = { it.id }) { cat ->
                            FilterChip(
                                selected = selectedCategoryId == cat.id,
                                onClick = { selectedCategoryId = if (selectedCategoryId == cat.id) null else cat.id },
                                colors = NagareThemeTokens.filterChipColors(),
                                label = { Text(cat.name) },
                            )
                        }
                    }
                }
                QuickAddType.IOU -> {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = theyOweMe,
                            onClick = { theyOweMe = true },
                            shape = SegmentedButtonDefaults.itemShape(0, 2),
                            colors = NagareThemeTokens.segmentedButtonColors(
                                activeContainerColor = semantic.iouReceivableContainer,
                                activeContentColor = semantic.iouReceivable,
                            ),
                            icon = {},
                        ) { Text("They owe me", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        SegmentedButton(
                            selected = !theyOweMe,
                            onClick = { theyOweMe = false },
                            shape = SegmentedButtonDefaults.itemShape(1, 2),
                            colors = NagareThemeTokens.segmentedButtonColors(
                                activeContainerColor = semantic.iouPayableContainer,
                                activeContentColor = semantic.iouPayable,
                            ),
                            icon = {},
                        ) { Text("I owe them", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(people, key = { it.id }) { person ->
                            FilterChip(
                                selected = newPersonName.isBlank() && selectedPersonId == person.id,
                                onClick = {
                                    newPersonName = ""
                                    selectedPersonId = person.id
                                    if (activeField == ActiveTextField.NEW_PERSON) closeTextField()
                                },
                                colors = NagareThemeTokens.filterChipColors(),
                                label = { Text(person.displayName) },
                            )
                        }
                        item(key = "add_person") {
                            FilterChip(
                                selected = activeField == ActiveTextField.NEW_PERSON || newPersonName.isNotBlank(),
                                onClick = {
                                    activeField = if (activeField == ActiveTextField.NEW_PERSON) {
                                        ActiveTextField.NONE
                                    } else {
                                        selectedPersonId = null
                                        ActiveTextField.NEW_PERSON
                                    }
                                },
                                colors = NagareThemeTokens.filterChipColors(),
                                leadingIcon = { Icon(Icons.Outlined.PersonAddAlt, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text(newPersonName.ifBlank { "New Person" }) },
                            )
                        }
                    }
                }
                QuickAddType.TRANSFER -> Unit
            }

            // 5. Compact Metadata Triggers (Hide fake Note bar while editing Note!)
            if (activeField != ActiveTextField.NOTE) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        onClick = { activeField = ActiveTextField.NOTE },
                        modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        border = BorderStroke(1.dp, semantic.hairlineBorder),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.EditNote,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = noteText.ifBlank { "Add note / reason..." },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (noteText.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (selectedType != QuickAddType.IOU || theyOweMe) {
                        FilterChip(
                            selected = activeField == ActiveTextField.FEE || feeText.isNotBlank(),
                            onClick = {
                                activeField = if (activeField == ActiveTextField.FEE) ActiveTextField.NONE else ActiveTextField.FEE
                            },
                            colors = NagareThemeTokens.filterChipColors(),
                            label = { Text(if (feeText.isNotBlank()) "Fee Rs.$feeText" else "+ Fee") },
                        )
                    }
                }
            }

            // 6. Active Single Text Field (Auto-Focused + Action Bar Directly Above Keyboard)
            AnimatedVisibility(visible = activeField != ActiveTextField.NONE) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (activeField) {
                        ActiveTextField.NEW_PERSON -> OutlinedTextField(
                            value = newPersonName,
                            onValueChange = {
                                newPersonName = it
                                if (it.isNotBlank()) selectedPersonId = null
                            },
                            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                            label = { Text("Person Name (e.g., Ali, Usman)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { closeTextField() }),
                        )
                        ActiveTextField.NOTE -> OutlinedTextField(
                            value = noteText,
                            onValueChange = { noteText = it },
                            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                            label = { Text("Note / Reason") },
                            placeholder = { Text("e.g., Dinner split, Petrol, Rent...") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { closeTextField() }),
                        )
                        ActiveTextField.FEE -> OutlinedTextField(
                            value = feeText,
                            onValueChange = { feeText = it },
                            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                            label = { Text("Transfer / ATM / Bank Fee (PKR)") },
                            placeholder = { Text("e.g., 23.44") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { closeTextField() }),
                        )
                        ActiveTextField.NONE -> Unit
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TextButton(
                            onClick = { closeTextField() },
                            modifier = Modifier.height(48.dp),
                        ) {
                            Text("Keypad")
                        }
                        Button(
                            onClick = { performSave() },
                            enabled = !isSaving,
                            modifier = Modifier.weight(1f).height(48.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Outlined.Check, contentDescription = null)
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("Save ${selectedType.label}")
                        }
                    }
                }
            }

            errorMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.outflow,
                )
            }

            // 7. Custom Built-in Numeric Keypad
            if (activeField == ActiveTextField.NONE) {
                CustomNumericKeypad(
                    accentContainerColor = MaterialTheme.colorScheme.primary,
                    accentContentColor = MaterialTheme.colorScheme.onPrimary,
                    saveEnabled = !isSaving,
                    onToken = { token ->
                        sheetView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        errorMessage = null
                        expr = KeypadMath.appendToken(expr, token)
                    },
                    onBackspace = {
                        sheetView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        errorMessage = null
                        expr = KeypadMath.backspace(expr)
                    },
                    onClear = {
                        sheetView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        errorMessage = null
                        expr = ""
                    },
                    onSave = { performSave() },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CustomNumericKeypad(
    accentContainerColor: Color,
    accentContentColor: Color,
    saveEnabled: Boolean,
    onToken: (String) -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit,
    onSave: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        KeypadRow {
            KeyButton("7", Modifier.weight(1f)) { onToken("7") }
            KeyButton("8", Modifier.weight(1f)) { onToken("8") }
            KeyButton("9", Modifier.weight(1f)) { onToken("9") }
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .combinedClickable(onClick = onBackspace, onLongClick = onClear),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    Icon(Icons.AutoMirrored.Outlined.Backspace, contentDescription = "Backspace (long-press clear)")
                }
            }
        }
        KeypadRow {
            KeyButton("4", Modifier.weight(1f)) { onToken("4") }
            KeyButton("5", Modifier.weight(1f)) { onToken("5") }
            KeyButton("6", Modifier.weight(1f)) { onToken("6") }
            KeyButton("+", Modifier.weight(1f), isOperator = true) { onToken("+") }
        }
        KeypadRow {
            KeyButton("1", Modifier.weight(1f)) { onToken("1") }
            KeyButton("2", Modifier.weight(1f)) { onToken("2") }
            KeyButton("3", Modifier.weight(1f)) { onToken("3") }
            KeyButton("-", Modifier.weight(1f), isOperator = true) { onToken("-") }
        }
        KeypadRow {
            KeyButton(".", Modifier.weight(1f)) { onToken(".") }
            KeyButton("0", Modifier.weight(1f)) { onToken("0") }
            KeyButton("00", Modifier.weight(1f)) { onToken("00") }
            Button(
                onClick = onSave,
                enabled = saveEnabled,
                modifier = Modifier.weight(1f).height(52.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentContainerColor,
                    contentColor = accentContentColor,
                ),
                contentPadding = PaddingValues(0.dp),
            ) {
                Icon(Icons.Outlined.Check, contentDescription = "Save transaction")
            }
        }
    }
}

@Composable
private fun KeypadRow(content: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
    }
}

@Composable
private fun KeyButton(
    label: String,
    modifier: Modifier = Modifier,
    isOperator: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(52.dp),
        shape = RoundedCornerShape(12.dp),
        color = if (isOperator) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            Text(
                text = label,
                style = NagareThemeTokens.numeric.moneyCard,
                color = if (isOperator) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
