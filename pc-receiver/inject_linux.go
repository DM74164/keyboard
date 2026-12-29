//go:build linux

package main

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"os"
	"syscall"
	"unsafe"
)

// Linux：通过 /dev/uinput 创建虚拟键盘和虚拟鼠标，X11 和 Wayland 都能用。
// 需要 /dev/uinput 的写权限，见 README（udev 规则）或用 sudo 运行。

const (
	evSyn = 0x00
	evKey = 0x01
	evRel = 0x02

	relX      = 0x00
	relY      = 0x01
	relHWheel = 0x06
	relWheel  = 0x08

	btnLeft = 0x110

	uiSetEvBit   = 0x40045564
	uiSetKeyBit  = 0x40045565
	uiSetRelBit  = 0x40045566
	uiDevCreate  = 0x5501
	uiDevDestroy = 0x5502

	busVirtual = 0x06
)

var linuxMedia = map[uint16]uint16{
	mediaMute: 113, mediaVolDown: 114, mediaVolUp: 115,
	mediaNext: 163, mediaPlayPause: 164, mediaPrev: 165, mediaStop: 166,
}

type uinputDev struct{ f *os.File }

type linuxInjector struct{ kbd, mouse *uinputDev }

func newInjector() (Injector, error) {
	var keys []uint16
	for _, k := range hidToLinux {
		keys = append(keys, k)
	}
	for _, k := range linuxMedia {
		keys = append(keys, k)
	}
	kbd, err := createUinput("DualKeyboard Keyboard", 0x0001, keys, nil)
	if err != nil {
		return nil, err
	}
	mouse, err := createUinput("DualKeyboard Mouse", 0x0002,
		[]uint16{btnLeft, btnLeft + 1, btnLeft + 2, btnLeft + 3, btnLeft + 4},
		[]uint16{relX, relY, relWheel, relHWheel})
	if err != nil {
		kbd.close()
		return nil, err
	}
	return &linuxInjector{kbd: kbd, mouse: mouse}, nil
}

func createUinput(name string, product uint16, keys, rels []uint16) (*uinputDev, error) {
	f, err := os.OpenFile("/dev/uinput", os.O_WRONLY|syscall.O_NONBLOCK, 0)
	if err != nil {
		return nil, fmt.Errorf("打开 /dev/uinput 失败：%w\n"+
			"请先执行：sudo modprobe uinput，并按 README 添加 udev 规则（或用 sudo 运行本程序）", err)
	}
	fd := f.Fd()
	if err := ioctl(fd, uiSetEvBit, evKey); err != nil {
		f.Close()
		return nil, err
	}
	for _, k := range keys {
		_ = ioctl(fd, uiSetKeyBit, uintptr(k))
	}
	if len(rels) > 0 {
		if err := ioctl(fd, uiSetEvBit, evRel); err != nil {
			f.Close()
			return nil, err
		}
		for _, r := range rels {
			_ = ioctl(fd, uiSetRelBit, uintptr(r))
		}
	}
	// struct uinput_user_dev：name[80], input_id{bustype,vendor,product,version}, ff_effects_max, abs*[64]×4
	var dev bytes.Buffer
	nb := make([]byte, 80)
	copy(nb, name)
	dev.Write(nb)
	binary.Write(&dev, binary.LittleEndian, [4]uint16{busVirtual, 0x1209, product, 1})
	binary.Write(&dev, binary.LittleEndian, uint32(0))
	dev.Write(make([]byte, 4*64*4))
	if _, err := f.Write(dev.Bytes()); err != nil {
		f.Close()
		return nil, fmt.Errorf("配置 uinput 设备失败：%w", err)
	}
	if err := ioctl(fd, uiDevCreate, 0); err != nil {
		f.Close()
		return nil, fmt.Errorf("创建 uinput 设备失败：%w", err)
	}
	return &uinputDev{f: f}, nil
}

func ioctl(fd, req, arg uintptr) error {
	if _, _, e := syscall.Syscall(syscall.SYS_IOCTL, fd, req, arg); e != 0 {
		return e
	}
	return nil
}

// emit 写入一组事件并以 SYN_REPORT 结尾。struct input_event 在 64 位系统上为 24 字节。
func (d *uinputDev) emit(evs ...[3]int32) {
	const size = int(unsafe.Sizeof(syscall.Timeval{})) + 8
	buf := make([]byte, 0, size*(len(evs)+1))
	evs = append(evs, [3]int32{evSyn, 0, 0})
	for _, e := range evs {
		b := make([]byte, size)
		off := size - 8
		binary.LittleEndian.PutUint16(b[off:], uint16(e[0]))
		binary.LittleEndian.PutUint16(b[off+2:], uint16(e[1]))
		binary.LittleEndian.PutUint32(b[off+4:], uint32(e[2]))
		buf = append(buf, b...)
	}
	_, _ = d.f.Write(buf)
}

func (d *uinputDev) close() {
	_ = ioctl(d.f.Fd(), uiDevDestroy, 0)
	d.f.Close()
}

func b2i(b bool) int32 {
	if b {
		return 1
	}
	return 0
}

func (l *linuxInjector) Key(u uint8, down bool, _ uint8) {
	if k, ok := hidToLinux[u]; ok {
		l.kbd.emit([3]int32{evKey, int32(k), b2i(down)})
	}
}

func (l *linuxInjector) MouseMove(dx, dy int) {
	l.mouse.emit([3]int32{evRel, relX, int32(dx)}, [3]int32{evRel, relY, int32(dy)})
}

func (l *linuxInjector) MouseButton(b int, down bool) {
	if b < 0 || b > 4 {
		return
	}
	// 位序：左 右 中 后退 前进 → BTN_LEFT RIGHT MIDDLE SIDE EXTRA
	l.mouse.emit([3]int32{evKey, int32(btnLeft + b), b2i(down)})
}

func (l *linuxInjector) Scroll(v, h int) {
	var evs [][3]int32
	if v != 0 {
		evs = append(evs, [3]int32{evRel, relWheel, int32(v)})
	}
	if h != 0 {
		evs = append(evs, [3]int32{evRel, relHWheel, int32(h)})
	}
	l.mouse.emit(evs...)
}

func (l *linuxInjector) Media(u uint16, down bool) {
	if k, ok := linuxMedia[u]; ok {
		l.kbd.emit([3]int32{evKey, int32(k), b2i(down)})
	}
}

func (l *linuxInjector) Close() {
	l.kbd.close()
	l.mouse.close()
}

func setupConsole()   {}
func waitBeforeExit() {}
func platformHints() {
	fmt.Println("  提示：输入通过 /dev/uinput 模拟，X11 / Wayland 均可用。")
	fmt.Println()
}
