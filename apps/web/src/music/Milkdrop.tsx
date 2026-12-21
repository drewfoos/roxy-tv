// The Milkdrop visualizer: the pictures Winamp drew to music, each a small program (a
// "preset") of flowing shapes and colours that the sound drives. It is the open-source
// butterchurn (MIT), which draws them with WebGL.
//
// Two things about how it is used here:
//
//  - It is fetched only when this style is picked (the code and its presets are half a
//    megabyte), like every other part of the app that few pages need.
//  - A preset's sums are compiled to WebAssembly (`onlyUseWASM`), never built into
//    JavaScript functions from text: the page's content policy forbids that, and so does
//    this app (see app/noHtmlFromData.test.ts). A preset that has no WebAssembly form is
//    not loaded at all.
import { useEffect, useRef, useState } from 'react'
import type { MilkdropPreset, MilkdropVisualizer } from 'butterchurn'
import { player } from './player'
import { usePlayer } from './usePlayer'

/** How long one preset is shown before the next is blended in, and how long the blend takes (seconds). */
export const PRESET_SECONDS = 30
export const BLEND_SECONDS = 2.7

/** The presets of a pack, whichever way the pack hands them over. */
export function presetsOf(pack: unknown): Record<string, MilkdropPreset> {
  let p = pack as { default?: unknown } | null
  // A pack built for another kind of module arrives wrapped, once or twice.
  for (let i = 0; i < 2 && p && typeof p === 'object' && 'default' in p && p.default && typeof p.default === 'object'; i++) p = p.default as { default?: unknown }
  return (p ?? {}) as Record<string, MilkdropPreset>
}

/** The order the presets are shown in: every one once, in an order of its own each time, before any comes again. */
export function presetOrder(names: string[], random: () => number = Math.random): string[] {
  const order = [...names]
  for (let i = order.length - 1; i > 0; i--) {
    const j = Math.floor(random() * (i + 1))
    ;[order[i], order[j]] = [order[j], order[i]]
  }
  return order
}

/** A preset's name as it is shown: its file's name, without what the collection put before it. */
export function presetLabel(name: string): string {
  return name.replace(/^[_$\s]+/, '').replace(/\s+/g, ' ').trim()
}

interface Loaded {
  viz: MilkdropVisualizer
  node: AudioNode
}

export function Milkdrop({ onName }: { onName?: (name: string) => void }) {
  const canvas = useRef<HTMLCanvasElement>(null)
  const playing = usePlayer().playing
  const ready = player.analyser() != null
  const [failed, setFailed] = useState(false)
  // Its drawing code (butterchurn) could not be fetched: the same case as this part's own
  // script not loading (a deploy since the tab opened), handed to the panel's guard
  // (Visualizer.tsx) to say so with Try again. It was blamed on the browser: "This browser
  // cannot draw these", for a browser that drew them a minute before (audit 2026-12-20 WP-11).
  const [unloaded, setUnloaded] = useState<unknown>(null)
  if (unloaded) throw unloaded
  const loaded = useRef<Loaded | null>(null)
  const draw = useRef(playing)
  draw.current = playing

  // Made once the sound can be read (after the first press of play), kept until the style
  // or the page goes.
  useEffect(() => {
    const el = canvas.current
    const node = player.analyser()
    if (!el || !node) return
    let gone = false
    let raf = 0
    let timer: ReturnType<typeof setInterval> | undefined
    const fit = () => {
      const ratio = Math.min(window.devicePixelRatio || 1, 2)
      const box = el.getBoundingClientRect()
      el.width = Math.max(1, Math.round(box.width * ratio))
      el.height = Math.max(1, Math.round(box.height * ratio))
      loaded.current?.viz.setRendererSize(el.width, el.height)
    }
    fit()
    const ro = typeof ResizeObserver !== 'undefined' ? new ResizeObserver(fit) : null
    ro?.observe(el)
    void (async () => {
      let parts: [typeof import('butterchurn'), unknown]
      try {
        parts = await Promise.all([import('butterchurn'), import('butterchurn-presets/dist/minimal.min.js')])
      } catch (e) {
        if (!gone) setUnloaded(e ?? new Error('the Milkdrop pictures could not be loaded'))
        return
      }
      try {
        const [{ default: butterchurn }, pack] = parts
        if (gone) return
        const presets = presetsOf(pack)
        const names = Object.keys(presets)
        if (!names.length) throw new Error('no presets')
        const viz = butterchurn.createVisualizer(node.context, el, { width: el.width, height: el.height, pixelRatio: 1, onlyUseWASM: true })
        viz.connectAudio(node)
        loaded.current = { viz, node }
        let order = presetOrder(names)
        let at = 0
        // A preset's sums, compiled to WebAssembly, can trap while it draws (a number no
        // integer holds: seen once in 168 songs). Thrown out of the frame it was an error
        // nobody caught, at every frame until the preset's turn was over. One throw may be
        // the moment's; at the second the preset is left out for as long as this view
        // lives, and the next one comes at once.
        const left = new Set<string>()
        let threw = 0 // by the preset on show
        let moving = false // the next preset is on its way in a throwing one's place
        const show = async (blend: number) => {
          const name = order[at]
          await viz.loadPreset(presets[name], blend)
          threw = 0
          if (!gone) onName?.(presetLabel(name))
        }
        /** Steps to the next preset that has not been left out (a new round after the last); false when there is none. */
        const step = () => {
          const kept = names.filter((n) => !left.has(n))
          if (!kept.length) return false
          do {
            if (++at >= order.length) {
              order = presetOrder(kept)
              at = 0
            }
          } while (left.has(order[at]))
          return true
        }
        await show(0)
        if (gone) return
        timer = setInterval(() => {
          if (!draw.current || moving) return // paused: the picture waits where it is
          if (step()) void show(BLEND_SECONDS).catch(() => undefined)
        }, PRESET_SECONDS * 1000)
        const frame = () => {
          raf = requestAnimationFrame(frame)
          if (!draw.current || moving) return
          try {
            viz.render()
          } catch (e) {
            if (++threw < 2) return
            console.warn(`Milkdrop: "${presetLabel(order[at])}" threw while drawing and is left out:`, e)
            left.add(order[at])
            if (!step()) {
              // Every preset threw: nothing to draw with.
              cancelAnimationFrame(raf)
              clearInterval(timer)
              if (!gone) setFailed(true)
              return
            }
            // With no blend: a blend goes on drawing the old preset beside the new one.
            moving = true
            void show(0)
              .catch(() => undefined)
              .finally(() => {
                moving = false
              })
          }
        }
        raf = requestAnimationFrame(frame)
      } catch {
        if (!gone) setFailed(true)
      }
    })()
    return () => {
      gone = true
      cancelAnimationFrame(raf)
      clearInterval(timer)
      ro?.disconnect()
      const had = loaded.current
      loaded.current = null
      try {
        had?.viz.disconnectAudio(had.node)
      } catch {
        /* the sound output went first: nothing is connected any more */
      }
      // The drawing context is given back: a browser keeps about sixteen alive, and every
      // showing of this view (each switch to it, each opening of "now playing") made one.
      try {
        const gl = canvas.current?.getContext('webgl2')
        gl?.getExtension('WEBGL_lose_context')?.loseContext()
      } catch {
        /* no context was made */
      }
    }
  }, [ready]) // eslint-disable-line react-hooks/exhaustive-deps

  return (
    <>
      <canvas ref={canvas} className="mviz__canvas" aria-hidden="true" />
      {failed && <div className="mviz__note">This browser cannot draw these (they need WebGL 2 and WebAssembly). The other styles work everywhere.</div>}
    </>
  )
}
