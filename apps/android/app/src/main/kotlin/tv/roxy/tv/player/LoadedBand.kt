package tv.roxy.tv.player

/**
 * How far the seek bar shows as loaded (its lighter band), in seconds. A stream: as far as
 * mpv has read ahead (`demuxer-cache-time`). A download playing from this device: the whole
 * episode, all of it on the phone; mpv opens a file without its read-ahead cache (with it,
 * a download sat "buffering" at every start), so its read-ahead was a second past the dot
 * and the bar looked as if nothing had loaded. A download played as a conversion from the
 * server (another quality) is a stream.
 */
internal fun loadedToSec(fromDisk: Boolean, durationSec: Double, cacheEndSec: Double?): Double =
    if (fromDisk && durationSec > 0) durationSec else cacheEndSec ?: 0.0
