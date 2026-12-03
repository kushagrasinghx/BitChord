// Command pqcheck reports the TLS key exchange a server agrees and exits non-zero
// unless it is the hybrid post-quantum X25519MLKEM768.
//
//	go run ./tools/pqcheck api.bitchord.kushagrasingh.in
//	go run ./tools/pqcheck 127.0.0.1:443 -servername "$DOMAIN"   # the Caddy origin, on the VM
package main

import (
	"crypto/tls"
	"crypto/x509"
	"flag"
	"fmt"
	"io"
	"net"
	"os"
	"time"
)

func main() {
	sni := flag.String("servername", "", "TLS server name, when it differs from the host")
	flag.Parse()
	addr := flag.Arg(0)
	flag.CommandLine.Parse(flag.Args()[min(1, flag.NArg()):]) // also accept the flag after the address
	if addr == "" {
		fmt.Fprintln(os.Stderr, "usage: pqcheck <host[:port]> [-servername name]")
		os.Exit(2)
	}
	os.Exit(run(addr, *sni, nil, os.Stdout))
}

// run dials addr, verifying the certificate against roots (nil: the system pool),
// and returns the exit code.
func run(addr, sni string, roots *x509.CertPool, out io.Writer) int {
	if _, _, err := net.SplitHostPort(addr); err != nil {
		addr = net.JoinHostPort(addr, "443")
	}
	if sni == "" {
		sni, _, _ = net.SplitHostPort(addr)
	}
	conn, err := tls.DialWithDialer(&net.Dialer{Timeout: 10 * time.Second}, "tcp", addr,
		&tls.Config{ServerName: sni, RootCAs: roots})
	if err != nil {
		fmt.Fprintf(out, "%s: %v\n", addr, err)
		return 1
	}
	defer conn.Close()
	state := conn.ConnectionState()
	fmt.Fprintf(out, "%s: %s, %s\n", addr, tls.VersionName(state.Version), state.CurveID)
	if state.CurveID != tls.X25519MLKEM768 {
		fmt.Fprintf(out, "not post-quantum: want %s\n", tls.X25519MLKEM768)
		return 1
	}
	return 0
}
