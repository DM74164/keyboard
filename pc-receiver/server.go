package main

import (
	"bufio"
	"crypto/tls"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"strings"
	"sync"
	"time"
)

// 协议（v1），TCP 端口默认 39500，全程 TLS：
//
//  1. 手机发一行 JSON（以 \n 结尾）：
//     {"v":1,"id":"手机唯一ID","device":"手机名称","token":"长期令牌"}  已配对
//     {"v":1,"id":"...","device":"...","code":"123456"}                 首次配对
//  2. 电脑回一行 JSON：
//     {"ok":true,"name":"电脑名","token":"新令牌(仅配对时)"} 或 {"ok":false,"error":"原因","need_code":true}
//  3. 之后是二进制帧：[类型 1 字节][长度 1 字节][负载]，类型即 HID Report ID（0 = 心跳）。
//     手机每 2 秒发一次心跳，电脑原样回复；8 秒收不到任何数据就断开并松开所有按键。

const (
	protocolVersion = 1
	readTimeout     = 8 * time.Second
	maxConnections  = 32
)

type hello struct {
	V      int    `json:"v"`
	ID     string `json:"id"`
	Device string `json:"device"`
	Token  string `json:"token,omitempty"`
	Code   string `json:"code,omitempty"`
}

type helloReply struct {
	OK       bool   `json:"ok"`
	Name     string `json:"name,omitempty"`
	Token    string `json:"token,omitempty"`
	Error    string `json:"error,omitempty"`
	NeedCode bool   `json:"need_code,omitempty"`
}

type activeSession struct {
	conn net.Conn
	done chan struct{}
}

type Server struct {
	Name  string
	TLS   *tls.Config
	Store *pairStore
	Code  *pairCode
	Inj   Injector
	Log   func(format string, a ...any)

	injMu sync.Mutex // 多台手机同时连接时串行注入

	mu      sync.Mutex
	closed  bool
	conns   map[net.Conn]struct{}
	byPhone map[string]*activeSession
	sem     chan struct{}
	wg      sync.WaitGroup
}

func (s *Server) initState() {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.conns == nil {
		s.conns = map[net.Conn]struct{}{}
	}
	if s.byPhone == nil {
		s.byPhone = map[string]*activeSession{}
	}
	if s.sem == nil {
		s.sem = make(chan struct{}, maxConnections)
	}
}

func (s *Server) Serve(ln net.Listener) error {
	s.initState()
	for {
		c, err := ln.Accept()
		if err != nil {
			return err
		}
		select {
		case s.sem <- struct{}{}:
		default:
			s.Log("连接数达到上限（%d），拒绝来自 %s 的连接", maxConnections, c.RemoteAddr())
			_ = c.Close()
			continue
		}
		s.mu.Lock()
		if s.closed {
			s.mu.Unlock()
			<-s.sem
			_ = c.Close()
			return nil
		}
		s.conns[c] = struct{}{}
		s.wg.Add(1)
		s.mu.Unlock()
		go func(conn net.Conn) {
			defer func() {
				s.mu.Lock()
				delete(s.conns, conn)
				s.mu.Unlock()
				<-s.sem
				s.wg.Done()
			}()
			s.handle(conn)
		}(c)
	}
}

// Shutdown 主动断开全部活跃连接并等待所有会话松开按键。
func (s *Server) Shutdown() {
	s.mu.Lock()
	s.closed = true
	list := make([]net.Conn, 0, len(s.conns))
	for c := range s.conns {
		list = append(list, c)
	}
	s.mu.Unlock()
	for _, c := range list {
		_ = c.Close()
	}
	s.wg.Wait()
}

// claimPhone 登记同一部手机的当前会话；若已有旧会话（如半开 TCP），先关闭并等待其 ReleaseAll 完成，
// 防止旧连接 8 秒超时退出时误松新连接正在按住的键。
func (s *Server) claimPhone(id string, conn net.Conn) *activeSession {
	cur := &activeSession{conn: conn, done: make(chan struct{})}
	for {
		s.mu.Lock()
		prev := s.byPhone[id]
		if prev == nil {
			s.byPhone[id] = cur
			s.mu.Unlock()
			return cur
		}
		s.mu.Unlock()
		_ = prev.conn.Close()
		<-prev.done
	}
}

func (s *Server) releasePhone(id string, cur *activeSession) {
	s.mu.Lock()
	if s.byPhone[id] == cur {
		delete(s.byPhone, id)
	}
	s.mu.Unlock()
	close(cur.done)
}

func (s *Server) handle(raw net.Conn) {
	defer raw.Close()
	if tc, ok := raw.(*net.TCPConn); ok {
		_ = tc.SetNoDelay(true)
	}
	addr := raw.RemoteAddr().String()
	conn := tls.Server(raw, s.TLS)
	_ = conn.SetDeadline(time.Now().Add(15 * time.Second))
	if err := conn.Handshake(); err != nil {
		s.Log("来自 %s 的连接握手失败：%v", addr, err)
		return
	}
	r := bufio.NewReaderSize(conn, 4096)
	line, err := readLine(r, 4096)
	if err != nil {
		return
	}
	var h hello
	if json.Unmarshal(line, &h) != nil || h.V != protocolVersion {
		writeJSON(conn, helloReply{Error: "协议版本不匹配，请把手机 App 和电脑接收程序都更新到最新版"})
		return
	}
	phoneID := strings.TrimSpace(h.ID)
	if phoneID == "" {
		writeJSON(conn, helloReply{Error: "缺少设备标识（id）"})
		return
	}
	device := sanitizeDeviceName(h.Device)
	reply := helloReply{OK: true, Name: s.Name}
	switch {
	case s.Store.check(phoneID, h.Token):
	case h.Code != "":
		if !s.Code.Try(h.Code) {
			time.Sleep(time.Second) // 减缓暴力尝试
			s.Log("%s（%s）配对码错误", device, addr)
			writeJSON(conn, helloReply{Error: "配对码错误", NeedCode: true})
			return
		}
		tok, err := s.Store.add(phoneID, device)
		if err != nil {
			writeJSON(conn, helloReply{Error: "保存配对信息失败：" + err.Error()})
			return
		}
		reply.Token = tok
		s.Log("已与 %s 配对", device)
	default:
		writeJSON(conn, helloReply{Error: "需要配对码", NeedCode: true})
		return
	}

	sess := s.claimPhone(phoneID, raw)
	state := NewHidState(lockedInjector{s})
	defer func() {
		s.injMu.Lock()
		state.ReleaseAll()
		s.injMu.Unlock()
		s.releasePhone(phoneID, sess)
		s.Log("%s 已断开", device)
	}()

	if err := writeJSON(conn, reply); err != nil {
		return
	}
	s.Log("%s 已连接（%s）", device, addr)

	buf := make([]byte, 257)
	for {
		_ = conn.SetDeadline(time.Now().Add(readTimeout))
		if _, err := io.ReadFull(r, buf[:2]); err != nil {
			return
		}
		typ, n := buf[0], int(buf[1])
		if _, err := io.ReadFull(r, buf[2:2+n]); err != nil {
			return
		}
		if typ == ReportPing {
			if _, err := conn.Write([]byte{ReportPing, 0}); err != nil {
				return
			}
			continue
		}
		s.injMu.Lock()
		ok := state.Handle(typ, buf[2:2+n])
		s.injMu.Unlock()
		if !ok {
			s.Log("%s 发来无法识别的数据（类型 %d，长度 %d），已忽略", device, typ, n)
		}
	}
}

// lockedInjector 让 HidState 在调用方已持有 injMu 时直接注入。
type lockedInjector struct{ s *Server }

func (l lockedInjector) Key(u uint8, d bool, m uint8) { l.s.Inj.Key(u, d, m) }
func (l lockedInjector) MouseMove(dx, dy int)         { l.s.Inj.MouseMove(dx, dy) }
func (l lockedInjector) MouseButton(b int, d bool)    { l.s.Inj.MouseButton(b, d) }
func (l lockedInjector) Scroll(v, h int)              { l.s.Inj.Scroll(v, h) }
func (l lockedInjector) Media(u uint16, d bool)       { l.s.Inj.Media(u, d) }
func (l lockedInjector) Close()                       {}

func readLine(r *bufio.Reader, max int) ([]byte, error) {
	var out []byte
	for {
		chunk, isPrefix, err := r.ReadLine()
		if err != nil {
			return nil, err
		}
		out = append(out, chunk...)
		if len(out) > max {
			return nil, errors.New("line too long")
		}
		if !isPrefix {
			return out, nil
		}
	}
}

func writeJSON(w io.Writer, v any) error {
	b, _ := json.Marshal(v)
	_, err := fmt.Fprintf(w, "%s\n", b)
	return err
}

// sanitizeDeviceName 清除控制字符与 ANSI 转义序列，避免局域网设备名污染终端日志。
func sanitizeDeviceName(raw string) string {
	var b strings.Builder
	count := 0
	for _, r := range strings.TrimSpace(raw) {
		if r < 0x20 || r == 0x7f {
			continue
		}
		if count >= 64 {
			break
		}
		b.WriteRune(r)
		count++
	}
	if b.Len() == 0 {
		return "手机"
	}
	return b.String()
}

// ---------- 局域网发现 ----------

// 手机向 UDP 39500 广播 "DMKB?1"，电脑回复 JSON：{"app","name","port","fp"}。
const discoverMagic = "DMKB?1"

type discoverReply struct {
	App  string `json:"app"`
	Name string `json:"name"`
	Port int    `json:"port"`
	FP   string `json:"fp"`
}

func serveDiscovery(pc net.PacketConn, reply discoverReply, logf func(string, ...any)) {
	b, _ := json.Marshal(reply)
	buf := make([]byte, 512)
	for {
		n, from, err := pc.ReadFrom(buf)
		if err != nil {
			if !errors.Is(err, net.ErrClosed) {
				logf("局域网发现已停止：%v", err)
			}
			return
		}
		if strings.TrimSpace(string(buf[:n])) == discoverMagic {
			_, _ = pc.WriteTo(b, from)
		}
	}
}
