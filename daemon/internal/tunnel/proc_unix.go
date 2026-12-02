//go:build !windows

package tunnel

import (
	"os"
	"os/exec"
	"syscall"
	"time"
)

func configureTunnelProcAttr(cmd *exec.Cmd) {
	if cmd == nil {
		return
	}
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	cmd.WaitDelay = 2 * time.Second
}

func terminateTunnelProcess(p *os.Process, done <-chan struct{}) {
	if p == nil || p.Pid <= 0 {
		return
	}
	pid := p.Pid
	_ = syscall.Kill(-pid, syscall.SIGTERM)
	if done != nil {
		select {
		case <-done:
			return
		case <-time.After(300 * time.Millisecond):
		}
		select {
		case <-done:
			return
		default:
			_ = syscall.Kill(-pid, syscall.SIGKILL)
		}
	}
}
