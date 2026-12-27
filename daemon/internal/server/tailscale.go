package server

import (
	"context"
	"fmt"
	"net/url"
	"path/filepath"
	"strings"
	"time"

	"milo.nexusai/daemon/internal/discovery"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/tsnetembed"
)

func (s *Server) embeddedTailscaleStateDir() string {
	return filepath.Join(s.Store.DataDir(), "tsnet")
}

func (s *Server) StartEmbeddedTailscale(controlURL, authKey, hostname string, interactive bool) (tsnetembed.StatusSnapshot, error) {
	_, savedControl, savedHost := s.Store.EmbeddedTailscaleConfig()
	effControl := strings.TrimSpace(controlURL)
	if effControl == "" {
		effControl = savedControl
	}
	if effControl != "" {
		u, err := url.Parse(effControl)
		if err != nil || !strings.EqualFold(u.Scheme, "https") || strings.TrimSpace(u.Host) == "" {
			return s.EmbeddedTS.Status(), fmt.Errorf("controlUrl must be a valid https:// URL")
		}
		vCtx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		_, vErr := providers.ValidatePublicFetchURL(vCtx, effControl)
		cancel()
		if vErr != nil {
			return s.EmbeddedTS.Status(), fmt.Errorf("invalid controlUrl: %w", vErr)
		}
	}
	effHost := strings.TrimSpace(hostname)
	if effHost == "" {
		effHost = savedHost
	}
	if effHost == "" {
		effHost = discovery.DefaultHostName()
	}
	s.Store.SetEmbeddedTailscaleConfig(true, effControl, effHost)

	cfg := tsnetembed.Config{
		StateDir:    s.embeddedTailscaleStateDir(),
		Hostname:    effHost,
		ControlURL:  effControl,
		AuthKey:     strings.TrimSpace(authKey),
		ListenPort:  s.Store.Port(),
		HTTPHandler: s.Handler(),
	}
	var (
		info tsnetembed.LocalBridgeInfo
		err  error
	)
	if interactive {
		info, err = s.EmbeddedTS.StartInteractiveLogin(cfg)
	} else {
		info, err = s.EmbeddedTS.Start(cfg)
	}
	s.Store.SetEmbeddedTailscaleEndpoints(info.Status.Endpoints)
	return info.Status, err
}

// AutoStartEmbeddedTailscaleAsync restores the built-in userspace Tailscale listener in the background
// after milod's primary HTTP/WS listener is already serving, preserving < 150ms cold-start latency.
func (s *Server) AutoStartEmbeddedTailscaleAsync() {
	enabled, controlURL, hostname := s.Store.EmbeddedTailscaleConfig()
	if !enabled {
		return
	}
	go func() {
		_, _ = s.StartEmbeddedTailscale(controlURL, "", hostname, false)
	}()
}

func (s *Server) StopEmbeddedTailscale(persistDisabled bool) tsnetembed.StatusSnapshot {
	if persistDisabled {
		_, controlURL, hostname := s.Store.EmbeddedTailscaleConfig()
		s.Store.SetEmbeddedTailscaleConfig(false, controlURL, hostname)
	}
	snap := s.EmbeddedTS.Stop()
	s.Store.SetEmbeddedTailscaleEndpoints(nil)
	return snap
}

func (s *Server) LogoutEmbeddedTailscale() tsnetembed.StatusSnapshot {
	_, controlURL, hostname := s.Store.EmbeddedTailscaleConfig()
	s.Store.SetEmbeddedTailscaleConfig(false, controlURL, hostname)
	snap := s.EmbeddedTS.Logout(s.embeddedTailscaleStateDir())
	s.Store.SetEmbeddedTailscaleEndpoints(nil)
	return snap
}
