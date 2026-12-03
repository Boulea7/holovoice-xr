import { describe, expect, it } from 'vitest'
import {
  computePcm16Rms,
  downsampleToPcm16,
  encodePcm16Base64,
  MicrophoneUnavailableError,
  startAudioWorkletCapture,
} from '../engine/audioCapture'
import {
  exportSegmentsToMarkdown,
  exportSegmentsToSrt,
  exportSegmentsToVtt,
  filterSegments,
  formatSrtTimestamp,
  groupConsecutiveSegments,
} from '../engine/exporters'
import {
  CraniumSpatialAnchorSolver,
  LipMotionVadCorrelator,
} from '../engine/faceAnchorProvider'
import {
  FOV_HALF_ANGLE_DEG,
  OneEuroFilter3D,
  projectSpeakerToStage,
  RADIAL_SEAT_PRESETS,
  radialSeatToAnchor,
  stagePointToAnchor,
} from '../engine/spatialMath'
import type { CaptionSegment, Speaker } from '../types/holovoice'

describe('spatial kinematics, One-Euro + 2cm deadzone, lip-VAD correlation, real audio, and exports', () => {
  const sampleSpeakers: Speaker[] = [
    {
      id: 'me',
      name: '我',
      role: 'self',
      colorHex: '#38BDF8',
      enrolled: true,
      confidence: 0.97,
      anchor: { azimuthDeg: 0, elevationDeg: -18, distanceM: 1.25, pinned: true, x: 0, y: -0.36, z: -1.19 },
      active: false,
      lastSpokeMs: 1_700_000_000_000,
    },
    {
      id: 'spk_1',
      name: '张三',
      role: 'interlocutor',
      colorHex: '#A78BFA',
      enrolled: false,
      confidence: 0.95,
      anchor: radialSeatToAnchor(RADIAL_SEAT_PRESETS[1]), // 10 o'clock (-26 deg)
      active: true,
      lastSpokeMs: 1_700_000_001_000,
    },
    {
      id: 'spk_2',
      name: '李四',
      role: 'interlocutor',
      colorHex: '#34D399',
      enrolled: false,
      confidence: 0.92,
      anchor: radialSeatToAnchor(RADIAL_SEAT_PRESETS[4]), // 3 o'clock (+56 deg, off-FOV)
      active: false,
      lastSpokeMs: 1_700_000_002_000,
    },
  ]

  const sampleSegments: CaptionSegment[] = [
    {
      id: 'seg-1',
      utteranceId: 'utt-1',
      speakerId: 'spk_1',
      speakerName: '张三',
      isSelf: false,
      text: 'Let us verify on-device ARM64 ASR latency.',
      translation: '我们验证一下端侧 ARM64 识别延迟。',
      lang: 'en',
      targetLang: 'zh',
      isFinal: true,
      confidence: 0.96,
      startMs: 1_700_000_000_000,
      endMs: 1_700_000_002_500,
    },
    {
      id: 'seg-2',
      utteranceId: 'utt-2',
      speakerId: 'me',
      speakerName: '我',
      isSelf: true,
      text: 'Confirmed, offline CAM++ speaker lock is stable.',
      translation: '已确认，离线 CAM++ 声纹锁定非常稳定。',
      lang: 'en',
      targetLang: 'zh',
      isFinal: true,
      confidence: 0.98,
      startMs: 1_700_000_003_000,
      endMs: 1_700_000_005_400,
    },
  ]

  it('flags off-FOV speakers at >= 32 degrees and brings them into FOV when head turns', () => {
    const s1 = projectSpeakerToStage(sampleSpeakers[1].anchor, 0)
    expect(s1.visible).toBe(true)
    expect(s1.offFovDirection).toBeNull()

    const s2Center = projectSpeakerToStage(sampleSpeakers[2].anchor, 0)
    expect(s2Center.visible).toBe(false)
    expect(s2Center.offFovDirection).toBe('right')
    expect(s2Center.offFovAngleDeg).toBeGreaterThan(FOV_HALF_ANGLE_DEG)

    const s2Turned = projectSpeakerToStage(sampleSpeakers[2].anchor, 44)
    expect(s2Turned.visible).toBe(true)
  })

  it('enforces 2cm deadzone and One-Euro smoothing without fabricating sine-wave drift', () => {
    const filter = new OneEuroFilter3D(0.02)
    const p0 = filter.filter({ x: 0.0, y: -0.32, z: -1.65 }, 1000)
    // 1cm jitter (< 2cm deadzone) stays completely locked
    const jitter = filter.filter({ x: 0.01, y: -0.32, z: -1.65 }, 1033)
    expect(jitter).toEqual(p0)

    // Real 30cm movement smoothly tracks toward target
    const moved = filter.filter({ x: 0.3, y: -0.32, z: -1.65 }, 1066)
    expect(moved.x).toBeGreaterThan(0.01)
    expect(moved.x).toBeLessThan(0.3)

    // Cranium solver preserves pinned speakers verbatim
    const solver = new CraniumSpatialAnchorSolver()
    const pinned = stagePointToAnchor(62, 34, 0, sampleSpeakers[1].anchor)
    expect(pinned.pinned).toBe(true)
    const updated = solver.applyRealObservations(
      [{ ...sampleSpeakers[1], anchor: pinned }],
      new Map([
        [
          'spk_1',
          {
            faceTrackId: 'face-1',
            craniumNormX: 0.25,
            craniumNormY: 0.42,
            craniumWidthNorm: 0.14,
            jawOpenEnergy: 0.8,
            confidence: 0.96,
            captureTimestampMs: 2000,
          },
        ],
      ]),
      0,
    )
    expect(updated[0].anchor.azimuthDeg).toBe(pinned.azimuthDeg)
  })

  it('correlates lip-motion jawOpen energy with speaker VAD to lock SpeakerID <-> FaceTrackID', () => {
    const correlator = new LipMotionVadCorrelator()
    const pattern = [0.1, 0.85, 0.9, 0.2, 0.75, 0.88]
    const silent = [0.05, 0.04, 0.06, 0.03, 0.05, 0.04]
    pattern.forEach((v, i) => {
      const ts = 10_000 + i * 100
      correlator.recordVad('spk_1', v, ts)
      correlator.recordJawOpen('face-active', v, ts + 20)
      correlator.recordJawOpen('face-silent', silent[i], ts + 20)
    })

    expect(correlator.resolveFaceTrackForSpeaker('spk_1', 10_700)).toBe('face-active')
  })

  it('exports valid SRT, VTT, and speaker-grouped Markdown transcripts with filtering', () => {
    expect(formatSrtTimestamp(65_432)).toBe('00:01:05,432')

    const srt = exportSegmentsToSrt(sampleSegments, true)
    expect(srt).toContain('00:00:00,000 -->')
    expect(srt).toContain('[张三]')
    expect(srt).toContain('端侧 ARM64')

    const vtt = exportSegmentsToVtt(sampleSegments, false)
    expect(vtt.startsWith('WEBVTT')).toBe(true)
    expect(vtt).toContain('<v 张三>')

    const md = exportSegmentsToMarkdown(sampleSegments, sampleSpeakers, true)
    expect(md).toContain('# HoloVoice XR')
    expect(md).toContain('### 我 (Self)')

    const onlySelf = filterSegments(sampleSegments, { query: '', scope: 'self', speakerId: null })
    expect(onlySelf).toHaveLength(1)
    expect(onlySelf[0].isSelf).toBe(true)

    const grouped = groupConsecutiveSegments([
      sampleSegments[0],
      { ...sampleSegments[0], id: 'seg-1b' },
      sampleSegments[1],
    ])
    expect(grouped).toHaveLength(2)
    expect(grouped[0].segments).toHaveLength(2)
  })

  it('downsamples float audio to 16kHz PCM16 and throws honestly when real microphone API is unavailable', async () => {
    const float48k = new Float32Array(4800)
    for (let i = 0; i < float48k.length; i += 1) {
      float48k[i] = Math.sin((2 * Math.PI * 440 * i) / 48000) * 0.5
    }
    const pcm16 = downsampleToPcm16(float48k, 48000, 16000)
    expect(pcm16.length).toBe(1600)
    expect(computePcm16Rms(pcm16)).toBeGreaterThan(0.2)
    expect(encodePcm16Base64(pcm16).length).toBeGreaterThan(100)

    await expect(
      startAudioWorkletCapture({
        onChunk: () => undefined,
      }),
    ).rejects.toBeInstanceOf(MicrophoneUnavailableError)
  })
})
