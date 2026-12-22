/// <reference types="vitest/config" />
import { defineConfig, type Plugin } from 'vite'
import react from '@vitejs/plugin-react'
import { mkdirSync, writeFileSync } from 'node:fs'
import { resolve } from 'node:path'

// The production bundle lands inside the Go module so `go build` embeds it
// (server/internal/web). The folder is git-ignored apart from .keep, which the build
// puts back after emptying the folder.
const outDir = resolve(__dirname, '../../server/internal/web/dist')

const keepFile = (): Plugin => ({
  name: 'roxy-keep-file',
  closeBundle() {
    mkdirSync(outDir, { recursive: true })
    writeFileSync(resolve(outDir, '.keep'), 'The Roxy Web build (apps/web, `npm run build`) lands in this folder and is embedded in the server binary.\n')
  },
})

// jassub's subtitle worker blends the subtitle images in half floats, not in the canvas's
// 8 bits (src/player/wideBlend.ts): its worker's import of its own WebGL2 renderer is given
// ours, which extends it. A jassub whose worker stops importing it so would lose that
// without a word: the build stops instead.
export const JASSUB_WORKER = /[\\/]jassub[\\/]dist[\\/]worker[\\/]worker\.js$/
export const wideBlend = (): Plugin => {
  let worker = false
  let swapped = false
  return {
    name: 'roxy-wide-blend',
    enforce: 'pre',
    resolveId(source, importer) {
      if (!importer || !JASSUB_WORKER.test(importer)) return null
      worker = true
      if (source !== './renderers/webgl2-renderer.js') return null
      swapped = true
      return resolve(__dirname, 'src/player/wideBlend.ts')
    },
    buildEnd(error) {
      if (!error && worker && !swapped) this.error("jassub's worker no longer imports ./renderers/webgl2-renderer.js: the half-float blending of src/player/wideBlend.ts would be lost")
    },
  }
}

export default defineConfig({
  plugins: [react(), keepFile()],
  // The subtitle worker (jassub 2) is a module that loads libass with import(): built as
  // one, as jassub starts it (new Worker(url, { type: 'module' })).
  worker: { format: 'es', plugins: () => [wideBlend()] },
  // jassub's worker files import one another without the ".js" Node needs: the tests take
  // them through Vite (src/player/wideBlend.test.ts renders with its renderer).
  test: { setupFiles: ['src/testSetup.ts'], server: { deps: { inline: ['jassub'] } } },
  build: {
    outDir,
    emptyOutDir: true,
    sourcemap: false,
  },
  server: {
    host: '127.0.0.1',
    port: 5173,
    // The dev checkout sits on the Windows drive while Vite runs in WSL, where inotify
    // never fires for /mnt/c: poll, or edits are silently served stale.
    watch: { usePolling: true, interval: 400 },
    // The dev server proxies the API to a running Roxy Server, so the page is
    // same-origin in development too (no CORS, no tainted video).
    proxy: {
      '/v1': { target: process.env.ROXY_SERVER ?? 'http://127.0.0.1:8096', changeOrigin: true },
      '/healthz': { target: process.env.ROXY_SERVER ?? 'http://127.0.0.1:8096', changeOrigin: true },
    },
  },
})
