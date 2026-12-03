package discovery

import (
	"strings"
	"testing"
)

func TestBuildTXTRecordsAndParsePort(t *testing.T) {
	txt := BuildTXTRecords(Config{
		Version:  "0.2.0",
		Provider: "local",
		AuthMode: "lan",
	})
	joined := strings.Join(txt, ";")
	for _, want := range []string{"v=1", "version=0.2.0", "ws=/ws/captions", "phone_ws=/ws/companion", "provider=local", "auth=bearer"} {
		if !strings.Contains(joined, want) {
			t.Fatalf("missing %q in TXT records: %v", want, txt)
		}
	}

	if got := ParseListenPort(":9488"); got != 9488 {
		t.Fatalf("expected 9488, got %d", got)
	}
	if got := ParseListenPort("127.0.0.1:19488"); got != 19488 {
		t.Fatalf("expected 19488, got %d", got)
	}
	if got := ParseListenPort("invalid"); got != 9488 {
		t.Fatalf("expected fallback 9488, got %d", got)
	}
}
