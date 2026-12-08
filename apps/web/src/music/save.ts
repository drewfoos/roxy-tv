// Saving music as files ("Download" in a menu). The browser saves what an address sends
// as an attachment when it is sent there by a link that says so; the server names the
// file (a song by what it is, an album or a playlist as a ZIP: docs/api/music.md).

/**
 * Has the browser save what is at `address` (one of the music download addresses, on
 * this server). Nothing is read into the page: an album can be gigabytes.
 */
export function saveFile(address: string): void {
  const link = document.createElement('a')
  link.href = address
  // The server's own name for the file is used; the attribute says "save, do not open".
  link.download = ''
  link.rel = 'noopener'
  link.style.display = 'none'
  document.body.appendChild(link)
  link.click()
  link.remove()
}
