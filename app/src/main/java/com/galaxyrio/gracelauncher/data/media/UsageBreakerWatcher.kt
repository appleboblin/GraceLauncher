package com.galaxyrio.gracelauncher.data.media

import android.content.Context
import com.galaxyrio.gracelauncher.data.DigitalWellbeingSettings
import com.galaxyrio.gracelauncher.data.LauncherDatabase
import com.galaxyrio.gracelauncher.data.UsageBreakerHistory
import com.galaxyrio.gracelauncher.data.watchUsageBreaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Runs usage breaker reminders while the notification listener is bound. That binding keeps
 * running while other apps are in use, which is when reminders are due.
 */
internal class UsageBreakerWatcher {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val history = UsageBreakerHistory()
    private var job: Job? = null

    @Synchronized
    fun start(context: Context) {
        job?.cancel()
        val appContext = context.applicationContext
        job = scope.launch {
            LauncherDatabase.getInstance(appContext).settingsDao().observeSettings()
                .map { DigitalWellbeingSettings.decode(it?.digitalWellbeingJson).breaker }.distinctUntilChanged()
                .collectLatest { watchUsageBreaker(appContext, it, history) }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
    }
}

internal val usageBreakerWatcher = UsageBreakerWatcher()
