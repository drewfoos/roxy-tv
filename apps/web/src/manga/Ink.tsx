import { useEffect, useRef, useState } from 'react'
import { animates } from '../music/motion'

const VERTEX = 'attribute vec2 p; void main() { gl_Position = vec4(p, 0.0, 1.0); }'

/**
 * The art as a mangaka's page: dots of screentone for its greys, solid ink for its darks,
 * lines where it changes. Colour comes through in pools (`pool`: x, y and how far, in
 * pixels) with an edge of growing dots; `flood` lets it through everywhere.
 */
const FRAGMENT = `
precision highp float;
uniform sampler2D art;
uniform vec2 size, shape, at;
uniform float dot_, flood, time;
uniform vec3 pool[6], tint;
float light(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
float rnd(vec2 p) { return fract(sin(dot(p, vec2(12.99, 78.23))) * 43758.55); }
float noise(vec2 p) {
  vec2 i = floor(p), f = fract(p); f = f * f * (3.0 - 2.0 * f);
  return mix(mix(rnd(i), rnd(i + vec2(1, 0)), f.x), mix(rnd(i + vec2(0, 1)), rnd(i + vec2(1, 1)), f.x), f.y);
}
vec3 see(vec2 px) {
  float k = max(size.x / shape.x, size.y / shape.y);
  vec2 over = shape * k - size;
  return texture2D(art, (px + over * at) / (shape * k)).rgb;
}
/* As see(), enlarged with a curve and not a ramp (Catmull-Rom, in five looks): a banner is
   small at the source, and drawn larger than it is a plain stretch is soft. */
vec3 sharp(vec2 px) {
  float k = max(size.x / shape.x, size.y / shape.y);
  vec2 p = (px + (shape * k - size) * at) / k;
  vec2 c = floor(p - 0.5) + 0.5, f = p - c;
  vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f)), w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
  vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f)), w3 = f * f * (-0.5 + 0.5 * f);
  vec2 w12 = w1 + w2, a = (c - 1.0) / shape, m = (c + w2 / w12) / shape, z = (c + 2.0) / shape;
  vec4 sum = vec4(texture2D(art, m).rgb, 1.0) * w12.x * w12.y;
  sum += vec4(texture2D(art, vec2(m.x, a.y)).rgb, 1.0) * w12.x * w0.y + vec4(texture2D(art, vec2(a.x, m.y)).rgb, 1.0) * w0.x * w12.y;
  sum += vec4(texture2D(art, vec2(z.x, m.y)).rgb, 1.0) * w3.x * w12.y + vec4(texture2D(art, vec2(m.x, z.y)).rgb, 1.0) * w12.x * w3.y;
  return clamp(sum.rgb / sum.a, 0.0, 1.0);
}
void main() {
  vec2 px = vec2(gl_FragCoord.x, size.y - gl_FragCoord.y);
  vec3 colour = sharp(px);
  float s = dot_ * 0.15;
  float l = light(colour);
  float gx = light(see(px + vec2(s, 0))) - light(see(px - vec2(s, 0)));
  float gy = light(see(px + vec2(0, s))) - light(see(px - vec2(0, s)));
  float line = smoothstep(0.15, 0.34, length(vec2(gx, gy)));
  vec2 g = mat2(0.7071, -0.7071, 0.7071, 0.7071) * px / dot_;
  vec2 cell = floor(g) + 0.5;
  float d = length(fract(g) - 0.5);
  vec2 mid = mat2(0.7071, 0.7071, -0.7071, 0.7071) * cell * dot_;
  float dark = 1.0 - smoothstep(0.10, 0.86, light(see(mid)));
  float r = sqrt(dark) * 0.66;
  float aa = 0.9 / dot_;
  float ink = smoothstep(r + aa, r - aa, d) * step(0.09, dark);
  ink = max(ink, max(line, smoothstep(0.17, 0.10, l)));
  vec3 paper = mix(vec3(0.95, 0.94, 0.93), tint, 0.07);
  vec3 page = mix(paper, vec3(0.045, 0.045, 0.06), ink);
  float wet = 0.0;
  for (int i = 0; i < 6; i++) {
    vec2 to = (px - pool[i].xy) / max(pool[i].z, 1.0);
    wet += exp(-dot(to, to) * 1.6) * step(1.0, pool[i].z);
  }
  wet = min(wet, 1.4) + (noise(px / (dot_ * 9.0) + time * 0.12) - 0.5) * 0.42 + flood * 2.2;
  float show = smoothstep(d * 1.2 - 0.12, d * 1.2 + 0.12, (wet - 0.38) * 2.4);
  gl_FragColor = vec4(mix(page, colour, show), 1.0);
}`

function program(gl: WebGLRenderingContext): WebGLProgram | null {
  const p = gl.createProgram()
  for (const [kind, text] of [
    [gl.VERTEX_SHADER, VERTEX],
    [gl.FRAGMENT_SHADER, FRAGMENT],
  ] as const) {
    const s = gl.createShader(kind)
    if (!s) return null
    gl.shaderSource(s, text)
    gl.compileShader(s)
    if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) return null
    gl.attachShader(p, s)
  }
  gl.linkProgram(p)
  return gl.getProgramParameter(p, gl.LINK_STATUS) ? p : null
}

const rgb = (hex: string): [number, number, number] => {
  const n = /^#?([0-9a-f]{6})$/i.exec(hex)
  const v = n ? parseInt(n[1], 16) : 0x3ea6ff
  return [(v >> 16) / 255, ((v >> 8) & 255) / 255, (v & 255) / 255]
}

/**
 * A banner in ink that takes its colour where the mouse is (and all of it over the button
 * that opens the book); left alone, one pool of colour wanders over it. Where a browser
 * cannot, or less motion is asked for, it is the picture as it is.
 */
export function Ink({ src, color, className, at = [0.5, 0.3] }: { src: string; color?: string; className?: string; at?: [number, number] }) {
  const canvas = useRef<HTMLCanvasElement>(null)
  const [on, setOn] = useState(false)
  const [ax, ay] = at
  useEffect(() => {
    const el = canvas.current
    const area = el?.closest<HTMLElement>('section')
    if (!el || !area || !animates()) return
    const gl = el.getContext('webgl', { alpha: false, antialias: false, powerPreference: 'low-power' })
    const prog = gl && program(gl)
    if (!gl || !prog) return
    let live = true
    let frame = 0
    let seen = true
    let ready = 0
    const img = new Image()
    const u = (name: string) => gl.getUniformLocation(prog, name)
    const U = { size: u('size'), shape: u('shape'), at: u('at'), dot: u('dot_'), flood: u('flood'), time: u('time'), pool: u('pool'), tint: u('tint') }
    const pools = new Float32Array(18)
    const mouse = { x: 0, y: 0, on: false, whole: false }
    let grown = 0
    let flood = 1
    let odd = false

    const draw = (now: number) => {
      frame = 0
      if (!live || !seen || !ready) return
      frame = requestAnimationFrame(draw)
      odd = !odd
      const calm = !mouse.on && !mouse.whole && now - ready > 2600
      if (calm && odd) return // it only drifts: every other frame does
      // As fine as the screen, up to some four million dots.
      const scale = Math.min(window.devicePixelRatio || 1, 2, Math.sqrt(4e6 / Math.max(1, el.offsetWidth * el.offsetHeight)))
      const w = Math.round(el.offsetWidth * scale)
      const h = Math.round(el.offsetHeight * scale)
      if (!w || !h) return
      if (el.width !== w || el.height !== h) {
        el.width = w
        el.height = h
        gl.viewport(0, 0, w, h)
      }
      const t = now / 1000
      // Left alone the pool goes round over the right half, where the words are not.
      const home = { x: w * (0.66 + 0.2 * Math.sin(t * 0.31)), y: h * (0.45 + 0.24 * Math.sin(t * 0.47 + 1)) }
      const goal = mouse.on ? { x: mouse.x * scale, y: mouse.y * scale } : home
      for (let i = 0; i < 6; i++) {
        const to = i === 0 ? goal : { x: pools[i * 3 - 3], y: pools[i * 3 - 2] }
        const k = i === 0 ? (mouse.on ? 0.3 : 0.05) : 0.2
        pools[i * 3] += (to.x - pools[i * 3]) * k
        pools[i * 3 + 1] += (to.y - pools[i * 3 + 1]) * k
        pools[i * 3 + 2] = grown * h * (i === 0 ? 0.42 : 0.34 - i * 0.03)
      }
      grown += (1 - grown) * 0.05
      // It opens in colour and dries to ink.
      const whole = mouse.whole ? 1 : now - ready < 700 ? 1 : 0
      flood += (whole - flood) * (whole ? 0.09 : 0.035)
      gl.uniform2f(U.size, w, h)
      gl.uniform2f(U.shape, img.naturalWidth, img.naturalHeight)
      gl.uniform2f(U.at, ax, ay)
      gl.uniform1f(U.dot, Math.max(4.5, Math.min(8, el.offsetWidth / 260)) * scale)
      gl.uniform1f(U.flood, flood)
      gl.uniform1f(U.time, t % 1000)
      gl.uniform3fv(U.pool, pools)
      gl.uniform3f(U.tint, ...rgb(color ?? ''))
      gl.drawArrays(gl.TRIANGLES, 0, 3)
    }
    const go = () => {
      if (!frame && live && seen && ready) frame = requestAnimationFrame(draw)
    }
    img.onload = () => {
      if (!live) return
      gl.useProgram(prog)
      gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer())
      gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW)
      const p = gl.getAttribLocation(prog, 'p')
      gl.enableVertexAttribArray(p)
      gl.vertexAttribPointer(p, 2, gl.FLOAT, false, 0, 0)
      gl.bindTexture(gl.TEXTURE_2D, gl.createTexture())
      try {
        gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGB, gl.RGB, gl.UNSIGNED_BYTE, img)
      } catch {
        return
      }
      for (const [k, v] of [
        [gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE],
        [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE],
        [gl.TEXTURE_MIN_FILTER, gl.LINEAR],
      ])
        gl.texParameteri(gl.TEXTURE_2D, k, v)
      for (let i = 0; i < 6; i++) pools.set([el.offsetWidth * 0.7, el.offsetHeight * 0.5, 0], i * 3)
      ready = performance.now()
      setOn(true)
      go()
    }
    img.src = src
    const move = (e: PointerEvent) => {
      if (e.pointerType !== 'mouse') return
      const b = el.getBoundingClientRect()
      mouse.x = e.clientX - b.left
      mouse.y = e.clientY - b.top
      mouse.on = mouse.y < b.height
      mouse.whole = !!(e.target as Element).closest?.('.btn--brand')
    }
    const leave = () => {
      mouse.on = mouse.whole = false
    }
    const lost = (e: Event) => {
      e.preventDefault()
      live = false
      setOn(false)
    }
    area.addEventListener('pointermove', move)
    area.addEventListener('pointerleave', leave)
    el.addEventListener('webglcontextlost', lost)
    const io =
      typeof IntersectionObserver === 'undefined'
        ? null
        : new IntersectionObserver(([e]) => {
            seen = e.isIntersecting
            go()
          })
    io?.observe(el)
    return () => {
      live = false
      cancelAnimationFrame(frame)
      io?.disconnect()
      area.removeEventListener('pointermove', move)
      area.removeEventListener('pointerleave', leave)
      el.removeEventListener('webglcontextlost', lost)
      img.onload = null
    }
  }, [src, color, ax, ay])
  return (
    <>
      <img className={className} src={src} alt="" />
      <canvas key={src} ref={canvas} className={(className ?? '') + ' mgink' + (on ? ' mgink--on' : '')} aria-hidden="true" />
    </>
  )
}
