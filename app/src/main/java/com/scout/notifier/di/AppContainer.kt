package com.scout.notifier.di

import android.content.Context
import com.scout.notifier.data.db.ScoutDatabase
import com.scout.notifier.data.gemini.GeminiClient
import com.scout.notifier.data.gemini.MarketplaceExtractor
import com.scout.notifier.data.prefs.SettingsStore
import com.scout.notifier.data.repository.ScoutRepository
import com.scout.notifier.notification.NotificationHelper
import com.scout.notifier.rss.ScoutRssManager
import com.scout.notifier.update.AppUpdateManager
import com.scout.notifier.voice.ScoutVoiceSessionManager
import com.scout.notifier.worker.WatcherCheckEngine

class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val database: ScoutDatabase by lazy {
        ScoutDatabase.getInstance(appContext)
    }

    val settingsStore: SettingsStore by lazy {
        SettingsStore.getInstance(appContext)
    }

    val repository: ScoutRepository by lazy {
        ScoutRepository(database)
    }

    val marketplaceExtractor: MarketplaceExtractor by lazy {
        MarketplaceExtractor()
    }

    val geminiClient: GeminiClient by lazy {
        GeminiClient(
            settingsStore = settingsStore,
            marketplaceExtractor = marketplaceExtractor
        )
    }

    val notificationHelper: NotificationHelper by lazy {
        NotificationHelper(appContext)
    }

    val rssManager: ScoutRssManager by lazy {
        ScoutRssManager(
            appContext = appContext,
            db = database,
            settingsStore = settingsStore
        )
    }

    val checkEngine: WatcherCheckEngine by lazy {
        WatcherCheckEngine(
            appContext = appContext,
            db = database,
            settingsStore = settingsStore,
            geminiClient = geminiClient,
            notificationHelper = notificationHelper,
            rssManager = rssManager
        )
    }

    val appUpdateManager: AppUpdateManager by lazy {
        AppUpdateManager(appContext)
    }

    val voiceSessionManager: ScoutVoiceSessionManager by lazy {
        ScoutVoiceSessionManager(
            appContext = appContext,
            geminiClient = geminiClient,
            repository = repository,
            settingsStore = settingsStore
        )
    }
}
