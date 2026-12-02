package com.galaxyrio.gracelauncher.ui.overlays

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.galaxyrio.gracelauncher.R
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.notifications.AppNotification
import com.galaxyrio.gracelauncher.ui.LauncherActions
import com.galaxyrio.gracelauncher.ui.LauncherUiState
import com.galaxyrio.gracelauncher.ui.components.AppIcon
import com.galaxyrio.gracelauncher.ui.components.LauncherIcon
import com.galaxyrio.gracelauncher.ui.components.LauncherSymbol
import com.galaxyrio.gracelauncher.ui.components.SwipeDismissContainer
import java.text.DateFormat
import java.util.Date

/** The delivered notification batch, grouped by app. Opening or clearing an item reads it. */
@Composable
internal fun NotificationBatchSheet(uiState: LauncherUiState, actions: LauncherActions, onClose: () -> Unit) {
    val batch = uiState.notificationBatch
    // Opening the batch reads it: the summary notification goes away, the list stays.
    LaunchedEffect(Unit) { actions.notificationBatchSeen() }
    val bottomPadding = 24.dp + launcherSheetBottomInset()
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).testTag("notification_batch")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { PanelTitle(stringResource(R.string.notification_batch_title)) }
            if (batch.count > 0) TextButton(onClick = { actions.clearNotificationBatch(); onClose() },
                Modifier.testTag("notification_batch_clear_all")) { Text(stringResource(R.string.notification_batch_clear_all)) }
        }
        LazyColumn(Modifier.heightIn(max = panelWindowHeight() * 0.7f + bottomPadding),
            contentPadding = PaddingValues(bottom = bottomPadding), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (batch.count == 0) item {
                Text(stringResource(R.string.notification_batch_empty), Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            batch.notifications.forEach { (packageName, notifications) ->
                val app = uiState.batchApp(packageName)
                item(key = "app:$packageName") { BatchAppHeader(app, packageName, notifications.size) }
                items(notifications, key = AppNotification::key) { notification ->
                    SwipeDismissContainer(notification.key, onDismiss = {
                        actions.clearBatchNotification(notification.key); true
                    }) {
                        BatchNotificationRow(notification,
                            onOpen = { if (actions.openBatchNotification(notification.key, notification.revision)) onClose() },
                            onClear = { actions.clearBatchNotification(notification.key) })
                    }
                }
            }
            if (batch.pendingContent > 0) item {
                Text(pluralStringResource(R.plurals.notification_batch_pending, batch.pendingContent, batch.pendingContent),
                    Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
            }
            batch.nextDelivery?.let { next -> item {
                Text(stringResource(R.string.notification_batch_next, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(next))),
                    Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            } }
        }
    }
}

/**
 * The unread batch as a home screen block: the newest few notifications with their app icons,
 * clear and clear-all, and the full sheet behind "show all". Empty when nothing is unread.
 */
@Composable
internal fun HomeNotificationBatch(uiState: LauncherUiState, actions: LauncherActions, onShowAll: () -> Unit,
    modifier: Modifier = Modifier, interactive: Boolean = true) {
    val batch = uiState.notificationBatch
    if (batch.count == 0) return
    val newest = batch.notifications.values.flatten().sortedByDescending { it.postedAt }
    val shown = newest.take(HomeBatchRows)
    androidx.compose.material3.Surface(modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("home_notification_batch"),
        shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f)) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LauncherIcon(LauncherSymbol.Notifications, Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(pluralStringResource(R.plurals.notification_batch_summary_title, batch.count, batch.count),
                    Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                TextButton(onClick = actions.clearNotificationBatch, enabled = interactive,
                    modifier = Modifier.testTag("home_notification_batch_clear_all")) {
                    Text(stringResource(R.string.notification_batch_clear_all))
                }
            }
            shown.forEach { notification ->
                val app = uiState.batchApp(notification.packageName)
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .clickable(enabled = interactive && notification.canOpen, role = Role.Button) {
                        actions.openBatchNotification(notification.key, notification.revision)
                    }.padding(vertical = 6.dp).testTag("home_notification_batch_item"),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (app != null) AppIcon(app, size = 28.dp) else LauncherIcon(LauncherSymbol.Notifications, Modifier.size(28.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(notification.title.ifBlank { app?.label.orEmpty() }, style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (notification.text.isNotBlank()) Text(notification.text, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    val clearLabel = stringResource(R.string.notification_batch_clear)
                    TextButton(onClick = { actions.clearBatchNotification(notification.key) }, enabled = interactive,
                        modifier = Modifier.semantics { contentDescription = clearLabel }) { Text("✕") }
                }
            }
            val hidden = batch.count - shown.size
            if (hidden > 0) TextButton(onClick = onShowAll, enabled = interactive,
                modifier = Modifier.testTag("home_notification_batch_show_all")) {
                Text(pluralStringResource(R.plurals.notification_batch_show_more, hidden, hidden))
            }
        }
    }
}

private const val HomeBatchRows = 3

/** The personal-profile app entry for a package, for its icon and name. */
private fun LauncherUiState.batchApp(packageName: String): LauncherApp? = allApps.firstOrNull {
    it.packageName == packageName && !it.isWorkProfile && !it.isPrivateSpace && !it.isCloneProfile &&
        it.folderId == null && it.shortcut == null
}

@Composable
private fun BatchAppHeader(app: LauncherApp?, packageName: String, count: Int) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (app != null) AppIcon(app, size = 24.dp) else LauncherIcon(LauncherSymbol.Notifications, Modifier.size(24.dp))
        Spacer(Modifier.width(12.dp))
        Text(app?.label ?: packageName, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(count.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun BatchNotificationRow(notification: AppNotification, onOpen: () -> Unit, onClear: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .clickable(enabled = notification.canOpen, role = Role.Button, onClick = onOpen)
            .padding(start = 12.dp, top = 10.dp, bottom = 10.dp).testTag("notification_batch_item"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            if (notification.title.isNotBlank()) Text(notification.title, style = MaterialTheme.typography.bodyLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (notification.text.isNotBlank()) Text(notification.text, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(notification.postedAt)),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val clearLabel = stringResource(R.string.notification_batch_clear)
        TextButton(onClick = onClear, Modifier.semantics { contentDescription = clearLabel }) { Text("✕") }
    }
}
