// 双模键盘 · 电脑接收程序
//
// 手机 App 选择“电脑接收程序”模式后，通过 Wi-Fi（或 USB 线 + adb reverse）
// 把键盘、鼠标/触控板、多媒体键发到这里，由本程序模拟成本机输入。
package main

import (
	"crypto/tls"
	"errors"
	"flag"
	"fmt"
	"net"
	"os"
	"os/signal"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"syscall"
	"time"
)

var version = "dev"

func main() {
	port := flag.Int("port", 39500, "监听端口（TCP 连接 + UDP 局域网发现）")
	listen := flag.String("listen", "", "监听地址（默认全部网卡；仅用 USB 线时可设为 127.0.0.1）")
	name := flag.String("name", "", "在手机上显示的电脑名称（默认用主机名）")
	unpair := flag.Bool("unpair-all", false, "删除所有已配对的手机后退出")
	flag.Parse()

	setupConsole()
	err := run(*listen, *port, *name, *unpair)
	if err != nil {
		fmt.Fprintln(os.Stderr, "错误：", err)
		waitBeforeExit()
		os.Exit(1)
	}
}

func run(listen string, port int, name string, unpair bool) error {
	if port < 1 || port > 65535 {
		return fmt.Errorf("无效端口 %d（范围 1-65535）", port)
	}
	dir, err := configDir()
	if err != nil {
		return err
	}
	store := loadPairStore(dir)
	if unpair {
		if err := store.clear(); err != nil {
			return err
		}
		fmt.Println("已删除所有配对的手机。")
		return nil
	}
	cert, err := loadOrCreateCert(dir)
	if err != nil {
		return fmt.Errorf("生成证书失败：%w", err)
	}
	if name == "" {
		name, _ = os.Hostname()
	}

	inj, err := newInjector()
	if err != nil {
		return fmt.Errorf("无法模拟输入：%w", err)
	}
	defer inj.Close()

	bindAddr := net.JoinHostPort(listen, strconv.Itoa(port))
	ln, err := net.Listen("tcp", bindAddr)
	if err != nil {
		return fmt.Errorf("端口 %d 被占用或监听地址无效，是否已经开着一个接收程序？（%v）", port, err)
	}
	defer ln.Close()

	var udp net.PacketConn
	if listen == "" || listen == "0.0.0.0" {
		udp, err = net.ListenPacket("udp4", fmt.Sprintf(":%d", port))
		if err != nil {
			logf("局域网发现不可用（%v），手机上请手动输入地址", err)
		} else {
			defer udp.Close()
		}
	}

	fp := fingerprint(cert)
	code := newPairCode(nil)
	printBanner(name, listen, port, fp, code.Current(), store.count())
	code.onChange = func(c string) { logf("新的配对码：%s", c) }

	if udp != nil {
		go serveDiscovery(udp, discoverReply{App: "dualkeyboard", Name: name, Port: port, FP: fp}, logf)
	}
	srv := &Server{
		Name:  name,
		TLS:   &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12},
		Store: store,
		Code:  code,
		Inj:   inj,
		Log:   logf,
	}

	sigCh := make(chan os.Signal, 1)
	signal.Notify(sigCh, os.Interrupt, syscall.SIGTERM)
	defer signal.Stop(sigCh)
	shuttingDown := make(chan struct{})
	go func() {
		select {
		case sig := <-sigCh:
			logf("收到退出信号（%v），正在松开所有按键并退出…", sig)
			_ = ln.Close()
			if udp != nil {
				_ = udp.Close()
			}
			srv.Shutdown()
		case <-shuttingDown:
		}
	}()

	err = srv.Serve(ln)
	close(shuttingDown)
	srv.Shutdown()
	if err != nil && errors.Is(err, net.ErrClosed) {
		return nil
	}
	return err
}

func printBanner(name, listen string, port int, fp, code string, paired int) {
	fmt.Printf("==== 双模键盘 · 电脑接收程序 %s ====\n\n", version)
	fmt.Printf("  电脑名称：%s\n", name)
	if listen != "" && listen != "0.0.0.0" {
		fmt.Printf("  监听地址：%s:%d（仅限指定网卡/本机）\n", listen, port)
	} else {
		addrs := localIPv4()
		if len(addrs) == 0 {
			fmt.Println("  本机地址：未找到局域网 IP，请检查网络")
		}
		for _, a := range addrs {
			fmt.Printf("  本机地址：%s:%d\n", a, port)
		}
	}
	fmt.Printf("  证书指纹：%s（手机配对时会显示，核对一致即可）\n", shortFingerprint(fp))
	fmt.Printf("  配 对 码：%s（新手机第一次连接时输入）\n", code)
	fmt.Printf("  已配对手机：%d 台\n\n", paired)
	fmt.Println("  Wi-Fi：手机和电脑连同一个网络，在 App 里选“电脑接收程序”→ 搜索。")
	fmt.Printf("  USB 线：电脑上执行 adb reverse tcp:%d tcp:%d，App 里选“USB 线连接”。\n", port, port)
	fmt.Println("  按 Ctrl+C 或关闭本窗口即退出。")
	fmt.Println()
	platformHints()
}

func logf(format string, a ...any) {
	fmt.Printf("[%s] %s\n", time.Now().Format("15:04:05"), fmt.Sprintf(format, a...))
}

func configDir() (string, error) {
	base, err := os.UserConfigDir()
	if err != nil {
		base = "."
	}
	dir := filepath.Join(base, "DualKeyboard")
	return dir, os.MkdirAll(dir, 0o700)
}

// localIPv4 列出局域网地址，私有网段排在前面。
func localIPv4() []string {
	var out []string
	ifaces, _ := net.Interfaces()
	for _, ifc := range ifaces {
		if ifc.Flags&net.FlagUp == 0 || ifc.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, _ := ifc.Addrs()
		for _, a := range addrs {
			if ipn, ok := a.(*net.IPNet); ok {
				if ip := ipn.IP.To4(); ip != nil && !ip.IsLinkLocalUnicast() {
					out = append(out, ip.String())
				}
			}
		}
	}
	sort.SliceStable(out, func(i, j int) bool {
		return isPrivate(out[i]) && !isPrivate(out[j])
	})
	return out
}

func isPrivate(s string) bool {
	return strings.HasPrefix(s, "192.168.") || strings.HasPrefix(s, "10.") || net.ParseIP(s).IsPrivate()
}
