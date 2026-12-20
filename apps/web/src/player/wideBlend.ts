// jassub's WebGL2 renderer, blending the subtitle images in half floats.
//
// jassub draws every image libass makes straight into the page's canvas, whose pixels have
// 8 bits a channel: each image's blend is rounded to 1/255 before the next is laid over
// it. A sign of many faint layers then stops short of its colour: once a layer would move
// a pixel by less than half a step, it moves it by nothing (S6, 2026-12-20: the ~80-layer
// sign of You and I Are Polar Opposites S01E02 came out 13.3/255 off the exact result,
// other heavy signs 5-7; the TV, blending in 10 bits, 2.5). Here the images are blended
// into a framebuffer of half floats (11 significant bits: 1.0/255 off on that sign, as
// measured), which is then copied to the canvas once, rounded once.
//
// It is jassub's own renderer with that one change: the subtitle worker imports this module
// in place of jassub's (vite.config.ts, wideBlendPlugin), and everything else (the atlas,
// the shader, the colour conversion) is jassub's. A browser that cannot draw into half
// floats (neither EXT_color_buffer_float nor EXT_color_buffer_half_float) blends in the
// canvas as before. The framebuffer is the canvas's size (8 bytes a pixel: 16 MB at 1080p);
// only the part images were drawn on is copied.
import { WebGL2Renderer as JassubWebGL2Renderer } from 'jassub/dist/worker/renderers/webgl2-renderer.js'

type Image = Parameters<JassubWebGL2Renderer['render']>[0][number]

// A triangle that covers the canvas, and a fragment that takes its own pixel of the
// framebuffer as it is (premultiplied, as the canvas holds it).
const COPY_VERTEX = `#version 300 es
void main() {
  vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
  gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
`
const COPY_FRAGMENT = `#version 300 es
precision highp float;
uniform highp sampler2D u_wide;
out vec4 fragColor;
void main() {
  fragColor = texelFetch(u_wide, ivec2(gl_FragCoord.xy), 0);
}
`
/** The texture unit the framebuffer's texture stays bound to (jassub's atlas is on 0). */
const WIDE_UNIT = 1

interface Wide {
  framebuffer: WebGLFramebuffer
  texture: WebGLTexture
  program: WebGLProgram
  vao: WebGLVertexArrayObject
  width: number
  height: number
}

export class WebGL2Renderer extends JassubWebGL2Renderer {
  // Declared only: jassub's constructor calls _initGL, which sets them, before a field
  // given here a value (even none) would be set again, and wiped.
  declare wide: Wide | null
  /** This frame is being drawn into the framebuffer (it is copied to the canvas at its end). */
  declare wideFrame: boolean

  _initGL(): void {
    super._initGL()
    this.wide = null
    const gl = this.gl
    // RGBA16F can be drawn into (and blended in) with either extension.
    if (!gl.getExtension('EXT_color_buffer_float') && !gl.getExtension('EXT_color_buffer_half_float')) return
    const main = this.program
    try {
      this.createProgram(COPY_VERTEX, COPY_FRAGMENT) // sets this.program: put back below
      const program = this.program
      gl.useProgram(program)
      gl.uniform1i(gl.getUniformLocation(program, 'u_wide'), WIDE_UNIT)
      this.wide = { framebuffer: gl.createFramebuffer(), texture: gl.createTexture(), program, vao: gl.createVertexArray(), width: 0, height: 0 }
    } catch (e) {
      console.warn('subtitles: blending in the canvas, the half-float framebuffer could not be made:', e)
    } finally {
      this.program = main
      gl.useProgram(main)
      gl.bindVertexArray(this.vao)
    }
  }

  /** The framebuffer at the canvas's size; false (and blending in the canvas from now on) when it cannot be drawn into. */
  _sizeWide(wide: Wide): boolean {
    const gl = this.gl
    const { width, height } = this.canvas
    gl.activeTexture(gl.TEXTURE0 + WIDE_UNIT)
    gl.bindTexture(gl.TEXTURE_2D, wide.texture)
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA16F, width, height, 0, gl.RGBA, gl.HALF_FLOAT, null)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.NEAREST)
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.NEAREST)
    gl.activeTexture(gl.TEXTURE0)
    gl.bindFramebuffer(gl.FRAMEBUFFER, wide.framebuffer)
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, wide.texture, 0)
    const ok = gl.checkFramebufferStatus(gl.FRAMEBUFFER) === gl.FRAMEBUFFER_COMPLETE
    gl.bindFramebuffer(gl.FRAMEBUFFER, null)
    if (!ok) {
      console.warn('subtitles: blending in the canvas, a half-float framebuffer cannot be drawn into here')
      this._dropWide()
      return false
    }
    wide.width = width
    wide.height = height
    return true
  }

  _dropWide(): void {
    const wide = this.wide
    this.wide = null
    if (!wide || !this.gl) return
    this.gl.deleteFramebuffer(wide.framebuffer)
    this.gl.deleteTexture(wide.texture)
    this.gl.deleteProgram(wide.program)
    this.gl.deleteVertexArray(wide.vao)
  }

  beginFrame(images: Image[]): boolean {
    this.wideFrame = false
    const gl = this.gl
    const wide = this.wide
    if (wide) gl.bindFramebuffer(gl.FRAMEBUFFER, null)
    // jassub's: the canvas resized if it was to be, cleared, false when nothing is to be drawn.
    const drawing = super.beginFrame(images)
    if (!drawing || !wide) return drawing
    if ((wide.width !== this.canvas.width || wide.height !== this.canvas.height) && !this._sizeWide(wide)) return drawing
    gl.bindFramebuffer(gl.FRAMEBUFFER, wide.framebuffer)
    gl.clear(gl.COLOR_BUFFER_BIT)
    this.wideFrame = true
    return true
  }

  render(images: Image[], heap: Uint8Array): void {
    super.render(images, heap)
    const wide = this.wide
    if (!this.wideFrame || !wide || !this.gl) return
    this.wideFrame = false
    const gl = this.gl
    gl.bindFramebuffer(gl.FRAMEBUFFER, null)
    // Only where images were drawn (the canvas is clear elsewhere), in the GL's rows (from the bottom).
    let x0 = wide.width
    let y0 = wide.height
    let x1 = 0
    let y1 = 0
    for (const img of images) {
      x0 = Math.min(x0, img.dst_x)
      y0 = Math.min(y0, img.dst_y)
      x1 = Math.max(x1, img.dst_x + img.w)
      y1 = Math.max(y1, img.dst_y + img.h)
    }
    x0 = Math.max(0, x0)
    y0 = Math.max(0, y0)
    x1 = Math.min(wide.width, x1)
    y1 = Math.min(wide.height, y1)
    if (x1 > x0 && y1 > y0) {
      gl.enable(gl.SCISSOR_TEST)
      gl.scissor(x0, wide.height - y1, x1 - x0, y1 - y0)
      gl.disable(gl.BLEND)
      gl.useProgram(wide.program)
      gl.bindVertexArray(wide.vao)
      gl.drawArrays(gl.TRIANGLES, 0, 3)
      gl.bindVertexArray(this.vao)
      gl.useProgram(this.program)
      gl.enable(gl.BLEND)
      gl.disable(gl.SCISSOR_TEST)
    }
    gl.flush()
  }

  destroy(): void {
    this._dropWide()
    super.destroy()
  }
}
