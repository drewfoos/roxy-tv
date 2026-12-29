import { manga } from '../api/manga'
import { useSession } from '../app/useSession'
import { useAsync } from '../hooks/useAsync'

/** Whether this server has any manga: the section is only shown where it does. */
export function useHasManga(): boolean {
  const s = useSession()
  const home = useAsync(s?.profileId ? 'manga-home' : null, () => manga.home(), [], 60_000)
  return (home.data?.series?.length ?? 0) > 0
}
