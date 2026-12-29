import { memo, useEffect, useRef, useState } from 'react'
import { connection } from '../api/connection'
import { IconReplay } from '../components/Icons'
import { stopLoading } from './lane'

/**
 * One page. Its box is there before the picture (the server says every page's size), so
 * nothing moves when it lands; a page that does not come says so, with a way to ask again,
 * and is asked for by itself when the server is back.
 */
export const PageImage = memo(function PageImage({ src, number, style, onShape, now = true }: { src: string; number: number; style?: React.CSSProperties; onShape?: (n: number, w: number, h: number) => void; now?: boolean }) {
  const [state, setState] = useState<'coming' | 'here' | 'failed'>('coming')
  const [go, setGo] = useState(0)
  useEffect(() => {
    if (state !== 'failed') return
    return connection.onBack(() => {
      setState('coming')
      setGo((n) => n + 1)
    })
  }, [state])
  // Gone before it came: the line is for the page that is looked at now.
  const img = useRef<HTMLImageElement>(null)
  useEffect(() => {
    const el = img.current
    return () => stopLoading(el)
  }, [go, now])
  const again = () => {
    setState('coming')
    setGo((n) => n + 1)
  }
  return (
    <div className={'mrpage mrpage--' + state} style={style} data-page={number}>
      {now && state !== 'failed' && (
        <img
          key={go}
          ref={img}
          src={go ? src + '&again=' + go : src}
          alt={`Page ${number}`}
          draggable={false}
          decoding="async"
          onLoad={(e) => {
            setState('here')
            onShape?.(number - 1, e.currentTarget.naturalWidth, e.currentTarget.naturalHeight)
          }}
          onError={() => {
            // (The browser says nothing of why: the connection is asked.)
            void connection.check()
            setState('failed')
          }}
        />
      )}
      {now && state === 'coming' && <span className="mrpage__wait" aria-hidden="true"><span className="spinner" /></span>}
      {state === 'failed' && (
        <div className="mrpage__failed" role="alert">
          <b>Page {number} couldn't be loaded</b>
          <span>It may be damaged, or the server didn't answer.</span>
          <button
            type="button"
            className="btn btn--grey"
            onClick={(e) => {
              e.stopPropagation()
              again()
            }}
          >
            <IconReplay size={18} /> Try again
          </button>
        </div>
      )}
    </div>
  )
})
