package store

import (
	"database/sql"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
	"github.com/Boulea7/holovoice-xr/engine/internal/hub"
	_ "modernc.org/sqlite"
)

// DefaultDBPath returns ~/.local/share/holovoice/holovoice.db (respecting HOLOVOICE_DB_PATH and XDG_DATA_HOME).
func DefaultDBPath() string {
	if custom := strings.TrimSpace(os.Getenv("HOLOVOICE_DB_PATH")); custom != "" {
		return custom
	}
	base := strings.TrimSpace(os.Getenv("XDG_DATA_HOME"))
	if base == "" {
		home, err := os.UserHomeDir()
		if err != nil || home == "" {
			return filepath.Join(".", "holovoice.db")
		}
		base = filepath.Join(home, ".local", "share")
	}
	return filepath.Join(base, "holovoice", "holovoice.db")
}

// Store persists 192-dim CAM++ speaker embeddings, speaker aliases, spatial anchors,
// transcript segments, and daemon pairing metadata in SQLite.
type Store struct {
	mu   sync.Mutex
	db   *sql.DB
	path string
}

// Open initializes or migrates the HoloVoice SQLite database at path.
func Open(path string) (*Store, error) {
	if strings.TrimSpace(path) == "" {
		path = DefaultDBPath()
	}
	isMemory := path == ":memory:" || strings.HasPrefix(path, "file::memory:")
	if !isMemory {
		dir := filepath.Dir(path)
		if err := os.MkdirAll(dir, 0o700); err != nil {
			return nil, fmt.Errorf("create db dir %s: %w", dir, err)
		}
	}

	dsn := path
	if !isMemory && !strings.Contains(path, "?") {
		dsn = path + "?_pragma=busy_timeout(5000)&_pragma=journal_mode(WAL)&_pragma=foreign_keys(ON)"
	}
	db, err := sql.Open("sqlite", dsn)
	if err != nil {
		return nil, fmt.Errorf("open sqlite %s: %w", path, err)
	}
	// SQLite handles concurrent writers cleanly with a single pooled connection + WAL.
	db.SetMaxOpenConns(1)

	s := &Store{db: db, path: path}
	if err := s.migrate(); err != nil {
		_ = db.Close()
		return nil, err
	}
	if !isMemory {
		_ = os.Chmod(path, 0o600)
	}
	return s, nil
}

// Path returns the filesystem path of the SQLite database.
func (s *Store) Path() string {
	return s.path
}

// Close closes the underlying SQLite connection.
func (s *Store) Close() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.db == nil {
		return nil
	}
	err := s.db.Close()
	s.db = nil
	return err
}

func (s *Store) migrate() error {
	const schema = `
CREATE TABLE IF NOT EXISTS speakers (
	id TEXT PRIMARY KEY,
	name TEXT NOT NULL,
	role TEXT NOT NULL,
	color_hex TEXT NOT NULL,
	enrolled INTEGER NOT NULL DEFAULT 0,
	confidence REAL NOT NULL DEFAULT 0.9,
	anchor_json TEXT NOT NULL,
	embedding_blob BLOB,
	embedding_dim INTEGER NOT NULL DEFAULT 0,
	samples INTEGER NOT NULL DEFAULT 1,
	last_spoke_ms INTEGER NOT NULL DEFAULT 0,
	updated_at_ms INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS speaker_aliases (
	alias TEXT PRIMARY KEY,
	speaker_id TEXT NOT NULL,
	created_at_ms INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS transcript_segments (
	id TEXT PRIMARY KEY,
	utterance_id TEXT NOT NULL UNIQUE,
	speaker_id TEXT NOT NULL,
	speaker_name TEXT NOT NULL,
	is_self INTEGER NOT NULL DEFAULT 0,
	source_role TEXT NOT NULL DEFAULT '',
	compute_tier TEXT NOT NULL DEFAULT '',
	text TEXT NOT NULL,
	translation TEXT NOT NULL DEFAULT '',
	lang TEXT NOT NULL DEFAULT '',
	target_lang TEXT NOT NULL DEFAULT '',
	is_final INTEGER NOT NULL DEFAULT 0,
	confidence REAL NOT NULL DEFAULT 0.9,
	emotion TEXT NOT NULL DEFAULT '',
	start_ms INTEGER NOT NULL,
	end_ms INTEGER NOT NULL,
	anchor_json TEXT NOT NULL DEFAULT '',
	updated_at_ms INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_segments_start_ms ON transcript_segments(start_ms);
CREATE INDEX IF NOT EXISTS idx_segments_speaker_id ON transcript_segments(speaker_id);

CREATE TABLE IF NOT EXISTS kv_meta (
	key TEXT PRIMARY KEY,
	value TEXT NOT NULL,
	updated_at_ms INTEGER NOT NULL
);
`
	_, err := s.db.Exec(schema)
	if err != nil {
		return fmt.Errorf("migrate sqlite schema: %w", err)
	}
	return nil
}

// UpsertSpeaker persists a speaker's metadata, spatial anchor, and 192-dim CAM++ centroid.
func (s *Store) UpsertSpeaker(snap diarize.SpeakerSnapshot) error {
	if s == nil {
		return nil
	}
	anchorBytes, err := json.Marshal(snap.Speaker.Anchor)
	if err != nil {
		return err
	}
	var blob []byte
	dim := 0
	if len(snap.Embedding) == diarize.CAMPlusPlusEmbeddingDim {
		blob = encodeFloat32LE(snap.Embedding)
		dim = len(snap.Embedding)
	}
	samples := snap.Samples
	if samples <= 0 {
		samples = 1
	}

	s.mu.Lock()
	defer s.mu.Unlock()
	if s.db == nil {
		return errors.New("sqlite store closed")
	}
	_, err = s.db.Exec(`
INSERT INTO speakers (
	id, name, role, color_hex, enrolled, confidence, anchor_json,
	embedding_blob, embedding_dim, samples, last_spoke_ms, updated_at_ms
) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
ON CONFLICT(id) DO UPDATE SET
	name = excluded.name,
	role = excluded.role,
	color_hex = excluded.color_hex,
	enrolled = excluded.enrolled,
	confidence = excluded.confidence,
	anchor_json = excluded.anchor_json,
	embedding_blob = CASE WHEN excluded.embedding_dim = 192 THEN excluded.embedding_blob ELSE speakers.embedding_blob END,
	embedding_dim = CASE WHEN excluded.embedding_dim = 192 THEN excluded.embedding_dim ELSE speakers.embedding_dim END,
	samples = excluded.samples,
	last_spoke_ms = excluded.last_spoke_ms,
	updated_at_ms = excluded.updated_at_ms
`,
		snap.Speaker.ID,
		snap.Speaker.Name,
		string(snap.Speaker.Role),
		snap.Speaker.ColorHex,
		boolToInt(snap.Speaker.Enrolled),
		snap.Speaker.Confidence,
		string(anchorBytes),
		blob,
		dim,
		samples,
		snap.Speaker.LastSpokeMs,
		time.Now().UnixMilli(),
	)
	return err
}

// DeleteSpeaker removes a speaker row (used after merging source into target).
func (s *Store) DeleteSpeaker(id string) error {
	if s == nil {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.db == nil {
		return nil
	}
	_, err := s.db.Exec(`DELETE FROM speakers WHERE id = ?`, id)
	return err
}

// RecordMerge atomically persists the merged target speaker, records sourceID as an alias,
// repoints transitive aliases, and removes sourceID from speakers.
func (s *Store) RecordMerge(sourceID string, targetSnap diarize.SpeakerSnapshot) error {
	if s == nil {
		return nil
	}
	anchorBytes, err := json.Marshal(targetSnap.Speaker.Anchor)
	if err != nil {
		return err
	}
	var blob []byte
	dim := 0
	if len(targetSnap.Embedding) == diarize.CAMPlusPlusEmbeddingDim {
		blob = encodeFloat32LE(targetSnap.Embedding)
		dim = len(targetSnap.Embedding)
	}
	nowMs := time.Now().UnixMilli()

	s.mu.Lock()
	defer s.mu.Unlock()
	if s.db == nil {
		return errors.New("sqlite store closed")
	}
	tx, err := s.db.Begin()
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback() }()

	if _, err := tx.Exec(`
INSERT INTO speakers (
	id, name, role, color_hex, enrolled, confidence, anchor_json,
	embedding_blob, embedding_dim, samples, last_spoke_ms, updated_at_ms
) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
ON CONFLICT(id) DO UPDATE SET
	name = excluded.name,
	role = excluded.role,
	color_hex = excluded.color_hex,
	enrolled = excluded.enrolled,
	confidence = excluded.confidence,
	anchor_json = excluded.anchor_json,
	embedding_blob = CASE WHEN excluded.embedding_dim = 192 THEN excluded.embedding_blob ELSE speakers.embedding_blob END,
	embedding_dim = CASE WHEN excluded.embedding_dim = 192 THEN excluded.embedding_dim ELSE speakers.embedding_dim END,
	samples = excluded.samples,
	last_spoke_ms = excluded.last_spoke_ms,
	updated_at_ms = excluded.updated_at_ms
`,
		targetSnap.Speaker.ID,
		targetSnap.Speaker.Name,
		string(targetSnap.Speaker.Role),
		targetSnap.Speaker.ColorHex,
		boolToInt(targetSnap.Speaker.Enrolled),
		targetSnap.Speaker.Confidence,
		string(anchorBytes),
		blob,
		dim,
		max(targetSnap.Samples, 1),
		targetSnap.Speaker.LastSpokeMs,
		nowMs,
	); err != nil {
		return err
	}
	if _, err := tx.Exec(`UPDATE speaker_aliases SET speaker_id = ? WHERE speaker_id = ?`, targetSnap.Speaker.ID, sourceID); err != nil {
		return err
	}
	if _, err := tx.Exec(`
INSERT INTO speaker_aliases (alias, speaker_id, created_at_ms) VALUES (?, ?, ?)
ON CONFLICT(alias) DO UPDATE SET speaker_id = excluded.speaker_id
`, sourceID, targetSnap.Speaker.ID, nowMs); err != nil {
		return err
	}
	if _, err := tx.Exec(`DELETE FROM speakers WHERE id = ?`, sourceID); err != nil {
		return err
	}
	return tx.Commit()
}

// LoadSpeakers loads all persisted speakers (with 192-dim CAM++ embeddings) and aliases.
func (s *Store) LoadSpeakers() ([]diarize.SpeakerSnapshot, map[string]string, error) {
	if s == nil {
		return nil, nil, nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.db == nil {
		return nil, nil, errors.New("sqlite store closed")
	}

	rows, err := s.db.Query(`
SELECT id, name, role, color_hex, enrolled, confidence, anchor_json,
       embedding_blob, embedding_dim, samples, last_spoke_ms
FROM speakers
ORDER BY rowid ASC
`)
	if err != nil {
		return nil, nil, err
	}
	defer rows.Close()

	var snaps []diarize.SpeakerSnapshot
	for rows.Next() {
		var (
			id, name, roleStr, colorHex, anchorJSON string
			enrolledInt, embDim, samples            int
			confidence                              float64
			embBlob                                 []byte
			lastSpokeMs                             int64
		)
		if err := rows.Scan(
			&id, &name, &roleStr, &colorHex, &enrolledInt, &confidence, &anchorJSON,
			&embBlob, &embDim, &samples, &lastSpokeMs,
		); err != nil {
			return nil, nil, err
		}
		var anchor diarize.Anchor3D
		_ = json.Unmarshal([]byte(anchorJSON), &anchor)

		var emb []float32
		if embDim == diarize.CAMPlusPlusEmbeddingDim && len(embBlob) == diarize.CAMPlusPlusEmbeddingDim*4 {
			emb = decodeFloat32LE(embBlob)
		}
		snaps = append(snaps, diarize.SpeakerSnapshot{
			Speaker: diarize.Speaker{
				ID:          id,
				Name:        name,
				Role:        diarize.SpeakerRole(roleStr),
				ColorHex:    colorHex,
				Enrolled:    enrolledInt != 0,
				Confidence:  confidence,
				Anchor:      anchor.NormalizeCoords(),
				LastSpokeMs: lastSpokeMs,
			},
			Embedding: emb,
			Samples:   samples,
		})
	}
	if err := rows.Err(); err != nil {
		return nil, nil, err
	}

	aliases := make(map[string]string)
	arows, err := s.db.Query(`SELECT alias, speaker_id FROM speaker_aliases`)
	if err != nil {
		return snaps, aliases, err
	}
	defer arows.Close()
	for arows.Next() {
		var alias, target string
		if err := arows.Scan(&alias, &target); err != nil {
			return snaps, aliases, err
		}
		aliases[alias] = target
	}
	return snaps, aliases, arows.Err()
}

// UpsertSegment persists a finalized (or updated) caption segment into SQLite.
func (s *Store) UpsertSegment(seg hub.CaptionSegment) error {
	if s == nil {
		return nil
	}
	anchorJSON := ""
	if seg.Anchor != nil {
		if b, err := json.Marshal(seg.Anchor); err == nil {
			anchorJSON = string(b)
		}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.db == nil {
		return errors.New("sqlite store closed")
	}
	_, err := s.db.Exec(`
INSERT INTO transcript_segments (
	id, utterance_id, speaker_id, speaker_name, is_self, source_role, compute_tier,
	text, translation, lang, target_lang, is_final, confidence, emotion,
	start_ms, end_ms, anchor_json, updated_at_ms
) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
ON CONFLICT(utterance_id) DO UPDATE SET
	speaker_id = excluded.speaker_id,
	speaker_name = excluded.speaker_name,
	is_self = excluded.is_self,
	source_role = excluded.source_role,
	compute_tier = excluded.compute_tier,
	text = excluded.text,
	translation = CASE WHEN excluded.translation != '' THEN excluded.translation ELSE transcript_segments.translation END,
	lang = excluded.lang,
	target_lang = excluded.target_lang,
	is_final = excluded.is_final,
	confidence = excluded.confidence,
	emotion = excluded.emotion,
	end_ms = excluded.end_ms,
	anchor_json = excluded.anchor_json,
	updated_at_ms = excluded.updated_at_ms
`,
		seg.ID,
		seg.UtteranceID,
		seg.SpeakerID,
		seg.SpeakerName,
		boolToInt(seg.IsSelf),
		seg.SourceRole,
		seg.ComputeTier,
		seg.Text,
		seg.Translation,
		seg.Lang,
		seg.TargetLang,
		boolToInt(seg.IsFinal),
		seg.Confidence,
		seg.Emotion,
		seg.StartMs,
		seg.EndMs,
		anchorJSON,
		time.Now().UnixMilli(),
	)
	return err
}

// SyncSegmentSpeaker rewrites persisted transcript segments after a speaker rename, role change, or merge.
func (s *Store) SyncSegmentSpeaker(fromID string, target diarize.Speaker) error {
	if s == nil {
		return nil
	}
	anchorBytes, _ := json.Marshal(target.Anchor)
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.db == nil {
		return nil
	}
	_, err := s.db.Exec(`
UPDATE transcript_segments
SET speaker_id = ?, speaker_name = ?, is_self = ?, anchor_json = ?, updated_at_ms = ?
WHERE speaker_id = ?
`, target.ID, target.Name, boolToInt(target.Role == diarize.RoleSelf), string(anchorBytes), time.Now().UnixMilli(), fromID)
	return err
}

// LoadRecentSegments returns the most recent persisted transcript segments in chronological order.
func (s *Store) LoadRecentSegments(limit int) ([]hub.CaptionSegment, error) {
	if s == nil {
		return nil, nil
	}
	if limit <= 0 {
		limit = 500
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.db == nil {
		return nil, errors.New("sqlite store closed")
	}
	rows, err := s.db.Query(`
SELECT id, utterance_id, speaker_id, speaker_name, is_self, source_role, compute_tier,
       text, translation, lang, target_lang, is_final, confidence, emotion,
       start_ms, end_ms, anchor_json
FROM (
	SELECT rowid AS _rid, id, utterance_id, speaker_id, speaker_name, is_self, source_role, compute_tier,
	       text, translation, lang, target_lang, is_final, confidence, emotion,
	       start_ms, end_ms, anchor_json
	FROM transcript_segments ORDER BY start_ms DESC, rowid DESC LIMIT ?
)
ORDER BY start_ms ASC, _rid ASC
`, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	var out []hub.CaptionSegment
	for rows.Next() {
		var (
			seg        hub.CaptionSegment
			isSelfInt  int
			isFinalInt int
			anchorJSON string
		)
		if err := rows.Scan(
			&seg.ID, &seg.UtteranceID, &seg.SpeakerID, &seg.SpeakerName,
			&isSelfInt, &seg.SourceRole, &seg.ComputeTier,
			&seg.Text, &seg.Translation, &seg.Lang, &seg.TargetLang,
			&isFinalInt, &seg.Confidence, &seg.Emotion,
			&seg.StartMs, &seg.EndMs, &anchorJSON,
		); err != nil {
			return nil, err
		}
		seg.IsSelf = isSelfInt != 0
		seg.IsFinal = isFinalInt != 0
		if anchorJSON != "" {
			var a diarize.Anchor3D
			if err := json.Unmarshal([]byte(anchorJSON), &a); err == nil {
				seg.Anchor = &a
			}
		}
		out = append(out, seg)
	}
	return out, rows.Err()
}

// ClearSegments deletes stored transcript rows without removing enrolled speakers or aliases.
func (s *Store) ClearSegments() error {
	if s == nil {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.db == nil {
		return nil
	}
	_, err := s.db.Exec(`DELETE FROM transcript_segments`)
	return err
}

// GetMeta retrieves a persisted key-value entry.
func (s *Store) GetMeta(key string) (string, bool, error) {
	if s == nil {
		return "", false, nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.db == nil {
		return "", false, errors.New("sqlite store closed")
	}
	var val string
	err := s.db.QueryRow(`SELECT value FROM kv_meta WHERE key = ?`, key).Scan(&val)
	if errors.Is(err, sql.ErrNoRows) {
		return "", false, nil
	}
	if err != nil {
		return "", false, err
	}
	return val, true, nil
}

// SetMeta stores or updates a persisted key-value entry.
func (s *Store) SetMeta(key, value string) error {
	if s == nil {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.db == nil {
		return errors.New("sqlite store closed")
	}
	_, err := s.db.Exec(`
INSERT INTO kv_meta (key, value, updated_at_ms) VALUES (?, ?, ?)
ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at_ms = excluded.updated_at_ms
`, key, value, time.Now().UnixMilli())
	return err
}

func boolToInt(b bool) int {
	if b {
		return 1
	}
	return 0
}

func encodeFloat32LE(vec []float32) []byte {
	out := make([]byte, len(vec)*4)
	for i, v := range vec {
		binary.LittleEndian.PutUint32(out[i*4:i*4+4], math.Float32bits(v))
	}
	return out
}

func decodeFloat32LE(raw []byte) []float32 {
	n := len(raw) / 4
	out := make([]float32, n)
	for i := 0; i < n; i++ {
		out[i] = math.Float32frombits(binary.LittleEndian.Uint32(raw[i*4 : i*4+4]))
	}
	return out
}
