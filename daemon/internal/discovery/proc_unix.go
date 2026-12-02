//go:build !windows

package discovery

import (
	"os"
	"os/exec"
	"syscall"
	"time"
)

func configureMDNSProcAttr(cmd *exec.Cmd) {
	if cmd == nil {
		return
	}
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	cmd.WaitDelay = 1 * time.Second
}

func terminateMDNSProcess(p *os.Process) {
	if p == nil || p.Pid <= 0 {
		return
	}
	_ = syscall.Kill(-p.Pid, syscall.SIGTERM)
	_ = p.Kill()
}
