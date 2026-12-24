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
}
