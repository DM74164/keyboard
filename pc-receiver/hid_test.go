package main

import (
	"fmt"
	"reflect"
	"testing"
)

type fakeInj struct{ log []string }

func (f *fakeInj) Key(u uint8, d bool, m uint8) {
	f.log = append(f.log, fmt.Sprintf("key %02x %v", u, d))
}
func (f *fakeInj) MouseMove(dx, dy int)      { f.log = append(f.log, fmt.Sprintf("move %d %d", dx, dy)) }
func (f *fakeInj) MouseButton(b int, d bool) { f.log = append(f.log, fmt.Sprintf("btn %d %v", b, d)) }
func (f *fakeInj) Scroll(v, h int)           { f.log = append(f.log, fmt.Sprintf("scroll %d %d", v, h)) }
func (f *fakeInj) Media(u uint16, d bool)    { f.log = append(f.log, fmt.Sprintf("media %04x %v", u, d)) }
func (f *fakeInj) Close()                    {}

func TestComboOrder(t *testing.T) {
	f := &fakeInj{}
	s := NewHidState(f)
	// InputController.combo(Ctrl, C) 发送：Ctrl+C，然后空报告
	s.Handle(ReportKeyboard, []byte{0x01, 0, 0x06, 0, 0, 0, 0, 0})
	s.Handle(ReportKeyboard, []byte{0, 0, 0, 0, 0, 0, 0, 0})
	want := []string{"key e0 true", "key 06 true", "key 06 false", "key e0 false"}
	if !reflect.DeepEqual(f.log, want) {
		t.Fatalf("got %v want %v", f.log, want)
	}
}

func TestMouseAndRelease(t *testing.T) {
	f := &fakeInj{}
	s := NewHidState(f)
	s.Handle(ReportMouse, []byte{0x01, 0xFE, 5, 1, 0})
	s.Handle(ReportKeyboard, []byte{0x02, 0, 0x04, 0x05, 0, 0, 0, 0})
	s.Handle(ReportConsumer, []byte{0xE9, 0x00})
	f.log = nil
	s.ReleaseAll()
	want := []string{"key 04 false", "key 05 false", "key e1 false", "btn 0 false", "media 00e9 false"}
	if !reflect.DeepEqual(f.log, want) {
		t.Fatalf("got %v want %v", f.log, want)
	}
}

func TestMouseSigned(t *testing.T) {
	f := &fakeInj{}
	s := NewHidState(f)
	s.Handle(ReportMouse, []byte{0, 0x81, 0x7F, 0xFF, 0x01})
	want := []string{"move -127 127", "scroll -1 1"}
	if !reflect.DeepEqual(f.log, want) {
		t.Fatalf("got %v want %v", f.log, want)
	}
}

func TestBadReport(t *testing.T) {
	s := NewHidState(&fakeInj{})
	if s.Handle(ReportKeyboard, []byte{1, 2}) || s.Handle(9, nil) {
		t.Fatal("short/unknown report accepted")
	}
}

func TestWinNumLockExtendedScancode(t *testing.T) {
	// Windows SendInput + KEYEVENTF_SCANCODE 下 0xE045 为 NumLock，0x45 为 Pause
	if got := hidToWinScan[0x53]; got != 0xE045 {
		t.Fatalf("NumLock scancode got 0x%X want 0xE045", got)
	}
}

func TestShortFingerprintBounds(t *testing.T) {
	if got := shortFingerprint("3f2a9c01deadbeef"); got != "3F2A-9C01" {
		t.Fatalf("got %q", got)
	}
	if got := shortFingerprint("ab"); got != "AB" {
		t.Fatalf("short fp got %q", got)
	}
	if got := shortFingerprint(""); got != "" {
		t.Fatalf("empty fp got %q", got)
	}
}
