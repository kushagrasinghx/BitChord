package main

import (
	"bytes"
	"crypto/tls"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func startTLS(t *testing.T, curves ...tls.CurveID) *httptest.Server {
	t.Helper()
	ts := httptest.NewUnstartedServer(http.NotFoundHandler())
	ts.TLS = &tls.Config{CurvePreferences: curves}
	ts.StartTLS()
	t.Cleanup(ts.Close)
	return ts
}

func TestPassesOnHybridKeyExchange(t *testing.T) {
	ts := startTLS(t) // Go's defaults, which lead with X25519MLKEM768
	var out bytes.Buffer
	code := run(ts.Listener.Addr().String(), "", ts.Client().Transport.(*http.Transport).TLSClientConfig.RootCAs, &out)
	if code != 0 || !strings.Contains(out.String(), "X25519MLKEM768") {
		t.Fatalf("exit %d, output %q; want 0 and X25519MLKEM768", code, out.String())
	}
}

func TestFailsOnClassicalKeyExchange(t *testing.T) {
	ts := startTLS(t, tls.X25519)
	var out bytes.Buffer
	code := run(ts.Listener.Addr().String(), "", ts.Client().Transport.(*http.Transport).TLSClientConfig.RootCAs, &out)
	if got, _, _ := strings.Cut(out.String(), "\n"); code == 0 || !strings.HasSuffix(got, ", X25519") {
		t.Fatalf("exit %d, output %q; want non-zero and plain X25519", code, out.String())
	}
}

func TestFailsOnUntrustedCertificate(t *testing.T) {
	ts := startTLS(t)
	var out bytes.Buffer
	if code := run(ts.Listener.Addr().String(), "", nil, &out); code == 0 {
		t.Fatalf("exit 0 against a self-signed server, output %q", out.String())
	}
}
