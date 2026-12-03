package main

import (
	"os"
	"strings"
	"testing"
)

// Caddy 2.10+ leads with the post-quantum X25519MLKEM768 key exchange by default.
// An explicit curves list that leaves it out would quietly drop that for the
// Cloudflare → Caddy hop.
func TestCaddyfileKeepsPostQuantumKeyExchange(t *testing.T) {
	data, err := os.ReadFile("deploy/Caddyfile")
	if err != nil {
		t.Fatal(err)
	}
	for i, line := range strings.Split(string(data), "\n") {
		line, _, _ = strings.Cut(line, "#")
		fields := strings.Fields(strings.ToLower(line))
		if len(fields) > 0 && fields[0] == "curves" && !strings.Contains(line, "x25519mlkem768") {
			t.Errorf("deploy/Caddyfile:%d sets curves without x25519mlkem768: %q", i+1, strings.TrimSpace(line))
		}
	}
}
