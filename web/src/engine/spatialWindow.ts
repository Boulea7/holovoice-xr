import { initScene } from '@webspatial/react-sdk'
import type { CaptionSegment, Speaker } from '../types/holovoice'

export const TRANSCRIPT_SCENE_NAME = 'holovoice-transcript'
export const SCENE_SYNC_CHANNEL = 'holovoice-xr-scene-sync'

export type SceneSyncMessage =
  | {
      type: 'state'
      speakers: Speaker[]
      segments: CaptionSegment[]
      livePartial: CaptionSegment | null
      bilingual: boolean
    }
  | {
      type: 'rename'
      speakerId: string
      name: string
    }
  | {
      type: 'request_sync'
    }

export function isDetachedTranscriptScene(): boolean {
  if (typeof window === 'undefined') return false
  return new URLSearchParams(window.location.search).get('scene') === 'transcript'
}

export function openDetachedTranscriptScene(): boolean {
  if (typeof window === 'undefined') return false
  try {
    initScene(
      TRANSCRIPT_SCENE_NAME,
      (prev) => ({
        ...prev,
        defaultSize: { width: 520, height: 700 },
        resizability: { minWidth: 420, minHeight: 520 },
        worldScaling: 'dynamic',
        worldAlignment: 'gravityAligned',
        baseplateVisibility: 'hidden',
      }),
      { type: 'window' },
    )
  } catch {
    // Graceful 2D fallback when WebSpatial native scene bridge is unavailable
  }

  try {
    const url = new URL(window.location.href)
    url.searchParams.set('scene', 'transcript')
    const popup = window.open(
      url.toString(),
      TRANSCRIPT_SCENE_NAME,
      'width=520,height=700,noopener=no',
    )
    return Boolean(popup)
  } catch {
    return false
  }
}

export class SceneSyncBridge {
  private channel: BroadcastChannel | null = null

  constructor(onMessage: (msg: SceneSyncMessage) => void) {
    if (typeof BroadcastChannel === 'undefined') return
    try {
      this.channel = new BroadcastChannel(SCENE_SYNC_CHANNEL)
      this.channel.onmessage = (evt: MessageEvent<SceneSyncMessage>) => {
        if (evt.data && typeof evt.data === 'object' && 'type' in evt.data) {
          onMessage(evt.data)
        }
      }
    } catch {
      this.channel = null
    }
  }

  post(msg: SceneSyncMessage): void {
    try {
      this.channel?.postMessage(msg)
    } catch {
      // Ignore post errors if channel closed
    }
  }

  close(): void {
    try {
      this.channel?.close()
    } catch {
      // Ignore close errors
    }
    this.channel = null
  }
}
