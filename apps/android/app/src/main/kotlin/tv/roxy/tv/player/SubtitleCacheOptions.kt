package tv.roxy.tv.player

/**
 * How much libass may keep of what it rendered. By itself it keeps up to 10,000 outlines and
 * 192 MB of bitmaps (128 MB as they are, 64 MB blended), and an episode with heavy typesetting
 * fills that: on the TV (32-bit, 2.4 GB) the app grew by as much while it played. On a device
 * short of memory it is held to 3,000 outlines and 80 MB, 48 of them for finished lines and 32
 * for the glyphs they are made of (libass/0007); what no longer fits is rendered again when it
 * comes back, by the subtitles' own thread, not the picture's. Not less: a page of text that
 * scrolls (My Dress-Up Darling S01E07 at 12:38) needs 37 MB of finished lines, and with 21, as
 * a limit of 64 was shared out before, every one of its frames was drawn anew and came late.
 * [bench]: `adb shell setprop debug.roxy.subcache <MB>` sets the bitmaps' limit on any device
 * (0: libass's own limits).
 */
internal fun subtitleCacheOptions(lowRam: Boolean, bench: String? = null): List<Pair<String, String>> {
    val megabytes = bench?.toIntOrNull() ?: if (lowRam) 80 else 0
    return if (megabytes > 0) listOf("sub-bitmap-max-size" to megabytes.toString(), "sub-glyph-limit" to "3000") else emptyList()
}
