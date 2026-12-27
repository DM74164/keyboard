package main

// 把手机发来的 HID 报告（与蓝牙/USB 模式完全相同的格式）转换成按键按下/松开事件。
//
// 报告格式见 app/src/main/java/com/bg5jum/dualkeyboard/hid/HidDescriptor.kt：
//   1 = 键盘 8 字节：修饰键位、保留、6 个键码
//   2 = 鼠标 5 字节：按键位、X、Y、滚轮、水平滚动（有符号）
//   3 = 多媒体 2 字节：Consumer usage（小端），0 表示松开

const (
	ReportPing     = 0
	ReportKeyboard = 1
	ReportMouse    = 2
	ReportConsumer = 3
)

// Injector 由各平台实现，向系统注入输入。
type Injector interface {
	// Key 按下/松开一个键，usage 为 HID 键盘 usage（修饰键为 0xE0..0xE7）。
	// mods 是该事件之后的修饰键位状态，部分平台需要用它设置事件标志。
	Key(usage uint8, down bool, mods uint8)
	MouseMove(dx, dy int)
	// MouseButton 的 button 为位序号：0 左 1 右 2 中 3 后退 4 前进。
	MouseButton(button int, down bool)
	// Scroll 单位为“格”，vertical 正值向上，horizontal 正值向右。
	Scroll(vertical, horizontal int)
	Media(usage uint16, down bool)
	Close()
}

// HidState 记录一台手机当前按下的键，用来计算差异，断开时全部松开。
type HidState struct {
	inj     Injector
	mods    uint8
	keys    map[uint8]bool
	buttons uint8
	media   uint16
}

func NewHidState(inj Injector) *HidState {
	return &HidState{inj: inj, keys: map[uint8]bool{}}
}

// Handle 处理一条报告，格式错误时返回 false。
func (s *HidState) Handle(id byte, p []byte) bool {
	switch id {
	case ReportPing:
		return true
	case ReportKeyboard:
		if len(p) < 8 {
			return false
		}
		next := map[uint8]bool{}
		for _, k := range p[2:8] {
			if k > 0x03 { // 0 = 无，1..3 = 错误/溢出
				next[k] = true
			}
		}
		s.setKeyboard(p[0], next)
		return true
	case ReportMouse:
		if len(p) < 5 {
			return false
		}
		s.setButtons(p[0] & 0x1F)
		dx, dy := int(int8(p[1])), int(int8(p[2]))
		if dx != 0 || dy != 0 {
			s.inj.MouseMove(dx, dy)
		}
		w, h := int(int8(p[3])), int(int8(p[4]))
		if w != 0 || h != 0 {
			s.inj.Scroll(w, h)
		}
		return true
	case ReportConsumer:
		if len(p) < 2 {
			return false
		}
		s.setMedia(uint16(p[0]) | uint16(p[1])<<8)
		return true
	}
	return false
}

// 顺序：先松开普通键，再处理修饰键（先松后按），最后按下新键。
// 这样 Ctrl+C 这类组合在任何平台上都是“Ctrl 下、C 下、C 上、Ctrl 上”。
func (s *HidState) setKeyboard(mods uint8, next map[uint8]bool) {
	for _, k := range sortedKeys(s.keys) { // 固定顺序，便于测试和复现
		if !next[k] {
			delete(s.keys, k)
			s.inj.Key(k, false, s.mods)
		}
	}
	for bit := 0; bit < 8; bit++ {
		m := uint8(1) << bit
		if s.mods&m != 0 && mods&m == 0 {
			s.mods &^= m
			s.inj.Key(0xE0+uint8(bit), false, s.mods)
		}
	}
	for bit := 0; bit < 8; bit++ {
		m := uint8(1) << bit
		if s.mods&m == 0 && mods&m != 0 {
			s.mods |= m
			s.inj.Key(0xE0+uint8(bit), true, s.mods)
		}
	}
	for _, k := range sortedKeys(next) {
		if !s.keys[k] {
			s.keys[k] = true
			s.inj.Key(k, true, s.mods)
		}
	}
}

func (s *HidState) setButtons(b uint8) {
	for i := 0; i < 5; i++ {
		m := uint8(1) << i
		if s.buttons&m != b&m {
			s.inj.MouseButton(i, b&m != 0)
		}
	}
	s.buttons = b
}

func (s *HidState) setMedia(u uint16) {
	if u == s.media {
		return
	}
	if s.media != 0 {
		s.inj.Media(s.media, false)
	}
	s.media = u
	if u != 0 {
		s.inj.Media(u, true)
	}
}

// ReleaseAll 松开所有键和鼠标按键，连接断开时调用。
func (s *HidState) ReleaseAll() {
	s.setKeyboard(0, map[uint8]bool{})
	s.setButtons(0)
	s.setMedia(0)
}

func sortedKeys(m map[uint8]bool) []uint8 {
	out := make([]uint8, 0, len(m))
	for i := 0; i < 256; i++ {
		if m[uint8(i)] {
			out = append(out, uint8(i))
		}
	}
	return out
}
