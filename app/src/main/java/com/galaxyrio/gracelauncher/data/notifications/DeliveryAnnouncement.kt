package com.galaxyrio.gracelauncher.data.notifications

/**
 * Decides whether a delivery still needs its summary notification. The system re-posts the held
 * notifications of one delivery over several seconds or more, so some can arrive after the user has
 * already opened the list. Those join it silently: each delivery is announced only until it is viewed.
 */
internal class DeliveryAnnouncement {
    /** Whether something new was delivered that the user has not been told about or seen. */
    var pending = false
        private set
    private var latestDelivery = 0L
    private var viewedDelivery = 0L

    /** A notification held until [releaseAt] was delivered for the first time. */
    fun delivered(releaseAt: Long) {
        if (releaseAt <= viewedDelivery) return
        latestDelivery = maxOf(latestDelivery, releaseAt)
        pending = true
    }

    /** The user is looking at the list, so everything delivered so far is known. */
    fun viewed() {
        viewedDelivery = latestDelivery
        pending = false
    }

    /** The summary was posted, or there was nothing to post. */
    fun settled() { pending = false }
}
