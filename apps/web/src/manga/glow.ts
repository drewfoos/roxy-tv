import { useEffect, useState } from 'react'

export interface Glow {
  left: string
  right: string
}

const DARK: Glow = { left: 'rgb(16 16 20)', right: 'rgb(16 16 20)' }

/** A colour as a dim light: its hue kept, a page of black on white hardly more than dusk. */
export function dusk(r: number, g: number, b: number): string {
  const most = Math.max(r, g, b, 1)
  const strong = (most - Math.min(r, g, b)) / most
  const to = (28 + 112 * strong) * Math.min(1, most / 90)
  return `rgb(${[r, g, b].map((c) => Math.round((c / most) * to)).join(' ')})`
}

/**
 * Reads the two sides of a page that has come. From its bytes, which the browser keeps, and
 * not from an <img>: a large page drawn to a canvas is unpacked where the page is turned,
 * and held the turn up for a tenth of a second.
 */
async function sides(src: string): Promise<Glow | null> {
  const r = await fetch(src, { cache: 'force-cache' })
  if (!r.ok) return null
  const small = await createImageBitmap(await r.blob(), { resizeWidth: 8, resizeHeight: 8, resizeQuality: 'medium' })
  const c = document.createElement('canvas')
  c.width = 8
  c.height = 8
  const x = c.getContext('2d', { willReadFrequently: true })
  x?.drawImage(small, 0, 0)
  small.close()
  if (!x) return null
  const side = (from: number) => {
    const d = x.getImageData(from, 0, 4, 8).data
    // Weighed by how much colour each has: a red sky counts, the white between panels does not.
    let r = 0, g = 0, b = 0, n = 0
    for (let i = 0; i < d.length; i += 4) {
      const k = 0.04 + (Math.max(d[i], d[i + 1], d[i + 2]) - Math.min(d[i], d[i + 1], d[i + 2])) / 255
      r += d[i] * k
      g += d[i + 1] * k
      b += d[i + 2] * k
      n += k
    }
    return dusk(r / n, g / n, b / n)
  }
  return { left: side(0), right: side(4) }
}

/**
 * The colours of a page's two sides; the ones before until it is there. `src` is the page as
 * it is shown, which the browser has: a small copy for this cost the server 50 to 660 ms a page.
 */
export function useGlow(src: string | null): Glow {
  const [glow, setGlow] = useState(DARK)
  useEffect(() => {
    if (!src) return
    let live = true
    // A page passed on the way to another needs no light.
    const t = setTimeout(() => {
      const img = new Image()
      img.onload = () =>
        void sides(src)
          .then((g) => live && g && setGlow(g))
          .catch(() => undefined) // the light stays as it is
      img.src = src
    }, 90)
    return () => {
      live = false
      clearTimeout(t)
    }
  }, [src])
  return glow
}
