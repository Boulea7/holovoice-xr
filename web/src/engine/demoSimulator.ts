import {
  CANONICAL_SPEAKER_COLORS,
  type CaptionSegment,
  type Speaker,
} from '../types/holovoice'
import { sphericalToCartesian } from './spatialMath'

export interface DemoTurnSpec {
  speakerId: string
  lang: string
  targetLang: string
  emotion: string
  confidence: number
  partials: string[]
  finalText: string
  translation: string
}

function makeAnchor(azimuthDeg: number, elevationDeg: number, distanceM: number) {
  return {
    azimuthDeg,
    elevationDeg,
    distanceM,
    pinned: false,
    ...sphericalToCartesian(azimuthDeg, elevationDeg, distanceM),
  }
}

export function createInitialDemoSpeakers(now = Date.now()): Speaker[] {
  return [
    {
      id: 'me',
      name: 'Me',
      role: 'self',
      colorHex: CANONICAL_SPEAKER_COLORS.me,
      enrolled: true,
      confidence: 0.98,
      anchor: makeAnchor(0, -14, 0.7),
      active: false,
      lastSpokeMs: now - 16000,
      languageHint: 'EN / ZH',
      subtitle: 'Wearer · Near-field mic',
    },
    {
      id: 'alice',
      name: 'Alice',
      role: 'interlocutor',
      colorHex: CANONICAL_SPEAKER_COLORS.alice,
      enrolled: true,
      confidence: 0.96,
      anchor: makeAnchor(-23, 5, 1.85),
      active: true,
      lastSpokeMs: now - 1200,
      languageHint: 'EN',
      subtitle: 'Design Lead · Left Arc',
    },
    {
      id: 'kenji',
      name: 'Kenji',
      role: 'interlocutor',
      colorHex: CANONICAL_SPEAKER_COLORS.kenji,
      enrolled: true,
      confidence: 0.94,
      anchor: makeAnchor(22, 3, 2.05),
      active: false,
      lastSpokeMs: now - 8500,
      languageHint: 'JA / EN',
      subtitle: 'Spatial Audio · Right Arc',
    },
    {
      id: 'mina',
      name: 'Mina',
      role: 'interlocutor',
      colorHex: CANONICAL_SPEAKER_COLORS.mina,
      enrolled: true,
      confidence: 0.95,
      anchor: makeAnchor(46, 2, 2.2),
      active: false,
      lastSpokeMs: now - 4200,
      languageHint: 'ZH',
      subtitle: 'XR Systems · Right Peripheral',
    },
  ]
}

export const DEMO_SCRIPT: DemoTurnSpec[] = [
  {
    speakerId: 'alice',
    lang: 'en',
    targetLang: 'zh',
    emotion: 'Focused',
    confidence: 0.96,
    partials: [
      'Notice how each subtitle pill stays anchored',
      'Notice how each subtitle pill stays anchored thirty-five centimeters below',
    ],
    finalText:
      'Notice how each subtitle pill stays anchored thirty-five centimeters below the active speaker so faces remain completely clear.',
    translation: '注意每张字幕浮卡都稳稳悬停在说话人下方 35 厘米处，不会遮挡彼此眼神。',
  },
  {
    speakerId: 'kenji',
    lang: 'ja',
    targetLang: 'en',
    emotion: 'Warm',
    confidence: 0.95,
    partials: [
      '話者の声紋は CAM++ でリアルタイムに',
      '話者の声紋は CAM++ でリアルタイムに識別され、自分の声も',
    ],
    finalText:
      '話者の声紋は CAM++ でリアルタイムに識別され、自分の声と周囲の声を低遅延で分離できます。',
    translation:
      'Speaker voiceprints are matched in real time with CAM++, cleanly separating your own voice from everyone around you.',
  },
  {
    speakerId: 'mina',
    lang: 'zh',
    targetLang: 'en',
    emotion: 'Excited',
    confidence: 0.97,
    partials: [
      '我刚坐到你右侧 46 度的位置',
      '我刚坐到你右侧 46 度的位置，视野边缘会出现',
    ],
    finalText:
      '我刚坐到你右侧 46 度的位置，视野边缘会出现柔和的方向指示芯片，轻点就能把我转回视野中心。',
    translation:
      'I just moved 46 degrees to your right—a gentle edge chevron appears so one pinch turns focus right back to me.',
  },
  {
    speakerId: 'me',
    lang: 'en',
    targetLang: 'zh',
    emotion: 'Calm',
    confidence: 0.98,
    partials: [
      'My own voice stays tucked inside the compact',
      'My own voice stays tucked inside the compact lower-center self pill',
    ],
    finalText:
      'My own voice stays tucked inside the compact lower-center self pill, while bilingual translations stream underneath without clutter.',
    translation: '我自己的声音安静地收纳在下方紧凑胶囊里，双语译文流畅跟进、毫无压迫感。',
  },
  {
    speakerId: 'alice',
    lang: 'en',
    targetLang: 'zh',
    emotion: 'Analytical',
    confidence: 0.95,
    partials: [
      'If we switch into Galgame MR mode or Feishu',
      'If we switch into Galgame MR mode or Feishu Calm mode, the same stream',
    ],
    finalText:
      'If we switch into Galgame MR mode or Feishu Calm mode, the exact same live transcript flows into the narrative arc or searchable drawer.',
    translation: '切换到 Galgame MR 或飞书静谧模式时，同一条实时字幕流会无缝衔接进剧情框或可检索纪要抽屉。',
  },
  {
    speakerId: 'mina',
    lang: 'zh',
    targetLang: 'en',
    emotion: 'Focused',
    confidence: 0.96,
    partials: [
      '需要切换 OpenAI Realtime、豆包 SAUC v3 或本地',
      '需要切换 OpenAI Realtime、豆包 SAUC v3 或本地 sherpa-onnx 时',
    ],
    finalText:
      '需要切换 OpenAI Realtime、豆包 SAUC v3 或本地 sherpa-onnx 时，在 Provider 面板一键切换即可，密钥全程留在本地守护进程环境变量中。',
    translation:
      'Switching between OpenAI Realtime, Doubao SAUC v3, or local sherpa-onnx takes one tap in the Provider panel while keys remain strictly in daemon env vars.',
  },
]

export function createSeededDemoSegments(
  speakers: Speaker[],
  now = Date.now(),
): CaptionSegment[] {
  const speakerById = new Map(speakers.map((s) => [s.id, s]))
  const seededSpecs = DEMO_SCRIPT.slice(0, 4)

  return seededSpecs.map((spec, idx) => {
    const spk = speakerById.get(spec.speakerId)
    const startMs = now - (seededSpecs.length - idx) * 6800
    const endMs = startMs + 4200
    return {
      id: `demo-seed-${idx + 1}`,
      utteranceId: `demo-utt-seed-${idx + 1}`,
      speakerId: spec.speakerId,
      speakerName: spk?.name ?? spec.speakerId,
      isSelf: spec.speakerId === 'me',
      text: spec.finalText,
      translation: spec.translation,
      lang: spec.lang,
      targetLang: spec.targetLang,
      isFinal: true,
      confidence: spec.confidence,
      emotion: spec.emotion,
      startMs,
      endMs,
      anchor: spk?.anchor,
    }
  })
}

export interface DemoSimulatorCallbacks {
  onPartial: (segment: CaptionSegment) => void
  onFinal: (segment: CaptionSegment) => void
  getSpeakerById: (id: string) => Speaker | undefined
}

export class OfflineDemoSimulator {
  private timerId: ReturnType<typeof setTimeout> | null = null
  private turnIndex = 4
  private stepIndex = 0
  private utteranceCounter = 100
  private running = false
  private speed = 1

  constructor(private readonly callbacks: DemoSimulatorCallbacks) {}

  start(): void {
    if (this.running) return
    this.running = true
    this.scheduleNext(650)
  }

  stop(): void {
    this.running = false
    if (this.timerId !== null) {
      clearTimeout(this.timerId)
      this.timerId = null
    }
  }

  isRunning(): boolean {
    return this.running
  }

  setSpeed(multiplier: number): void {
    this.speed = Math.max(0.5, Math.min(2.5, multiplier))
  }

  triggerNextFinal(): CaptionSegment {
    const spec = DEMO_SCRIPT[this.turnIndex % DEMO_SCRIPT.length]
    this.turnIndex = (this.turnIndex + 1) % DEMO_SCRIPT.length
    this.stepIndex = 0
    const seg = this.buildSegment(spec, spec.finalText, true)
    this.callbacks.onFinal(seg)
    return seg
  }

  private scheduleNext(baseDelayMs: number): void {
    if (!this.running) return
    if (this.timerId !== null) clearTimeout(this.timerId)
    this.timerId = setTimeout(() => {
      this.tick()
    }, Math.round(baseDelayMs / this.speed))
  }

  private tick(): void {
    if (!this.running) return
    const spec = DEMO_SCRIPT[this.turnIndex % DEMO_SCRIPT.length]
    const totalPartials = spec.partials.length

    if (this.stepIndex < totalPartials) {
      const partialText = spec.partials[this.stepIndex]
      const seg = this.buildSegment(spec, partialText, false)
      this.callbacks.onPartial(seg)
      this.stepIndex += 1
      this.scheduleNext(950)
      return
    }

    const finalSeg = this.buildSegment(spec, spec.finalText, true)
    this.callbacks.onFinal(finalSeg)
    this.turnIndex = (this.turnIndex + 1) % DEMO_SCRIPT.length
    this.stepIndex = 0
    this.utteranceCounter += 1
    this.scheduleNext(2600)
  }

  private buildSegment(
    spec: DemoTurnSpec,
    text: string,
    isFinal: boolean,
  ): CaptionSegment {
    const spk = this.callbacks.getSpeakerById(spec.speakerId)
    const now = Date.now()
    const utteranceId = `demo-utt-${this.utteranceCounter}`
    return {
      id: isFinal ? `${utteranceId}-final` : `${utteranceId}-p${this.stepIndex}`,
      utteranceId,
      speakerId: spec.speakerId,
      speakerName: spk?.name ?? spec.speakerId,
      isSelf: spec.speakerId === 'me',
      text,
      translation: isFinal ? spec.translation : undefined,
      lang: spec.lang,
      targetLang: spec.targetLang,
      isFinal,
      confidence: isFinal ? spec.confidence : Math.max(0.76, spec.confidence - 0.08),
      emotion: spec.emotion,
      startMs: now - (isFinal ? 1800 : 600),
      endMs: now,
      anchor: spk?.anchor,
    }
  }
}
