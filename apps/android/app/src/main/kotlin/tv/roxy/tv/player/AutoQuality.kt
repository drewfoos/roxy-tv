package tv.roxy.tv.player

/**
 * "Auto": which quality plays is the line's to say. The web's rules are the same
 * (player/autoQuality.ts), and so are the tests (AutoQualityTest, autoQuality.test.ts):
 * change both.
 *
 * What the line carries is seen on the video itself: nothing is downloaded to find out.
 *  - A film begins with the best the line is known to have room for (what it carried when
 *    something was last watched this way), at home with the file itself ([firstChoice]).
 *  - It goes down as soon as what plays cannot be kept up with, straight to what can
 *    ([SlowLink], which does so for a quality from the settings too).
 *  - It goes up after a while without trouble, by trying ([AutoUp]): the better stream is
 *    opened beside the one that plays ([ChangeOver]), and only one that comes in fast enough
 *    ([Trial]) is gone over to. One that does not is let go of, and nobody has seen anything.
 */
internal object AutoQuality {
    /** How much of the line a film may take that begins on it: less than all, for its heavy scenes and the line's bad moments. */
    private const val FIRST_SHARE = 0.75
    /** The most that is begun with away from home where nothing is known of the line: 1080p light. */
    private const val GUESS_KBPS = 2000
    /** A file this much heavier than that is no worse to begin with: it is not worth a conversion. */
    private const val GUESS_SLACK = 1.25

    /** How far ahead of the viewer's place a better stream is tried, in seconds: long enough to see how fast it comes in. */
    const val TRY_LEAD_SEC = 12.0
    /** Seconds read ahead at which a film plays easily. (mpv says how much it has; some browsers do not, hence the web's five.) */
    const val EASY_AHEAD_SEC = 15.0
    /** With less than this of the old stream left, what is tried is let go of. */
    const val LEAST_AHEAD_SEC = 1.5

    /** What can play, and what it takes of the line in kb/s (0: not known). */
    data class Choice(val quality: QualityOption, val kbps: Int)

    /** What is known of a line: what it carries ([sure]: it could not keep up with more), or at least carries. */
    data class Known(val kbps: Int, val sure: Boolean)

    /** What Auto begins with; [guess]: the line may well carry more, nothing says it does not. */
    data class First(val quality: QualityOption, val guess: Boolean)

    /**
     * Everything Auto can choose from for a file of class height [sourceHeight] and [fileKbps]
     * (0: not known), the heaviest first: the file itself ([standIn] where this app cannot show
     * it as it is, see [interlacedStandIn]), then what is lighter.
     */
    fun choices(sourceHeight: Int, fileKbps: Int, standIn: QualityOption? = null): List<Choice> {
        val top = if (standIn == null) Choice(QualityOption.Original, fileKbps) else Choice(standIn, standIn.streamKbps)
        val lower = QualityOption.forSource(sourceHeight, if (standIn == null) fileKbps else 0).drop(1).filter { standIn == null || it.streamKbps < standIn.streamKbps }
        return listOf(top) + lower.map { Choice(it, it.streamKbps) }
    }

    /**
     * What a film begins with, of [all] (see [choices]), by what is known of the line (null:
     * nothing); [home]: the server is on this network.
     */
    fun firstChoice(all: List<Choice>, line: Known?, home: Boolean): First {
        val top = all.first()
        val lower = all.drop(1)
        val unknown = if (home || top.kbps in 1..(GUESS_KBPS * GUESS_SLACK).toInt()) top else lower.firstOrNull { it.kbps <= GUESS_KBPS } ?: lower.lastOrNull() ?: top
        val guess = !(home && unknown == top)
        if (line == null) return First(unknown.quality, guess)
        val room = (line.kbps * FIRST_SHARE).toInt().coerceAtLeast(1)
        // (A file whose size is not known is the line's own at home, and too much anywhere else.)
        val fits = if (if (top.kbps > 0) top.kbps <= room else home) top else best(lower, room) ?: lower.lastOrNull() ?: top
        if (line.sure) return First(fits.quality, guess = false)
        // (That it carried so much at least is no reason to begin with less than if nothing were known.)
        return First((if (unknown == top || (fits != top && fits.kbps <= unknown.kbps)) unknown else fits).quality, guess)
    }

    /** The best of [of] there is room for, a light one at a lower rate where it takes that. */
    private fun best(of: List<Choice>, room: Int): Choice? = of.firstNotNullOfOrNull { c -> c.quality.within(room)?.let { Choice(it, it.streamKbps) } }
}

/** When something better is tried, and what. One stream after another, and none once one was tried in vain. */
internal class AutoUp(
    /** Nothing says that the line carries no more than this (see [AutoQuality.First]). */
    private var guess: Boolean,
) {
    private var easyMs = 0L
    private var lookedMs: Long? = null
    private var done = false

    /**
     * A look (twice a second). [easy]: the film plays, and enough of it is read ahead;
     * [trouble]: it stood for want of data. [now]: what plays takes, in kb/s; [line]: what the
     * line was seen to carry lately (null: not measured). What is to be tried, or null.
     */
    fun look(nowMs: Long, easy: Boolean, trouble: Boolean, all: List<AutoQuality.Choice>, now: Int, line: Int?): AutoQuality.Choice? {
        // (A device that slept in between was not without trouble for so long.)
        val since = lookedMs?.let { (nowMs - it).coerceAtMost(2_000) } ?: 0L
        lookedMs = nowMs
        if (trouble) easyMs = 0
        // (Paused, or in the seconds after a seek: that time counts neither way.)
        if (!easy || trouble || done) return null
        easyMs += since
        if (easyMs < (if (guess) EASY_GUESS_MS else EASY_MS) || now <= 0) return null
        // (Whatever the size of a file is that is not known: it is tried last, a step at a time.)
        val better = all.filter { it.kbps <= 0 || it.kbps > now * 1.05 }
        val roomy = line?.let { better.firstOrNull { c -> c.kbps > 0 && c.kbps * UP_ROOM <= it } }
        return roomy ?: better.lastOrNull()?.takeIf { easyMs >= EASY_LONG_MS || guess || (line != null && line >= now * UP_PACE) }
    }

    /** Something is tried: the time without trouble begins again. */
    fun began() { easyMs = 0 }

    /** It was had. How much more the line carries nothing says. */
    fun had() { easyMs = 0; guess = true }

    /** It was gone down: now it is known what the line carries. */
    fun slowed() { easyMs = 0; guess = false }

    /** What was tried did not come in fast enough, or at all: nothing is tried again in this episode. */
    fun failed() { done = true }

    private companion object {
        /** The line carries this many times what the better stream takes: half as much again. */
        const val UP_ROOM = 1.5
        /**
         * Or this many times what plays. How fast the line is beyond that is not known (the
         * server makes a conversion only so fast), and trying tells.
         */
        const val UP_PACE = 2.5
        /** This long without trouble before anything better is tried; and where nothing says that the line carries no more. */
        const val EASY_MS = 60_000L
        const val EASY_GUESS_MS = 15_000L
        /**
         * After this long the next one up is tried whatever was seen: with enough read ahead a
         * stream comes in only as fast as it plays, and of a line that got better since nothing is seen.
         */
        const val EASY_LONG_MS = 180_000L
    }
}

/** How fast a stream that is opened beside the one that plays comes in, from how much of it is here at each look. */
internal class Trial {
    private var beforeMs: Long? = null
    private var firstMs = 0L
    private var lastMs = 0L
    private var held = 0.0
    private var beforeBytes = 0L
    private var firstBytes = 0L
    private var lastBytes = 0L

    /** [heldSec]: seconds of it that are here; [bytes]: all the app was sent so far, for what the line carries with both on it. */
    fun look(nowMs: Long, heldSec: Double, bytes: Long = 0) {
        if (heldSec > held) {
            // (From the look before the first of it: that is when it began to come.)
            if (held == 0.0) { firstMs = beforeMs ?: nowMs; firstBytes = if (beforeMs == null) bytes else beforeBytes }
            lastMs = nowMs
            lastBytes = bytes
            held = heldSec
        } // (else enough of it is here, or nothing comes: more says how long that took)
        beforeMs = nowMs
        beforeBytes = bytes
    }

    /** How many times faster than it plays; null while nothing of it is here. */
    val pace: Double? get() = if (held == 0.0) null else held * 1000 / (lastMs - firstMs).coerceAtLeast(1)

    /** Whether enough of it is here for its pace to say something. */
    val tells: Boolean get() = held >= TRIED_LEAST_SEC

    /** Whether it may be gone over to, at [speed]. */
    fun fastEnough(speed: Double = 1.0): Boolean = tells && (pace ?: 0.0) >= TRIED_PACE * maxOf(1.0, speed)

    /** What the line carried meanwhile, in kb/s: what is tried and what played beside it. Null: too short to tell. */
    val kbps: Int? get() = if (lastMs - firstMs < 1_000 || lastBytes <= firstBytes) null else ((lastBytes - firstBytes) * 8 / (lastMs - firstMs)).toInt()

    private companion object {
        /** A better stream that is tried has to come in this many times faster than it plays. */
        const val TRIED_PACE = 1.3
        /** And this much of it has to be here to say so. */
        const val TRIED_LEAST_SEC = 3.0
    }
}

/** What the line carried ([kbps]) when it was last seen ([at], by the wall's clock); [short]: it did not keep up with more. */
internal data class Carried(val kbps: Int, val at: Long, val short: Boolean) {
    /** What it still says: after a day it is another network, another evening. */
    fun known(nowMs: Long): AutoQuality.Known? = if (kbps > 0 && nowMs >= at && nowMs - at < KEPT_MS) AutoQuality.Known(kbps, short) else null

    companion object {
        private const val KEPT_MS = 24 * 3600_000L

        /**
         * What is kept after [kbps] were seen. [short]: the line could not keep up, so this is
         * what it carries; otherwise it carries at least that (the server may not have sent any
         * faster), and a higher figure from before stays.
         */
        fun after(before: Carried?, kbps: Int, short: Boolean, nowMs: Long): Carried {
            val known = before?.known(nowMs)
            return if (!short && known != null && known.kbps > kbps) Carried(known.kbps, nowMs, known.sure) else Carried(kbps, nowMs, short)
        }
    }
}

/**
 * What each way to the server carried, kept on this device for the next film on it. A way is
 * the kind of address and the network under it ("tailscale mobile"): the same address is
 * another line on mobile data.
 */
internal class LineMemory(private val store: android.content.SharedPreferences) {
    fun known(way: String, nowMs: Long = System.currentTimeMillis()): AutoQuality.Known? = read(way)?.known(nowMs)

    fun note(way: String, kbps: Int, short: Boolean, nowMs: Long = System.currentTimeMillis()) {
        val c = Carried.after(read(way), kbps, short, nowMs)
        store.edit().putString(way, "${c.kbps} ${c.at} ${if (c.short) "short" else "least"}").apply()
    }

    private fun read(way: String): Carried? = runCatching {
        store.getString(way, null)?.split(' ')?.let { (kbps, at, what) -> Carried(kbps.toInt(), at.toLong(), what == "short") }
    }.getOrNull()

    companion object {
        /** The network under everything, a VPN's too: the system names it on the VPN itself. */
        fun transport(context: android.content.Context): String = runCatching {
            val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "none"
            when {
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
                else -> "other"
            }
        }.getOrDefault("other")
    }
}
