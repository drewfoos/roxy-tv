package tv.roxy.tv.player

import tv.roxy.tv.api.MediaStream

/**
 * What the server's facts about a file's picture decide before it is opened: how it is
 * decoded here, and whether it is opened at all as it is.
 */

/**
 * The picture is interlaced, by the only word worth trusting: its field order (ffprobe's
 * tt, bb, tb or bt). The web's rule (canPlay.ts `interlaced`).
 */
internal fun interlaced(video: MediaStream?): Boolean = video?.fieldOrder?.lowercase() in setOf("tt", "bb", "tb", "bt")

/**
 * The conversion an interlaced file opens as when it would be played as it is ([quality]
 * Original): the server's conversion deinterlaces it, the app cannot (mpv's deinterlacer is
 * a filter of FFmpeg's that the player's library is built without, and frames decoded into
 * the screen's surface never pass a filter). The file's own size, 1440p at most, as the
 * web's stand-in for a file it cannot play ([classHeight]: its class height, 0 unknown =
 * 1080p). Null: it plays as chosen.
 */
internal fun interlacedStandIn(video: MediaStream?, quality: QualityOption, classHeight: Int): QualityOption? {
    if (!interlaced(video) || !quality.isOriginal) return null
    val steps = QualityOption.Presets.filter { !it.isOriginal }
    val step = if (classHeight <= 0) 1080 else steps.firstOrNull { it.height <= 1440 && it.height * 0.94 <= classHeight }?.height ?: 480
    return QualityOption.Presets.first { it.height == step }
}

/**
 * The picture is decoded in software, not by the device's video decoder, because the
 * player's library could not say which decoder can: FFmpeg asks Android's decoders for
 * a profile it can name, and for one it cannot name it takes the first decoder of the
 * format, which then shows garbage or fails (Kodi sends these to software: HEVC
 * "there is no known hardware decoder for 12bit h265", 2020; H.264 4:4:4 and 4:2:2).
 * HEVC other than Main, Main 10 and Main Still Picture (Rext: 4:2:2, 4:4:4, 12-bit; SCC),
 * H.264's 4:2:2 and 4:4:4 profiles, and anything of more than 10 bits. Nothing is known of
 * a profile the server did not name: the decoder is asked as before.
 */
internal fun needsSoftwareDecoding(video: MediaStream?): Boolean {
    val v = video ?: return false
    val codec = v.codec.lowercase()
    val profile = v.profile.orEmpty().trim().lowercase()
    if ((codec == "hevc" || codec == "h264") && v.bitDepth > 10) return true
    return when (codec) {
        "hevc" -> profile.isNotEmpty() && profile !in setOf("main", "main 10", "main10", "main still picture")
        "h264" -> "4:4:4" in profile || "4:2:2" in profile
        else -> false
    }
}
