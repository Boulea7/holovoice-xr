import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { App } from '../App'

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('HoloVoice XR WebSpatial App', () => {
  it('renders Spatial MR mode with visible interlocutors, docked Self pill, and off-FOV focus turn', () => {
    render(<App />)

    expect(screen.getByTestId('spatial-stage')).toBeInTheDocument()
    expect(screen.getByTestId('speaker-card-alice')).toBeInTheDocument()
    expect(screen.getByTestId('speaker-card-kenji')).toBeInTheDocument()
    expect(screen.getByTestId('self-caption-dock')).toBeInTheDocument()

    // Mina starts at +46deg (outside +-32deg FOV), so her off-FOV chip is shown
    const minaChip = screen.getByTestId('off-fov-chip-mina')
    expect(minaChip).toBeInTheDocument()

    // Clicking the off-FOV chip smoothly rotates head yaw to bring Mina into view
    fireEvent.click(minaChip)
    expect(screen.getByTestId('speaker-card-mina')).toBeInTheDocument()
    expect(screen.getByTestId('head-yaw-readout')).toHaveTextContent('+46°')

    // Zero autoFocus keyboard ambush anywhere in DOM
    expect(document.querySelector('[autofocus]')).toBeNull()
  })

  it('switches into Galgame Visual-Novel MR mode and opens/closes History Backlog', () => {
    render(<App />)

    fireEvent.click(screen.getByTestId('rail-mode-galgame'))
    expect(screen.getByTestId('galgame-stage')).toBeInTheDocument()
    expect(screen.getByTestId('galgame-dialogue-box')).toBeInTheDocument()
    expect(screen.getByTestId('galgame-emotion-pill')).toBeInTheDocument()

    fireEvent.click(screen.getByTestId('galgame-backlog-toggle'))
    expect(screen.getByTestId('galgame-backlog-panel')).toBeInTheDocument()

    fireEvent.click(screen.getByTestId('galgame-backlog-toggle'))
    expect(screen.queryByTestId('galgame-backlog-panel')).not.toBeInTheDocument()
  })

  it('operates Feishu Calm mode: search, Self/Others filter, 1-click speaker rename, and SRT/MD export', () => {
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
    fireEvent.click(screen.getByTestId('rail-mode-feishu'))

    expect(screen.getByTestId('feishu-stage')).toBeInTheDocument()
    expect(screen.getByTestId('feishu-transcript-drawer')).toBeInTheDocument()

    // Self-only filter
    fireEvent.click(screen.getByTestId('feishu-filter-self'))
    const list = screen.getByTestId('feishu-transcript-list')
    expect(list).toHaveTextContent('Me')
    expect(list).not.toHaveTextContent('Kenji')

    // Back to All and rename Alice -> Dr. Alice
    fireEvent.click(screen.getByTestId('feishu-filter-all'))
    fireEvent.click(screen.getByTestId('rename-speaker-alice'))
    const renameInput = screen.getByTestId('rename-speaker-input')
    fireEvent.change(renameInput, { target: { value: 'Dr. Alice' } })
    fireEvent.click(screen.getByTestId('rename-speaker-save'))
    expect(screen.getByTestId('feishu-transcript-list')).toHaveTextContent('Dr. Alice')

    // Exports trigger cleanly
    fireEvent.click(screen.getByTestId('export-srt-btn'))
    fireEvent.click(screen.getByTestId('export-md-btn'))
    expect(createUrlMock).toHaveBeenCalledTimes(2)
  })

  it('completes CE-011 Provider & Voiceprint modal lifecycle including 3s enroll cancel and save', async () => {
    render(<App />)

    fireEvent.click(screen.getByTestId('ornament-provider-btn'))
    expect(screen.getByTestId('provider-modal')).toBeInTheDocument()

    // Select Doubao Real-Time Voice
    fireEvent.click(screen.getByTestId('provider-option-doubao'))
    expect(screen.getByTestId('provider-option-doubao')).toHaveAttribute('aria-checked', 'true')

    // Start 3s voice enrollment and cancel cleanly
    fireEvent.click(screen.getByTestId('enroll-voice-btn'))
    expect(screen.getByTestId('cancel-enroll-btn')).toBeInTheDocument()
    fireEvent.click(screen.getByTestId('cancel-enroll-btn'))

    // Reset voiceprint clears enrolled state cleanly
    fireEvent.click(screen.getByTestId('reset-voiceprint-btn'))
    expect(screen.getByTestId('provider-modal')).toHaveTextContent('Not Enrolled')

    // Save & Apply closes modal cleanly
    fireEvent.click(screen.getByTestId('provider-modal-save'))
    expect(await screen.findByTestId('ornament-provider-btn')).toHaveTextContent('Doubao v3')
  })

  it('renders dedicated detached multi-window transcript scene for ?scene=transcript', () => {
    window.history.pushState({}, '', '/?scene=transcript')
    render(<App />)
    expect(screen.getByTestId('holovoice-detached-transcript')).toBeInTheDocument()
    expect(screen.getByTestId('feishu-transcript-drawer')).toBeInTheDocument()
    window.history.pushState({}, '', '/')
  })
})
