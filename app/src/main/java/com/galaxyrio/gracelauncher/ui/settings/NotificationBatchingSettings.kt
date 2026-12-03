package com.galaxyrio.gracelauncher.ui.settings

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.galaxyrio.gracelauncher.R
import com.galaxyrio.gracelauncher.data.IconDisplayStyle
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.notifications.AppNotification
import com.galaxyrio.gracelauncher.data.notifications.NotificationBatchingSettings
import com.galaxyrio.gracelauncher.data.notifications.NotificationIconStyle
import com.galaxyrio.gracelauncher.ui.LauncherActions
import com.galaxyrio.gracelauncher.ui.LauncherUiState
import com.galaxyrio.gracelauncher.ui.components.AppSelectionList
import com.galaxyrio.gracelauncher.ui.components.LauncherIcon
import com.galaxyrio.gracelauncher.ui.components.LauncherSymbol
import com.galaxyrio.gracelauncher.ui.components.LocalPopupGestureSettings
import com.galaxyrio.gracelauncher.ui.overlays.NotificationPopupItem
import com.galaxyrio.gracelauncher.ui.overlays.batchNotificationItems
import com.galaxyrio.gracelauncher.ui.theme.LocalLauncherAppearance
import com.galaxyrio.gracelauncher.ui.theme.rememberLauncherAppearance
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun NotificationBatchingSettingsScreen(state: LauncherUiState, actions: LauncherActions, onBack: () -> Unit,
    onChooseApps: () -> Unit, onViewWaiting: () -> Unit) {
    val settings = state.settings.notificationBatching
    var addingTime by rememberSaveable { mutableStateOf(false) }
    fun update(change: (NotificationBatchingSettings) -> NotificationBatchingSettings) = actions.updateSettings {
        it.copy(notificationBatching = change(it.notificationBatching).normalized())
    }
    SettingsScaffold(stringResource(R.string.notification_batch_settings), "notification_batching", onBack) { padding ->
        SettingsList(padding) {
            item {
                SettingsFeatureBanner(stringResource(R.string.notification_batch_enable), settings.enabled, "notification_batch_enabled") { enabled ->
                    actions.setNotificationBatching(enabled)
                    if (enabled) {
                        actions.requestPostNotifications()
                        if (!state.media.hasAccess) actions.requestMediaAccess()
                    }
                }
            }
            item {
                Text(stringResource(if (settings.enabled) R.string.notification_batch_explanation else R.string.notification_batch_turn_off_note),
                    Modifier.padding(horizontal = 8.dp, vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (settings.enabled && !state.media.hasAccess) item {
                SettingsActionItem(stringResource(R.string.notification_batch_access_required), null, 0, 1,
                    "notification_batch_access", leading = { LauncherIcon(LauncherSymbol.Notifications) }) { actions.requestMediaAccess() }
            }
            item {
                SettingsToggleItem(stringResource(R.string.notification_batch_summary_notification),
                    stringResource(R.string.notification_batch_summary_notification_summary), settings.summaryNotification,
                    0, 1, "notification_batch_summary_notification",
                    leading = { LauncherIcon(LauncherSymbol.Notifications) }) { value ->
                    update { it.copy(summaryNotification = value) }
                    if (value) actions.requestPostNotifications()
                }
            }
            item {
                val waiting = state.notificationBatch.waiting.values.sumOf { it.size }
                SettingsActionItem(stringResource(R.string.notification_batch_waiting),
                    pluralStringResource(R.plurals.notification_batch_waiting_count, waiting, waiting),
                    0, 1, "notification_batch_waiting", leading = { LauncherIcon(LauncherSymbol.Hourglass) },
                    onClick = onViewWaiting)
            }
            item { SettingsHeading(stringResource(R.string.notification_batch_times)) }
            val times = settings.deliveryMinutes
            if (times.isEmpty()) item {
                Text(stringResource(R.string.notification_batch_no_times), Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.error)
            }
            times.forEachIndexed { index, minute ->
                item(key = "time:$minute") {
                    val label = formatMinute(minute)
                    val removeLabel = stringResource(R.string.notification_batch_remove_time, label)
                    SettingsActionItem(label, null, index, times.size + 1, "notification_batch_time_$minute",
                        trailing = { TextButton(onClick = { update { it.copy(deliveryMinutes = it.deliveryMinutes - minute) } },
                            Modifier.semantics { contentDescription = removeLabel }) { Text("✕") } },
                        leading = { LauncherIcon(LauncherSymbol.Clock) }) {}
                }
            }
            item {
                SettingsActionItem(stringResource(R.string.notification_batch_add_time), null, times.size, times.size + 1,
                    "notification_batch_add_time", leading = { LauncherIcon(LauncherSymbol.Plus) }) { addingTime = true }
            }
            item { SettingsHeading(stringResource(R.string.notification_batch_held_apps)) }
            item {
                val allowed = settings.allowedPackages.orEmpty()
                val apps = state.batchableApps().distinctBy { it.packageName }
                val except = apps.filter { it.packageName in allowed }.map { it.label }.sorted()
                SettingsActionItem(stringResource(R.string.notification_batch_held_apps), when {
                    except.isEmpty() -> stringResource(R.string.notification_batch_held_all)
                    except.size <= 5 -> stringResource(R.string.notification_batch_held_except, except.joinToString(", "))
                    else -> stringResource(R.string.notification_batch_held_count, apps.size - except.size, apps.size)
                }, 0, 1, "notification_batch_held_apps", leading = { LauncherIcon(LauncherSymbol.Apps) }, onClick = onChooseApps)
            }
            item { SettingsHeading(stringResource(R.string.notification_batch_summary)) }
            item {
                DesignerSegment(0, 1, "notification_icon_style") {
                    Text(stringResource(R.string.notification_icon_style))
                    Text(stringResource(R.string.notification_icon_style_summary), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    state.batchableApps().firstOrNull { it.icon != null }?.let { app ->
                        SummaryCardOptions(state) { SampleSummaryCard(app, settings.iconStyle) }
                    }
                    DesignerConnectedChoices(NotificationIconStyle.entries, settings.iconStyle,
                        LocalSettingsStorageState.current.canEdit, "notification_icon_style", { style ->
                            when (style) {
                                NotificationIconStyle.Follow -> stringResource(R.string.notification_icon_style_follow)
                                NotificationIconStyle.Full -> IconDisplayStyle.Full.label()
                                NotificationIconStyle.Dot -> IconDisplayStyle.Dot.label()
                                NotificationIconStyle.Hidden -> IconDisplayStyle.Hidden.label()
                            }
                        }) { style -> update { it.copy(iconStyle = style) } }
                }
            }
        }
    }
    if (addingTime) {
        val context = LocalContext.current
        val picker = rememberTimePickerState(12, 0, DateFormat.is24HourFormat(context))
        AlertDialog(onDismissRequest = { addingTime = false }, title = { Text(stringResource(R.string.notification_batch_add_time)) },
            text = { TimePicker(picker) }, confirmButton = {
                TextButton(onClick = {
                    val minute = picker.hour * 60 + picker.minute
                    update { it.copy(deliveryMinutes = it.deliveryMinutes + minute) }
                    addingTime = false
                }) { Text(stringResource(R.string.done)) }
            }, dismissButton = { TextButton(onClick = { addingTime = false }) { Text(stringResource(R.string.settings_cancel)) } })
    }
}

/** Settings can open outside the launcher screen, which normally supplies these options to the cards. */
@Composable
private fun SummaryCardOptions(state: LauncherUiState, content: @Composable () -> Unit) = CompositionLocalProvider(
    LocalPopupGestureSettings provides state.settings.shortcutsFolders,
    LocalLauncherAppearance provides rememberLauncherAppearance(state.textMode, state.themedIcons,
        state.settings.iconDesign?.design?.iconSize ?: 100, state.settings.iconDisplay),
    content = content,
)

@Composable
private fun SampleSummaryCard(app: LauncherApp, icons: NotificationIconStyle) {
    val title = stringResource(R.string.list_preview_notification_title)
    val text = stringResource(R.string.list_preview_notification_text)
    val notification = remember(app.packageName, title, text) {
        AppNotification("summary-preview", app.packageName, title, text, System.currentTimeMillis(), 0L, canDismiss = false, canOpen = false)
    }
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        NotificationPopupItem(app, notification, onOpen = {}, onDismiss = { false }, resolveGesture = { null },
            performGesture = { false }, modifier = Modifier.padding(top = 12.dp), gesturesEnabled = false, summaryIcons = icons)
    }
}

/** Notifications held back for their first delivery. Opening or swiping one marks it read. */
@Composable
internal fun NotificationBatchingWaitingScreen(state: LauncherUiState, actions: LauncherActions, onBack: () -> Unit) {
    val waiting = state.notificationBatch.waiting
    SettingsScaffold(stringResource(R.string.notification_batch_waiting), "notification_batch_waiting_list", onBack) { padding ->
        SummaryCardOptions(state) { SettingsList(padding) {
            item {
                val next = state.notificationBatch.nextDelivery
                Text(if (waiting.isEmpty()) stringResource(R.string.notification_batch_waiting_empty)
                    else stringResource(R.string.notification_batch_waiting_description,
                        next?.let { java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(it)) }.orEmpty()),
                    Modifier.padding(horizontal = 8.dp, vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            batchNotificationItems(waiting, state, actions,
                onLaunchApp = { app -> actions.launchAppAt?.invoke(app, androidx.compose.ui.geometry.Rect.Zero) },
                onOpened = {})
        } }
    }
}

private fun LauncherUiState.batchableApps() = allApps.filter { it.folderId == null && it.shortcut == null && !it.isWorkProfile &&
    !it.isPrivateSpace && !it.isCloneProfile && !it.isLauncherSettings }

/**
 * Apps whose notifications are held. Only the unselected apps are stored, so new apps are held too.
 * Selection is by package, so every activity of an app counts.
 */
@Composable
internal fun NotificationBatchingAppsScreen(state: LauncherUiState, actions: LauncherActions, onBack: () -> Unit) {
    val allowed = state.settings.notificationBatching.allowedPackages.orEmpty()
    var selection by rememberSaveable { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    val allowedPackages = allowed.toMutableSet().apply {
        selection.forEach { (pkg, on) -> if (on) add(pkg) else remove(pkg) }
    }.toSet()
    val apps = state.batchableApps()
    fun setAll(held: Boolean) { selection = selection + apps.associate { it.packageName to !held } }
    val query = rememberTextFieldState()
    SettingsScaffold(stringResource(R.string.notification_batch_held_apps), "notification_batch_apps", onBack,
        actions = {
            SettingsAppBarAction(text = stringResource(R.string.settings_save), onClick = {
                actions.updateSettings { it.copy(notificationBatching = it.notificationBatching.copy(allowedPackages = allowedPackages)) }
                onBack()
            }, enabled = LocalSettingsStorageState.current.canEdit)
        },
    ) { padding ->
        AppSelectionList(
            apps = apps, selectedKeys = apps.filter { it.packageName !in allowedPackages }.map { it.key }.toSet(), query = query,
            onSelect = { app -> selection = selection + (app.packageName to (app.packageName !in allowedPackages)) },
            modifier = Modifier.padding(padding).consumeWindowInsets(padding).imePadding(),
            itemTagPrefix = "notification_batch_app",
        ) {
            item {
                Text(stringResource(R.string.notification_batch_held_apps_description),
                    Modifier.padding(start = 8.dp, top = 20.dp, end = 8.dp, bottom = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                Row(Modifier.padding(bottom = 8.dp)) {
                    TextButton(onClick = { setAll(true) }) { Text(stringResource(R.string.notification_batch_select_all)) }
                    TextButton(onClick = { setAll(false) }) { Text(stringResource(R.string.notification_batch_deselect_all)) }
                }
            }
        }
    }
}

private fun formatMinute(minute: Int): String =
    LocalTime.of(minute / 60, minute % 60).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
