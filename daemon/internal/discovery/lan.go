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

type tailscaleRawState struct {
	installed bool
	running   bool
	selfIP    string
	dnsName   string
	ips       []string
	ipv6s     []string
}

type addrRawState struct {
	lan        []string
	tailscale  []string
	virtualLAN []string
}

const (
	tailscaleCacheTTL = 30 * time.Second
	addrCacheTTL      = 15 * time.Second
)

var (
	tsCacheMu         sync.Mutex
	tsCacheAt         time.Time
	tsCachePopulated  bool
	tsCacheRefreshing bool
	tsCacheRaw        tailscaleRawState

	addrCacheMu         sync.Mutex
	addrCacheAt         time.Time
	addrCachePopulated  bool
	addrCacheRefreshing bool
	addrCacheRaw        addrRawState
)

// WarmAsync triggers non-blocking background warmup of network interface and Tailscale caches
// so callers holding locks (e.g. store hostInfo snapshots) never stall on OS probes.
func WarmAsync() {
	addrCacheMu.Lock()
	needAddr := !addrCachePopulated && !addrCacheRefreshing
	if needAddr {
		addrCacheRefreshing = true
	}
	addrCacheMu.Unlock()
	if needAddr {
		go refreshAddrCache()
	}

	tsCacheMu.Lock()
	needTS := !tsCachePopulated && !tsCacheRefreshing
	if needTS {
		tsCacheRefreshing = true
	}
	tsCacheMu.Unlock()
	if needTS {
		go refreshTailscaleCache()
	}
}

func wsEndpointForHostPort(host string, port int) string {
	clean := strings.Trim(strings.TrimSpace(host), "[]")
	return fmt.Sprintf("ws://%s/ws", net.JoinHostPort(clean, fmt.Sprintf("%d", port)))
}

func formatTailscaleInfo(raw tailscaleRawState, port int) TailscaleInfo {
	out := TailscaleInfo{
		Installed: raw.installed,
		Running:   raw.running,
		SelfIP:    raw.selfIP,
		DNSName:   raw.dnsName,
	}
	if raw.running {
		eps := make([]string, 0, len(raw.ips)+len(raw.ipv6s)+1)
		for _, ip := range raw.ips {
			eps = append(eps, wsEndpointForHostPort(ip, port))
		}
		if raw.dnsName != "" {
			// Prefer direct daemon port over unverified port-443 Tailscale Serve.
			eps = append(eps, wsEndpointForHostPort(raw.dnsName, port))
		}
		for _, ip6 := range raw.ipv6s {
			eps = append(eps, wsEndpointForHostPort(ip6, port))
		}
		out.Endpoints = eps
	}
	return out
}

func probeTailscaleRaw() tailscaleRawState {
	var out tailscaleRawState
	cliStatusParsed := false
	bin, err := exec.LookPath("tailscale")
	if err != nil {
		// Check macOS Tailscale app bundle and common Linux/Snap install paths
		for _, cand := range []string{
			"/Applications/Tailscale.app/Contents/MacOS/Tailscale",
			"/usr/bin/tailscale",
			"/usr/sbin/tailscale",
			"/usr/local/bin/tailscale",
			"/snap/bin/tailscale",
		} {
			if st, stErr := os.Stat(cand); stErr == nil && !st.IsDir() {
				bin = cand
				break
			}
		}
	}
	if bin != "" {
		out.installed = true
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
				out.running = strings.EqualFold(doc.BackendState, "Running")
				if out.running {
					for _, ipStr := range doc.Self.TailscaleIPs {
						ip := net.ParseIP(strings.TrimSpace(ipStr))
						if ip == nil {
							continue
						}
						if ip4 := ip.To4(); ip4 != nil {
							s := ip4.String()
							if out.selfIP == "" {
								out.selfIP = s
							}
							out.ips = append(out.ips, s)
						} else if tailscaleULAIPv6 != nil && tailscaleULAIPv6.Contains(ip) {
							out.ipv6s = append(out.ipv6s, ip.String())
						}
					}
					if out.selfIP == "" && len(out.ipv6s) > 0 {
						out.selfIP = out.ipv6s[0]
					}
					dns := strings.TrimSuffix(strings.TrimSpace(doc.Self.DNSName), ".")
					if dns != "" {
						out.dnsName = dns
					}
				}
			}
		}
	}
	// Fallback: include any 100.64.0.0/10 interface IP only when tailscale CLI wasn't available/parsed.
	if !cliStatusParsed && len(out.ips) == 0 {
		rawAddrs := getCachedAddrsRaw()
		for _, ipStr := range rawAddrs.tailscale {
			out.running = true
			out.ips = append(out.ips, ipStr)
			if out.selfIP == "" {
				out.selfIP = ipStr
			}
		}
	}
	return out
}

func refreshTailscaleCache() {
	raw := probeTailscaleRaw()
	tsCacheMu.Lock()
	tsCacheRaw = raw
	tsCacheAt = time.Now()
	tsCachePopulated = true
	tsCacheRefreshing = false
	tsCacheMu.Unlock()
}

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

var tailscaleULAIPv6 = func() *net.IPNet {
	_, n, _ := net.ParseCIDR("fd7a:115c:a1e0::/48")
	return n
}()

// DetectTailscaleStatus queries the local tailscale CLI via a stale-while-revalidate cache
// so callers (including store snapshots under mutex) NEVER block on a 700ms subprocess.
func DetectTailscaleStatus(port int) TailscaleInfo {
	tsCacheMu.Lock()
	populated := tsCachePopulated
	raw := tsCacheRaw
	stale := !populated || time.Since(tsCacheAt) >= tailscaleCacheTTL
	trigger := stale && !tsCacheRefreshing
	if trigger {
		tsCacheRefreshing = true
	}
	tsCacheMu.Unlock()

	if trigger {
		go refreshTailscaleCache()
	}
	if populated {
		return formatTailscaleInfo(raw, port)
	}
	// Cold-start non-blocking fallback: synthesize from cached 100.64.0.0/10 interfaces while
	// the background tailscale CLI probe populates MagicDNS + Installed status.
	var fallback tailscaleRawState
	addrCacheMu.Lock()
	addrReady := addrCachePopulated
	tsIPs := addrCacheRaw.tailscale
	addrCacheMu.Unlock()
	if addrReady && len(tsIPs) > 0 {
		fallback.running = true
		fallback.selfIP = tsIPs[0]
		fallback.ips = tsIPs
	}
	return formatTailscaleInfo(fallback, port)
}

func isVirtualBridgeInterfaceName(name string) bool {
	lower := strings.ToLower(strings.TrimSpace(name))
	for _, prefix := range []string{
		"docker", "br-", "virbr", "veth", "cni", "podman", "flannel", "cali",
		"lxdbr", "incusbr", "vboxnet", "vmnet", "awdl", "llw", "anpi", "utun",
		"wg", "tun", "tap", "kube-", "cilium",
	} {
		if strings.HasPrefix(lower, prefix) {
			return true
		}
	}
	return false
}

func probeAddrsRaw() addrRawState {
	var out addrRawState
	seen := map[string]bool{}
	ifaces, err := net.Interfaces()
	if err == nil {
		for _, iface := range ifaces {
			if (iface.Flags&net.FlagUp) == 0 || (iface.Flags&net.FlagLoopback) != 0 {
				continue
			}
			isVirt := isVirtualBridgeInterfaceName(iface.Name)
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
				ipStr := ip4.String()
				if seen[ipStr] {
					continue
				}
				seen[ipStr] = true
				if tailscaleCGNAT != nil && tailscaleCGNAT.Contains(ip4) {
					out.tailscale = append(out.tailscale, ipStr)
				} else if isVirt {
					out.virtualLAN = append(out.virtualLAN, ipStr)
				} else {
					out.lan = append(out.lan, ipStr)
				}
			}
		}
	}
	return out
}

func refreshAddrCache() {
	raw := probeAddrsRaw()
	addrCacheMu.Lock()
	addrCacheRaw = raw
	addrCacheAt = time.Now()
	addrCachePopulated = true
	addrCacheRefreshing = false
	addrCacheMu.Unlock()
}

func getCachedAddrsRaw() addrRawState {
	addrCacheMu.Lock()
	populated := addrCachePopulated
	raw := addrCacheRaw
	stale := !populated || time.Since(addrCacheAt) >= addrCacheTTL
	trigger := populated && stale && !addrCacheRefreshing
	if trigger {
		addrCacheRefreshing = true
	}
	addrCacheMu.Unlock()

	if populated {
		if trigger {
			go refreshAddrCache()
		}
		return raw
	}
	// First cold call: probe once synchronously (<1ms) so initial LAN addresses are immediately available.
	raw = probeAddrsRaw()
	addrCacheMu.Lock()
	addrCacheRaw = raw
	addrCacheAt = time.Now()
	addrCachePopulated = true
	addrCacheRefreshing = false
	addrCacheMu.Unlock()
	return raw
}

// EnumerateAddresses lists LAN IPv4 addresses, Tailscale 100.64.0.0/10 addresses, and 127.0.0.1.
// Virtual container/VM bridge interfaces (docker0, br-*, virbr*, veth*, etc.) are deprioritized
// behind real LAN NICs so pairing QR codes always prioritize reachable host LAN addresses.
// Uses stale-while-revalidate caching so repeated calls never block on net.Interfaces().
func EnumerateAddresses(port int) []string {
	raw := getCachedAddrsRaw()
	out := make([]string, 0, len(raw.lan)+len(raw.tailscale)+len(raw.virtualLAN)+1)
	for _, ip := range raw.lan {
		out = append(out, fmt.Sprintf("ws://%s:%d/ws", ip, port))
	}
	for _, ip := range raw.tailscale {
		out = append(out, fmt.Sprintf("ws://%s:%d/ws", ip, port))
	}
	if len(raw.lan) == 0 {
		for _, ip := range raw.virtualLAN {
			out = append(out, fmt.Sprintf("ws://%s:%d/ws", ip, port))
		}
	}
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

	// 2. mDNS registration: macOS Bonjour (dns-sd) or Linux Avahi (avahi-publish-service).
	// Skip mDNS registration when bound exclusively to loopback (e.g. unit/integration tests).
	// Wrap via stdin-EOF parent-death pipe so the publisher terminates even if milod receives SIGKILL.
	if !loopbackOnly && (runtime.GOOS == "darwin" || runtime.GOOS == "linux") {
		var mdnsPath string
		var mdnsArgs []string
		if runtime.GOOS == "darwin" {
			if path, lErr := exec.LookPath("dns-sd"); lErr == nil {
				mdnsPath = path
				mdnsArgs = []string{
					"-R",
					"Milo-" + info.Name,
					"_milo._tcp",
					"local",
					fmt.Sprintf("%d", info.Port),
					"id=" + info.ServerID,
					"os=" + info.OSKind,
					"v=" + info.Version,
				}
			}
		} else if runtime.GOOS == "linux" {
			for _, cand := range []string{"avahi-publish-service", "/usr/bin/avahi-publish-service", "avahi-publish", "/usr/bin/avahi-publish"} {
				var found string
				if strings.HasPrefix(cand, "/") {
					if st, stErr := os.Stat(cand); stErr == nil && !st.IsDir() {
						found = cand
					}
				} else if p, lErr := exec.LookPath(cand); lErr == nil {
					found = p
				}
				if found != "" {
					mdnsPath = found
					if strings.HasSuffix(found, "avahi-publish-service") {
						mdnsArgs = []string{
							"Milo-" + info.Name,
							"_milo._tcp",
							fmt.Sprintf("%d", info.Port),
							"id=" + info.ServerID,
							"os=" + info.OSKind,
							"v=" + info.Version,
						}
					} else {
						mdnsArgs = []string{
							"-s",
							"Milo-" + info.Name,
							"_milo._tcp",
							fmt.Sprintf("%d", info.Port),
							"id=" + info.ServerID,
							"os=" + info.OSKind,
							"v=" + info.Version,
						}
					}
					break
				}
			}
		}
		if mdnsPath != "" {
			var cmd *exec.Cmd
			var pipeR, pipeW *os.File
			if shPath, shErr := exec.LookPath("sh"); shErr == nil {
				if pr, pw, pErr := os.Pipe(); pErr == nil {
					pipeR, pipeW = pr, pw
					shArgs := append([]string{
						"-c",
						`trap 'kill "$p" 2>/dev/null' TERM INT HUP EXIT; "$0" "$@" >/dev/null 2>&1 & p=$!; read _ || true; kill "$p" 2>/dev/null; wait "$p" 2>/dev/null`,
						mdnsPath,
					}, mdnsArgs...)
					cmd = exec.CommandContext(actx, shPath, shArgs...)
					cmd.Stdin = pipeR
				}
			}
			if cmd == nil {
				cmd = exec.CommandContext(actx, mdnsPath, mdnsArgs...)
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
				// Single dedicated reaper prevents zombie/orphan mDNS processes.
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
