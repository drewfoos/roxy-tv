package tv.roxy.tv.player

import android.content.Context
import android.content.SharedPreferences

/**
 * The codecs passthrough failed on, for one sound output, so later plays decode them here
 * at once: kept for this run of the app and in the "audio" preferences.
 *
 * What builds up to 0.6.66 remembered (under "passthroughFailed") is not believed and is
 * removed: their player library could pass nothing through (its FFmpeg was built without
 * the S/PDIF muxer), so every codec they tried is on that list, whatever the soundbar does.
 */
internal class PassthroughMemory(private val prefs: SharedPreferences, private val output: String) {
    private val key = KEY + (if (output.isNotEmpty()) "|$output" else "")

    init { dropOld(prefs) }

    fun failed(codec: String): Boolean =
        "$output|$codec" in thisRun || codec in (prefs.getStringSet(key, emptySet()) ?: emptySet())

    fun remember(codec: String) {
        thisRun += "$output|$codec"
        prefs.edit().putStringSet(key, prefs.getStringSet(key, emptySet()).orEmpty() + codec).apply()
    }

    companion object {
        private const val KEY = "passthroughFailed2"
        private const val OLD_KEY = "passthroughFailed"

        /** "<output>|<codec>" pairs that failed in this run. */
        private val thisRun: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

        fun of(context: Context, output: String) =
            PassthroughMemory(context.getSharedPreferences("audio", Context.MODE_PRIVATE), output)

        /** Forget every failure, for every sound output (the setting was touched). */
        fun forgetAll(prefs: SharedPreferences) {
            thisRun.clear()
            prefs.edit().apply { prefs.all.keys.filter { named(it, KEY) || named(it, OLD_KEY) }.forEach { remove(it) } }.apply()
        }

        private fun dropOld(prefs: SharedPreferences) {
            val old = prefs.all.keys.filter { named(it, OLD_KEY) }
            if (old.isNotEmpty()) prefs.edit().apply { old.forEach { remove(it) } }.apply()
        }

        /** [key] is [name] itself or [name] for one output ("name|output"). */
        private fun named(key: String, name: String) = key == name || key.startsWith("$name|")
    }
}
