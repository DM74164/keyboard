package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"fmt"
	"math/big"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// 电脑身份：首次运行生成自签名证书，手机配对时记住它的指纹（证书固定）。
func loadOrCreateCert(dir string) (tls.Certificate, error) {
	certPath, keyPath := filepath.Join(dir, "cert.pem"), filepath.Join(dir, "key.pem")
	if c, err := tls.LoadX509KeyPair(certPath, keyPath); err == nil {
		return c, nil
	}
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return tls.Certificate{}, err
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 120))
	if err != nil {
		return tls.Certificate{}, err
	}
	host, _ := os.Hostname()
	tpl := &x509.Certificate{
		SerialNumber: serial,
		Subject:      pkix.Name{CommonName: "DualKeyboard " + host},
		NotBefore:    time.Now().Add(-24 * time.Hour),
		NotAfter:     time.Now().AddDate(30, 0, 0),
		KeyUsage:     x509.KeyUsageDigitalSignature,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
	}
	der, err := x509.CreateCertificate(rand.Reader, tpl, tpl, &key.PublicKey, key)
	if err != nil {
		return tls.Certificate{}, err
	}
	kb, err := x509.MarshalECPrivateKey(key)
	if err != nil {
		return tls.Certificate{}, err
	}
	if err := writeFileAtomic(keyPath, pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: kb}), 0o600); err != nil {
		return tls.Certificate{}, err
	}
	if err := writeFileAtomic(certPath, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), 0o644); err != nil {
		return tls.Certificate{}, err
	}
	return tls.LoadX509KeyPair(certPath, keyPath)
}

func writeFileAtomic(path string, data []byte, perm os.FileMode) error {
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, data, perm); err != nil {
		return err
	}
	if err := os.Rename(tmp, path); err != nil {
		_ = os.Remove(tmp)
		return os.WriteFile(path, data, perm)
	}
	return nil
}

// fingerprint 是证书 DER 的 SHA-256（小写十六进制），手机端用同样方法计算。
func fingerprint(c tls.Certificate) string {
	sum := sha256.Sum256(c.Certificate[0])
	return hex.EncodeToString(sum[:])
}

// shortFingerprint 用于让用户肉眼核对，例如 "3F2A-9C01"。
func shortFingerprint(fp string) string {
	s := strings.ToUpper(fp)
	if len(s) > 8 {
		s = s[:8]
	}
	if len(s) <= 4 {
		return s
	}
	return s[:4] + "-" + s[4:]
}

// ---------- 已配对手机 ----------

type pairedPhone struct {
	ID        string    `json:"id"`
	Device    string    `json:"device"`
	TokenHash string    `json:"token_sha256"`
	Added     time.Time `json:"added"`
}

type pairStore struct {
	mu     sync.Mutex
	path   string
	Phones []pairedPhone `json:"phones"`
}

func loadPairStore(dir string) *pairStore {
	s := &pairStore{path: filepath.Join(dir, "paired.json")}
	if b, err := os.ReadFile(s.path); err == nil {
		_ = json.Unmarshal(b, s)
	}
	return s
}

func (s *pairStore) save() error {
	b, err := json.MarshalIndent(s, "", "  ")
	if err != nil {
		return err
	}
	return writeFileAtomic(s.path, b, 0o600)
}

func hashToken(tok string) string {
	sum := sha256.Sum256([]byte(tok))
	return hex.EncodeToString(sum[:])
}

// check 校验手机的长期令牌。
func (s *pairStore) check(id, token string) bool {
	if id == "" || token == "" {
		return false
	}
	h := hashToken(token)
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, p := range s.Phones {
		if p.ID == id && subtle.ConstantTimeCompare([]byte(p.TokenHash), []byte(h)) == 1 {
			return true
		}
	}
	return false
}

// add 为手机生成新令牌（同一手机重新配对时替换旧的）。
func (s *pairStore) add(id, device string) (string, error) {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		return "", err
	}
	tok := hex.EncodeToString(b)
	s.mu.Lock()
	defer s.mu.Unlock()
	kept := s.Phones[:0]
	for _, p := range s.Phones {
		if p.ID != id {
			kept = append(kept, p)
		}
	}
	s.Phones = append(kept, pairedPhone{ID: id, Device: device, TokenHash: hashToken(tok), Added: time.Now()})
	return tok, s.save()
}

func (s *pairStore) clear() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.Phones = nil
	return s.save()
}

func (s *pairStore) count() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.Phones)
}

// ---------- 配对码 ----------

// pairCode 是电脑上显示的 6 位数字。连续输错 5 次或配对成功后更换。
type pairCode struct {
	mu       sync.Mutex
	code     string
	failures int
	onChange func(string)
}

func newPairCode(onChange func(string)) *pairCode {
	p := &pairCode{onChange: onChange}
	p.renew()
	return p
}

func (p *pairCode) renew() {
	n, err := rand.Int(rand.Reader, big.NewInt(1000000))
	if err != nil {
		// 仅在系统熵源异常时回退到时间戳扰动，避免 panic
		p.code = fmt.Sprintf("%06d", time.Now().UnixNano()%1000000)
	} else {
		p.code = fmt.Sprintf("%06d", n.Int64())
	}
	p.failures = 0
	if p.onChange != nil {
		p.onChange(p.code)
	}
}

func (p *pairCode) Current() string {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.code
}

// Try 校验配对码，成功后立即换新码，防止重复使用。
func (p *pairCode) Try(code string) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	if len(code) == len(p.code) && subtle.ConstantTimeCompare([]byte(code), []byte(p.code)) == 1 {
		p.renew()
		return true
	}
	p.failures++
	if p.failures >= 5 {
		p.renew()
	}
	return false
}
