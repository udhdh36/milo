package providers

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/exec"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

const (
	agyACPPoolMaxIdle = 2
	agyACPPoolIdleTTL = 3 * time.Minute
)

// agyACPWorker holds a live `agy acp` stdio JSON-RPC subprocess that can serve
// multiple sequential turns cleanly, eliminating the ~3s cold-start penalty on
// follow-up turns while preserving strict per-turn cancellation isolation.
type agyACPWorker struct {
	key            string
	cmd            *exec.Cmd
	stdin          io.WriteCloser
	scanner        *bufio.Scanner
	errBuf         *cappedSafeBuffer
	errDone        chan struct{}
	initialized    bool
	supportsResume bool
	nextRPCID      int
	lastUsed       time.Time
	closed         atomic.Bool
	closeOnce      sync.Once
}

func (w *agyACPWorker) allocID() int {
	w.nextRPCID++
	return w.nextRPCID
}

func (w *agyACPWorker) writeRPC(id any, method string, params any) error {
	msg := map[string]any{"jsonrpc": "2.0", "method": method, "params": params}
	if id != nil {
		msg["id"] = id
	}
	b, err := json.Marshal(msg)
	if err != nil {
		return err
	}
	_, err = w.stdin.Write(append(b, '\n'))
	return err
}

func (w *agyACPWorker) writeResp(id json.RawMessage, result any) error {
	msg := map[string]any{"jsonrpc": "2.0", "id": id, "result": result}
	b, err := json.Marshal(msg)
	if err != nil {
		return err
	}
	_, err = w.stdin.Write(append(b, '\n'))
	return err
}

// watchTurnCancel terminates the worker's process group immediately if ctx is cancelled
// mid-turn, unblocking scanner.Scan() and tainting the worker so it is never reused.
func (w *agyACPWorker) watchTurnCancel(ctx context.Context) func() {
	if ctx == nil || ctx.Done() == nil {
		return func() {}
	}
	done := make(chan struct{})
	exited := make(chan struct{})
	go func() {
		defer close(exited)
		select {
		case <-ctx.Done():
			w.Close()
		case <-done:
		}
	}()
	var once sync.Once
	return func() {
		once.Do(func() {
			close(done)
			<-exited
		})
	}
}

func (w *agyACPWorker) Close() {
	if w == nil {
		return
	}
	w.closed.Store(true)
	w.closeOnce.Do(func() {
		if w.stdin != nil {
			_ = w.stdin.Close()
		}
		if w.cmd != nil && w.cmd.Process != nil {
			terminateProcessGroup(w.cmd.Process)
		}
		if w.errDone != nil {
			<-w.errDone
		}
		if w.cmd != nil {
			_ = w.cmd.Wait()
		}
	})
}

type agyACPWorkerPool struct {
	mu     sync.Mutex
	idle   []*agyACPWorker
	reaper *time.Timer
	ttl    time.Duration
}

var warmAgyACPPool = &agyACPWorkerPool{
	ttl: agyACPPoolIdleTTL,
}

// agyWorkerPoolKey keys warm `agy acp` workers by binary path + runtime secrets revision
// (and GEMINI_API_KEY env override), intentionally excluding workdir because every
// session/new, session/resume, and session/load JSON-RPC request passes its own `cwd`.
// This lets warm workers be reused across all projects, sessions, and git worktrees.
func agyWorkerPoolKey(bin, _ string) string {
	return fmt.Sprintf("%s\x00%d\x00%s", bin, currentSecretsRevision(), os.Getenv("GEMINI_API_KEY"))
}

func newAgyACPWorker(bin, workdir, key string) (*agyACPWorker, error) {
	// Anchor the pooled worker process in a stable existing directory (user home when available)
	// so deleting a session worktree later never breaks the reused worker; per-session `cwd` is
	// always passed explicitly in session/new, session/resume, and session/load.
	spawnDir := workdir
	if home, err := os.UserHomeDir(); err == nil && home != "" {
		if st, sErr := os.Stat(home); sErr == nil && st.IsDir() {
			spawnDir = home
		}
	}
	// Spawn with Background so healthy workers can be returned to the warm pool after a turn.
	// Per-turn cancellation is enforced by watchTurnCancel(ctx) on every active lease.
	cmd, stdin, stdout, stderr, _, err := startProcessGroupCmdWithIO(context.Background(), "Antigravity", bin, []string{"acp"}, spawnDir, true)
	if err != nil {
		return nil, err
	}
	errBuf := newCappedSafeBuffer(16 * 1024)
	errDone := make(chan struct{})
	go func() {
		defer close(errDone)
		_, _ = io.Copy(errBuf, stderr)
	}()
	scanner := bufio.NewScanner(stdout)
	scanner.Buffer(make([]byte, 64*1024), 4*1024*1024)
	return &agyACPWorker{
		key:      key,
		cmd:      cmd,
		stdin:    stdin,
		scanner:  scanner,
		errBuf:   errBuf,
		errDone:  errDone,
		lastUsed: time.Now(),
	}, nil
}

func (p *agyACPWorkerPool) acquire(bin, workdir, botID string, allowWarm bool) (*agyACPWorker, bool, error) {
	key := agyWorkerPoolKey(bin, workdir)
	// Older ACP versions omit sessionId on some events. Keep their process
	// and any cached MCP bindings isolated from other bots and regular chats.
	if botID != "" {
		key += "\x00bot:" + botID
	}
	if allowWarm {
		var stale []*agyACPWorker
		var picked *agyACPWorker
		now := time.Now()
		p.mu.Lock()
		ttl := p.ttl
		if ttl <= 0 {
			ttl = agyACPPoolIdleTTL
		}
		// We scan backwards. Reusing the input slice here would overwrite
		// workers we have not inspected yet when the newest key differs.
		kept := make([]*agyACPWorker, 0, len(p.idle))
		for i := len(p.idle) - 1; i >= 0; i-- {
			w := p.idle[i]
			if w == nil || w.closed.Load() || now.Sub(w.lastUsed) >= ttl {
				if w != nil {
					stale = append(stale, w)
				}
				continue
			}
			if picked == nil && w.key == key {
				picked = w
				continue
			}
			kept = append(kept, w)
		}
		// Restore chronological order (oldest first) for remaining entries.
		for i, j := 0, len(kept)-1; i < j; i, j = i+1, j-1 {
			kept[i], kept[j] = kept[j], kept[i]
		}
		p.idle = kept
		if len(p.idle) == 0 && p.reaper != nil {
			p.reaper.Stop()
			p.reaper = nil
		}
		p.mu.Unlock()
		for _, s := range stale {
			s.Close()
		}
		if picked != nil {
			return picked, true, nil
		}
	}
	w, err := newAgyACPWorker(bin, workdir, key)
	if err != nil {
		return nil, false, err
	}
	return w, false, nil
}

func (p *agyACPWorkerPool) release(w *agyACPWorker, healthy bool) {
	if w == nil {
		return
	}
	if !healthy || !w.initialized || w.closed.Load() {
		w.Close()
		return
	}
	var evicted []*agyACPWorker
	p.mu.Lock()
	w.lastUsed = time.Now()
	p.idle = append(p.idle, w)
	for len(p.idle) > agyACPPoolMaxIdle {
		evicted = append(evicted, p.idle[0])
		p.idle = p.idle[1:]
	}
	p.scheduleReaperLocked()
	p.mu.Unlock()
	for _, old := range evicted {
		old.Close()
	}
}

func (p *agyACPWorkerPool) scheduleReaperLocked() {
	if len(p.idle) == 0 {
		if p.reaper != nil {
			p.reaper.Stop()
			p.reaper = nil
		}
		return
	}
	ttl := p.ttl
	if ttl <= 0 {
		ttl = agyACPPoolIdleTTL
	}
	delay := time.Until(p.idle[0].lastUsed.Add(ttl))
	if delay < 20*time.Millisecond {
		delay = 20 * time.Millisecond
	}
	if p.reaper != nil {
		p.reaper.Stop()
	}
	p.reaper = time.AfterFunc(delay, p.reapExpired)
}

func (p *agyACPWorkerPool) reapExpired() {
	var expired []*agyACPWorker
	now := time.Now()
	p.mu.Lock()
	ttl := p.ttl
	if ttl <= 0 {
		ttl = agyACPPoolIdleTTL
	}
	kept := p.idle[:0]
	for _, w := range p.idle {
		if w == nil || w.closed.Load() || now.Sub(w.lastUsed) >= ttl {
			if w != nil {
				expired = append(expired, w)
			}
			continue
		}
		kept = append(kept, w)
	}
	p.idle = kept
	p.scheduleReaperLocked()
	p.mu.Unlock()
	for _, w := range expired {
		w.Close()
	}
}

func (p *agyACPWorkerPool) closeAll() {
	p.mu.Lock()
	all := append([]*agyACPWorker(nil), p.idle...)
	p.idle = nil
	if p.reaper != nil {
		p.reaper.Stop()
		p.reaper = nil
	}
	p.mu.Unlock()
	for _, w := range all {
		w.Close()
	}
}

// CloseWarmAgyACPPool shuts down all idle warm `agy acp` subprocesses cleanly.
func CloseWarmAgyACPPool() {
	warmAgyACPPool.closeAll()
}

func extractACPConfigCurrentValues(raw json.RawMessage) (configOpts []acpConfigOption, currentModel string, currentThought string) {
	if len(raw) == 0 {
		return nil, "", ""
	}
	var parsed struct {
		ConfigOptions []acpConfigOption `json:"configOptions"`
		Models        *struct {
			CurrentModelID string `json:"currentModelId"`
		} `json:"models"`
	}
	if json.Unmarshal(raw, &parsed) != nil {
		return nil, "", ""
	}
	if parsed.Models != nil {
		currentModel = strings.TrimSpace(parsed.Models.CurrentModelID)
	}
	for _, co := range parsed.ConfigOptions {
		switch co.ID {
		case "model":
			if v := strings.TrimSpace(co.CurrentValue); v != "" {
				currentModel = v
			}
		case "thought_level":
			if v := strings.TrimSpace(co.CurrentValue); v != "" {
				currentThought = v
			}
		}
	}
	return parsed.ConfigOptions, currentModel, currentThought
}
