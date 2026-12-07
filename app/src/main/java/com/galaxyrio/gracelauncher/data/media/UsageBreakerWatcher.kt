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
    private var owner: Context? = null

    /** Starts watching for [service]; a later start, from another listener instance, takes over. */
    @Synchronized
    fun start(service: Context) {
        job?.cancel()
        owner = service
        val appContext = service.applicationContext
        job = scope.launch {
            LauncherDatabase.getInstance(appContext).settingsDao().observeSettings()
                .map { DigitalWellbeingSettings.decode(it?.digitalWellbeingJson).breaker }.distinctUntilChanged()
                .collectLatest { watchUsageBreaker(appContext, it, history) }
        }
    }

    /**
     * Stops watching only if [service] is the one that started it. When the system rebinds the
     * listener, the old instance can be destroyed after the new one has already started.
     */
    @Synchronized
    fun stop(service: Context) {
        if (owner !== service) return
        job?.cancel()
        job = null
        owner = null
    }
}

internal val usageBreakerWatcher = UsageBreakerWatcher()
