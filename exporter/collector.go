package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"io"
	"math"
	"os"
	"regexp"
	"runtime"
	"sort"
	"strings"
	"sync"
	"time"
	"unicode"
	"unicode/utf8"
)

const (
	maxResponse  = 64 << 10
	maxHeartbeat = 4096
	maxEntries   = 256
	maxServices  = 32 // includes exporter
)

type service struct {
	ID            string             `json:"id"`
	Name          string             `json:"name"`
	Status        string             `json:"status"`
	UpdatedAt     int64              `json:"updatedAt"`
	UptimeSeconds *int64             `json:"uptimeSeconds,omitempty"`
	Metrics       map[string]float64 `json:"metrics"`
}

type snapshot struct {
	SchemaVersion int       `json:"schemaVersion"`
	GeneratedAt   int64     `json:"generatedAt"`
	Services      []service `json:"services"`
}

type collector struct {
	input   string
	dir     os.FileInfo
	started time.Time
	stale   int64
	mu      sync.Mutex
	last    time.Time
	data    []byte
}

var identifier = regexp.MustCompile(`^[a-zA-Z][a-zA-Z0-9_-]{0,31}$`)

// This small schema has just two levels: service object and metrics object.
// Reject aliases, duplicate keys and null values instead of silently coercing them.
func fields(raw []byte) (map[string]json.RawMessage, bool) {
	d := json.NewDecoder(bytes.NewReader(raw))
	if token, err := d.Token(); err != nil || token != json.Delim('{') {
		return nil, false
	}
	keys := make(map[string]json.RawMessage)
	for d.More() {
		token, err := d.Token()
		name, ok := token.(string)
		if err != nil || !ok || keys[name] != nil || len(keys) >= 16 {
			return nil, false
		}
		var value json.RawMessage
		if d.Decode(&value) != nil || string(value) == "null" {
			return nil, false
		}
		keys[name] = value
	}
	if token, err := d.Token(); err != nil || token != json.Delim('}') {
		return nil, false
	}
	_, err := d.Token()
	return keys, err == io.EOF
}

func parseHeartbeat(data []byte, id string, now, stale int64) (service, bool) {
	var s service
	if len(data) > maxHeartbeat || !utf8.Valid(data) || id == "exporter" || !identifier.MatchString(id) {
		return s, false
	}
	obj, ok := fields(data)
	if !ok {
		return s, false
	}
	for k := range obj {
		switch k {
		case "id", "name", "updatedAt", "uptimeSeconds", "status", "metrics":
		default:
			return s, false
		}
	}
	if json.Unmarshal(data, &s) != nil || s.ID != id || s.UpdatedAt <= 0 || s.UpdatedAt > now+30 ||
		(s.UptimeSeconds != nil && (*s.UptimeSeconds < 0 || *s.UptimeSeconds > 1<<53-1)) {
		return s, false
	}
	if strings.TrimSpace(s.Name) == "" || utf8.RuneCountInString(s.Name) > 40 || strings.IndexFunc(s.Name, func(c rune) bool { return unicode.IsControl(c) || unicode.Is(unicode.Cf, c) }) >= 0 {
		return s, false
	}
	switch s.Status {
	case "healthy", "degraded", "down", "unknown", "stale":
	default:
		return s, false
	}
	if s.Metrics == nil {
		s.Metrics = map[string]float64{}
	} else {
		if _, ok := fields(obj["metrics"]); !ok {
			return s, false
		}
		for key, v := range s.Metrics {
			if !identifier.MatchString(key) || math.Abs(v) > 1<<53-1 {
				return s, false
			}
		}
	}
	if now-s.UpdatedAt > stale {
		s.Status = "stale"
	}
	return s, true
}

func (c *collector) snapshot(now time.Time) ([]byte, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.data != nil && now.Sub(c.last) >= 0 && now.Sub(c.last) < time.Second {
		return c.data, nil
	}
	f, err := os.Open(c.input)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	if info, err := f.Stat(); err != nil || !os.SameFile(info, c.dir) {
		return nil, errors.New("input replaced")
	}
	names, err := f.Readdirnames(maxEntries + 1)
	if err != nil && err != io.EOF {
		return nil, err
	}
	if len(names) > maxEntries {
		return nil, errors.New("too many files in heartbeat directory")
	}
	sort.Strings(names)
	var m runtime.MemStats
	runtime.ReadMemStats(&m)
	uptime := int64(now.Sub(c.started) / time.Second)
	out := snapshot{SchemaVersion: 1, GeneratedAt: now.Unix(), Services: []service{{
		ID: "exporter", Name: "Exporter", Status: "healthy", UpdatedAt: now.Unix(), UptimeSeconds: &uptime,
		Metrics: map[string]float64{"heapBytes": float64(m.HeapAlloc)},
	}}}
	for _, name := range names {
		id, ok := strings.CutSuffix(name, ".json")
		if !ok || !identifier.MatchString(id) || id == "exporter" {
			continue
		}
		data, err := readFile(f, name)
		if err != nil {
			continue
		}
		s, ok := parseHeartbeat(data, id, now.Unix(), c.stale)
		if !ok {
			continue
		}
		if len(out.Services) >= maxServices {
			return nil, errors.New("too many services")
		}
		out.Services = append(out.Services, s)
	}
	data, err := json.Marshal(out)
	if err != nil || len(data) > maxResponse {
		return nil, errors.New("snapshot exceeds byte limit")
	}
	c.last, c.data = now, data
	return data, nil
}
