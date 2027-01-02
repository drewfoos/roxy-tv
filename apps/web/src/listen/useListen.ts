import { useEffect, useSyncExternalStore } from 'react'
import { listenChanges, listenPlayer, type ListenProgress, type ListenState } from './player'

/** The player's state: what is in it, whether it sounds, how fast, the sleep timer. */
export function useListenPlayer(): ListenState {
  return useSyncExternalStore(listenPlayer.subscribe, listenPlayer.get, listenPlayer.get)
}

/** Where it is, a few times a second: only for what draws the time. */
export function useListenProgress(): ListenProgress {
  return useSyncExternalStore(listenPlayer.subscribeProgress, listenPlayer.progress, listenPlayer.progress)
}

/**
 * What the player has to do with one item, for its rows and its tile: a list of a
 * thousand is not drawn again at every press of the speed.
 */
export type IsOn = 'no' | 'opening' | 'paused' | 'waiting' | 'playing'
export function isOn(s: ListenState, id: string): IsOn {
  if (s.opening === id) return 'opening'
  if (s.item?.id !== id) return 'no'
  return s.playing ? (s.waiting ? 'waiting' : 'playing') : 'paused'
}
export function useIsOn(id: string): IsOn {
  return useSyncExternalStore(
    listenPlayer.subscribe,
    () => isOn(listenPlayer.get(), id),
    () => 'no',
  )
}

/** Where the one that is in the player is, to the second, for its row; null for every other. */
export function usePlaceOn(id: string): number | null {
  const at = () => (listenPlayer.get().item?.id === id && !listenPlayer.get().item?.place?.finished ? Math.floor(listenPlayer.progress().positionMs / 5000) * 5000 : null)
  return useSyncExternalStore(listenPlayer.subscribeProgress, at, at)
}

/** Loads a page's lists again when something they show is another. */
export function useListenChanges(reload: (silent?: boolean) => unknown) {
  useEffect(() => listenChanges.subscribe(() => void reload(true)), [reload])
}
