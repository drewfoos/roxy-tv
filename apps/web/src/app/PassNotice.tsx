import { useSyncExternalStore } from 'react'
import { Said } from '../components/Connection'
import { mediaPass } from './mediaPass'

/**
 * Said at the top of every page while the browser has no media pass (see mediaPass): the
 * pictures and the songs cannot load, and Reload asks for it with the page.
 */
export function PassNotice() {
  const refused = useSyncExternalStore(mediaPass.subscribe, mediaPass.refused, mediaPass.refused)
  if (!refused) return null
  return (
    <div className="passnote" role="alert">
      <span>
        <Said text={refused} />
      </span>
      <button type="button" className="btn btn--grey passnote__btn" onClick={() => void mediaPass.renew()}>
        Try again
      </button>
      <button type="button" className="btn btn--outline passnote__btn" onClick={() => window.location.reload()}>
        Reload
      </button>
    </div>
  )
}
