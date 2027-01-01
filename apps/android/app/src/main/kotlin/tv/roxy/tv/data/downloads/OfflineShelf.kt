package tv.roxy.tv.data.downloads

import tv.roxy.tv.api.Item

/*
 * What the phone shows from its downloads alone, with the server out of reach: the episode
 * a show's Play button starts, and a Continue Watching row. Both read the item snapshots in
 * the index, which offline playback keeps current (see Downloads.recordProgress).
 */

/** The download a show's (or film's) Play button starts, and the button's words. */
data class UpNext(val entry: DownloadEntry, val label: String)

/** When the item was last played, in ms; 0 when never or unreadable. */
internal fun playedAtMs(item: Item): Long =
    item.userData?.lastPlayedAt?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() } ?: 0L

/**
 * How an episode is called wherever it stands outside its season's list: "S1 E3", "Special 2",
 * "E120" where no season is known; "" for a film. Always with the season: "E3" alone could be
 * any season's.
 */
internal fun shortEpisode(item: Item): String {
    if (!item.isEpisode) return ""
    val n = item.indexAired ?: item.indexAbsolute
    val season = item.seasonAired
    return when {
        season == null -> if (n != null) "E$n" else ""
        season == 0 -> if (n != null) "Special $n" else "Special"
        n != null -> "S$season E$n"
        else -> "Season $season"
    }
}

/**
 * Play order for downloads: the order the series is watched in where every one of them
 * knows its place ([tv.roxy.tv.api.Item.watchOrder], see [tv.roxy.tv.ui.inPlayOrder]);
 * else by season with the specials last, then by number.
 */
internal fun inOrder(entries: List<DownloadEntry>): List<DownloadEntry> =
    if (entries.isNotEmpty() && entries.all { it.item.watchOrder != null }) entries.sortedBy { it.item.watchOrder }
    else entries.sortedWith(compareBy({ (it.item.seasonAired ?: it.seasonNumber ?: 0).let { s -> if (s == 0) Int.MAX_VALUE else s } }, { it.item.indexAired ?: it.item.indexAbsolute ?: 0 }))

/**
 * Of one title's downloads, the one to play next, among those finished downloading:
 * an episode stopped part-way that is still where the show stands (see [resumeIn]), else
 * the first unwatched one after the last watched, else the first unwatched, else (all
 * watched) the first again. Null when nothing has finished downloading. The server's
 * nextToPlay and the web's keep the same rule (the same cases in their tests).
 */
fun upNextOf(entries: List<DownloadEntry>): UpNext? {
    val done = inOrder(entries.filter { it.isDone })
    if (done.isEmpty()) return null
    fun words(verb: String, e: DownloadEntry) = listOf(verb, shortEpisode(e.item)).filter { it.isNotEmpty() }.joinToString(" ")
    val lastWatched = done.indexOfLast { it.item.isWatched }
    resumeIn(done, lastWatched)?.let { return UpNext(it, words("Resume", it)) }
    val next = done.drop(lastWatched + 1).firstOrNull { !it.item.isWatched } ?: done.firstOrNull { !it.item.isWatched }
    if (next != null) return UpNext(next, words("Play", next))
    return UpNext(done.first(), "Watch again")
}

/**
 * The download stopped part-way that a show's Play resumes, or null: Continue Watching's
 * rule, so the two name the same episode. One counts only when it was played at or after
 * the latest finish among [done] or, where either time is unknown, when it comes after the
 * last watched one in order ([lastWatched], -1 for none). Of those, the one played last;
 * on equal or unknown times the later in order. It took any episode stopped part-way,
 * however old: one left months ago made Play say "Resume E2" where the server offered E5.
 */
private fun resumeIn(done: List<DownloadEntry>, lastWatched: Int): DownloadEntry? {
    fun at(e: DownloadEntry): Long? = playedAtMs(e.item).takeIf { it > 0 } // 0: unknown
    val finished = done.filter { it.item.userData?.played == true }.mapNotNull(::at).maxOrNull()
    var best: DownloadEntry? = null
    done.forEachIndexed { i, e ->
        if (e.positionMs <= 0) return@forEachIndexed
        val t = at(e)
        val counts = if (t != null && finished != null) t >= finished else i >= lastWatched
        // done goes forward: on equal or unknown times the later wins.
        if (counts && (best == null || (t ?: Long.MIN_VALUE) >= (best?.let(::at) ?: Long.MIN_VALUE))) best = e
    }
    return best
}

/**
 * Continue Watching from the downloads: for each title that was started and is not
 * finished (something part-way, or something watched with an unwatched download left), its
 * [upNextOf], the title played latest first.
 */
fun continueFromDownloads(titles: List<DownloadedTitle>): List<DownloadEntry> =
    titles.mapNotNull { t ->
        val done = t.entries.filter { it.isDone }
        val started = done.any { it.positionMs > 0 || it.item.isWatched }
        val left = done.any { !it.item.isWatched }
        if (!started || !left) return@mapNotNull null
        val next = upNextOf(done)?.entry ?: return@mapNotNull null
        next to done.maxOf { playedAtMs(it.item) }
    }.sortedByDescending { it.second }.map { it.first }
