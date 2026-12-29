// A cover that is pressed flies up and becomes the page the reader opens on. It lives
// beside the app (one page of it goes and another comes meanwhile) and is gone when the
// reader has its page, or a moment later whatever happens.
import { animates } from '../music/motion'

const FLY_MS = 460
const MOST_MS = 1600
let flying: { el: HTMLElement; from: number; timer: ReturnType<typeof setTimeout> } | null = null

/** The cover in `from` (or its picture) flies to the middle of the window. */
export function fly(from: Element | null | undefined) {
  const img = from instanceof HTMLImageElement ? from : from?.querySelector('img')
  if (!img?.complete || !img.naturalWidth || !animates() || typeof img.animate !== 'function') return
  drop()
  const box = img.getBoundingClientRect()
  if (box.width < 4 || box.height < 4) return
  const { innerWidth: w, innerHeight: h } = window
  const shape = img.naturalWidth / img.naturalHeight
  const high = Math.min(h, w / shape)
  const wide = high * shape
  const el = document.createElement('div')
  el.className = 'mgfly'
  el.setAttribute('aria-hidden', 'true')
  const cover = document.createElement('img')
  cover.src = img.currentSrc || img.src
  cover.alt = ''
  Object.assign(cover.style, { left: `${(w - wide) / 2}px`, top: `${(h - high) / 2}px`, width: `${wide}px`, height: `${high}px` })
  el.append(cover)
  document.body.append(el)
  const s = box.height / high
  const x = box.left + box.width / 2 - w / 2
  const y = box.top + box.height / 2 - h / 2
  el.animate([{ backgroundColor: 'rgba(0,0,0,0)' }, { backgroundColor: 'rgba(0,0,0,1)' }], { duration: FLY_MS * 0.8, fill: 'forwards', easing: 'ease-out' })
  cover.animate(
    [
      { transform: `translate(${x}px, ${y}px) scale(${s}) perspective(1200px) rotateY(0)`, borderRadius: `${6 / s}px` },
      { transform: `translate(${x * 0.4}px, ${y * 0.4 - 12}px) scale(${s + (1 - s) * 0.6}) perspective(1200px) rotateY(-16deg)`, offset: 0.5 },
      { transform: 'none', borderRadius: '0' },
    ],
    { duration: FLY_MS, fill: 'forwards', easing: 'cubic-bezier(0.3, 0.7, 0.2, 1)' },
  )
  flying = { el, from: performance.now(), timer: setTimeout(land, MOST_MS) }
}

/** The reader has its page: the cover gives way to it. */
export function land() {
  const f = flying
  if (!f) return
  flying = null
  clearTimeout(f.timer)
  const wait = Math.max(0, FLY_MS - (performance.now() - f.from))
  const gone = f.el.animate([{ opacity: 1 }, { opacity: 0 }], { duration: 220, delay: wait, fill: 'forwards' })
  gone.onfinish = () => f.el.remove()
  setTimeout(() => f.el.remove(), wait + 600)
}

/** Another one takes its place, or nobody waits for it. */
function drop() {
  if (!flying) return
  clearTimeout(flying.timer)
  flying.el.remove()
  flying = null
}
