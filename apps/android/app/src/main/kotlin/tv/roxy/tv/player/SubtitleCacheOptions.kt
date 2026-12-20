package tv.roxy.tv.player

/**
 * How much libass may keep of what it rendered. By itself it keeps up to 10,000 outlines and
 * 192 MB of bitmaps (128 MB as they are, 64 MB blended), and an episode with heavy typesetting
 * fills that: on the TV (32-bit, 2.4 GB) the app grew by as much while it played. On a device
 * short of memory it is held to 3,000 outlines and 96 MB (64 + 32); what no longer fits is
 * rendered again when it comes back, by the subtitles' own thread, not the picture's.
 * [bench]: `adb shell setprop debug.roxy.subcache <MB>` sets the bitmaps' limit on any device
 * (0: libass's own limits).
 */
internal fun subtitleCacheOptions(lowRam: Boolean, bench: String? = null): List<Pair<String, String>> {
    val megabytes = bench?.toIntOrNull() ?: if (lowRam) 64 else 0
    return if (megabytes > 0) listOf("sub-bitmap-max-size" to megabytes.toString(), "sub-glyph-limit" to "3000") else emptyList()
}
