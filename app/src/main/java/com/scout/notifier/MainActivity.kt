package com.scout.notifier

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.scout.notifier.notification.NotificationHelper
import com.scout.notifier.ui.HomeSection
import com.scout.notifier.ui.ScoutViewModel
import com.scout.notifier.ui.components.VoiceConversationOverlay
import com.scout.notifier.ui.screens.HomeScreen
import com.scout.notifier.ui.screens.SettingsScreen
import com.scout.notifier.ui.screens.WatcherDetailScreen
import com.scout.notifier.ui.theme.ScoutTheme
import com.scout.notifier.ui.util.UiFormatters
import com.scout.notifier.widget.ScoutWidgetUpdater
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest

class MainActivity : ComponentActivity() {

    private val deepLinkAlertId = MutableStateFlow<Long?>(null)
    private val deepLinkWatcherId = MutableStateFlow<Long?>(null)
    private val pendingSharedPayload = MutableStateFlow<String?>(null)
    private val pendingWidgetSection = MutableStateFlow<String?>(null)
    private val pendingWidgetNewWatch = MutableStateFlow(false)
    private val pendingWidgetVoice = MutableStateFlow(false)
    private val pendingWidgetExternalUrl = MutableStateFlow<String?>(null)
    private val windowFocusSignal = MutableStateFlow(0L)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        extractIncomingIntentData(intent)
        enableEdgeToEdge()

        val scoutApp = application as ScoutApp

        setContent {
            ScoutTheme {
                val navController = rememberNavController()
                val snackbarHostState = remember { SnackbarHostState() }
                val scoutViewModel: ScoutViewModel = viewModel(
                    factory = ScoutViewModel.Factory(
                        appContext = applicationContext,
                        container = scoutApp.container
                    )
                )

                // Request POST_NOTIFICATIONS once on Android 13+ launch if not yet granted
                val notifPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { /* User choice persisted by OS */ }

                val widgetMicPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { granted ->
                    if (granted) {
                        scoutViewModel.startVoiceConversation()
                    }
                }

                LaunchedEffect(Unit) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        val granted = ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.POST_NOTIFICATIONS
                        ) == PackageManager.PERMISSION_GRANTED
                        if (!granted) {
                            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                }

                // Collect ViewModel snackbar messages
                LaunchedEffect(scoutViewModel) {
                    scoutViewModel.snackbarEvents.collectLatest { message ->
                        snackbarHostState.showSnackbar(message)
                    }
                }

                // Auto-check clipboard when window gains focus (returning from Google AI Studio or first setup)
                val focusTick by windowFocusSignal.collectAsState()
                LaunchedEffect(focusTick) {
                    if (focusTick > 0L) {
                        scoutViewModel.onAppWindowFocused()
                    }
                }

                // Handle Share Sheet text (e.g. from Gmail/Notes) or scout://apikey?key=AIza... deep link
                val sharedPayload by pendingSharedPayload.collectAsState()
                LaunchedEffect(sharedPayload) {
                    val payload = sharedPayload
                    if (!payload.isNullOrBlank()) {
                        pendingSharedPayload.value = null
                        scoutViewModel.handleIncomingSharedPayload(payload)
                    }
                }

                // Handle notification and home-screen widget tap deep links
                val pendingAlertId by deepLinkAlertId.collectAsState()
                val pendingWatcherId by deepLinkWatcherId.collectAsState()
                val widgetSection by pendingWidgetSection.collectAsState()
                val widgetNewWatch by pendingWidgetNewWatch.collectAsState()
                val widgetStartVoice by pendingWidgetVoice.collectAsState()
                val widgetExtUrl by pendingWidgetExternalUrl.collectAsState()
                val voiceState by scoutViewModel.voiceState.collectAsState()

                LaunchedEffect(
                    pendingAlertId,
                    pendingWatcherId,
                    widgetSection,
                    widgetNewWatch,
                    widgetStartVoice,
                    widgetExtUrl
                ) {
                    val alertId = pendingAlertId
                    val watcherId = pendingWatcherId
                    val targetSection = widgetSection
                    val openNewWatch = widgetNewWatch
                    val openVoice = widgetStartVoice
                    val externalUrl = widgetExtUrl

                    if (!targetSection.isNullOrBlank()) {
                        pendingWidgetSection.value = null
                        navController.popBackStack("home", inclusive = false)
                        scoutViewModel.setHomeSection(
                            if (targetSection == ScoutWidgetUpdater.SECTION_WATCHES) {
                                HomeSection.WATCHES
                            } else {
                                HomeSection.FINDINGS
                            }
                        )
                    }

                    if (openNewWatch) {
                        pendingWidgetNewWatch.value = false
                        navController.popBackStack("home", inclusive = false)
                        scoutViewModel.openSpotlightComposer()
                    }

                    if (openVoice) {
                        pendingWidgetVoice.value = false
                        navController.popBackStack("home", inclusive = false)
                        val hasMic = ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasMic) {
                            scoutViewModel.startVoiceConversation()
                        } else {
                            widgetMicPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }

                    if (alertId != null && alertId > 0L) {
                        scoutViewModel.markAlertRead(alertId)
                        scoutViewModel.setHomeSection(HomeSection.FINDINGS)
                        deepLinkAlertId.value = null
                        deepLinkWatcherId.value = null
                    } else if (watcherId != null && watcherId > 0L) {
                        deepLinkWatcherId.value = null
                        navController.navigate("watcher/$watcherId") {
                            launchSingleTop = true
                        }
                    }

                    if (!externalUrl.isNullOrBlank()) {
                        pendingWidgetExternalUrl.value = null
                        UiFormatters.openExternalUrl(this@MainActivity, externalUrl)
                    }
                }

                Box(modifier = androidx.compose.ui.Modifier.fillMaxSize()) {
                    NavHost(
                        navController = navController,
                        startDestination = "home"
                    ) {
                        composable(route = "home") {
                            HomeScreen(
                                viewModel = scoutViewModel,
                                snackbarHostState = snackbarHostState,
                                onOpenWatcherDetail = { watcherId ->
                                    navController.navigate("watcher/$watcherId")
                                },
                                onOpenSettings = {
                                    navController.navigate("settings")
                                }
                            )
                        }

                        composable(
                            route = "watcher/{watcherId}",
                            arguments = listOf(
                                navArgument("watcherId") { type = NavType.LongType }
                            )
                        ) { backStackEntry ->
                            val watcherId = backStackEntry.arguments?.getLong("watcherId") ?: 0L
                            WatcherDetailScreen(
                                watcherId = watcherId,
                                viewModel = scoutViewModel,
                                snackbarHostState = snackbarHostState,
                                onNavigateBack = { navController.popBackStack() }
                            )
                        }

                        composable(route = "settings") {
                            SettingsScreen(
                                viewModel = scoutViewModel,
                                snackbarHostState = snackbarHostState,
                                onNavigateBack = { navController.popBackStack() }
                            )
                        }
                    }

                    if (voiceState.isOverlayVisible) {
                        VoiceConversationOverlay(
                            state = voiceState,
                            onOrbTapped = scoutViewModel::onVoiceOrbTapped,
                            onToggleMute = scoutViewModel::toggleVoiceMute,
                            onSelectLanguage = scoutViewModel::setVoiceLanguage,
                            onSaveTranscriptAsWatch = scoutViewModel::saveWatchFromVoiceTranscript,
                            onEndSession = scoutViewModel::stopVoiceConversation
                        )
                    }
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            windowFocusSignal.value = System.currentTimeMillis()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractIncomingIntentData(intent)
    }

    private fun extractIncomingIntentData(intent: Intent?) {
        if (intent == null) return

        val alertId = intent.getLongExtra(NotificationHelper.EXTRA_ALERT_ID, -1L)
        val watcherId = intent.getLongExtra(NotificationHelper.EXTRA_WATCHER_ID, -1L)
        if (alertId > 0L) {
            deepLinkAlertId.value = alertId
            intent.removeExtra(NotificationHelper.EXTRA_ALERT_ID)
        }
        if (watcherId > 0L) {
            deepLinkWatcherId.value = watcherId
            intent.removeExtra(NotificationHelper.EXTRA_WATCHER_ID)
        }

        val widgetSection = intent.getStringExtra(ScoutWidgetUpdater.EXTRA_WIDGET_SECTION)
        if (!widgetSection.isNullOrBlank()) {
            pendingWidgetSection.value = widgetSection
            intent.removeExtra(ScoutWidgetUpdater.EXTRA_WIDGET_SECTION)
        }

        if (intent.getBooleanExtra(ScoutWidgetUpdater.EXTRA_WIDGET_NEW_WATCH, false)) {
            pendingWidgetNewWatch.value = true
            intent.removeExtra(ScoutWidgetUpdater.EXTRA_WIDGET_NEW_WATCH)
        }

        if (intent.getBooleanExtra(ScoutWidgetUpdater.EXTRA_WIDGET_START_VOICE, false)) {
            pendingWidgetVoice.value = true
            intent.removeExtra(ScoutWidgetUpdater.EXTRA_WIDGET_START_VOICE)
        }

        val extUrl = intent.getStringExtra(ScoutWidgetUpdater.EXTRA_WIDGET_EXTERNAL_URL)
        if (!extUrl.isNullOrBlank()) {
            pendingWidgetExternalUrl.value = extUrl
            intent.removeExtra(ScoutWidgetUpdater.EXTRA_WIDGET_EXTERNAL_URL)
        }

        when (intent.action) {
            Intent.ACTION_SEND -> {
                if (intent.type?.startsWith("text/") == true) {
                    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                    if (!sharedText.isNullOrBlank()) {
                        pendingSharedPayload.value = sharedText
                        intent.removeExtra(Intent.EXTRA_TEXT)
                    }
                }
            }
            Intent.ACTION_VIEW -> {
                val data = intent.data
                if (data != null && data.scheme == "scout") {
                    val keyParam = data.getQueryParameter("key") ?: data.toString()
                    pendingSharedPayload.value = keyParam
                    intent.data = null
                }
            }
        }
    }
}
