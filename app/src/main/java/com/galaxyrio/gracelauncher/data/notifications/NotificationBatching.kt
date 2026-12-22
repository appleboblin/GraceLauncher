package com.galaxyrio.gracelauncher.data.notifications

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import android.provider.Telephony
import android.telecom.TelecomManager
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Leading icon of the cards in the summary; Follow uses each app's Icon designer display mode. */
enum class NotificationIconStyle(val id: String) {
    Follow("follow"), Full("full"), Dot("dot"), Hidden("hidden")
}

/**
 * Notification batching: notifications from apps that are not allowed through are held
 * (snoozed) and delivered together at [deliveryMinutes], announced by one summary notification.
 */
data class NotificationBatchingSettings(
    val enabled: Boolean = false,
    /** Packages whose notifications are never held. null until batching is first enabled. */
    val allowedPackages: Set<String>? = null,
    /** Delivery times as minutes after midnight, sorted and distinct. */
    val deliveryMinutes: List<Int> = DefaultDeliveryMinutes,
    /** Announce each delivered batch with one notification; off delivers silently to the home screen. */
    val summaryNotification: Boolean = true,
    val iconStyle: NotificationIconStyle = NotificationIconStyle.Follow,
) {
    fun normalized() = copy(deliveryMinutes = deliveryMinutes.filter { it in 0 until MinutesPerDay }.distinct().sorted())

    fun encode(): String = normalized().let { value ->
        JSONObject().put("enabled", value.enabled)
            .put("allowedPackages", value.allowedPackages?.let { JSONArray(it.sorted()) } ?: JSONObject.NULL)
            .put("deliveryMinutes", JSONArray(value.deliveryMinutes))
            .put("summaryNotification", value.summaryNotification)
            .put("iconStyle", value.iconStyle.id)
            .toString()
    }

    companion object {
        val DefaultDeliveryMinutes = listOf(8 * 60, 12 * 60, 16 * 60, 20 * 60)

        fun decode(value: String?): NotificationBatchingSettings = runCatching {
            val json = JSONObject(value ?: return NotificationBatchingSettings())
            NotificationBatchingSettings(
                enabled = json.optBoolean("enabled", false),
                allowedPackages = json.optJSONArray("allowedPackages")?.let { array ->
                    (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }.toSet()
                },
                deliveryMinutes = json.optJSONArray("deliveryMinutes")?.let { array ->
                    (0 until array.length()).map { array.optInt(it, -1) }
                } ?: DefaultDeliveryMinutes,
                summaryNotification = json.optBoolean("summaryNotification", true),
                iconStyle = NotificationIconStyle.entries.firstOrNull { it.id == json.optString("iconStyle") }
                    ?: NotificationIconStyle.Follow,
            ).normalized()
        }.getOrDefault(NotificationBatchingSettings())
    }
}

private const val MinutesPerDay = 24 * 60

/** A delivery is never scheduled closer than this, so a snooze always has a real duration. */
internal const val MinimumHoldMillis = 60_000L

/**
 * The first delivery time strictly later than [now] + [MinimumHoldMillis], or null when there
 * are no delivery times. Times that a daylight-saving gap skips move forward with the clock.
 */
internal fun nextDelivery(now: Instant, deliveryMinutes: List<Int>, zone: ZoneId = ZoneId.systemDefault()): Instant? {
    val minutes = deliveryMinutes.filter { it in 0 until MinutesPerDay }.distinct().sorted()
    if (minutes.isEmpty()) return null
    val earliest = now.plusMillis(MinimumHoldMillis)
    val today = now.atZone(zone).toLocalDate()
    for (day in 0L..2L) {
        val date = today.plusDays(day)
        for (minute in minutes) {
            val candidate = ZonedDateTime.of(date, LocalTime.of(minute / 60, minute % 60), zone).toInstant()
            if (candidate.isAfter(earliest)) return candidate
        }
    }
    return null
}

/** The parts of the batching settings that decide what is held and when it comes out. */
internal data class DeliverySchedule(
    val enabled: Boolean,
    val deliveryMinutes: List<Int>,
    /** Apps that are not held; null until batching is first enabled. */
    val allowedPackages: Set<String>?,
)

/** Ignores settings changes that do not affect what is held or when, such as the summary or icon style. */
internal fun NotificationBatchingSettings.deliverySchedule() =
    DeliverySchedule(enabled, normalized().deliveryMinutes, allowedPackages)

/** A held notification, reduced to what applying changed settings needs to know. */
internal data class HeldNotification(
    val key: String,
    val releaseAt: Long,
    val delivered: Boolean,
    val cleared: Boolean,
    /** The app that posted it; defaults to [key], which lets tests name an app by its key. */
    val packageName: String = key,
)

/** What applying changed settings does with one held notification. */
internal sealed interface RescheduleAction {
    val key: String
    /** Snooze it again until [releaseAt] and save that time. */
    data class Move(override val key: String, val releaseAt: Long) : RescheduleAction
    /** Snooze it briefly so the system re-posts it and batching delivers it now. */
    data class Release(override val key: String) : RescheduleAction
}

/** A notification due this soon is about to be re-posted; leave it to that re-post. */
internal const val RescheduleGraceMillis = 5_000L

/**
 * What changing to [settings] at [now] does with [entries]: release entries whose app is no
 * longer held, and, when [reschedule] is set (the delivery times changed too), move the rest to
 * the next delivery under the new schedule or release them when batching is off or has no times.
 * Cleared entries wait for their own cancel re-post. Entries due within [RescheduleGraceMillis]
 * (such as the content reload after a restart) are left to that re-post too.
 */
internal fun reschedulePlan(
    entries: List<HeldNotification>,
    now: Long,
    settings: NotificationBatchingSettings,
    zone: ZoneId = ZoneId.systemDefault(),
    reschedule: Boolean = true,
): List<RescheduleAction> {
    val next = settings.takeIf { it.enabled }
        ?.let { nextDelivery(Instant.ofEpochMilli(now), it.deliveryMinutes, zone) }
        ?.toEpochMilli()
    return entries.mapNotNull { entry ->
        if (entry.cleared || entry.releaseAt <= now + RescheduleGraceMillis) return@mapNotNull null
        if (next == null || !stillHeld(entry.packageName, settings)) {
            return@mapNotNull RescheduleAction.Release(entry.key)
        }
        if (!reschedule || entry.releaseAt == next) return@mapNotNull null
        RescheduleAction.Move(entry.key, next)
    }
}

/** What releasing notifications from the batch does to its summary notification. */
internal enum class SummaryAction { None, Update, Cancel }

/**
 * The summary is cancelled once the batch is empty, and otherwise updated in place while it is
 * showing; opening the batch cancels it, so it is not brought back. A summary the user turned off
 * is cancelled too.
 */
internal fun summaryActionAfterRelease(
    batchCount: Int,
    summaryShowing: Boolean,
    summaryEnabled: Boolean,
): SummaryAction = when {
    batchCount == 0 || !summaryEnabled -> SummaryAction.Cancel
    summaryShowing -> SummaryAction.Update
    else -> SummaryAction.None
}

/** Whether notifications from [packageName] are still held, for a re-post of one that was held earlier. */
internal fun stillHeld(packageName: String, settings: NotificationBatchingSettings): Boolean =
    settings.enabled && packageName !in settings.allowedPackages.orEmpty()

/**
 * Whether the app updated a cleared notification while the system still held it. The system's
 * re-post keeps the notification's `when` (it stamps a new post time instead), so a different `when`
 * means an update. `when` can be in the future (an event's start time), so it is compared with the
 * `when` last seen, not with the time it was cleared. [seenWhen] is 0 for entries saved before it
 * was recorded; those are never treated as updated.
 */
internal fun updatedSinceCleared(seenWhen: Long, notificationWhen: Long): Boolean =
    seenWhen != 0L && notificationWhen != seenWhen

/** Whether a group member was posted in the same burst as its group summary. */
internal fun postedTogether(summaryPostTime: Long, memberPostTime: Long): Boolean =
    kotlin.math.abs(summaryPostTime - memberPostTime) <= 2_000L

/** What the listener knows about a posted notification, without reading its content. */
internal data class BatchCandidate(
    val packageName: String,
    val ownPackage: Boolean,
    val currentUser: Boolean,
    val ongoing: Boolean,
    val category: String?,
    val fullScreen: Boolean,
    val media: Boolean,
    val hasText: Boolean,
    /** A preinstalled app without a launcher icon, such as the system updater. */
    val systemComponent: Boolean = false,
)

/** Categories that must reach the user immediately whatever app posts them. */
private val AlwaysDeliveredCategories = setOf(
    Notification.CATEGORY_CALL, Notification.CATEGORY_ALARM, Notification.CATEGORY_STOPWATCH,
    Notification.CATEGORY_NAVIGATION, Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_PROGRESS,
    Notification.CATEGORY_SYSTEM, Notification.CATEGORY_SERVICE, Notification.CATEGORY_LOCATION_SHARING,
)

/** True when [candidate] should be held until the next delivery. */
internal fun shouldHold(candidate: BatchCandidate, settings: NotificationBatchingSettings): Boolean = with(candidate) {
    settings.enabled && settings.deliveryMinutes.isNotEmpty() &&
        !ownPackage && !systemComponent && currentUser && !ongoing && !fullScreen && !media && hasText &&
        category !in AlwaysDeliveredCategories &&
        packageName !in settings.allowedPackages.orEmpty()
}

/** The default SMS, phone and clock apps, allowed through when batching is first enabled. */
internal fun defaultAllowedPackages(context: Context): Set<String> = buildSet {
    runCatching { Telephony.Sms.getDefaultSmsPackage(context) }.getOrNull()?.let(::add)
    runCatching { context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage }.getOrNull()?.let(::add)
    runCatching {
        context.packageManager.resolveActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS), 0)?.activityInfo?.packageName
    }.getOrNull()?.takeIf { it != "android" }?.let(::add)
}
