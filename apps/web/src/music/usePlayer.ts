import { useSyncExternalStore } from 'react'
import { player, samePlace, type PlayedFrom, type PlayerState, type Progress } from './player'

/** The player's state: the queue, playing or paused, shuffle, repeat, volume. */
export function usePlayer(): PlayerState {
  return useSyncExternalStore(player.subscribe, player.get, player.get)
}

/**
 * One thing of the player's state: whoever reads it is drawn again when that thing is
 * another, and not when anything else of the state is. A list of eight hundred songs
 * read the whole state, and was drawn again, every row of it, at each step of the volume
 * being dragged. (`pick` gives the same value back for the same state: a number, a word,
 * or a part of the state as it is, never something made anew.)
 */
export function usePlayerPart<T>(pick: (s: PlayerState) => T): T {
  return useSyncExternalStore(
    player.subscribe,
    () => pick(player.get()),
    () => pick(player.get()),
  )
}

/** Whether a song is playing now. */
export function usePlaying(): boolean {
  return usePlayerPart((s) => s.playing)
}

/**
 * Where the song is, a few times a second. Its own hook, so that only what draws the
 * time (the seek bar, the lyrics) is drawn again as it moves.
 */
export function useProgress(): Progress {
  return useSyncExternalStore(player.subscribeProgress, player.progress, player.progress)
}

/** The id of the song playing (or paused on), for lists that mark it. */
export function useCurrentTrackId(): string | null {
  return useSyncExternalStore(
    player.subscribe,
    () => {
      const s = player.get()
      return s.queue.index >= 0 ? (s.queue.tracks[s.queue.index]?.id ?? null) : null
    },
    () => null,
  )
}

/**
 * Whether what is playing (or paused) was started from this album, artist or playlist,
 * and whether it is playing now: for its tile and its page's Play, which then pause and
 * go on instead of starting it again.
 */
export function usePlayingFrom(place: PlayedFrom | undefined): { current: boolean; playing: boolean } {
  const current = useSyncExternalStore(
    player.subscribe,
    () => samePlace(player.get().from, place),
    () => false,
  )
  const playing = useSyncExternalStore(
    player.subscribe,
    () => player.get().playing,
    () => false,
  )
  return { current, playing: current && playing }
}
