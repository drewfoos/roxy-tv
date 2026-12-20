package tv.roxy.tv.player

import android.content.Context
import android.content.SharedPreferences

/**
 * The codecs passthrough failed on, for one sound output, so later plays decode them here
 * at once.
 *
 * A first failure is kept for this run of the app only, and noted with its time; a second
 * one, on a later run within [AGAIN_WITHIN_MS] of the first, keeps the codec in the "audio"
 * preferences for good (until the setting is touched). One stall can have a cause of its
 * own: a soundbar still waking up on HDMI ARC as the film starts, a damaged track, a hiccup
 * of the device's sound system. Kept for good after one, a misfire would have sent every
 * Dolby Digital track, and all surround encoded to it, to the soundbar as stereo from then
 * on. Kodi made its own stall detector opt-in after it misfired on many devices (2024),
 * and retries a refused open once.
 *
 * What builds up to 0.6.66 remembered (under "passthroughFailed") is not believed and is
 * removed: their player library could pass nothing through (its FFmpeg was built without
 * the S/PDIF muxer), so every codec they tried is on that list, whatever the soundbar does.
 */
internal class PassthroughMemory(
    private val prefs: SharedPreferences,
    private val output: String,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val key = KEY + (if (output.isNotEmpty()) "|$output" else "")
    private val onceKey = ONCE_KEY + (if (output.isNotEmpty()) "|$output" else "")

    init { dropOld(prefs) }

    fun failed(codec: String): Boolean =
        "$output|$codec" in thisRun || codec in (prefs.getStringSet(key, emptySet()) ?: emptySet())

    /**
     * Passthrough of [codec] did not start on this output: it is decoded here for the rest
     * of this run, and for good when it did not start on an earlier run either, within
     * [AGAIN_WITHIN_MS]. True when it is now kept for good.
     */
    fun remember(codec: String): Boolean {
        thisRun += "$output|$codec"
        val at = now()
        val notes = prefs.getStringSet(onceKey, emptySet()).orEmpty()
        val mine = notes.filter { it.substringBefore('@') == codec }
        val earlier = mine.mapNotNull { it.substringAfter('@', "").toLongOrNull() }.maxOrNull()
        val rest = notes - mine.toSet()
        return if (earlier != null && at - earlier in 0..AGAIN_WITHIN_MS) {
            prefs.edit().putStringSet(key, prefs.getStringSet(key, emptySet()).orEmpty() + codec).putStringSet(onceKey, rest).apply()
            true
        } else {
            prefs.edit().putStringSet(onceKey, rest + "$codec@$at").apply()
            false
        }
    }

    companion object {
        private const val KEY = "passthroughFailed2"
        private const val OLD_KEY = "passthroughFailed"
        /** The first failure of a codec on an output, with its time ("ac3@<ms>"): a second within the window keeps it. */
        private const val ONCE_KEY = "passthroughFailedOnce"
        /** A second failure counts when it comes within this of the first (two weeks). */
        const val AGAIN_WITHIN_MS = 14L * 24 * 3600 * 1000

        /** "<output>|<codec>" pairs that failed in this run. */
        private val thisRun: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

        fun of(context: Context, output: String) =
            PassthroughMemory(context.applicationContext.getSharedPreferences("audio", Context.MODE_PRIVATE), output)

        /** Of [codecs], those decoded on [output] because passthrough failed there (this run, or for good): what the setting says. */
        fun failedOn(context: Context, output: String, codecs: List<String>): Set<String> =
            of(context, output).let { m -> codecs.filter { m.failed(it) }.toSet() }

        /** Forget every failure, for every sound output (the setting was touched). */
        fun forgetAll(prefs: SharedPreferences) {
            thisRun.clear()
            prefs.edit().apply { prefs.all.keys.filter { named(it, KEY) || named(it, OLD_KEY) || named(it, ONCE_KEY) }.forEach { remove(it) } }.apply()
        }

        /** A new run of the app, for tests: what failed in this one is forgotten, what was kept is not. */
        internal fun newRun() = thisRun.clear()

        private fun dropOld(prefs: SharedPreferences) {
            val old = prefs.all.keys.filter { named(it, OLD_KEY) }
            if (old.isNotEmpty()) prefs.edit().apply { old.forEach { remove(it) } }.apply()
        }

        /** [key] is [name] itself or [name] for one output ("name|output"). */
        private fun named(key: String, name: String) = key == name || key.startsWith("$name|")
    }
}
