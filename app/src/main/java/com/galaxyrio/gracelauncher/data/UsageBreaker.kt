package com.galaxyrio.gracelauncher.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.galaxyrio.gracelauncher.MainActivity
import com.galaxyrio.gracelauncher.R
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** Reminds about time spent in the selected apps. Never blocks or closes them. */
data class UsageBreakerSettings(
    val enabled: Boolean = false,
    val packages: Set<String> = emptySet(),
    /** Minutes of screen time per app and day that trigger a reminder, sorted and distinct. */
    val minutes: List<Int> = DefaultUsageBreakerMinutes,
    /** Reminders still pop up and vibrate when Do Not Disturb lets priority notifications through. */
    val showDuringDnd: Boolean = false,
) {
    fun normalized() = copy(minutes = minutes.filter { it in UsageBreakerMinuteRange }.distinct().sorted())

    internal fun toJson(): JSONObject = JSONObject().put("enabled", enabled).put("packages", JSONArray(packages.sorted()))
        .put("minutes", JSONArray(normalized().minutes)).put("showDuringDnd", showDuringDnd)

    companion object {
        internal fun fromJson(json: JSONObject?): UsageBreakerSettings {
            val packages = json?.optJSONArray("packages") ?: JSONArray()
            val minutes = json?.optJSONArray("minutes")
            return UsageBreakerSettings(json?.optBoolean("enabled", false) == true,
                (0 until packages.length()).map(packages::optString).filter(String::isNotEmpty).toSet(),
                if (minutes == null) DefaultUsageBreakerMinutes else (0 until minutes.length()).map { minutes.optInt(it) },
                json?.optBoolean("showDuringDnd", false) == true).normalized()
        }
    }
}

/** Increasingly far apart, so heavy use does not become a stream of notifications. */
internal val DefaultUsageBreakerMinutes = listOf(5, 10, 20, 30, 45, 60, 90, 120, 180, 240)
internal val UsageBreakerMinuteRange = 1..12 * 60

internal data class UsageReminder(val packageName: String, val minutes: Int)

/** Reminders already shown today, by package. Outlives settings changes, so editing does not repeat them. */
internal class UsageBreakerHistory {
    var day = 0L
        private set
    /** Whether this process may have shown reminders before it was restarted. */
    var restarted = true
    val reminded = mutableMapOf<String, Int>()

    fun startDay(start: Long) {
        if (day == start) return
        day = start
        reminded.clear()
    }
}

/** Pure event reducer: total foreground time of each selected package since [dayStart]. */
internal class UsageBreakerTracker(
    private val packages: Set<String>,
    private val minutes: List<Int> = DefaultUsageBreakerMinutes,
    val dayStart: Long = 0L,
    private val reminded: MutableMap<String, Int> = mutableMapOf(),
) {
    private val totals = mutableMapOf<String, Long>()
    /** Resumed activities by package; split-screen can show more than one package at once. */
    private val active = mutableMapOf<String, MutableSet<String>>()
    private val since = mutableMapOf<String, Long>()

    fun resume(pkg: String, activityName: String, time: Long) {
        if (pkg !in packages) return
        val activities = active.getOrPut(pkg) { mutableSetOf() }
        if (activities.isEmpty()) since[pkg] = time
        activities.add(activityName)
    }

    fun pause(pkg: String, activityName: String, time: Long) {
        // Moving between two activities of one app may report the old one last.
        val activities = active[pkg] ?: return
        if (!activities.remove(activityName)) return
        if (activities.isEmpty()) {
            active.remove(pkg)
            close(pkg, time)
        }
    }

    fun stop(time: Long) {
        since.keys.toList().forEach { close(it, time) }
        active.clear()
    }

    private fun close(pkg: String, time: Long) {
        val from = since.remove(pkg) ?: return
        totals[pkg] = (totals[pkg] ?: 0L) + (time - maxOf(from, dayStart)).coerceAtLeast(0)
    }

    /** The newest reminder reached by an app in use. Mark it with [shown] once it is posted. */
    fun due(now: Long): UsageReminder? {
        for (pkg in active.keys) {
            val reached = reached(used(pkg, now))
            if (reached > (reminded[pkg] ?: 0)) return UsageReminder(pkg, reached)
        }
        return null
    }

    /** Records a reminder that was actually posted, so it is not repeated. */
    fun shown(reminder: UsageReminder) {
        reminded[reminder.packageName] = maxOf(reminded[reminder.packageName] ?: 0, reminder.minutes)
    }

    /** After a restart, do not repeat reminders that were already reached. */
    fun skipReached(now: Long) {
        (totals.keys + active.keys).forEach { reminded[it] = reached(used(it, now)) }
    }

    /** Time left until the first app in use reaches its next reminder. */
    fun untilNext(now: Long): Long? = active.keys.mapNotNull { pkg ->
        val used = used(pkg, now)
        minutes.map { it * 60_000L }.firstOrNull { it > used }?.minus(used)
    }.minOrNull()

    private fun used(pkg: String, now: Long): Long {
        val start = since[pkg] ?: return totals[pkg] ?: 0L
        return (totals[pkg] ?: 0L) + (now - maxOf(start, dayStart)).coerceAtLeast(0)
    }
    private fun reached(used: Long) = minutes.lastOrNull { it * 60_000L <= used } ?: 0
}

/** Runs until cancelled. Only reads usage events while the screen is on, and never wakes the device. */
internal suspend fun watchUsageBreaker(context: Context, settings: UsageBreakerSettings, history: UsageBreakerHistory) {
    if (!settings.enabled || settings.packages.isEmpty() || settings.minutes.isEmpty()) {
        history.restarted = false
        return
    }
    val usage = context.getSystemService(UsageStatsManager::class.java) ?: return
    val power = context.getSystemService(PowerManager::class.java) ?: return
    val access = UsageRepository.get(context)
    var tracker: UsageBreakerTracker? = null
    var cursor = 0L
    while (true) {
        var wait = CheckMillis
        if (power.isInteractive && access.hasAccess()) {
            // Events are recorded slightly after they happen; leave the newest for the next check.
            val end = System.currentTimeMillis() - EventDelayMillis
            val zone = ZoneId.systemDefault()
            val dayStart = Instant.ofEpochMilli(end).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
            history.startDay(dayStart)
            val active = tracker?.takeIf { it.dayStart == dayStart && end >= cursor }
                // One previous day supplies the app that was already open at midnight.
                ?: UsageBreakerTracker(settings.packages, settings.minutes, dayStart, history.reminded)
                    .also { cursor = dayStart - 86_400_000L }
            if (active.read(usage, cursor, end)) {
                tracker = active
                cursor = end
                if (history.restarted) active.skipReached(end)
                history.restarted = false
                active.due(end)?.let { reminder ->
                    // Leave it due when notifications are off, so it is not lost.
                    if (UsageBreakerNotification.show(context, reminder, settings.showDuringDnd)) active.shown(reminder)
                }
                active.untilNext(end)?.let { wait = minOf(wait, it + 1_000L) }
            } else tracker = null
        }
        delay(wait)
    }
}

private const val CheckMillis = 15_000L
private const val EventDelayMillis = 2_000L

private fun UsageBreakerTracker.read(usage: UsageStatsManager, from: Long, to: Long): Boolean = runCatching {
    val events = usage.queryEvents(from, to) ?: return false
    val event = UsageEvents.Event()
    while (events.hasNextEvent()) {
        events.getNextEvent(event)
        val pkg = event.packageName.orEmpty()
        val activity = event.className.orEmpty()
        when (event.eventType) {
            UsageEvents.Event.ACTIVITY_RESUMED -> resume(pkg, activity, event.timeStamp)
            UsageEvents.Event.ACTIVITY_PAUSED -> pause(pkg, activity, event.timeStamp)
            UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.DEVICE_SHUTDOWN -> stop(event.timeStamp)
        }
    }
}.isSuccess

private object UsageBreakerNotification {
    private const val NotificationId = 0x7562
    private const val GroupSummaryId = 0x7563
    private const val GroupKey = "usage_breaker"
    private const val ChannelId = "usage_breaker_reminders"
    // A separate channel, because Android lets an app set Do Not Disturb bypass only when it creates a channel.
    private const val DndChannelId = "usage_breaker_reminders_dnd"

    /** Returns whether the reminder was posted; a blocked notification must stay due. */
    fun show(context: Context, reminder: UsageReminder, showDuringDnd: Boolean): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val channelId = if (showDuringDnd) DndChannelId else ChannelId
        // High importance shows it over the app in use. A short vibration, no sound.
        manager.createNotificationChannel(NotificationChannel(channelId, context.getString(
            if (showDuringDnd) R.string.usage_breaker_dnd_channel else R.string.usage_breaker), NotificationManager.IMPORTANCE_HIGH).apply {
            description = context.getString(R.string.usage_breaker_summary)
            setSound(null, null)
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 200)
            // Honoured while Grace has notification access, which also grants Do Not Disturb access.
            setBypassDnd(showDuringDnd)
        })
        val label = runCatching {
            context.packageManager.run { getApplicationLabel(getApplicationInfo(reminder.packageName, 0)).toString() }
        }.getOrDefault(reminder.packageName)
        val home = PendingIntent.getActivity(context, NotificationId,
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setClass(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ms_hourglass_empty)
            .setContentTitle(context.getString(R.string.usage_breaker_title, usageBreakerDuration(reminder.minutes), label))
            .setContentText(context.getString(R.string.usage_breaker_text))
            .setContentIntent(home)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setGroup(GroupKey)
            .build()
        // Android 16 bundles an app's ungrouped notifications as soon as there are two, and tapping
        // that bundle opens Grace's settings. A group of its own keeps the reminder out of it, but
        // only with a summary: a group without one is bundled as well. With a single reminder in the
        // group the system shows just the reminder. The summary goes first and never alerts.
        val groupSummary = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ms_hourglass_empty)
            .setContentTitle(context.getString(R.string.usage_breaker))
            .setContentIntent(home)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setGroup(GroupKey)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .build()
        return runCatching {
            manager.notify(GroupSummaryId, groupSummary)
            manager.notify(NotificationId, notification)
        }.isSuccess
    }

}

/** Localized, for example "1 hour, 30 minutes". */
internal fun usageBreakerDuration(minutes: Int): String {
    val parts = listOfNotNull((minutes / 60).takeIf { it > 0 }?.let { Measure(it, MeasureUnit.HOUR) },
        (minutes % 60).takeIf { it > 0 }?.let { Measure(it, MeasureUnit.MINUTE) })
    return MeasureFormat.getInstance(Locale.getDefault(), MeasureFormat.FormatWidth.WIDE).formatMeasures(*parts.toTypedArray())
}
