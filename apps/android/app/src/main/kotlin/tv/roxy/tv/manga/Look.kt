package tv.roxy.tv.manga

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** How manga is shown on this phone: the device's own, as the web keeps it for each browser (look.ts). What belongs to a series (its mode, its direction) is the server's (MangaChoices). */
@Serializable
data class MangaLook(
    /** Books on a shelf by their backs; else a grid of covers. */
    val shelf: Boolean = true,
    /** The order of the library (ui/phone/manga/Find.kt). */
    val sort: String = "title",
    /** A page whole on the screen; else as wide as the screen, and read down. */
    val whole: Boolean = true,
    /** What is around a page: "black", "grey" or "white". */
    val back: String = "black",
    /** A page slides away under the finger's tap; else it is simply changed. (A swipe always moves it.) */
    val slides: Boolean = true,
) {
    fun kept(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        /** What [kept] says; nothing kept, or nothing this app can read: as it is at first. */
        fun of(kept: String?): MangaLook = kept?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() } ?: MangaLook()
    }
}
