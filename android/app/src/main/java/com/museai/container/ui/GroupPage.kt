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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Tab "Grup" — relay antar-Muse. Memakai bahasa visual Bento yang sama
 * dengan MonitorPage / AccountSwitcherScreen (kartu SurfaceWhite + BorderSubtle).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroupPage(
    accounts: List<MuseAccount>,
    groups: List<WorkspaceGroup>,
    relayLog: List<String>,
    onOpenAccount: (MuseAccount) -> Unit,
    onCreateGroup: (List<String>) -> Unit,
    onToggleGroupMember: (String, String) -> Unit,
    onToggleGroupRelay: (String) -> Unit,
    onDeleteGroup: (String) -> Unit,
    onOpenRoom: (GroupRoom) -> Unit = {}
) {
    var draftMemberIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    val activeRelayCount = remember(groups) { groups.count { it.isRelayEnabled } }
    val linkedMemberCount = remember(groups) { groups.sumOf { it.memberIds.size } }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "group_header") {
            GroupHeader(
                groupCount = groups.size,
                activeRelayCount = activeRelayCount,
                linkedMemberCount = linkedMemberCount
            )
        }

        item(key = "group_chatroom_entry") {
            ChatRoomEntryCard(
                accounts = accounts,
                onOpenRoom = onOpenRoom
            )
        }

        item(key = "group_builder") {
            GroupBuilderCard(
                accounts = accounts,
                draftMemberIds = draftMemberIds,
                onToggleMember = { accountId ->
                    draftMemberIds = if (accountId in draftMemberIds) {
                        draftMemberIds - accountId
                    } else {
                        draftMemberIds + accountId
                    }
                },
                onCreate = {
                    if (draftMemberIds.size >= 2) {
                        onCreateGroup(draftMemberIds.toList())
                        draftMemberIds = emptySet()
                    }
                }
            )
        }

        if (groups.isEmpty()) {
            item(key = "group_empty") {
                GroupEmptyCard()
            }
        } else {
            items(items = groups, key = { it.id }) { group ->
                GroupCard(
                    group = group,
                    accounts = accounts,
                    onOpenRoom = {
                        onOpenRoom(
                            GroupRoom(
                                id = group.id,
                                name = group.name,
                                memberIds = group.memberIds
                            )
                        )
                    },
                    onToggleMember = { accountId -> onToggleGroupMember(group.id, accountId) },
                    onToggleRelay = { onToggleGroupRelay(group.id) },
                    onDelete = { onDeleteGroup(group.id) }
                )
            }
        }

        item(key = "group_log") {
            RelayLogCard(relayLog = relayLog)
        }
    }
}

@Composable
private fun GroupHeader(
    groupCount: Int,
    activeRelayCount: Int,
    linkedMemberCount: Int
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "MUSE • GRUP",
                style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.6.sp),
                color = MuseColors.TealInk
            )
            Text(
                text = "Grup Muse",
                style = MaterialTheme.typography.headlineSmall,
                color = MuseColors.Ink
            )
            Text(
                text = "Satukan beberapa akun Muse. Buka Chat Room, kirim sekali, semua anggota menerima di satu feed yang sama.",
                style = MaterialTheme.typography.bodySmall,
                color = MuseColors.TextSecondary
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GroupMetaPill(
                label = "Grup",
                value = "$groupCount",
                valueBg = MuseColors.SurfaceSand,
                valueColor = MuseColors.Ink,
                modifier = Modifier.weight(1f)
            )
            GroupMetaPill(
                label = "Grup Aktif",
                value = "$activeRelayCount",
                valueBg = if (activeRelayCount > 0) MuseColors.TealBg else MuseColors.SurfaceSand,
                valueColor = if (activeRelayCount > 0) MuseColors.TealInk else MuseColors.TextMuted,
                modifier = Modifier.weight(1f)
            )
            GroupMetaPill(
                label = "Terhubung",
                value = "$linkedMemberCount",
                valueBg = MuseColors.YellowBg,
                valueColor = MuseColors.YellowInk,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun GroupMetaPill(
    label: String,
    value: String,
    valueBg: Color,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MuseColors.SurfaceWhite,
        border = BorderStroke(1.dp, MuseColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                color = MuseColors.TextMuted,
                maxLines = 1
            )
            Surface(shape = CircleShape, color = valueBg) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                    color = valueColor,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupBuilderCard(
    accounts: List<MuseAccount>,
    draftMemberIds: Set<String>,
    onToggleMember: (String) -> Unit,
    onCreate: () -> Unit
) {
    BentoCard(
        shape = RoundedCornerShape(24.dp),
        containerColor = MuseColors.SurfaceWhite,
        borderColor = MuseColors.BorderSubtle,
        borderWidth = 1.dp,
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "BUAT GRUP",
                        style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.6.sp),
                        color = MuseColors.TealInk
                    )
                    Text(
                        text = "Pilih 2 akun atau lebih",
                        style = MaterialTheme.typography.titleMedium,
                        color = MuseColors.Ink
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = if (draftMemberIds.isEmpty()) MuseColors.SurfaceSand else MuseColors.TealBg
                ) {
                    Text(
                        text = "${draftMemberIds.size} dipilih",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (draftMemberIds.isEmpty()) MuseColors.TextMuted else MuseColors.TealInk,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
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
                        MemberChip(
                            account = account,
                            selected = account.id in draftMemberIds,
                            onClick = { onToggleMember(account.id) }
                        )
                    }
                }

                val canCreate = draftMemberIds.size >= 2
                Surface(
                    onClick = { if (canCreate) onCreate() },
                    enabled = canCreate,
                    shape = CircleShape,
                    color = if (canCreate) MuseColors.Teal else MuseColors.SurfaceSand,
                    border = if (canCreate) BorderStroke(1.5.dp, MuseColors.Ink) else BorderStroke(1.dp, MuseColors.BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = if (canCreate) Color.White else MuseColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (canCreate) "Buat Grup (${draftMemberIds.size} akun)" else "Pilih minimal 2 akun",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (canCreate) Color.White else MuseColors.TextMuted,
                            maxLines = 1,
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupCard(
    group: WorkspaceGroup,
    accounts: List<MuseAccount>,
    onOpenRoom: () -> Unit,
    onToggleMember: (String) -> Unit,
    onToggleRelay: () -> Unit,
    onDelete: () -> Unit
) {
    BentoCard(
        shape = RoundedCornerShape(24.dp),
        containerColor = MuseColors.SurfaceWhite,
        borderColor = if (group.isRelayEnabled) MuseColors.Teal else MuseColors.BorderSubtle,
        borderWidth = if (group.isRelayEnabled) 1.5.dp else 1.dp,
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(if (group.isRelayEnabled) MuseColors.Teal else MuseColors.SurfaceSand),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Hub,
                        contentDescription = null,
                        tint = if (group.isRelayEnabled) Color.White else MuseColors.TealInk,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = group.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MuseColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${group.memberIds.size} akun terhubung",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MuseColors.TextMuted,
                        maxLines = 1
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = if (group.isRelayEnabled) MuseColors.TealBg else MuseColors.SurfaceSand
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
                                .background(if (group.isRelayEnabled) MuseColors.Teal else MuseColors.TextMuted)
                        )
                        Text(
                            text = if (group.isRelayEnabled) "AKTIF" else "NONAKTIF",
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                            color = if (group.isRelayEnabled) MuseColors.TealInk else MuseColors.TextMuted
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Hapus grup",
                    tint = MuseColors.DangerRed,
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDelete)
                )
            }

            Text(
                text = "ANGGOTA · ketuk untuk ubah",
                style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.5.sp, fontSize = 10.sp),
                color = MuseColors.TextMuted
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                accounts.forEach { account ->
                    val selected = account.id in group.memberIds
                    MemberChip(
                        account = account,
                        selected = selected,
                        enabled = selected || group.memberIds.size < MAX_GROUP_MEMBERS,
                        onClick = { onToggleMember(account.id) }
                    )
                }
            }

            Surface(
                onClick = onOpenRoom,
                shape = RoundedCornerShape(16.dp),
                color = MuseColors.Yellow,
                border = BorderStroke(1.5.dp, MuseColors.Ink)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Chat,
                        contentDescription = null,
                        tint = MuseColors.Ink,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Buka Chat Room",
                        style = MaterialTheme.typography.labelLarge,
                        color = MuseColors.Ink,
                        maxLines = 1,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "console grup",
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                        color = MuseColors.YellowInk,
                        maxLines = 1
                    )
                }
            }

            Surface(
                onClick = onToggleRelay,
                shape = RoundedCornerShape(16.dp),
                color = if (group.isRelayEnabled) MuseColors.Teal else MuseColors.SurfaceSand,
                border = if (group.isRelayEnabled) null else BorderStroke(1.dp, MuseColors.BorderSubtle)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PowerSettingsNew,
                        contentDescription = null,
                        tint = if (group.isRelayEnabled) Color.White else MuseColors.TealInk,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (group.isRelayEnabled) "Grup Terhubung" else "Hubungkan Grup",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (group.isRelayEnabled) Color.White else MuseColors.Ink,
                        maxLines = 1,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = if (group.isRelayEnabled) "Ketuk untuk lepas" else "Ketuk untuk hubungkan",
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                        color = if (group.isRelayEnabled) Color.White.copy(alpha = 0.8f) else MuseColors.TextMuted,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun MemberChip(
    account: MuseAccount,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val displayName = account.detectedName?.takeIf { it.isNotBlank() } ?: account.label
    Surface(
        shape = CircleShape,
        color = if (selected) MuseColors.Teal else MuseColors.SurfaceWhite,
        border = BorderStroke(1.dp, if (selected) MuseColors.Teal else MuseColors.BorderSubtle),
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(14.dp)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(account.accentColor)
                )
            }
            Text(
                text = displayName,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) Color.White else MuseColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun GroupEmptyCard() {
    BentoCard(
        shape = RoundedCornerShape(24.dp),
        containerColor = MuseColors.SurfaceWhite,
        borderColor = MuseColors.BorderSubtle,
        borderWidth = 1.dp,
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MuseColors.YellowBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Hub,
                    contentDescription = null,
                    tint = MuseColors.YellowInk,
                    modifier = Modifier.size(22.dp)
                )
            }
            Text(
                text = "Belum ada grup",
                style = MaterialTheme.typography.titleSmall,
                color = MuseColors.Ink
            )
            Text(
                text = "Pilih minimal 2 akun di atas untuk membuat grup pertama.",
                style = MaterialTheme.typography.bodySmall,
                color = MuseColors.TextSecondary
            )
        }
    }
}

@Composable
private fun RelayLogCard(relayLog: List<String>) {
    BentoCard(
        shape = RoundedCornerShape(24.dp),
        containerColor = MuseColors.SurfaceWhite,
        borderColor = MuseColors.BorderSubtle,
        borderWidth = 1.dp,
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(MuseColors.TealBg),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ReceiptLong,
                        contentDescription = null,
                        tint = MuseColors.TealInk,
                        modifier = Modifier.size(15.dp)
                    )
                }
                Text(
                    text = "Aktivitas",
                    style = MaterialTheme.typography.titleMedium,
                    color = MuseColors.Ink,
                    modifier = Modifier.weight(1f)
                )
                if (relayLog.isNotEmpty()) {
                    Surface(shape = CircleShape, color = MuseColors.SurfaceSand) {
                        Text(
                            text = "${relayLog.size}",
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                            color = MuseColors.Ink,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            if (relayLog.isEmpty()) {
                Text(
                    text = "Belum ada aktivitas. Hubungkan sebuah grup untuk melihat log di sini.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MuseColors.TextMuted
                )
            } else {
                relayLog.take(8).forEach { line ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 5.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (line.startsWith("→")) MuseColors.Teal else MuseColors.Yellow)
                        )
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp
                            ),
                            color = MuseColors.TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatRoomEntryCard(
    accounts: List<MuseAccount>,
    onOpenRoom: (GroupRoom) -> Unit
) {
    BentoCard(
        onClick = {
            onOpenRoom(
                GroupRoom(
                    id = "console",
                    name = "UTI Bridge • Console",
                    memberIds = accounts.map { it.id }
                )
            )
        },
        shape = RoundedCornerShape(24.dp),
        containerColor = MuseColors.Teal,
        borderColor = MuseColors.Ink,
        borderWidth = 1.5.dp,
        shadowElevation = 2.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Chat,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "BUKA CHAT ROOM",
                    style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.6.sp),
                    color = Color.White.copy(alpha = 0.85f)
                )
                Text(
                    text = "Console grup • kirim sekali ke semua Muse",
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = "${accounts.size} peserta",
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                color = Color.White.copy(alpha = 0.9f),
                maxLines = 1
            )
        }
    }
}

private const val MAX_GROUP_MEMBERS = 3
