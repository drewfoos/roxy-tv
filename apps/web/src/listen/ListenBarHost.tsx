import { Component, Suspense, useEffect, useSyncExternalStore, type ReactNode } from 'react'
import { useLocation } from 'react-router'
import { lazyPage } from '../app/lazyPage'
import { sound } from '../app/sound'
import { useSession } from '../app/useSession'
import { usePlayerPart } from '../music/usePlayer'
import { presence, readKept } from './kept'

// The player and its bar are fetched when there is something to play, or when a page that
// has them is opened: the first script carries neither.
const ListenBar = lazyPage(() => import('./ListenBar'), (m) => m.ListenBar)

/**
 * Whether the bar at the foot is the podcasts' and not the music's: of the two players the
 * one that was started last, or the only one that has anything in it.
 */
export function useListening(): boolean {
  const here = useSyncExternalStore(presence.subscribe, presence.get, () => false)
  const last = useSyncExternalStore(sound.subscribe, sound.last, () => null)
  const music = usePlayerPart((s) => s.queue.index >= 0)
  return here && (last !== 'music' || !music)
}

/** Keeps the listening bar on every page; a video has the sound (and the keys) to itself, a manga its page. */
export function ListenBarHost() {
  const s = useSession()
  const loc = useLocation()
  const profile = s?.profileId ?? null
  const video = loc.pathname.startsWith('/watch/')
  const reading = loc.pathname.startsWith('/manga/read/')
  const listening = useListening()
  const show = profile != null && listening && !video && !reading && loc.pathname !== '/profiles'
  // What was in it before the reload.
  useEffect(() => {
    if (!profile || !readKept(profile)) return
    void import('./player').then((m) => m.restoreListen()).catch(() => undefined) // (the page's script is gone with an update: no bar until the next reload)
  }, [profile])
  useEffect(() => {
    if (video) sound.pause('listen')
  }, [video])
  useEffect(() => {
    if (!show) return
    document.body.classList.add('has-mbar')
    return () => document.body.classList.remove('has-mbar')
  }, [show])
  if (!show) return null
  return (
    <Quiet>
      <Suspense fallback={null}>
        <ListenBar />
      </Suspense>
    </Quiet>
  )
}

/** A bar that cannot be drawn leaves the page as it is. */
class Quiet extends Component<{ children: ReactNode }, { failed: boolean }> {
  state = { failed: false }
  static getDerivedStateFromError() {
    return { failed: true }
  }
  render() {
    return this.state.failed ? null : this.props.children
  }
}
