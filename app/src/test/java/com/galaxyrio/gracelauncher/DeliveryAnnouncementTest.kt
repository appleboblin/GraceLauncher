package com.galaxyrio.gracelauncher

import com.galaxyrio.gracelauncher.data.notifications.DeliveryAnnouncement
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeliveryAnnouncementTest {
    private val eight = 8 * 3_600_000L
    private val noon = 12 * 3_600_000L

    @Test fun aNewDeliveryIsAnnouncedOnce() {
        val announcement = DeliveryAnnouncement()
        assertFalse(announcement.pending)
        announcement.delivered(eight)
        assertTrue(announcement.pending)
        announcement.settled()
        assertFalse(announcement.pending)
    }

    @Test fun viewingBeforeTheSummaryIsPostedCancelsIt() {
        val announcement = DeliveryAnnouncement()
        announcement.delivered(eight)
        announcement.viewed()
        assertFalse(announcement.pending)
    }

    @Test fun theRestOfAViewedDeliveryIsNotAnnouncedAgain() {
        val announcement = DeliveryAnnouncement()
        announcement.delivered(eight)
        announcement.settled()
        announcement.viewed()
        announcement.delivered(eight)
        assertFalse(announcement.pending)
    }

    @Test fun theNextDeliveryIsStillAnnounced() {
        val announcement = DeliveryAnnouncement()
        announcement.delivered(eight)
        announcement.viewed()
        announcement.delivered(noon)
        assertTrue(announcement.pending)
    }

    @Test fun openingAnOldListDoesNotSilenceADeliveryThatHasNotArrived() {
        val announcement = DeliveryAnnouncement()
        announcement.viewed()
        announcement.delivered(eight)
        assertTrue(announcement.pending)
    }

    @Test fun aGroupMemberFoundAfterItsDeliveryWasViewedIsNotAnnounced() {
        val announcement = DeliveryAnnouncement()
        announcement.delivered(eight, announce = false)
        assertFalse(announcement.pending)
        announcement.viewed()
        announcement.delivered(eight)
        assertFalse(announcement.pending)
    }

    @Test fun aGroupMemberFoundBeforeViewingIsAnnounced() {
        val announcement = DeliveryAnnouncement()
        announcement.delivered(eight, announce = false)
        announcement.delivered(eight)
        assertTrue(announcement.pending)
    }

    @Test fun aViewedDeliveryStaysViewedAfterARestart() {
        val before = DeliveryAnnouncement()
        before.delivered(eight)
        before.viewed()
        val after = DeliveryAnnouncement()
        after.restore(before.viewedDelivery)
        // Opening the list again before anything arrives must not lose what was restored.
        after.viewed()
        after.delivered(eight)
        assertFalse(after.pending)
        after.delivered(noon)
        assertTrue(after.pending)
    }

    @Test fun settingTheClockBackDoesNotSilenceLaterDeliveries() {
        val announcement = DeliveryAnnouncement()
        announcement.delivered(noon)
        announcement.viewed()
        announcement.forgetAfter(eight)
        announcement.delivered(eight)
        assertTrue(announcement.pending)
        announcement.viewed()
        announcement.delivered(noon)
        assertTrue(announcement.pending)
    }

    @Test fun anOrdinaryClockKeepsWhatWasViewed() {
        val announcement = DeliveryAnnouncement()
        announcement.delivered(eight)
        announcement.viewed()
        announcement.forgetAfter(eight + 1_000)
        announcement.delivered(eight)
        assertFalse(announcement.pending)
    }
}
