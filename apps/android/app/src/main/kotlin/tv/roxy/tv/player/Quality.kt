package tv.roxy.tv.player

import java.util.Locale

/**
 * One quality: the file itself (direct play), or an H.264 conversion the server makes while
 * it plays, named by its resolution the way YouTube does.
 *
 * Two kinds of conversion. A FULL one ("1080p" of a 4K film) is for a screen or a line that
 * cannot take the file: [kbps] is its picture's rate, its sound comes on top. A LIGHT one is
 * for a slow or a metered line: [kbps] is the most the whole stream takes, and the server
 * makes it with its processor (`light=1`), which spends what a picture needs where a
 * graphics card fills the rate it is given.
 *
 * Everything at 1080p and below a file's own quality is light (measured 2026-12-26 on eight
 * films and episodes, likeness to the original as SSIM: 1080p light at 1.7 Mb/s is within
 * 0.001-0.007 of the graphics card's 720p at 4 Mb/s, and 720p light at 0.9 is as good as its
 * 480p at 1.25). Before, 720p took 4.3 Mb/s: more than four in five of a library's 1080p
 * files, which "a lower quality" then made worse AND heavier.
 */
data class QualityOption(
    val key: String,
    val label: String,
    val height: Int,
    val kbps: Int,
    val light: Boolean = false,
    /** What it takes of the line, for the menu's row ("6.5 Mbit/s", "up to 2 Mbit/s"); null when not known. */
    val rate: String? = null,
) {
    val isOriginal: Boolean get() = height == 0

    /** No quality of its own: what the line carries says what plays ([AutoQuality]). */
    val isAuto: Boolean get() = key == AUTO

    /** The most the whole stream takes of the line, in kb/s; 0 for the file itself (its own rate is the file's to say). */
    val streamKbps: Int get() = when { isOriginal || isAuto -> 0; light -> kbps; else -> kbps + SOUND_KBPS }

    /**
     * This quality held to [limitKbps] (0: no limit): as it is where it fits, a light one at a
     * lower rate down to [LEAST_SHARE] of its own; null where it cannot be had for that.
     */
    fun within(limitKbps: Int): QualityOption? = when {
        isOriginal || limitKbps <= 0 || streamKbps <= limitKbps -> this
        light && limitKbps >= kbps * LEAST_SHARE -> copy(kbps = limitKbps / 10 * 10)
        else -> null
    }

    /** What the server is asked for of a file of [fileKbps] (0: not known): never more than a light stream of it is worth. */
    fun forFile(fileKbps: Int): QualityOption = within(lighterThan(fileKbps)) ?: this

    /**
     * Whether this quality is worth a conversion of a file of [fileKbps] (0: not known) and
     * class height [classHeight] that nobody asked to see converted: one from the settings, or
     * a pick made for the episode before. Such a choice says "no more than this", and a file
     * that takes no more plays as it is. [slack]: how far past it a file may go all the same.
     */
    fun worthIt(fileKbps: Int, classHeight: Int, slack: Double = 1.0): Boolean = when {
        isOriginal -> false
        fileKbps > 0 -> fileKbps > streamKbps * slack
        classHeight <= 0 -> true
        light -> classHeight >= height * 0.94
        else -> classHeight > height * 1.06
    }

    companion object {
        /** What the sound of a full conversion is counted as, on top of its picture. */
        const val SOUND_KBPS = 256

        /** A light stream is not asked for at less than this share of its rate: below it the next size down looks better. */
        const val LEAST_SHARE = 0.7

        const val AUTO = "auto"

        val Original = QualityOption("original", "Best", 0, 0)
        val Auto = QualityOption(AUTO, "Auto", -1, 0)

        /** What the settings offer. */
        val Settings: List<QualityOption> get() = listOf(Auto) + Presets

        /** The choices, the heaviest first. */
        val Presets = listOf(
            Original,
            QualityOption("2160", "4K", 2160, 40000),
            QualityOption("1440", "1440p", 1440, 16000),
            QualityOption("1080", "1080p", 1080, 8000),
            QualityOption("1080-light", "1080p light", 1080, 2000, light = true),
            QualityOption("720", "720p", 720, 1200, light = true),
            QualityOption("480", "480p", 480, 600, light = true),
        )

        /**
         * The conversions that stand in for a file this app cannot show as it is (see
         * [interlacedStandIn]): for its picture, not for the line, so all of them are full ones.
         */
        val StandIns = listOf(
            QualityOption("1440", "1440p", 1440, 16000),
            QualityOption("1080", "1080p", 1080, 8000),
            QualityOption("720-full", "720p", 720, 4000),
            QualityOption("480-full", "480p", 480, 1500),
        )

        /** "1080p" for a 1038- or 1080-line picture, "4K" for 2160 lines: what people call it. */
        fun resolutionLabel(height: Int): String? = height.takeIf { it > 0 }?.let { h ->
            when (val std = listOf(4320, 2160, 1440, 1080, 720, 576, 480, 360).firstOrNull { h >= it * 0.94 }) {
                4320 -> "8K"
                2160 -> "4K"
                null -> "${h}p"
                else -> "${std}p"
            }
        }

        /** "6.5 Mbit/s", "2 Mbit/s", "40 Mbit/s": a rate as people read it. */
        fun rateLabel(kbps: Int): String {
            val tenths = if (kbps >= 10_000) (kbps + 500) / 1000 * 10 else (kbps + 50) / 100
            val shown = maxOf(tenths, 1)
            return (if (shown % 10 == 0) "${shown / 10}" else String.format(Locale.ROOT, "%.1f", shown / 10.0)) + " Mbit/s"
        }

        /**
         * The height that names a picture's size: its own, or, for a picture wider than
         * 16:9, the height a 16:9 picture of its width has. A 3840 x 1604 film is 4K (2160)
         * and a 1920 x 802 one 1080p, which is how the server's conversions count them. By
         * height alone the 4K film was "1440p" with a second "1440p" listed under it, and
         * every wide 1080p film "720p" over a "720p".
         */
        fun classHeight(width: Int, height: Int): Int =
            if (height <= 0) 0 else maxOf(height, if (width > 0) (width * 9 + 8) / 16 else 0)

        /** [classHeight] of a file's picture, from its streams; 0 when it is not known. */
        fun classHeight(streams: List<tv.roxy.tv.api.MediaStream>?): Int =
            streams?.firstOrNull { it.type == "video" }?.let { classHeight(it.width, it.height) } ?: 0

        /** A conversion is worth offering from a fifth lighter than the file: the most it may take of the line. */
        private fun lighterThan(fileKbps: Int): Int = if (fileKbps <= 0) 0 else (fileKbps * 0.8).toInt()

        /**
         * The menu for a video of class height [sourceHeight] (see [classHeight]; 0 not known)
         * and [fileKbps] (0 not known): the file itself under its resolution, then what is really
         * less than it: full conversions of a smaller picture, light ones of its own size too,
         * and none that is not at least a fifth lighter than the file.
         */
        fun forSource(sourceHeight: Int, fileKbps: Int = 0): List<QualityOption> {
            val top = Original.copy(label = resolutionLabel(sourceHeight) ?: Original.label, rate = if (fileKbps > 0) rateLabel(fileKbps) else null)
            val lower = Presets.filter { !it.isOriginal }.mapNotNull { o ->
                val sizeFits = sourceHeight <= 0 || (if (o.light) o.height * 0.94 <= sourceHeight else o.height < sourceHeight * 0.94)
                if (sizeFits) o.within(lighterThan(fileKbps))?.shown(sourceHeight) else null
            }
            return listOf(top) + lower
        }

        fun byKey(key: String): QualityOption = (Presets + StandIns + Auto).firstOrNull { it.key == key } ?: Original
    }

    /** As the menu shows it: with its rate, and told from the file itself where it is of the same size. */
    internal fun shown(sourceHeight: Int): QualityOption = copy(
        label = if (light && !label.endsWith(LIGHT) && sourceHeight > 0 && height >= sourceHeight * 0.94) label + LIGHT else label,
        rate = "up to " + rateLabel(streamKbps),
    )

    /** As the settings list it: "1080p light, up to 2 Mbit/s". */
    val settingLabel: String get() = if (isAuto) "Auto, follows your connection" else if (isOriginal) label else "$label, up to ${rateLabel(streamKbps)}"
}

private const val LIGHT = " light"

/** The Quality menu's entries and the line under them. */
data class QualityMenu(val options: List<QualityOption>, val note: String?)

/**
 * What the Quality menu offers. Every entry but the top one is a transcode the server makes
 * while it plays, so they are listed only when the server can be asked: there is a source
 * to name ([hasSource]), someone is [signedIn], and, for a download ([local]), the server
 * answers ([serverOnline]). A download away from the server lists its own file alone and
 * says why. (Signed in is not "connected": the menu used to offer 720p on a plane.) A
 * stream that lost the server keeps its list: the player is reconnecting, and the choice is
 * for when it is back.
 *
 * [playing]: the conversion that plays, as it was asked for (null: the file itself). It is in
 * the list whatever the file is, at the rate it really has. [auto]: Auto chose it, and its row
 * says so (it is offered with what the server streams, first in the list).
 */
internal fun qualityMenu(sourceHeight: Int, hasSource: Boolean, signedIn: Boolean, local: Boolean, serverOnline: Boolean, fileKbps: Int = 0, playing: QualityOption? = null, auto: Boolean = false): QualityMenu {
    val offered = QualityOption.forSource(sourceHeight, fileKbps)
    val now = playing?.takeIf { !it.isOriginal }?.shown(sourceHeight)
    val all = when {
        now == null -> offered
        offered.any { it.key == now.key } -> offered.map { if (it.key == now.key) now else it }
        else -> offered.take(1) + (offered.drop(1) + now).sortedByDescending { it.streamKbps }
    }
    return when {
        !hasSource || !signedIn -> QualityMenu(all.take(1), if (local) "Downloads play from this device at their original quality." else null)
        local && !serverOnline -> QualityMenu(all.take(1), "Not connected to Roxy: this download plays from this device at its original quality.")
        local -> QualityMenu(all, "Downloaded: the top quality plays from this phone; lower ones stream from the server.")
        else -> {
            val plays = all.firstOrNull { it.key == (now ?: all.first()).key } ?: all.first()
            QualityMenu(listOf(QualityOption.Auto.copy(rate = if (auto) NOW + plays.label else "the best your connection has room for")) + all, null)
        }
    }
}

private const val NOW = "now "

/** The quality chosen, as the settings' first page has it: "1080p", "Auto (1080p light)". */
internal fun chosenQuality(options: List<QualityOption>, key: String): String {
    val o = options.firstOrNull { it.key == key } ?: QualityOption.byKey(key)
    return if (o.isAuto && o.rate?.startsWith(NOW) == true) "${o.label} (${o.rate.removePrefix(NOW)})" else o.label
}
