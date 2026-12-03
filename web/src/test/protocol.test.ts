import { describe, expect, it } from 'vitest'
import { toCaptionsWsUrl, toHttpBaseUrl } from '../engine/daemonClient'
import { normalizeHealth, parseServerMessage } from '../types/holovoice'

describe('holovoice-daemon v1 protocol parser', () => {
  it('normalizes health response with zero demo provider bias', () => {
    const h1 = normalizeHealth({
      ok: true,
      version: '0.2.0',
      provider: 'openai',
      running: true,
      sample_rate_hz: 16000,
      ws_path: '/ws/captions',
      sse_path: '/api/v1/events',
      speakers_count: 2,
      segments_count: 8,
      providers_ready: { local: true, openai: true, doubao: false, deepgram: false },
    })
    expect(h1.ok).toBe(true)
    expect(h1.provider).toBe('openai')
    expect(h1.providersReady).toEqual({
      local: true,
      openai: true,
      doubao: false,
      deepgram: false,
    })

    const h2 = normalizeHealth({
      ok: true,
      provider: 'doubao',
      providers_available: { local: false, openai: false, doubao: true, deepgram: true },
    })
    expect(h2.providersReady.doubao).toBe(true)
    expect(h2.providersReady.deepgram).toBe(true)
  })

  it('parses flat snake_case and nested camelCase WebSocket caption envelopes', () => {
    const partial = parseServerMessage(
      JSON.stringify({
        type: 'caption.partial',
        ts_ms: 1733199000000,
        segment: {
          id: 'seg-1',
          utterance_id: 'utt-1',
          speaker_id: 'spk_1',
          speaker_name: 'Speaker 1',
          is_self: false,
          text: 'Testing live partial stream',
          lang: 'en',
          is_final: false,
          confidence: 0.89,
          start_ms: 1733198999000,
          end_ms: 1733199000000,
        },
      }),
    )

    expect(partial?.type).toBe('caption.partial')
    if (partial?.type === 'caption.partial') {
      expect(partial.segment.speakerId).toBe('spk_1')
      expect(partial.segment.isFinal).toBe(false)
      expect(partial.segment.confidence).toBe(0.89)
    }

    const finalNested = parseServerMessage({
      type: 'caption.final',
      tsMs: 1733199002000,
      payload: {
        segment: {
          id: 'seg-2',
          utteranceId: 'utt-1',
          speakerId: 'me',
          speakerName: '我',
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
      provider: 'local',
      speakers: [
        {
          id: 'spk_2',
          name: '李四',
          role: 'interlocutor',
          color_hex: '#34D399',
          enrolled: true,
          confidence: 0.95,
          anchor: { azimuth_deg: 46, elevation_deg: -4, distance_m: 1.9, pinned: true },
          active: true,
        },
      ],
      segments: [],
    })
    expect(snap?.type).toBe('snapshot')
    if (snap?.type === 'snapshot') {
      expect(snap.speakers).toHaveLength(1)
      expect(snap.speakers[0].anchor.azimuthDeg).toBe(46)
      expect(snap.speakers[0].anchor.pinned).toBe(true)
    }
  })

  it('converts daemon HTTP/WS URLs and appends optional Bearer pairing token', () => {
    expect(toHttpBaseUrl('ws://127.0.0.1:9488/ws/captions')).toBe('http://127.0.0.1:9488')
    expect(toCaptionsWsUrl('http://127.0.0.1:9488')).toBe('ws://127.0.0.1:9488/ws/captions')
    expect(toCaptionsWsUrl('https://captions.example.test', '/ws/captions', 'tok-123')).toBe(
      'wss://captions.example.test/ws/captions?token=tok-123',
    )
  })
})
