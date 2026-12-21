import type { MediaSource } from '../api/types'

/** A chapter as the player shows it: where it starts (seconds) and what it is called. */
export interface ChapterMark {
  start: number
  name: string
}

/**
 * How near a chapter's start counts as being in it (seconds). A seek to a chapter can land
 * a frame before it (a stream's clock starts at a keyframe), and the bar then went on
 * naming the chapter before, with "next chapter" leading to the one just asked for.
 */
const NEAR_SEC = 0.25

/**
 * How far into a chapter "previous" still means the chapter before it: further in, it goes
 * back to this one's start (mpv's rule, so the apps' and the web's keys do the same).
 */
export const CHAPTER_AGAIN_SEC = 5

/**
 * The file's chapters as the player offers them: named ("Chapter 3" where the file gives no
 * title) and none past the end the player knows. Fewer than two is none: there is nowhere
 * to go to.
 */
export function chaptersOf(source: MediaSource | null | undefined, duration: number): ChapterMark[] {
  const marks = (source?.chapters ?? [])
    .map((c, i) => ({ start: c.startMs / 1000, name: c.title || `Chapter ${i + 1}` }))
    .filter((c) => c.start >= 0 && (!duration || c.start < duration))
  return marks.length < 2 ? [] : marks
}

/** Which chapter the time t is in; -1 before the first one starts. */
export function chapterAt(chapters: ChapterMark[], t: number): number {
  let at = -1
  for (const c of chapters) {
    if (c.start > t + NEAR_SEC) break
    at++
  }
  return at
}

/**
 * The chapter a "next" (1) or "previous" (-1) at time t goes to, or null when there is none:
 * next in the last chapter, previous before the first.
 */
export function chapterStep(chapters: ChapterMark[], t: number, by: 1 | -1): ChapterMark | null {
  const at = chapterAt(chapters, t)
  if (by === 1) return chapters[at + 1] ?? null
  if (at < 0) return null
  if (t - chapters[at].start > CHAPTER_AGAIN_SEC) return chapters[at]
  return chapters[Math.max(0, at - 1)]
}
