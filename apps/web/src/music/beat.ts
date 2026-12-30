import { useEffect, type RefObject } from 'react'
import { lessMotionAsked } from './motion'
import { player } from './player'

/** How hard the bass is hit: the mean of the first bins (up to about 140 Hz), 0 to 1. */
export function bassOf(data: ArrayLike<number>, perBin: number): number {
  const to = Math.max(2, Math.min(data.length, Math.round(140 / perBin)))
  let sum = 0
  for (let i = 1; i < to; i++) sum += data[i]
  return sum / (to - 1) / 255
}

/**
 * Sets `--beat` (0 to 1) on an element from the bass of what plays, while `on` and while the
 * element is on screen. It listens to the player's analyser and changes nothing of the sound;
 * where there is none (no Web Audio) the element rests. Not where less motion is asked for.
 */
export function useBeat(ref: RefObject<HTMLElement | null>, on: boolean): void {
  useEffect(() => {
    const el = ref.current
    if (!el || !on || lessMotionAsked() || typeof IntersectionObserver === 'undefined') return
    let raf = 0
    let data = new Uint8Array(0)
    // Each beat against the song's own level: a loud song is not one long beat.
    let level = 0
    let shown = 0
    const frame = () => {
      raf = requestAnimationFrame(frame)
      const a = player.analyser()
      if (!a) return
      if (data.length !== a.frequencyBinCount) data = new Uint8Array(a.frequencyBinCount)
      a.getByteFrequencyData(data)
      const bass = bassOf(data, a.context.sampleRate / 2 / a.frequencyBinCount)
      level += (bass - level) * 0.02
      const hit = Math.max(0, Math.min(1, (bass - level * 0.92) * 5))
      const next = hit > shown ? shown + (hit - shown) * 0.5 : shown * 0.92
      if (Math.abs(next - shown) < 0.004) return
      shown = next
      el.style.setProperty('--beat', shown.toFixed(3))
    }
    const seen = new IntersectionObserver(([e]) => {
      cancelAnimationFrame(raf)
      raf = e.isIntersecting ? requestAnimationFrame(frame) : 0
    })
    seen.observe(el)
    return () => {
      seen.disconnect()
      cancelAnimationFrame(raf)
      el.style.removeProperty('--beat')
    }
  }, [ref, on])
}
