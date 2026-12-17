import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'
import { SERVER_IMAGE_WIDTHS, serverWidth } from './imageWidths'
import { api } from './client'
import { music } from './music'

describe('pictures are asked for at the server widths', () => {
  it('has the server list', () => {
    const source = readFileSync(fileURLToPath(new URL('../../../../server/internal/imaging/widths.go', import.meta.url)), 'utf8')
    const listed = /var Widths = \[\]int\{([^}]*)\}/.exec(source)?.[1]
    expect(listed, 'Widths in the server imaging/widths.go').toBeTruthy()
    expect(listed!.split(',').map((w) => Number(w.trim()))).toEqual([...SERVER_IMAGE_WIDTHS])
  })

  it('asks what is sent the same copy under one address', () => {
    const item = { id: 'i1', type: 'series', title: 'Show', images: { poster: '/v1/items/i1/images/poster?v=1' } } as never
    expect(new Set([220, 300, 320].map((w) => api.imageUrl(item, 'poster', w)))).toEqual(new Set(['/v1/items/i1/images/poster?v=1&w=320']))
    expect(new Set([163, 240, 320].map((w) => music.artUrl('abc123', w)))).toEqual(new Set(['/v1/music/art/abc123?w=320']))
    expect(serverWidth(5000)).toBe(3840)
  })
})
