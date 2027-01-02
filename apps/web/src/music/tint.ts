import { useEffect, useState } from 'react'
import { music } from '../api/music'

/**
 * The colours a music page takes from a cover: two for the light at its top (`one`, `two`)
 * and a bright one for what is pressed or on (`live`). As the stylesheet reads them.
 */
export interface Tint {
  one: string
  two: string
  live: string
}

const HUES = 24
const wrap = (h: number) => ((h % 360) + 360) % 360

/** sRGB (0 to 255) as OKLCH: lightness 0 to 1, chroma, hue in degrees. */
export function oklch(r: number, g: number, b: number): [number, number, number] {
  const lin = (v: number) => {
    const c = v / 255
    return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4
  }
  const [lr, lg, lb] = [lin(r), lin(g), lin(b)]
  const l = Math.cbrt(0.4122214708 * lr + 0.5363325363 * lg + 0.0514459929 * lb)
  const m = Math.cbrt(0.2119034982 * lr + 0.6806995451 * lg + 0.1073969566 * lb)
  const s = Math.cbrt(0.0883024619 * lr + 0.2817188376 * lg + 0.6299787005 * lb)
  const A = 1.9779984951 * l - 2.428592205 * m + 0.4505937099 * s
  const B = 0.0259040371 * l + 0.7827717662 * m - 0.808675766 * s
  return [0.2104542553 * l + 0.793617785 * m - 0.0040720468 * s, Math.hypot(A, B), wrap((Math.atan2(B, A) * 180) / Math.PI)]
}

/**
 * The colours of a picture (its pixels as RGBA). A colour counts by how much of the picture
 * has it and by how colourful it is, so that a red coat on a grey street is the red; the
 * second is another hue where the picture has one, else a neighbour of the first. A picture
 * without colour gives greys.
 */
export function tintOf(px: ArrayLike<number>): Tint {
  const bins = Array.from({ length: HUES }, () => ({ w: 0, c: 0, x: 0, y: 0 }))
  let light = 0
  let n = 0
  for (let i = 0; i + 3 < px.length; i += 4) {
    if (px[i + 3] < 128) continue
    const [l, c, h] = oklch(px[i], px[i + 1], px[i + 2])
    light += l
    n++
    // Near black and near white have a hue only by accident.
    const w = c * c * Math.max(0, 1 - Math.abs(l - 0.6) * 1.5)
    if (w <= 0) continue
    const b = bins[Math.floor(h / (360 / HUES)) % HUES]
    b.w += w
    b.c += w * c
    b.x += w * Math.cos((h * Math.PI) / 180)
    b.y += w * Math.sin((h * Math.PI) / 180)
  }
  // Each with its neighbours: a colour on the line between two bins is not two weak ones.
  const near = bins.map((_, i) => bins[(i + HUES - 1) % HUES].w / 2 + bins[i].w + bins[(i + 1) % HUES].w / 2)
  const at = near.indexOf(Math.max(...near))
  const total = n ? near[at] / n : 0
  if (total < 0.0004) {
    const l = n ? light / n : 0
    return { one: `oklch(${(0.26 + 0.1 * l).toFixed(3)} 0.008 260)`, two: 'oklch(0.22 0.006 260)', live: 'oklch(0.9 0.008 260)' }
  }
  const of = (i: number) => {
    const b = bins[i]
    return { h: wrap((Math.atan2(b.y, b.x) * 180) / Math.PI), c: b.w ? b.c / b.w : 0 }
  }
  const first = of(at)
  let other = -1
  for (let i = 0; i < HUES; i++) {
    const apart = Math.min(Math.abs(i - at), HUES - Math.abs(i - at))
    if (apart >= 3 && near[i] > near[at] * 0.12 && (other < 0 || near[i] > near[other])) other = i
  }
  const second = other >= 0 ? of(other) : { h: wrap(first.h + 28), c: first.c * 0.8 }
  const say = (l: number, c: number, h: number) => `oklch(${l} ${c.toFixed(3)} ${h.toFixed(0)})`
  return {
    one: say(0.44, Math.min(0.15, 0.04 + first.c * 0.7), first.h),
    two: say(0.36, Math.min(0.13, 0.03 + second.c * 0.65), second.h),
    live: say(0.8, Math.min(0.14, 0.05 + first.c * 0.6), first.h),
  }
}

const kept = new Map<string, Tint>()

/** Reads a cover's colours from the smallest copy the server has of it (its address); null when it cannot be read. */
async function read(src: string): Promise<Tint | null> {
  if (typeof createImageBitmap === 'undefined') return null
  const r = await fetch(src, { cache: 'force-cache' })
  if (!r.ok) return null
  const small = await createImageBitmap(await r.blob(), { resizeWidth: 32, resizeHeight: 32, resizeQuality: 'medium' })
  const c = document.createElement('canvas')
  c.width = c.height = 32
  const x = c.getContext('2d', { willReadFrequently: true })
  x?.drawImage(small, 0, 0)
  small.close()
  return x ? tintOf(x.getImageData(0, 0, 32, 32).data) : null
}

/** The colours of a song's or an album's cover; the ones before while they are read, null before any (and without a cover). */
export const useTint = (art: string | undefined): Tint | null => useTintOf(art ? music.artUrl(art, 160) : null)

/** The same for any picture of the server's, by the address of its smallest copy. */
export function useTintOf(src: string | null): Tint | null {
  const [tint, setTint] = useState<Tint | null>(() => (src ? (kept.get(src) ?? null) : null))
  useEffect(() => {
    if (!src) return
    const had = kept.get(src)
    if (had) return setTint(had)
    let live = true
    // (One flicked past on the way to another is not read.)
    const t = setTimeout(() => {
      read(src).then(
        (now) => {
          if (!now) return
          kept.set(src, now)
          if (live) setTint(now)
        },
        () => {}, // the page is the colour it was: nothing to say
      )
    }, 60)
    return () => {
      live = false
      clearTimeout(t)
    }
  }, [src])
  return tint
}
