package com.galaxyrio.gracelauncher

import com.galaxyrio.gracelauncher.data.notifications.HeldNotification
import com.galaxyrio.gracelauncher.data.notifications.NotificationBatchingSettings
import com.galaxyrio.gracelauncher.data.notifications.RescheduleAction
import com.galaxyrio.gracelauncher.data.notifications.SummaryAction
import com.galaxyrio.gracelauncher.data.notifications.reschedulePlan
import com.galaxyrio.gracelauncher.data.notifications.summaryActionAfterRelease
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationBatchingReleaseTest {
    private val zone = ZoneId.of("America/Los_Angeles")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant()
    private val times = listOf(8 * 60, 12 * 60, 20 * 60)
    private fun held(key: String, releaseAt: Instant, delivered: Boolean = false) =
        HeldNotification(key, releaseAt.toEpochMilli(), delivered, cleared = false)

    @Test fun aHeldListChangeDoesNotMoveOtherAppsToAnotherDelivery() {
        // At 11:59:30 the 12:00 delivery is too close to snooze to, so a schedule change would
        // move the mail entry to 20:00. Changing only the held list must leave it at 12:00.
        val now = at("2026-12-02T11:59:30").toEpochMilli()
        val settings = NotificationBatchingSettings(enabled = true, deliveryMinutes = times,
            heldPackages = setOf("mail", "chat"))
        val plan = reschedulePlan(listOf(
            held("mail", at("2026-12-02T12:00")),
            held("chat", at("2026-12-02T20:00"), delivered = true),
            held("sms.app", at("2026-12-02T20:00")),
        ), now, settings, zone, reschedule = false)
        assertEquals(listOf(RescheduleAction.Release("sms.app")), plan)
    }

    @Test fun releasingTheLastBatchItemCancelsTheSummary() {
        assertEquals(SummaryAction.Cancel, summaryActionAfterRelease(0, summaryShowing = true, summaryEnabled = true))
        assertEquals(SummaryAction.Cancel, summaryActionAfterRelease(0, summaryShowing = false, summaryEnabled = true))
    }

    @Test fun aShownSummaryIsUpdatedInPlaceToTheNewCount() {
        assertEquals(SummaryAction.Update, summaryActionAfterRelease(3, summaryShowing = true, summaryEnabled = true))
    }

    @Test fun anOpenedSummaryIsNotBroughtBack() {
        assertEquals(SummaryAction.None, summaryActionAfterRelease(3, summaryShowing = false, summaryEnabled = true))
    }

    @Test fun aSummaryTheUserTurnedOffIsCancelled() {
        assertEquals(SummaryAction.Cancel, summaryActionAfterRelease(3, summaryShowing = true, summaryEnabled = false))
    }
}
