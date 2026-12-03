package com.galaxyrio.gracelauncher.data

import android.content.ComponentName

const val HomeContentKey = "com.galaxyrio.gracelauncher/home-content"
fun homeContentOwner() = LauncherApp(requireNotNull(ComponentName.unflattenFromString(HomeContentKey)), "Home", null)

enum class GraceWidget(val key: String) {
    ClockCalendar("grace:clock-calendar"), Media("grace:media"), Baseline("grace:baseline"),
    Notifications("grace:notifications");

    fun enabled(settings: LauncherSettings): Boolean = when (this) {
        ClockCalendar -> settings.homeLayout.clockCalendarEnabled &&
            (settings.clockEnabled || settings.calendarAgenda || settings.weatherEnabled || settings.calendar.tasksOrg.enabled)
        Media -> settings.mediaPlayer
        Baseline -> settings.homeLayout.baselineEnabled
        Notifications -> settings.notificationBatching.enabled && settings.homeLayout.notificationsEnabled
    }

    fun setEnabled(settings: LauncherSettings, value: Boolean): LauncherSettings = when (this) {
        ClockCalendar -> {
            val restoreParts = value && !settings.clockEnabled && !settings.calendarAgenda && !settings.weatherEnabled && !settings.calendar.tasksOrg.enabled
            settings.copy(
                homeLayout = settings.homeLayout.copy(clockCalendarEnabled = value),
                clockEnabled = settings.clockEnabled || restoreParts,
                calendarAgenda = settings.calendarAgenda || restoreParts,
            )
        }
        Media -> settings.copy(mediaPlayer = value)
        Baseline -> settings.copy(homeLayout = settings.homeLayout.copy(baselineEnabled = value))
        Notifications -> settings.copy(homeLayout = settings.homeLayout.copy(notificationsEnabled = value))
    }

    companion object {
        fun fromKey(key: String) = entries.firstOrNull { it.key == normalizedGraceWidgetKey(key) }
    }
}

private fun normalizedGraceWidgetKey(key: String): String = when (key) {
    "grace:clock", "grace:calendar" -> GraceWidget.ClockCalendar.key
    else -> key
}

/** Collapse the old separate clock/calendar slots at their first position. */
internal fun normalizeHomeOrder(keys: List<String>): List<String> = keys.map(::normalizedGraceWidgetKey).distinct()

/** Keep the legacy widget/favorites arrangement; calendar order is now internal to the combined widget. */
internal fun legacyHomeOrder(settings: LauncherSettings): List<String> = buildList {
    add(GraceWidget.ClockCalendar.key)
    add(GraceWidget.Baseline.key)
    if (settings.homeLayout.hasWidget) add("widget:${settings.homeLayout.widgetId}")
    add(GraceWidget.Media.key)
}

internal fun orderedHomeItems(settings: LauncherSettings, favorites: List<String>, widgets: List<PopupItem>): List<PopupItem> {
    val legacy = settings.homeLayout.takeIf { it.hasWidget }?.let { PopupItem("widget:${it.widgetId}", it) }
    val contents = buildList {
        GraceWidget.entries.filter { it.enabled(settings) }.forEach { add(PopupItem(it.key)) }
        if (legacy != null) add(legacy)
        addAll(widgets.filter { it.widget != null })
        addAll(favorites.map { PopupItem(it) })
    }.associateBy { it.key }
    val order = placeNotificationsBeforeFavorites(settings.homeLayout.homeOrder ?: legacyHomeOrder(settings))
    return normalizeHomeOrder(order + contents.keys).mapNotNull(contents::get)
}

/**
 * The notification block starts directly above the favorites, wherever they begin, until the
 * user moves it. Keys that are not built-in blocks or widgets are favorites.
 */
internal fun placeNotificationsBeforeFavorites(order: List<String>): List<String> {
    val key = GraceWidget.Notifications.key
    if (key in order) return order
    val firstFavorite = order.indexOfFirst { !it.startsWith("grace:") && !it.startsWith("widget:") }
    return if (firstFavorite < 0) order + key else order.toMutableList().apply { add(firstFavorite, key) }
}

/** Both feature banners and the homepage editor use this same activation rule. */
internal fun synchronizeGraceWidgetOrder(previous: LauncherSettings, next: LauncherSettings): LauncherSettings {
    val partActivated = (!previous.clockEnabled && next.clockEnabled) ||
        (!previous.calendarAgenda && next.calendarAgenda) || (!previous.weatherEnabled && next.weatherEnabled) ||
        (!previous.calendar.tasksOrg.enabled && next.calendar.tasksOrg.enabled)
    val activated = if (partActivated) next.copy(homeLayout = next.homeLayout.copy(clockCalendarEnabled = true)) else next
    val newlyEnabled = GraceWidget.entries.filter { !it.enabled(previous) && it.enabled(activated) }
    // Newly enabled blocks go first, except notifications, which go directly above the favorites.
    val added = newlyEnabled.filter { it != GraceWidget.Notifications }.map { it.key }
    val base = (activated.homeLayout.homeOrder ?: legacyHomeOrder(previous)).let { order ->
        if (GraceWidget.Notifications in newlyEnabled) placeNotificationsBeforeFavorites(order) else order
    }
    val order = if (newlyEnabled.isEmpty()) activated.homeLayout.homeOrder?.let(::normalizeHomeOrder)
        else normalizeHomeOrder(added + base)
    return activated.copy(homeLayout = activated.homeLayout.copy(homeOrder = order))
}

/** Keep temporarily unavailable favorites in place when reordering the visible mixed list. */
internal fun mergeHomeOrder(requested: List<String>, previous: List<String>): List<String> {
    val order = normalizeHomeOrder(requested)
    val moving = order.toSet()
    val replacements = order.iterator()
    return (normalizeHomeOrder(previous).map { if (it in moving && replacements.hasNext()) replacements.next() else it } +
        replacements.asSequence().toList()).distinct()
}
