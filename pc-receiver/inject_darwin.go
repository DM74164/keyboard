//go:build darwin

package main

/*
#cgo CFLAGS: -x objective-c -fobjc-arc
#cgo LDFLAGS: -framework ApplicationServices -framework AppKit -framework CoreGraphics
#import <ApplicationServices/ApplicationServices.h>
#import <AppKit/AppKit.h>

static CGEventSourceRef src;
static CGEventFlags flags;

static void dk_init(void) {
	src = CGEventSourceCreate(kCGEventSourceStateHIDSystemState);
}

static void dk_close(void) {
	if (src != NULL) {
		CFRelease(src);
		src = NULL;
	}
}

// 是否已在“隐私与安全性 → 辅助功能”中授权；未授权时系统会弹出提示。
static int dk_trusted(void) {
	NSDictionary *opts = @{(__bridge NSString *)kAXTrustedCheckOptionPrompt: @YES};
	return AXIsProcessTrustedWithOptions((__bridge CFDictionaryRef)opts) ? 1 : 0;
}

static void dk_key(int code, int down, int isMod, unsigned long long f) {
	CGEventFlags caps = CGEventSourceFlagsState(kCGEventSourceStateHIDSystemState) & kCGEventFlagMaskAlphaShift;
	flags = (CGEventFlags)f | caps;
	CGEventRef e = CGEventCreateKeyboardEvent(src, (CGKeyCode)code, down ? true : false);
	if (e == NULL) return;
	if (isMod) {
		CGEventSetType(e, kCGEventFlagsChanged);
	}
	CGEventSetFlags(e, flags);
	CGEventPost(kCGHIDEventTap, e);
	CFRelease(e);
}

static CGPoint dk_clamp(CGPoint p) {
	uint32_t n = 0;
	CGDirectDisplayID ids[16];
	if (CGGetDisplaysWithPoint(p, 16, ids, &n) == kCGErrorSuccess && n > 0) return p;
	// 超出所有屏幕：限制在主屏或光标原来所在的屏幕内
	CGEventRef cur = CGEventCreate(NULL);
	CGPoint old = CGEventGetLocation(cur);
	CFRelease(cur);
	CGDirectDisplayID d = CGMainDisplayID();
	if (CGGetDisplaysWithPoint(old, 1, ids, &n) == kCGErrorSuccess && n > 0) d = ids[0];
	CGRect b = CGDisplayBounds(d);
	if (p.x < b.origin.x) p.x = b.origin.x;
	if (p.y < b.origin.y) p.y = b.origin.y;
	if (p.x > b.origin.x + b.size.width - 1) p.x = b.origin.x + b.size.width - 1;
	if (p.y > b.origin.y + b.size.height - 1) p.y = b.origin.y + b.size.height - 1;
	return p;
}

static CGPoint dk_pos(void) {
	CGEventRef cur = CGEventCreate(NULL);
	CGPoint p = CGEventGetLocation(cur);
	CFRelease(cur);
	return p;
}

// buttons：位 0 左 1 右 2 中 3 后退 4 前进
static void dk_move(int dx, int dy, int buttons) {
	CGPoint p = dk_pos();
	p.x += dx; p.y += dy;
	p = dk_clamp(p);
	CGEventType t = kCGEventMouseMoved;
	CGMouseButton b = kCGMouseButtonLeft;
	if (buttons & 1) { t = kCGEventLeftMouseDragged; b = kCGMouseButtonLeft; }
	else if (buttons & 2) { t = kCGEventRightMouseDragged; b = kCGMouseButtonRight; }
	else if (buttons & 4) { t = kCGEventOtherMouseDragged; b = kCGMouseButtonCenter; }
	else if (buttons & 8) { t = kCGEventOtherMouseDragged; b = (CGMouseButton)3; }
	else if (buttons & 16) { t = kCGEventOtherMouseDragged; b = (CGMouseButton)4; }
	CGEventRef e = CGEventCreateMouseEvent(src, t, p, b);
	if (e == NULL) return;
	CGEventSetIntegerValueField(e, kCGMouseEventDeltaX, dx);
	CGEventSetIntegerValueField(e, kCGMouseEventDeltaY, dy);
	CGEventSetFlags(e, flags);
	CGEventPost(kCGHIDEventTap, e);
	CFRelease(e);
}

static void dk_button(int button, int down, int clicks) {
	CGEventType t;
	CGMouseButton b;
	switch (button) {
	case 0: t = down ? kCGEventLeftMouseDown : kCGEventLeftMouseUp; b = kCGMouseButtonLeft; break;
	case 1: t = down ? kCGEventRightMouseDown : kCGEventRightMouseUp; b = kCGMouseButtonRight; break;
	default:
		t = down ? kCGEventOtherMouseDown : kCGEventOtherMouseUp;
		b = button == 2 ? kCGMouseButtonCenter : (CGMouseButton)button; break;
	}
	CGEventRef e = CGEventCreateMouseEvent(src, t, dk_pos(), b);
	if (e == NULL) return;
	CGEventSetIntegerValueField(e, kCGMouseEventClickState, clicks);
	CGEventSetFlags(e, flags);
	CGEventPost(kCGHIDEventTap, e);
	CFRelease(e);
}

static void dk_scroll(int v, int h) {
	CGEventRef e = CGEventCreateScrollWheelEvent(src, kCGScrollEventUnitLine, 2, v, -h);
	if (e == NULL) return;
	CGEventPost(kCGHIDEventTap, e);
	CFRelease(e);
}

// 多媒体键：系统定义事件（NX_KEYTYPE_*）。
static void dk_media(int key, int down) {
	@autoreleasepool {
		NSEvent *ev = [NSEvent otherEventWithType:NSEventTypeSystemDefined
			location:NSZeroPoint
			modifierFlags:(down ? 0xa00 : 0xb00)
			timestamp:0
			windowNumber:0
			context:nil
			subtype:8
			data1:((key << 16) | ((down ? 0xa : 0xb) << 8))
			data2:-1];
		if (ev != nil) {
			CGEventRef cg = [ev CGEvent];
			if (cg != NULL) {
				CGEventPost(kCGHIDEventTap, cg);
			}
		}
	}
}

static double dk_double_click_interval(void) {
	return [NSEvent doubleClickInterval];
}
*/
import "C"

import (
	"fmt"
	"time"
)

// NX_KEYTYPE_*
var macMedia = map[uint16]int{
	mediaVolUp: 0, mediaVolDown: 1, mediaMute: 7,
	mediaPlayPause: 16, mediaNext: 17, mediaPrev: 18,
}

// HID 修饰键位 → CGEventFlags
func macFlags(mods uint8) uint64 {
	var f uint64
	if mods&0x11 != 0 {
		f |= uint64(C.kCGEventFlagMaskControl)
	}
	if mods&0x22 != 0 {
		f |= uint64(C.kCGEventFlagMaskShift)
	}
	if mods&0x44 != 0 {
		f |= uint64(C.kCGEventFlagMaskAlternate)
	}
	if mods&0x88 != 0 {
		f |= uint64(C.kCGEventFlagMaskCommand)
	}
	return f
}

type macInjector struct {
	buttons         int
	lastClick       time.Time
	lastBtn         int
	btnClicks       [5]int
	movedSinceClick int
	dblClick        time.Duration
}

func newInjector() (Injector, error) {
	C.dk_init()
	if C.dk_trusted() == 0 {
		fmt.Println("  ⚠ 尚未授权“辅助功能”，按键和鼠标不会生效。")
		fmt.Println("    请在 系统设置 → 隐私与安全性 → 辅助功能 中允许本程序（或运行它的“终端”），然后重新打开本程序。")
		fmt.Println()
	}
	return &macInjector{
		lastBtn:  -1,
		dblClick: time.Duration(float64(C.dk_double_click_interval()) * float64(time.Second)),
	}, nil
}

func b2c(b bool) C.int {
	if b {
		return 1
	}
	return 0
}

func absInt(v int) int {
	if v < 0 {
		return -v
	}
	return v
}

func (m *macInjector) Key(u uint8, down bool, mods uint8) {
	if k, ok := hidToMac[u]; ok {
		isMod := u >= 0xE0 && u <= 0xE7
		C.dk_key(C.int(k), b2c(down), b2c(isMod), C.ulonglong(macFlags(mods)))
	}
}

func (m *macInjector) MouseMove(dx, dy int) {
	m.movedSinceClick += absInt(dx) + absInt(dy)
	if m.movedSinceClick > 6 {
		m.lastBtn = -1
	}
	C.dk_move(C.int(dx), C.int(dy), C.int(m.buttons))
}

// macOS 的双击靠事件里的点击次数字段，需要按按键和位移距离计数。
func (m *macInjector) MouseButton(b int, down bool) {
	if b < 0 || b > 4 {
		return
	}
	if down {
		m.buttons |= 1 << b
		now := time.Now()
		if b == m.lastBtn && m.movedSinceClick <= 6 && now.Sub(m.lastClick) <= m.dblClick {
			m.btnClicks[b]++
		} else {
			m.btnClicks[b] = 1
		}
		m.lastBtn, m.lastClick, m.movedSinceClick = b, now, 0
	} else {
		m.buttons &^= 1 << b
		if m.btnClicks[b] < 1 {
			m.btnClicks[b] = 1
		}
	}
	C.dk_button(C.int(b), b2c(down), C.int(m.btnClicks[b]))
}

func (m *macInjector) Scroll(v, h int) { C.dk_scroll(C.int(v), C.int(h)) }

func (m *macInjector) Media(u uint16, down bool) {
	if k, ok := macMedia[u]; ok {
		C.dk_media(C.int(k), b2c(down))
	}
}

func (m *macInjector) Close() { C.dk_close() }

func setupConsole()   {}
func waitBeforeExit() {}
func platformHints() {
	fmt.Println("  提示：首次运行需在 系统设置 → 隐私与安全性 → 辅助功能 中授权；防火墙询问时选择“允许”。")
	fmt.Println()
}
