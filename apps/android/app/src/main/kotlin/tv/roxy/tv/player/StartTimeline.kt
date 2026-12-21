package tv.roxy.tv.player

import tv.roxy.tv.api.StartReport

/**
 * What a video's start spent its time on, from the press to a moving picture: its file's
 * facts known ("facts"), its fonts at hand when they come apart ("fonts"), the file asked
 * of the player ("load"), open ("loaded"), and the picture moving ("playing"), each in ms
 * from the press and each once. Said once to the server (/v1/diagnostics/start), which
 * writes it in its log: the device's own timings, from every play.
 */
internal class StartTimeline(startAt: Long? = null, private val now: () -> Long = android.os.SystemClock::elapsedRealtime) {
    /** The press ([startAt], elapsedRealtime), else now. */
    private val start = startAt ?: now()
    private val marks = LinkedHashMap<String, Long>()
    private var said = false

    /** A step reached (the first time only). */
    fun mark(step: String) {
        if (!said && step !in marks) marks[step] = now() - start
    }

    /**
     * The report, once: null after it was made. [failed]: the start did not get to a moving
     * picture (the refusal's code, or the app's own word for why) and [ref] the refusal's
     * reference: a failed start is said too (error audit EC-9; only starts that played were).
     */
    fun report(itemId: String, way: String, via: String, device: String, resumeSec: Int, failed: String? = null, ref: String? = null): StartReport? {
        if (said) return null
        said = true
        return StartReport(
            itemId = itemId, way = way, via = via, device = device, resumeSec = resumeSec,
            factsMs = marks["facts"], fontsMs = marks["fonts"], loadMs = marks["load"], loadedMs = marks["loaded"], playingMs = marks["playing"],
            failed = failed, ref = ref,
        )
    }

    companion object {
        /** How the file was opened: from the device, converted, with its fonts apart, or as it is. */
        fun wayOf(local: Boolean, transcoded: Boolean, fontsApart: Boolean) = when {
            local -> "local"
            transcoded -> "transcode"
            fontsApart -> "apart"
            else -> "file"
        }

        /** Over which address the server was reached: its home one, Tailscale, or another. */
        fun viaOf(serverUrl: String): String {
            val host = tv.roxy.tv.data.ServerAddress.hostOf(serverUrl) ?: return "other"
            return when {
                tv.roxy.tv.data.ServerAddress.isTailnet(host) -> "tailscale"
                tv.roxy.tv.data.ServerAddress.isHomeNetwork(host) -> "home"
                else -> "other"
            }
        }
    }
}
