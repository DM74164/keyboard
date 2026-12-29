//go:build windows

package main

import (
	"bufio"
	"fmt"
	"os"
	"sync/atomic"
	"syscall"
	"unsafe"
)

// Windows：用 SendInput 注入。按键用扫描码，不受当前输入法/键盘布局的虚拟键映射影响。
// 注意：系统不允许普通程序向“以管理员身份运行”的窗口注入输入，需要时请以管理员身份运行本程序。

var (
	user32              = syscall.NewLazyDLL("user32.dll")
	kernel32            = syscall.NewLazyDLL("kernel32.dll")
	procSendInput       = user32.NewProc("SendInput")
	procMapVirtualKey   = user32.NewProc("MapVirtualKeyW")
	procSetConsoleCP    = kernel32.NewProc("SetConsoleOutputCP")
	procSetConsoleTitle = kernel32.NewProc("SetConsoleTitleW")
	winSendFailures     atomic.Uint64
)

const (
	inputMouse    = 0
	inputKeyboard = 1

	keyExtended = 0x0001
	keyUp       = 0x0002
	keyScancode = 0x0008

	mouseMove   = 0x0001
	mouseWheel  = 0x0800
	mouseHWheel = 0x1000
	wheelDelta  = 120

	vkPause = 0x13
)

// INPUT 结构：type + 联合体。用 mouseInput（联合体里最大的成员）占位。
type mouseInput struct {
	dx, dy    int32
	mouseData uint32
	flags     uint32
	time      uint32
	extra     uintptr
}

type keybdInput struct {
	vk, scan uint16
	flags    uint32
	time     uint32
	extra    uintptr
	_        [8]byte
}

type inputM struct {
	typ uint32
	mi  mouseInput
}

type inputK struct {
	typ uint32
	ki  keybdInput
}

var winMedia = map[uint16]uint16{
	mediaMute: 0xAD, mediaVolDown: 0xAE, mediaVolUp: 0xAF,
	mediaNext: 0xB0, mediaPrev: 0xB1, mediaStop: 0xB2, mediaPlayPause: 0xB3,
}

// 位序：左 右 中 后退 前进
var winButtonFlags = [5][2]uint32{
	{0x0004, 0x0002}, {0x0010, 0x0008}, {0x0040, 0x0020}, {0x0100, 0x0080}, {0x0100, 0x0080},
}

type winInjector struct{}

func newInjector() (Injector, error) {
	if err := procSendInput.Find(); err != nil {
		return nil, err
	}
	if unsafe.Sizeof(inputM{}) != unsafe.Sizeof(inputK{}) {
		return nil, fmt.Errorf("INPUT 结构大小不一致")
	}
	return winInjector{}, nil
}

func checkSendResult(n uintptr) {
	if n != 0 {
		return
	}
	c := winSendFailures.Add(1)
	if c == 1 || c%50 == 0 {
		logf("提示：SendInput 被系统拦截（累计 %d 次），若当前焦点在管理员窗口，请以管理员身份运行本程序", c)
	}
}

func sendKey(vk, scan uint16, flags uint32) {
	in := inputK{typ: inputKeyboard, ki: keybdInput{vk: vk, scan: scan, flags: flags}}
	n, _, _ := procSendInput.Call(1, uintptr(unsafe.Pointer(&in)), unsafe.Sizeof(in))
	checkSendResult(n)
}

func sendMouse(mi mouseInput) {
	in := inputM{typ: inputMouse, mi: mi}
	n, _, _ := procSendInput.Call(1, uintptr(unsafe.Pointer(&in)), unsafe.Sizeof(in))
	checkSendResult(n)
}

func (winInjector) Key(u uint8, down bool, _ uint8) {
	var up uint32
	if !down {
		up = keyUp
	}
	if u == 0x48 { // Pause 没有普通扫描码，用虚拟键
		sendKey(vkPause, 0, up)
		return
	}
	sc, ok := hidToWinScan[u]
	if !ok {
		return
	}
	flags := keyScancode | up
	if sc&0xFF00 == 0xE000 {
		flags |= keyExtended
	}
	sendKey(0, sc&0xFF, flags)
}

func (winInjector) MouseMove(dx, dy int) {
	sendMouse(mouseInput{dx: int32(dx), dy: int32(dy), flags: mouseMove})
}

func (winInjector) MouseButton(b int, down bool) {
	if b < 0 || b > 4 {
		return
	}
	f := winButtonFlags[b][0]
	if down {
		f = winButtonFlags[b][1]
	}
	var data uint32
	if b == 3 {
		data = 1 // XBUTTON1 = 后退
	} else if b == 4 {
		data = 2 // XBUTTON2 = 前进
	}
	sendMouse(mouseInput{mouseData: data, flags: f})
}

func (winInjector) Scroll(v, h int) {
	if v != 0 {
		sendMouse(mouseInput{mouseData: uint32(int32(v * wheelDelta)), flags: mouseWheel})
	}
	if h != 0 {
		sendMouse(mouseInput{mouseData: uint32(int32(h * wheelDelta)), flags: mouseHWheel})
	}
}

func (winInjector) Media(u uint16, down bool) {
	vk, ok := winMedia[u]
	if !ok {
		return
	}
	flags := uint32(keyExtended)
	if !down {
		flags |= keyUp
	}
	sc, _, _ := procMapVirtualKey.Call(uintptr(vk), 0)
	sendKey(vk, uint16(sc), flags)
}

func (winInjector) Close() {}

func setupConsole() {
	procSetConsoleCP.Call(65001) // UTF-8，中文不乱码
	if t, err := syscall.UTF16PtrFromString("双模键盘 · 电脑接收程序"); err == nil {
		procSetConsoleTitle.Call(uintptr(unsafe.Pointer(t)))
	}
}

// 双击运行出错时窗口会立即关闭，先停一下让用户看到错误。
func waitBeforeExit() {
	fmt.Println("按回车键退出…")
	bufio.NewReader(os.Stdin).ReadString('\n')
}

func platformHints() {
	fmt.Println("  提示：第一次运行时 Windows 防火墙会询问，请勾选“专用网络”并允许。")
	fmt.Println("  如果要在“以管理员身份运行”的程序里打字，请右键本程序 → 以管理员身份运行。")
	fmt.Println()
}
