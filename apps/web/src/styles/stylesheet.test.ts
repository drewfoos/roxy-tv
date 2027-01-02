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

// The music's stylesheet is loaded beside the app's: a rule of its own for one of the app's
// classes, with nothing around it, restyles that class everywhere. The music's song rows
// and the settings' switch rows were both ".trow": every switch row of the Account pages
// was laid out as a song once the music had been opened (its title gone, the switch over
// its hint). The music may restyle the app's classes only inside its own (".music .btn").
describe.each(['music.css', 'musicpages.css', 'manga.css', 'listen.css'])('the stylesheet %s', (sheet) => {
  const read = (name: string) => readFileSync(join(__dirname, name), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '')
  const classesOf = (css: string) => new Set([...css.matchAll(/\.([A-Za-z][\w-]*)/g)].map((m) => m[1]))
  it("gives none of the app's classes a look of its own outside its own pages", () => {
    const app = classesOf(read('app.css'))
    const clashes: string[] = []
    for (const m of read(sheet).matchAll(/([^{}@;]+)\{/g)) {
      for (const selector of m[1].split(',')) {
        const s = selector.trim()
        // A selector with nothing around its subject: one compound, no ancestor.
        if (!s || /[\s>+~]/.test(s.replace(/\([^)]*\)/g, ''))) continue
        const first = /^\.([A-Za-z][\w-]*)/.exec(s)
        if (first && app.has(first[1])) clashes.push(s)
      }
    }
    expect(clashes).toEqual([])
  })
})
