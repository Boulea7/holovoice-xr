import { describe, expect, it } from 'vitest'
import {
  computePcm16Rms,
  downsampleToPcm16,
  encodePcm16Base64,
  synthesizeVoiceFrame,
} from '../engine/audioCapture'
import {
  createInitialDemoSpeakers,
  createSeededDemoSegments,
} from '../engine/demoSimulator'
import {
  exportSegmentsToMarkdown,
  exportSegmentsToSrt,
  exportSegmentsToVtt,
  filterSegments,
  formatSrtTimestamp,
  groupConsecutiveSegments,
} from '../engine/exporters'
import {
  applyFaceObservationsToSpeakers,
  SpatialMlFaceBoxTracker,
} from '../engine/faceAnchorProvider'
import {
  FOV_HALF_ANGLE_DEG,
  projectSpeakerToStage,
  smoothAnchor,
  stagePointToAnchor,
} from '../engine/spatialMath'

describe('spatial projection, FaceBox EMA, audio PCM16, and transcript exporters', () => {
  it('flags off-FOV speakers at >= 32 degrees and brings them into FOV when head turns', () => {
    const speakers = createInitialDemoSpeakers(1_700_000_000_000)
    const alice = speakers.find((s) => s.id === 'alice')!
    const mina = speakers.find((s) => s.id === 'mina')!

    const aliceCenter = projectSpeakerToStage(alice.anchor, 0)
    expect(aliceCenter.visible).toBe(true)
    expect(aliceCenter.offFovDirection).toBeNull()

    const minaCenter = projectSpeakerToStage(mina.anchor, 0)
    expect(minaCenter.visible).toBe(false)
    expect(minaCenter.offFovDirection).toBe('right')
    expect(minaCenter.offFovAngleDeg).toBeGreaterThan(FOV_HALF_ANGLE_DEG)

    const minaTurned = projectSpeakerToStage(mina.anchor, 42)
    expect(minaTurned.visible).toBe(true)
    expect(minaTurned.offFovDirection).toBeNull()
  })

  it('converts dragged stage coordinates into pinned 3D anchors and respects pins under FaceBox EMA', () => {
    const speakers = createInitialDemoSpeakers(1_700_000_000_000)
    const alice = speakers.find((s) => s.id === 'alice')!
    const pinned = stagePointToAnchor(62, 34, 0, alice.anchor)
    expect(pinned.pinned).toBe(true)
    expect(pinned.azimuthDeg).toBeGreaterThan(0)

    const smoothed = smoothAnchor(alice.anchor, { ...alice.anchor, azimuthDeg: 10 }, 0.15)
    expect(smoothed.azimuthDeg).toBeGreaterThan(alice.anchor.azimuthDeg)
    expect(smoothed.azimuthDeg).toBeLessThan(10)

    const withPin = speakers.map((s) => (s.id === 'alice' ? { ...s, anchor: pinned } : s))
    const tracker = new SpatialMlFaceBoxTracker()
    const obs = tracker.observe(withPin, 4500)
    expect(obs.some((o) => o.speakerId === 'alice')).toBe(false)

    const updated = applyFaceObservationsToSpeakers(withPin, obs)
    expect(updated.find((s) => s.id === 'alice')?.anchor.azimuthDeg).toBe(pinned.azimuthDeg)
  })

  it('exports valid SRT, VTT, and speaker-grouped Markdown transcripts with filtering', () => {
    const speakers = createInitialDemoSpeakers(1_700_000_000_000)
    const segments = createSeededDemoSegments(speakers, 1_700_000_000_000)

    expect(formatSrtTimestamp(65_432)).toBe('00:01:05,432')

    const srt = exportSegmentsToSrt(segments, true)
    expect(srt).toContain('00:00:00,000 -->')
    expect(srt).toContain('[Alice]')
    expect(srt).toContain('35 厘米')

    const vtt = exportSegmentsToVtt(segments, false)
    expect(vtt.startsWith('WEBVTT')).toBe(true)
    expect(vtt).toContain('<v Kenji>')

    const md = exportSegmentsToMarkdown(segments, speakers, true)
    expect(md).toContain('# HoloVoice XR')
    expect(md).toContain('## Participants')
    expect(md).toContain('### Me (Self)')

    const onlySelf = filterSegments(segments, { query: '', scope: 'self', speakerId: null })
    expect(onlySelf.every((s) => s.isSelf)).toBe(true)

    const onlyOthers = filterSegments(segments, { query: '', scope: 'others', speakerId: null })
    expect(onlyOthers.every((s) => !s.isSelf)).toBe(true)

    const searchKenji = filterSegments(segments, { query: 'CAM++', scope: 'all', speakerId: null })
    expect(searchKenji).toHaveLength(1)
    expect(searchKenji[0].speakerId).toBe('kenji')

    const grouped = groupConsecutiveSegments([segments[0], { ...segments[0], id: 'dup-2' }, segments[1]])
    expect(grouped).toHaveLength(2)
    expect(grouped[0].segments).toHaveLength(2)
  })

  it('downsamples float audio to 16kHz PCM16, computes RMS, and base64-encodes frames', () => {
    const float48k = new Float32Array(4800)
    for (let i = 0; i < float48k.length; i += 1) {
      float48k[i] = Math.sin((2 * Math.PI * 440 * i) / 48000) * 0.5
    }
    const pcm16 = downsampleToPcm16(float48k, 48000, 16000)
    expect(pcm16.length).toBe(1600)
    expect(computePcm16Rms(pcm16)).toBeGreaterThan(0.2)

    const synth = synthesizeVoiceFrame(320, 0, 16000)
    const b64 = encodePcm16Base64(synth)
    expect(b64.length).toBeGreaterThan(100)
  })
})
