package com.scout.notifier.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.scout.notifier.BuildConfig
import com.scout.notifier.data.gemini.GeminiModelOption
import com.scout.notifier.data.prefs.AppSettings
import com.scout.notifier.rss.ScoutRssManager
import com.scout.notifier.ui.AppUpdateUiState
import com.scout.notifier.ui.ModelManagementState
import com.scout.notifier.ui.RssSyncUiState
import com.scout.notifier.ui.ScoutViewModel
import com.scout.notifier.voice.VoiceLanguageOption
import com.scout.notifier.ui.components.ApiKeySetupContent
import com.scout.notifier.update.AppUpdateManager
import com.scout.notifier.ui.theme.ScoutAmber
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

private enum class ActiveTimePicker {
    QUIET_START,
    QUIET_END,
    DIGEST_TIME
}

@Composable
fun SettingsScreen(
    viewModel: ScoutViewModel,
    snackbarHostState: SnackbarHostState,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val apiKeyOnboarding by viewModel.apiKeyOnboarding.collectAsState()
    val modelState by viewModel.modelManagement.collectAsState()
    val appUpdate by viewModel.appUpdate.collectAsState()
    val rssSync by viewModel.rssSync.collectAsState()
    val watchers by viewModel.allWatchers.collectAsState()

    val saveOpmlLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/xml")
    ) { uri ->
        if (uri != null) {
            viewModel.saveOpmlToDocumentUri(uri)
        }
    }

    var activeTimePicker by remember { mutableStateOf<ActiveTimePicker?>(null) }

    var notificationsGranted by remember {
        mutableStateOf(checkNotificationPermission(context))
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationsGranted = granted
    }

    Scaffold(
        containerColor = ScoutBackground,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                    .padding(bottom = 18.dp)
            )
        },
        topBar = {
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
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = ScoutTextPrimary
                        )
                    }
                    Text(
                        text = "Scout Settings",
                        style = MaterialTheme.typography.headlineSmall,
                        color = ScoutTextPrimary
                    )
                }
                HorizontalDivider(color = ScoutBorder.copy(alpha = 0.7f))
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 16.dp,
                bottom = 48.dp
            ),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // 0. One-Tap In-App Updater via GitHub Releases
            item(key = "app_updates_section") {
                SettingsSectionHeader("APP UPDATES")
                AppUpdateSettingsCard(
                    updateState = appUpdate,
                    onCheckForUpdates = { viewModel.checkForAppUpdates(silent = false) },
                    onDownloadAndInstall = viewModel::downloadAndInstallAppUpdate,
                    onOpenGitHubReleases = {
                        UiFormatters.openExternalUrl(context, AppUpdateManager.RELEASES_PAGE_URL)
                    }
                )
            }

            // 1. Encrypted Gemini API Key (Auto-Import + Step-by-Step Guide + Manual)
            item(key = "api_key_section") {
                SettingsSectionHeader("GEMINI API CREDENTIALS")
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = ScoutSurface,
                    border = BorderStroke(1.dp, ScoutBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        ApiKeySetupContent(
                            viewModel = viewModel,
                            hasApiKey = settings.hasApiKey,
                            onboardingState = apiKeyOnboarding
                        )
                    }
                }
            }

            // 2. Future-Proof Gemini Model Selector (Auto Mode + Live Account Model List + 1-Tap Test)
            item(key = "models_section") {
                SettingsSectionHeader("GEMINI AI MODEL (FUTURE-PROOF)")
                GeminiModelSelectorCard(
                    autoSelectEnabled = settings.autoSelectModel,
                    activeModelId = settings.preferredModel,
                    availableModels = settings.availableModels,
                    modelState = modelState,
                    onToggleAutoSelect = viewModel::setAutoSelectModel,
                    onRefreshModels = viewModel::refreshAvailableModels,
                    onSelectAndTestModel = viewModel::selectAndTestModel
                )
            }

            // 2.2. Live Voice Assistant Language & Auto-Close Behavior
            item(key = "voice_assistant_section") {
                SettingsSectionHeader("LIVE VOICE ASSISTANT")
                VoiceAssistantSettingsCard(
                    selectedLanguageCode = settings.voiceLanguageCode,
                    onSelectLanguage = viewModel::setVoiceLanguage
                )
            }

            // 2.5. RSS Export (Beaky News / External Readers) & 4 Home Screen Widgets
            item(key = "rss_and_widgets_section") {
                SettingsSectionHeader("RSS EXPORT (BEAKY NEWS) & HOME WIDGETS")
                RssAndWidgetsSettingsCard(
                    settings = settings,
                    rssState = rssSync,
                    watcherCount = watchers.size,
                    onOpenGitHubTokenPage = {
                        UiFormatters.openExternalUrl(context, ScoutViewModel.GITHUB_NEW_GIST_TOKEN_URL)
                    },
                    onSaveAndSyncGistToken = viewModel::saveAndSyncGithubGistToken,
                    onSyncNow = { viewModel.syncRssGistNow(autoCopyUrl = false) },
                    onCopyMasterUrl = {
                        if (settings.rssGistMasterUrl.isNotBlank()) {
                            UiFormatters.copyToClipboard(
                                context,
                                "Scout AI RSS Feed URL",
                                settings.rssGistMasterUrl
                            )
                            viewModel.emitSnackbar("Copied AI RSS URL — paste directly into Beaky News")
                        }
                    },
                    onDisconnectGist = viewModel::disconnectRssGist,
                    onSaveOpmlFile = {
                        saveOpmlLauncher.launch(ScoutRssManager.OPML_EXPORT_FILENAME)
                    },
                    onShareOpmlFile = {
                        viewModel.shareOpmlExportFile(context)
                    },
                    onRefreshWidgets = viewModel::refreshHomeWidgetsNow
                )
            }

            // 3. Background Execution, Quiet Hours & Daily Digest
            item(key = "schedule_section") {
                SettingsSectionHeader("NOTIFICATIONS & SCHEDULE")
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
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.NotificationsActive,
                                    contentDescription = null,
                                    tint = if (notificationsGranted) ScoutGreen else ScoutAmber,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = "Android Notifications",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = ScoutTextPrimary
                                    )
                                    Text(
                                        text = if (notificationsGranted) {
                                            "Enabled (Instant Updates & Daily Digest channels)"
                                        } else {
                                            "Permission disabled — tap Enable to receive alerts"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ScoutTextSecondary
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            OutlinedButton(
                                onClick = {
                                    if (!notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        UiFormatters.openAppNotificationSettings(context)
                                    }
                                },
                                border = BorderStroke(1.dp, ScoutBorderActive),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(
                                    text = if (notificationsGranted) "Channels" else "Enable",
                                    color = ScoutCyanBright
                                )
                            }
                        }

                        HorizontalDivider(color = ScoutBorder)

                        SettingsSwitchItem(
                            title = "Global pause",
                            subtitle = "Temporarily suspend all background WorkManager checks",
                            checked = settings.globalPause,
                            onCheckedChange = viewModel::setGlobalPause
                        )

                        HorizontalDivider(color = ScoutBorder)

                        SettingsSwitchItem(
                            title = "Quiet hours",
                            subtitle = "Hold instant alerts overnight and deliver them after quiet hours",
                            checked = settings.quietHoursEnabled,
                            onCheckedChange = { enabled ->
                                viewModel.updateQuietHours(
                                    enabled = enabled,
                                    startHour = settings.quietStartHour,
                                    startMinute = settings.quietStartMinute,
                                    endHour = settings.quietEndHour,
                                    endMinute = settings.quietEndMinute
                                )
                            }
                        )

                        if (settings.quietHoursEnabled) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                TimeSlotPill(
                                    label = "Starts",
                                    timeText = UiFormatters.formatClockTime(
                                        settings.quietStartHour,
                                        settings.quietStartMinute
                                    ),
                                    onClick = { activeTimePicker = ActiveTimePicker.QUIET_START },
                                    modifier = Modifier.weight(1f)
                                )
                                TimeSlotPill(
                                    label = "Ends",
                                    timeText = UiFormatters.formatClockTime(
                                        settings.quietEndHour,
                                        settings.quietEndMinute
                                    ),
                                    onClick = { activeTimePicker = ActiveTimePicker.QUIET_END },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        HorizontalDivider(color = ScoutBorder)

                        SettingsSwitchItem(
                            title = "Daily digest",
                            subtitle = "Bundle medium-confidence and deferred updates into one scheduled summary",
                            checked = settings.digestEnabled,
                            onCheckedChange = { enabled ->
                                viewModel.updateDigestSettings(
                                    enabled = enabled,
                                    hour = settings.digestHour,
                                    minute = settings.digestMinute
                                )
                            }
                        )

                        if (settings.digestEnabled) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, bottom = 14.dp)
                            ) {
                                TimeSlotPill(
                                    label = "Digest delivery time",
                                    timeText = UiFormatters.formatClockTime(
                                        settings.digestHour,
                                        settings.digestMinute
                                    ),
                                    onClick = { activeTimePicker = ActiveTimePicker.DIGEST_TIME },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }

            // 4. Token & Cost Telemetry
            item(key = "tokens_section") {
                SettingsSectionHeader("TOKEN & CHECK TELEMETRY")
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = ScoutSurface,
                    border = BorderStroke(1.dp, ScoutBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            MetricTile(
                                label = "Total Tokens",
                                value = UiFormatters.formatCount(settings.totalTokensUsed),
                                accent = ScoutCyanBright,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            MetricTile(
                                label = "Checks Run",
                                value = UiFormatters.formatCount(settings.totalChecksCount),
                                accent = ScoutTextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Prompt: ${UiFormatters.formatCount(settings.totalPromptTokens)} • Output: ${UiFormatters.formatCount(settings.totalCandidateTokens)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = ScoutTextMuted
                            )

                            TextButton(onClick = viewModel::resetTokenCounters) {
                                Icon(
                                    imageVector = Icons.Rounded.RestartAlt,
                                    contentDescription = null,
                                    tint = ScoutTextSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Reset", color = ScoutTextSecondary)
                            }
                        }
                    }
                }
            }

            item(key = "app_version_footer") {
                Text(
                    text = "Scout v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE}) • On-device AES-256 Encrypted Storage",
                    style = MaterialTheme.typography.bodySmall,
                    color = ScoutTextMuted,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                )
            }
        }
    }

    activeTimePicker?.let { mode ->
        val (initialHour, initialMinute, title) = when (mode) {
            ActiveTimePicker.QUIET_START -> Triple(
                settings.quietStartHour,
                settings.quietStartMinute,
                "Quiet Hours Start"
            )
            ActiveTimePicker.QUIET_END -> Triple(
                settings.quietEndHour,
                settings.quietEndMinute,
                "Quiet Hours End"
            )
            ActiveTimePicker.DIGEST_TIME -> Triple(
                settings.digestHour,
                settings.digestMinute,
                "Daily Digest Time"
            )
        }

        ClockTimePickerDialog(
            title = title,
            initialHour = initialHour,
            initialMinute = initialMinute,
            onDismiss = { activeTimePicker = null },
            onConfirm = { hour, minute ->
                when (mode) {
                    ActiveTimePicker.QUIET_START -> viewModel.updateQuietHours(
                        enabled = settings.quietHoursEnabled,
                        startHour = hour,
                        startMinute = minute,
                        endHour = settings.quietEndHour,
                        endMinute = settings.quietEndMinute
                    )
                    ActiveTimePicker.QUIET_END -> viewModel.updateQuietHours(
                        enabled = settings.quietHoursEnabled,
                        startHour = settings.quietStartHour,
                        startMinute = settings.quietStartMinute,
                        endHour = hour,
                        endMinute = minute
                    )
                    ActiveTimePicker.DIGEST_TIME -> viewModel.updateDigestSettings(
                        enabled = settings.digestEnabled,
                        hour = hour,
                        minute = minute
                    )
                }
                activeTimePicker = null
            }
        )
    }
}

@Composable
private fun AppUpdateSettingsCard(
    updateState: AppUpdateUiState,
    onCheckForUpdates: () -> Unit,
    onDownloadAndInstall: () -> Unit,
    onOpenGitHubReleases: () -> Unit
) {
    val available = updateState.availableUpdate

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = ScoutSurface,
        border = BorderStroke(
            1.dp,
            if (available != null) ScoutGreen.copy(alpha = 0.55f) else ScoutBorder
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = if (available != null) ScoutGreen else ScoutCyan,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Scout v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                            style = MaterialTheme.typography.titleSmall,
                            color = ScoutTextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Source: github.com/${AppUpdateManager.GITHUB_OWNER}/${AppUpdateManager.GITHUB_REPO}",
                            style = MaterialTheme.typography.bodySmall,
                            color = ScoutTextSecondary
                        )
                    }
                }

                IconButton(onClick = onOpenGitHubReleases) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = "Open GitHub Releases",
                        tint = ScoutTextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            if (updateState.isDownloading) {
                Spacer(modifier = Modifier.height(12.dp))
                LinearProgressIndicator(
                    progress = { (updateState.downloadProgress.coerceIn(0, 100)) / 100f },
                    color = ScoutCyan,
                    trackColor = ScoutSurfaceElevated,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                )
            }

            if (!updateState.statusMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(12.dp))
                val isBusy = updateState.isChecking || updateState.isDownloading
                val bg = when {
                    updateState.isStatusError -> ScoutCoralContainer
                    available != null -> ScoutGreenContainer
                    isBusy -> ScoutCyanContainer
                    else -> ScoutSurfaceSubtle
                }
                val fg = when {
                    updateState.isStatusError -> ScoutCoral
                    available != null -> ScoutGreen
                    isBusy -> ScoutCyanBright
                    else -> ScoutTextSecondary
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = bg,
                    border = BorderStroke(1.dp, fg.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 2.dp,
                                color = ScoutCyan
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        } else if (!updateState.isStatusError && available == null) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = ScoutGreen,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(
                            text = updateState.statusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = fg
                        )
                    }
                }
            }

            if (available != null && available.releaseNotes.isNotBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = ScoutSurfaceSubtle,
                    border = BorderStroke(1.dp, ScoutBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "WHAT'S NEW IN v${available.versionName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = ScoutCyanBright
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = available.releaseNotes.take(400),
                            style = MaterialTheme.typography.bodySmall,
                            color = ScoutTextSecondary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onCheckForUpdates,
                    enabled = !updateState.isChecking && !updateState.isDownloading,
                    border = BorderStroke(1.dp, ScoutBorderActive),
                    shape = RoundedCornerShape(12.dp),
                    modifier = if (available == null) Modifier.fillMaxWidth() else Modifier.weight(1f)
                ) {
                    if (updateState.isChecking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = ScoutCyan
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Checking...", color = ScoutCyanBright)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = ScoutCyanBright,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Check for Updates", color = ScoutCyanBright)
                    }
                }

                if (available != null) {
                    val hasReadyFile = !updateState.downloadedApkPath.isNullOrBlank()
                    Button(
                        onClick = onDownloadAndInstall,
                        enabled = !updateState.isDownloading,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ScoutGreen,
                            contentColor = ScoutOnCyan
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1.25f)
                    ) {
                        if (updateState.isDownloading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 2.dp,
                                color = ScoutOnCyan
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("${updateState.downloadProgress}%")
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.SystemUpdate,
                                contentDescription = null,
                                modifier = Modifier.size(17.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (hasReadyFile) {
                                    "Install v${available.versionName}"
                                } else {
                                    "Update to v${available.versionName}"
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GeminiModelSelectorCard(
    autoSelectEnabled: Boolean,
    activeModelId: String,
    availableModels: List<GeminiModelOption>,
    modelState: ModelManagementState,
    onToggleAutoSelect: (Boolean) -> Unit,
    onRefreshModels: () -> Unit,
    onSelectAndTestModel: (String) -> Unit
) {
    var showCustomInput by rememberSaveable { mutableStateOf(false) }
    var customModelDraft by rememberSaveable(activeModelId) { mutableStateOf(activeModelId) }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = ScoutSurface,
        border = BorderStroke(1.dp, ScoutBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            // 1. Auto-select master switch
            SettingsSwitchItem(
                title = "Auto-select best working model",
                subtitle = "Recommended — automatically picks a live model with active quota and self-heals if Google retires models",
                checked = autoSelectEnabled,
                onCheckedChange = onToggleAutoSelect
            )

            HorizontalDivider(color = ScoutBorder)

            Column(modifier = Modifier.padding(16.dp)) {
                // Active model pill + Refresh live list button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "CURRENTLY ACTIVE",
                            style = MaterialTheme.typography.labelSmall,
                            color = ScoutTextMuted
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = ScoutCyan,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = activeModelId,
                                style = MaterialTheme.typography.titleSmall,
                                color = ScoutCyanBright,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = onRefreshModels,
                        enabled = !modelState.isRefreshingList && modelState.testingModelId == null,
                        border = BorderStroke(1.dp, ScoutBorderActive),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        if (modelState.isRefreshingList) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = ScoutCyan
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Loading...", color = ScoutCyanBright)
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = ScoutCyanBright,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("Refresh List", color = ScoutCyanBright)
                        }
                    }
                }

                // Live test/discovery status banner
                if (!modelState.statusMessage.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    val isBusy = modelState.isRefreshingList || modelState.testingModelId != null
                    val bgColor = when {
                        modelState.isStatusError -> ScoutCoralContainer
                        isBusy -> ScoutCyanContainer
                        else -> ScoutGreenContainer
                    }
                    val fgColor = when {
                        modelState.isStatusError -> ScoutCoral
                        isBusy -> ScoutCyanBright
                        else -> ScoutGreen
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = bgColor,
                        border = BorderStroke(1.dp, fgColor.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
                                    strokeWidth = 2.dp,
                                    color = ScoutCyan
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            } else if (!modelState.isStatusError) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = ScoutGreen,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(
                                text = modelState.statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = fgColor
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = "AVAILABLE MODELS (TAP ANY MODEL TO SELECT & TEST)",
                    style = MaterialTheme.typography.labelSmall,
                    color = ScoutTextMuted
                )

                Spacer(modifier = Modifier.height(8.dp))

                // Ensure activeModelId is visible in the list even if custom
                val modelsToShow = remember(availableModels, activeModelId) {
                    if (availableModels.any { it.id == activeModelId }) {
                        availableModels.take(12)
                    } else {
                        listOf(
                            GeminiModelOption(
                                id = activeModelId,
                                displayName = activeModelId,
                                tierHint = "Custom selected model"
                            )
                        ) + availableModels.take(11)
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    modelsToShow.forEach { option ->
                        val isSelected = option.id == activeModelId
                        val isTestingThis = modelState.testingModelId == option.id

                        Surface(
                            onClick = { onSelectAndTestModel(option.id) },
                            enabled = modelState.testingModelId == null,
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) ScoutCyanContainer else ScoutSurfaceSubtle,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) ScoutBorderActive else ScoutBorder
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = null,
                                    colors = RadioButtonDefaults.colors(
                                        selectedColor = ScoutCyan,
                                        unselectedColor = ScoutTextMuted
                                    )
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = option.displayName,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = ScoutTextPrimary
                                        )
                                        if (isSelected) {
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = ScoutGreenContainer
                                            ) {
                                                Text(
                                                    text = if (autoSelectEnabled) "AUTO" else "ACTIVE",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = ScoutGreen,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = option.id,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isSelected) ScoutCyanBright else ScoutTextSecondary
                                    )
                                    if (option.tierHint.isNotBlank()) {
                                        Text(
                                            text = option.tierHint,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ScoutTextMuted
                                        )
                                    }
                                }

                                if (isTestingThis) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = ScoutCyan
                                    )
                                } else {
                                    Text(
                                        text = if (isSelected) "Retest" else "Try",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = ScoutCyan
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Optional manual custom model ID fallback
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = ScoutSurfaceSubtle,
                    border = BorderStroke(1.dp, ScoutBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showCustomInput = !showCustomInput }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Custom Model ID (Advanced)",
                                style = MaterialTheme.typography.labelLarge,
                                color = ScoutTextSecondary
                            )
                            Icon(
                                imageVector = if (showCustomInput) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = ScoutTextSecondary
                            )
                        }

                        AnimatedVisibility(visible = showCustomInput) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                            ) {
                                OutlinedTextField(
                                    value = customModelDraft,
                                    onValueChange = { customModelDraft = it },
                                    label = { Text("Enter any Gemini model ID") },
                                    placeholder = { Text("e.g. gemini-3.5-flash-lite", color = ScoutTextMuted) },
                                    singleLine = true,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = ScoutCyan,
                                        unfocusedBorderColor = ScoutBorder,
                                        focusedTextColor = ScoutTextPrimary,
                                        unfocusedTextColor = ScoutTextPrimary
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    Button(
                                        onClick = { onSelectAndTestModel(customModelDraft) },
                                        enabled = customModelDraft.isNotBlank() && modelState.testingModelId == null,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = ScoutCyan,
                                            contentColor = ScoutOnCyan
                                        ),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Text("Test & Use Model")
                                    }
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
private fun SettingsSectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = ScoutTextMuted,
        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
    )
}

@Composable
private fun SettingsSwitchItem(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(16.dp),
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
private fun TimeSlotPill(
    label: String,
    timeText: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = ScoutSurfaceSubtle,
        border = BorderStroke(1.dp, ScoutBorderActive),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = ScoutTextSecondary
            )
            Text(
                text = timeText,
                style = MaterialTheme.typography.titleSmall,
                color = ScoutCyanBright,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun MetricTile(
    label: String,
    value: String,
    accent: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ScoutSurfaceSubtle,
        border = BorderStroke(1.dp, ScoutBorder),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = ScoutTextMuted
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                color = accent
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClockTimePickerDialog(
    title: String,
    initialHour: Int,
    initialMinute: Int,
    onDismiss: () -> Unit,
    onConfirm: (hour: Int, minute: Int) -> Unit
) {
    val pickerState = rememberTimePickerState(
        initialHour = initialHour,
        initialMinute = initialMinute,
        is24Hour = true
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ScoutSurfaceElevated,
        titleContentColor = ScoutTextPrimary,
        title = { Text(title) },
        text = {
            TimePicker(
                state = pickerState,
                colors = TimePickerDefaults.colors(
                    selectorColor = ScoutCyan,
                    clockDialColor = ScoutSurface,
                    timeSelectorSelectedContainerColor = ScoutCyanContainer,
                    timeSelectorSelectedContentColor = ScoutCyanBright,
                    timeSelectorUnselectedContainerColor = ScoutSurface,
                    timeSelectorUnselectedContentColor = ScoutTextPrimary
                )
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(pickerState.hour, pickerState.minute) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = ScoutCyan,
                    contentColor = ScoutOnCyan
                )
            ) {
                Text("Apply")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = ScoutTextSecondary)
            }
        }
    )
}

private fun checkNotificationPermission(context: android.content.Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
}

@Composable
private fun VoiceAssistantSettingsCard(
    selectedLanguageCode: String,
    onSelectLanguage: (String) -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val selectedOption = remember(selectedLanguageCode) {
        VoiceLanguageOption.fromCode(selectedLanguageCode)
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = ScoutSurface,
        border = BorderStroke(1.dp, ScoutBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = ScoutCyan,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Spoken Voice Language",
                            style = MaterialTheme.typography.titleSmall,
                            color = ScoutTextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (selectedOption.isStrictLock) {
                                ScoutGreenContainer
                            } else {
                                ScoutCyanContainer
                            }
                        ) {
                            Text(
                                text = if (selectedOption.isStrictLock) "LOCKED" else "AUTO",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selectedOption.isStrictLock) ScoutGreen else ScoutCyanBright,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (selectedOption.isStrictLock) {
                            "Strictly locked to ${selectedOption.label} so speech is never confused with neighboring languages (e.g. Swedish). Switch to Auto-detect or another language anytime below."
                        } else {
                            "Multilingual auto-detect via Gemini Live. Choose a specific language below to strictly lock speech recognition and spoken replies."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = ScoutTextSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Box(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    onClick = { menuExpanded = true },
                    shape = RoundedCornerShape(12.dp),
                    color = ScoutSurfaceElevated,
                    border = BorderStroke(1.dp, ScoutBorderActive),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (selectedOption.isStrictLock) {
                                    Icons.Rounded.Lock
                                } else {
                                    Icons.Rounded.Language
                                },
                                contentDescription = null,
                                tint = ScoutCyan,
                                modifier = Modifier.size(17.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = selectedOption.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = ScoutTextPrimary,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = selectedOption.modeSubtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ScoutTextSecondary
                                )
                            }
                        }

                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "Change voice language",
                            tint = ScoutCyanBright,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    modifier = Modifier.background(ScoutSurfaceElevated)
                ) {
                    VoiceLanguageOption.entries.forEach { option ->
                        val isSelected = option.code == selectedOption.code
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(
                                        text = option.label,
                                        color = if (isSelected) ScoutCyanBright else ScoutTextPrimary,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                    Text(
                                        text = option.modeSubtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ScoutTextSecondary
                                    )
                                }
                            },
                            trailingIcon = if (isSelected) {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = ScoutCyan,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            } else null,
                            onClick = {
                                menuExpanded = false
                                onSelectLanguage(option.code)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RssAndWidgetsSettingsCard(
    settings: AppSettings,
    rssState: RssSyncUiState,
    watcherCount: Int,
    onOpenGitHubTokenPage: () -> Unit,
    onSaveAndSyncGistToken: (String) -> Unit,
    onSyncNow: () -> Unit,
    onCopyMasterUrl: () -> Unit,
    onDisconnectGist: () -> Unit,
    onSaveOpmlFile: () -> Unit,
    onShareOpmlFile: () -> Unit,
    onRefreshWidgets: () -> Unit
) {
    var tokenInput by rememberSaveable { mutableStateOf("") }
    var showTokenEditor by rememberSaveable { mutableStateOf(!settings.hasGithubGistToken) }

    val hasActiveFeed = settings.rssGistMasterUrl.isNotBlank()

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = ScoutSurface,
        border = BorderStroke(
            1.dp,
            if (hasActiveFeed) ScoutBorderActive else ScoutBorder
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Header: AI-Filtered RSS Feed for Beaky News
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.RssFeed,
                        contentDescription = null,
                        tint = if (hasActiveFeed) ScoutGreen else ScoutCyan,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "External RSS Feed (Beaky News)",
                            style = MaterialTheme.typography.titleSmall,
                            color = ScoutTextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (hasActiveFeed) {
                                "Private GitHub Gist live • Auto-updates on every confirmed AI match"
                            } else {
                                "Paste an AI-filtered HTTPS RSS link or import OPML into Beaky News"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = ScoutTextSecondary
                        )
                    }
                }
            }

            if (hasActiveFeed) {
                Spacer(modifier = Modifier.height(12.dp))

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = ScoutSurfaceSubtle,
                    border = BorderStroke(1.dp, ScoutBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onCopyMasterUrl() }
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "MASTER AI FINDINGS RSS URL (TAP TO COPY)",
                            style = MaterialTheme.typography.labelSmall,
                            color = ScoutCyan
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = settings.rssGistMasterUrl,
                            style = MaterialTheme.typography.bodySmall,
                            color = ScoutTextPrimary,
                            maxLines = 2,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                        if (settings.rssLastSyncedAt > 0L) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Last synced ${UiFormatters.formatRelativeTime(settings.rssLastSyncedAt)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = ScoutTextMuted
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onCopyMasterUrl,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ScoutCyan,
                            contentColor = ScoutOnCyan
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Copy AI RSS URL", fontWeight = FontWeight.SemiBold)
                    }

                    OutlinedButton(
                        onClick = onSyncNow,
                        enabled = !rssState.isSyncing,
                        border = BorderStroke(1.dp, ScoutBorderActive),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        if (rssState.isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 2.dp,
                                color = ScoutCyan
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = ScoutCyanBright,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("Sync", color = ScoutCyanBright)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { showTokenEditor = !showTokenEditor }) {
                        Text(
                            text = if (showTokenEditor) "Hide GitHub Token" else "Update GitHub Token",
                            color = ScoutTextSecondary
                        )
                    }
                    TextButton(onClick = onDisconnectGist) {
                        Text("Disconnect", color = ScoutCoral)
                    }
                }
            }

            AnimatedVisibility(visible = showTokenEditor || !hasActiveFeed) {
                Column(modifier = Modifier.padding(top = 10.dp)) {
                    Text(
                        text = "AI-Filtered Cloud RSS (1-time setup): create a GitHub token with 'gist' scope, paste it below, and Scout will host & auto-update your private HTTPS RSS feed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ScoutTextSecondary
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedButton(
                        onClick = onOpenGitHubTokenPage,
                        border = BorderStroke(1.dp, ScoutBorderActive),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("1. Open GitHub Token Page ('gist' pre-selected)", color = ScoutCyanBright)
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = null,
                            tint = ScoutCyanBright,
                            modifier = Modifier.size(15.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        label = { Text("2. Paste GitHub Token (ghp_...)") },
                        singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ScoutCyan,
                            unfocusedBorderColor = ScoutBorder,
                            focusedLabelColor = ScoutCyan
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Button(
                        onClick = {
                            onSaveAndSyncGistToken(tokenInput)
                            tokenInput = ""
                            showTokenEditor = false
                        },
                        enabled = tokenInput.isNotBlank() && !rssState.isSyncing,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ScoutCyan,
                            contentColor = ScoutOnCyan
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (rssState.isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = ScoutOnCyan
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Creating Private RSS Feed...")
                        } else {
                            Text("Connect & Copy AI RSS Link", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            if (!rssState.statusMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (rssState.isStatusError) ScoutCoralContainer else ScoutCyanContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = rssState.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (rssState.isStatusError) ScoutCoral else ScoutCyanBright,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = ScoutBorder)
            Spacer(modifier = Modifier.height(14.dp))

            // OPML Export for Beaky News ("Import OMPL file")
            Text(
                text = "OPML Feed List Export ($watcherCount watches)",
                style = MaterialTheme.typography.titleSmall,
                color = ScoutTextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = if (hasActiveFeed) {
                    "Exports your Master AI feed + individual AI feeds for every watch into one .opml file for Beaky News."
                } else {
                    "Zero-setup export: saves standard HTTPS search RSS feeds for all your watches into one .opml file for Beaky News."
                },
                style = MaterialTheme.typography.bodySmall,
                color = ScoutTextSecondary
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onSaveOpmlFile,
                    border = BorderStroke(1.dp, ScoutBorderActive),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        tint = ScoutCyanBright,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save .opml", color = ScoutCyanBright)
                }

                OutlinedButton(
                    onClick = onShareOpmlFile,
                    border = BorderStroke(1.dp, ScoutBorder),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = null,
                        tint = ScoutTextPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share .opml", color = ScoutTextPrimary)
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = ScoutBorder)
            Spacer(modifier = Modifier.height(14.dp))

            // 4 Native Scout Home Screen Widgets info + manual refresh
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Widgets,
                        contentDescription = null,
                        tint = ScoutCyan,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "4 Scout Home Screen Widgets",
                            style = MaterialTheme.typography.titleSmall,
                            color = ScoutTextPrimary
                        )
                        Text(
                            text = "Long-press home screen → Widgets → Scout (Compact Bar, Spotlight Card, Findings Feed, Active Watches)",
                            style = MaterialTheme.typography.bodySmall,
                            color = ScoutTextSecondary
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                OutlinedButton(
                    onClick = onRefreshWidgets,
                    border = BorderStroke(1.dp, ScoutBorder),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Refresh", color = ScoutTextPrimary)
                }
            }
        }
    }
}
