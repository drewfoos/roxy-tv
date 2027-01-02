import { useCallback, useEffect, useRef, useState } from 'react'
import { connection } from '../api/connection'
import { listen, type ListenItem } from '../api/listen'
import { errorText } from '../components/Form'

const PAGE = 50
/** The most the server sends at once. */
const MOST = 200

export interface Asked {
  q: string
  order: 'oldest' | 'newest'
  unfinished: boolean
}

interface Held {
  key: string
  list: ListenItem[]
  total: number | null
  error: string | null
  busy: boolean
}

/**
 * [list] with the part that was asked for behind it. One that came or went meanwhile has moved
 * the parts: none is drawn twice, and where the last of them has been sent the list is as long
 * as it gets, whatever number the server counts (else its end asked for more without end).
 */
export function joined(list: ListenItem[], r: { episodes: ListenItem[]; total: number }): { list: ListenItem[]; total: number } {
  const here = new Set(list.map((x) => x.id))
  const fresh = r.episodes.filter((x) => !here.has(x.id))
  const all = [...list, ...fresh]
  return { list: all, total: !fresh.length || list.length + r.episodes.length >= r.total ? all.length : r.total }
}

/**
 * A show's episodes, fifty at a time as the end of them comes near (a daily show has
 * thousands). `reload` asks again for as many as there are in hand: what was marked far
 * down the list is right there, not only on the first page.
 */
export function useEpisodes(show: string, asked: Asked) {
  const key = JSON.stringify([show, asked.q, asked.order, asked.unfinished])
  const [held, setHeld] = useState<Held>({ key, list: [], total: null, error: null, busy: true })
  const now = useRef(held)
  const put = (h: Held) => {
    now.current = h
    setHeld(h)
  }
  const turn = useRef(0)
  const ask = (offset: number, limit: number) => listen.episodes(show, { offset, limit, q: asked.q, order: asked.order, unfinished: asked.unfinished })

  const fill = useCallback(
    async (count: number, silent: boolean) => {
      const my = ++turn.current
      if (now.current.key !== key) put({ key, list: [], total: null, error: null, busy: true })
      else if (!silent) put({ ...now.current, busy: true, error: null })
      try {
        let list: ListenItem[] = []
        let total = 0
        do {
          const r = await ask(list.length, Math.min(MOST, count - list.length))
          if (my !== turn.current) return
          total = r.total
          if (!r.episodes.length) break
          list = [...list, ...r.episodes]
        } while (list.length < Math.min(count, total))
        put({ key, list, total, error: null, busy: false })
      } catch (e) {
        if (my === turn.current) put({ ...now.current, error: errorText(e), busy: false })
      }
    },
    [key], // eslint-disable-line react-hooks/exhaustive-deps
  )
  useEffect(() => void fill(PAGE, false), [fill])
  const reload = useCallback((silent?: boolean) => fill(Math.max(PAGE, now.current.list.length), silent === true), [fill])
  const failed = useRef(false)
  failed.current = held.error != null
  useEffect(() => connection.onBack(() => void (failed.current && reload())), [reload])
  // Gone from the page: nothing of it is waited for.
  useEffect(() => () => void turn.current++, [])

  const more = useCallback(async () => {
    const h = now.current
    if (h.busy || h.key !== key || h.total == null || h.list.length >= h.total) return
    const my = ++turn.current
    put({ ...h, busy: true, error: null })
    try {
      const r = await ask(h.list.length, PAGE)
      if (my !== turn.current) return
      put({ ...h, ...joined(h.list, r), error: null, busy: false })
    } catch (e) {
      if (my === turn.current) put({ ...h, error: errorText(e), busy: false })
    }
  }, [key]) // eslint-disable-line react-hooks/exhaustive-deps

  const current = held.key === key ? held : { key, list: [], total: null, error: null, busy: true }
  return { ...current, more, reload }
}
