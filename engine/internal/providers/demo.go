package providers

import (
	"context"
	"sync"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
	"github.com/Boulea7/holovoice-xr/engine/internal/hub"
	"github.com/Boulea7/holovoice-xr/engine/internal/sim"
)

// DemoProvider implements Provider using the built-in zero-key multi-speaker simulator.
type DemoProvider struct {
	mu      sync.Mutex
	simCfg  sim.Config
	cancel  context.CancelFunc
	doneCh  chan struct{}
	running bool
}

// NewDemoProvider creates a zero-key DemoProvider with the provided simulator configuration.
func NewDemoProvider(cfg sim.Config) *DemoProvider {
	defaults := sim.DefaultConfig()
	if cfg.PartialInterval <= 0 {
		cfg.PartialInterval = defaults.PartialInterval
	}
	if cfg.TurnInterval <= 0 {
		cfg.TurnInterval = defaults.TurnInterval
	}
	if cfg.TargetLang == "" {
		cfg.TargetLang = defaults.TargetLang
	}
	return &DemoProvider{
		simCfg: cfg,
	}
}

func (p *DemoProvider) Name() string { return "demo" }
func (p *DemoProvider) Ready() bool  { return true }

// Start launches the background multi-speaker simulation loop.
func (p *DemoProvider) Start(ctx context.Context, emit EmitFunc, onStatus StatusFunc) error {
	p.mu.Lock()
	if p.running {
		p.mu.Unlock()
		return nil
	}
	runCtx, cancel := context.WithCancel(ctx)
	p.cancel = cancel
	p.doneCh = make(chan struct{})
	p.running = true
	cfg := p.simCfg
	p.mu.Unlock()

	if onStatus != nil {
		onStatus("streaming", "Demo simulator streaming 4 bilingual spatial speakers (Me, Alice, Kenji, Mina)")
	}

	simulator := sim.New(cfg, nil)
	go func() {
		defer func() {
			p.mu.Lock()
			p.running = false
			close(p.doneCh)
			p.mu.Unlock()
		}()
		_ = simulator.Run(runCtx, func(c sim.EmittedCaption) {
			p.mu.Lock()
			bilingual := p.simCfg.Bilingual
			p.mu.Unlock()

			isSelf := c.IsSelf
			anchor := c.Anchor
			translation := c.Translation
			if !bilingual {
				translation = ""
			}
			emit(RawCaption{
				UtteranceID: c.UtteranceID,
				Text:        c.Text,
				Translation: translation,
				Lang:        c.Lang,
				TargetLang:  c.TargetLang,
				IsFinal:     c.IsFinal,
				Confidence:  c.Confidence,
				Emotion:     c.Emotion,
				StartMs:     c.StartMs,
				EndMs:       c.EndMs,
				SpeakerHint: c.SpeakerID,
				SpeakerName: c.SpeakerName,
				IsSelfHint:  &isSelf,
				Anchor:      &anchor,
			})
		})
	}()
	return nil
}

// SendAudio accepts PCM chunks cleanly during demo mode (allows mic loopback testing without error).
func (p *DemoProvider) SendAudio(_ context.Context, chunk AudioChunk) error {
	if len(chunk.PCM) == 0 {
		return nil
	}
	_ = diarize.ExtractPCM16Features(chunk.PCM, chunk.SampleRateHz)
	return nil
}

// UpdateConfig toggles live demo options such as bilingual translation visibility.
func (p *DemoProvider) UpdateConfig(cfg hub.RuntimeConfig) error {
	p.mu.Lock()
	p.simCfg.Bilingual = cfg.Bilingual
	if cfg.TargetLang != "" {
		p.simCfg.TargetLang = cfg.TargetLang
	}
	p.mu.Unlock()
	return nil
}

// Close stops the running simulator goroutine cleanly.
func (p *DemoProvider) Close() error {
	p.mu.Lock()
	cancel := p.cancel
	done := p.doneCh
	p.mu.Unlock()

	if cancel != nil {
		cancel()
	}
	if done != nil {
		select {
		case <-done:
		case <-time.After(2 * time.Second):
		}
	}
	return nil
}
