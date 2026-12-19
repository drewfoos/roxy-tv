package tv.roxy.tv.player

import tv.roxy.tv.api.MediaStream

/** What the server says of a file's picture before it is opened: how it is encoded for light, and its size as shown. */
internal data class KnownPicture(val gamma: String, val width: Int, val height: Int)

/**
 * The picture of the file about to be opened, when the server's facts say it is an HDR10
 * (also HDR10+) or HLG one; null otherwise. Told by how the picture is encoded for light,
 * which for Dolby Vision is the picture underneath: profiles 7 and 8 carry an HDR10 or HLG
 * one and play as that, profile 5 has none and is left to mpv. The name of the range alone
 * says so too, for a server that sends nothing more.
 */
internal fun knownPicture(streams: List<MediaStream>?): KnownPicture? {
    val video = streams?.firstOrNull { it.type == "video" } ?: return null
    if (video.dvProfile == 5) return null
    val gamma = when {
        video.colorTransfer == "smpte2084" -> "pq"
        video.colorTransfer == "arib-std-b67" -> "hlg"
        video.rangeType == "HDR10" || video.rangeType == "HDR10+" -> "pq"
        video.rangeType == "HLG" -> "hlg"
        else -> return null
    }
    // The shape as shown (pixels that are not square, a turned picture), as mpv's own word is
    // once the file is open (video-params/dw, dh): the stored size boxed it wrongly until then.
    val (w, h) = video.shownSize
    if (w <= 0 || h <= 0) return null
    return KnownPicture(gamma, w, h)
}

/**
 * Whether a picture of [gamma] (mpv's name: pq, hlg, bt.1886...) goes to the device's own
 * video hardware. [bench]: the `debug.roxy.hdr` switch (`native`: as if the setting were
 * on and the display took HDR; `native-all`: every file). [hdrNative]: the setting.
 * [hdrDisplay]: the display takes HDR10/HLG.
 */
internal fun wantsNativeHdr(gamma: String, bench: String?, hdrNative: Boolean, hdrDisplay: Boolean): Boolean {
    if (bench == "native-all") return true
    return (bench == "native" || (hdrNative && hdrDisplay)) && (gamma == "pq" || gamma == "hlg")
}

/**
 * mpv's last word when a picture's chain cannot open: on the native HDR output, a decoder
 * that did not open there (no hardware decoder for the file, a level it refuses, a second
 * one it cannot make) leaves mpv with software frames the output cannot show. Seen on the
 * emulator: "MediaCodec 0x0 failed to start", "Using software decoding", "Cannot convert
 * decoder/filter output to any format supported by the output", then this line, and the
 * sound played on over a black picture.
 */
internal fun nativeChainFailed(line: String): Boolean = line.contains("Could not initialize video chain")
