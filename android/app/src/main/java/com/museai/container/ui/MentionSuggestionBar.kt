package com.museai.container.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Bar saran mention @Nama (prototipe). Muncul saat user mengetik '@' di composer Muse.
 * Styling minimal; akan dipoles GLINT.
 */
@Composable
fun MentionSuggestionBar(
    suggestions: List<MuseAccount>,
    onSelect: (MuseAccount) -> Unit,
    modifier: Modifier = Modifier
) {
    if (suggestions.isEmpty()) return

    Box(
        modifier = modifier
            .fillMaxWidth()
            .imePadding()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Surface(
            shape = CircleShape,
            color = MuseColors.SurfaceGlass,
            border = BorderStroke(1.dp, MuseColors.WorkspaceBorder),
            shadowElevation = 8.dp
        ) {
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                suggestions.forEach { account ->
                    val handle = account.detectedName?.takeIf { it.isNotBlank() } ?: account.label
                    Surface(
                        shape = CircleShape,
                        color = MuseColors.SurfaceElevated,
                        border = BorderStroke(1.dp, account.accentColor),
                        modifier = Modifier.clickable { onSelect(account) }
                    ) {
                        Row(
                            modifier = Modifier
                                .background(account.accentColor.copy(alpha = 0.12f))
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = "@$handle",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold),
                                color = account.accentColor,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}
