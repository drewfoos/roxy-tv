import { describe, expect, it } from 'vitest'
import type { FenceState } from '../../api/admin'
import { fenceLines, unavailableHint } from './transcodingFence'

const label = (id: string) => ({ vaapi: 'VAAPI (Intel / AMD)', nvenc: 'NVENC (NVIDIA)' })[id] ?? id
const fence = (over: Partial<FenceState>): FenceState => ({ policy: 'require', up: true, landlock: 6, syscalls: true, blocksHardware: [], ...over })

describe('what the admin is told about the fence around ffmpeg', () => {
  it('says that it is up, in one line that is no bad news', () => {
    const lines = fenceLines(fence({}), label)
    expect(lines).toHaveLength(1)
    expect(lines[0].bad).toBe(false)
    expect(lines[0].text).toContain('ffmpeg is fenced in')
    expect(lines[0].text).not.toContain('files only')
  })

  it('says so when the fence is for files only', () => {
    expect(fenceLines(fence({ syscalls: false }), label)[0].text).toContain('files only')
  })

  it('never leaves a server without a fence looking like one that has it', () => {
    const down = fenceLines(fence({ policy: 'auto', up: false, why: 'this system has no Landlock' }), label)
    expect(down).toHaveLength(1)
    expect(down[0].bad).toBe(true)
    expect(down[0].text).toContain('NOT fenced in: this system has no Landlock')
    const off = fenceLines(fence({ policy: 'off', up: false }), label)
    expect(off[0].bad).toBe(true)
    expect(off[0].text).toContain('switched off')
  })

  it('names a GPU that works only outside the fence, and how to get it back', () => {
    const lines = fenceLines(fence({ blocksHardware: ['vaapi'] }), label)
    expect(lines).toHaveLength(2)
    expect(lines[1].bad).toBe(true)
    expect(lines[1].text).toContain('VAAPI (Intel / AMD) works on this server, but not inside the fence')
    expect(lines[1].text).toContain('ROXY_FFMPEG_FENCE=off')
    expect(fenceLines(fence({ blocksHardware: ['vaapi', 'nvenc'] }), label)[1].text).toContain('VAAPI (Intel / AMD), NVENC (NVIDIA) work on this server')
    expect(unavailableHint('vaapi', fence({ blocksHardware: ['vaapi'] }))).toBe('Works, but not inside the fence around ffmpeg')
    expect(unavailableHint('qsv', fence({ blocksHardware: ['vaapi'] }))).toBe('Not found on this server')
  })

  it('says nothing for a server that reports no fence', () => {
    expect(fenceLines(undefined, label)).toEqual([])
    expect(unavailableHint('vaapi', undefined)).toBe('Not found on this server')
  })
})
