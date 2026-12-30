package com.music.bitchord.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

data class OpenBeatsChoiceItem(
    val key: String,
    val title: String,
    val subtitle: String? = null,
    val selected: Boolean,
    val swatchColor: Color? = null,
)

/**
 * Matches BitChord's frosted iOS alert ([AppLanguageDialog] / [LyricsSourcesDialog])
 * down to [ALERT_CORNER], [ALERT_WIDTH], [ACTION_HEIGHT], hairline [AlertRule]s,
 * and checkmark selection rows — replacing generic Material checkboxes/radios.
 */
@Composable
fun OpenBeatsChoiceAlert(
    title: String,
    subtitle: String? = null,
    items: List<OpenBeatsChoiceItem>,
    confirmLabel: String = "Done",
    onToggle: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val shape = RoundedCornerShape(ALERT_CORNER)
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val cardColor = MaterialTheme.colorScheme.surface.copy(alpha = if (isDark) 0.94f else 0.96f)
    val rimColor = if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(min = ALERT_WIDTH, max = 320.dp)
                    .fillMaxWidth(0.9f)
                    .clip(shape)
                    .background(cardColor, shape)
                    .border(0.5.dp, rimColor, shape),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 17.sp,
                            fontWeight = FontWeight.W600,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            modifier = Modifier.padding(top = 4.dp),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 13.sp,
                                lineHeight = 17.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    items(items, key = { it.key }) { item ->
                        AlertRule()
                        OpenBeatsChoiceRow(
                            item = item,
                            onClick = { onToggle(item.key) },
                        )
                    }
                }

                AlertRule()
                val doneInteraction = remember { MutableInteractionSource() }
                val donePressed by doneInteraction.collectIsPressedAsState()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = ACTION_HEIGHT)
                        .background(
                            if (donePressed) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f)
                            else Color.Transparent,
                        )
                        .clickable(
                            indication = null,
                            interactionSource = doneInteraction,
                            onClick = onDismiss,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = confirmLabel,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 17.sp,
                            fontWeight = FontWeight.W600,
                        ),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun OpenBeatsChoiceRow(
    item: OpenBeatsChoiceItem,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ACTION_HEIGHT)
            .background(
                if (pressed) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f)
                else Color.Transparent,
            )
            .clickable(
                indication = null,
                interactionSource = interactionSource,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (item.swatchColor != null) {
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .background(item.swatchColor, RoundedCornerShape(4.dp)),
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 15.sp,
                    fontWeight = if (item.selected) FontWeight.W600 else FontWeight.W400,
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!item.subtitle.isNullOrBlank()) {
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        if (item.selected) {
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}
