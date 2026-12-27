//go:build android

package tsnetembed

import "tailscale.com/net/netmon"

func updateAndroidRouteHints(ifName, gateway string) {
	netmon.UpdateLastKnownDefaultRouteInterface(ifName)
	netmon.UpdateLastKnownDefaultGateway(gateway)
}
