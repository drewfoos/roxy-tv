import { useLocation, useNavigate } from 'react-router'
import { IconBack } from '../components/Icons'

/** Back to the page before; to the podcasts when this one was opened by its address. */
export function BackTo() {
  const nav = useNavigate()
  const loc = useLocation()
  return (
    <button type="button" className="lback" onClick={() => void (loc.key === 'default' ? nav('/podcasts') : nav(-1))}>
      <IconBack size={22} /> <span>{loc.key === 'default' ? 'Podcasts' : 'Back'}</span>
    </button>
  )
}
