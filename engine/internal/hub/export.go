package hub

import (
	"encoding/json"
	"fmt"
	"strings"
	"time"
)

// ExportSRT formats transcript segments as SubRip (.srt) subtitles relative to the first segment start.
func ExportSRT(segments []CaptionSegment) string {
	if len(segments) == 0 {
		return ""
	}
	baseMs := segments[0].StartMs
	var b strings.Builder
	for i, seg := range segments {
		startRel := max64(0, seg.StartMs-baseMs)
		endRel := max64(startRel+800, seg.EndMs-baseMs)
		fmt.Fprintf(&b, "%d\n%s --> %s\n%s: %s\n",
			i+1,
			formatTimestampSRT(startRel),
			formatTimestampSRT(endRel),
			displaySpeaker(seg),
			strings.TrimSpace(seg.Text),
		)
		if strings.TrimSpace(seg.Translation) != "" {
			fmt.Fprintf(&b, "%s\n", strings.TrimSpace(seg.Translation))
		}
		b.WriteByte('\n')
	}
	return b.String()
}

// ExportVTT formats transcript segments as WebVTT (.vtt) with speaker voice tags (<v Name>).
func ExportVTT(segments []CaptionSegment) string {
	var b strings.Builder
	b.WriteString("WEBVTT\n\n")
	if len(segments) == 0 {
		return b.String()
	}
	baseMs := segments[0].StartMs
	for i, seg := range segments {
		startRel := max64(0, seg.StartMs-baseMs)
		endRel := max64(startRel+800, seg.EndMs-baseMs)
		fmt.Fprintf(&b, "%d\n%s --> %s\n<v %s>%s\n",
			i+1,
			formatTimestampVTT(startRel),
			formatTimestampVTT(endRel),
			displaySpeaker(seg),
			strings.TrimSpace(seg.Text),
		)
		if strings.TrimSpace(seg.Translation) != "" {
			fmt.Fprintf(&b, "%s\n", strings.TrimSpace(seg.Translation))
		}
		b.WriteByte('\n')
	}
	return b.String()
}

// ExportMarkdown renders a clean, readable session transcript in Markdown.
func ExportMarkdown(segments []CaptionSegment) string {
	var b strings.Builder
	b.WriteString("# HoloVoice XR Session Transcript\n\n")
	if len(segments) == 0 {
		b.WriteString("_No captions recorded yet._\n")
		return b.String()
	}
	baseMs := segments[0].StartMs
	for _, seg := range segments {
		rel := max64(0, seg.StartMs-baseMs)
		tag := ""
		if seg.IsSelf {
			tag = " (Self)"
		}
		langBadge := ""
		if seg.Lang != "" {
			langBadge = fmt.Sprintf(" `[%s]`", seg.Lang)
		}
		fmt.Fprintf(&b, "- **[%s] %s%s**%s: %s\n",
			formatClockMMSS(rel),
			displaySpeaker(seg),
			tag,
			langBadge,
			strings.TrimSpace(seg.Text),
		)
		if strings.TrimSpace(seg.Translation) != "" {
			fmt.Fprintf(&b, "  > %s\n", strings.TrimSpace(seg.Translation))
		}
	}
	return b.String()
}

// ExportJSON encodes transcript segments in the canonical REST transcript envelope.
func ExportJSON(segments []CaptionSegment) ([]byte, error) {
	payload := struct {
		Count      int              `json:"count"`
		ExportedAt string           `json:"exported_at"`
		Segments   []CaptionSegment `json:"segments"`
	}{
		Count:      len(segments),
		ExportedAt: time.Now().UTC().Format(time.RFC3339),
		Segments:   segments,
	}
	if payload.Segments == nil {
		payload.Segments = []CaptionSegment{}
	}
	return json.MarshalIndent(payload, "", "  ")
}

func displaySpeaker(seg CaptionSegment) string {
	if strings.TrimSpace(seg.SpeakerName) != "" {
		return seg.SpeakerName
	}
	if strings.TrimSpace(seg.SpeakerID) != "" {
		return seg.SpeakerID
	}
	return "Speaker"
}

func formatTimestampSRT(ms int64) string {
	hours := ms / 3600000
	ms %= 3600000
	mins := ms / 60000
	ms %= 60000
	secs := ms / 1000
	remMs := ms % 1000
	return fmt.Sprintf("%02d:%02d:%02d,%03d", hours, mins, secs, remMs)
}

func formatTimestampVTT(ms int64) string {
	hours := ms / 3600000
	ms %= 3600000
	mins := ms / 60000
	ms %= 60000
	secs := ms / 1000
	remMs := ms % 1000
	return fmt.Sprintf("%02d:%02d:%02d.%03d", hours, mins, secs, remMs)
}

func formatClockMMSS(ms int64) string {
	mins := ms / 60000
	secs := (ms % 60000) / 1000
	return fmt.Sprintf("%02d:%02d", mins, secs)
}

func max64(a, b int64) int64 {
	if a > b {
		return a
	}
	return b
}
