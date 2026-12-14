package com.nanahoshi.audioplayer.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Tier 1 主转化全胶囊按钮。 */
@Composable
fun AppPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    leadingIcon: ImageVector? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val colors = if (destructive) {
        ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
        )
    } else {
        ButtonDefaults.buttonColors()
    }
    Button(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = 48.dp)
            .pressScale(interactionSource),
        enabled = enabled,
        shape = CircleShape,
        colors = colors,
        contentPadding = contentPadding,
        interactionSource = interactionSource,
    ) {
        PillButtonContent(text = text, leadingIcon = leadingIcon)
    }
}

/** Tier 2 次级重要操作与强确认全胶囊按钮。 */
@Composable
fun AppTonalButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    leadingIcon: ImageVector? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val colors = if (destructive) {
        ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        )
    } else {
        ButtonDefaults.filledTonalButtonColors()
    }
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = 48.dp)
            .pressScale(interactionSource),
        enabled = enabled,
        shape = CircleShape,
        colors = colors,
        contentPadding = contentPadding,
        interactionSource = interactionSource,
    ) {
        PillButtonContent(text = text, leadingIcon = leadingIcon)
    }
}

/** Tier 3 描边辅助操作全胶囊按钮；[compact] 为 true 时收紧视觉边框高度，仍保留 48dp 触控区。 */
@Composable
fun AppOutlinedButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    compact: Boolean = false,
    leadingIcon: ImageVector? = null,
    contentPadding: PaddingValues = if (compact) PaddingValues(horizontal = 12.dp, vertical = 6.dp) else ButtonDefaults.ContentPadding,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val borderColor = if (destructive) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }.let { if (enabled) it else it.copy(alpha = 0.38f) }
    if (compact) {
        val contentColor = (if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            .let { if (enabled) it else it.copy(alpha = 0.38f) }
        Surface(
            onClick = onClick,
            modifier = modifier.pressScale(interactionSource),
            enabled = enabled,
            shape = CircleShape,
            color = Color.Transparent,
            contentColor = contentColor,
            border = BorderStroke(1.dp, borderColor),
            interactionSource = interactionSource,
        ) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(contentPadding),
                ) {
                    PillButtonContent(text = text, leadingIcon = leadingIcon)
                }
            }
        }
        return
    }
    val colors = if (destructive) {
        ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
    } else {
        ButtonDefaults.outlinedButtonColors()
    }
    OutlinedButton(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = 48.dp)
            .pressScale(interactionSource),
        enabled = enabled,
        shape = CircleShape,
        colors = colors,
        border = BorderStroke(1.dp, borderColor),
        contentPadding = contentPadding,
        interactionSource = interactionSource,
    ) {
        PillButtonContent(text = text, leadingIcon = leadingIcon)
    }
}

/** Tier 4 轻文本动作，限用于弹窗取消/关闭、面包屑及内联展开提示。 */
@Composable
fun AppTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
) {
    val colors = if (destructive) {
        ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
    } else {
        ButtonDefaults.textButtonColors()
    }
    TextButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        enabled = enabled,
        shape = CircleShape,
        colors = colors,
        contentPadding = contentPadding,
    ) {
        PillButtonContent(
            text = text,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
        )
    }
}

/** Tier 2 圆形 Tonal 图标操作按钮。 */
@Composable
fun AppTonalIconButton(
    onClick: () -> Unit,
    icon: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val colors = if (destructive) {
        IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        )
    } else {
        IconButtonDefaults.filledTonalIconButtonColors()
    }
    FilledTonalIconButton(
        onClick = onClick,
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .pressScale(interactionSource),
        enabled = enabled,
        shape = CircleShape,
        colors = colors,
        interactionSource = interactionSource,
    ) {
        Icon(icon, contentDescription = contentDescription)
    }
}

/** Tier 3 圆形描边图标操作按钮。 */
@Composable
fun AppOutlinedIconButton(
    onClick: () -> Unit,
    icon: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val colors = if (destructive) {
        IconButtonDefaults.outlinedIconButtonColors(contentColor = MaterialTheme.colorScheme.error)
    } else {
        IconButtonDefaults.outlinedIconButtonColors()
    }
    val borderColor = if (destructive) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }.let { if (enabled) it else it.copy(alpha = 0.38f) }
    OutlinedIconButton(
        onClick = onClick,
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .pressScale(interactionSource),
        enabled = enabled,
        shape = CircleShape,
        colors = colors,
        border = BorderStroke(1.dp, borderColor),
        interactionSource = interactionSource,
    ) {
        Icon(icon, contentDescription = contentDescription)
    }
}

/** Tier 3 全胶囊筛选/排序芯片。 */
@Composable
fun AppFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                text = label,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        },
        modifier = modifier.pressScale(interactionSource),
        enabled = enabled,
        shape = CircleShape,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        border = FilterChipDefaults.filterChipBorder(
            enabled = enabled,
            selected = selected,
            borderColor = MaterialTheme.colorScheme.outlineVariant,
        ),
        interactionSource = interactionSource,
    )
}

/** Tier 3 全胶囊自定义内容筛选芯片。 */
@Composable
fun AppFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    labelContent: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = labelContent,
        modifier = modifier.pressScale(interactionSource),
        enabled = enabled,
        shape = CircleShape,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        border = FilterChipDefaults.filterChipBorder(
            enabled = enabled,
            selected = selected,
            borderColor = MaterialTheme.colorScheme.outlineVariant,
        ),
        interactionSource = interactionSource,
    )
}

/** Tier 3 全胶囊条件/辅助操作芯片。 */
@Composable
fun AppAssistChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    AssistChip(
        onClick = onClick,
        label = {
            Text(
                text = label,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        },
        modifier = modifier.pressScale(interactionSource),
        enabled = enabled,
        shape = CircleShape,
        leadingIcon = leadingIcon?.let { icon ->
            {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        },
        border = AssistChipDefaults.assistChipBorder(
            enabled = enabled,
            borderColor = MaterialTheme.colorScheme.outlineVariant,
        ),
        interactionSource = interactionSource,
    )
}

@Composable
private fun PillButtonContent(
    text: String,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
) {
    if (leadingIcon != null) {
        Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
    }
    Text(
        text = text,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
    )
    if (trailingIcon != null) {
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Icon(trailingIcon, contentDescription = null, modifier = Modifier.size(18.dp))
    }
}
