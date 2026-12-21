package tv.roxy.tv.player

import tv.roxy.tv.api.Chapter

/** A chapter as the player shows it: where it starts and what it is called. */
data class ChapterMark(val startSec: Double, val name: String)

/**
 * The file's chapters in the player: the list in its menu, the gaps in the seek bar, next and
 * previous chapter on a remote. The web's rules (apps/web/src/player/chapters.ts), case for
 * case.
 */
internal object Chapters {
    /**
     * How near a chapter's start counts as being in it: a seek to it can land a frame before
     * it, and the player then named the chapter before, with "next" leading to the one just
     * asked for.
     */
    private const val NEAR_S = 0.25

    /** How far into a chapter "previous" still means the one before it: further in, it goes back to this one's start (mpv's rule). */
    const val AGAIN_S = 5.0

    /**
     * What the player offers of [chapters]: named ("Chapter 3" where the file gives no title),
     * none past the end ([durationSec], 0 when not known). Fewer than two is none: there is
     * nowhere to go to.
     */
    fun of(chapters: List<Chapter>?, durationSec: Double?): List<ChapterMark> {
        val end = durationSec ?: 0.0
        return chapters.orEmpty()
            .mapIndexed { i, c -> ChapterMark(c.startMs / 1000.0, c.title.ifEmpty { "Chapter ${i + 1}" }) }
            .filter { it.startSec >= 0 && (end <= 0 || it.startSec < end) }
            .takeIf { it.size >= 2 }.orEmpty()
    }

    /** Which chapter [atSec] is in; -1 before the first one starts. */
    fun at(chapters: List<ChapterMark>, atSec: Double): Int = chapters.indexOfLast { it.startSec <= atSec + NEAR_S }

    /** The chapter "next" ([by] 1) or "previous" (-1) at [atSec] goes to; null when there is none. */
    fun step(chapters: List<ChapterMark>, atSec: Double, by: Int): ChapterMark? {
        val at = at(chapters, atSec)
        return when {
            by > 0 -> chapters.getOrNull(at + 1)
            at < 0 -> null
            atSec - chapters[at].startSec > AGAIN_S -> chapters[at]
            else -> chapters[maxOf(0, at - 1)]
        }
    }
}
