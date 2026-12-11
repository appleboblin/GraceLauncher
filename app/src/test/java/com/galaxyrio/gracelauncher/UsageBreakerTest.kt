package com.galaxyrio.gracelauncher

import com.galaxyrio.gracelauncher.data.*
import org.junit.Assert.*
import org.junit.Test

class UsageBreakerTest {
    private fun min(value: Int) = value * 60_000L
    private fun tracker() = UsageBreakerTracker(setOf("video", "social"))
    private fun UsageBreakerTracker.dueShown(now: Long): UsageReminder? = due(now)?.also(::shown)

    @Test fun remindsOnceAtEachThreshold() {
        val tracker = tracker()
        tracker.resume("video", "A", 0)
        assertNull(tracker.due(min(5) - 1))
        assertEquals(UsageReminder("video", 5), tracker.dueShown(min(5)))
        assertNull(tracker.due(min(9)))
        // A late check reports only the newest threshold.
        assertEquals(UsageReminder("video", 30), tracker.dueShown(min(31)))
    }

    @Test fun usesTheChosenReminderTimes() {
        val tracker = UsageBreakerTracker(setOf("video"), listOf(3, 7))
        tracker.resume("video", "A", 0)
        assertEquals(3, tracker.dueShown(min(4))?.minutes)
        assertEquals(7, tracker.dueShown(min(7))?.minutes)
        assertNull(tracker.due(min(240)))
    }

    @Test fun ignoresAppsThatAreNotSelected() {
        val tracker = tracker()
        tracker.resume("maps", "A", 0)
        assertNull(tracker.due(min(60)))
        assertNull(tracker.untilNext(min(60)))
    }

    @Test fun addsUpSeparateVisitsHoweverFarApart() {
        val tracker = tracker()
        tracker.resume("video", "A", 0)
        tracker.pause("video", "A", min(3))
        tracker.resume("chat", "A", min(3))
        tracker.resume("video", "A", min(300))
        assertNull(tracker.due(min(301)))
        assertEquals(UsageReminder("video", 5), tracker.due(min(302)))
    }

    @Test fun countsEachAppSeparately() {
        val tracker = tracker()
        tracker.resume("video", "A", 0)
        tracker.pause("video", "A", min(4))
        tracker.resume("social", "A", min(4))
        assertNull(tracker.due(min(8)))
        assertEquals(UsageReminder("social", 5), tracker.due(min(9)))
    }

    @Test fun splitScreenKeepsCountingAnAppAfterTheOtherPauses() {
        val tracker = tracker()
        tracker.resume("video", "A", 0)
        tracker.resume("social", "B", min(2))
        tracker.pause("social", "B", min(4))
        assertEquals(UsageReminder("video", 5), tracker.due(min(5)))
    }

    @Test fun splitScreenCountsBothAppsAtOnce() {
        val tracker = tracker()
        tracker.resume("video", "A", 0)
        tracker.resume("social", "B", 0)
        assertEquals(UsageReminder("video", 5), tracker.dueShown(min(5)))
        assertEquals(UsageReminder("social", 5), tracker.due(min(5)))
    }

    @Test fun reminderStaysDueUntilItIsShown() {
        val tracker = tracker()
        tracker.resume("video", "A", 0)
        assertEquals(UsageReminder("video", 5), tracker.due(min(5)))
        // A post that failed, for example with notifications off, must not consume it.
        assertEquals(UsageReminder("video", 5), tracker.due(min(5)))
        tracker.shown(UsageReminder("video", 5))
        assertNull(tracker.due(min(5)))
    }

    @Test fun ignoresTimeBeforeMidnight() {
        val tracker = UsageBreakerTracker(setOf("video"), dayStart = min(60))
        tracker.resume("video", "A", min(10))
        tracker.pause("video", "A", min(40))
        tracker.resume("video", "A", min(50))
        assertNull(tracker.due(min(64)))
        assertEquals(5, tracker.due(min(65))?.minutes)
    }

    @Test fun settingsChangesKeepShownRemindersUntilTheNextDay() {
        val history = UsageBreakerHistory()
        history.startDay(1)
        fun used(minutes: List<Int>) = UsageBreakerTracker(setOf("video"), minutes, reminded = history.reminded)
            .also { it.resume("video", "A", 0) }
        assertEquals(10, used(listOf(5, 10)).dueShown(min(12))?.minutes)
        assertNull(used(listOf(1, 5, 10)).due(min(12)))
        // A newly added time that has passed is reported, not skipped.
        assertEquals(12, used(listOf(5, 12)).dueShown(min(12))?.minutes)
        history.startDay(2)
        assertEquals(5, used(listOf(5)).dueShown(min(6))?.minutes)
    }

    @Test fun movingBetweenActivitiesOfOneAppKeepsCounting() {
        val tracker = tracker()
        tracker.resume("video", "A", 0)
        tracker.resume("video", "B", min(2))
        tracker.pause("video", "A", min(2))
        assertEquals(5, tracker.due(min(5))?.minutes)
    }

    @Test fun restartDoesNotRepeatReminders() {
        val tracker = tracker()
        tracker.resume("social", "A", 0)
        tracker.pause("social", "A", min(6))
        tracker.resume("video", "A", min(6))
        tracker.skipReached(min(17))
        assertNull(tracker.due(min(17)))
        assertEquals(min(9), tracker.untilNext(min(17)))
        assertEquals(UsageReminder("video", 20), tracker.due(min(26)))
    }

    @Test fun reminderTimesAreSortedDistinctAndInRange() {
        assertEquals(listOf(3, 7), UsageBreakerSettings(minutes = listOf(7, 0, 3, 7, 9999)).normalized().minutes)
    }
}
