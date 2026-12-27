package main

import (
	"bufio"
	"crypto/tls"
	"encoding/json"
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
	t.Cleanup(func() { ln.Close() })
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
	if _, err := r.Read(pong); err != nil || pong[0] != ReportPing {
		t.Fatalf("no pong: %v %v", pong, err)
	}
	c.Close()
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		srv.injMu.Lock()
		n := len(inj.log)
		srv.injMu.Unlock()
		if n >= 2 {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	srv.injMu.Lock()
	defer srv.injMu.Unlock()
	if len(inj.log) != 2 || inj.log[0] != "key 04 true" || inj.log[1] != "key 04 false" {
		t.Fatalf("unexpected events %v", inj.log)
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
