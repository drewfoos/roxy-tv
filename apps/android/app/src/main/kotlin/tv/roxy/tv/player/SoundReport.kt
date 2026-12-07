package tv.roxy.tv.player

/**
 * The sound diagnostics shown in the stats overlay: what was read off a device with adb
 * before. Each line says one thing in plain words, so a viewer can read it out.
 */
object SoundReport {
    /** How many of the last things that happened are kept. */
    const val EVENTS = 5

    /**
     * [way]: how the playing track goes out (Sound.describe). [output]: what the sound
     * output is and takes. [failed]: codecs passthrough failed on, on this output. The
     * rest is what mpv has open now: its sound output ([ao]) and the [format], [rate] and
     * [channels] it was opened with, the [filters] in its chain, and how far sound and
     * picture are apart ([sync], seconds). [events]: the last things that happened.
     */
    fun lines(
        way: String, output: String, failed: List<String>, ao: String?, format: String?, rate: Int?, channels: String?,
        filters: String, sync: Double?, events: List<String>,
    ): List<String> = buildList {
        add("sound: $way")
        add("output: " + output.ifEmpty { "not looked at" })
        if (failed.isNotEmpty()) add("failed on this output, decoded here since: ${failed.joinToString(", ")} (Settings, Soundbar Passthrough: pick an option to try again)")
        add("opened: " + opened(ao, format, rate, channels) + (if (filters.isEmpty()) "" else "  filters: ${filterNames(filters)}") +
            (if (sync == null) "" else "  sound ahead of picture by %+.0f ms".format(sync * 1000)))
        events.takeLast(EVENTS).forEach { add("  $it") }
    }

    /** "audiotrack, Dolby Digital frames at 48 kHz" / "audiotrack, PCM float 5.1 at 48 kHz" / "nothing yet". */
    internal fun opened(ao: String?, format: String?, rate: Int?, channels: String?): String {
        if (ao == null || format == null) return "nothing yet"
        val what = when {
            format == "spdif-ac3" -> "Dolby Digital frames, untouched by this device"
            format == "spdif-dts" -> "DTS frames, untouched by this device"
            format.startsWith("spdif") -> "$format, untouched by this device"
            else -> "PCM $format" + (channels?.let { " $it" } ?: "")
        }
        return "$ao, $what" + (rate?.let { " at ${it / 1000.0} kHz".replace(".0 kHz", " kHz") } ?: "")
    }

    /** mpv's filter chain without its options: "lavcac3enc (encodes to Dolby Digital)". */
    internal fun filterNames(filters: String): String =
        filters.split(',').map { it.substringBefore('=').substringBefore(':').trim() }.filter { it.isNotEmpty() && !it.contains('=') }
            .filterNot { it in setOf("tospdif", "bitrate", "minch") }
            .joinToString(", ") { if (it == "lavcac3enc") "lavcac3enc (encodes to Dolby Digital)" else it }
}
