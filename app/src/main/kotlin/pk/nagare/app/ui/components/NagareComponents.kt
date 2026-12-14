package pk.nagare.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pk.nagare.app.ui.theme.NagareThemeTokens
import pk.nagare.core.model.MoneyFormatter
import pk.nagare.core.model.NumberGroupingStyle

/**
 * Displays exact integer paisa money with mandatory tabular numerals (tnum),
 * dimmed fractional paisa, privacy masking, and automatic step-down for large values
 * so monetary figures are never truncated with an ellipsis.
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
        Text(
            text = "${MoneyFormatter.PKR_PREFIX}•••••",
            modifier = modifier,
            style = style.copy(fontFeatureSettings = "tnum"),
            color = color.copy(alpha = 0.72f),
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

    // Step down font size smoothly for large figures (>= 1 crore / 10M) to avoid ellipsis
    val resolvedFontSize = remember(parts.fullText.length, style.fontSize) {
        when {
            style.fontSize >= 32.sp && parts.fullText.length >= 16 -> 24.sp
            style.fontSize >= 32.sp && parts.fullText.length >= 13 -> 28.sp
            style.fontSize >= 18.sp && parts.fullText.length >= 15 -> 16.sp
            else -> style.fontSize
        }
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

    Text(
        text = annotated,
        modifier = modifier,
        style = style.copy(fontSize = resolvedFontSize, fontFeatureSettings = "tnum"),
        color = color,
        maxLines = 1,
        softWrap = false,
    )
}

/**
 * Tonal surface card with a crisp 1dp hairline border and zero expensive shadows (90Hz friendly).
 */
@Composable
fun NagareCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    borderColor: Color = NagareThemeTokens.semantic.hairlineBorder,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    val border = BorderStroke(1.dp, borderColor)
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            color = containerColor,
            border = border,
        ) {
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    } else {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = shape,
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
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        trailing?.invoke()
    }
}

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
        modifier = modifier,
        contentPadding = PaddingValues(24.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(52.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(14.dp),
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (primaryLabel != null && onPrimaryClick != null) {
                Spacer(modifier = Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onPrimaryClick,
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(primaryLabel)
                    }
                    if (secondaryLabel != null && onSecondaryClick != null) {
                        OutlinedButton(
                            onClick = onSecondaryClick,
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(secondaryLabel)
                        }
                    }
                }
            }
        }
    }
}
