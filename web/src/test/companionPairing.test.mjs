// @vitest-environment node
import { readFileSync } from 'node:fs'
import { JSDOM } from 'jsdom'
import { afterEach, describe, expect, it, vi } from 'vitest'

const source = readFileSync(new URL('../../../engine/internal/api/companion_page.go', import.meta.url), 'utf8')
const html = source.slice(source.indexOf('<!doctype html>'), source.lastIndexOf('</html>') + '</html>'.length)
let page

function openLink(code, savedSession, { trusted = '', savedName = '', urlName = 'Guest', secure = true, claimReply } = {}) {
  const sockets = []
  const claim = vi.fn()
  if (claimReply) claim.mockResolvedValue(claimReply)
  const link = new URL('https://headset.test/companion')
  if (code !== null) link.searchParams.set('code', code)
  if (urlName) link.searchParams.set('name', urlName)
  page = new JSDOM(html, {
    url: link.href,
    runScripts: 'dangerously',
    beforeParse(window) {
      Object.defineProperty(window, 'isSecureContext', { value: secure })
      if (trusted) window.localStorage.setItem('hv_companion_trusted_token', trusted)
      if (savedName) window.localStorage.setItem('hv_companion_trusted_name', savedName)
      if (savedSession) window.sessionStorage.setItem('hv_companion_token', savedSession)
      window.fetch = claim
      window.WebSocket = class {
        static OPEN = 1
        static CLOSING = 2
        readyState = 1
        close() { this.readyState = 3 }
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
  it('waits without contacting the engine until a new phone pairs', () => {
    const { window, claim, sockets } = openLink(null)
    expect(sockets).toHaveLength(0)
    expect(claim).not.toHaveBeenCalled()
    expect(window.document.querySelector('#remember').checked).toBe(false)
    expect(window.document.querySelector('#micBtn').disabled).toBe(true)
  })

  it('recovers the existing pairing when reopening a consumed QR', async () => {
    const refused = { ok: false, status: 401, json: async () => ({ error: 'expired' }) }
    const { window, claim, sockets } = openLink('123456', 'previous-session', { claimReply: refused })
    await vi.waitFor(() => expect(sockets).toHaveLength(1))
    expect(claim).toHaveBeenCalledTimes(1)
    sockets[0].onopen()
    expect(window.location.search).toBe('?name=Guest')
    expect(window.document.querySelector('#statusPill').textContent).toBe('Paired')
    expect(window.document.querySelector('#pairHint').textContent).toContain('previous connection')
    expect(window.document.querySelector('#micBtn').getAttribute('aria-pressed')).toBe('false')
  })

  it('restores a pairing completed while the phone page is in the back-forward cache', async () => {
    const accepted = { ok: true, status: 200, json: async () => ({ bearer_token: 'paired-in-background' }) }
    const { window, sockets } = openLink('123456', '', { claimReply: accepted })
    window.dispatchEvent(new window.Event('pagehide'))
    await vi.waitFor(() => expect(window.sessionStorage.getItem('hv_companion_token')).toBe('paired-in-background'))
    expect(sockets).toHaveLength(0)
    window.dispatchEvent(new window.PageTransitionEvent('pageshow', { persisted: true }))
    expect(sockets).toHaveLength(1)
    sockets[0].onopen()
    expect(window.document.querySelector('#statusPill').textContent).toBe('Paired')
    expect(window.document.querySelector('#micBtn').getAttribute('aria-pressed')).toBe('false')
  })

  it('can explicitly reconnect the old pairing after losing the socket while changing devices', () => {
    const { window, sockets } = openLink(null, 'previous-session')
    const getUserMedia = vi.fn()
    Object.defineProperty(window.navigator, 'mediaDevices', { value: { getUserMedia } })
    sockets[0].onopen()
    window.document.querySelector('#changeBtn').click()
    sockets[0].close()
    sockets[0].onclose()
    expect(window.document.querySelector('#retryBtn').hidden).toBe(false)
    window.document.querySelector('#retryBtn').click()
    expect(sockets).toHaveLength(2)
    sockets[1].onopen()
    expect(window.document.querySelector('#pairForm').hidden).toBe(true)
    expect(window.document.querySelector('#micBtn').getAttribute('aria-pressed')).toBe('false')
    expect(getUserMedia).not.toHaveBeenCalled()
  })

  it('restores only opted-in trusted phones and forgets the persistent pairing on request', () => {
    const { window, sockets } = openLink(null, '', { trusted: 'trusted-device', savedName: '海风', urlName: '' })
    expect(sockets).toHaveLength(1)
    expect(sockets[0].url.searchParams.get('speaker_name')).toBe('海风')
    expect(window.document.querySelector('#remember').checked).toBe(true)
    window.document.querySelector('#remember').click()
    expect(window.localStorage.getItem('hv_companion_trusted_token')).toBeNull()
    expect(window.localStorage.getItem('hv_companion_trusted_name')).toBeNull()
    expect(window.sessionStorage.getItem('hv_companion_token')).toBe('trusted-device')
  })

  it('keeps saved credentials out of insecure phone connections', () => {
    const { window, sockets } = openLink(null, '', { trusted: 'trusted-device', secure: false })
    expect(sockets).toHaveLength(0)
    expect(window.document.querySelector('#rememberRow').hidden).toBe(true)
  })

  it('replaces stale captions on an empty snapshot and only exports final cues', async () => {
    const { window, sockets, claim } = openLink(null, 'previous-session')
    const [ws] = sockets
    const send = data => ws.onmessage({ data: JSON.stringify(data) })
    const doc = window.document
    ws.onopen()
    send({ type: 'caption.partial', segment: { id: 'a', text: '海风', is_final: false } })
    expect(doc.querySelector('#exportRow').hidden).toBe(true)
    send({ type: 'caption.final', segment: { id: 'a', text: '海风微凉。', is_final: true } })
    expect(doc.querySelector('#exportRow').hidden).toBe(false)
    const downloading = vi.spyOn(window.HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    window.URL.createObjectURL = vi.fn(() => 'blob:local-caption-test')
    window.URL.revokeObjectURL = vi.fn()
    claim.mockResolvedValue({ ok: true, blob: async () => new window.Blob(['WEBVTT']) })
    doc.querySelector('#exportFormat').value = 'vtt'
    doc.querySelector('#exportBtn').click()
    await vi.waitFor(() => expect(downloading).toHaveBeenCalledTimes(1))
    expect(claim).toHaveBeenCalledWith('/api/v1/transcript?format=vtt&finals_only=true', {
      headers: { Authorization: 'Bearer previous-session' }, cache: 'no-store',
    })
    send({ type: 'snapshot' })
    expect(doc.querySelector('#captions').childElementCount).toBe(0)
    expect(doc.querySelector('#emptyCaption').hidden).toBe(false)
    expect(doc.querySelector('#exportRow').hidden).toBe(true)
  })
})
