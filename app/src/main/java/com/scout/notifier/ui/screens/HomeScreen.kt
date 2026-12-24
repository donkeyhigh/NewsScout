package com.scout.notifier.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.scout.notifier.BuildConfig
import com.scout.notifier.R
import com.scout.notifier.data.db.AlertWithWatcher
import com.scout.notifier.data.db.WatcherEntity
import com.scout.notifier.data.model.ConfidenceLevel
import com.scout.notifier.data.model.FeedbackTag
import com.scout.notifier.data.model.SearchType
import com.scout.notifier.data.model.WatcherMode
import com.scout.notifier.ui.FindingsFilter
import com.scout.notifier.ui.HomeSection
import com.scout.notifier.ui.ScoutViewModel
import com.scout.notifier.ui.WatchFilter
import com.scout.notifier.ui.components.ApiKeyOnboardingDialog
import com.scout.notifier.ui.components.SpotlightDock
import com.scout.notifier.ui.theme.ScoutAmber
import com.scout.notifier.ui.theme.ScoutAmberContainer
import com.scout.notifier.ui.theme.ScoutBackground
import com.scout.notifier.ui.theme.ScoutBorder
import com.scout.notifier.ui.theme.ScoutBorderActive
import com.scout.notifier.ui.theme.ScoutCoral
import com.scout.notifier.ui.theme.ScoutCoralContainer
import com.scout.notifier.ui.theme.ScoutCyan
import com.scout.notifier.ui.theme.ScoutCyanBright
import com.scout.notifier.ui.theme.ScoutCyanContainer
import com.scout.notifier.ui.theme.ScoutGreen
import com.scout.notifier.ui.theme.ScoutGreenContainer
import com.scout.notifier.ui.theme.ScoutOnCyan
import com.scout.notifier.ui.theme.ScoutSurface
import com.scout.notifier.ui.theme.ScoutSurfaceElevated
import com.scout.notifier.ui.theme.ScoutSurfaceSubtle
import com.scout.notifier.ui.theme.ScoutTextMuted
import com.scout.notifier.ui.theme.ScoutTextPrimary
import com.scout.notifier.ui.theme.ScoutTextSecondary
import com.scout.notifier.ui.util.UiFormatters

@Composable
fun HomeScreen(
    viewModel: ScoutViewModel,
    snackbarHostState: SnackbarHostState,
    onOpenWatcherDetail: (Long) -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val section by viewModel.homeSection.collectAsState()
    val findingsFilter by viewModel.findingsFilter.collectAsState()
    val watchFilter by viewModel.watchFilter.collectAsState()

    val inboxAlerts by viewModel.inboxAlerts.collectAsState()
    val archivedAlerts by viewModel.archivedAlerts.collectAsState()
    val unreadCount by viewModel.unreadCount.collectAsState()
    val allWatchers by viewModel.allWatchers.collectAsState()
    val spotlightState by viewModel.spotlight.collectAsState()
    val apiKeyOnboarding by viewModel.apiKeyOnboarding.collectAsState()
    val appUpdate by viewModel.appUpdate.collectAsState()

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.startVoiceConversation()
        }
    }

    val requestAndStartVoice: () -> Unit = {
        val hasMic = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasMic) {
            viewModel.startVoiceConversation()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val activeWatchCount = remember(allWatchers) { allWatchers.count { it.isActive } }
    var pendingDeleteWatcher by remember { mutableStateOf<WatcherEntity?>(null) }

    val filteredWatchers = remember(allWatchers, watchFilter) {
        when (watchFilter) {
            WatchFilter.ALL -> allWatchers
            WatchFilter.ACTIVE -> allWatchers.filter { it.isActive }
            WatchFilter.NEWS -> allWatchers.filter { it.searchType == SearchType.NEWS }
            WatchFilter.MARKETPLACE -> allWatchers.filter { it.searchType == SearchType.MARKETPLACE }
            WatchFilter.PAUSED -> allWatchers.filter { !it.isActive }
        }
    }

    val displayedAlerts = if (findingsFilter == FindingsFilter.INBOX) inboxAlerts else archivedAlerts

    Scaffold(
        containerColor = ScoutBackground,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        },
        topBar = {
            HomeHeader(
                section = section,
                unreadCount = unreadCount,
                activeWatchCount = activeWatchCount,
                totalWatchCount = allWatchers.size,
                hasApiKey = settings.hasApiKey,
                onSectionSelected = viewModel::setHomeSection,
                onMarkAllRead = viewModel::markAllAlertsRead,
                onOpenApiKeySetup = viewModel::openApiKeyOnboardingDialog,
                onOpenSettings = onOpenSettings
            )
        },
        bottomBar = {
            SpotlightDock(
                state = spotlightState,
                currentSection = section,
                activeWatchCount = activeWatchCount,
                unreadFindingsCount = unreadCount,
                onInputChanged = viewModel::updateSpotlightInput,
                onSendTurn = viewModel::sendSpotlightMessage,
                onSaveDone = { viewModel.compileAndSaveSpotlightWatcher() },
                onDismissSession = viewModel::dismissSpotlightSession,
                onTogglePresetDaily = viewModel::toggleSpotlightPresetDaily,
                onTogglePresetConfirmedOnly = viewModel::toggleSpotlightPresetConfirmedOnly,
                onApplySuggestion = viewModel::applyPromptSuggestion,
                onStartVoiceConversation = requestAndStartVoice,
                onToggleSectionFooter = {
                    viewModel.setHomeSection(
                        if (section == HomeSection.FINDINGS) HomeSection.WATCHES else HomeSection.FINDINGS
                    )
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
                bottom = 28.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // One-tap in-app update banner when a newer GitHub Release is available
            appUpdate.availableUpdate?.let { release ->
                item(key = "banner_app_update") {
                    val noteSummary = remember(release.releaseNotes) {
                        release.releaseNotes
                            .lineSequence()
                            .map { it.trim().removePrefix("-").removePrefix("*").removePrefix("#").trim() }
                            .firstOrNull { it.isNotEmpty() && !it.startsWith("[build:", ignoreCase = true) }
                            ?: "Tap Update to download & install seamlessly in-place."
                    }
                    StatusBannerCard(
                        icon = {
                            Icon(
                                imageVector = Icons.Rounded.SystemUpdate,
                                contentDescription = null,
                                tint = ScoutGreen,
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        title = when {
                            appUpdate.isDownloading -> "Downloading Scout v${release.versionName} (${appUpdate.downloadProgress}%)"
                            appUpdate.awaitingInstallPermission -> "Allow install permission for v${release.versionName}"
                            else -> "Update available: Scout v${release.versionName}"
                        },
                        subtitle = if (appUpdate.isDownloading) {
                            "Installer opens automatically when download finishes..."
                        } else {
                            noteSummary
                        },
                        actionLabel = when {
                            appUpdate.isDownloading -> "${appUpdate.downloadProgress}%"
                            !appUpdate.downloadedApkPath.isNullOrBlank() -> "Install"
                            else -> "Update"
                        },
                        containerColor = ScoutGreenContainer,
                        borderColor = ScoutGreen.copy(alpha = 0.5f),
                        onAction = {
                            if (!appUpdate.isDownloading) {
                                viewModel.downloadAndInstallAppUpdate()
                            }
                        }
                    )
                }
            }

            // Setup banner if Gemini API key is missing
            if (!settings.hasApiKey) {
                item(key = "banner_missing_key") {
                    StatusBannerCard(
                        icon = {
                            Icon(
                                imageVector = Icons.Rounded.Key,
                                contentDescription = null,
                                tint = ScoutAmber,
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        title = "Gemini API key required",
                        subtitle = "Connect via Google AI Studio (auto-imports when you copy & return) or see manual setup.",
                        actionLabel = "Connect",
                        containerColor = ScoutAmberContainer,
                        borderColor = ScoutAmber.copy(alpha = 0.45f),
                        onAction = viewModel::openApiKeyOnboardingDialog
                    )
                }
            }

            // Global pause banner
            if (settings.globalPause) {
                item(key = "banner_global_pause") {
                    StatusBannerCard(
                        icon = {
                            Icon(
                                imageVector = Icons.Rounded.PauseCircleOutline,
                                contentDescription = null,
                                tint = ScoutCyanBright,
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        title = "Background scouting is paused",
                        subtitle = "Periodic checks are suspended until you resume.",
                        actionLabel = "Resume",
                        containerColor = ScoutCyanContainer,
                        borderColor = ScoutBorderActive,
                        onAction = { viewModel.setGlobalPause(false) }
                    )
                }
            }

            if (section == HomeSection.FINDINGS) {
                item(key = "findings_filter_row") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterPill(
                                label = if (inboxAlerts.isEmpty()) "Inbox" else "Inbox (${inboxAlerts.size})",
                                selected = findingsFilter == FindingsFilter.INBOX,
                                onClick = { viewModel.setFindingsFilter(FindingsFilter.INBOX) }
                            )
                            FilterPill(
                                label = if (archivedAlerts.isEmpty()) "Archived" else "Archived (${archivedAlerts.size})",
                                selected = findingsFilter == FindingsFilter.ARCHIVED,
                                onClick = { viewModel.setFindingsFilter(FindingsFilter.ARCHIVED) }
                            )
                        }

                        if (findingsFilter == FindingsFilter.INBOX && unreadCount > 0) {
                            TextButton(
                                onClick = viewModel::markAllAlertsRead,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DoneAll,
                                    contentDescription = null,
                                    tint = ScoutCyan,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Mark read",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = ScoutCyan
                                )
                            }
                        }
                    }
                }

                if (displayedAlerts.isEmpty()) {
                    item(key = "empty_findings") {
                        EmptyFindingsCard(
                            isArchivedTab = findingsFilter == FindingsFilter.ARCHIVED,
                            activeWatchCount = activeWatchCount,
                            onSelectExample = viewModel::applyPromptSuggestion,
                            onViewWatches = { viewModel.setHomeSection(HomeSection.WATCHES) }
                        )
                    }
                } else {
                    items(
                        items = displayedAlerts,
                        key = { "alert_${it.alert.id}" }
                    ) { item ->
                        FindingCard(
                            item = item,
                            onCardTap = {
                                if (!item.alert.isRead) {
                                    viewModel.markAlertRead(item.alert.id)
                                }
                                onOpenWatcherDetail(item.alert.watcherId)
                            },
                            onOpenSource = {
                                viewModel.markAlertRead(item.alert.id)
                                UiFormatters.openExternalUrl(context, item.alert.sourceUrl)
                            },
                            onToggleArchive = {
                                viewModel.setAlertArchived(item.alert.id, !item.alert.isArchived)
                            },
                            onFeedbackNotThis = {
                                viewModel.submitAlertFeedback(item.alert.id, FeedbackTag.NOT_THIS)
                            },
                            onFeedbackTooEarly = {
                                viewModel.submitAlertFeedback(item.alert.id, FeedbackTag.TOO_EARLY)
                            }
                        )
                    }
                }
            } else {
                item(key = "watches_filter_row") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterPill(
                            label = "All (${allWatchers.size})",
                            selected = watchFilter == WatchFilter.ALL,
                            onClick = { viewModel.setWatchFilter(WatchFilter.ALL) }
                        )
                        FilterPill(
                            label = "Active ($activeWatchCount)",
                            selected = watchFilter == WatchFilter.ACTIVE,
                            onClick = { viewModel.setWatchFilter(WatchFilter.ACTIVE) }
                        )
                        FilterPill(
                            label = "News",
                            selected = watchFilter == WatchFilter.NEWS,
                            onClick = { viewModel.setWatchFilter(WatchFilter.NEWS) }
                        )
                        FilterPill(
                            label = "Marketplace",
                            selected = watchFilter == WatchFilter.MARKETPLACE,
                            onClick = { viewModel.setWatchFilter(WatchFilter.MARKETPLACE) }
                        )
                        FilterPill(
                            label = "Paused",
                            selected = watchFilter == WatchFilter.PAUSED,
                            onClick = { viewModel.setWatchFilter(WatchFilter.PAUSED) }
                        )
                    }
                }

                if (filteredWatchers.isEmpty()) {
                    item(key = "empty_watches") {
                        EmptyWatchesCard(
                            hasAnyWatchers = allWatchers.isNotEmpty(),
                            onResetFilter = { viewModel.setWatchFilter(WatchFilter.ALL) },
                            onSelectExample = viewModel::applyPromptSuggestion
                        )
                    }
                } else {
                    items(
                        items = filteredWatchers,
                        key = { "watcher_${it.id}" }
                    ) { watcher ->
                        WatcherCard(
                            watcher = watcher,
                            onClick = { onOpenWatcherDetail(watcher.id) },
                            onToggleActive = { active ->
                                viewModel.setWatcherActive(watcher.id, active)
                            },
                            onDeleteClick = { pendingDeleteWatcher = watcher }
                        )
                    }
                }
            }
        }
    }

    pendingDeleteWatcher?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteWatcher = null },
            containerColor = ScoutSurfaceElevated,
            titleContentColor = ScoutTextPrimary,
            textContentColor = ScoutTextSecondary,
            title = { Text("Delete watch?") },
            text = {
                Text("Stop monitoring \"${target.title}\" and remove its findings and check history?")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteWatcher(target.id)
                        pendingDeleteWatcher = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ScoutCoral,
                        contentColor = ScoutOnCyan
                    )
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteWatcher = null }) {
                    Text("Cancel", color = ScoutTextSecondary)
                }
            }
        )
    }

    if (apiKeyOnboarding.isDialogOpen) {
        ApiKeyOnboardingDialog(
            viewModel = viewModel,
            hasApiKey = settings.hasApiKey,
            onboardingState = apiKeyOnboarding,
            onDismiss = viewModel::closeApiKeyOnboardingDialog
        )
    }
}

@Composable
private fun HomeHeader(
    section: HomeSection,
    unreadCount: Int,
    activeWatchCount: Int,
    totalWatchCount: Int,
    hasApiKey: Boolean,
    onSectionSelected: (HomeSection) -> Unit,
    onMarkAllRead: () -> Unit,
    onOpenApiKeySetup: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(ScoutBackground)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painter = painterResource(id = R.drawable.img_brand_lighthouse),
                    contentDescription = "Scout Lighthouse Logo",
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(11.dp))
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "SCOUT v${BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.labelSmall,
                            color = ScoutCyan,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (section == HomeSection.FINDINGS) " • SILENT NOTIFIER" else " • MONITORING",
                            style = MaterialTheme.typography.labelSmall,
                            color = ScoutTextMuted
                        )
                    }
                    Text(
                        text = if (section == HomeSection.FINDINGS) "Updates & Findings" else "Active Watches",
                        style = MaterialTheme.typography.headlineSmall,
                        color = ScoutTextPrimary
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                // Always-visible API Key shortcut pill right in the top bar
                Surface(
                    onClick = onOpenApiKeySetup,
                    shape = RoundedCornerShape(14.dp),
                    color = if (hasApiKey) ScoutSurfaceElevated else ScoutAmberContainer,
                    border = BorderStroke(
                        1.dp,
                        if (hasApiKey) ScoutBorderActive else ScoutAmber.copy(alpha = 0.55f)
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Key,
                            contentDescription = "Gemini API Key",
                            tint = if (hasApiKey) ScoutGreen else ScoutAmber,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (hasApiKey) "API" else "Connect API",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (hasApiKey) ScoutTextPrimary else ScoutAmber,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Spacer(modifier = Modifier.width(4.dp))

                if (unreadCount > 0) {
                    Surface(
                        onClick = {
                            if (section != HomeSection.FINDINGS) {
                                onSectionSelected(HomeSection.FINDINGS)
                            } else {
                                onMarkAllRead()
                            }
                        },
                        shape = RoundedCornerShape(16.dp),
                        color = ScoutCyanContainer,
                        border = BorderStroke(1.dp, ScoutBorderActive)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(ScoutCyan)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "$unreadCount new",
                                style = MaterialTheme.typography.labelMedium,
                                color = ScoutCyanBright,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(2.dp))
                }

                IconButton(onClick = onOpenSettings) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = "Settings",
                        tint = ScoutTextSecondary
                    )
                }
            }
        }

        // Segmented switch between Updates & Findings and Active Watches
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(ScoutSurface)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            SectionTabButton(
                title = "Updates & Findings",
                badge = if (unreadCount > 0) unreadCount.toString() else null,
                selected = section == HomeSection.FINDINGS,
                onClick = { onSectionSelected(HomeSection.FINDINGS) },
                modifier = Modifier.weight(1f)
            )
            SectionTabButton(
                title = "Active Watches",
                badge = if (totalWatchCount > 0) activeWatchCount.toString() else null,
                selected = section == HomeSection.WATCHES,
                onClick = { onSectionSelected(HomeSection.WATCHES) },
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        HorizontalDivider(color = ScoutBorder.copy(alpha = 0.7f))
    }
}

@Composable
private fun SectionTabButton(
    title: String,
    badge: String?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) ScoutSurfaceElevated else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, ScoutBorderActive) else null
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp, horizontal = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) ScoutTextPrimary else ScoutTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (badge != null) {
                Spacer(modifier = Modifier.width(6.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) ScoutCyanContainer else ScoutSurfaceSubtle
                ) {
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) ScoutCyanBright else ScoutTextMuted,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FindingCard(
    item: AlertWithWatcher,
    onCardTap: () -> Unit,
    onOpenSource: () -> Unit,
    onToggleArchive: () -> Unit,
    onFeedbackNotThis: () -> Unit,
    onFeedbackTooEarly: () -> Unit
) {
    val alert = item.alert
    val isHighlighted = !alert.isRead && !alert.isArchived
    val hasValidUrl = !alert.sourceUrl.isNullOrBlank() &&
        (alert.sourceUrl.startsWith("http://") || alert.sourceUrl.startsWith("https://"))

    Surface(
        onClick = onCardTap,
        shape = RoundedCornerShape(18.dp),
        color = if (isHighlighted) ScoutSurfaceElevated else ScoutSurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (isHighlighted) ScoutBorderActive else ScoutBorder
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
        ) {
            // Cyan editorial highlight beam along the left border for unread findings
            if (isHighlighted) {
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .fillMaxHeight()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(ScoutCyanBright, ScoutCyan, ScoutCyanContainer)
                            )
                        )
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = if (isHighlighted) ScoutCyan else ScoutTextSecondary,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "${item.watcherTitle} • ${alert.title}",
                        style = MaterialTheme.typography.titleMedium,
                        color = ScoutTextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = alert.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ScoutTextSecondary
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Source & timing badge row
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (isHighlighted) ScoutCyanContainer else ScoutSurfaceSubtle
                    ) {
                        Text(
                            text = "${alert.sourceName} • ${UiFormatters.formatRelativeTime(alert.createdAt, "Just now")}",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isHighlighted) ScoutCyanBright else ScoutTextSecondary,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                    }

                    if (alert.confidence == ConfidenceLevel.HIGH) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = ScoutGreenContainer
                        ) {
                            Text(
                                text = "Confirmed",
                                style = MaterialTheme.typography.labelMedium,
                                color = ScoutGreen,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    alert.feedbackTag?.let { tag ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = ScoutCoralContainer
                        ) {
                            Text(
                                text = if (tag == FeedbackTag.TOO_EARLY) "Marked: Too early" else "Marked: Not this",
                                style = MaterialTheme.typography.labelMedium,
                                color = ScoutCoral,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Action buttons row: Open Source, Archive, Not this, Too early
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (hasValidUrl) {
                        CardActionChip(
                            label = "Open Source",
                            icon = {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = ScoutTextPrimary
                                )
                            },
                            emphasized = true,
                            onClick = onOpenSource
                        )
                    }

                    CardActionChip(
                        label = if (alert.isArchived) "Restore" else "Archive",
                        icon = {
                            Icon(
                                imageVector = if (alert.isArchived) Icons.Rounded.Unarchive else Icons.Rounded.Archive,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = ScoutTextSecondary
                            )
                        },
                        onClick = onToggleArchive
                    )

                    if (!alert.isArchived) {
                        CardActionChip(
                            label = "Not this",
                            icon = {
                                Icon(
                                    imageVector = Icons.Rounded.Block,
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp),
                                    tint = ScoutTextMuted
                                )
                            },
                            onClick = onFeedbackNotThis
                        )

                        CardActionChip(
                            label = "Too early",
                            icon = {
                                Icon(
                                    imageVector = Icons.Rounded.Schedule,
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp),
                                    tint = ScoutTextMuted
                                )
                            },
                            onClick = onFeedbackTooEarly
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CardActionChip(
    label: String,
    icon: @Composable () -> Unit,
    emphasized: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (emphasized) ScoutSurfaceSubtle else Color.Transparent,
        border = BorderStroke(
            width = 1.dp,
            color = if (emphasized) ScoutBorderActive else ScoutBorder
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            icon()
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (emphasized) ScoutTextPrimary else ScoutTextSecondary
            )
        }
    }
}

@Composable
private fun WatcherCard(
    watcher: WatcherEntity,
    onClick: () -> Unit,
    onToggleActive: (Boolean) -> Unit,
    onDeleteClick: () -> Unit
) {
    val hasError = !watcher.lastError.isNullOrBlank()
    val isMarketplace = watcher.searchType == SearchType.MARKETPLACE

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = ScoutSurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (hasError) ScoutCoral.copy(alpha = 0.45f) else ScoutBorder
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    WatcherStatusPill(
                        isActive = watcher.isActive,
                        hasError = hasError,
                        isMarketplace = isMarketplace
                    )

                    if (watcher.mode == WatcherMode.ONE_SHOT) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = ScoutSurfaceElevated,
                            border = BorderStroke(1.dp, ScoutBorder)
                        ) {
                            Text(
                                text = "ONE-SHOT",
                                style = MaterialTheme.typography.labelSmall,
                                color = ScoutTextSecondary,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                            )
                        }
                    }

                    if (isMarketplace) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = ScoutSurfaceElevated,
                            border = BorderStroke(1.dp, ScoutBorder)
                        ) {
                            Text(
                                text = "MARKETPLACE",
                                style = MaterialTheme.typography.labelSmall,
                                color = ScoutCyanBright,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = watcher.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = ScoutTextPrimary,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = watcher.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ScoutTextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                if (hasError) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = watcher.lastError.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = ScoutCoral,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = "Last checked: ${UiFormatters.formatRelativeTime(watcher.lastCheckedAt, "Pending")} • Interval: ${UiFormatters.formatFrequencyShort(watcher.checkFrequencyHours)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = ScoutTextMuted
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Switch(
                    checked = watcher.isActive,
                    onCheckedChange = onToggleActive,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = ScoutOnCyan,
                        checkedTrackColor = ScoutCyan,
                        uncheckedThumbColor = ScoutTextSecondary,
                        uncheckedTrackColor = ScoutSurfaceElevated,
                        uncheckedBorderColor = ScoutBorder
                    )
                )

                Spacer(modifier = Modifier.height(22.dp))

                IconButton(
                    onClick = onDeleteClick,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Delete watch",
                        tint = ScoutTextMuted,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun WatcherStatusPill(
    isActive: Boolean,
    hasError: Boolean,
    isMarketplace: Boolean
) {
    val (bg, dot, label) = when {
        hasError -> Triple(ScoutCoralContainer, ScoutCoral, "ISSUE")
        !isActive -> Triple(ScoutSurfaceElevated, ScoutTextMuted, "PAUSED")
        isMarketplace -> Triple(ScoutGreenContainer, ScoutGreen, "ACTIVE")
        else -> Triple(ScoutCyanContainer, ScoutCyan, "ACTIVE")
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = bg
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dot)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = dot
            )
        }
    }
}

@Composable
private fun FilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (selected) ScoutCyanContainer else ScoutSurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) ScoutBorderActive else ScoutBorder
        )
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) ScoutCyanBright else ScoutTextSecondary,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun StatusBannerCard(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String,
    actionLabel: String,
    containerColor: Color,
    borderColor: Color,
    onAction: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            icon()
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = ScoutTextPrimary
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = ScoutTextSecondary
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = onAction,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ScoutCyan,
                    contentColor = ScoutOnCyan
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(actionLabel, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun EmptyFindingsCard(
    isArchivedTab: Boolean,
    activeWatchCount: Int,
    onSelectExample: (String) -> Unit,
    onViewWatches: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = ScoutSurface,
        border = BorderStroke(1.dp, ScoutBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(id = R.drawable.img_brand_lighthouse),
                contentDescription = null,
                modifier = Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(16.dp))
            )
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = if (isArchivedTab) {
                    "No archived findings yet"
                } else if (activeWatchCount > 0) {
                    "All quiet on the horizon"
                } else {
                    "Silence by default. Zero noise."
                },
                style = MaterialTheme.typography.titleMedium,
                color = ScoutTextPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (isArchivedTab) {
                    "Archived updates and dismissed items will appear here."
                } else if (activeWatchCount > 0) {
                    "Scout is monitoring $activeWatchCount active ${if (activeWatchCount == 1) "watch" else "watches"} in the background and will only alert you when genuine updates appear."
                } else {
                    "Tell Scout what to track in the bar below — confirmed news, software releases, or marketplace deals."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = ScoutTextSecondary
            )

            if (!isArchivedTab) {
                Spacer(modifier = Modifier.height(16.dp))
                if (activeWatchCount > 0) {
                    TextButton(onClick = onViewWatches) {
                        Text("View Active Watches →", color = ScoutCyan)
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ExamplePromptRow(
                            text = "New Resident Evil live-action movie officially confirmed",
                            onClick = {
                                onSelectExample("Notify me when a new Resident Evil live-action movie is officially confirmed in production")
                            }
                        )
                        ExamplePromptRow(
                            text = "Audiobookshelf or Valheim dedicated server major release",
                            onClick = {
                                onSelectExample("Watch for new stable releases of Audiobookshelf server")
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyWatchesCard(
    hasAnyWatchers: Boolean,
    onResetFilter: () -> Unit,
    onSelectExample: (String) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = ScoutSurface,
        border = BorderStroke(1.dp, ScoutBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            horizontalAlignment = Alignment.Start
        ) {
            Text(
                text = if (hasAnyWatchers) "No watches match this filter" else "No active watches yet",
                style = MaterialTheme.typography.titleMedium,
                color = ScoutTextPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (hasAnyWatchers) {
                    "Switch back to All to inspect every configured watch."
                } else {
                    "Type any topic or paste a marketplace URL below. You can refine details with Scout or tap Save immediately."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = ScoutTextSecondary
            )
            Spacer(modifier = Modifier.height(14.dp))
            if (hasAnyWatchers) {
                TextButton(onClick = onResetFilter) {
                    Text("Show all watches", color = ScoutCyan)
                }
            } else {
                ExamplePromptRow(
                    text = "Try: \"Official GTA 6 PC release date announcement\"",
                    onClick = {
                        onSelectExample("Notify me when Rockstar officially announces a PC release date for GTA 6")
                    }
                )
            }
        }
    }
}

@Composable
private fun ExamplePromptRow(
    text: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = ScoutSurfaceSubtle,
        border = BorderStroke(1.dp, ScoutBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = ScoutCyan,
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = ScoutTextPrimary
            )
        }
    }
}
