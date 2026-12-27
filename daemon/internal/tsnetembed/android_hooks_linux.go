//go:build linux || android

package tsnetembed

import (
	"encoding/json"
	"net"
	"strings"
	"sync"

	_ "tailscale.com/feature/androidbin"
	"tailscale.com/net/netmon"
)

type PlatformInterfaceSpec struct {
	Name     string   `json:"name"`
	Index    int      `json:"index"`
	MTU      int      `json:"mtu"`
	Up       bool     `json:"up"`
	Loopback bool     `json:"loopback"`
	CIDRs    []string `json:"cidrs"`
}

type PlatformNetworkSnapshot struct {
	DefaultRouteInterface string                  `json:"defaultRouteInterface"`
	DefaultGateway        string                  `json:"defaultGateway"`
	Interfaces            []PlatformInterfaceSpec `json:"interfaces"`
}

var (
	platformIfMu   sync.RWMutex
	platformIfList []netmon.Interface
	getterInitOnce sync.Once
)

// UpdatePlatformNetworkInterfaces updates Tailscale netmon with active Android LinkProperties
// interfaces (e.g., physical wlan0 / rmnet_data0 alongside active VPN routes) so magicsock
// discovers LAN/IPv6 direct P2P paths even on Android 11+ where netlink RTM_GETLINK is blocked.
func UpdatePlatformNetworkInterfaces(rawJSON string) error {
	trimmed := strings.TrimSpace(rawJSON)
	if trimmed == "" {
		return nil
	}
	var snap PlatformNetworkSnapshot
	if err := json.Unmarshal([]byte(trimmed), &snap); err != nil {
		return err
	}

	updateAndroidRouteHints(
		strings.TrimSpace(snap.DefaultRouteInterface),
		strings.TrimSpace(snap.DefaultGateway),
	)

	parsed := make([]netmon.Interface, 0, len(snap.Interfaces))
	for idx, spec := range snap.Interfaces {
		name := strings.TrimSpace(spec.Name)
		if name == "" {
			continue
		}
		var addrs []net.Addr
		for _, cidr := range spec.CIDRs {
			c := strings.TrimSpace(cidr)
			if c == "" {
				continue
			}
			if ip, ipNet, err := net.ParseCIDR(c); err == nil && ip != nil && ipNet != nil {
				addrs = append(addrs, &net.IPNet{IP: ip, Mask: ipNet.Mask})
			} else if ip := net.ParseIP(c); ip != nil {
				bits := 128
				if ip4 := ip.To4(); ip4 != nil {
					ip = ip4
					bits = 32
				}
				addrs = append(addrs, &net.IPNet{IP: ip, Mask: net.CIDRMask(bits, bits)})
			}
		}
		if len(addrs) == 0 {
			continue
		}
		flags := net.Flags(0)
		if spec.Up {
			flags |= net.FlagUp | net.FlagRunning
		}
		if spec.Loopback {
			flags |= net.FlagLoopback
		} else {
			flags |= net.FlagBroadcast | net.FlagMulticast
		}
		mtu := spec.MTU
		if mtu <= 0 {
			mtu = 1500
		}
		ifIndex := spec.Index
		if ifIndex <= 0 {
			ifIndex = idx + 1
		}
		parsed = append(parsed, netmon.Interface{
			Interface: &net.Interface{
				Index: ifIndex,
				MTU:   mtu,
				Name:  name,
				Flags: flags,
			},
			AltAddrs: addrs,
		})
	}

	platformIfMu.Lock()
	platformIfList = parsed
	platformIfMu.Unlock()

	if len(parsed) > 0 {
		getterInitOnce.Do(func() {
			netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) {
				platformIfMu.RLock()
				cur := make([]netmon.Interface, len(platformIfList))
				copy(cur, platformIfList)
				platformIfMu.RUnlock()
				if len(cur) > 0 {
					return cur, nil
				}
				// Fall back to stdlib / androidbin hook if cleared.
				ifs, err := net.Interfaces()
				if err != nil {
					if f, ok := netmon.HookInterfacesFallback.GetOk(); ok {
						return f()
					}
					return nil, err
				}
				out := make([]netmon.Interface, len(ifs))
				for i := range ifs {
					out[i].Interface = &ifs[i]
				}
				return out, nil
			})
		})
	}
	return nil
}
