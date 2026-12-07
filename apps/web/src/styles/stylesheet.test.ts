import { readFileSync, readdirSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'

// A brace too many (or too few) does not stop a browser, and the build only warns: every
// rule after it is then read as best the browser can. One was left behind by an edit of a
// block's end, and nothing said so but a line in the build's output.
describe('the stylesheets', () => {
  const dir = __dirname
  for (const name of readdirSync(dir).filter((f) => f.endsWith('.css'))) {
    it(`${name} closes every block it opens, and nothing more`, () => {
      // (comments and quoted text may hold braces of their own)
      const css = readFileSync(join(dir, name), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '').replace(/"(?:[^"\\\n]|\\.)*"|'(?:[^'\\\n]|\\.)*'/g, '""')
      let depth = 0
      let line = 1
      for (const ch of css) {
        if (ch === '\n') line++
        if (ch === '{') depth++
        if (ch === '}') depth--
        if (depth < 0) throw new Error(`${name}: a "}" with nothing to close, near line ${line} (comments removed)`)
      }
      expect(depth, `${name}: blocks left open`).toBe(0)
    })
  }
})
