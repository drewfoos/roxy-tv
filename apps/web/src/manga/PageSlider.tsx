import { useEffect, useRef, useState } from 'react'
import type { MangaChapter, MangaDirection } from '../api/manga'
import { stopLoading } from './lane'
import { chapterAt } from './layout'

/**
 * Where one is in the volume, and a way to anywhere in it. It runs the way the book does:
 * from the right for one read from right to left. Over it, the page under the pointer is
 * shown small; the pages move only when it is let go.
 */
export function PageSlider({ page, pages, chapters, direction, onGo, thumbOf }: { page: number; pages: number; chapters: MangaChapter[]; direction: MangaDirection; onGo: (page: number) => void; thumbOf: (n: number) => string }) {
  const [held, setHeld] = useState<number | null>(null)
  const [over, setOver] = useState<number | null>(null)
  const holding = useRef(false)
  const most = Math.max(1, pages - 1)
  const value = held ?? page
  const looked = held ?? over
  const part = (n: number) => (n / most) * 100
  const side = direction === 'rtl' ? 'right' : 'left'
  const pageUnder = (e: React.PointerEvent) => {
    const b = e.currentTarget.getBoundingClientRect()
    const x = Math.min(1, Math.max(0, (e.clientX - b.left - 8) / Math.max(1, b.width - 16)))
    return Math.round((direction === 'rtl' ? 1 - x : x) * most)
  }
  const drop = () => {
    holding.current = false
    if (held != null) onGo(held)
    setHeld(null)
    setOver(null)
  }
  return (
    <div className="mrslider" dir={direction === 'rtl' ? 'rtl' : 'ltr'} onPointerMove={(e) => e.pointerType === 'mouse' && setOver(pageUnder(e))} onPointerLeave={() => setOver(null)}>
      <div className="mrslider__line">
        <i style={{ width: part(value) + '%' }} />
        {chapters.slice(1).map((c) => (
          <b key={c.page} style={{ [side]: part(c.page) + '%' }} />
        ))}
      </div>
      <input
        type="range"
        min={0}
        max={most}
        value={value}
        aria-label="Page"
        aria-valuetext={`Page ${value + 1} of ${pages}`}
        onPointerDown={() => (holding.current = true)}
        onChange={(e) => {
          const n = Number(e.target.value)
          if (holding.current) setHeld(n)
          else onGo(n) // by the keyboard
        }}
        onPointerUp={drop}
        onPointerCancel={drop}
      />
      {looked != null && (
        <div className="mrslider__peek" dir="ltr" style={{ [side]: `clamp(64px, calc(8px + (100% - 16px) * ${looked / most}), calc(100% - 64px))` }}>
          <Thumb key={looked} src={thumbOf(looked)} />
          <b>{looked + 1}</b>
          <span>{chapterAt(chapters, looked)?.name}</span>
        </div>
      )}
    </div>
  )
}

/** How long the pointer rests on a page before it is asked for small: a sweep over the slider asked for every page on its way. */
const REST_MS = 60

/** A small page; none is drawn for one the server cannot make small (a very long piece of a strip). */
function Thumb({ src }: { src: string }) {
  const [failed, setFailed] = useState(false)
  const [rested, setRested] = useState(false)
  const img = useRef<HTMLImageElement>(null)
  useEffect(() => {
    const t = setTimeout(() => setRested(true), REST_MS)
    return () => clearTimeout(t)
  }, [])
  useEffect(() => {
    const el = img.current
    return () => stopLoading(el)
  }, [rested])
  return failed || !rested ? null : <img ref={img} src={src} alt="" draggable={false} onError={() => setFailed(true)} />
}
