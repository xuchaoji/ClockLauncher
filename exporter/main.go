// Command exporter serves a read-only snapshot of voluntarily published heartbeats.
package main

import (
	"crypto/subtle"
	"crypto/tls"
	"errors"
	"flag"
	"fmt"
	"log"
	"net"
	"net/http"
	"net/netip"
	"os"
	"path/filepath"
	"time"
)

const endpoint = "/v1/metrics"

func listenAddress(raw string) (netip.AddrPort, error) {
	addr, err := netip.ParseAddrPort(raw)
	ip := addr.Addr()
	if err != nil || !ip.Is4() || addr.Port() == 0 || (!ip.IsLoopback() && !ip.IsPrivate()) {
		return netip.AddrPort{}, errors.New("-listen must be a loopback or private IPv4 address and port (1-65535)")
	}
	return addr, nil
}

func handler(feed *collector, token string) http.Handler {
	expected := []byte("Bearer " + token)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		if r.TLS == nil || r.RequestURI != endpoint {
			http.NotFound(w, r)
			return
		}
		if r.Method != http.MethodGet || r.ContentLength != 0 {
			w.Header().Set("Allow", "GET")
			http.Error(w, "GET only", http.StatusMethodNotAllowed)
			return
		}
		if len(r.Header.Values("Authorization")) != 1 || subtle.ConstantTimeCompare(expected, []byte(r.Header.Get("Authorization"))) != 1 {
			w.Header().Set("WWW-Authenticate", "Bearer")
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		data, err := feed.snapshot(time.Now())
		if err != nil {
			http.Error(w, "metrics unavailable", http.StatusServiceUnavailable)
			return
		}
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		_, _ = w.Write(data)
	})
}

func run(address, state, input string, stale time.Duration) error {
	addr, err := listenAddress(address)
	if err != nil {
		return err
	}
	if input == "" || state == "" || stale < time.Second || stale%time.Second != 0 {
		return errors.New("supply -input DIR and -state DIR; -stale must be whole seconds >= 1s")
	}
	input, err = filepath.Abs(input)
	if err != nil {
		return err
	}
	info, err := os.Lstat(input)
	if err != nil || !info.IsDir() {
		return errors.New("-input must be an existing directory, not a symlink")
	}
	state, err = filepath.Abs(state)
	if err != nil {
		return err
	}
	if err := os.MkdirAll(state, 0700); err != nil {
		return err
	}
	dir, err := os.Lstat(state)
	if err != nil || !dir.IsDir() || dir.Mode().Perm()&0077 != 0 || os.SameFile(info, dir) {
		return errors.New("-state must be a separate private directory (0700), not a symlink")
	}
	ln, err := net.Listen("tcp4", addr.String())
	if err != nil {
		return err
	}
	defer ln.Close()
	cert, pair, err := provision(state, addr)
	if err != nil {
		return err
	}
	feed := &collector{input: input, started: time.Now(), stale: int64(stale / time.Second), dir: info}
	srv := &http.Server{
		Handler:           handler(feed, pair.Token),
		TLSConfig:         &tls.Config{MinVersion: tls.VersionTLS12, Certificates: []tls.Certificate{cert}},
		ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 8 * time.Second,
		WriteTimeout: 10 * time.Second, IdleTimeout: 30 * time.Second, MaxHeaderBytes: 8192,
	}
	fmt.Printf("Serving %s; import %s privately on your phone.\n", pair.URL, filepath.Join(state, "pair.json"))
	return srv.ServeTLS(ln, "", "")
}

func main() {
	address := flag.String("listen", "127.0.0.1:18763", "loopback or private IPv4:port")
	state := flag.String("state", "", "private directory for local TLS identity and phone pairing file")
	input := flag.String("input", "", "existing directory of service heartbeat JSON files")
	stale := flag.Duration("stale", time.Minute, "age after which a service is stale")
	flag.Parse()
	if err := run(*address, *state, *input, *stale); err != nil {
		log.Fatal(err)
	}
}
