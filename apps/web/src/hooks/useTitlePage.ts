import { useRef } from 'react'
import { api } from '../api/client'
import { usePrefs } from '../api/prefs'
import type { DiscoverItem, ItemDetails } from '../api/types'
import { useAsync } from './useAsync'

/**
 * All a film's or a series' page shows, asked for in one question (it was up to nine, three
 * deep: the title, then its seasons, then a season's episodes). What the server had not at
 * hand, "More like this" and the cast, is asked for apart, and the page does not wait.
 */
export function useTitlePage(id: string) {
  const { audioLang } = usePrefs()
  // The season on screen, for the page read again (setOnScreen): its rows come with it.
  const onScreen = useRef<{ id: string; season?: string }>({ id })
  const { data: page, error, loading, fresh, reload } = useAsync(`page:${id}`, () => api.titlePage(id, audioLang, onScreen.current.id === id ? onScreen.current.season : undefined), [id, audioLang])
  const alike = useAsync(page && page.similar == null ? `similar:${id}` : null, () => api.similar(id), [id])
  const about = useAsync(page && page.details == null ? `details:${id}:${audioLang}` : null, () => api.itemDetails(id, audioLang), [id, audioLang])
  const similar: DiscoverItem[] | null = page?.similar ?? alike.data?.items ?? null
  // null: on its way; undefined: it could not be had, and the page says what it knows itself.
  const details: ItemDetails | null | undefined = page?.details ?? about.data ?? (about.error ? undefined : null)
  return {
    page,
    error,
    loading,
    fresh,
    reload,
    similar,
    similarFailed: similar == null && alike.error != null && !alike.loading,
    retrySimilar: () => void alike.reload(),
    details,
    setOnScreen: (season: string | undefined) => {
      onScreen.current = { id, season }
    },
  }
}
