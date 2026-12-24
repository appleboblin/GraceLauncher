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
    /** The newest delivery that has started to arrive. */
    var latestDelivery = 0L
        private set
    /** The newest delivery the user has seen; saved, so a restart does not announce it again. */
    var viewedDelivery = 0L
        private set

    /** After a restart: [viewed] is the [viewedDelivery] saved before it. */
    fun restore(viewed: Long) { viewedDelivery = maxOf(viewedDelivery, viewed) }

    /**
     * A notification held until [releaseAt] was delivered for the first time. A group summary does
     * not [announce] anything itself, but shows that its delivery has started: its members can be
     * found later than the summary, after the user has viewed the list.
     */
    fun delivered(releaseAt: Long, announce: Boolean = true) {
        latestDelivery = maxOf(latestDelivery, releaseAt)
        if (announce && releaseAt > viewedDelivery) pending = true
    }

    /** The user is looking at the list, so everything delivered so far is known. */
    fun viewed() {
        viewedDelivery = maxOf(viewedDelivery, latestDelivery)
        pending = false
    }

    /** The summary was posted, or there was nothing to post. */
    fun settled() { pending = false }

    /**
     * Forgets deliveries later than [latestPossible]. They can only be in the future because the
     * clock was set back, and would silence the deliveries that are due before that time comes again.
     */
    fun forgetAfter(latestPossible: Long) {
        if (latestDelivery > latestPossible) latestDelivery = 0L
        if (viewedDelivery > latestPossible) viewedDelivery = 0L
    }
}
