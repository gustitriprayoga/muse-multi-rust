package com.museai.container.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.museai.container.AppProxy
import com.museai.container.AutoProxy

/**
 * Kartu "Jaringan / Proxy". Proxy bersifat LEVEL-APP: berlaku untuk SEMUA akun Muse
 * sekaligus (WebView tidak mendukung proxy berbeda per akun).
 */
@Composable
fun NetworkProxyPage(
    settings: ProxySettings,
    onSave: (ProxySettings) -> Unit,
    onUseAuto: () -> Unit = {},
    testResult: String? = null,
    testInProgress: Boolean = false,
    onRequestTest: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var enabled by remember(settings) { mutableStateOf(settings.enabled) }
    var type by remember(settings) { mutableStateOf(settings.type) }
    var host by remember(settings) { mutableStateOf(settings.host) }
    var port by remember(settings) { mutableStateOf(settings.port) }
    var username by remember(settings) { mutableStateOf(settings.username) }
    var password by remember(settings) { mutableStateOf(settings.password) }
    var typeMenuExpanded by remember { mutableStateOf(false) }
    var statusText by remember {
        mutableStateOf(
            when {
                settings.mode == ProxyMode.AUTO -> "Mode Otomatis aktif — field manual tidak dipakai"
                settings.enabled -> "Proxy aktif"
                else -> "Proxy nonaktif — koneksi langsung"
            }
        )
    }
    val proxySupported = remember { AppProxy.isSupported() }

    fun current(): ProxySettings = ProxySettings(
        enabled = enabled,
        type = type,
        host = host.trim(),
        port = port.trim(),
        username = username.trim(),
        password = password,
        mode = ProxyMode.MANUAL
    )

    fun applyAndSave(onApplied: ((Boolean, String) -> Unit)? = null) {
        val snapshot = current()
        onSave(snapshot)
        AppProxy.apply(snapshot) { ok, message ->
            statusText = if (ok) "Proxy diterapkan: $message" else "Gagal: $message"
            onApplied?.invoke(ok, message)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "JARINGAN • PROXY",
                style = MaterialTheme.typography.labelMedium.copy(
                    letterSpacing = 0.7.sp,
                    fontWeight = FontWeight.ExtraBold
                ),
                color = MuseColors.TextSecondary
            )
            Text(
                text = "Proxy App-Wide",
                style = MaterialTheme.typography.headlineSmall,
                color = MuseColors.Ink
            )
        }

        AutomaticProxyCard(
            isAuto = settings.mode == ProxyMode.AUTO,
            onUseAuto = onUseAuto
        )

        BentoCard(
            shape = RoundedCornerShape(18.dp),
            containerColor = MuseColors.SurfaceWhite,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "MANUAL (OVERRIDE)",
                    style = MaterialTheme.typography.labelMedium.copy(
                        letterSpacing = 0.6.sp,
                        fontWeight = FontWeight.ExtraBold
                    ),
                    color = MuseColors.TextSecondary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MuseColors.TealBg,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Public,
                                contentDescription = null,
                                tint = MuseColors.Teal,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Aktifkan Proxy",
                            style = MaterialTheme.typography.titleMedium,
                            color = MuseColors.Ink
                        )
                        Text(
                            text = "Exit IP berlaku untuk SEMUA akun sekaligus",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = MuseColors.TextMuted
                        )
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = { enabled = it },
                        enabled = true
                    )
                }

                Text(
                    text = if (proxySupported) {
                        "Semua akun Muse pada app ini keluar lewat node proxy yang sama (bukan per akun). " +
                            "Proxy juga berlaku untuk tombol Tes IP."
                    } else {
                        "WebView perangkat ini tidak mendukung proxy override (butuh Android 10+)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (proxySupported) MuseColors.TextSecondary else MuseColors.DangerInk
                )

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MuseColors.TealBg.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MuseColors.TealInk
                        )
                        testResult?.let { ip ->
                            Text(
                                text = ip,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Bold
                                ),
                                color = MuseColors.YellowInk
                            )
                        }
                    }
                }

                // Tipe proxy
                Box {
                    Surface(
                        onClick = { typeMenuExpanded = true },
                        shape = RoundedCornerShape(14.dp),
                        color = MuseColors.SurfaceWhite,
                        border = BorderStroke(1.dp, MuseColors.BorderStrong),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Tipe: ${type.label}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MuseColors.Ink
                            )
                            Icon(
                                imageVector = Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = MuseColors.TextSecondary
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = typeMenuExpanded,
                        onDismissRequest = { typeMenuExpanded = false },
                        containerColor = MuseColors.SurfaceWhite
                    ) {
                        ProxyType.entries.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.label, color = MuseColors.Ink) },
                                onClick = {
                                    type = option
                                    typeMenuExpanded = false
                                }
                            )
                        }
                    }
                }

                ProxyField("Host", host, { host = it }, "contoh: 12.34.56.78")
                ProxyField("Port", port, { port = it }, "contoh: 8080", numeric = true)
                ProxyField("Username (opsional)", username, { username = it }, "untuk HTTP proxy auth")
                ProxyField(
                    "Password (opsional)",
                    password,
                    { password = it },
                    "untuk HTTP proxy auth",
                    isPassword = true
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    PrimaryProxyButton(
                        text = "Simpan",
                        bg = MuseColors.Teal,
                        fg = Color.White,
                        modifier = Modifier.weight(1f)
                    ) { applyAndSave() }

                    PrimaryProxyButton(
                        text = if (testInProgress) "Menguji…" else "Tes IP",
                        bg = MuseColors.Yellow,
                        fg = MuseColors.Ink,
                        enabled = !testInProgress,
                        modifier = Modifier.weight(1f)
                    ) {
                        // Mode Otomatis: Tes IP memakai proxy bawaan yang sudah aktif; jangan
                        // menyimpan field manual (kosong) yang akan mematikan proxy.
                        if (settings.mode == ProxyMode.AUTO) {
                            onRequestTest()
                        } else {
                            applyAndSave { ok, _ ->
                                if (!ok) {
                                    statusText = "Gagal menerapkan proxy, tes IP dibatalkan."
                                } else {
                                    onRequestTest()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProxyField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    hint: String,
    numeric: Boolean = false,
    isPassword: Boolean = false
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MuseColors.TextSecondary
        )
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            placeholder = { Text(hint, color = MuseColors.TextMuted) },
            visualTransformation = if (isPassword) {
                PasswordVisualTransformation()
            } else {
                androidx.compose.ui.text.input.VisualTransformation.None
            },
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = if (numeric) {
                    androidx.compose.ui.text.input.KeyboardType.Number
                } else {
                    androidx.compose.ui.text.input.KeyboardType.Text
                }
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun PrimaryProxyButton(
    text: String,
    bg: Color,
    fg: Color,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (enabled) bg else bg.copy(alpha = 0.5f),
        border = BorderStroke(1.5.dp, MuseColors.Ink),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = fg
            )
        }
    }
}

/**
 * Kartu mode bawaan: tidak ada input user; status + hasil health-check dibaca dari AutoProxy.
 */
@Composable
private fun AutomaticProxyCard(
    isAuto: Boolean,
    onUseAuto: () -> Unit
) {
    BentoCard(
        shape = RoundedCornerShape(18.dp),
        containerColor = if (isAuto) MuseColors.TealBg else MuseColors.SurfaceWhite,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Otomatis (bawaan)",
                    style = MaterialTheme.typography.titleMedium,
                    color = MuseColors.Ink
                )
                if (isAuto) {
                    Surface(
                        shape = CircleShape,
                        color = MuseColors.Teal,
                        modifier = Modifier.size(8.dp)
                    ) {}
                }
            }
            Text(
                text = "Proxy sudah ditanam di app: dipilih & dipantau sendiri, tanpa isi apa pun. " +
                    "Berlaku untuk SEMUA akun sekaligus.",
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                color = MuseColors.TextSecondary
            )
            Text(
                text = AutoProxy.statusText,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                color = MuseColors.TealInk
            )
            if (AutoProxy.lastCheckText.isNotEmpty()) {
                Text(
                    text = AutoProxy.lastCheckText,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = MuseColors.TextMuted
                )
            }
            if (!isAuto) {
                PrimaryProxyButton(
                    text = "Kembali ke Otomatis",
                    bg = MuseColors.Teal,
                    fg = Color.White,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onUseAuto
                )
            }
        }
    }
}
