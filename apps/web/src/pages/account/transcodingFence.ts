import type { FenceState } from '../../api/admin'

/** What the admin is told about the fence around ffmpeg: a line, and whether it is bad news. */
export interface FenceLine {
  bad: boolean
  text: string
}

/**
 * The fence keeps ffmpeg (which reads every file of the library) to the media folders
 * and the server's cache. An admin must not have to guess whether it is there: a server
 * that runs without one says so here, and so does one whose GPU works only outside it.
 * Nothing for a server that reports no fence at all (an older one).
 */
export function fenceLines(fence: FenceState | undefined, labelOf: (encoder: string) => string): FenceLine[] {
  if (!fence) return []
  const lines: FenceLine[] = []
  if (fence.up) {
    lines.push({
      bad: false,
      text:
        'ffmpeg is fenced in: it reads the media folders and writes its own cache, and has nothing else of the server\u2019s within reach.' +
        (fence.syscalls ? '' : ' On this kind of machine the fence is for files only.'),
    })
  } else if (fence.policy === 'off') {
    lines.push({ bad: true, text: 'ffmpeg is not fenced in: the fence is switched off (ROXY_FFMPEG_FENCE=off). It can read whatever the server can.' })
  } else {
    lines.push({ bad: true, text: 'ffmpeg is NOT fenced in' + (fence.why ? ': ' + fence.why : '') + '. It can read whatever the server can.' })
  }
  const blocked = fence.blocksHardware ?? []
  if (blocked.length) {
    lines.push({
      bad: true,
      text:
        blocked.map(labelOf).join(', ') +
        (blocked.length === 1 ? ' works on this server, but not' : ' work on this server, but not') +
        ' inside the fence around ffmpeg, so video is converted on the CPU. Please report it. ROXY_FFMPEG_FENCE=off brings the GPU back, without the fence.',
    })
  }
  return lines
}

/** Why an encoder cannot be picked: it is not there, or the fence keeps it out. */
export function unavailableHint(id: string, fence: FenceState | undefined): string {
  return fence?.blocksHardware?.includes(id) ? 'Works, but not inside the fence around ffmpeg' : 'Not found on this server'
}
