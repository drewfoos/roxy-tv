import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'
import config, { wideBlend } from '../../vite.config'
import { WebGL2Renderer } from './wideBlend'

// S6 (2026-12-20): the web blended the subtitle images in the canvas's 8 bits, each blend
// rounded before the next: a sign of ~80 faint layers came out 13.3/255 off the exact
// result (the TV, in 10 bits, 2.5). They are blended in a half-float framebuffer now, and
// copied to the canvas once. In a real browser: ~/ops/roxy-e2e/subs-fonts.sh.

// A WebGL2 context that answers as one and writes down what it is asked.
function fakeGL(extensions: string[]) {
  const calls: string[] = []
  let next = 0
  const named: Record<string, number> = {
    TEXTURE0: 0x84c0, FRAMEBUFFER: 0x8d40, FRAMEBUFFER_COMPLETE: 0x8cd5, COLOR_BUFFER_BIT: 0x4000, BLEND: 0xbe2, SCISSOR_TEST: 0xc11, TRIANGLES: 4,
    TEXTURE_2D: 0xde1, RGBA16F: 0x881a, RGBA: 0x1908, HALF_FLOAT: 0x140b, MAX_TEXTURE_SIZE: 0xd33, MAX_ARRAY_TEXTURE_LAYERS: 0x88ff,
  }
  const objects = new Map<object, string>()
  const make = (kind: string) => {
    const o = {}
    objects.set(o, `${kind}${++next}`)
    return o
  }
  const show = (a: unknown) => (a && typeof a === 'object' && objects.has(a) ? objects.get(a) : a === null ? 'null' : typeof a === 'number' ? Object.entries(named).find(([, v]) => v === a)?.[0] ?? String(a) : typeof a === 'string' ? (a.length > 30 ? 'source' : a) : typeof a)
  const gl = new Proxy({} as Record<string, unknown>, {
    get(_, k: string) {
      if (k in named) return named[k]
      if (/^[A-Z_0-9]+$/.test(k)) return 0x7000 + k.length
      return (...args: unknown[]) => {
        calls.push(`${k}(${args.map(show).join(', ')})`)
        if (k === 'getExtension') return extensions.includes(args[0] as string) ? {} : null
        if (k === 'getParameter') return 4096
        if (k === 'getShaderParameter' || k === 'getProgramParameter') return true
        if (k === 'checkFramebufferStatus') return named.FRAMEBUFFER_COMPLETE
        if (k === 'getAttribLocation') return 0
        if (k.startsWith('create')) return make(k.slice(6).toLowerCase())
        if (k === 'getUniformLocation') return make('uniform:' + String(args[1]))
        return undefined
      }
    },
  })
  const canvas = { width: 1280, height: 720, getContext: () => gl, addEventListener: () => {} } as unknown as OffscreenCanvas
  return { calls, canvas, name: (o: unknown) => String(show(o)) }
}

// One image of 100 x 50 at (200, 600), and the heap it is read from.
const IMAGE = { w: 100, h: 50, dst_x: 200, dst_y: 600, bitmap: 0, color: 0x40c0ffef, stride: 100, cache_id: 1 }
const HEAP = new Uint8Array(100 * 50)

describe('the subtitle renderer\'s blending', () => {
  it('blends the images in a half-float framebuffer and copies what they cover to the canvas once', () => {
    const { calls, canvas, name } = fakeGL(['EXT_color_buffer_float'])
    const r = new WebGL2Renderer(canvas)
    expect(r.wide).not.toBeNull() // kept through jassub's constructor, which made it
    const fb = `bindFramebuffer(FRAMEBUFFER, ${name(r.wide!.framebuffer)})`
    calls.length = 0
    r.render([IMAGE], HEAP)
    // The framebuffer: RGBA16F at the canvas's size, drawn into and cleared before the images go in.
    expect(calls).toContain('texImage2D(TEXTURE_2D, 0, RGBA16F, 1280, 720, 0, RGBA, HALF_FLOAT, null)')
    const into = calls.lastIndexOf(fb)
    const draw = calls.findIndex((c) => c.startsWith('drawArraysInstanced'))
    const out = calls.lastIndexOf('bindFramebuffer(FRAMEBUFFER, null)')
    const copy = calls.indexOf('drawArrays(TRIANGLES, 0, 3)')
    expect(into).toBeGreaterThan(-1)
    expect(calls[into + 1]).toBe('clear(COLOR_BUFFER_BIT)')
    expect(into).toBeLessThan(draw)
    expect(calls.slice(into, draw).filter((c) => c.startsWith('bindFramebuffer'))).toEqual([fb]) // drawn into it, nowhere else
    expect(draw).toBeLessThan(out)
    // Copied only where the image is (rows counted from the bottom), as it is (no blending).
    expect(calls.slice(out, copy)).toEqual([
      'bindFramebuffer(FRAMEBUFFER, null)', 'enable(SCISSOR_TEST)', 'scissor(200, 70, 100, 50)', 'disable(BLEND)',
      `useProgram(${name(r.wide!.program)})`, `bindVertexArray(${name(r.wide!.vao)})`,
    ])
    // jassub's own state is back for its next frame: its program, its arrays, blending on.
    expect(calls.slice(copy + 1)).toEqual([`bindVertexArray(${name(r.vao)})`, `useProgram(${name(r.program)})`, 'enable(BLEND)', 'disable(SCISSOR_TEST)', 'flush()'])
    // The next frame does not make the framebuffer again.
    calls.length = 0
    r.render([IMAGE], HEAP)
    expect(calls.filter((c) => c.startsWith('texImage2D'))).toEqual([])
    expect(calls).toContain(fb)
  })

  it('draws nothing more for a frame with no image', () => {
    const { calls, canvas } = fakeGL(['EXT_color_buffer_half_float'])
    const r = new WebGL2Renderer(canvas)
    calls.length = 0
    r.render([], HEAP)
    expect(calls.filter((c) => c.startsWith('drawArrays') || c.startsWith('bindFramebuffer(FRAMEBUFFER, framebuffer'))).toEqual([])
  })

  it('blends in the canvas as before where half floats cannot be drawn into', () => {
    const { calls, canvas } = fakeGL([])
    const r = new WebGL2Renderer(canvas)
    expect(r.wide).toBeNull()
    r.render([IMAGE], HEAP)
    expect(calls.filter((c) => c.includes('ramebuffer') || c.startsWith('drawArrays('))).toEqual([])
    expect(calls.some((c) => c.startsWith('drawArraysInstanced'))).toBe(true)
  })
})

describe('the subtitle worker', () => {
  const worker = resolve(__dirname, '../../node_modules/jassub/dist/worker/worker.js')

  // The swap rests on this import in jassub's worker: a jassub that changes it fails here
  // (and its build stops), not silently back to 8 bits.
  it('is jassub\'s, importing its WebGL2 renderer by the name the build replaces', () => {
    expect(readFileSync(worker, 'utf8')).toMatch(/import \{ WebGL2Renderer \} from ["']\.\/renderers\/webgl2-renderer\.js["']/)
  })

  it('is built with the plugin that gives it the half-float renderer', () => {
    const worker = (config as { worker?: { plugins?: () => { name: string }[] } }).worker
    expect(worker?.plugins?.().map((p) => p.name)).toContain('roxy-wide-blend')
  })

  it('is given the half-float renderer in place of jassub\'s, and only it', () => {
    const plugin = wideBlend() as unknown as { resolveId: (s: string, i?: string) => string | null; buildEnd: (this: { error: (m: string) => never }, e?: Error) => void }
    expect(plugin.resolveId('./renderers/webgl2-renderer.js', worker)).toBe(resolve(__dirname, 'wideBlend.ts'))
    expect(plugin.resolveId('./renderers/webgl1-renderer.js', worker)).toBeNull()
    expect(plugin.resolveId('./renderers/webgl2-renderer.js', resolve(__dirname, 'subtitles.ts'))).toBeNull()
    const stops = (p: typeof plugin) => {
      try {
        p.buildEnd.call({ error: (m: string) => { throw new Error(m) } })
        return null
      } catch (e) {
        return (e as Error).message
      }
    }
    expect(stops(plugin)).toBeNull()
    // A worker of jassub's that never asked for the renderer: the build stops.
    const other = wideBlend() as unknown as typeof plugin
    other.resolveId('./util.js', worker)
    expect(stops(other)).toMatch(/would be lost/)
    // Another worker altogether (not jassub's): nothing to say.
    expect(stops(wideBlend() as unknown as typeof plugin)).toBeNull()
  })
})
