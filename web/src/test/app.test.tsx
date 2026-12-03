import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { App } from '../App'

class MockWebSocket {
  static instances: MockWebSocket[] = []
  static readonly OPEN = 1
  readyState = MockWebSocket.OPEN
  binaryType = 'arraybuffer'
  onopen: (() => void) | null = null
  onmessage: ((evt: { data: string }) => void) | null = null
  onerror: (() => void) | null = null
  onclose: (() => void) | null = null
  sent: string[] = []

  constructor(public readonly url: string) {
    MockWebSocket.instances.push(this)
    setTimeout(() => this.onopen?.(), 0)
  }

  send(data: string) {
    this.sent.push(data)
  }

  close() {
    this.readyState = 3
  }

  emitServerJson(payload: Record<string, unknown>) {
    this.onmessage?.({ data: JSON.stringify(payload) })
  }
}

afterEach(() => {
  cleanup()
  MockWebSocket.instances = []
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('HoloVoice XR WebSpatial Production App', () => {
  it('shows truthful Simplified Chinese setup guide when :9488 daemon is offline (zero Alice/Kenji/Mina demo)', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('ECONNREFUSED')))

    render(<App />)

    expect(screen.getByTestId('spatial-stage')).toBeInTheDocument()
    expect(await screen.findByTestId('daemon-setup-guide')).toBeInTheDocument()
    expect(screen.getByTestId('daemon-setup-guide')).toHaveTextContent('连接 HoloVoice 实时语音引擎')
    expect(screen.getByTestId('compute-tier-pill')).toHaveTextContent('Mac 算力')

    // Zero fake demo personas
    expect(document.body.textContent).not.toContain('Alice')
    expect(document.body.textContent).not.toContain('Kenji')
    expect(document.body.textContent).not.toContain('Mina')

    // Switch to English cleanly
    fireEvent.click(screen.getByTestId('ornament-lang-btn'))
    expect(screen.getByTestId('daemon-setup-guide')).toHaveTextContent(
      'Connect to HoloVoice Live Speech Engine',
    )

    // Zero autoFocus keyboard ambush anywhere in DOM
    expect(document.querySelector('[autofocus]')).toBeNull()
  })

  it('connects to live daemon, ingests bilingual captions, supports 1-click inline rename, radial seat map, and SRT/VTT/MD export', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue({
        ok: true,
        json: async () => ({
          ok: true,
          version: '0.2.0',
          provider: 'local',
          running: true,
          ws_path: '/ws/captions',
          providers_ready: { local: true, openai: false, doubao: false, deepgram: false },
        }),
      }),
    )
    vi.stubGlobal('WebSocket', MockWebSocket)

    const createUrlMock = vi.fn().mockReturnValue('blob:holovoice-test')
    const revokeUrlMock = vi.fn()
    Object.defineProperty(URL, 'createObjectURL', {
      configurable: true,
      writable: true,
      value: createUrlMock,
    })
    Object.defineProperty(URL, 'revokeObjectURL', {
      configurable: true,
      writable: true,
      value: revokeUrlMock,
    })
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined)

    render(<App />)

    await waitFor(() => expect(MockWebSocket.instances.length).toBeGreaterThan(0))
    const ws = MockWebSocket.instances[0]

    // Emit real bilingual caption from dynamically discovered Speaker 1 & off-FoV Speaker 2
    ws.emitServerJson({
      type: 'caption.final',
      segment: {
        id: 'seg-101',
        utterance_id: 'utt-101',
        speaker_id: 'spk_1',
        speaker_name: '说话人 1',
        is_self: false,
        text: 'Can you see the bilingual subtitle anchored cleanly below me?',
        translation: '你能看到稳稳锚定在我胸口前方的双语字幕吗？',
        lang: 'en',
        target_lang: 'zh',
        is_final: true,
        confidence: 0.96,
        start_ms: 1_700_000_000_000,
        end_ms: 1_700_000_002_400,
        anchor: { azimuth_deg: -14, elevation_deg: -4, distance_m: 1.7, pinned: false },
      },
    })

    ws.emitServerJson({
      type: 'caption.final',
      segment: {
        id: 'seg-102',
        utterance_id: 'utt-102',
        speaker_id: 'spk_2',
        speaker_name: '说话人 2',
        is_self: false,
        text: 'I am sitting on your right side.',
        translation: '我坐在你右侧。',
        lang: 'en',
        target_lang: 'zh',
        is_final: true,
        confidence: 0.94,
        start_ms: 1_700_000_003_000,
        end_ms: 1_700_000_005_000,
        anchor: { azimuth_deg: 46, elevation_deg: -4, distance_m: 1.8, pinned: false },
      },
    })

    const card1 = await screen.findByTestId('speaker-card-spk_1')
    expect(card1).toHaveTextContent('Can you see the bilingual subtitle anchored cleanly below me?')
    expect(card1).toHaveTextContent('你能看到稳稳锚定在我胸口前方的双语字幕吗？')

    // Off-FoV directional chevron appears for +46° speaker
    expect(screen.getByTestId('off-fov-chip-spk_2')).toBeInTheDocument()

    // 1-click inline Rename ("记住声音 = 张三") directly on Spatial MR card
    fireEvent.click(screen.getByTestId('inline-rename-spk_1'))
    fireEvent.change(screen.getByTestId('inline-rename-input-spk_1'), { target: { value: '张三' } })
    fireEvent.click(screen.getByTestId('inline-rename-save-spk_1'))
    expect(screen.getByTestId('speaker-card-spk_1')).toHaveTextContent('张三')

    // Radial Seat Map (10 / 12 / 2 o'clock)
    fireEvent.click(screen.getByTestId('anchor-mode-radial_seat'))
    expect(screen.getByTestId('radial-seat-panel')).toBeInTheDocument()
    fireEvent.click(screen.getByTestId('radial-seat-10'))

    // Galgame Dialogue view & Backlog
    fireEvent.click(screen.getByTestId('rail-mode-galgame'))
    expect(screen.getByTestId('galgame-dialogue-box')).toBeInTheDocument()
    fireEvent.click(screen.getByTestId('galgame-backlog-toggle'))
    expect(screen.getByTestId('galgame-backlog-panel')).toBeInTheDocument()

    // Feishu Transcript view + SRT / VTT / MD exports
    fireEvent.click(screen.getByTestId('rail-mode-feishu'))
    expect(screen.getByTestId('feishu-transcript-list')).toHaveTextContent('张三')
    fireEvent.click(screen.getByTestId('export-srt-btn'))
    fireEvent.click(screen.getByTestId('export-vtt-btn'))
    fireEvent.click(screen.getByTestId('export-md-btn'))
    expect(createUrlMock).toHaveBeenCalledTimes(3)
  })

  it('opens Engine & Voiceprint modal with zero demo option and saves real provider config', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('offline')))

    render(<App />)

    fireEvent.click(screen.getByTestId('ornament-provider-btn'))
    const modal = screen.getByTestId('provider-modal')
    expect(modal).toBeInTheDocument()
    expect(screen.queryByTestId('provider-option-demo')).not.toBeInTheDocument()

    fireEvent.click(screen.getByTestId('provider-option-doubao'))
    expect(screen.getByTestId('provider-option-doubao')).toHaveAttribute('aria-checked', 'true')

    fireEvent.click(screen.getByTestId('provider-modal-save'))
    expect(await screen.findByTestId('ornament-provider-btn')).toHaveTextContent('豆包 v3')
  })

  it('renders dedicated detached multi-window transcript scene for ?scene=transcript', () => {
    window.history.pushState({}, '', '/?scene=transcript')
    render(<App />)
    expect(screen.getByTestId('holovoice-detached-transcript')).toBeInTheDocument()
    expect(screen.getByTestId('feishu-transcript-drawer')).toBeInTheDocument()
    window.history.pushState({}, '', '/')
  })
})
