//go:build windows

package discovery

import (
	"os"
	"os/exec"
	"time"
)

func configureMDNSProcAttr(cmd *exec.Cmd) {
	if cmd == nil {
		return
	}
	cmd.WaitDelay = 1 * time.Second
}

func terminateMDNSProcess(p *os.Process) {
	if p == nil {
		return
	}
	_ = p.Kill()
}
