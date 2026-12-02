//go:build windows

package providers

import (
	"os"
	"syscall"
)

func configureProcAttr(_ **syscall.SysProcAttr) {}

func terminateProcessGroup(p *os.Process) {
	if p != nil {
		_ = p.Kill()
	}
}
