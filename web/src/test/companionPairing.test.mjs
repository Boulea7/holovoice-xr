// @vitest-environment node
import { readFileSync } from 'node:fs'
import { JSDOM } from 'jsdom'
import { afterEach, describe, expect, it, vi } from 'vitest'

const source = readFileSync(new URL('../../../engine/internal/api/companion_page.go', import.meta.url), 'utf8')
const html = source.slice(source.indexOf('<!doctype html>'), source.lastIndexOf('</html>') + '</html>'.length)
let page

function openLink(code, savedSession) {
  const sockets = []
  const claim = vi.fn()
  page = new JSDOM(html, {
    url: 'https://headset.test/companion?code=' + encodeURIComponent(code) + '&name=Guest',
    runScripts: 'dangerously',
    beforeParse(window) {
      if (savedSession) window.sessionStorage.setItem('hv_companion_token', savedSession)
      window.fetch = claim
      window.WebSocket = class {
        static OPEN = 1
        readyState = 1
        constructor(url) {
          this.url = new URL(url)
          sockets.push(this)
        }
      }
    },
  })
  return { window: page.window, sockets, claim }
}

afterEach(() => page?.window.close())

describe('phone companion pairing links', () => {
  it.each(['123', 'bad', ''])('restores an existing session for malformed code %j', (code) => {
    const { window, sockets, claim } = openLink(code, 'saved-session')
    expect(window.location.search).toBe('?name=Guest')
    expect(claim).not.toHaveBeenCalled()
    expect(sockets).toHaveLength(1)
    const [socket] = sockets
    expect(socket.url.pathname).toBe('/ws/companion')
    expect(socket.url.searchParams.get('token')).toBe('saved-session')
    socket.onopen()
    expect(window.document.getElementById('changeBtn').hidden).toBe(false)
    socket.onmessage({ data: JSON.stringify({ type: 'snapshot', segments: [{ id: 'sample', text: 'Test caption' }] }) })
    expect(window.document.querySelector('.seg-text').textContent).toBe('Test caption')
  })

  it('leaves the pairing form available when no session exists', () => {
    const { window, sockets, claim } = openLink('123')
    expect(claim).not.toHaveBeenCalled()
    expect(sockets).toHaveLength(0)
    expect(window.document.getElementById('pairForm').hidden).toBe(false)
    expect(window.document.getElementById('pairCode').value).toBe('123')
    expect(window.document.getElementById('pairHint').textContent).toBe('Enter a six-digit pairing code.')
  })
})
