import { describe, expect, it } from 'vitest'
import { toCaptionsWsUrl, toHttpBaseUrl } from '../engine/daemonClient'
import {
  normalizeHealth,
  parseServerMessage,
} from '../types/holovoice'

describe('holovoice-daemon v1 protocol parser', () => {
  it('normalizes health response accepting both providers_ready and providers_available', () => {
    const h1 = normalizeHealth({
      ok: true,
      version: '0.1.0',
      provider: 'openai',
      running: true,
      sample_rate_hz: 16000,
      ws_path: '/ws/captions',
      sse_path: '/api/v1/events',
      speakers_count: 4,
      segments_count: 12,
      providers_ready: { demo: true, openai: true, doubao: false, local: true },
    })
    expect(h1.ok).toBe(true)
    expect(h1.provider).toBe('openai')
    expect(h1.providersReady).toEqual({
      demo: true,
      openai: true,
      doubao: false,
      local: true,
    })

    const h2 = normalizeHealth({
      ok: true,
      provider: 'doubao',
      providers_available: { demo: true, openai: false, doubao: true, local: false },
    })
    expect(h2.providersReady.doubao).toBe(true)
    expect(h2.providersReady.openai).toBe(false)
  })

  it('parses flat snake_case and nested camelCase WebSocket caption envelopes', () => {
    const partial = parseServerMessage(
      JSON.stringify({
        type: 'caption.partial',
        ts_ms: 1733199000000,
        segment: {
          id: 'seg-1',
          utterance_id: 'utt-1',
          speaker_id: 'alice',
          speaker_name: 'Alice',
          is_self: false,
          text: 'Testing partial stream',
          lang: 'en',
          is_final: false,
          confidence: 0.87,
          emotion: 'Focused',
          start_ms: 1733198999000,
          end_ms: 1733199000000,
        },
      }),
    )

    expect(partial?.type).toBe('caption.partial')
    if (partial?.type === 'caption.partial') {
      expect(partial.segment.speakerId).toBe('alice')
      expect(partial.segment.isFinal).toBe(false)
      expect(partial.segment.confidence).toBe(0.87)
    }

    const finalNested = parseServerMessage({
      type: 'caption.final',
      tsMs: 1733199002000,
      payload: {
        segment: {
          id: 'seg-2',
          utteranceId: 'utt-1',
          speakerId: 'me',
          speakerName: 'Me',
          isSelf: true,
          text: 'Confirmed final caption.',
          translation: '已确认最终字幕。',
          lang: 'en',
          targetLang: 'zh',
          isFinal: true,
          confidence: 0.98,
        },
      },
    })

    expect(finalNested?.type).toBe('caption.final')
    if (finalNested?.type === 'caption.final') {
      expect(finalNested.segment.isSelf).toBe(true)
      expect(finalNested.segment.isFinal).toBe(true)
      expect(finalNested.segment.translation).toBe('已确认最终字幕。')
    }
  })

  it('parses snapshot and speaker.updated events cleanly', () => {
    const snap = parseServerMessage({
      type: 'snapshot',
      provider: 'demo',
      speakers: [
        {
          id: 'mina',
          name: 'Mina',
          role: 'interlocutor',
          color_hex: '#F472B6',
          enrolled: true,
          confidence: 0.95,
          anchor: { azimuth_deg: 46, elevation_deg: 2, distance_m: 2.2, pinned: false },
          active: true,
        },
      ],
      segments: [],
    })
    expect(snap?.type).toBe('snapshot')
    if (snap?.type === 'snapshot') {
      expect(snap.speakers).toHaveLength(1)
      expect(snap.speakers[0].anchor.azimuthDeg).toBe(46)
      expect(snap.speakers[0].colorHex).toBe('#F472B6')
    }
  })

  it('converts daemon HTTP/WS URLs deterministically', () => {
    expect(toHttpBaseUrl('ws://127.0.0.1:9488/ws/captions')).toBe('http://127.0.0.1:9488')
    expect(toCaptionsWsUrl('http://127.0.0.1:9488')).toBe('ws://127.0.0.1:9488/ws/captions')
    expect(toCaptionsWsUrl('https://captions.example.test', '/ws/captions')).toBe(
      'wss://captions.example.test/ws/captions',
    )
  })
})
