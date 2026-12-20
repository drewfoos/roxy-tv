package tv.roxy.tv.player

import android.content.Context
import android.content.SharedPreferences

/**
 * The viewer's own corrections of timing, kept on this device only (nothing goes to the
 * server): how much later or earlier the sound plays against the picture, per sound output,
 * and the subtitles, per title and track. mpv applies them as `audio-delay` and `sub-delay`.
 *
 * Kodi has had both for twenty years (an offset per file, set from the player in 25 ms and
 * 0.1 s steps), and its log of device-latency fixes shows why: a soundbar or receiver adds
 * a delay of its own that no player can ask it for. The delay belongs to the output, not
 * to a file, so the sound's is kept for the output; and for the way the sound is sent to
 * it, because what the device counts differs: decoded sound's delay through the device is
 * counted by the player, a Dolby Digital or DTS stream's is not (finding 3 of the audio
 * review), so one setting would leave the other way out of step by that much.
 *
 * A subtitle's offset belongs to that subtitle (Kodi reset its offset when another file was
 * chosen, 2012): kept for the title and the track, and another track starts at 0.
 */
internal object Offsets {
    /** One step of the sound's offset, in milliseconds (Kodi's). */
    const val AUDIO_STEP_MS = 25
    /** The sound's offset stays within this, either way. */
    const val AUDIO_MAX_MS = 2_000
    /** One step of a subtitle's offset, and the larger one. */
    const val SUB_STEP_MS = 100
    const val SUB_BIG_STEP_MS = 1_000
    /** A subtitle's offset stays within this, either way (Kodi's range since 2014). */
    const val SUB_MAX_MS = 60_000
    /** Titles whose subtitle offset is kept; the oldest set go first. */
    const val SUB_KEPT = 300

    fun stepped(now: Int, by: Int, max: Int): Int = (now + by).coerceIn(-max, max)

    /**
     * Which sound offset a track uses: the output's ([device]: which output sound goes to;
     * "" where the device does not tell) and how it is sent there: a stream of the format's
     * own frames (untouched, its core, or encoded to Dolby Digital) or decoded sound.
     */
    fun audioKey(device: String, way: SoundWay): String = device + "|" + if (way == SoundWay.Decoded) "pcm" else "bitstream"

    /**
     * Which subtitle a title's offset belongs to: a file beside the video by the server's
     * number for it ([sidecar]), a track of the file by its language and title (the same
     * in the file and in a conversion of it, whose numbers are its own).
     */
    fun subtitleKey(sidecar: Int?, lang: String, title: String): String =
        if (sidecar != null) "file:$sidecar" else "track:${lang.lowercase()}|$title"

    /** "+25 ms", "−1.2 s", "0". */
    fun label(ms: Int): String {
        if (ms == 0) return "0"
        val sign = if (ms > 0) "+" else "−"
        val a = kotlin.math.abs(ms)
        return if (a < 1000) "$sign$a ms" else sign + "%.1f s".format(java.util.Locale.ROOT, a / 1000.0).replace(".0 s", " s")
    }
}

/** Where the offsets are kept ("player-offsets"). */
internal class OffsetStore(private val prefs: SharedPreferences, private val now: () -> Long = System::currentTimeMillis) {
    fun audio(key: String): Int = prefs.getInt("audio|$key", 0)

    fun setAudio(key: String, ms: Int) {
        prefs.edit().apply { if (ms == 0) remove("audio|$key") else putInt("audio|$key", ms) }.apply()
    }

    /** The offset kept for [item]'s subtitle [track]; 0 for another track or none. */
    fun subtitle(item: String, track: String): Int {
        val v = prefs.getString("sub|$item", null) ?: return 0
        val parts = v.split('\u001f')
        if (parts.size != 3 || parts[1] != track) return 0
        return parts[2].toIntOrNull() ?: 0
    }

    fun setSubtitle(item: String, track: String, ms: Int) {
        val e = prefs.edit()
        if (ms == 0) e.remove("sub|$item") else e.putString("sub|$item", "${now()}\u001f$track\u001f$ms")
        // Kept for the newest [Offsets.SUB_KEPT] titles set.
        val all = prefs.all.filterKeys { it.startsWith("sub|") && it != "sub|$item" }
            .mapNotNull { (k, v) -> (v as? String)?.substringBefore('\u001f')?.toLongOrNull()?.let { k to it } }
        val over = all.size + (if (ms == 0) 0 else 1) - Offsets.SUB_KEPT
        if (over > 0) all.sortedBy { it.second }.take(over).forEach { e.remove(it.first) }
        e.apply()
    }

    companion object {
        // The application's context: its preferences folder is known from the app's start (where
        // these are read ahead, RoxyApp.PREFS_READ_AHEAD); an activity's looks for it again (L10).
        fun of(context: Context) = OffsetStore(context.applicationContext.getSharedPreferences("player-offsets", Context.MODE_PRIVATE))
    }
}
