import { useEffect, useState } from 'react'

/**
 * Keeps something that was closed on the page while it goes: [drawn, going]. What is
 * opened again meanwhile stays.
 */
export function usePresent(open: boolean, ms = 200): [boolean, boolean] {
  const [drawn, setDrawn] = useState(open)
  useEffect(() => {
    if (open) {
      setDrawn(true)
      return
    }
    const t = setTimeout(() => setDrawn(false), ms)
    return () => clearTimeout(t)
  }, [open, ms])
  return [open || drawn, !open && drawn]
}
