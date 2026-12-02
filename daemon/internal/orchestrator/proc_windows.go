//go:build windows

package orchestrator

import (
	"os"
	"os/exec"
	"time"
)

func configureExecProcAttr(cmd *exec.Cmd) {
	if cmd == nil {
		return
	}
	cmd.WaitDelay = 2 * time.Second
}

func terminateExecProcessGroup(p *os.Process) {
	if p == nil {
		return
	}
	_ = p.Kill()
}
