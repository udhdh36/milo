//go:build windows

package tunnel

import (
	"os"
	"os/exec"
	"time"
)

func configureTunnelProcAttr(cmd *exec.Cmd) {
	if cmd == nil {
		return
	}
	cmd.WaitDelay = 2 * time.Second
}

func terminateTunnelProcess(p *os.Process, _ <-chan struct{}) {
	if p != nil {
		_ = p.Kill()
	}
}
