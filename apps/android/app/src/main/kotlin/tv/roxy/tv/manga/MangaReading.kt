package tv.roxy.tv.manga

import android.content.Context
import android.net.ConnectivityManager
import tv.roxy.tv.api.MangaHome
import tv.roxy.tv.api.MangaSeriesPage
import tv.roxy.tv.api.MangaVolumePage
import tv.roxy.tv.api.RoxyApi
import tv.roxy.tv.api.ShelfSeries
import java.io.File

/**
 * What the manga side holds for the whole app (RoxyApp.manga): the places not told yet,
 * the pages' files, how fast they come, and the last answers, so a page come back to is
 * drawn at once and corrected when the server has answered.
 */
class MangaReading(context: Context, private val api: RoxyApi, private val profile: () -> String?) {
    val line = Line { context.getSystemService(ConnectivityManager::class.java)?.let { it.isActiveNetworkMetered && it.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED } == true }
    val places = Places(context.getSharedPreferences("roxy-manga", Context.MODE_PRIVATE), { profile().orEmpty() }, tell = api.manga::progress)
    val files = PageFiles(File(context.cacheDir, "manga-pages"), { api.http }, line, keyOf = { api.imageCacheKey(it) ?: it })

    /** An answer as it was, for the profile it was given to. */
    inner class Last<T> {
        private val all = object : LinkedHashMap<String, T>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>?) = size > 20
        }
        private fun mine(id: String) = (profile() ?: "-") + ":" + id
        @Synchronized operator fun get(id: String): T? = all[mine(id)]
        @Synchronized operator fun set(id: String, what: T) { all[mine(id)] = what }
        @Synchronized fun remove(id: String): T? = all.remove(mine(id))
    }

    val homes = Last<MangaHome>()
    val shelves = Last<List<ShelfSeries>>()
    val series = Last<MangaSeriesPage>()
    /** Volumes read ahead (the next one, near a volume's end); each is taken once: how far one is in it moves. */
    val volumes = Last<MangaVolumePage>()

}
