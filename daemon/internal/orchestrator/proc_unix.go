//go:build !windows

package orchestrator

import (
	"os"
	"os/exec"
	"syscall"
	"time"
)

func configureExecProcAttr(cmd *exec.Cmd) {
	if cmd == nil {
		return
	}
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	cmd.WaitDelay = 2 * time.Second
	cmd.Cancel = func() error {
		terminateExecProcessGroup(cmd.Process)
		return nil
	}
}

func terminateExecProcessGroup(p *os.Process) {
	if p == nil || p.Pid <= 0 {
		return
	}
	pid := p.Pid
	_ = syscall.Kill(-pid, syscall.SIGTERM)
	// Poll synchronously while child is still un-reaped (preventing PID/PGID reuse races);
	// escalate to SIGKILL only if the process group is still alive after the grace window.
	deadline := time.Now().Add(250 * time.Millisecond)
	for time.Now().Before(deadline) {
		if err := syscall.Kill(-pid, 0); err != nil {
			return
		}
		time.Sleep(25 * time.Millisecond)
	}
	if err := syscall.Kill(-pid, 0); err == nil {
		_ = syscall.Kill(-pid, syscall.SIGKILL)
	}
}
