package main

import (
	"bufio"
	"crypto/tls"
	"encoding/json"
	"io"
	"net"
	"testing"
	"time"
)

func startTestServer(t *testing.T) (*Server, *fakeInj, string) {
	t.Helper()
	dir := t.TempDir()
	cert, err := loadOrCreateCert(dir)
	if err != nil {
		t.Fatal(err)
	}
	inj := &fakeInj{}
	srv := &Server{
		Name:  "test-pc",
		TLS:   &tls.Config{Certificates: []tls.Certificate{cert}},
		Store: loadPairStore(dir),
		Code:  newPairCode(nil),
		Inj:   inj,
		Log:   func(string, ...any) {}, // 连接协程可能在测试结束后才退出
	}
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		_ = ln.Close()
		srv.Shutdown()
	})
	go srv.Serve(ln)
	return srv, inj, ln.Addr().String()
}

func dialHello(t *testing.T, addr string, h hello) (*tls.Conn, *bufio.Reader, helloReply) {
	t.Helper()
	c, err := tls.Dial("tcp", addr, &tls.Config{InsecureSkipVerify: true})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { c.Close() })
	writeJSON(c, h)
	r := bufio.NewReader(c)
	line, err := readLine(r, 4096)
	if err != nil {
		t.Fatal(err)
	}
	var rep helloReply
	if err := json.Unmarshal(line, &rep); err != nil {
		t.Fatal(err)
	}
	return c, r, rep
}

func waitEvents(t *testing.T, srv *Server, inj *fakeInj, min int) {
	t.Helper()
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		srv.injMu.Lock()
		n := len(inj.log)
		srv.injMu.Unlock()
		if n >= min {
			return
		}
		time.Sleep(10 * time.Millisecond)
	}
	srv.injMu.Lock()
	defer srv.injMu.Unlock()
	t.Fatalf("timed out waiting for %d events, got %v", min, inj.log)
}

func TestPairThenToken(t *testing.T) {
	srv, inj, addr := startTestServer(t)

	_, _, rep := dialHello(t, addr, hello{V: 1, ID: "p1", Device: "phone"})
	if rep.OK || !rep.NeedCode {
		t.Fatalf("unpaired phone accepted: %+v", rep)
	}
	_, _, rep = dialHello(t, addr, hello{V: 1, ID: "p1", Device: "phone", Code: "xxxxxx"})
	if rep.OK {
		t.Fatal("wrong code accepted")
	}
	code := srv.Code.Current()
	c, _, rep := dialHello(t, addr, hello{V: 1, ID: "p1", Device: "phone", Code: code})
	if !rep.OK || rep.Token == "" || rep.Name != "test-pc" {
		t.Fatalf("pairing failed: %+v", rep)
	}
	if srv.Code.Current() == code {
		t.Fatal("code not renewed after use")
	}
	c.Close()

	c, r, rep := dialHello(t, addr, hello{V: 1, ID: "p1", Device: "phone", Token: rep.Token})
	if !rep.OK {
		t.Fatalf("token rejected: %+v", rep)
	}
	// 按下 A，心跳，然后直接断开：电脑端应松开 A
	c.Write([]byte{ReportKeyboard, 8, 0, 0, 0x04, 0, 0, 0, 0, 0})
	c.Write([]byte{ReportPing, 0})
	pong := make([]byte, 2)
	c.SetReadDeadline(time.Now().Add(3 * time.Second))
	if _, err := io.ReadFull(r, pong); err != nil || pong[0] != ReportPing || pong[1] != 0 {
		t.Fatalf("no pong: %v %v", pong, err)
	}
	c.Close()
	waitEvents(t, srv, inj, 2)
	srv.injMu.Lock()
	defer srv.injMu.Unlock()
	if len(inj.log) != 2 || inj.log[0] != "key 04 true" || inj.log[1] != "key 04 false" {
		t.Fatalf("unexpected events %v", inj.log)
	}
}

func TestRejectEmptyIDAndRotateAfterFiveFailures(t *testing.T) {
	srv, _, addr := startTestServer(t)
	code := srv.Code.Current()
	_, _, rep := dialHello(t, addr, hello{V: 1, ID: "   ", Device: "phone", Code: code})
	if rep.OK {
		t.Fatalf("empty ID accepted: %+v", rep)
	}
	// 空 ID 被拒绝不应消耗配对码
	if srv.Code.Current() != code {
		t.Fatal("code rotated on empty ID")
	}

	// 连续输错 5 次应触发换码（failures 归零）
	pc := newPairCode(nil)
	bad := "000000"
	if pc.Current() == bad {
		bad = "111111"
	}
	for i := 0; i < 5; i++ {
		if pc.Try(bad) {
			t.Fatal("bad code unexpectedly matched")
		}
	}
	pc.mu.Lock()
	fails := pc.failures
	pc.mu.Unlock()
	if fails != 0 {
		t.Fatalf("failures not reset after 5 wrong attempts: %d", fails)
	}
}

func TestSamePhoneReconnectReplacesOldSessionCleanly(t *testing.T) {
	srv, inj, addr := startTestServer(t)
	c1, r1, rep := dialHello(t, addr, hello{V: 1, ID: "p1", Device: "phone", Code: srv.Code.Current()})
	if !rep.OK {
		t.Fatalf("pair failed: %+v", rep)
	}
	tok := rep.Token

	// 旧连接按住左 Shift，模拟半开未断开
	c1.Write([]byte{ReportKeyboard, 8, 0x02, 0, 0, 0, 0, 0, 0, 0})
	c1.Write([]byte{ReportPing, 0})
	pong := make([]byte, 2)
	c1.SetReadDeadline(time.Now().Add(3 * time.Second))
	if _, err := io.ReadFull(r1, pong); err != nil {
		t.Fatalf("c1 pong failed: %v", err)
	}

	// 同一部手机立即重连：应先结束旧连接（松开旧 Shift），再由新连接接管
	c2, r2, rep2 := dialHello(t, addr, hello{V: 1, ID: "p1", Device: "phone", Token: tok})
	if !rep2.OK {
		t.Fatalf("reconnect failed: %+v", rep2)
	}
	c2.Write([]byte{ReportKeyboard, 8, 0x02, 0, 0x04, 0, 0, 0, 0, 0})
	c2.Write([]byte{ReportPing, 0})
	c2.SetReadDeadline(time.Now().Add(3 * time.Second))
	if _, err := io.ReadFull(r2, pong); err != nil {
		t.Fatalf("c2 pong failed: %v", err)
	}

	waitEvents(t, srv, inj, 4)
	srv.injMu.Lock()
	got := append([]string(nil), inj.log...)
	srv.injMu.Unlock()
	// 顺序必须为：旧 Shift 下 → 旧 Shift 上（踢出旧连接）→ 新 Shift 下 → 新 A 下
	want := []string{"key e1 true", "key e1 false", "key e1 true", "key 04 true"}
	if len(got) != len(want) {
		t.Fatalf("got %v want %v", got, want)
	}
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("event[%d] got %q want %q (all=%v)", i, got[i], want[i], got)
		}
	}
}

func TestShutdownReleasesHeldKeys(t *testing.T) {
	srv, inj, addr := startTestServer(t)
	c, r, rep := dialHello(t, addr, hello{V: 1, ID: "p1", Device: "phone", Code: srv.Code.Current()})
	if !rep.OK {
		t.Fatalf("pair failed: %+v", rep)
	}
	c.Write([]byte{ReportKeyboard, 8, 0, 0, 0x04, 0, 0, 0, 0, 0})
	c.Write([]byte{ReportPing, 0})
	pong := make([]byte, 2)
	c.SetReadDeadline(time.Now().Add(3 * time.Second))
	if _, err := io.ReadFull(r, pong); err != nil {
		t.Fatalf("pong failed: %v", err)
	}
	srv.Shutdown()
	srv.injMu.Lock()
	defer srv.injMu.Unlock()
	if len(inj.log) != 2 || inj.log[0] != "key 04 true" || inj.log[1] != "key 04 false" {
		t.Fatalf("Shutdown did not release key: %v", inj.log)
	}
}

func TestWrongTokenAndVersion(t *testing.T) {
	_, _, addr := startTestServer(t)
	_, _, rep := dialHello(t, addr, hello{V: 1, ID: "p1", Token: "bad"})
	if rep.OK {
		t.Fatal("bad token accepted")
	}
	_, _, rep = dialHello(t, addr, hello{V: 99, ID: "p1"})
	if rep.OK || rep.Error == "" {
		t.Fatal("bad version accepted")
	}
}

func TestDiscovery(t *testing.T) {
	pc, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer pc.Close()
	go serveDiscovery(pc, discoverReply{App: "dualkeyboard", Name: "pc", Port: 39500, FP: "ab"}, func(string, ...any) {})
	c, _ := net.Dial("udp4", pc.LocalAddr().String())
	defer c.Close()
	c.Write([]byte(discoverMagic))
	c.SetReadDeadline(time.Now().Add(2 * time.Second))
	buf := make([]byte, 512)
	n, err := c.Read(buf)
	if err != nil {
		t.Fatal(err)
	}
	var r discoverReply
	if json.Unmarshal(buf[:n], &r) != nil || r.Name != "pc" || r.Port != 39500 {
		t.Fatalf("bad reply %s", buf[:n])
	}
}

func TestSanitizeDeviceNameAndIsPrivate(t *testing.T) {
	if got := sanitizeDeviceName("  My\x1b[31mPhone\r\n  "); got != "My[31mPhone" {
		t.Fatalf("unexpected sanitized name: %q", got)
	}
	if got := sanitizeDeviceName("\x00\x07\r\n"); got != "手机" {
		t.Fatalf("control-only name got %q want 手机", got)
	}
	long := ""
	for i := 0; i < 100; i++ {
		long += "中"
	}
	if got := len([]rune(sanitizeDeviceName(long))); got != 64 {
		t.Fatalf("truncated rune len got %d want 64", got)
	}
	if !isPrivate("192.168.1.5") || !isPrivate("10.0.0.1") || isPrivate("8.8.8.8") || isPrivate("not-an-ip") {
		t.Fatal("isPrivate check failed")
	}
}
