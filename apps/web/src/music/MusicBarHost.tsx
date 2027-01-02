import { Component, Suspense, useEffect, type ReactNode } from 'react'
import { useLocation } from 'react-router'
import { useSession } from '../app/useSession'
import { lazyPage } from '../app/lazyPage'
import { sound } from '../app/sound'
import { music } from '../api/music'
import { useAsync } from '../hooks/useAsync'
import { claimMediaKeys, forgetUnrestoredQueue, player, releaseMediaKeys, restoreAgainNow, restorePlayer } from './player'
import { Said } from '../components/Connection'
import { useListening } from '../listen/ListenBarHost'
import { usePlayer } from './usePlayer'

// The bar itself (with the queue, the lyrics and its styles) is fetched when there is
// something to play: a visit that never touches music does not carry it.
const MusicBar = lazyPage(() => import('./MusicBar'), (m) => m.MusicBar)

// A podcast that is started stops the music, and the other way round.
sound.join('music', { playing: () => player.get().playing, pause: () => player.pause(), subscribe: player.subscribe })

/** Whether this server has any music: the Music section is only shown where it does. */
export function useHasMusic(): boolean {
  const s = useSession()
  const home = useAsync(s?.profileId ? 'music-home' : null, () => music.home(), [], 60_000)
  return (home.data?.counts.tracks ?? 0) > 0
}

/**
 * Keeps the player bar on every page while there is a queue. A video takes over the
 * sound: on the watch page the music is paused and the bar steps aside. Over a manga's
 * pages the bar steps aside too, and the music plays on. A podcast or an audiobook started
 * after the music has the bar's place, and the keys, until it is closed or a song is played.
 */
export function MusicBarHost() {
  const s = useSession()
  const loc = useLocation()
  const state = usePlayer()
  const profile = s?.profileId ?? null
  const video = loc.pathname.startsWith('/watch/')
  const reading = loc.pathname.startsWith('/manga/read/')
  const listening = useListening()
  const show = profile != null && !listening && state.queue.index >= 0 && !video && !reading && loc.pathname !== '/profiles'
  useEffect(() => {
    if (profile) void restorePlayer()
  }, [profile])
  useEffect(() => {
    if (!video && !listening) return
    player.pause()
    // The keyboard's media keys and the system's "now playing" are the video's (or the podcast's) too.
    releaseMediaKeys()
    return () => {
      if (player.get().queue.index >= 0) claimMediaKeys()
    }
  }, [video, listening])
  useEffect(() => {
    if (!show) return // (the podcasts' bar says the same of itself)
    document.body.classList.add('has-mbar')
    return () => document.body.classList.remove('has-mbar')
  }, [show])
  // The kept queue could not be read back: said in the bar's place, with Try again (WP-13).
  if (!show && profile != null && !listening && !video && !reading && state.restoreFailed && loc.pathname !== '/profiles') return <RestoreFailed text={state.restoreFailed} />
  if (!show) return null
  // A bar that could not be drawn is tried again with the next song (it stayed away for
  // the whole visit, the sound going on with nothing to stop it by).
  const song = state.queue.tracks[state.queue.index]?.id ?? ''
  return (
    <Quiet song={song}>
      <Suspense fallback={null}>
        <MusicBar />
      </Suspense>
    </Quiet>
  )
}

/**
 * A bar that fails to load or to draw leaves the page as it is, without a bar, until the
 * next song (`song` names the one playing): then it is tried again.
 *
 * Only a bar that failed is made anew. The bar was keyed by the song, which made a new one
 * of every bar at every song change: the queue drawer and "now playing" closed whenever a
 * song ended, and a name being typed for a playlist was thrown away.
 */
class Quiet extends Component<{ song: string; children: ReactNode }, { failed: boolean; song: string }> {
  state = { failed: false, song: this.props.song }
  static getDerivedStateFromError() {
    return { failed: true }
  }
  static getDerivedStateFromProps(props: { song: string }, state: { failed: boolean; song: string }) {
    return props.song === state.song ? null : { failed: false, song: props.song }
  }
  render() {
    return this.state.failed ? null : this.props.children
  }
}

/** A kept queue that could not be read back, in the bar's place: Try again, or let it go. */
function RestoreFailed({ text }: { text: string }) {
  return (
    <div className="mrestore" role="alert">
      <span className="mrestore__words">
        <Said text={text} />
      </span>
      <button type="button" className="btn btn--grey mrestore__btn" onClick={() => void restoreAgainNow()}>
        Try again
      </button>
      <button type="button" className="mrestore__close" aria-label="Start a new queue" title="Start a new queue" onClick={forgetUnrestoredQueue}>
        ×
      </button>
    </div>
  )
}
