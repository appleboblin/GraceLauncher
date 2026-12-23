package com.galaxyrio.gracelauncher

import android.app.Notification
import com.galaxyrio.gracelauncher.data.notifications.BatchCandidate
import com.galaxyrio.gracelauncher.data.notifications.HeldNotification
import com.galaxyrio.gracelauncher.data.notifications.NotificationBatchingSettings
import com.galaxyrio.gracelauncher.data.notifications.NotificationIconStyle
import com.galaxyrio.gracelauncher.data.notifications.RescheduleAction
import com.galaxyrio.gracelauncher.data.notifications.deliverySchedule
import com.galaxyrio.gracelauncher.data.notifications.isMarkAsReadTitle
import com.galaxyrio.gracelauncher.data.notifications.nextDelivery
import com.galaxyrio.gracelauncher.data.notifications.reschedulePlan
import com.galaxyrio.gracelauncher.data.notifications.shouldHold
import com.galaxyrio.gracelauncher.data.notifications.stillHeld
import com.galaxyrio.gracelauncher.data.notifications.updatedSinceCleared
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationBatchingTest {
    private val zone = ZoneId.of("America/Los_Angeles")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant()
    private fun local(instant: java.time.Instant?) = instant?.atZone(zone)?.toLocalDateTime()?.toString()
    private val times = listOf(8 * 60, 12 * 60, 20 * 60)

    @Test fun nextDeliveryIsTheNextTimeToday() {
        assertEquals("2026-12-02T12:00", local(nextDelivery(at("2026-12-02T09:30"), times, zone)))
    }

    @Test fun nextDeliveryRollsOverToTomorrow() {
        assertEquals("2026-12-03T08:00", local(nextDelivery(at("2026-12-02T21:00"), times, zone)))
    }

    @Test fun deliveryWithinAMinuteIsSkipped() {
        // A snooze must always have a real duration, so 11:59:30 waits for 20:00, not 12:00.
        assertEquals("2026-12-02T20:00", local(nextDelivery(at("2026-12-02T11:59:30"), times, zone)))
    }

    @Test fun unsortedAndInvalidTimesAreIgnored() {
        assertEquals("2026-12-02T12:00", local(nextDelivery(at("2026-12-02T09:00"), listOf(20 * 60, -5, 12 * 60, 24 * 60), zone)))
    }

    @Test fun noTimesMeansNoDelivery() {
        assertNull(nextDelivery(at("2026-12-02T09:00"), emptyList(), zone))
    }

    @Test fun deliveryInADaylightSavingGapMovesForward() {
        // 2026-03-08 02:30 does not exist in Los Angeles; it becomes 03:30.
        val next = nextDelivery(at("2026-03-08T01:00"), listOf(2 * 60 + 30), zone)
        assertEquals(ZonedDateTime.of(2026, 3, 8, 3, 30, 0, 0, zone).toInstant(), next)
    }

    private val enabled = NotificationBatchingSettings(enabled = true, heldPackages = setOf("mail.app"))
    private fun candidate(
        packageName: String = "mail.app", ownPackage: Boolean = false, currentUser: Boolean = true,
        ongoing: Boolean = false, category: String? = null, fullScreen: Boolean = false, media: Boolean = false,
        hasText: Boolean = true, systemComponent: Boolean = false,
    ) = BatchCandidate(packageName, ownPackage, currentUser, ongoing, category, fullScreen, media, hasText, systemComponent)

    @Test fun ordinaryNotificationsAreHeld() {
        assertTrue(shouldHold(candidate(), enabled))
        assertTrue(shouldHold(candidate(category = Notification.CATEGORY_MESSAGE), enabled))
        assertTrue(shouldHold(candidate(category = Notification.CATEGORY_EMAIL), enabled))
    }

    @Test fun nothingIsHeldUntilAnAppIsSelected() {
        val fresh = NotificationBatchingSettings(enabled = true)
        assertFalse(shouldHold(candidate(), fresh))
        assertFalse(stillHeld("mail.app", fresh))
        // Selecting one app does not affect others, such as one installed later.
        val selected = fresh.copy(heldPackages = setOf("mail.app"))
        assertTrue(shouldHold(candidate(), selected))
        assertFalse(shouldHold(candidate(packageName = "new.app"), selected))
    }

    @Test fun unselectedAppsAndDisabledBatchingAreDelivered() {
        assertFalse(shouldHold(candidate(packageName = "sms.app"), enabled))
        assertFalse(shouldHold(candidate(), enabled.copy(enabled = false)))
        assertFalse(shouldHold(candidate(), enabled.copy(deliveryMinutes = emptyList())))
    }

    @Test fun urgentAndSystemNotificationsAreAlwaysDelivered() {
        listOf(Notification.CATEGORY_CALL, Notification.CATEGORY_ALARM, Notification.CATEGORY_NAVIGATION,
            Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_PROGRESS).forEach {
            assertFalse(it, shouldHold(candidate(category = it), enabled))
        }
        assertFalse(shouldHold(candidate(ongoing = true), enabled))
        assertFalse(shouldHold(candidate(fullScreen = true), enabled))
        assertFalse(shouldHold(candidate(media = true), enabled))
        assertFalse(shouldHold(candidate(systemComponent = true), enabled))
    }

    @Test fun markAsReadTitlesAreRecognizedExactly() {
        listOf("Mark as read", " MARK READ ").forEach { assertTrue(it, isMarkAsReadTitle(it)) }
        listOf("Mark as unread", "Read", "Archive", null).forEach { assertFalse("$it", isMarkAsReadTitle(it)) }
    }

    @Test fun ownOtherProfileAndBlankNotificationsAreDelivered() {
        assertFalse(shouldHold(candidate(ownPackage = true), enabled))
        assertFalse(shouldHold(candidate(currentUser = false), enabled))
        assertFalse(shouldHold(candidate(hasText = false), enabled))
    }

    @Test fun notificationBlockStartsDirectlyAboveFavorites() {
        val key = "grace:notifications"
        assertEquals(listOf("grace:clock-calendar", "widget:4", key, "app/a", "app/b"),
            com.galaxyrio.gracelauncher.data.placeNotificationsBeforeFavorites(
                listOf("grace:clock-calendar", "widget:4", "app/a", "app/b")))
        // Without favorites it goes last; once placed (or moved by the user) it stays put.
        assertEquals(listOf("grace:media", key),
            com.galaxyrio.gracelauncher.data.placeNotificationsBeforeFavorites(listOf("grace:media")))
        assertEquals(listOf("app/a", key, "grace:media"),
            com.galaxyrio.gracelauncher.data.placeNotificationsBeforeFavorites(listOf("app/a", key, "grace:media")))
    }

    @Test fun summaryIconsFollowTheIconDesignerByDefault() {
        assertEquals(NotificationIconStyle.Follow, NotificationBatchingSettings().iconStyle)
    }

    @Test fun deliveryTimesAreNormalized() {
        assertEquals(listOf(60, 600), NotificationBatchingSettings(deliveryMinutes = listOf(600, 60, 600, 1440, -1)).normalized().deliveryMinutes)
    }

    @Test fun aHeldNotificationIsReleasedOnceItsAppIsDeselected() {
        val settings = NotificationBatchingSettings(enabled = true, deliveryMinutes = times, heldPackages = setOf("mail"))
        assertTrue(stillHeld("mail", settings))
        assertFalse(stillHeld("mail", settings.copy(heldPackages = emptySet())))
        assertFalse(stillHeld("mail", settings.copy(enabled = false)))
    }

    @Test fun onlyAnUpdateWhileClearedCountsAsNew() {
        // The system's re-post of the cleared copy keeps the notification's `when`, even a future one
        // (an event reminder stamped with the event's start time).
        assertFalse(updatedSinceCleared(seenWhen = 900, notificationWhen = 900))
        assertFalse(updatedSinceCleared(seenWhen = Long.MAX_VALUE / 2, notificationWhen = Long.MAX_VALUE / 2))
        assertTrue(updatedSinceCleared(seenWhen = 900, notificationWhen = 1_500))
        // Entries saved before `when` was recorded are never treated as updated.
        assertFalse(updatedSinceCleared(seenWhen = 0, notificationWhen = 1_500))
    }

    private fun held(key: String = "mail", releaseAt: java.time.Instant, delivered: Boolean = false,
        cleared: Boolean = false) = HeldNotification(key, releaseAt.toEpochMilli(), delivered, cleared)

    @Test fun addingADeliveryTimeMovesWaitingNotificationsToIt() {
        // Held at 00:10 for 07:00; adding 00:18 releases them at 00:18 instead.
        val now = at("2026-12-02T00:10").toEpochMilli()
        val settings = NotificationBatchingSettings(enabled = true, deliveryMinutes = listOf(7 * 60, 18), heldPackages = setOf("mail"))
        assertEquals(listOf(RescheduleAction.Move("mail", at("2026-12-02T00:18").toEpochMilli())),
            reschedulePlan(listOf(held(releaseAt = at("2026-12-02T07:00"))), now, settings, zone))
    }

    @Test fun removingADeliveryTimeMovesItsNotificationsToTheNextRemainingOne() {
        val now = at("2026-12-02T06:50").toEpochMilli()
        val settings = NotificationBatchingSettings(enabled = true, deliveryMinutes = listOf(9 * 60, 20 * 60), heldPackages = setOf("mail"))
        assertEquals(listOf(RescheduleAction.Move("mail", at("2026-12-02T09:00").toEpochMilli())),
            reschedulePlan(listOf(held(releaseAt = at("2026-12-02T07:00"))), now, settings, zone))
    }

    @Test fun theWholeHeldQueueMovesTogetherIncludingDeliveredItems() {
        val now = at("2026-12-02T09:30").toEpochMilli()
        val next = at("2026-12-02T12:00").toEpochMilli()
        val settings = NotificationBatchingSettings(enabled = true, deliveryMinutes = times,
            heldPackages = setOf("waiting", "delivered"))
        val plan = reschedulePlan(listOf(
            held("waiting", at("2026-12-02T16:00")),
            held("delivered", at("2026-12-02T20:00"), delivered = true),
        ), now, settings, zone)
        assertEquals(listOf(RescheduleAction.Move("waiting", next), RescheduleAction.Move("delivered", next)), plan)
    }

    @Test fun clearedAndAlreadyDueNotificationsAreLeftAlone() {
        val now = at("2026-12-02T09:30").toEpochMilli()
        val settings = NotificationBatchingSettings(enabled = true, deliveryMinutes = times,
            heldPackages = setOf("cleared", "reloading", "overdue", "already-there"))
        val plan = reschedulePlan(listOf(
            // Waiting for its own cancel re-post.
            held("cleared", at("2026-12-02T12:00"), cleared = true),
            // The content reload after a restart re-posts these in a few seconds.
            held("reloading", at("2026-12-02T09:30:03")),
            held("overdue", at("2026-12-02T09:29")),
            // Already at the next delivery.
            held("already-there", at("2026-12-02T12:00")),
        ), now, settings, zone)
        assertTrue(plan.isEmpty())
    }

    @Test fun noDeliveryTimesReleasesEverythingNow() {
        val now = at("2026-12-02T09:30").toEpochMilli()
        val settings = NotificationBatchingSettings(enabled = true, deliveryMinutes = emptyList(),
            heldPackages = setOf("waiting", "delivered"))
        assertEquals(listOf(RescheduleAction.Release("waiting"), RescheduleAction.Release("delivered")),
            reschedulePlan(listOf(
                held("waiting", at("2026-12-02T12:00")),
                held("delivered", at("2026-12-02T12:00"), delivered = true),
            ), now, settings, zone))
    }

    @Test fun turningBatchingOffReleasesEverythingNow() {
        val now = at("2026-12-02T09:30").toEpochMilli()
        val settings = NotificationBatchingSettings(enabled = false, deliveryMinutes = times,
            heldPackages = setOf("mail", "cleared"))
        val plan = reschedulePlan(listOf(
            held(releaseAt = at("2026-12-02T12:00")),
            // A cleared entry still waits for its own cancel re-post.
            held("cleared", at("2026-12-02T12:00"), cleared = true),
        ), now, settings, zone)
        assertEquals(listOf(RescheduleAction.Release("mail")), plan)
    }

    @Test fun deselectingAnAppReleasesItsHeldNotificationsNow() {
        val now = at("2026-12-02T09:30").toEpochMilli()
        val next = at("2026-12-02T12:00").toEpochMilli()
        val settings = NotificationBatchingSettings(enabled = true, deliveryMinutes = times,
            heldPackages = setOf("mail", "chat"))
        val plan = reschedulePlan(listOf(
            held("sms.app", at("2026-12-02T20:00")),
            held("mail", at("2026-12-02T20:00")),
            held("chat", at("2026-12-02T20:00"), delivered = true),
        ), now, settings, zone)
        assertEquals(listOf(
            RescheduleAction.Release("sms.app"),
            RescheduleAction.Move("mail", next),
            RescheduleAction.Move("chat", next),
        ), plan)
    }

    @Test fun deselectingAnAppLeavesClearedAndImminentEntriesToTheirRepost() {
        val now = at("2026-12-02T09:30").toEpochMilli()
        val settings = NotificationBatchingSettings(enabled = true, deliveryMinutes = times,
            heldPackages = setOf("mail", "chat"))
        val plan = reschedulePlan(listOf(
            held("sms.app", at("2026-12-02T12:00"), cleared = true),
            held("sms.app", at("2026-12-02T09:30:03")),
        ), now, settings, zone)
        assertTrue(plan.isEmpty())
    }

    @Test fun deselectingAnAppCountsAsAChangeToApply() {
        val settings = NotificationBatchingSettings(enabled = true, deliveryMinutes = times,
            heldPackages = setOf("mail", "chat"))
        assertNotEquals(settings.deliverySchedule(),
            settings.copy(heldPackages = setOf("mail")).deliverySchedule())
        // The same list in another order is not a change.
        assertEquals(settings.deliverySchedule(),
            settings.copy(heldPackages = setOf("chat", "mail")).deliverySchedule())
    }

    @Test fun unrelatedSettingsDoNotChangeTheDeliverySchedule() {
        val settings = NotificationBatchingSettings(enabled = true, heldPackages = setOf("mail", "chat"),
            deliveryMinutes = times)
        assertEquals(settings.deliverySchedule(), settings.copy(
            summaryNotification = false, iconStyle = NotificationIconStyle.Hidden).deliverySchedule())
        // Order and invalid minutes do not count as a new schedule either.
        assertEquals(settings.deliverySchedule(),
            settings.copy(deliveryMinutes = listOf(20 * 60, -5, 8 * 60, 12 * 60)).deliverySchedule())
        assertFalse(settings.deliverySchedule() == settings.copy(deliveryMinutes = times + 22 * 60).deliverySchedule())
        assertFalse(settings.deliverySchedule() == settings.copy(enabled = false).deliverySchedule())
    }
}
