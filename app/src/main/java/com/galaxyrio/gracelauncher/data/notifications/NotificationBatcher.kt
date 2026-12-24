package com.galaxyrio.gracelauncher.data.notifications

import android.app.Notification
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.annotation.MainThread
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** What the listener must do with a posted notification. */
internal sealed interface BatchDecision {
    data object Deliver : BatchDecision
    data class Hold(val durationMillis: Long) : BatchDecision
    /** A cleared notification came back at delivery time: dismiss it for good. */
    data object Cancel : BatchDecision
}

/** The delivered, uncleared batch the launcher shows. Content lives only in memory. */
data class NotificationBatchState(
    val notifications: Map<String, List<AppNotification>> = emptyMap(),
    /** Delivered notifications whose content is not in memory yet (after a launcher restart). */
    val pendingContent: Int = 0,
    val nextDelivery: Long? = null,
    /** Held notifications still waiting for their first delivery, by app. */
    val waiting: Map<String, List<AppNotification>> = emptyMap(),
    /** The newest delivery that has started to arrive, which can be before its content is known. */
    val latestDelivery: Long = 0L,
) {
    val count: Int get() = notifications.values.sumOf { it.size } + pendingContent
}

/**
 * Holds notifications by snoozing them until the next delivery time. At each delivery time the
 * system re-posts every held notification; they are snoozed again straight away (before the
 * system's delayed alert plays) and announced by one summary notification instead.
 *
 * Only identities are persisted (keys, packages, times). Notification text, icons and intents stay
 * in memory, and the system's re-post at each delivery refreshes them after a restart.
 */
@MainThread
internal class NotificationBatcher(private val now: () -> Long = System::currentTimeMillis) {
    private data class Held(
        val key: String,
        val packageName: String,
        val groupKey: String,
        val groupSummary: Boolean,
        val releaseAt: Long,
        val delivered: Boolean = false,
        val cleared: Boolean = false,
        /** When it first arrived; each re-post carries the delivery time instead. */
        val firstPosted: Long = 0L,
        /** The notification's `when` as last seen; a cleared one re-posted with another `when` was updated by its app. */
        val whenTime: Long = 0L,
    )

    /** The saved applied settings, and whether they include the allowed-app list (older saves do not). */
    private data class SavedAppliedSchedule(val schedule: DeliverySchedule, val hasPackages: Boolean)

    @Volatile var settings: NotificationBatchingSettings? = null
        private set

    /** Remembers [value] and applies a changed delivery schedule to what is still held. */
    fun updateSettings(value: NotificationBatchingSettings) {
        settings = value
        applySchedule()
    }

    private val held = linkedMapOf<String, Held>()
    /** Whether the listener is bound, so the system can be asked to re-snooze. */
    private var listenerConnected = false
    private val content = AppNotificationStore()
    /** Keys whose content is in memory (since this process started). */
    private val contentKeys = mutableSetOf<String>()
    /** Post time of each held group summary, to recognize the group members held along with it. */
    private val groupPostTimes = mutableMapOf<String, Long>()
    /** The system's snoozed notifications; set while the listener is connected. */
    var snoozedNotifications: () -> List<StatusBarNotification> = { emptyList() }
    /** Changes the system's snooze of a held notification; set while the listener is connected. */
    var resnooze: (key: String, durationMillis: Long) -> Boolean = { _, _ -> false }
    private val systemComponents = mutableMapOf<String, Boolean>()
    private var preferences: android.content.SharedPreferences? = null
    private var appContext: Context? = null
    private val handler = Handler(Looper.getMainLooper())
    private val announcement = DeliveryAnnouncement()
    private var summaryShowing = false
    private val _state = MutableStateFlow(NotificationBatchState())
    val state = _state.asStateFlow()

    /** Called once the listener service exists; restores identities saved before a restart. */
    fun attach(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        listenerConnected = false
        preferences = context.getSharedPreferences(PreferencesFile, Context.MODE_PRIVATE)
        held.clear()
        runCatching { JSONArray(preferences?.getString(HeldKey, "[]")) }.getOrNull()?.let { array ->
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val key = item.optString("key").takeIf(String::isNotEmpty) ?: continue
                held[key] = Held(key, item.optString("package"), item.optString("group"),
                    item.optBoolean("groupSummary"), item.optLong("releaseAt"),
                    item.optBoolean("delivered"), item.optBoolean("cleared"), item.optLong("firstPosted"),
                    item.optLong("whenTime"))
            }
        }
        announcement.restore(preferences?.getLong(ViewedDeliveryKey, 0L) ?: 0L)
        content.connected(emptyList(), context = context) { key -> clear(key); true }
        // Notifications waiting for a delivery time join a batch that is still unread.
        if (hasUnreadBatch()) {
            held.replaceAll { _, entry -> if (!entry.delivered && !entry.cleared) entry.copy(delivered = true) else entry }
            save()
        }
        publish()
    }

    fun connected(active: List<StatusBarNotification>) {
        summaryShowing = active.any(::isSummary)
        listenerConnected = true
        sweep()
        applySchedule()
    }

    /**
     * After a launcher restart the unread batch has no content in memory. Shorten the snooze of
     * those notifications so the system re-posts them now; the re-post path reloads their content
     * and holds them again (silently, as at a delivery time) instead of waiting for the next one.
     */
    fun reloadContent(snooze: (key: String, durationMillis: Long) -> Boolean) {
        val time = now()
        val missing = held.values.filter { it.delivered && !it.cleared && it.key !in contentKeys }
        if (missing.isEmpty()) return
        missing.forEach { entry ->
            if (snooze(entry.key, ReloadDelay)) held[entry.key] = entry.copy(releaseAt = time + ReloadDelay)
        }
        save()
        // The system never re-posts a snoozed notification that its app cancelled meanwhile (it
        // still lists it as snoozed). Whatever has not come back shortly after the reload is gone.
        val reloading = missing.map { it.key }.toSet()
        handler.postDelayed({
            val gone = held.keys.filter { it in reloading && it !in contentKeys }
            if (gone.isNotEmpty()) {
                gone.forEach { held.remove(it); content.removed(it) }
                save(); publish()
                if (state.value.count == 0) cancelSummary()
            }
        }, ReloadDelay + ReloadGrace)
    }

    /**
     * Applies a changed hold list or delivery schedule to everything still held: releases
     * notifications whose app is no longer held, and moves the rest to the next delivery under the
     * new schedule, or releases them when batching is off or has no times. The applied settings are
     * saved, so a change made while the listener was away is applied on reconnect and emissions for
     * unrelated settings do nothing.
     */
    private fun applySchedule() {
        val current = settings ?: return
        if (preferences == null) return
        val schedule = current.deliverySchedule()
        val saved = readAppliedSchedule()
        if (saved == null) {
            // First run with this version: already-held notifications already follow this schedule.
            saveAppliedSchedule(schedule)
            return
        }
        var applied = saved.schedule
        if (!saved.hasPackages) {
            // Saved before the hold list was tracked: adopt today's list, so only later changes release.
            applied = applied.copy(allowedPackages = schedule.allowedPackages)
            saveAppliedSchedule(applied)
        }
        if (applied == schedule) return
        if (!listenerConnected) return
        val time = now()
        val scheduleChanged = applied.enabled != schedule.enabled || applied.deliveryMinutes != schedule.deliveryMinutes
        val plan = reschedulePlan(held.values.map {
            HeldNotification(it.key, it.releaseAt, it.delivered, it.cleared, packageName = it.packageName)
        }, time, current, reschedule = scheduleChanged)
        var changed = false
        var failed = false
        plan.forEach { action ->
            when (action) {
                is RescheduleAction.Move -> if (resnooze(action.key, action.releaseAt - time)) {
                    held[action.key]?.let { held[action.key] = it.copy(releaseAt = action.releaseAt) }
                    changed = true
                } else failed = true
                is RescheduleAction.Release -> if (resnooze(action.key, ReleaseDelay)) {
                    held[action.key]?.let { held[action.key] = it.copy(releaseAt = time + ReleaseDelay) }
                    changed = true
                } else failed = true
            }
        }
        if (changed) { save(); publish() }
        // A failed snooze keeps the old release time; leave the schedule unapplied so a reconnect
        // or the next settings emission tries again.
        if (!failed) saveAppliedSchedule(schedule)
    }

    private fun readAppliedSchedule(): SavedAppliedSchedule? {
        val saved = preferences?.getString(AppliedScheduleKey, null) ?: return null
        return runCatching {
            val json = JSONObject(saved)
            val minutes = json.optJSONArray("deliveryMinutes") ?: return@runCatching null
            val packages = json.optJSONArray("allowedPackages")
            SavedAppliedSchedule(
                DeliverySchedule(
                    enabled = json.optBoolean("enabled"),
                    deliveryMinutes = (0 until minutes.length()).map { minutes.getInt(it) },
                    allowedPackages = packages?.let { array ->
                        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }.toSet()
                    },
                ),
                hasPackages = json.has("allowedPackages"),
            )
        }.getOrNull()
    }

    private fun saveAppliedSchedule(schedule: DeliverySchedule) {
        preferences?.edit {
            putString(AppliedScheduleKey, JSONObject().put("enabled", schedule.enabled)
                .put("allowedPackages", schedule.allowedPackages?.let { JSONArray(it.sorted()) } ?: JSONObject.NULL)
                .put("deliveryMinutes", JSONArray(schedule.deliveryMinutes)).toString())
        }
    }

    /** Decides before any other work, so a snooze lands before the system's delayed alert. */
    fun decide(sbn: StatusBarNotification): BatchDecision {
        val settings = settings ?: return BatchDecision.Deliver
        val time = now()
        announcement.forgetAfter(time + RepostTolerance)
        val existing = held[sbn.key]
        if (existing != null && existing.cleared && updatedSinceCleared(existing.whenTime, sbn.notification.`when`)) {
            // The app updated it while the system still held the cleared copy: it's a new notification.
            held.remove(sbn.key); save()
            return decide(sbn)
        }
        if (existing != null && time >= existing.releaseAt - RepostTolerance) {
            // The system's re-post at delivery time.
            if (existing.cleared) {
                held.remove(sbn.key); save()
                return BatchDecision.Cancel
            }
            val next = settings.takeIf { stillHeld(sbn.packageName, it) && !isSystemComponent(sbn.packageName) }
                ?.let { nextDelivery(Instant.ofEpochMilli(time), it.deliveryMinutes) }
            if (next == null) {
                // Batching was turned off, or this app is never or no longer held: let it through as a normal notification.
                held.remove(sbn.key); save(); content.removed(sbn.key); publish()
                refreshSummary()
                return BatchDecision.Deliver
            }
            if (!existing.delivered) announcement.delivered(existing.releaseAt, announce = !existing.groupSummary)
            held[sbn.key] = existing.copy(releaseAt = next.toEpochMilli(), delivered = true, whenTime = sbn.notification.`when`)
            save()
            return BatchDecision.Hold(next.toEpochMilli() - time)
        }
        if (!shouldHold(candidate(sbn), settings)) return BatchDecision.Deliver
        val next = nextDelivery(Instant.ofEpochMilli(time), settings.deliveryMinutes) ?: return BatchDecision.Deliver
        // While the delivered batch has anything uncleared, new notifications join it straight away
        // (still held, silently). Once everything is cleared they wait for the next delivery time.
        // An app updating a notification that is already in the unread batch (apps update their
        // group summary with every new message) keeps it there instead of sending it back to wait.
        val stillUnread = existing != null && existing.delivered && !existing.cleared
        held[sbn.key] = Held(sbn.key, sbn.packageName, sbn.groupKey,
            sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0, next.toEpochMilli(),
            delivered = stillUnread || hasUnreadBatch(), firstPosted = sbn.postTime, whenTime = sbn.notification.`when`)
        save()
        return BatchDecision.Hold(next.toEpochMilli() - time)
    }

    /** After a successful snooze: keep the content in memory and settle the batch shortly. */
    fun held(sbn: StatusBarNotification) {
        content.posted(sbn)
        contentKeys += sbn.key
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) groupPostTimes[sbn.key] = sbn.postTime
        handler.removeCallbacks(settle)
        handler.postDelayed(settle, SettleDelay)
        publish()
    }

    /** A snooze failed (for example the listener lost its binding): forget the notification. */
    fun holdFailed(key: String) {
        if (held.remove(key) != null) { save(); content.removed(key); publish() }
    }

    fun removed(sbn: StatusBarNotification) {
        if (isSummary(sbn)) summaryShowing = false
    }

    fun disconnected() {
        listenerConnected = false
        snoozedNotifications = { emptyList() }
        resnooze = { _, _ -> false }
        handler.removeCallbacks(settle)
    }

    fun open(context: Context, key: String, revision: Long): Boolean {
        val opened = content.open(context, key, revision)
        if (opened) clear(key)
        return opened
    }

    fun clear(key: String) {
        val entry = held[key] ?: return
        val time = now()
        held[key] = dismissed(entry, time)
        // A group summary goes with its last child, as it would in the shade.
        held.values.filter {
            it.groupSummary && !it.cleared && it.packageName == entry.packageName && it.groupKey == entry.groupKey &&
                held.values.none { child -> !child.groupSummary && !child.cleared &&
                    child.packageName == it.packageName && child.groupKey == it.groupKey }
        }.forEach { held[it.key] = dismissed(it, time) }
        save()
        content.removed(key)
        publish()
        if (state.value.count == 0) cancelSummary()
    }

    /**
     * Clears the delivered batch and marks it read in the apps that offer that action;
     * notifications still waiting for their first delivery stay held.
     */
    fun clearAll() {
        val time = now()
        held.replaceAll { key, entry ->
            if (entry.delivered) {
                if (!entry.cleared) content.markAsRead(key)
                content.removed(key)
                if (entry.cleared) entry else dismissed(entry, time)
            } else entry
        }
        save()
        publish()
        cancelSummary()
    }

    /**
     * The batch is on screen: the summary notification goes away, the list stays. The rest of the
     * same delivery does not bring the summary back.
     */
    fun seen() {
        val before = announcement.viewedDelivery
        announcement.viewed()
        if (announcement.viewedDelivery != before) preferences?.edit { putLong(ViewedDeliveryKey, announcement.viewedDelivery) }
        cancelSummary()
    }

    /**
     * Runs once a burst of re-posts has settled. New deliveries post the summary (one alert); an
     * unread summary is updated in place without alerting again.
     */
    private val settle = Runnable {
        recoverGroupMembers()
        sweep()
        val context = appContext ?: return@Runnable
        val batch = state.value
        if (batch.count == 0 || settings?.summaryNotification == false) {
            if (summaryShowing) cancelSummary()
        } else if (announcement.pending || summaryShowing) {
            NotificationBatchSummary.show(context, batch.count, batch.notifications.keys.map { appLabel(context, it) })
            summaryShowing = true
        }
        announcement.settled()
    }

    /**
     * Snoozing a group summary makes the system snooze the whole group. A member posted just after
     * its summary is then held without the listener ever seeing it, so read it back from the system.
     * Members that their app cancelled earlier are still listed, but with an older post time.
     */
    private fun recoverGroupMembers() {
        if (groupPostTimes.isEmpty()) return
        val groups = held.values.filter { it.groupSummary && !it.cleared && it.key in groupPostTimes }
        val snoozed = if (groups.isEmpty()) emptyList() else runCatching { snoozedNotifications() }.getOrDefault(emptyList())
        var recovered = false
        snoozed.forEach { sbn ->
            if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return@forEach
            val group = groups.firstOrNull { it.packageName == sbn.packageName && it.groupKey == sbn.groupKey } ?: return@forEach
            if (!postedTogether(groupPostTimes.getValue(group.key), sbn.postTime)) return@forEach
            val existing = held[sbn.key]
            if (existing != null && (existing.cleared || (existing.releaseAt >= group.releaseAt && sbn.key in contentKeys))) return@forEach
            if (existing != null && !existing.delivered && group.delivered) announcement.delivered(existing.releaseAt)
            held[sbn.key] = existing?.copy(releaseAt = group.releaseAt, delivered = existing.delivered || group.delivered, whenTime = sbn.notification.`when`)
                ?: Held(sbn.key, sbn.packageName, sbn.groupKey, groupSummary = false, releaseAt = group.releaseAt,
                    delivered = group.delivered, firstPosted = sbn.postTime, whenTime = sbn.notification.`when`)
            content.posted(sbn)
            contentKeys += sbn.key
            recovered = true
        }
        groupPostTimes.clear()
        if (recovered) { save(); publish() }
    }

    /**
     * Marks [entry] cleared and has the system re-post it shortly, so [decide] cancels it now. Left
     * snoozed until the next delivery, the system would swallow the app's updates to it meanwhile.
     */
    private fun dismissed(entry: Held, time: Long): Held {
        val releaseAt = if (resnooze(entry.key, ClearDelay)) time + ClearDelay else entry.releaseAt
        return entry.copy(cleared = true, releaseAt = releaseAt)
    }

    /**
     * Opening the batch does not read it; only clearing does. Group summaries count too: when an
     * app removes the individual notifications of a group, its summary is what the list shows.
     */
    private fun hasUnreadBatch() = held.values.any { it.delivered && !it.cleared }

    /** Held notifications that missed their re-post were cancelled by their app while snoozed. */
    private fun sweep() {
        val stale = now() - StaleAfter
        val removed = held.values.filter { it.releaseAt < stale }.map { it.key }
        if (removed.isEmpty()) return
        removed.forEach { held.remove(it); content.removed(it) }
        save(); publish()
    }

    /** Keeps the batch summary in step when released notifications leave the batch. */
    private fun refreshSummary() {
        val context = appContext ?: return
        val batch = state.value
        when (summaryActionAfterRelease(batch.count, summaryShowing, settings?.summaryNotification != false)) {
            SummaryAction.Cancel -> cancelSummary()
            SummaryAction.Update -> {
                NotificationBatchSummary.show(context, batch.count, batch.notifications.keys.map { appLabel(context, it) })
                summaryShowing = true
            }
            SummaryAction.None -> Unit
        }
    }

    private fun cancelSummary() {
        appContext?.let(NotificationBatchSummary::cancel)
        summaryShowing = false
    }

    private fun publish() {
        val delivered = held.values.filter { it.delivered && !it.cleared }
        fun select(entries: List<Held>): Map<String, List<AppNotification>> {
            val firstPosted = entries.associate { it.key to it.firstPosted }
            return content.state.value.mapValues { (_, list) ->
                list.mapNotNull { notification ->
                    firstPosted[notification.key]?.let { time ->
                        if (time > 0) notification.copy(postedAt = time) else notification
                    }
                }.sortedByDescending { it.postedAt }
            }.filterValues { it.isNotEmpty() }
        }
        val shown = select(delivered)
        val waiting = select(held.values.filter { !it.delivered && !it.cleared })
        val shownKeys = shown.values.flatten().map { it.key }.toSet()
        val missing = delivered.count { !it.groupSummary && it.key !in shownKeys }
        _state.value = NotificationBatchState(shown, missing,
            held.values.filter { !it.cleared }.minOfOrNull { it.releaseAt }, waiting, announcement.latestDelivery)
    }

    private fun save() {
        val array = JSONArray()
        held.values.forEach {
            array.put(JSONObject().put("key", it.key).put("package", it.packageName).put("group", it.groupKey)
                .put("groupSummary", it.groupSummary).put("releaseAt", it.releaseAt)
                .put("delivered", it.delivered).put("cleared", it.cleared).put("firstPosted", it.firstPosted)
                .put("whenTime", it.whenTime))
        }
        preferences?.edit { putString(HeldKey, array.toString()) }
    }

    private fun isSummary(sbn: StatusBarNotification) =
        sbn.packageName == appContext?.packageName && sbn.id == NotificationBatchSummary.NotificationId

    private fun candidate(sbn: StatusBarNotification): BatchCandidate {
        val notification = sbn.notification
        val extras = notification.extras
        return BatchCandidate(
            packageName = sbn.packageName,
            ownPackage = sbn.packageName == appContext?.packageName,
            currentUser = sbn.user == Process.myUserHandle(),
            ongoing = sbn.isOngoing || notification.flags and Notification.FLAG_FOREGROUND_SERVICE != 0,
            category = notification.category,
            fullScreen = notification.fullScreenIntent != null,
            media = extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true,
            hasText = extras != null && notification.visibility != Notification.VISIBILITY_SECRET && (
                !extras.getCharSequence(Notification.EXTRA_TITLE).isNullOrBlank() ||
                    !extras.getCharSequence(Notification.EXTRA_TEXT).isNullOrBlank() ||
                    !extras.getCharSequence(Notification.EXTRA_BIG_TEXT).isNullOrBlank() ||
                    extras.containsKey(Notification.EXTRA_MESSAGES)),
            systemComponent = isSystemComponent(sbn.packageName),
        )
    }

    /** Cached, because the decision must land before the system's delayed alert. */
    private fun isSystemComponent(packageName: String): Boolean {
        val pm = appContext?.packageManager ?: return false
        return systemComponents.getOrPut(packageName) {
            runCatching {
                pm.getApplicationInfo(packageName, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0 &&
                    pm.getLaunchIntentForPackage(packageName) == null
            }.getOrDefault(false)
        }
    }

    private fun appLabel(context: Context, packageName: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault(packageName)

    private companion object {
        const val PreferencesFile = "notification_batching"
        const val HeldKey = "held"
        const val AppliedScheduleKey = "applied_schedule"
        const val ViewedDeliveryKey = "viewed_delivery"
        /** Re-posts arrive at the end of the snooze; allow for alarm skew. */
        const val RepostTolerance = 5_000L
        /** Re-posts for one delivery arrive within a second; announce once they settle. */
        const val SettleDelay = 2_000L
        /** How soon the system re-posts notifications whose content is reloaded after a restart. */
        const val ReloadDelay = 3_000L
        const val ReloadGrace = 12_000L
        /** How soon the system re-posts a cleared notification so it can be cancelled. */
        const val ClearDelay = 1_000L
        /** How soon the system re-posts a notification that is released now. */
        const val ReleaseDelay = 1_000L
        /** A held notification not re-posted this long after its delivery was cancelled by its app. */
        const val StaleAfter = 10 * 60_000L
    }
}

internal val notificationBatcher = NotificationBatcher()
