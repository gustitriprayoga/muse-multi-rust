package com.museai.container.ui

import com.museai.container.AutoApproveLogEntry
import com.museai.container.AutoProxy
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

@Composable
fun AccountSwitcherScreen(
    accounts: List<MuseAccount>,
    groups: List<WorkspaceGroup>,
    relayLog: List<String>,
    selectedHomeTab: HomeTab,
    selectedFilter: AccountFilter,
    telemetry: HomeTelemetry,
    dailyActivity: List<DailyActivityPoint>,
    warmAccountIds: Set<String>,
    cookieAccountIds: Set<String>,
    onHomeTabSelected: (HomeTab) -> Unit,
    onFilterSelected: (AccountFilter) -> Unit,
    onRefreshTelemetry: () -> Unit,
    onOpenAccount: (MuseAccount) -> Unit,
    onAddAccountClick: () -> Unit,
    onRenameAccount: (MuseAccount, String) -> Unit,
    onResetSession: (MuseAccount) -> Unit,
    onDeleteAccount: (MuseAccount) -> Unit,
    onCloseWarmTab: (MuseAccount) -> Unit,
    onCloseAllWarmTabs: () -> Unit,
    onCreateGroup: (List<String>) -> Unit,
    onToggleGroupMember: (String, String) -> Unit,
    onToggleGroupRelay: (String) -> Unit,
    onDeleteGroup: (String) -> Unit,
    roomMessages: Map<String, List<ChatMessage>> = emptyMap(),
    onSendRoomMessage: ((roomId: String, recipientId: String?, text: String) -> Unit)? = null,
    proxySettings: ProxySettings = ProxySettings(),
    onSaveProxySettings: (ProxySettings) -> Unit = {},
    onUseAutoProxy: () -> Unit = {},
    proxyTestResult: String? = null,
    proxyTestInProgress: Boolean = false,
    onRequestProxyTest: () -> Unit = {},
    roomRelayNotices: Map<String, String> = emptyMap(),
    onWarmRoomMembers: (List<String>) -> Unit = {},
    roomSendStatus: Map<String, AccountSendStatus> = emptyMap(),
    accountRegions: Map<String, RegionInfo> = emptyMap(),
    autoApproveEnabled: Boolean = false,
    autoApproveLog: List<AutoApproveLogEntry> = emptyList(),
    onToggleAutoApprove: (Boolean) -> Unit = {},
    keepAliveEnabled: Boolean = true,
    onToggleKeepAlive: (Boolean) -> Unit = {},
    onApprovalAction: (MuseAccount, Int, Boolean) -> Unit = { _, _, _ -> },
    onSyncQuota: (MuseAccount) -> Unit = {},
    onExportAccounts: () -> Unit = {},
    onImportAccounts: () -> Unit = {},
    onImportSession: (MuseAccount) -> Unit = {},
    updateStatus: String = "",
    updateReady: Boolean = false,
    onCheckUpdate: () -> Unit = {},
    onInstallUpdate: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var renamingAccount by remember { mutableStateOf<MuseAccount?>(null) }
    var resettingAccount by remember { mutableStateOf<MuseAccount?>(null) }
    var deletingAccount by remember { mutableStateOf<MuseAccount?>(null) }
    var activeChatRoom by remember { mutableStateOf<GroupRoom?>(null) }

    // Bug 2: tombol Grup di navbar langsung membuka room default (tanpa layar setup).
    LaunchedEffect(selectedHomeTab) {
        if (selectedHomeTab == HomeTab.GROUP && activeChatRoom == null) {
            defaultRoomForNav(accounts, groups)?.let { room ->
                activeChatRoom = room
                onWarmRoomMembers(room.memberIds)
            }
        }
    }

    MonitorCanvasBackground(modifier = modifier) {
        Box(modifier = Modifier.fillMaxSize()) {
            Crossfade(
                targetState = selectedHomeTab,
                animationSpec = tween(durationMillis = 150),
                label = "home_tab_crossfade"
            ) { tab ->
                when (tab) {
                    HomeTab.ACCOUNTS -> AccountsPage(
                        accounts = accounts,
                        selectedFilter = selectedFilter,
                        telemetry = telemetry,
                        warmAccountIds = warmAccountIds,
                        cookieAccountIds = cookieAccountIds,
                        onFilterSelected = onFilterSelected,
                        onRefreshTelemetry = onRefreshTelemetry,
                        onOpenAccount = onOpenAccount,
                        onAddAccountClick = onAddAccountClick,
                        onRename = { renamingAccount = it },
                        onReset = { resettingAccount = it },
                        onDelete = { deletingAccount = it },
                        onApprovalAction = onApprovalAction,
                        onSyncQuota = onSyncQuota,
                        onExportAccounts = onExportAccounts,
                        onImportAccounts = onImportAccounts,
                        onImportSession = onImportSession,
                        updateStatus = updateStatus,
                        updateReady = updateReady,
                        onCheckUpdate = onCheckUpdate,
                        onInstallUpdate = onInstallUpdate
                    )

                    HomeTab.MONITOR -> MonitorPage(
                        accounts = accounts,
                        telemetry = telemetry,
                        dailyActivity = dailyActivity,
                        onRefreshTelemetry = onRefreshTelemetry,
                        autoApproveEnabled = autoApproveEnabled,
                        autoApproveLog = autoApproveLog,
                        onToggleAutoApprove = onToggleAutoApprove,
                        keepAliveEnabled = keepAliveEnabled,
                        onToggleKeepAlive = onToggleKeepAlive
                    )

                    HomeTab.SESSIONS -> SessionsPage(
                        accounts = accounts,
                        telemetry = telemetry,
                        warmAccountIds = warmAccountIds,
                        cookieAccountIds = cookieAccountIds,
                        onRefreshTelemetry = onRefreshTelemetry,
                        onOpenAccount = onOpenAccount,
                        onCloseWarmTab = onCloseWarmTab,
                        onCloseAllWarmTabs = onCloseAllWarmTabs,
                        onResetSession = { resettingAccount = it }
                    )

                    HomeTab.GROUP -> GroupPage(
                        accounts = accounts,
                        groups = groups,
                        relayLog = relayLog,
                        onOpenAccount = onOpenAccount,
                        onCreateGroup = onCreateGroup,
                        onToggleGroupMember = onToggleGroupMember,
                        onToggleGroupRelay = onToggleGroupRelay,
                        onDeleteGroup = onDeleteGroup,
                        onOpenRoom = { room ->
                            activeChatRoom = room
                            onWarmRoomMembers(room.memberIds)
                        }
                    )

                    HomeTab.NETWORK -> NetworkProxyPage(
                        settings = proxySettings,
                        onSave = onSaveProxySettings,
                        onUseAuto = onUseAutoProxy,
                        testResult = proxyTestResult,
                        testInProgress = proxyTestInProgress,
                        onRequestTest = onRequestProxyTest
                    )
                }
            }

            // Floating Mobile Bottom Nav Dock + Quick Add FAB (on Akun tab)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                MuseColors.CanvasBg.copy(alpha = 0.88f),
                                MuseColors.CanvasBg
                            )
                        )
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MobileFloatingNavDock(
                        selectedTab = selectedHomeTab,
                        accountsCount = accounts.size,
                        warmCount = warmAccountIds.size,
                        groupCount = groups.size,
                        museOnline = telemetry.museOnline,
                        onTabSelected = onHomeTabSelected,
                        modifier = Modifier.weight(1f)
                    )

                    if (selectedHomeTab == HomeTab.ACCOUNTS) {
                        Surface(
                            onClick = onAddAccountClick,
                            shape = CircleShape,
                            color = MuseColors.Yellow,
                            border = BorderStroke(2.dp, MuseColors.Ink),
                            shadowElevation = 4.dp
                        ) {
                            Row(
                                modifier = Modifier
                                    .height(54.dp)
                                    .padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = "Tambah Akun",
                                    tint = MuseColors.Ink,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = "Tambah",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold),
                                    color = MuseColors.Ink,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            activeChatRoom?.let { room ->
                ChatRoomScreen(
                    room = room,
                    accounts = accounts,
                    messages = roomMessages[room.id] ?: emptyList(),
                    warmAccountIds = warmAccountIds,
                    sendStatus = roomSendStatus,
                    regions = accountRegions,
                    proxyDirect = (proxySettings.mode != ProxyMode.AUTO && !proxySettings.enabled) ||
                        (proxySettings.mode == ProxyMode.AUTO && AutoProxy.directMode),
                    relayNotice = roomRelayNotices[room.id],
                    onBack = { activeChatRoom = null },
                    onSend = { recipientId, text -> onSendRoomMessage?.invoke(room.id, recipientId, text) },
                    onToggleMember = { accountId -> onToggleGroupMember(room.id, accountId) },
                    onWarmMembers = { onWarmRoomMembers(room.memberIds) }
                )
            }
        }
    }

    renamingAccount?.let { target ->
        RenameAccountDialog(
            account = target,
            onDismiss = { renamingAccount = null },
            onConfirm = { newLabel ->
                onRenameAccount(target, newLabel)
                renamingAccount = null
            }
        )
    }

    resettingAccount?.let { target ->
        ConfirmActionDialog(
            title = "Reset Sesi Akun?",
            message = "Cookie dan penyimpanan lokal untuk \"${target.label}\" akan dibersihkan. Anda perlu login ulang ke muse.ai pada profil ini.",
            confirmLabel = "Reset Sesi",
            isDestructive = true,
            onDismiss = { resettingAccount = null },
            onConfirm = {
                onResetSession(target)
                resettingAccount = null
            }
        )
    }

    deletingAccount?.let { target ->
        ConfirmActionDialog(
            title = "Hapus Profil Akun?",
            message = "Profil \"${target.label}\" beserta seluruh data sesinya akan dihapus permanen dari perangkat ini.",
            confirmLabel = "Hapus",
            isDestructive = true,
            onDismiss = { deletingAccount = null },
            onConfirm = {
                onDeleteAccount(target)
                deletingAccount = null
            }
        )
    }
}

@Composable
private fun AccountsPage(
    accounts: List<MuseAccount>,
    selectedFilter: AccountFilter,
    telemetry: HomeTelemetry,
    warmAccountIds: Set<String>,
    cookieAccountIds: Set<String>,
    onFilterSelected: (AccountFilter) -> Unit,
    onRefreshTelemetry: () -> Unit,
    onOpenAccount: (MuseAccount) -> Unit,
    onAddAccountClick: () -> Unit,
    onRename: (MuseAccount) -> Unit,
    onReset: (MuseAccount) -> Unit,
    onDelete: (MuseAccount) -> Unit,
    onApprovalAction: (MuseAccount, Int, Boolean) -> Unit,
    onSyncQuota: (MuseAccount) -> Unit,
    onExportAccounts: () -> Unit,
    onImportAccounts: () -> Unit,
    onImportSession: (MuseAccount) -> Unit,
    updateStatus: String,
    updateReady: Boolean,
    onCheckUpdate: () -> Unit,
    onInstallUpdate: () -> Unit
) {
    val activeCount = remember(accounts) { accounts.count { it.status == AccountStatus.ACTIVE } }
    val newCount = remember(accounts) { accounts.count { it.status == AccountStatus.NEW } }
    val maxOpens = remember(accounts) { accounts.maxOfOrNull { it.openCount }?.coerceAtLeast(1) ?: 1 }

    val filteredAccounts = remember(accounts, selectedFilter) {
        when (selectedFilter) {
            AccountFilter.ALL -> accounts
            AccountFilter.ACTIVE -> accounts.filter { it.status == AccountStatus.ACTIVE }
            AccountFilter.NEW -> accounts.filter { it.status == AccountStatus.NEW }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 12.dp,
            bottom = 112.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "accounts_header", contentType = "header") {
            MonitorHeaderBlock(
                eyebrow = "MUSE MULTI • CONSOLE",
                title = "Muse Multi",
                subtitle = "Multi-Profile Container • muse.ai",
                telemetry = telemetry,
                onRefresh = onRefreshTelemetry
            )
        }

        item(key = "approval_center_global", contentType = "approval_center") {
            GlobalApprovalCenterCard(accounts = accounts, onApprovalAction = onApprovalAction)
        }

        item(key = "update_section", contentType = "update_section") {
            UpdateCheckCard(
                status = updateStatus,
                ready = updateReady,
                onCheckUpdate = onCheckUpdate,
                onInstallUpdate = onInstallUpdate
            )
        }

        item(key = "filter_section", contentType = "filter_section") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Node Profil Akun",
                        style = MaterialTheme.typography.titleMedium,
                        color = MuseColors.Ink
                    )
                    Surface(
                        shape = CircleShape,
                        color = MuseColors.SurfaceWhite,
                        border = BorderStroke(1.dp, MuseColors.BorderSubtle)
                    ) {
                        Text(
                            text = "${filteredAccounts.size}/${accounts.size} profil",
                            style = MaterialTheme.typography.labelMedium,
                            color = MuseColors.TealInk,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                DarkPillFilterDock(
                    selectedFilter = selectedFilter,
                    allCount = accounts.size,
                    activeCount = activeCount,
                    newCount = newCount,
                    onFilterSelected = onFilterSelected
                )
            }
        }

        item(key = "data_tools", contentType = "data_tools") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DataToolButton("Ekspor akun", onExportAccounts, Modifier.weight(1f))
                DataToolButton("Impor akun", onImportAccounts, Modifier.weight(1f))
            }
        }

        if (filteredAccounts.isEmpty()) {
            item(key = "empty_state", contentType = "empty_state") {
                EmptyAccountsCard(
                    isFiltered = selectedFilter != AccountFilter.ALL,
                    onAddClick = onAddAccountClick
                )
            }
        } else {
            items(
                items = filteredAccounts,
                key = { it.id },
                contentType = { "account_card" }
            ) { account ->
                AccountProfileCard(
                    account = account,
                    isWarmInRam = account.id in warmAccountIds,
                    hasSavedCookie = account.id in cookieAccountIds,
                    maxOpens = maxOpens,
                    onOpen = { onOpenAccount(account) },
                    onRename = { onRename(account) },
                    onReset = { onReset(account) },
                    onDelete = { onDelete(account) },
                    onApprovalAction = { index, allow -> onApprovalAction(account, index, allow) },
                    onSyncQuota = { onSyncQuota(account) },
                    onImportSession = { onImportSession(account) }
                )
            }
        }
    }
}

@Composable
private fun GlobalApprovalCenterCard(
    accounts: List<MuseAccount>,
    onApprovalAction: (MuseAccount, Int, Boolean) -> Unit
) {
    var feedback by remember { mutableStateOf("") }
    var sent by remember { mutableStateOf<Set<String>>(emptySet()) }
    val groups = remember(accounts) { accounts.filter { it.pendingApprovals.isNotEmpty() } }
    val total = remember(accounts) { accounts.sumOf { it.pendingApprovals.size } }

    BentoCard(
        shape = RoundedCornerShape(18.dp),
        containerColor = MuseColors.SurfaceWhite,
        borderColor = MuseColors.BorderSubtle,
        borderWidth = 1.dp,
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "PUSAT PERSETUJUAN",
                        style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.6.sp),
                        color = MuseColors.TealInk
                    )
                    Text(
                        text = "Pending lintas akun",
                        style = MaterialTheme.typography.titleMedium,
                        color = MuseColors.Ink
                    )
                }
                Surface(shape = CircleShape, color = MuseColors.YellowBg) {
                    Text(
                        text = "$total pending",
                        style = MaterialTheme.typography.labelMedium,
                        color = MuseColors.YellowInk,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            if (groups.isEmpty()) {
                Text(
                    text = "Tidak ada permintaan yang menunggu persetujuan.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MuseColors.TextMuted
                )
            } else {
                groups.forEach { account ->
                    Text(
                        text = "${account.detectedName?.takeIf { it.isNotBlank() } ?: account.label} · ${account.pendingApprovals.size} pending",
                        style = MaterialTheme.typography.labelLarge,
                        color = MuseColors.Ink
                    )
                    account.pendingApprovals.take(4).forEach { item ->
                        val key = "${account.id}|${item.index}"
                        val queued = key in sent
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MuseColors.CanvasBg,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MuseColors.Ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (item.summary.isNotBlank()) {
                                    Text(
                                        text = item.summary,
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                                        color = MuseColors.TextSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TextButton(
                                        enabled = !queued,
                                        onClick = {
                                            sent = sent + key
                                            feedback = "Setujui dikirim: ${account.label}."
                                            onApprovalAction(account, item.index, true)
                                        }
                                    ) {
                                        Text(if (queued) "Terkirim…" else "Setujui", color = MuseColors.TealInk)
                                    }
                                    TextButton(
                                        enabled = !queued,
                                        onClick = {
                                            sent = sent + key
                                            feedback = "Tolak dikirim: ${account.label}."
                                            onApprovalAction(account, item.index, false)
                                        }
                                    ) {
                                        Text(if (queued) "Terkirim…" else "Tolak", color = MuseColors.DangerRed)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (feedback.isNotBlank()) {
                Text(
                    text = feedback,
                    style = MaterialTheme.typography.bodySmall,
                    color = MuseColors.TextSecondary
                )
            }
        }
    }
}

@Composable
private fun UpdateCheckCard(
    status: String,
    ready: Boolean,
    onCheckUpdate: () -> Unit,
    onInstallUpdate: () -> Unit
) {
    BentoCard(
        shape = RoundedCornerShape(18.dp),
        containerColor = MuseColors.SurfaceWhite,
        borderColor = MuseColors.BorderSubtle,
        borderWidth = 1.dp,
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Update APK",
                style = MaterialTheme.typography.titleMedium,
                color = MuseColors.Ink
            )
            Text(
                text = status.ifBlank { "Pemeriksaan hanya berjalan saat tombol Cek Update ditekan." },
                style = MaterialTheme.typography.bodySmall,
                color = MuseColors.TextSecondary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DataToolButton("Cek Update", onCheckUpdate, Modifier.weight(1f))
                if (ready) {
                    DataToolButton("Unduh & Pasang", onInstallUpdate, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun MobileFloatingNavDock(
    selectedTab: HomeTab,
    accountsCount: Int,
    warmCount: Int,
    groupCount: Int,
    museOnline: Boolean?,
    onTabSelected: (HomeTab) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(30.dp),
        color = MuseColors.Ink,
        shadowElevation = 6.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(5.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HomeTab.entries.forEach { tab ->
                val selected = tab == selectedTab
                val (icon, badgeText) = when (tab) {
                    HomeTab.ACCOUNTS -> Icons.Rounded.Group to "$accountsCount"
                    HomeTab.MONITOR -> Icons.Rounded.QueryStats to when (museOnline) {
                        true -> "OK"
                        false -> "!"
                        null -> null
                    }
                    HomeTab.SESSIONS -> Icons.Rounded.Memory to if (warmCount > 0) "$warmCount" else null
                    HomeTab.GROUP -> Icons.Rounded.Group to if (groupCount > 0) "$groupCount" else null
                    HomeTab.NETWORK -> Icons.Rounded.Public to null
                }

                MobileNavDockItem(
                    label = tab.label,
                    icon = icon,
                    badge = badgeText,
                    selected = selected,
                    onClick = { onTabSelected(tab) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun MobileNavDockItem(
    label: String,
    icon: ImageVector,
    badge: String?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val contentColor = if (selected) MuseColors.Ink else Color(0xFFCFCBB8)
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) MuseColors.CanvasBg else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Box(contentAlignment = Alignment.TopEnd) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp)
                )
                if (badge != null) {
                    Box(
                        modifier = Modifier
                            .offset(x = 10.dp, y = (-4).dp)
                            .clip(CircleShape)
                            .background(MuseColors.Yellow)
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    ) {
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 8.sp,
                                lineHeight = 9.sp,
                                fontWeight = FontWeight.ExtraBold
                            ),
                            color = MuseColors.Ink,
                            maxLines = 1
                        )
                    }
                }
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 10.sp,
                    fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Bold
                ),
                color = contentColor,
                maxLines = 1
            )
        }
    }
}

@Composable
internal fun MonitorHeaderBlock(
    eyebrow: String,
    title: String,
    subtitle: String,
    telemetry: HomeTelemetry,
    onRefresh: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "live_pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_alpha"
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = eyebrow,
                style = MaterialTheme.typography.labelMedium.copy(
                    letterSpacing = 0.7.sp,
                    fontWeight = FontWeight.ExtraBold
                ),
                color = MuseColors.TextSecondary
            )
            Surface(
                shape = CircleShape,
                color = MuseColors.YellowSoft
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .graphicsLayer { alpha = pulseAlpha }
                            .clip(CircleShape)
                            .background(MuseColors.TealDeep)
                    )
                    Text(
                        text = if (telemetry.isProbing) "SYNC..." else "LIVE • ${telemetry.lastUpdatedText}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MuseColors.YellowInk,
                        maxLines = 1
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MuseColors.Teal,
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 34.dp, y = (-42).dp)
                        .size(125.dp)
                        .clip(CircleShape)
                        .background(MuseColors.Yellow)
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = (-74).dp, y = 56.dp)
                        .size(104.dp)
                        .clip(CircleShape)
                        .background(MuseColors.Pink)
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MuseColors.CanvasBg,
                        modifier = Modifier.size(46.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Hub,
                                contentDescription = null,
                                tint = MuseColors.Teal,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.headlineSmall,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )

                            val (statusBg, statusTextColor, statusText) = when {
                                telemetry.isProbing -> Triple(MuseColors.YellowSoft, MuseColors.YellowInk, "Uji")
                                telemetry.museOnline == true -> Triple(MuseColors.TealBg, MuseColors.TealInk, "Online")
                                telemetry.museOnline == false -> Triple(MuseColors.PinkSoft, MuseColors.PinkDeep, "Offline")
                                else -> Triple(MuseColors.SurfaceSand, MuseColors.Ink, "Siap")
                            }
                            Surface(
                                shape = CircleShape,
                                color = statusBg
                            ) {
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = statusTextColor,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }

                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFE3F3EE),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Surface(
                        onClick = onRefresh,
                        shape = CircleShape,
                        color = MuseColors.Yellow,
                        border = BorderStroke(2.dp, MuseColors.Ink)
                    ) {
                        Box(
                            modifier = Modifier.size(40.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Segarkan telemetri",
                                tint = MuseColors.Ink,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DarkPillFilterDock(
    selectedFilter: AccountFilter,
    allCount: Int,
    activeCount: Int,
    newCount: Int,
    onFilterSelected: (AccountFilter) -> Unit
) {
    Surface(
        shape = CircleShape,
        color = MuseColors.Ink,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            AccountFilter.entries.forEach { filter ->
                val selected = filter == selectedFilter
                val count = when (filter) {
                    AccountFilter.ALL -> allCount
                    AccountFilter.ACTIVE -> activeCount
                    AccountFilter.NEW -> newCount
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp)
                        .clip(CircleShape)
                        .background(if (selected) MuseColors.CanvasBg else Color.Transparent)
                        .clickable { onFilterSelected(filter) },
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = filter.label,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold
                            ),
                            color = if (selected) MuseColors.Ink else Color(0xFFE8E4D2),
                            maxLines = 1
                        )
                        Surface(
                            shape = CircleShape,
                            color = if (selected) MuseColors.Yellow else Color.White.copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = "$count",
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                                color = if (selected) MuseColors.Ink else Color(0xFFF4F0DE),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DataToolButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MuseColors.SurfaceWhite,
        border = BorderStroke(1.dp, MuseColors.BorderSubtle),
        modifier = modifier
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MuseColors.TealInk,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            maxLines = 1
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountProfileCard(
    account: MuseAccount,
    isWarmInRam: Boolean,
    hasSavedCookie: Boolean,
    maxOpens: Int,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onReset: () -> Unit,
    onDelete: () -> Unit,
    onApprovalAction: (Int, Boolean) -> Unit,
    onSyncQuota: () -> Unit,
    onImportSession: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val usageRatio = (account.openCount.toFloat() / maxOpens.coerceAtLeast(1)).coerceIn(0.06f, 1f)

    BentoCard(
        onClick = onOpen,
        shape = RoundedCornerShape(18.dp),
        containerColor = MuseColors.SurfaceWhite,
        borderColor = if (isWarmInRam) account.accentColor else MuseColors.BorderSubtle,
        borderWidth = if (isWarmInRam) 1.5.dp else 1.dp,
        shadowElevation = 0.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 15.dp, end = 6.dp, top = 14.dp, bottom = 10.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(contentAlignment = Alignment.TopEnd) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(account.accentColor.copy(alpha = 0.16f))
                            .border(
                                width = 1.5.dp,
                                color = account.accentColor.copy(alpha = 0.55f),
                                shape = RoundedCornerShape(16.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = account.initials,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                            color = account.accentColor
                        )
                    }
                    if (isWarmInRam) {
                        Box(
                            modifier = Modifier
                                .size(13.dp)
                                .clip(CircleShape)
                                .background(MuseColors.SurfaceWhite)
                                .padding(2.dp)
                                .clip(CircleShape)
                                .background(MuseColors.Teal)
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = account.label,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold
                        ),
                        color = MuseColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    account.detectedName?.takeIf { it.isNotBlank() }?.let { detected ->
                        Text(
                            text = "Terdeteksi: $detected",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = MuseColors.TealInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        StatusBadge(status = account.status)

                        if (account.unreadCount > 0) {
                            CompactTagPill(
                                text = "✉ ${account.unreadCount} pesan",
                                bg = MuseColors.PinkBg,
                                fg = MuseColors.PinkDeep
                            )
                        }

                        if (account.pendingApprovalsCount > 0) {
                            CompactTagPill(
                                text = "${account.pendingApprovalsCount} approval",
                                bg = MuseColors.YellowBg,
                                fg = MuseColors.YellowInk
                            )
                        }

                        VmStatePill(
                            vmState = account.vmState,
                            sessionExpired = account.sessionExpired
                        )

                        if (hasSavedCookie) {
                            CompactTagPill(
                                text = "Cookie Tersimpan",
                                bg = MuseColors.LavenderBg,
                                fg = MuseColors.LavenderDeep
                            )
                        }

                        if (isWarmInRam) {
                            CompactTagPill(
                                text = "RAM Aktif",
                                bg = MuseColors.TealSoft,
                                fg = MuseColors.TealInk
                            )
                        }
                    }
                }

                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "Opsi akun ${account.label}",
                            tint = MuseColors.TextSecondary
                        )
                    }

                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        containerColor = MuseColors.SurfaceWhite
                    ) {
                        DropdownMenuItem(
                            text = { Text("Ubah Nama", color = MuseColors.Ink) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = null,
                                    tint = MuseColors.TextSecondary
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onRename()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Perbarui Kuota", color = MuseColors.TealInk) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = MuseColors.TealInk
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onSyncQuota()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Impor Sesi Terenkripsi", color = MuseColors.LavenderDeep) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = null,
                                    tint = MuseColors.LavenderDeep
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onImportSession()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Reset Sesi", color = MuseColors.OrangeInk) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = MuseColors.OrangeInk
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onReset()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Hapus Akun", color = MuseColors.DangerRed) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    tint = MuseColors.DangerRed
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            }
                        )
                    }
                }
            }

            account.usageQuota?.let { quota ->
                AccountUsageQuotaSection(
                    quota = quota,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 8.dp)
                )
            }

            account.serviceBadges?.let { badges ->
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (badges.whatsappConnected) CompactTagPill("WhatsApp tersambung", MuseColors.TealSoft, MuseColors.TealInk)
                    if (badges.connectorsConnectedCount >= 0) CompactTagPill("Connector ${badges.connectorsConnectedCount}", MuseColors.LavenderBg, MuseColors.LavenderDeep)
                    if (badges.walletMethodsCount >= 0) CompactTagPill("Bayar ${badges.walletMethodsCount}", MuseColors.YellowBg, MuseColors.YellowInk)
                    if (badges.secureStoreCount >= 0) CompactTagPill("Password ${badges.secureStoreCount}", MuseColors.PinkBg, MuseColors.PinkDeep)
                    if (badges.devicesCount >= 0) CompactTagPill("Perangkat ${badges.devicesCount}", MuseColors.TealSoft, MuseColors.TealInk)
                }
                if (badges.otherDevicesText.isNotBlank()) {
                    Text(
                        text = badges.otherDevicesText,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp),
                        color = MuseColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 14.dp).padding(bottom = 8.dp)
                    )
                }
            }

            if (account.pendingApprovals.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Approval Center",
                        style = MaterialTheme.typography.labelLarge,
                        color = MuseColors.YellowInk
                    )
                    account.pendingApprovals.take(3).forEach { item ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MuseColors.YellowBg,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(item.title, style = MaterialTheme.typography.labelMedium, color = MuseColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(item.summary, style = MaterialTheme.typography.bodySmall.copy(fontSize = 10.sp), color = MuseColors.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TextButton(onClick = { onApprovalAction(item.index, true) }) { Text("Setujui", color = MuseColors.TealInk) }
                                    TextButton(onClick = { onApprovalAction(item.index, false) }) { Text("Tolak", color = MuseColors.DangerRed) }
                                }
                            }
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MuseColors.CanvasBg.copy(alpha = 0.65f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "${account.openCount}x dibuka",
                                style = MaterialTheme.typography.labelMedium,
                                color = MuseColors.Ink,
                                maxLines = 1
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Schedule,
                                    contentDescription = null,
                                    tint = MuseColors.TextMuted,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = formatCompactDuration(account.totalSessionSeconds),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MuseColors.TextSecondary,
                                    maxLines = 1
                                )
                            }
                        }

                        Text(
                            text = if (account.usageQuota == null) {
                                "muse.ai • ${account.lastOpenedText} • Buka akun utk auto-sync"
                            } else {
                                "muse.ai • ${account.lastOpenedText}"
                            },
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = MuseColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Surface(
                        onClick = onOpen,
                        shape = CircleShape,
                        color = if (isWarmInRam) MuseColors.Yellow else MuseColors.Teal,
                        border = if (isWarmInRam) BorderStroke(1.5.dp, MuseColors.Ink) else null
                    ) {
                        Row(
                            modifier = Modifier
                                .height(36.dp)
                                .padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = "Buka",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (isWarmInRam) MuseColors.Ink else Color.White,
                                maxLines = 1
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = "Buka ${account.label}",
                                tint = if (isWarmInRam) MuseColors.Ink else Color.White,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(MuseColors.SurfaceSand)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(if (account.openCount > 0) usageRatio else 0f)
                        .fillMaxHeight()
                        .background(account.accentColor)
                )
            }
        }
    }
}

@Composable
private fun AccountUsageQuotaSection(
    quota: MuseUsageQuota,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MuseColors.TealBg.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MuseColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Kuota Token",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.ExtraBold),
                        color = MuseColors.TealInk
                    )
                    if (quota.planName.isNotEmpty()) {
                        CompactTagPill(
                            text = quota.planName,
                            bg = MuseColors.YellowSoft,
                            fg = MuseColors.YellowInk
                        )
                    }
                }
                if (quota.syncedAtText.isNotEmpty()) {
                    Text(
                        text = "Sync ${quota.syncedAtText}",
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                        color = MuseColors.TextMuted,
                        maxLines = 1
                    )
                }
            }

            quota.weeklyUsedPercent?.let { weeklyPct ->
                val barColor = when {
                    weeklyPct >= 90 -> MuseColors.DangerRed
                    weeklyPct >= 70 -> MuseColors.Yellow
                    else -> MuseColors.Teal
                }
                val rightLabel = buildString {
                    append("$weeklyPct% used")
                    if (quota.weeklyResetText.isNotEmpty()) {
                        append(" • Reset ${quota.weeklyResetText}")
                    }
                }
                QuotaBarRow(
                    title = "Weekly",
                    valueText = rightLabel,
                    percent = weeklyPct,
                    barColor = barColor
                )
            }

            if (quota.additionalUsedPercent != null || quota.additionalLeftText.isNotEmpty()) {
                val extraPct = quota.additionalUsedPercent ?: 0
                val rightLabel = buildString {
                    if (quota.additionalUsedPercent != null) {
                        append("${quota.additionalUsedPercent}% used")
                    }
                    if (quota.additionalLeftText.isNotEmpty()) {
                        if (isNotEmpty()) append(" • ")
                        append(quota.additionalLeftText)
                    }
                }
                val title = if (quota.additionalPermanent) "Additional • Permanen" else "Additional"
                QuotaBarRow(
                    title = title,
                    valueText = rightLabel,
                    percent = extraPct,
                    barColor = MuseColors.LavenderDeep
                )
            }
        }
    }
}

@Composable
private fun QuotaBarRow(
    title: String,
    valueText: String,
    percent: Int,
    barColor: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                color = MuseColors.Ink,
                maxLines = 1
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                color = MuseColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape)
                .background(MuseColors.SurfaceWhite)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth((percent.coerceIn(0, 100) / 100f).coerceAtLeast(if (percent > 0) 0.03f else 0f))
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(barColor)
            )
        }
    }
}

@Composable
private fun StatusBadge(status: AccountStatus) {
    val (bg, fg, dot) = when (status) {
        AccountStatus.ACTIVE -> Triple(MuseColors.TealBg, MuseColors.TealInk, MuseColors.Teal)
        AccountStatus.NEW -> Triple(MuseColors.YellowBg, MuseColors.YellowInk, MuseColors.Yellow)
    }
    Surface(
        shape = CircleShape,
        color = bg
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dot)
            )
            Text(
                text = status.label,
                style = MaterialTheme.typography.labelMedium,
                color = fg,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun VmStatePill(
    vmState: String?,
    sessionExpired: Boolean
) {
    if (sessionExpired) {
        Surface(shape = CircleShape, color = MuseColors.DangerRed.copy(alpha = 0.14f)) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MuseColors.DangerRed)
                )
                Text(
                    text = "Sesi Kedaluwarsa",
                    style = MaterialTheme.typography.labelMedium,
                    color = MuseColors.DangerInk,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        return
    }

    val state = vmState?.trim()?.lowercase().orEmpty()
    if (state.isEmpty()) return

    val (bg, fg, dot) = when (state) {
        "live", "running", "active" -> Triple(MuseColors.TealBg, MuseColors.TealInk, MuseColors.Teal)
        "sleeping", "sleep", "idle", "paused" -> Triple(MuseColors.SurfaceSand, MuseColors.Ink, MuseColors.TextMuted)
        "error", "failed", "dead" -> Triple(MuseColors.DangerRed.copy(alpha = 0.14f), MuseColors.DangerInk, MuseColors.DangerRed)
        else -> Triple(MuseColors.YellowBg, MuseColors.YellowInk, MuseColors.Yellow)
    }

    Surface(shape = CircleShape, color = bg) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dot)
            )
            Text(
                text = "VM $state",
                style = MaterialTheme.typography.labelMedium,
                color = fg,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun CompactTagPill(
    text: String,
    bg: Color,
    fg: Color
) {
    Surface(
        shape = CircleShape,
        color = bg
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun EmptyAccountsCard(
    isFiltered: Boolean,
    onAddClick: () -> Unit
) {
    BentoCard(
        modifier = Modifier.fillMaxWidth(),
        containerColor = MuseColors.SurfaceWhite,
        borderColor = MuseColors.BorderSubtle,
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = if (isFiltered) "Tidak ada profil pada filter ini" else "Belum ada akun Muse AI",
                style = MaterialTheme.typography.titleMedium,
                color = MuseColors.Ink,
                textAlign = TextAlign.Center
            )
            Text(
                text = if (isFiltered) {
                    "Coba pilih filter Semua atau tambahkan profil baru."
                } else {
                    "Tambahkan profil pertama untuk mulai login ke muse.ai dengan sesi terisolasi."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MuseColors.TextSecondary,
                textAlign = TextAlign.Center
            )
            if (!isFiltered) {
                Spacer(modifier = Modifier.height(6.dp))
                TextButton(onClick = onAddClick) {
                    Text(
                        text = "+ Tambah Profil Pertama",
                        color = MuseColors.Teal,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun RenameAccountDialog(
    account: MuseAccount,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by remember(account.id) { mutableStateOf(account.label) }
    val trimmed = text.trim()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MuseColors.SurfaceWhite,
        title = {
            Text(
                text = "Ubah Nama Profil",
                style = MaterialTheme.typography.titleMedium,
                color = MuseColors.Ink
            )
        },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { if (it.length <= 32) text = it },
                singleLine = true,
                label = { Text("Label Akun") },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MuseColors.Teal,
                    unfocusedBorderColor = MuseColors.BorderStrong,
                    focusedTextColor = MuseColors.Ink,
                    unfocusedTextColor = MuseColors.Ink,
                    focusedLabelColor = MuseColors.Teal,
                    unfocusedLabelColor = MuseColors.TextSecondary,
                    cursorColor = MuseColors.Teal
                ),
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(trimmed) },
                enabled = trimmed.isNotEmpty()
            ) {
                Text("Simpan", color = MuseColors.Teal, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Batal", color = MuseColors.TextSecondary)
            }
        }
    )
}

@Composable
private fun ConfirmActionDialog(
    title: String,
    message: String,
    confirmLabel: String,
    isDestructive: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MuseColors.SurfaceWhite,
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MuseColors.Ink
            )
        },
        text = {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MuseColors.TextSecondary
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = confirmLabel,
                    color = if (isDestructive) MuseColors.DangerRed else MuseColors.Teal,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Batal", color = MuseColors.TextSecondary)
            }
        }
    )
}

internal fun formatCompactDuration(totalSeconds: Long): String {
    if (totalSeconds <= 0L) return "0m"
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return when {
        hours > 0L -> "${hours}j ${minutes}m"
        minutes > 0L -> "${minutes}m"
        else -> "${seconds}d"
    }
}

internal fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        else -> String.format(Locale.US, "%.0f KB", kb)
    }
}

/**
 * Room default untuk tombol Grup di navbar: grup pertama yang anggotanya valid,
 * atau room console berisi semua akun bila belum ada grup.
 */
private fun defaultRoomForNav(
    accounts: List<MuseAccount>,
    groups: List<WorkspaceGroup>
): GroupRoom? {
    if (accounts.isEmpty()) return null
    val accountIds = accounts.map { it.id }.toSet()
    groups.firstOrNull { group -> group.memberIds.count { it in accountIds } >= 2 }?.let { group ->
        return GroupRoom(id = group.id, name = group.name, memberIds = group.memberIds.filter { it in accountIds })
    }
    return GroupRoom(
        id = "console",
        name = "UTI Bridge • Console",
        memberIds = accounts.map { it.id }
    )
}
