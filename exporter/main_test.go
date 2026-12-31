package main

import (
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"
	"testing"
	"time"
)

func TestListen(t *testing.T) {
	for _, addr := range []string{"127.0.0.1:18763", "192.168.2.32:443", "10.0.1.1:1234", "172.31.0.1:65535"} {
		if _, err := listenAddress(addr); err != nil {
			t.Error(addr, err)
		}
	}
	for _, addr := range []string{"", ":8080", "localhost:18763", "192.168.1.1:0", "0.0.0.0:8080", "[::1]:443", "8.8.8.8:443", "169.254.10.2:80", "172.32.0.1:10001"} {
		if _, err := listenAddress(addr); err == nil {
			t.Error("accepted", addr)
		}
	}
}

const beat = `{"id":"web","name":"Web","status":"healthy","updatedAt":10000,"uptimeSeconds":6,"metrics":{"cpuPercent":2.5,"memoryBytes":1024}}`

func TestInputValidation(t *testing.T) {
	for _, v := range []struct {
		now    int64
		status string
	}{{10000, "healthy"}, {10060, "healthy"}, {10061, "stale"}, {9970, "healthy"}, {9969, ""}} {
		s, ok := parseHeartbeat([]byte(beat), "web", v.now, 60)
		if ok != (v.status != "") || ok && s.Status != v.status {
			t.Errorf("unexpected sample at %v", v.now)
		}
	}
	for _, c := range [][2]string{
		{`"web"`, `"a"`}, {`"Web"`, `"a\nb"`}, {`"healthy"`, `"active"`}, {`10000`, `0`}, {`10000`, `null`}, {`10000`, `1.2`},
		{`10000`, `10000,"token":"x"`}, {`10000`, `10000,"updatedAt":99999`}, {`10000`, `10000,"UPDATEDAT":10000`},
		{`2.5`, `null`}, {`2.5`, `"3"`}, {`2.5`, `2,"cpuPercent":3`}, {`2.5`, `1e9999`}, {`2.5`, `false`}, {`2.5`, `{}`},
		{`"memoryBytes"`, `"a.b"`}, {`:6,`, `:-1,`}, {`"Web"`, `"` + strings.Repeat("a", 41) + `"`},
	} {
		if _, ok := parseHeartbeat([]byte(strings.Replace(beat, c[0], c[1], 1)), "web", 10000, 60); ok {
			t.Errorf("accepted %v", c)
		}
	}
}

func newTestCollector(t *testing.T) *collector {
	t.Helper()
	dir := t.TempDir()
	info, err := os.Stat(dir)
	if err != nil {
		t.Fatal(err)
	}
	return &collector{input: dir, dir: info, started: time.Unix(9980, 0), stale: 60}
}

func TestSnapshot(t *testing.T) {
	c := newTestCollector(t)
	for file, body := range map[string]string{"web.json": beat, ".new": beat, "invalid.json": "{", "over.json": strings.Repeat("x", maxHeartbeat+1), "exporter.json": beat} {
		if err := os.WriteFile(filepath.Join(c.input, file), []byte(body), 0600); err != nil {
			t.Fatal(err)
		}
	}
	outside := filepath.Join(t.TempDir(), "sample")
	if err := os.WriteFile(outside, []byte(beat), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(outside, filepath.Join(c.input, "link.json")); err != nil {
		t.Fatal(err)
	}
	if err := syscall.Mkfifo(filepath.Join(c.input, "fifo.json"), 0600); err != nil {
		t.Fatal(err)
	}
	root, err := os.Open(c.input)
	if err != nil {
		t.Fatal(err)
	}
	defer root.Close()
	for _, name := range []string{"link.json", "fifo.json", "over.json"} {
		if _, err := readFile(root, name); err == nil {
			t.Fatal(name)
		}
	}
	for _, now := range []int64{10000, 10061} {
		raw, err := c.snapshot(time.Unix(now, 0))
		if err != nil {
			t.Fatal(err)
		}
		var doc snapshot
		if json.Unmarshal(raw, &doc) != nil || len(raw) > maxResponse || doc.GeneratedAt != now || doc.SchemaVersion != 1 || len(doc.Services) != 2 {
			t.Fatalf("bad document: %s", raw)
		}
		ex, web := doc.Services[0], doc.Services[1]
		if ex.ID != "exporter" || *ex.UptimeSeconds != now-9980 || ex.Metrics["heapBytes"] <= 0 || ex.UpdatedAt != now {
			t.Error("bad self heartbeat")
		}
		if web.ID != "web" || web.Metrics["cpuPercent"] != 2.5 || (web.Status == "stale") != (now == 10061) {
			t.Error("bad service heartbeat")
		}
	}
}

func TestLimits(t *testing.T) {
	c := newTestCollector(t)
	for i := 1; i <= maxServices; i++ {
		id := fmt.Sprintf("web%d", i)
		if err := os.WriteFile(filepath.Join(c.input, id+".json"), []byte(strings.Replace(beat, "web", id, 1)), 0600); err != nil {
			t.Fatal(err)
		}
		_, err := c.snapshot(time.Unix(10000+int64(i), 0))
		if (err != nil) != (i == maxServices) {
			t.Fatalf("count %d: %v", i, err)
		}
	}
}

func TestPairingAndTLS(t *testing.T) {
	state := t.TempDir()
	addr := netip.MustParseAddrPort("127.0.0.1:18763")
	cert, pair, err := provision(state, addr)
	if err != nil {
		t.Fatal(err)
	}
	_, again, err := provision(state, addr)
	if err != nil || pair != again {
		t.Fatal("did not preserve identity")
	}
	if _, _, err := provision(state, netip.MustParseAddrPort("192.168.0.1:443")); err == nil {
		t.Error("accepted wrong IP")
	}
	if pair.URL != "https://127.0.0.1:18763/v1/metrics" || len(pair.Token) != 64 || pair.SHA256 != fmt.Sprintf("%x", sha256.Sum256(cert.Certificate[0])) {
		t.Fatal("invalid pairing")
	}
	for _, name := range []string{"pair.json", "identity.json"} {
		info, err := os.Stat(filepath.Join(state, name))
		if err != nil || info.Mode().Perm() != 0600 {
			t.Fatal("wrong file permissions", name)
		}
	}
	b, err := os.ReadFile(filepath.Join(state, "pair.json"))
	if err != nil {
		t.Fatal(err)
	}
	var exported map[string]string
	if json.Unmarshal(b, &exported) != nil || len(exported) != 3 || exported["token"] != pair.Token || exported["url"] != pair.URL || exported["sha256"] != pair.SHA256 {
		t.Fatal("invalid pairing file")
	}
	c := newTestCollector(t)
	server := httptest.NewUnstartedServer(handler(c, pair.Token))
	server.TLS = &tls.Config{MinVersion: tls.VersionTLS12, Certificates: []tls.Certificate{cert}}
	server.StartTLS()
	defer server.Close()
	pool := x509.NewCertPool()
	pool.AddCert(cert.Leaf)
	client := &http.Client{Timeout: time.Second * 5, Transport: &http.Transport{TLSClientConfig: &tls.Config{RootCAs: pool, MinVersion: tls.VersionTLS12}}}
	defer client.CloseIdleConnections()
	for _, tc := range []struct {
		method, path, auth string
		want               int
	}{
		{"GET", endpoint, "", 401}, {"GET", endpoint, "Bearer demo", 401}, {"GET", endpoint + "?a=1", "", 404}, {"GET", "/pair.json", "", 404},
		{"POST", endpoint, "", 405}, {"HEAD", endpoint, "", 405}, {"GET", endpoint, "Bearer " + pair.Token, 200},
	} {
		r, err := http.NewRequest(tc.method, server.URL+tc.path, nil)
		if err != nil {
			t.Fatal(err)
		}
		if tc.auth != "" {
			r.Header.Set("Authorization", tc.auth)
		}
		res, err := client.Do(r)
		if err != nil {
			t.Fatal(err)
		}
		data, err := io.ReadAll(res.Body)
		res.Body.Close()
		if err != nil || res.StatusCode != tc.want || strings.Contains(string(data), pair.Token) || len(data) > maxResponse {
			t.Errorf("%s %s status=%v", tc.method, tc.path, res.StatusCode)
		}
	}
}

func TestWorkerExample(t *testing.T) {
	c := newTestCollector(t)
	if output, err := exec.Command("sh", "examples/heartbeat.sh", c.input, "1").CombinedOutput(); err != nil {
		t.Fatalf("worker: %v %s", err, output)
	}
	raw, err := c.snapshot(time.Now())
	if err != nil || !strings.Contains(string(raw), `"id":"demo"`) {
		t.Fatalf("worker failed: %v", err)
	}
}
