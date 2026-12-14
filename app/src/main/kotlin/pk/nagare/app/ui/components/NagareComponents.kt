package pk.nagare.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pk.nagare.app.ui.theme.NagareThemeTokens
import pk.nagare.core.model.MoneyFormatter
import pk.nagare.core.model.NumberGroupingStyle

private val NagareCardShape = RoundedCornerShape(16.dp)
private val NagareButtonShape = RoundedCornerShape(12.dp)

/**
 * Displays exact integer paisa money with mandatory tabular numerals (tnum),
 * dimmed fractional paisa, privacy masking, accessibility semantics, and
 * width-aware TextAutoSize so monetary digits are never clipped or ellipsized.
 */
@Composable
fun NagareMoneyText(
    amountPaisa: Long,
    modifier: Modifier = Modifier,
    style: TextStyle = NagareThemeTokens.numeric.moneyRow,
    color: Color = MaterialTheme.colorScheme.onSurface,
    showPlusForPositive: Boolean = false,
    showZeroDecimals: Boolean = true,
    groupingStyle: NumberGroupingStyle = NumberGroupingStyle.STANDARD,
    privacyMasked: Boolean = false,
    minorFontSize: TextUnit? = null,
) {
    if (privacyMasked) {
        val maskedStyle = remember(style, color) {
            style.copy(fontFeatureSettings = "tnum", color = color.copy(alpha = 0.72f))
        }
        BasicText(
            text = "${MoneyFormatter.PKR_PREFIX}•••••",
            modifier = modifier.semantics { contentDescription = "Hidden balance" },
            style = maskedStyle,
            maxLines = 1,
            softWrap = false,
        )
        return
    }

    val parts = remember(amountPaisa, showPlusForPositive, showZeroDecimals, groupingStyle) {
        MoneyFormatter.formatParts(
            amountPaisa = amountPaisa,
            showPlusForPositive = showPlusForPositive,
            showZeroDecimals = showZeroDecimals,
            groupingStyle = groupingStyle,
        )
    }

    val minorAlpha = if (parts.isZeroMinor) 0.55f else 0.78f
    val annotated = remember(parts, color, minorFontSize, minorAlpha) {
        buildAnnotatedString {
            append(parts.signPrefix)
            append(parts.currencyPrefix)
            append(parts.majorPart)
            if (parts.minorPart.isNotEmpty()) {
                withStyle(
                    SpanStyle(
                        color = color.copy(alpha = minorAlpha),
                        fontSize = minorFontSize ?: TextUnit.Unspecified,
                    ),
                ) {
                    append(parts.minorPart)
                }
            }
        }
    }

    val resolvedStyle = remember(style, color) {
        style.copy(fontFeatureSettings = "tnum", color = color)
    }
    val maxSp = if (style.fontSize != TextUnit.Unspecified) style.fontSize else 15.sp
    val minSp = remember(maxSp) {
        when {
            maxSp >= 30.sp -> 18.sp
            maxSp >= 18.sp -> 12.sp
            else -> 10.sp
        }
    }
    val autoSize = remember(minSp, maxSp) {
        TextAutoSize.StepBased(minFontSize = minSp, maxFontSize = maxSp, stepSize = 1.sp)
    }

    BasicText(
        text = annotated,
        modifier = modifier.semantics { contentDescription = parts.fullText },
        style = resolvedStyle,
        maxLines = 1,
        softWrap = false,
        autoSize = autoSize,
    )
}

/**
 * Tonal surface card with a crisp 1dp hairline border and zero expensive shadows (90Hz friendly).
 */
@Composable
fun NagareCard(
    modifier: Modifier = Modifier.fillMaxWidth(),
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    borderColor: Color = NagareThemeTokens.semantic.hairlineBorder,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val border = remember(borderColor) { BorderStroke(1.dp, borderColor) }
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = NagareCardShape,
            color = containerColor,
            border = border,
        ) {
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    } else {
        Surface(
            modifier = modifier,
            shape = NagareCardShape,
            color = containerColor,
            border = border,
        ) {
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    }
}

@Composable
fun NagareStatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = containerColor,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
        )
    }
}

@Composable
fun NagareSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        trailing?.invoke()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NagareEmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    primaryLabel: String? = null,
    onPrimaryClick: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondaryClick: (() -> Unit)? = null,
) {
    NagareCard(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(20.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(12.dp),
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (primaryLabel != null && onPrimaryClick != null) {
                Spacer(modifier = Modifier.height(16.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onPrimaryClick,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = NagareButtonShape,
                    ) {
                        Text(primaryLabel)
                    }
                    if (secondaryLabel != null && onSecondaryClick != null) {
                        OutlinedButton(
                            onClick = onSecondaryClick,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = NagareButtonShape,
                        ) {
                            Text(secondaryLabel)
                        }
                    }
                }
            }
        }
    }
}
