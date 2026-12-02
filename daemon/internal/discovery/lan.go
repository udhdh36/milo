package discovery

import (
	"context"
	"encoding/json"
	"fmt"
	"net"
	"os"
	"os/exec"
	"runtime"
	"strings"
	"sync"
	"time"

	"milo.nexusai/daemon/internal/proto"
)

const DiscoverProbeMagic = "MILO_DISCOVER_V1"

type ProbeResponse struct {
	Kind     string   `json:"kind,omitempty"`
	ServerID string   `json:"serverId"`
	Name     string   `json:"name"`
	OSKind   string   `json:"osKind"`
	Port     int      `json:"port"`
	Addrs    []string `json:"addrs"`
	Version  string   `json:"version"`
}

func LocalOSKind() string {
	switch runtime.GOOS {
	case "darwin":
		return "MACOS"
	case "windows":
		return "WINDOWS"
	default:
		return "LINUX"
	}
}

func LocalPlatformLabel() string {
	switch runtime.GOOS {
	case "darwin":
		return "macOS"
	case "windows":
		return "Windows"
	default:
		return "Linux"
	}
}

func DefaultHostName() string {
	if h, err := os.Hostname(); err == nil && strings.TrimSpace(h) != "" {
		h = strings.TrimSuffix(h, ".local")
		return h
	}
	return "Milo-Host"
}

type TailscaleInfo struct {
	Installed bool     `json:"installed"`
	Running   bool     `json:"running"`
	SelfIP    string   `json:"selfIp,omitempty"`
	DNSName   string   `json:"dnsName,omitempty"`
	Endpoints []string `json:"endpoints,omitempty"`
}

var (
	tsCacheMu      sync.Mutex
	tsCacheAt      time.Time
	tsCachePort    int
	tsCacheVal     TailscaleInfo
)

// IsLoopbackListenAddr reports whether addr binds exclusively to a loopback interface
// (e.g. 127.0.0.1:8787, localhost:8787, [::1]:8787). Empty addr or wildcard hosts return false.
func IsLoopbackListenAddr(addr string) bool {
	trimmed := strings.TrimSpace(addr)
	if trimmed == "" {
		return false
	}
	host := trimmed
	if h, _, err := net.SplitHostPort(trimmed); err == nil {
		host = h
	}
	host = strings.TrimSpace(strings.Trim(host, "[]"))
	if host == "" || host == "0.0.0.0" || host == "::" || host == "*" {
		return false
	}
	if strings.EqualFold(host, "localhost") {
		return true
	}
	if ip := net.ParseIP(host); ip != nil {
		return ip.IsLoopback()
	}
	return false
}

var tailscaleCGNAT = func() *net.IPNet {
	_, n, _ := net.ParseCIDR("100.64.0.0/10")
	return n
}()

// DetectTailscaleStatus queries the local tailscale CLI (cached 10s) to discover
// 100.64.0.0/10 Tailnet IPv4 and MagicDNS endpoints for private-mesh direct mobile access.
func DetectTailscaleStatus(port int) TailscaleInfo {
	tsCacheMu.Lock()
	if tsCachePort == port && time.Since(tsCacheAt) < 10*time.Second {
		cached := tsCacheVal
		tsCacheMu.Unlock()
		return cached
	}
	tsCacheMu.Unlock()

	var out TailscaleInfo
	cliStatusParsed := false
	bin, err := exec.LookPath("tailscale")
	if err != nil {
		// Also check macOS Tailscale app bundle CLI path
		macBin := "/Applications/Tailscale.app/Contents/MacOS/Tailscale"
		if _, stErr := os.Stat(macBin); stErr == nil {
			bin = macBin
		}
	}
	if bin != "" {
		out.Installed = true
		ctx, cancel := context.WithTimeout(context.Background(), 700*time.Millisecond)
		raw, rErr := exec.CommandContext(ctx, bin, "status", "--json").Output()
		cancel()
		if rErr == nil && len(raw) > 0 {
			var doc struct {
				BackendState string `json:"BackendState"`
				Self         struct {
					DNSName      string   `json:"DNSName"`
					TailscaleIPs []string `json:"TailscaleIPs"`
				} `json:"Self"`
			}
			if json.Unmarshal(raw, &doc) == nil {
				cliStatusParsed = true
				out.Running = strings.EqualFold(doc.BackendState, "Running")
				if out.Running {
					for _, ipStr := range doc.Self.TailscaleIPs {
						ip := net.ParseIP(strings.TrimSpace(ipStr))
						if ip != nil && ip.To4() != nil {
							if out.SelfIP == "" {
								out.SelfIP = ip.String()
							}
							out.Endpoints = append(out.Endpoints, fmt.Sprintf("ws://%s:%d/ws", ip.String(), port))
						}
					}
					dns := strings.TrimSuffix(strings.TrimSpace(doc.Self.DNSName), ".")
					if dns != "" {
						out.DNSName = dns
						// Prefer direct daemon port over unverified port-443 Tailscale Serve.
						out.Endpoints = append(out.Endpoints, fmt.Sprintf("ws://%s:%d/ws", dns, port))
					}
				}
			}
		}
	}
	// Fallback: include any 100.64.0.0/10 interface IP only when tailscale CLI wasn't available/parsed.
	if !cliStatusParsed && len(out.Endpoints) == 0 && tailscaleCGNAT != nil {
		for _, ep := range EnumerateAddresses(port) {
			hostPart := strings.TrimPrefix(ep, "ws://")
			hostPart = strings.TrimSuffix(hostPart, "/ws")
			h, _, splitErr := net.SplitHostPort(hostPart)
			if splitErr != nil {
				continue
			}
			ip := net.ParseIP(h)
			if ip == nil || ip.To4() == nil || !tailscaleCGNAT.Contains(ip) {
				continue
			}
			out.Running = true
			out.Endpoints = append(out.Endpoints, ep)
			if out.SelfIP == "" {
				out.SelfIP = ip.String()
			}
		}
	}

	tsCacheMu.Lock()
	tsCacheAt = time.Now()
	tsCachePort = port
	tsCacheVal = out
	tsCacheMu.Unlock()
	return out
}

// EnumerateAddresses lists 127.0.0.1, LAN IPv4 addresses, and Tailscale 100.64.0.0/10 addresses.
func EnumerateAddresses(port int) []string {
	var lan []string
	var tailscale []string
	seen := map[string]bool{}

	_, tsNet, _ := net.ParseCIDR("100.64.0.0/10")

	ifaces, err := net.Interfaces()
	if err == nil {
		for _, iface := range ifaces {
			if (iface.Flags&net.FlagUp) == 0 || (iface.Flags&net.FlagLoopback) != 0 {
				continue
			}
			addrs, err := iface.Addrs()
			if err != nil {
				continue
			}
			for _, a := range addrs {
				ipNet, ok := a.(*net.IPNet)
				if !ok {
					continue
				}
				ip4 := ipNet.IP.To4()
				if ip4 == nil || ip4.IsLoopback() || ip4.IsLinkLocalUnicast() {
					continue
				}
				ep := fmt.Sprintf("ws://%s:%d/ws", ip4.String(), port)
				if seen[ep] {
					continue
				}
				seen[ep] = true
				if tsNet != nil && tsNet.Contains(ip4) {
					tailscale = append(tailscale, ep)
				} else {
					lan = append(lan, ep)
				}
			}
		}
	}

	out := make([]string, 0, len(lan)+len(tailscale)+1)
	out = append(out, lan...)
	out = append(out, tailscale...)
	out = append(out, fmt.Sprintf("ws://127.0.0.1:%d/ws", port))
	return out
}

type Advertiser struct {
	mu        sync.Mutex
	udpConn   *net.UDPConn
	mdnsCmd   *exec.Cmd
	mdnsPipeW *os.File
	mdnsDone  chan struct{}
	cancel    context.CancelFunc
}

func StartAdvertiser(ctx context.Context, info proto.HostInfo) *Advertiser {
	actx, cancel := context.WithCancel(ctx)
	adv := &Advertiser{cancel: cancel}

	loopbackOnly := IsLoopbackListenAddr(info.ListenAddr)

	// 1. UDP Discovery responder on info.Port (bound strictly to 127.0.0.1 when daemon is loopback-only,
	// preventing LAN exposure while still answering local loopback discovery probes).
	udpBindIP := net.IPv4zero
	if loopbackOnly {
		udpBindIP = net.IPv4(127, 0, 0, 1)
	}
	pc, err := net.ListenUDP("udp4", &net.UDPAddr{IP: udpBindIP, Port: info.Port})
	if err == nil {
		adv.udpConn = pc
		go func() {
			<-actx.Done()
			_ = pc.Close()
		}()
		go func() {
			buf := make([]byte, 512)
			for {
				n, raddr, rErr := pc.ReadFromUDP(buf)
				if rErr != nil {
					return
				}
				if strings.TrimSpace(string(buf[:n])) != DiscoverProbeMagic {
					continue
				}
				addrs := EnumerateAddresses(info.Port)
				if loopbackOnly {
					addrs = []string{fmt.Sprintf("ws://127.0.0.1:%d/ws", info.Port)}
				}
				resp := ProbeResponse{
					Kind:     "MILO_ANNOUNCE_V1",
					ServerID: info.ServerID,
					Name:     info.Name,
					OSKind:   info.OSKind,
					Port:     info.Port,
					Addrs:    addrs,
					Version:  info.Version,
				}
				payload, mErr := json.Marshal(resp)
				if mErr == nil {
					_, _ = pc.WriteToUDP(payload, raddr)
				}
			}
		}()
	}

	// 2. macOS Bonjour registration via native dns-sd (zero external deps).
	// Skip Bonjour registration when bound exclusively to loopback (e.g. unit/integration tests).
	// Wrap via stdin-EOF parent-death pipe so dns-sd terminates even if milod receives SIGKILL.
	if !loopbackOnly && runtime.GOOS == "darwin" {
		if path, lErr := exec.LookPath("dns-sd"); lErr == nil {
			dnsArgs := []string{
				"-R",
				"Milo-" + info.Name,
				"_milo._tcp",
				"local",
				fmt.Sprintf("%d", info.Port),
				"id=" + info.ServerID,
				"os=" + info.OSKind,
				"v=" + info.Version,
			}
			var cmd *exec.Cmd
			var pipeR, pipeW *os.File
			if shPath, shErr := exec.LookPath("sh"); shErr == nil {
				if pr, pw, pErr := os.Pipe(); pErr == nil {
					pipeR, pipeW = pr, pw
					shArgs := append([]string{
						"-c",
						`trap 'kill "$p" 2>/dev/null' TERM INT HUP EXIT; "$0" "$@" >/dev/null 2>&1 & p=$!; read _ || true; kill "$p" 2>/dev/null; wait "$p" 2>/dev/null`,
						path,
					}, dnsArgs...)
					cmd = exec.CommandContext(actx, shPath, shArgs...)
					cmd.Stdin = pipeR
				}
			}
			if cmd == nil {
				cmd = exec.CommandContext(actx, path, dnsArgs...)
			}
			configureMDNSProcAttr(cmd)
			if sErr := cmd.Start(); sErr == nil {
				if pipeR != nil {
					_ = pipeR.Close()
				}
				done := make(chan struct{})
				adv.mu.Lock()
				adv.mdnsCmd = cmd
				adv.mdnsPipeW = pipeW
				adv.mdnsDone = done
				adv.mu.Unlock()
				// Single dedicated reaper prevents zombie/orphan dns-sd processes.
				go func() {
					_ = cmd.Wait()
					close(done)
				}()
			} else {
				if pipeR != nil {
					_ = pipeR.Close()
				}
				if pipeW != nil {
					_ = pipeW.Close()
				}
			}
		}
	}

	return adv
}

func (a *Advertiser) Stop() {
	if a == nil {
		return
	}
	if a.cancel != nil {
		a.cancel()
	}
	if a.udpConn != nil {
		_ = a.udpConn.Close()
	}
	a.mu.Lock()
	cmd := a.mdnsCmd
	pipeW := a.mdnsPipeW
	done := a.mdnsDone
	a.mdnsCmd = nil
	a.mdnsPipeW = nil
	a.mdnsDone = nil
	a.mu.Unlock()
	if pipeW != nil {
		_ = pipeW.Close()
	}
	if cmd != nil && cmd.Process != nil {
		terminateMDNSProcess(cmd.Process)
	}
	if done != nil {
		select {
		case <-done:
		case <-time.After(1 * time.Second):
		}
	}
}

func subnetBroadcastIPv4(ipNet *net.IPNet) net.IP {
	if ipNet == nil {
		return nil
	}
	ip4 := ipNet.IP.To4()
	if ip4 == nil || ip4.IsLoopback() || ip4.IsLinkLocalUnicast() {
		return nil
	}
	mask := ipNet.Mask
	if len(mask) == net.IPv6len {
		mask = mask[12:]
	}
	if len(mask) != net.IPv4len {
		return nil
	}
	bcast := make(net.IP, net.IPv4len)
	for i := 0; i < net.IPv4len; i++ {
		bcast[i] = ip4[i] | ^mask[i]
	}
	return bcast
}

// ProbeLAN broadcasts MILO_DISCOVER_V1 and collects live milod hosts within timeout.
func ProbeLAN(port int, timeout time.Duration) []ProbeResponse {
	conn, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4zero, Port: 0})
	if err != nil {
		return nil
	}
	defer conn.Close()

	_ = conn.SetDeadline(time.Now().Add(timeout))
	targetSeen := map[string]bool{}
	var targets []*net.UDPAddr
	addTarget := func(ip net.IP) {
		if ip == nil {
			return
		}
		k := ip.String()
		if targetSeen[k] {
			return
		}
		targetSeen[k] = true
		targets = append(targets, &net.UDPAddr{IP: ip, Port: port})
	}
	addTarget(net.IPv4bcast)
	addTarget(net.IPv4(127, 0, 0, 1))
	if ifaces, iErr := net.Interfaces(); iErr == nil {
		for _, iface := range ifaces {
			if (iface.Flags&net.FlagUp) == 0 || (iface.Flags&net.FlagLoopback) != 0 || (iface.Flags&net.FlagBroadcast) == 0 {
				continue
			}
			addrs, aErr := iface.Addrs()
			if aErr != nil {
				continue
			}
			for _, a := range addrs {
				if ipNet, ok := a.(*net.IPNet); ok {
					addTarget(subnetBroadcastIPv4(ipNet))
				}
			}
		}
	}
	for _, addr := range targets {
		_, _ = conn.WriteToUDP([]byte(DiscoverProbeMagic), addr)
	}

	seen := map[string]bool{}
	var results []ProbeResponse
	buf := make([]byte, 4096)
	for {
		n, _, err := conn.ReadFromUDP(buf)
		if err != nil {
			break
		}
		var pr ProbeResponse
		if json.Unmarshal(buf[:n], &pr) == nil && pr.ServerID != "" && !seen[pr.ServerID] {
			seen[pr.ServerID] = true
			results = append(results, pr)
		}
	}
	return results
}
