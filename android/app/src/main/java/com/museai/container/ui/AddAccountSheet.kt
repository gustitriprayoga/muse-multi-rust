package com.museai.container.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddAccountSheet(
    suggestedLabel: String,
    onDismiss: () -> Unit,
    onCreateAndOpen: (label: String, accentId: String) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var label by remember(suggestedLabel) { mutableStateOf(suggestedLabel) }
    var selectedAccent by remember { mutableStateOf(AccentPreset.TEAL) }
    val trimmedLabel = label.trim()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MuseColors.CanvasBg,
        contentColor = MuseColors.Ink,
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Tambah Akun Muse AI",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MuseColors.Ink
                )
                Text(
                    text = "Buat profil WebView baru yang terisolasi untuk login ke muse.ai.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MuseColors.TextSecondary
                )
            }

            OutlinedTextField(
                value = label,
                onValueChange = { if (it.length <= 32) label = it },
                singleLine = true,
                label = { Text("Nama / Label Akun") },
                placeholder = { Text("Contoh: Muse 1, Studio A", color = MuseColors.TextMuted) },
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MuseColors.Teal,
                    unfocusedBorderColor = MuseColors.BorderStrong,
                    focusedContainerColor = MuseColors.SurfaceWhite,
                    unfocusedContainerColor = MuseColors.SurfaceWhite,
                    focusedTextColor = MuseColors.Ink,
                    unfocusedTextColor = MuseColors.Ink,
                    focusedLabelColor = MuseColors.Teal,
                    unfocusedLabelColor = MuseColors.TextSecondary,
                    cursorColor = MuseColors.Teal
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Warna Aksen Profil",
                    style = MaterialTheme.typography.labelLarge,
                    color = MuseColors.Ink
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AccentPreset.entries.forEach { preset ->
                        val isSelected = preset == selectedAccent
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(preset.color.copy(alpha = if (isSelected) 0.28f else 0.16f))
                                .border(
                                    width = if (isSelected) 2.5.dp else 1.dp,
                                    color = if (isSelected) MuseColors.Ink else MuseColors.BorderSubtle,
                                    shape = CircleShape
                                )
                                .clickable(role = Role.RadioButton) {
                                    selectedAccent = preset
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = preset.label,
                                    tint = MuseColors.Ink,
                                    modifier = Modifier.size(18.dp)
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clip(CircleShape)
                                        .background(preset.color)
                                )
                            }
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MuseColors.TealBg,
                border = BorderStroke(1.dp, MuseColors.TealSoft)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = MuseColors.TealInk,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Cookie, cache, dan sesi login dipisahkan sepenuhnya dari akun lain.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MuseColors.TealInk
                    )
                }
            }

            Button(
                onClick = { onCreateAndOpen(trimmedLabel, selectedAccent.id) },
                enabled = trimmedLabel.isNotEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = CircleShape,
                border = BorderStroke(2.dp, MuseColors.Ink),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MuseColors.Yellow,
                    contentColor = MuseColors.Ink,
                    disabledContainerColor = MuseColors.SurfaceSand,
                    disabledContentColor = MuseColors.TextMuted
                )
            ) {
                Text(
                    text = "Buat & Buka Muse AI",
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}
