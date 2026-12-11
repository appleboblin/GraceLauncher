package com.galaxyrio.gracelauncher.ui.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.galaxyrio.gracelauncher.R
import com.galaxyrio.gracelauncher.data.UsageBreakerMinuteRange
import com.galaxyrio.gracelauncher.data.UsageBreakerSettings
import com.galaxyrio.gracelauncher.data.usageBreakerDuration
import com.galaxyrio.gracelauncher.ui.LauncherActions
import com.galaxyrio.gracelauncher.ui.LauncherUiState
import com.galaxyrio.gracelauncher.ui.components.AppSelectionList
import com.galaxyrio.gracelauncher.ui.components.LauncherIcon
import com.galaxyrio.gracelauncher.ui.components.LauncherSymbol

private fun LauncherActions.updateBreaker(change: (UsageBreakerSettings) -> UsageBreakerSettings) = updateSettings {
    it.copy(digitalWellbeing = it.digitalWellbeing.copy(breaker = change(it.digitalWellbeing.breaker).normalized()))
}

@Composable
internal fun UsageBreakerSettingsScreen(state: LauncherUiState, actions: LauncherActions, onBack: () -> Unit, onChooseApps: () -> Unit) {
    val settings = state.settings.digitalWellbeing.breaker
    var addingTime by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    var notificationsEnabled by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    SettingsScaffold(stringResource(R.string.usage_breaker), "usage_breaker", onBack) { padding ->
        SettingsList(padding) {
            item {
                SettingsFeatureBanner(stringResource(R.string.usage_breaker_enable), settings.enabled, "usage_breaker_enabled") { enabled ->
                    actions.updateBreaker { it.copy(enabled = enabled) }
                    if (enabled) actions.requestPostNotifications()
                }
            }
            item {
                Text(stringResource(R.string.usage_breaker_explanation),
                    Modifier.padding(horizontal = 8.dp, vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (settings.enabled && !notificationsEnabled) item {
                SettingsActionItem(stringResource(R.string.usage_breaker_notifications_off_title),
                    stringResource(R.string.usage_breaker_notifications_off), 0, 1, "usage_breaker_notifications_off",
                    leading = { LauncherIcon(LauncherSymbol.Notifications) }) { actions.openNotificationSettings() }
            }
            if (settings.enabled && !state.usage.hasAccess) item {
                SettingsActionItem(stringResource(R.string.usage_access), stringResource(R.string.usage_breaker_usage_access),
                    0, 1, "usage_breaker_usage_access", leading = { LauncherIcon(LauncherSymbol.Hourglass) }) { actions.requestUsageAccess() }
            }
            if (settings.enabled && !state.media.hasAccess) item {
                SettingsActionItem(stringResource(R.string.usage_breaker_notification_access_title),
                    stringResource(R.string.usage_breaker_notification_access), 0, 1, "usage_breaker_notification_access",
                    leading = { LauncherIcon(LauncherSymbol.Notifications) }) { actions.requestMediaAccess() }
            }
            item {
                val all = state.personalApps().distinctBy { it.packageName }
                val apps = all.filter { it.packageName in settings.packages }
                SettingsActionItem(stringResource(R.string.usage_breaker_apps), when {
                    apps.isEmpty() -> stringResource(R.string.usage_none)
                    apps.size <= 5 -> apps.joinToString(", ") { it.label }
                    else -> stringResource(R.string.usage_breaker_app_count, apps.size, all.size)
                }, 0, 1, "usage_breaker_apps", leading = { LauncherIcon(LauncherSymbol.Apps) }, onClick = onChooseApps)
            }
            item {
                SettingsToggleItem(stringResource(R.string.usage_breaker_show_during_dnd),
                    stringResource(R.string.usage_breaker_show_during_dnd_summary), settings.showDuringDnd, 0, 1,
                    "usage_breaker_show_during_dnd", leading = { LauncherIcon(LauncherSymbol.Notifications) }) { show ->
                    actions.updateBreaker { it.copy(showDuringDnd = show) }
                }
            }
            item { SettingsHeading(stringResource(R.string.usage_breaker_times)) }
            val times = settings.minutes
            if (times.isEmpty()) item {
                Text(stringResource(R.string.usage_breaker_no_times), Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.error)
            }
            times.forEachIndexed { index, minute ->
                item(key = "time:$minute") {
                    val label = usageBreakerDuration(minute)
                    val removeLabel = stringResource(R.string.usage_breaker_remove_time, label)
                    SettingsActionItem(label, null, index, times.size + 1, "usage_breaker_time_$minute",
                        trailing = { TextButton(onClick = { actions.updateBreaker { it.copy(minutes = it.minutes - minute) } },
                            Modifier.semantics { contentDescription = removeLabel }) { Text("✕") } },
                        leading = { LauncherIcon(LauncherSymbol.Clock) }) {}
                }
            }
            item {
                SettingsActionItem(stringResource(R.string.usage_breaker_add_time), null, times.size, times.size + 1,
                    "usage_breaker_add_time", leading = { LauncherIcon(LauncherSymbol.Plus) }) { addingTime = true }
            }
        }
    }
    if (addingTime) {
        var input by rememberSaveable { mutableStateOf("") }
        val minute = input.toIntOrNull()?.takeIf { it in UsageBreakerMinuteRange }
        AlertDialog(onDismissRequest = { addingTime = false }, title = { Text(stringResource(R.string.usage_breaker_add_time)) },
            text = {
                OutlinedTextField(input, { value -> input = value.filter(Char::isDigit).take(3) }, Modifier.testTag("usage_breaker_minutes"),
                    label = { Text(stringResource(R.string.usage_breaker_minutes)) }, singleLine = true,
                    isError = input.isNotEmpty() && minute == null,
                    supportingText = { Text("${UsageBreakerMinuteRange.first}–${UsageBreakerMinuteRange.last}") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }, confirmButton = {
                TextButton(onClick = {
                    if (minute != null) actions.updateBreaker { it.copy(minutes = it.minutes + minute) }
                    addingTime = false
                }, enabled = minute != null) { Text(stringResource(R.string.done)) }
            }, dismissButton = { TextButton(onClick = { addingTime = false }) { Text(stringResource(R.string.settings_cancel)) } })
    }
}

/** Usage is recorded per package, so every activity of an app is selected together. */
@Composable
internal fun UsageBreakerAppsScreen(state: LauncherUiState, actions: LauncherActions, onBack: () -> Unit) {
    val selected = state.settings.digitalWellbeing.breaker.packages
    val apps = state.personalApps()
    SettingsScaffold(stringResource(R.string.usage_breaker_apps), "usage_breaker_app_list", onBack) { padding ->
        AppSelectionList(
            apps = apps, selectedKeys = apps.filter { it.packageName in selected }.map { it.key }.toSet(),
            query = rememberTextFieldState(),
            onSelect = { app ->
                actions.updateBreaker {
                    it.copy(packages = if (app.packageName in it.packages) it.packages - app.packageName else it.packages + app.packageName)
                }
            },
            modifier = Modifier.padding(padding).consumeWindowInsets(padding).imePadding(),
            enabled = LocalSettingsStorageState.current.canEdit, itemTagPrefix = "usage_breaker_app",
        ) {
            item {
                Text(stringResource(R.string.usage_breaker_apps_description),
                    Modifier.padding(start = 8.dp, top = 20.dp, end = 8.dp, bottom = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                val canEdit = LocalSettingsStorageState.current.canEdit
                Row(Modifier.padding(bottom = 8.dp)) {
                    TextButton(onClick = { actions.updateBreaker { it.copy(packages = apps.map { app -> app.packageName }.toSet()) } },
                        enabled = canEdit) { Text(stringResource(R.string.usage_breaker_select_all)) }
                    TextButton(onClick = { actions.updateBreaker { it.copy(packages = emptySet()) } },
                        enabled = canEdit) { Text(stringResource(R.string.usage_breaker_deselect_all)) }
                }
            }
        }
    }
}

private fun LauncherUiState.personalApps() = allApps.filter { it.folderId == null && it.shortcut == null && !it.isWorkProfile &&
    !it.isPrivateSpace && !it.isCloneProfile && !it.isLauncherSettings }
