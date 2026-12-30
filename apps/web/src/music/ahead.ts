// What the music pages will want next, read before it is opened: a tab or a tile pointed at,
// and, once Home stands and nothing else is to be done, what the other tabs show. Each is
// asked for under its page's own key (hooks/useAsync.ts), so the page opens with it there.
import { useMemo, useRef } from 'react'
import { ApiError } from '../api/client'
import { music, type TracksQuery } from '../api/music'
import { prefetch } from '../hooks/useAsync'
import type { PlayedFrom } from './player'

/**
 * A read whose "not there" (the server's 404) is an answer, `{ found: null }`, and not a
 * failure. A page that was shown once is kept and read again when it is come back to; a
 * failure keeps what is kept on screen (right, for a server that is away), and "it is gone"
 * was treated as one: an album or playlist deleted meanwhile went on being shown.
 */
export function orGone<T>(read: Promise<T>): Promise<{ found: T | null }> {
  return read.then(
    (found) => ({ found }),
    (e) => {
      if (e instanceof ApiError && e.status === 404) return { found: null }
      throw e
    },
  )
}

/** Whether to leave a line alone: the browser is asked to save data, or says the line is slow. */
function sparing(): boolean {
  const line = (navigator as { connection?: { saveData?: boolean; effectiveType?: string } }).connection
  return !!line && (!!line.saveData || /2g|3g/.test(line.effectiveType ?? ''))
}

const songs = (p: TracksQuery) => () => music.allTracks(p)

/** What a tab opens with (its own order), under the keys of pages/Music.tsx. */
const TAB_READS: Record<string, () => Promise<void>> = {
  songs: () => prefetch('music-songs:title:', songs({ sort: 'title' })),
  artists: () => prefetch('music-artists:name:', () => music.allArtists({ sort: 'name' })),
  albums: () => prefetch('music-albums:artist:', () => music.allAlbums({ sort: 'artist' })),
  genres: () => prefetch('music-genres', () => music.genres()),
  playlists: () => prefetch('music-playlists', () => music.playlists()),
  liked: () => prefetch('music-liked', songs({ favorite: true, sort: 'favorited' })),
}

/** A tab is pointed at: what it shows is on its way before it is pressed. */
export function readTab(id: string): void {
  void TAB_READS[id]?.()
}

/** Reads what the tabs show, one after the other, once the page has been quiet. Gives back what calls it off. */
export function readAhead(ids: string[], afterMs = 1500): () => void {
  if (sparing()) return () => {}
  let off = false
  const t = setTimeout(async () => {
    for (const id of ids) {
      if (off) return
      await TAB_READS[id]?.()
    }
  }, afterMs)
  return () => {
    off = true
    clearTimeout(t)
  }
}

const PAGE_READS: Record<PlayedFrom['kind'], (id: string) => Promise<void>> = {
  album: (id) => prefetch('music-album:' + id, () => orGone(music.album(id))),
  artist: (id) => prefetch('music-artist:' + id, () => orGone(music.artist(id))),
  playlist: (id) => prefetch('music-playlist:' + id, () => orGone(music.playlist(id))),
  mix: (id) => prefetch('music-mix:' + id, () => orGone(music.mix(id))),
}

/** How long a pointer rests on a tile before its page is read (one swept across a row asks for nothing). */
const REST_MS = 70

/** For a tile that opens a page: reads the page when the pointer rests on it, or a finger or the keyboard reaches it. */
export function useAhead(of: PlayedFrom) {
  const wait = useRef<ReturnType<typeof setTimeout> | undefined>(undefined)
  const { kind, id } = of
  return useMemo(() => {
    const read = () => void PAGE_READS[kind](id)
    return {
      onPointerEnter: () => {
        clearTimeout(wait.current)
        wait.current = setTimeout(read, REST_MS)
      },
      onPointerLeave: () => clearTimeout(wait.current),
      onPointerDown: read,
      onFocus: read,
    }
  }, [kind, id])
}
