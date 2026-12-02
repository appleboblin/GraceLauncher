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
import com.galaxyrio.gracelauncher.data.PopupGesture
import com.galaxyrio.gracelauncher.data.PopupGestureAction
import com.galaxyrio.gracelauncher.data.notifications.AppNotification
import com.galaxyrio.gracelauncher.data.notifications.NotificationActionResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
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
internal fun NotificationBatchSheet(uiState: LauncherUiState, actions: LauncherActions,
    onLaunchApp: (LauncherApp) -> Unit, onClose: () -> Unit) {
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
        // Notifications can arrive while the list is open (after a restart, they reload within
        // seconds). Stay at the top instead of keeping the old first row in view.
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        val firstKey = batch.notifications.keys.firstOrNull()
        LaunchedEffect(firstKey, batch.count) {
            if (listState.firstVisibleItemIndex <= 2) listState.scrollToItem(0)
        }
        LazyColumn(Modifier.heightIn(max = panelWindowHeight() * 0.7f + bottomPadding), state = listState,
            contentPadding = PaddingValues(bottom = bottomPadding), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (batch.count == 0) item {
                Text(stringResource(R.string.notification_batch_empty), Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            batch.notifications.forEach { (packageName, notifications) ->
                val app = uiState.batchApp(packageName)
                item(key = "app:$packageName") { BatchAppHeader(app, packageName) { app?.let(onLaunchApp) } }
                items(notifications, key = AppNotification::key) { notification ->
                    val open = { if (actions.openBatchNotification(notification.key, notification.revision)) onClose() }
                    val clear = { actions.clearBatchNotification(notification.key); true }
                    // The same row as the app popups ("title · time" and text), but quieter: no
                    // action buttons or reply chips, and the app icon as styled by the icon
                    // settings instead of the image the app attached to the notification.
                    if (app != null) NotificationPopupItem(app,
                        notification.copy(icon = null, actions = emptyList(), suggestedReplies = emptyList()),
                        onOpen = open, onDismiss = clear,
                        // Either swipe clears; no other popup gesture applies to a held notification.
                        resolveGesture = { gesture ->
                            if (gesture == PopupGesture.SwipeLeft || gesture == PopupGesture.SwipeRight)
                                PopupGestureAction.DismissNotification else null
                        },
                        performGesture = { gesture ->
                            (gesture == PopupGesture.SwipeLeft || gesture == PopupGesture.SwipeRight) && clear()
                        },
                        dismissResistance = uiState.settings.dismissResistance,
                        dismissThresholdDp = uiState.settings.dismissThresholdDp,
                        onAction = { action, text, choice ->
                            actions.performBatchNotificationAction(notification.key, notification.revision, action.id, text, choice).also {
                                if (it == NotificationActionResult.Sent && action.opensActivity) onClose()
                            }
                        })
                    else SwipeDismissContainer(notification.key, onDismiss = clear) {
                        BatchNotificationRow(notification, onOpen = open, onClear = { clear() })
                    }
                }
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
 * The unread batch on the home screen: only an underlined "Notification Summary" link that opens
 * the notification list. Nothing shows while the batch is empty.
 */
@Composable
internal fun HomeNotificationBatch(uiState: LauncherUiState, onOpen: () -> Unit,
    modifier: Modifier = Modifier, interactive: Boolean = true) {
    if (uiState.notificationBatch.count == 0) return
    Text(stringResource(R.string.notification_batch_summary),
        modifier.clip(RoundedCornerShape(8.dp))
            .clickable(enabled = interactive, role = Role.Button, onClick = onOpen)
            .padding(horizontal = com.galaxyrio.gracelauncher.ui.components.LauncherLayout.ContentInset, vertical = 10.dp)
            .testTag("home_notification_batch"),
        color = com.galaxyrio.gracelauncher.ui.theme.LocalWallpaperFontColor.current,
        style = MaterialTheme.typography.titleMedium,
        textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)
}

/** The personal-profile app entry for a package, for its icon and name. */
private fun LauncherUiState.batchApp(packageName: String): LauncherApp? = allApps.firstOrNull {
    it.packageName == packageName && !it.isWorkProfile && !it.isPrivateSpace && !it.isCloneProfile &&
        it.folderId == null && it.shortcut == null
}

/** Matches the app popup header: the outbound icon and the app name, which opens the app. */
@Composable
private fun BatchAppHeader(app: LauncherApp?, packageName: String, onLaunch: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp))
        .clickable(enabled = app != null, role = Role.Button, onClick = onLaunch)
        .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        LauncherIcon(LauncherSymbol.Outbound, Modifier.size(19.dp))
        Spacer(Modifier.width(10.dp))
        Text(app?.label ?: packageName, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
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
