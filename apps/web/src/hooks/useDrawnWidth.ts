import { useLayoutEffect, useState } from 'react'
import { px, serverWidth } from '../api/imageWidths'

/**
 * The width to ask a picture for, in device pixels: the step at or above the width it is
 * drawn at in `box` (`snap`: the server's steps, or TMDB's sizes with `tmdbWidth`). The
 * web asked for fixed sizes before (a card's 320 or 520 CSS pixels whatever it was drawn
 * at), so a desktop window got smaller pictures stretched over its cards and a phone 2-4x
 * the pixels it drew (a sweep of every page at four window sizes, 2026-12-17).
 *
 * The box (the ref handed back, put on the element the picture fills) is measured before
 * the page is painted and again when it changes size (one ResizeObserver for the whole
 * page), so nothing is asked for at a guess: null until then.
 * A picture that fills its box by `object-fit: cover` is drawn wider than the box when it
 * is wider than the box's shape: give its shape (`aspect`, width over height) and that
 * width is used. Where the box has no size (not laid out, as in tests) `hint` (CSS pixels)
 * stands in. It never asks smaller than it did: a box that shrinks keeps its picture.
 */
export function useDrawnWidth<T extends HTMLElement>(hint: number, { aspect, snap = serverWidth }: { aspect?: number; snap?: (px: number) => number } = {}): [(el: T | null) => void, number | null] {
  // The box comes as a ref (set when it is drawn, which may be after this first runs).
  const [el, setEl] = useState<T | null>(null)
  const [width, setWidth] = useState<number | null>(null)
  useLayoutEffect(() => {
    if (!el) return
    const measure = () => {
      // The box as laid out (a transform, such as a card growing under the mouse, is not its size).
      const w = el.offsetWidth
      const h = el.offsetHeight
      const css = w > 0 ? (aspect && h > 0 ? Math.max(w, h * aspect) : w) : hint
      const want = snap(px(css))
      setWidth((was) => (was != null && was >= want ? was : want))
    }
    measure()
    return watch(el, measure)
  }, [el, hint, aspect, snap])
  return [setEl, width]
}

// One observer for every picture on the page: a page of a thousand cards is a thousand
// entries of one observer, not a thousand observers.
const watched = new Map<Element, () => void>()
let observer: ResizeObserver | null = null

function watch(el: Element, measure: () => void): () => void {
  if (typeof ResizeObserver === 'undefined') return () => {}
  observer ??= new ResizeObserver((entries) => {
    for (const e of entries) watched.get(e.target)?.()
  })
  watched.set(el, measure)
  observer.observe(el)
  return () => {
    watched.delete(el)
    observer?.unobserve(el)
  }
}
