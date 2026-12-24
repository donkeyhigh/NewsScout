package com.scout.notifier.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.scout.notifier.data.db.AlertEntity
import com.scout.notifier.data.db.CheckLogEntity
import com.scout.notifier.data.db.WatcherEntity
import com.scout.notifier.data.model.ChatMessage
import com.scout.notifier.data.model.NoiseThreshold
import com.scout.notifier.data.model.SearchType
import com.scout.notifier.data.model.WatcherMode
import com.scout.notifier.data.prefs.AppSettings
import com.scout.notifier.rss.ScoutRssManager
import com.scout.notifier.ui.ScoutViewModel
import com.scout.notifier.ui.theme.ScoutBackground
import com.scout.notifier.ui.theme.ScoutBorder
import com.scout.notifier.ui.theme.ScoutBorderActive
import com.scout.notifier.ui.theme.ScoutCoral
import com.scout.notifier.ui.theme.ScoutCoralContainer
import com.scout.notifier.ui.theme.ScoutCyan
import com.scout.notifier.ui.theme.ScoutCyanBright
import com.scout.notifier.ui.theme.ScoutCyanContainer
import com.scout.notifier.ui.theme.ScoutGreen
import com.scout.notifier.ui.theme.ScoutInputBackground
import com.scout.notifier.ui.theme.ScoutOnCyan
import com.scout.notifier.ui.theme.ScoutSurface
import com.scout.notifier.ui.theme.ScoutSurfaceElevated
import com.scout.notifier.ui.theme.ScoutSurfaceSubtle
import com.scout.notifier.ui.theme.ScoutTextMuted
import com.scout.notifier.ui.theme.ScoutTextPrimary
import com.scout.notifier.ui.theme.ScoutTextSecondary
import com.scout.notifier.ui.util.UiFormatters
import kotlin.math.abs

private val FREQUENCY_OPTIONS = listOf(
    1 to "Every hour",
    2 to "Every 2 hours",
    6 to "Every 6 hours",
    12 to "Every 12 hours",
    24 to "Daily (24h)",
    168 to "Weekly"
)

@Composable
fun WatcherDetailScreen(
    watcherId: Long,
    viewModel: ScoutViewModel,
    snackbarHostState: SnackbarHostState,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val watcherFlow = remember(watcherId) { viewModel.observeWatcher(watcherId) }
    val logsFlow = remember(watcherId) { viewModel.observeWatcherLogs(watcherId) }
    val alertsFlow = remember(watcherId) { viewModel.observeWatcherAlerts(watcherId) }

    val watcher by watcherFlow.collectAsState(initial = null)
    val checkLogs by logsFlow.collectAsState(initial = emptyList())
    val watcherAlerts by alertsFlow.collectAsState(initial = emptyList())
    val settings by viewModel.settings.collectAsState()
    val checkingIds by viewModel.checkingWatcherIds.collectAsState()
    val refiningIds by viewModel.refiningWatcherIds.collectAsState()

    val isCheckingNow = watcherId in checkingIds
    val isRefining = watcherId in refiningIds

    var commandDraft by rememberSaveable { mutableStateOf("") }
    var showTranscript by rememberSaveable { mutableStateOf(false) }
    var showEditDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.startVoiceConversation()
        }
    }

    val currentWatcher = watcher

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
            DetailTopBar(
                isCheckingNow = isCheckingNow,
                canCheck = currentWatcher != null,
                onBack = onNavigateBack,
                onCheckNow = { viewModel.checkWatcherNow(watcherId) }
            )
        },
        bottomBar = {
            if (currentWatcher != null) {
                DetailCommandDock(
                    watcher = currentWatcher,
                    commandDraft = commandDraft,
                    isRefining = isRefining,
                    isCheckingNow = isCheckingNow,
                    onCommandChanged = { commandDraft = it },
                    onSendCommand = {
                        val cmd = commandDraft.trim()
                        if (cmd.isNotEmpty()) {
                            viewModel.refineWatcherWithCommand(currentWatcher, cmd)
                            commandDraft = ""
                        }
                    },
                    onTogglePause = {
                        viewModel.setWatcherActive(currentWatcher.id, !currentWatcher.isActive)
                    },
                    onDeleteClick = { showDeleteConfirm = true },
                    onCheckNow = { viewModel.checkWatcherNow(currentWatcher.id) },
                    onStartVoice = {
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
                )
            }
        }
    ) { innerPadding ->
        if (currentWatcher == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Loading watch details...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ScoutTextSecondary
                )
            }
            return@Scaffold
        }

        val conversation = remember(currentWatcher.conversationJson) {
            viewModel.decodeConversation(currentWatcher.conversationJson)
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
                bottom = 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Watcher Hero Header Card
            item(key = "hero") {
                WatcherHeroSection(
                    watcher = currentWatcher,
                    onRetryCheck = { viewModel.checkWatcherNow(currentWatcher.id) }
                )
            }

            // Configuration Card
            item(key = "configuration") {
                ConfigurationSection(
                    watcher = currentWatcher,
                    onToggleConfirmedOnly = {
                        viewModel.updateWatcherConfirmedOnly(currentWatcher, it)
                    },
                    onToggleOneShot = {
                        viewModel.updateWatcherOneShot(currentWatcher, it)
                    },
                    onSelectFrequency = { hours ->
                        viewModel.updateWatcherFrequency(currentWatcher, hours)
                    },
                    onOpenUrl = { url ->
                        UiFormatters.openExternalUrl(context, url)
                    },
                    onEditCriteria = { showEditDialog = true }
                )
            }

            // RSS Feed Card for Beaky News & External Readers
            item(key = "watcher_rss_feed") {
                WatcherRssExportSection(
                    watcher = currentWatcher,
                    settings = settings,
                    onCopyUrl = { label, url ->
                        UiFormatters.copyToClipboard(context, label, url)
                        viewModel.emitSnackbar("Copied $label — paste into Beaky News")
                    }
                )
            }

            // History & Match Log Card
            item(key = "history_log") {
                HistoryTimelineSection(
                    logs = checkLogs,
                    alerts = watcherAlerts,
                    onOpenSourceUrl = { url ->
                        UiFormatters.openExternalUrl(context, url)
                    }
                )
            }

            // Conversation Transcript Card
            item(key = "transcript") {
                ConversationTranscriptSection(
                    messages = conversation,
                    expanded = showTranscript,
                    onToggleExpanded = { showTranscript = !showTranscript }
                )
            }
        }

        if (showEditDialog) {
            EditWatcherCriteriaDialog(
                watcher = currentWatcher,
                onDismiss = { showEditDialog = false },
                onSave = { title, criteria, targetUrl, searchType ->
                    viewModel.updateWatcherCriteriaAndSource(
                        watcher = currentWatcher,
                        title = title,
                        criteria = criteria,
                        targetUrl = targetUrl,
                        searchType = searchType
                    )
                    showEditDialog = false
                }
            )
        }

        if (showDeleteConfirm) {
            AlertDialog(
                onDismissRequest = { showDeleteConfirm = false },
                containerColor = ScoutSurfaceElevated,
                titleContentColor = ScoutTextPrimary,
                textContentColor = ScoutTextSecondary,
                title = { Text("Delete watch?") },
                text = {
                    Text("Permanently delete \"${currentWatcher.title}\" and all associated findings and check logs?")
                },
                confirmButton = {
                    Button(
                        onClick = {
                            showDeleteConfirm = false
                            viewModel.deleteWatcher(currentWatcher.id) {
                                onNavigateBack()
                            }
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
                    TextButton(onClick = { showDeleteConfirm = false }) {
                        Text("Cancel", color = ScoutTextSecondary)
                    }
                }
            )
        }
    }
}

@Composable
private fun DetailTopBar(
    isCheckingNow: Boolean,
    canCheck: Boolean,
    onBack: () -> Unit,
    onCheckNow: () -> Unit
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
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = ScoutTextPrimary
                    )
                }
                Text(
                    text = "Details & Settings",
                    style = MaterialTheme.typography.headlineSmall,
                    color = ScoutTextPrimary
                )
            }

            Surface(
                onClick = onCheckNow,
                enabled = canCheck && !isCheckingNow,
                shape = RoundedCornerShape(14.dp),
                color = ScoutCyanContainer,
                border = BorderStroke(1.dp, ScoutBorderActive),
                modifier = Modifier.padding(end = 8.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isCheckingNow) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = ScoutCyan
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Checking...",
                            style = MaterialTheme.typography.labelLarge,
                            color = ScoutCyanBright
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = ScoutCyan,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "Check Now",
                            style = MaterialTheme.typography.labelLarge,
                            color = ScoutCyanBright
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = ScoutBorder.copy(alpha = 0.7f))
    }
}

@Composable
private fun WatcherHeroSection(
    watcher: WatcherEntity,
    onRetryCheck: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = ScoutCyanContainer,
                border = BorderStroke(1.dp, ScoutBorderActive),
                modifier = Modifier.size(48.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Radar,
                        contentDescription = null,
                        tint = ScoutCyan,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Watching: ${watcher.title}",
                    style = MaterialTheme.typography.titleMedium,
                    color = ScoutTextPrimary,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(5.dp))

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = ScoutSurface,
                    border = BorderStroke(1.dp, ScoutBorder)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val dotColor = when {
                            !watcher.lastError.isNullOrBlank() -> ScoutCoral
                            watcher.isActive -> ScoutCyan
                            else -> ScoutTextMuted
                        }
                        val statusLabel = when {
                            !watcher.lastError.isNullOrBlank() -> "ISSUE"
                            watcher.isActive -> "ACTIVE"
                            else -> "PAUSED"
                        }
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = dotColor
                        )
                        Text(
                            text = " • Last checked: ${UiFormatters.formatRelativeTime(watcher.lastCheckedAt, "Never")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = ScoutTextSecondary
                        )
                    }
                }
            }
        }

        if (!watcher.lastError.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = ScoutCoralContainer,
                border = BorderStroke(1.dp, ScoutCoral.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = ScoutCoral,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = watcher.lastError,
                        style = MaterialTheme.typography.bodySmall,
                        color = ScoutTextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onRetryCheck) {
                        Text("Retry", color = ScoutCoral)
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfigurationSection(
    watcher: WatcherEntity,
    onToggleConfirmedOnly: (Boolean) -> Unit,
    onToggleOneShot: (Boolean) -> Unit,
    onSelectFrequency: (Int) -> Unit,
    onOpenUrl: (String) -> Unit,
    onEditCriteria: () -> Unit
) {
    var freqMenuExpanded by remember { mutableStateOf(false) }
    val isConfirmedOnly = watcher.noiseThreshold == NoiseThreshold.CONFIRMED_ONLY
    val isOneShot = watcher.mode == WatcherMode.ONE_SHOT

    Column {
        Text(
            text = "CONFIGURATION",
            style = MaterialTheme.typography.labelSmall,
            color = ScoutTextMuted,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
        )

        Surface(
            shape = RoundedCornerShape(18.dp),
            color = ScoutSurface,
            border = BorderStroke(1.dp, ScoutBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column {
                // Row 1: Confirmed updates only
                ConfigSwitchRow(
                    title = "Confirmed updates only",
                    subtitle = "Ignore rumors and speculation; notify only on verified news or exact matches",
                    checked = isConfirmedOnly,
                    onCheckedChange = onToggleConfirmedOnly
                )

                HorizontalDivider(color = ScoutBorder)

                // Row 2: One-shot toggle
                ConfigSwitchRow(
                    title = "Notify once and pause",
                    subtitle = "Stop monitoring automatically after the first confirmed match",
                    checked = isOneShot,
                    onCheckedChange = onToggleOneShot
                )

                HorizontalDivider(color = ScoutBorder)

                // Row 3: Check Frequency selector
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Check frequency",
                            style = MaterialTheme.typography.titleSmall,
                            color = ScoutTextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "How often Scout scans sources",
                            style = MaterialTheme.typography.bodySmall,
                            color = ScoutTextSecondary
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Column(horizontalAlignment = Alignment.End) {
                        Box {
                            Surface(
                                onClick = { freqMenuExpanded = true },
                                shape = RoundedCornerShape(12.dp),
                                color = ScoutSurfaceElevated,
                                border = BorderStroke(1.dp, ScoutBorderActive)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = UiFormatters.formatFrequencyLabel(watcher.checkFrequencyHours),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = ScoutTextPrimary
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Icon(
                                        imageVector = Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = null,
                                        tint = ScoutTextSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }

                            DropdownMenu(
                                expanded = freqMenuExpanded,
                                onDismissRequest = { freqMenuExpanded = false },
                                modifier = Modifier.background(ScoutSurfaceElevated)
                            ) {
                                FREQUENCY_OPTIONS.forEach { (hours, label) ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = label,
                                                color = if (watcher.checkFrequencyHours == hours) ScoutCyan else ScoutTextPrimary
                                            )
                                        },
                                        onClick = {
                                            freqMenuExpanded = false
                                            onSelectFrequency(hours)
                                        }
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "1h • 2h • 6h • 12h • 24h • Weekly",
                            style = MaterialTheme.typography.labelMedium,
                            color = ScoutTextMuted
                        )
                    }
                }

                HorizontalDivider(color = ScoutBorder)

                // Row 4: Search Scope, Criteria & Sources
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Search Scope & Criteria",
                            style = MaterialTheme.typography.titleSmall,
                            color = ScoutTextPrimary
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "#${watcher.searchType}",
                                style = MaterialTheme.typography.labelMedium,
                                color = ScoutCyan
                            )
                            Surface(
                                onClick = onEditCriteria,
                                shape = RoundedCornerShape(8.dp),
                                color = ScoutSurfaceElevated,
                                border = BorderStroke(1.dp, ScoutBorder)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Edit,
                                        contentDescription = "Edit criteria",
                                        tint = ScoutTextSecondary,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "Edit",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = ScoutTextSecondary
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = watcher.criteria,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ScoutTextSecondary
                    )

                    if (!watcher.targetUrl.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onOpenUrl(watcher.targetUrl) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = watcher.targetUrl,
                                style = MaterialTheme.typography.bodySmall,
                                color = ScoutCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = null,
                                tint = ScoutCyan,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfigSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = ScoutTextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = ScoutTextSecondary
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ScoutOnCyan,
                checkedTrackColor = ScoutCyan,
                uncheckedThumbColor = ScoutTextSecondary,
                uncheckedTrackColor = ScoutSurfaceElevated,
                uncheckedBorderColor = ScoutBorder
            )
        )
    }
}

@Composable
private fun HistoryTimelineSection(
    logs: List<CheckLogEntity>,
    alerts: List<AlertEntity>,
    onOpenSourceUrl: (String) -> Unit
) {
    Column {
        Text(
            text = "HISTORY & MATCH LOG",
            style = MaterialTheme.typography.labelSmall,
            color = ScoutTextMuted,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
        )

        Surface(
            shape = RoundedCornerShape(18.dp),
            color = ScoutSurface,
            border = BorderStroke(1.dp, ScoutBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (logs.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp)
                ) {
                    Text(
                        text = "No check runs logged yet. Tap Check Now at the top right to run an immediate scan.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ScoutTextSecondary
                    )
                }
            } else {
                Column {
                    val displayedLogs = logs.take(20)
                    displayedLogs.forEachIndexed { index, log ->
                        val matchedAlert = if (log.hadUpdate) {
                            alerts.minByOrNull { abs(it.createdAt - log.checkedAt) }
                                ?.takeIf { abs(it.createdAt - log.checkedAt) <= 120_000L }
                        } else {
                            null
                        }

                        TimelineLogRow(
                            log = log,
                            matchedAlert = matchedAlert,
                            isLast = index == displayedLogs.lastIndex,
                            onOpenSourceUrl = onOpenSourceUrl
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TimelineLogRow(
    log: CheckLogEntity,
    matchedAlert: AlertEntity?,
    isLast: Boolean,
    onOpenSourceUrl: (String) -> Unit
) {
    val isError = !log.error.isNullOrBlank()
    val isMatch = log.hadUpdate

    val rowBg = if (isMatch) ScoutCyanContainer.copy(alpha = 0.55f) else Color.Transparent

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
            .height(IntrinsicSize.Min)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        // Timeline dot + vertical line
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxHeight()
        ) {
            Spacer(modifier = Modifier.height(4.dp))
            if (isMatch) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(ScoutCyan)
                )
            } else if (isError) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(ScoutCoral)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .border(1.5.dp, ScoutTextMuted, CircleShape)
                )
            }

            if (!isLast) {
                Spacer(modifier = Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .weight(1f)
                        .background(ScoutBorder)
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val heading = when {
                    isMatch -> "New match"
                    isError -> "Check failed"
                    else -> "No change"
                }
                Text(
                    text = "$heading — ${UiFormatters.formatTimelineTimestamp(log.checkedAt)}",
                    style = MaterialTheme.typography.titleSmall,
                    color = when {
                        isMatch -> ScoutTextPrimary
                        isError -> ScoutCoral
                        else -> ScoutTextPrimary.copy(alpha = 0.9f)
                    }
                )

                Text(
                    text = if (log.tokensUsed == 0) "0 tok" else "${log.tokensUsed} tok",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (log.tokensUsed == 0) ScoutGreen else ScoutTextMuted
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            val bodyText = when {
                isError -> log.error.orEmpty()
                matchedAlert != null -> "${matchedAlert.title} — ${matchedAlert.summary}"
                else -> log.note
            }

            Text(
                text = bodyText,
                style = MaterialTheme.typography.bodySmall,
                color = ScoutTextSecondary
            )

            val sourceUrl = matchedAlert?.sourceUrl?.takeIf {
                it.startsWith("http://") || it.startsWith("https://")
            }
            if (sourceUrl != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onOpenSourceUrl(sourceUrl) }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "View source (${matchedAlert.sourceName}) ↗",
                        style = MaterialTheme.typography.labelLarge,
                        color = ScoutCyan
                    )
                }
            }
        }
    }
}

@Composable
private fun ConversationTranscriptSection(
    messages: List<ChatMessage>,
    expanded: Boolean,
    onToggleExpanded: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = ScoutSurface,
        border = BorderStroke(1.dp, ScoutBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleExpanded() }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Setup & Refinement Transcript",
                        style = MaterialTheme.typography.titleSmall,
                        color = ScoutTextPrimary
                    )
                    Text(
                        text = if (messages.isEmpty()) {
                            "No chat history recorded"
                        } else {
                            "${messages.size} ${if (messages.size == 1) "message" else "messages"} in watch history"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = ScoutTextMuted
                    )
                }

                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = ScoutTextSecondary
                )
            }

            AnimatedVisibility(visible = expanded && messages.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HorizontalDivider(color = ScoutBorder)
                    Spacer(modifier = Modifier.height(4.dp))
                    messages.forEach { msg ->
                        val isUser = msg.role == ChatMessage.ROLE_USER
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isUser) ScoutCyanContainer else ScoutSurfaceSubtle,
                            border = BorderStroke(1.dp, if (isUser) ScoutBorderActive else ScoutBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = if (isUser) "YOU" else "SCOUT",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isUser) ScoutCyanBright else ScoutTextMuted
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = msg.text,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ScoutTextPrimary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailCommandDock(
    watcher: WatcherEntity,
    commandDraft: String,
    isRefining: Boolean,
    isCheckingNow: Boolean,
    onCommandChanged: (String) -> Unit,
    onSendCommand: () -> Unit,
    onTogglePause: () -> Unit,
    onDeleteClick: () -> Unit,
    onCheckNow: () -> Unit,
    onStartVoice: () -> Unit
) {
    val canSend = commandDraft.isNotBlank() && !isRefining
    val barShape = RoundedCornerShape(24.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        ScoutBackground.copy(alpha = 0.0f),
                        ScoutBackground.copy(alpha = 0.95f),
                        ScoutBackground
                    )
                )
            )
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal
                )
            )
            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 24.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(barShape)
                .background(ScoutInputBackground)
                .border(
                    width = 1.25.dp,
                    color = ScoutCyan.copy(alpha = 0.55f),
                    shape = barShape
                )
                .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = ScoutCyan,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))

            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 5.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (commandDraft.isEmpty()) {
                    Text(
                        text = "Type a command or change (e.g., 'check every 2h')...",
                        style = MaterialTheme.typography.bodySmall,
                        color = ScoutTextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                BasicTextField(
                    value = commandDraft,
                    onValueChange = onCommandChanged,
                    enabled = !isRefining,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = ScoutTextPrimary),
                    cursorBrush = SolidColor(ScoutCyan),
                    maxLines = 2,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Send
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = { if (canSend) onSendCommand() }
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            canSend -> ScoutCyan
                            commandDraft.isEmpty() && !isRefining -> ScoutCyanContainer
                            else -> ScoutSurfaceElevated
                        }
                    )
                    .border(
                        width = if (commandDraft.isEmpty() && !isRefining) 1.dp else 0.dp,
                        color = if (commandDraft.isEmpty() && !isRefining) ScoutBorderActive else Color.Transparent,
                        shape = CircleShape
                    )
                    .clickable(enabled = canSend || (commandDraft.isEmpty() && !isRefining)) {
                        if (canSend) onSendCommand() else onStartVoice()
                    },
                contentAlignment = Alignment.Center
            ) {
                if (isRefining) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = ScoutCyan
                    )
                } else if (commandDraft.isEmpty()) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = "Start Live Voice",
                        tint = ScoutCyanBright,
                        modifier = Modifier.size(18.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = "Apply command",
                        tint = if (canSend) ScoutOnCyan else ScoutTextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Footer quick actions row ("Pause watch • Delete • Check now")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (watcher.isActive) "Pause watch" else "Resume watch",
                style = MaterialTheme.typography.bodySmall,
                color = ScoutTextMuted,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onTogglePause() }
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
            Text("•", style = MaterialTheme.typography.bodySmall, color = ScoutTextMuted)
            Text(
                text = "Delete",
                style = MaterialTheme.typography.bodySmall,
                color = ScoutTextMuted,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onDeleteClick() }
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
            Text("•", style = MaterialTheme.typography.bodySmall, color = ScoutTextMuted)
            Text(
                text = if (isCheckingNow) "Checking..." else "Check now",
                style = MaterialTheme.typography.bodySmall,
                color = ScoutCyan,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(enabled = !isCheckingNow) { onCheckNow() }
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
private fun EditWatcherCriteriaDialog(
    watcher: WatcherEntity,
    onDismiss: () -> Unit,
    onSave: (title: String, criteria: String, targetUrl: String?, searchType: String) -> Unit
) {
    var title by remember { mutableStateOf(watcher.title) }
    var criteria by remember { mutableStateOf(watcher.criteria) }
    var targetUrl by remember { mutableStateOf(watcher.targetUrl.orEmpty()) }
    var searchType by remember { mutableStateOf(watcher.searchType) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ScoutSurfaceElevated,
        titleContentColor = ScoutTextPrimary,
        title = { Text("Edit Watch Criteria") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = searchType == SearchType.NEWS,
                        onClick = { searchType = SearchType.NEWS },
                        label = { Text("News (Google Search)") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ScoutCyanContainer,
                            selectedLabelColor = ScoutCyanBright
                        )
                    )
                    FilterChip(
                        selected = searchType == SearchType.MARKETPLACE,
                        onClick = { searchType = SearchType.MARKETPLACE },
                        label = { Text("Marketplace URL") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ScoutCyanContainer,
                            selectedLabelColor = ScoutCyanBright
                        )
                    )
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ScoutCyan,
                        unfocusedBorderColor = ScoutBorder,
                        focusedLabelColor = ScoutCyan
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = criteria,
                    onValueChange = { criteria = it },
                    label = { Text("Exact Matching Criteria") },
                    minLines = 3,
                    maxLines = 5,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ScoutCyan,
                        unfocusedBorderColor = ScoutBorder,
                        focusedLabelColor = ScoutCyan
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = targetUrl,
                    onValueChange = { targetUrl = it },
                    label = {
                        Text(
                            if (searchType == SearchType.MARKETPLACE) {
                                "Marketplace Search URL (https://...)"
                            } else {
                                "Optional Source URL"
                            }
                        )
                    },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ScoutCyan,
                        unfocusedBorderColor = ScoutBorder,
                        focusedLabelColor = ScoutCyan
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(title, criteria, targetUrl.takeIf { it.isNotBlank() }, searchType)
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = ScoutCyan,
                    contentColor = ScoutOnCyan
                )
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = ScoutTextSecondary)
            }
        }
    )
}

@Composable
private fun WatcherRssExportSection(
    watcher: WatcherEntity,
    settings: AppSettings,
    onCopyUrl: (label: String, url: String) -> Unit
) {
    val aiWatcherUrl = remember(settings.rssGistOwner, settings.rssGistId, settings.rssGistMasterUrl, watcher.id) {
        ScoutRssManager.buildWatcherAiGistUrl(settings, watcher.id)
    }
    val directSearchUrl = remember(watcher.title, watcher.criteria, watcher.targetUrl) {
        ScoutRssManager.buildDirectWatcherRssUrl(watcher)
    }

    Column {
        Text(
            text = "RSS FEED (BEAKY NEWS / WIDGETS)",
            style = MaterialTheme.typography.labelSmall,
            color = ScoutTextMuted,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
        )

        Surface(
            shape = RoundedCornerShape(18.dp),
            color = ScoutSurface,
            border = BorderStroke(1.dp, ScoutBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.RssFeed,
                        contentDescription = null,
                        tint = ScoutCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Follow \"${watcher.title}\" in an RSS Reader",
                        style = MaterialTheme.typography.titleSmall,
                        color = ScoutTextPrimary
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = if (aiWatcherUrl != null) {
                        "Copy the AI-filtered RSS feed (confirmed Gemini matches only) or the instant direct web RSS feed."
                    } else {
                        "Copy a standard HTTPS RSS feed URL for this watch to paste straight into Beaky News (connect GitHub Gist in Settings for AI-filtered RSS)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = ScoutTextSecondary
                )

                Spacer(modifier = Modifier.height(12.dp))

                if (aiWatcherUrl != null) {
                    Button(
                        onClick = { onCopyUrl("AI-Filtered Watch RSS URL", aiWatcherUrl) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ScoutCyan,
                            contentColor = ScoutOnCyan
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Copy AI-Filtered RSS URL", fontWeight = FontWeight.SemiBold)
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                }

                Surface(
                    onClick = { onCopyUrl("Direct Watch RSS URL", directSearchUrl) },
                    shape = RoundedCornerShape(12.dp),
                    color = if (aiWatcherUrl == null) ScoutCyanContainer else ScoutSurfaceElevated,
                    border = BorderStroke(
                        1.dp,
                        if (aiWatcherUrl == null) ScoutBorderActive else ScoutBorder
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            tint = if (aiWatcherUrl == null) ScoutCyanBright else ScoutTextPrimary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Copy Direct Search RSS URL (Zero Setup)",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (aiWatcherUrl == null) ScoutCyanBright else ScoutTextPrimary
                        )
                    }
                }
            }
        }
    }
}
