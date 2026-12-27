package tv.roxy.tv.data

import tv.roxy.tv.api.Item

/**
 * The episodes of the last few shows played, in the order they are watched in, as last read
 * from the server. What follows an episode is known from it at once: the player asked for
 * the whole show again at each episode and knew of no next one until that was answered (its
 * Next button was gone for as long, on a slow line for seconds). It is still asked, behind
 * what is known here, and its answer is what counts.
 */
class ShowOrders {
    private val shows = LinkedHashMap<String, List<Item>>()

    /** [episodes] of a show, in play order, as the server gave them just now. */
    @Synchronized fun learn(seriesId: String, episodes: List<Item>) {
        shows.remove(seriesId) // (to the end: the last read is the last to go)
        if (episodes.isEmpty()) return
        // Order, names and pictures: a whole show's files are megabytes, and not needed here.
        shows[seriesId] = episodes.map { if (it.mediaSources.isEmpty()) it else it.copy(mediaSources = emptyList()) }
        while (shows.size > KEPT) shows.remove(shows.keys.first())
    }

    /** The show [episodeId] is an episode of, in play order; null: not read yet. */
    @Synchronized fun with(episodeId: String): List<Item>? = shows.values.firstOrNull { eps -> eps.any { it.id == episodeId } }

    companion object {
        private const val KEPT = 3
    }
}
