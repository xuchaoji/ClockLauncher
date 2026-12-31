package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"math/big"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"time"
)

// Only pairing is transferred to the phone. The private key never leaves state.
type pairing struct {
	URL    string `json:"url"`
	SHA256 string `json:"sha256"`
	Token  string `json:"token"`
}

type identity struct {
	Certificate []byte `json:"certificate"`
	Key         []byte `json:"key"`
	Token       string `json:"token"`
}

func generate(ip netip.Addr, now time.Time) (identity, error) {
	var out identity
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return out, err
	}
	out.Key, err = x509.MarshalECPrivateKey(key)
	if err != nil {
		return out, err
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 126))
	if err != nil {
		return out, err
	}
	cert := &x509.Certificate{
		Subject:      pkix.Name{CommonName: "ClockLauncher Exporter"},
		SerialNumber: serial.Add(serial, big.NewInt(1)),
		IPAddresses:  []net.IP{ip.AsSlice()},
		NotBefore:    now.Add(-5 * time.Minute), NotAfter: now.AddDate(2, 0, 0),
		KeyUsage:    x509.KeyUsageDigitalSignature,
		ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
	}
	out.Certificate, err = x509.CreateCertificate(rand.Reader, cert, cert, &key.PublicKey, key)
	if err != nil {
		return out, err
	}
	var secret [32]byte
	if _, err = rand.Read(secret[:]); err != nil {
		return out, err
	}
	out.Token = hex.EncodeToString(secret[:])
	return out, nil
}

// Write temporary files on the same filesystem, then replace atomically.
func writePrivate(path string, value any) error {
	data, err := json.Marshal(value)
	if err != nil {
		return err
	}
	f, err := os.CreateTemp(filepath.Dir(path), ".clock-*")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	if err = f.Chmod(0600); err == nil {
		_, err = f.Write(data)
	}
	if err == nil {
		err = f.Sync()
	}
	closeErr := f.Close()
	if err != nil {
		return err
	}
	if closeErr != nil {
		return closeErr
	}
	return os.Rename(f.Name(), path)
}

func provision(state string, addr netip.AddrPort) (tls.Certificate, pairing, error) {
	var cert tls.Certificate
	var pair pairing
	var id identity
	path := filepath.Join(state, "identity.json")
	now := time.Now()
	info, err := os.Lstat(path)
	switch {
	case errors.Is(err, os.ErrNotExist):
		id, err = generate(addr.Addr(), now)
		if err != nil {
			return cert, pair, err
		}
		if err = writePrivate(path, id); err != nil {
			return cert, pair, err
		}
	case err != nil:
		return cert, pair, err
	default:
		if !info.Mode().IsRegular() || info.Mode().Perm() != 0600 || info.Size() > 8192 {
			return cert, pair, errors.New("expected a private identity file (0600)")
		}
		data, err := os.ReadFile(path)
		if err != nil || json.Unmarshal(data, &id) != nil {
			return cert, pair, errors.New("invalid local identity")
		}
	}
	leaf, err := x509.ParseCertificate(id.Certificate)
	if err != nil || leaf.VerifyHostname(addr.Addr().String()) != nil || now.Before(leaf.NotBefore) || !now.Before(leaf.NotAfter) {
		return cert, pair, errors.New("certificate address or validity mismatch; check clock or use new -state and re-pair")
	}
	key, err := x509.ParseECPrivateKey(id.Key)
	if err != nil || !key.PublicKey.Equal(leaf.PublicKey) {
		return cert, pair, errors.New("invalid certificate key")
	}
	secret, err := hex.DecodeString(id.Token)
	if err != nil || len(secret) != 32 || hex.EncodeToString(secret) != id.Token {
		return cert, pair, errors.New("invalid local credential")
	}
	cert = tls.Certificate{Certificate: [][]byte{id.Certificate}, PrivateKey: key, Leaf: leaf}
	pair = pairing{URL: "https://" + addr.String() + endpoint, SHA256: fmt.Sprintf("%x", sha256.Sum256(id.Certificate)), Token: id.Token}
	return cert, pair, writePrivate(filepath.Join(state, "pair.json"), pair)
}
