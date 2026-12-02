package sim

import (
	"context"
	"fmt"
	"sync/atomic"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
)

// Turn defines one simulated multi-speaker conversational turn with progressive partials.
type Turn struct {
	SpeakerID   string
	SpeakerName string
	IsSelf      bool
	Lang        string
	TargetLang  string
	Emotion     string
	Confidence  float64
	Anchor      diarize.Anchor3D
	Partials    []string
	FinalText   string
	Translation string
}

// EmittedCaption is the output payload delivered to a consumer callback by the Simulator.
type EmittedCaption struct {
	UtteranceID string
	SpeakerID   string
	SpeakerName string
	IsSelf      bool
	Text        string
	Translation string
	Lang        string
	TargetLang  string
	IsFinal     bool
	Confidence  float64
	Emotion     string
	StartMs     int64
	EndMs       int64
	Anchor      diarize.Anchor3D
}

// Config configures the pacing and language options of the zero-key demo simulator.
type Config struct {
	PartialInterval time.Duration // Delay between progressive partial hypotheses (default 380ms)
	TurnInterval    time.Duration // Pause between finalized utterances (default 1200ms)
	Loop            bool          // Loop conversation indefinitely when true
	MaxTurns        int           // Optional cap on total emitted turns (0 = unlimited)
	Bilingual       bool          // Include translation line alongside native transcript
	TargetLang      string        // Preferred translation target label (default "en")
}

// DefaultConfig returns comfortable XR reading cadence defaults.
func DefaultConfig() Config {
	return Config{
		PartialInterval: 380 * time.Millisecond,
		TurnInterval:    1200 * time.Millisecond,
		Loop:            true,
		MaxTurns:        0,
		Bilingual:       true,
		TargetLang:      "en",
	}
}

// DefaultScript returns a realistic bilingual (ZH / EN / JA) spatial XR design review
// between Me, Alice, Kenji, and Mina with calibrated 3D room anchors.
func DefaultScript() []Turn {
	return []Turn{
		{
			SpeakerID:   "alice",
			SpeakerName: "Alice",
			IsSelf:      false,
			Lang:        "en",
			TargetLang:  "zh",
			Emotion:     "warm",
			Confidence:  0.95,
			Anchor:      diarize.Anchor3D{AzimuthDeg: -26, ElevationDeg: 2, DistanceM: 1.75}.NormalizeCoords(),
			Partials: []string{
				"Welcome everyone, can you see",
				"Welcome everyone, can you see the spatial subtitle pills floating cleanly",
			},
			FinalText:   "Welcome everyone, can you see the spatial subtitle pills floating cleanly below each speaker?",
			Translation: "欢迎大家，你们能看到每位发言人下方清晰悬浮的空间字幕胶囊吗？",
		},
		{
			SpeakerID:   "me",
			SpeakerName: "Me",
			IsSelf:      true,
			Lang:        "zh",
			TargetLang:  "en",
			Emotion:     "focused",
			Confidence:  0.98,
			Anchor:      diarize.Anchor3D{AzimuthDeg: 0, ElevationDeg: -14, DistanceM: 0.65, Pinned: true}.NormalizeCoords(),
			Partials: []string{
				"能看到，我这边",
				"能看到，我这边自己的字幕自动停靠在底部",
			},
			FinalText:   "能看到，我这边自己的字幕自动停靠在底部，不会遮挡你们的视线。",
			Translation: "Yes, my own captions dock neatly along the bottom edge without blocking anyone.",
		},
		{
			SpeakerID:   "kenji",
			SpeakerName: "Kenji",
			IsSelf:      false,
			Lang:        "ja",
			TargetLang:  "en",
			Emotion:     "excited",
			Confidence:  0.93,
			Anchor:      diarize.Anchor3D{AzimuthDeg: 22, ElevationDeg: 1, DistanceM: 1.85}.NormalizeCoords(),
			Partials: []string{
				"すごいですね、話者分離の",
				"すごいですね、話者分離の切り替えがとても自然で",
			},
			FinalText:   "すごいですね、話者分離の切り替えがとても自然で、遅延もほとんど感じません。",
			Translation: "This is impressive — speaker switching feels natural with almost no noticeable latency.",
		},
		{
			SpeakerID:   "mina",
			SpeakerName: "Mina",
			IsSelf:      false,
			Lang:        "zh",
			TargetLang:  "en",
			Emotion:     "curious",
			Confidence:  0.92,
			Anchor:      diarize.Anchor3D{AzimuthDeg: 48, ElevationDeg: 0, DistanceM: 2.10}.NormalizeCoords(),
			Partials: []string{
				"如果我走到视野边缘",
				"如果我走到视野边缘，边缘指示箭头是不是也会",
			},
			FinalText:   "如果我走到视野边缘，底部的方向指示芯片是不是也会提示我在这边发言？",
			Translation: "When I step toward the edge of your FOV, does the peripheral indicator chip still point over here?",
		},
		{
			SpeakerID:   "alice",
			SpeakerName: "Alice",
			IsSelf:      false,
			Lang:        "en",
			TargetLang:  "zh",
			Emotion:     "calm",
			Confidence:  0.96,
			Anchor:      diarize.Anchor3D{AzimuthDeg: -24, ElevationDeg: 2, DistanceM: 1.72}.NormalizeCoords(),
			Partials: []string{
				"Exactly, anything past thirty-two degrees",
				"Exactly, anything past thirty-two degrees triggers a subtle peripheral chevron",
			},
			FinalText:   "Exactly — anything past thirty-two degrees triggers a subtle peripheral chevron with zero visual clutter.",
			Translation: "没错，超过 32 度时就会触发柔和的边缘方向提示，完全不打扰画面。",
		},
		{
			SpeakerID:   "me",
			SpeakerName: "Me",
			IsSelf:      true,
			Lang:        "en",
			TargetLang:  "zh",
			Emotion:     "focused",
			Confidence:  0.97,
			Anchor:      diarize.Anchor3D{AzimuthDeg: 0, ElevationDeg: -14, DistanceM: 0.65, Pinned: true}.NormalizeCoords(),
			Partials: []string{
				"Let's switch to Galgame mode",
				"Let's switch to Galgame mode next and export the meeting transcript",
			},
			FinalText:   "Let's switch to Galgame mode next and export the bilingual transcript to Markdown and SRT.",
			Translation: "接下来我们切到 Galgame 视觉小说模式，再把双语纪要导出为 Markdown 和 SRT。",
		},
		{
			SpeakerID:   "kenji",
			SpeakerName: "Kenji",
			IsSelf:      false,
			Lang:        "ja",
			TargetLang:  "zh",
			Emotion:     "warm",
			Confidence:  0.94,
			Anchor:      diarize.Anchor3D{AzimuthDeg: 24, ElevationDeg: 1, DistanceM: 1.82}.NormalizeCoords(),
			Partials: []string{
				"ローカルの sherpa-onnx と",
				"ローカルの sherpa-onnx とクラウド Realtime をワンタップで",
			},
			FinalText:   "ローカルの sherpa-onnx とクラウド Realtime をワンタップで切り替えられるのが最高ですね。",
			Translation: "能够一键在本地 sherpa-onnx 和云端 Realtime 引擎之间切换真是太棒了。",
		},
		{
			SpeakerID:   "mina",
			SpeakerName: "Mina",
			IsSelf:      false,
			Lang:        "en",
			TargetLang:  "zh",
			Emotion:     "excited",
			Confidence:  0.93,
			Anchor:      diarize.Anchor3D{AzimuthDeg: 44, ElevationDeg: 1, DistanceM: 2.02}.NormalizeCoords(),
			Partials: []string{
				"Voiceprint lock is holding at ninety-three percent",
				"Voiceprint lock is holding at ninety-three percent even with four speakers",
			},
			FinalText:   "Voiceprint lock is holding at ninety-three percent even with four voices overlapping in the same room.",
			Translation: "即使四个人在同一间屋里交替发言，声纹锁定依然稳定在 93%。",
		},
	}
}

// Simulator emits realistic partial->final multi-speaker bilingual captions without any external API keys.
type Simulator struct {
	cfg    Config
	script []Turn
	seq    atomic.Uint64
}

// New creates a Simulator with the given Config and optional custom script.
func New(cfg Config, script []Turn) *Simulator {
	defaults := DefaultConfig()
	if cfg.PartialInterval <= 0 {
		cfg.PartialInterval = defaults.PartialInterval
	}
	if cfg.TurnInterval <= 0 {
		cfg.TurnInterval = defaults.TurnInterval
	}
	if cfg.TargetLang == "" {
		cfg.TargetLang = defaults.TargetLang
	}
	if len(script) == 0 {
		script = DefaultScript()
	}
	return &Simulator{
		cfg:    cfg,
		script: script,
	}
}

// Run streams simulated turns until ctx is cancelled or MaxTurns / one loop pass completes.
func (s *Simulator) Run(ctx context.Context, emit func(EmittedCaption)) error {
	emittedTurns := 0
	for {
		for _, turn := range s.script {
			if ctx.Err() != nil {
				return ctx.Err()
			}
			uttID := fmt.Sprintf("demo-utt-%d", s.seq.Add(1))
			startMs := time.Now().UnixMilli()

			// Stream progressive partial hypotheses before locking final text.
			for i, partial := range turn.Partials {
				if ctx.Err() != nil {
					return ctx.Err()
				}
				conf := turn.Confidence - 0.08 + float64(i)*0.03
				if conf < 0.72 {
					conf = 0.72
				}
				emit(EmittedCaption{
					UtteranceID: uttID,
					SpeakerID:   turn.SpeakerID,
					SpeakerName: turn.SpeakerName,
					IsSelf:      turn.IsSelf,
					Text:        partial,
					Lang:        turn.Lang,
					TargetLang:  turn.TargetLang,
					IsFinal:     false,
					Confidence:  conf,
					Emotion:     turn.Emotion,
					StartMs:     startMs,
					EndMs:       time.Now().UnixMilli(),
					Anchor:      turn.Anchor,
				})
				if !sleepCtx(ctx, s.cfg.PartialInterval) {
					return ctx.Err()
				}
			}

			translation := ""
			if s.cfg.Bilingual {
				translation = turn.Translation
			}
			endMs := time.Now().UnixMilli()
			if endMs <= startMs {
				endMs = startMs + 900
			}
			emit(EmittedCaption{
				UtteranceID: uttID,
				SpeakerID:   turn.SpeakerID,
				SpeakerName: turn.SpeakerName,
				IsSelf:      turn.IsSelf,
				Text:        turn.FinalText,
				Translation: translation,
				Lang:        turn.Lang,
				TargetLang:  turn.TargetLang,
				IsFinal:     true,
				Confidence:  turn.Confidence,
				Emotion:     turn.Emotion,
				StartMs:     startMs,
				EndMs:       endMs,
				Anchor:      turn.Anchor,
			})

			emittedTurns++
			if s.cfg.MaxTurns > 0 && emittedTurns >= s.cfg.MaxTurns {
				return nil
			}
			if !sleepCtx(ctx, s.cfg.TurnInterval) {
				return ctx.Err()
			}
		}
		if !s.cfg.Loop {
			return nil
		}
	}
}

func sleepCtx(ctx context.Context, d time.Duration) bool {
	if d <= 0 {
		return ctx.Err() == nil
	}
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return false
	case <-timer.C:
		return true
	}
}
