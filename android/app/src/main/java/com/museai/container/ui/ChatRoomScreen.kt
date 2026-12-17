package com.museai.container.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

private val LiveOrange = Color(0xFFF97316)
private val WibZone: TimeZone = TimeZone.getTimeZone("Asia/Jakarta")

private fun wibTimeShort(tsMillis: Long): String =
    SimpleDateFormat("HH:mm", Locale("id", "ID"))
        .apply { timeZone = WibZone }
        .format(Date(tsMillis)) + " WIB"

/**
 * 1 layar grup chat ala console: daftar peserta, feed bubble (Muse vs User),
 * composer broadcast di bawah. Neo-Bento Light Mode, konsisten dengan
 * MonitorPage / AccountSwitcherScreen / GroupPage.
 *
 * NEXUS: kirim `messages` + `onSend`/`onCreateRoom`/`onToggleMember` untuk
 * mengontrol penuh. Tanpa `messages`, layar jalan mandiri dengan data DEMO.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatRoomScreen(
    room: GroupRoom,
    accounts: List<MuseAccount>,
    modifier: Modifier = Modifier,
    messages: List<ChatMessage>? = null,
    connectionLabel: String = "Terhubung",
    warmAccountIds: Set<String> = emptySet(),
    sendStatus: Map<String, AccountSendStatus> = emptyMap(),
    regions: Map<String, RegionInfo> = emptyMap(),
    proxyDirect: Boolean = false,
    relayNotice: String? = null,
    onBack: () -> Unit = {},
    onSend: ((recipientAccountId: String?, text: String) -> Unit)? = null,
    onCreateRoom: (() -> Unit)? = null,
    onToggleMember: ((String) -> Unit)? = null,
    onWarmMembers: (() -> Unit)? = null
) {
    val isDemo = messages == null
    var demoMessages by remember(room.id) { mutableStateOf(demoFeed(room, accounts)) }
    val feed = messages ?: demoMessages

    var draft by remember { mutableStateOf("") }
    var recipientLabel by remember { mutableStateOf("semua") }
    var recipientId by remember { mutableStateOf<String?>(null) }
    var recipientOpen by remember { mutableStateOf(false) }
    var manageOpen by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    LaunchedEffect(feed.size) {
        if (feed.isNotEmpty()) listState.animateScrollToItem(feed.size - 1)
    }

    val members = remember(accounts, room.memberIds) {
        accounts.filter { it.id in room.memberIds }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MuseColors.CanvasBg)
            .statusBarsPadding()
            .imePadding()
    ) {
        ChatRoomHeader(
            title = room.name.ifBlank { "UTI BRIDGE • CONSOLE" },
            memberCount = members.size,
            connectionLabel = connectionLabel,
            isDemo = isDemo,
            manageOpen = manageOpen,
            onBack = onBack,
            onToggleManage = { manageOpen = !manageOpen }
        )

        if (manageOpen) {
            ManagePanel(
                accounts = accounts,
                room = room,
                members = members,
                warmAccountIds = warmAccountIds,
                sendStatus = sendStatus,
                regions = regions,
                proxyDirect = proxyDirect,
                relayNotice = relayNotice,
                onCreateRoom = onCreateRoom,
                onToggleMember = onToggleMember,
                onWarmMembers = onWarmMembers
            )
        }

        // Ringkasan pengiriman per akun tampil di feed, bukan hanya di panel Tune.
        relayNotice?.let { notice ->
            val failed = sendStatus.values.any { it.role == "send-fail" }
            val unverified = sendStatus.values.any { it.role == "send-unverified" }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (failed || unverified) MuseColors.YellowBg else MuseColors.TealBg,
                border = BorderStroke(1.dp, if (failed || unverified) MuseColors.YellowSoft else MuseColors.TealSoft),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp)
            ) {
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = if (failed || unverified) MuseColors.YellowInk else MuseColors.TealInk,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(items = feed, key = { it.id }) { message ->
                ChatBubble(
                    message = message,
                    senderName = if (message.senderType == MessageSender.USER) "Kamu"
                                 else accountName(accounts, message.senderAccountId)
                )
            }
        }

        Composer(
            recipientLabel = recipientLabel,
            recipientOpen = recipientOpen,
            members = members,
            draft = draft,
            onDraftChange = { draft = it },
            onRecipientOpenChange = { recipientOpen = it },
            onPickRecipient = { id, label -> recipientId = id; recipientLabel = label; recipientOpen = false },
            onSend = {
                val text = draft.trim()
                if (text.isNotEmpty()) {
                    val msg = ChatMessage(
                        id = UUID.randomUUID().toString(),
                        roomId = room.id,
                        senderType = MessageSender.USER,
                        senderAccountId = "self",
                        text = text,
                        tsMillis = System.currentTimeMillis()
                    )
                    if (isDemo) demoMessages = demoMessages + msg
                    onSend?.invoke(recipientId, text)
                    draft = ""
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RelayStatusStrip(
    members: List<MuseAccount>,
    warmAccountIds: Set<String>,
    sendStatus: Map<String, AccountSendStatus>,
    regions: Map<String, RegionInfo>,
    proxyDirect: Boolean,
    relayNotice: String?,
    onWarmMembers: (() -> Unit)?
) {
    // "siap" HANYA bila composer terbukti ada (loaded) atau kiriman terakhir sukses —
    // bukan sekadar WebView dibuat (warm).
    val readyIds = members.map { it.id }.filter { id ->
        val st = sendStatus[id]
        st?.role == "loaded" || st?.role == "send-ok"
    }.toSet()
    val notReady = members.filter { it.id !in readyIds }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (members.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                members.forEach { member ->
                    val st = sendStatus[member.id]
                    val ready = member.id in readyIds
                    val statusLabel = when (st?.role) {
                        "send-ok" -> "terkirim"
                        "send-unverified" -> "tak-terverifikasi"
                        "send-fail" -> "gagal"
                        "loaded" -> "siap"
                        "landing" -> "perlu login"
                        "not-warm" -> "belum warm"
                        else -> if (ready) "siap" else "belum siap"
                    }
                    Surface(
                        shape = CircleShape,
                        color = if (ready) MuseColors.TealBg else MuseColors.YellowBg,
                        border = BorderStroke(1.dp, if (ready) MuseColors.TealSoft else MuseColors.YellowSoft)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (ready) MuseColors.Teal else LiveOrange)
                            )
                            Text(
                                text = accountName(members, member.id),
                                style = MaterialTheme.typography.labelMedium,
                                color = MuseColors.Ink,
                                maxLines = 1
                            )
                            Text(
                                text = statusLabel,
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                                color = if (ready) MuseColors.TealInk else MuseColors.YellowInk,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        run {
            val failed = members.filter { sendStatus[it.id]?.role == "send-fail" }
            if (failed.isNotEmpty()) {
                Text(
                    text = failed.joinToString("\n") {
                        "${accountName(members, it.id)}: GAGAL — ${sendStatus[it.id]?.reason ?: "gagal"}"
                    },
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = MuseColors.DangerInk
                )
            }
            val unverified = members.filter { sendStatus[it.id]?.role == "send-unverified" }
            if (unverified.isNotEmpty()) {
                Text(
                    text = unverified.joinToString("\n") {
                        "${accountName(members, it.id)}: terkirim-tak-terverifikasi"
                    },
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = MuseColors.YellowInk
                )
            }
        }

        relayNotice?.let { notice ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MuseColors.YellowBg,
                border = BorderStroke(1.dp, MuseColors.YellowSoft),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = MuseColors.YellowInk,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                )
            }
        }

        if (notReady.isNotEmpty() && onWarmMembers != null) {
            Surface(
                onClick = onWarmMembers,
                shape = CircleShape,
                color = MuseColors.SurfaceWhite,
                border = BorderStroke(1.dp, MuseColors.BorderSubtle)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = MuseColors.TealInk,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Muat ulang ${notReady.size} anggota",
                        style = MaterialTheme.typography.labelLarge,
                        color = MuseColors.Ink
                    )
                }
            }
        }

        if (regions.isNotEmpty()) {
            Text(
                text = "REGION PER AKUN",
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp, letterSpacing = 0.5.sp),
                color = MuseColors.TealInk
            )
            members.forEach { member ->
                val r = regions[member.id]
                val direct = r != null && r.ip.isNotEmpty() && proxyDirect
                Text(
                    text = buildString {
                        append(accountName(members, member.id))
                        append(" • ")
                        append(r?.ip?.ifBlank { "?" } ?: "—")
                        append(" • ")
                        append(r?.country?.ifBlank { "?" } ?: "?")
                        append(" • ")
                        append(r?.timeZone?.ifBlank { "?" } ?: "?")
                        append(" • ")
                        append(r?.locale?.ifBlank { "?" } ?: "?")
                        if (direct) append(" • tanpa proxy")
                    },
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = MuseColors.TextSecondary
                )
            }
        }
    }
}

@Composable
private fun ChatRoomHeader(
    title: String,
    memberCount: Int,
    connectionLabel: String,
    isDemo: Boolean,
    manageOpen: Boolean,
    onBack: () -> Unit,
    onToggleManage: () -> Unit
) {
    val clock by produceState(initialValue = wibTimeShort(System.currentTimeMillis())) {
        while (true) {
            value = wibTimeShort(System.currentTimeMillis())
            delay(1000)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                onClick = onBack,
                shape = CircleShape,
                color = MuseColors.SurfaceWhite,
                border = BorderStroke(1.dp, MuseColors.BorderSubtle)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Kembali",
                    tint = MuseColors.Ink,
                    modifier = Modifier
                        .size(38.dp)
                        .padding(9.dp)
                )
            }
            Text(
                text = title.uppercase(),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.4.sp
                ),
                color = MuseColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Surface(shape = CircleShape, color = LiveOrange) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(Color.White)
                    )
                    Text(
                        text = "LIVE • $clock",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        maxLines = 1
                    )
                }
            }
            Surface(
                onClick = onToggleManage,
                shape = CircleShape,
                color = if (manageOpen) MuseColors.Teal else MuseColors.SurfaceWhite,
                border = BorderStroke(1.dp, if (manageOpen) MuseColors.Teal else MuseColors.BorderSubtle)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = "Kelola room",
                    tint = if (manageOpen) Color.White else MuseColors.Ink,
                    modifier = Modifier
                        .size(38.dp)
                        .padding(9.dp)
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(MuseColors.Teal)
            )
            Text(
                text = buildString {
                    append(connectionLabel)
                    append(" • refresh ")
                    append(wibTimeShort(System.currentTimeMillis()))
                    append(" • $memberCount peserta")
                    if (isDemo) append(" • DEMO")
                },
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = MuseColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ManagePanel(
    accounts: List<MuseAccount>,
    room: GroupRoom,
    members: List<MuseAccount>,
    warmAccountIds: Set<String>,
    sendStatus: Map<String, AccountSendStatus>,
    regions: Map<String, RegionInfo>,
    proxyDirect: Boolean,
    relayNotice: String?,
    onCreateRoom: (() -> Unit)?,
    onToggleMember: ((String) -> Unit)?,
    onWarmMembers: (() -> Unit)?
) {
    BentoCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp),
        shape = RoundedCornerShape(20.dp),
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "KELOLA ROOM",
                    style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.6.sp),
                    color = MuseColors.TealInk
                )
                if (onCreateRoom != null) {
                    Surface(
                        onClick = onCreateRoom,
                        shape = CircleShape,
                        color = MuseColors.SurfaceSand
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = null,
                                tint = MuseColors.Ink,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Buat Room",
                                style = MaterialTheme.typography.labelMedium,
                                color = MuseColors.Ink
                            )
                        }
                    }
                }
            }

            if (accounts.isEmpty()) {
                Text(
                    text = "Belum ada akun Muse. Tambahkan akun dulu di tab Akun.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MuseColors.TextMuted
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    accounts.forEach { account ->
                        val inRoom = account.id in room.memberIds
                        Surface(
                            onClick = { onToggleMember?.invoke(account.id) },
                            enabled = onToggleMember != null,
                            shape = CircleShape,
                            color = if (inRoom) MuseColors.Teal else MuseColors.SurfaceWhite,
                            border = BorderStroke(1.dp, if (inRoom) MuseColors.Teal else MuseColors.BorderSubtle)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = if (inRoom) Icons.Rounded.Close else Icons.Rounded.Add,
                                    contentDescription = null,
                                    tint = if (inRoom) Color.White else MuseColors.TealInk,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = accountName(accounts, account.id),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (inRoom) Color.White else MuseColors.Ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                Text(
                    text = "Ketuk anggota untuk menambah/menghapus dari room.",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = MuseColors.TextMuted
                )
            }

            RelayStatusStrip(
                members = members,
                warmAccountIds = warmAccountIds,
                sendStatus = sendStatus,
                regions = regions,
                proxyDirect = proxyDirect,
                relayNotice = relayNotice,
                onWarmMembers = onWarmMembers
            )
        }
    }
}

@Composable
private fun ChatBubble(
    message: ChatMessage,
    senderName: String
) {
    val isUser = message.senderType == MessageSender.USER
    val label = if (isUser) "Kamu" else senderName

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier.widthIn(max = 300.dp),
            horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                color = MuseColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            Surface(
                shape = RoundedCornerShape(
                    topStart = 18.dp,
                    topEnd = 18.dp,
                    bottomStart = if (isUser) 18.dp else 6.dp,
                    bottomEnd = if (isUser) 6.dp else 18.dp
                ),
                color = if (isUser) MuseColors.TealBg else MuseColors.SurfaceWhite,
                border = BorderStroke(1.dp, if (isUser) MuseColors.TealSoft else MuseColors.BorderSubtle)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isUser) MuseColors.TealInk else MuseColors.Ink
                    )
                    Text(
                        text = wibTimeShort(message.tsMillis),
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                        color = MuseColors.TextMuted,
                        modifier = Modifier.align(Alignment.End)
                    )
                }
            }
        }
    }
}

@Composable
private fun Composer(
    recipientLabel: String,
    recipientOpen: Boolean,
    members: List<MuseAccount>,
    draft: String,
    onDraftChange: (String) -> Unit,
    onRecipientOpenChange: (Boolean) -> Unit,
    onPickRecipient: (String?, String) -> Unit,
    onSend: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MuseColors.CanvasBg)
            .navigationBarsPadding()
            .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box {
                Surface(
                    onClick = { onRecipientOpenChange(true) },
                    shape = CircleShape,
                    color = MuseColors.SurfaceWhite,
                    border = BorderStroke(1.dp, MuseColors.BorderSubtle)
                ) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = recipientLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = MuseColors.Ink,
                            maxLines = 1
                        )
                        Icon(
                            imageVector = Icons.Rounded.ArrowDropDown,
                            contentDescription = "Pilih penerima",
                            tint = MuseColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                DropdownMenu(
                    expanded = recipientOpen,
                    onDismissRequest = { onRecipientOpenChange(false) }
                ) {
                    DropdownMenuItem(
                        text = { Text("semua") },
                        leadingIcon = {
                            Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        onClick = { onPickRecipient(null, "semua") }
                    )
                    members.forEach { member ->
                        DropdownMenuItem(
                            text = { Text(accountName(members, member.id)) },
                            onClick = { onPickRecipient(member.id, accountName(members, member.id)) }
                        )
                    }
                }
            }

            OutlinedTextField(
                value = draft,
                onValueChange = onDraftChange,
                modifier = Modifier.weight(1f),
                placeholder = {
                    Text(
                        text = "Tulis pesan...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MuseColors.TextMuted
                    )
                },
                singleLine = true,
                shape = CircleShape,
                textStyle = MaterialTheme.typography.bodyMedium,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MuseColors.SurfaceWhite,
                    unfocusedContainerColor = MuseColors.SurfaceWhite,
                    focusedBorderColor = MuseColors.Teal,
                    unfocusedBorderColor = MuseColors.BorderSubtle,
                    cursorColor = MuseColors.Teal
                )
            )

            Surface(
                onClick = onSend,
                shape = CircleShape,
                color = MuseColors.Teal,
                border = BorderStroke(1.5.dp, MuseColors.Ink)
            ) {
                Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Send,
                        contentDescription = "Kirim",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

private fun accountName(accounts: List<MuseAccount>, accountId: String): String {
    if (accountId == "self") return "Kamu"
    val account = accounts.firstOrNull { it.id == accountId } ?: return accountId
    return account.detectedName?.takeIf { it.isNotBlank() } ?: account.label
}

private fun demoFeed(room: GroupRoom, accounts: List<MuseAccount>): List<ChatMessage> {
    val now = System.currentTimeMillis()
    val primary = accounts.firstOrNull()
    val primaryName = primary?.let { it.detectedName?.takeIf { n -> n.isNotBlank() } ?: it.label } ?: "uti-utama"
    val muse = accounts.getOrNull(1) ?: primary
    val museName = muse?.let { it.detectedName?.takeIf { n -> n.isNotBlank() } ?: it.label } ?: "Kapten Muse"
    return listOf(
        ChatMessage(
            id = "demo-1",
            roomId = room.id,
            senderType = MessageSender.MUSE,
            senderAccountId = muse?.id ?: "muse",
            text = "Halo, $primaryName hadir. Semua operator terhubung. Ada yang perlu saya kerjakan?",
            tsMillis = now - 90_000
        ),
        ChatMessage(
            id = "demo-2",
            roomId = room.id,
            senderType = MessageSender.USER,
            senderAccountId = "self",
            text = "Terima kasih, $museName. Cek status Supabase dan jalankan LOLOG QC ulang.",
            tsMillis = now - 55_000
        ),
        ChatMessage(
            id = "demo-3",
            roomId = room.id,
            senderType = MessageSender.MUSE,
            senderAccountId = muse?.id ?: "muse",
            text = "Diterima. Supabase sehat (242 tugas, 241 done). LOLOG QC ulang selesai tanpa anomali.",
            tsMillis = now - 20_000
        )
    )
}
