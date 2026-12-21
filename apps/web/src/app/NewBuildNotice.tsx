import { useSyncExternalStore } from 'react'
import { newBuild } from './newBuild'

/** "Roxy was updated", with Reload: shown at the top of every page once the server has a newer build (see newBuild). */
export function NewBuildNotice() {
  const newer = useSyncExternalStore(newBuild.subscribe, newBuild.get, newBuild.get)
  if (!newer) return null
  return (
    <div className="passnote passnote--info" role="status">
      <span>Roxy was updated. Reload to get the new version.</span>
      <button type="button" className="btn btn--grey passnote__btn" onClick={() => window.location.reload()}>
        Reload
      </button>
    </div>
  )
}
