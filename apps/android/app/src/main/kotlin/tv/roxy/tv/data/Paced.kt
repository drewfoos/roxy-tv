package tv.roxy.tv.data

/**
 * "At most once in [gapMs]". [due] says yes when that long has passed since its last yes,
 * or since [start]: the first look, which whoever starts the clock has just done itself,
 * is not done twice. Times are any steady clock's milliseconds.
 */
class Paced(private val gapMs: Long, start: Long) {
    private var last = start

    @Synchronized fun due(now: Long): Boolean {
        if (now - last < gapMs) return false
        last = now
        return true
    }
}
