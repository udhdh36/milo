package gitops

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"milo.nexusai/daemon/internal/proto"
)

func ExpandHome(path string) string {
	p := strings.TrimSpace(path)
	if p == "" {
		return ""
	}
	if p == "~" || strings.HasPrefix(p, "~/") {
		if home, err := os.UserHomeDir(); err == nil && home != "" {
			if p == "~" {
				return home
			}
			return filepath.Join(home, p[2:])
		}
	}
	return p
}

// EnsureDirectoryExists expands a directory path, creates it when missing, and falls back
// to the user's home or system temp directory so subprocess working directories always exist.
func EnsureDirectoryExists(rawPath string) string {
	p := ExpandHome(rawPath)
	if p != "" {
		if st, err := os.Stat(p); err == nil && st.IsDir() {
			return p
		}
		if err := os.MkdirAll(p, 0o755); err == nil {
			if st, err2 := os.Stat(p); err2 == nil && st.IsDir() {
				return p
			}
		}
	}
	if home, err := os.UserHomeDir(); err == nil && home != "" {
		if st, err2 := os.Stat(home); err2 == nil && st.IsDir() {
			return home
		}
	}
	return os.TempDir()
}

func runGitWithTimeout(ctx context.Context, timeout time.Duration, trimLeading bool, dir string, extraEnv []string, args ...string) (string, error) {
	if timeout <= 0 {
		timeout = 15 * time.Second
	}
	cctx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	fullArgs := make([]string, 0, len(args)+2)
	fullArgs = append(fullArgs, "-c", "core.quotepath=false")
	fullArgs = append(fullArgs, args...)
	cmd := exec.CommandContext(cctx, "git", fullArgs...)
	cmd.Dir = dir
	cmd.WaitDelay = 2 * time.Second
	env := append(os.Environ(), "LC_MESSAGES=C", "GIT_TERMINAL_PROMPT=0")
	if len(extraEnv) > 0 {
		env = append(env, extraEnv...)
	}
	cmd.Env = env
	var out, errBuf bytes.Buffer
	cmd.Stdout = &out
	cmd.Stderr = &errBuf
	err := cmd.Run()
	if err != nil {
		return out.String(), fmt.Errorf("git %s: %w (%s)", strings.Join(args, " "), err, strings.TrimSpace(errBuf.String()))
	}
	if trimLeading {
		return strings.TrimSpace(out.String()), nil
	}
	return strings.TrimRight(out.String(), "\r\n"), nil
}

func runGit(ctx context.Context, dir string, extraEnv []string, args ...string) (string, error) {
	return runGitWithTimeout(ctx, 15*time.Second, true, dir, extraEnv, args...)
}

func runGitNet(ctx context.Context, dir string, extraEnv []string, args ...string) (string, error) {
	return runGitWithTimeout(ctx, 60*time.Second, true, dir, extraEnv, args...)
}

func runGitRaw(ctx context.Context, dir string, extraEnv []string, args ...string) (string, error) {
	return runGitWithTimeout(ctx, 15*time.Second, false, dir, extraEnv, args...)
}

func isHexSHA(s string) bool {
	if len(s) != 40 && len(s) != 64 {
		return false
	}
	for i := 0; i < len(s); i++ {
		c := s[i]
		if !((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F')) {
			return false
		}
	}
	return true
}

// resolveGitDir locates the repository's gitDir and commonDir in pure Go without spawning git.
// Supports normal repositories, subdirectories, and linked worktrees (.git file with gitdir: + commondir).
func resolveGitDir(dir string) (gitDir, commonDir string, ok bool) {
	if dir == "" {
		return "", "", false
	}
	cur := filepath.Clean(dir)
	if abs, err := filepath.Abs(cur); err == nil {
		cur = abs
	}
	// Reject paths located inside a .git metadata directory (matches git rev-parse --is-inside-work-tree).
	for check := cur; ; {
		if filepath.Base(check) == ".git" {
			return "", "", false
		}
		parent := filepath.Dir(check)
		if parent == check {
			break
		}
		check = parent
	}
	for {
		dotGit := filepath.Join(cur, ".git")
		st, err := os.Stat(dotGit)
		if err == nil {
			if st.IsDir() {
				if _, hErr := os.Stat(filepath.Join(dotGit, "HEAD")); hErr == nil {
					return dotGit, dotGit, true
				}
			} else if st.Size() > 0 && st.Size() <= 4096 {
				if raw, rErr := os.ReadFile(dotGit); rErr == nil {
					line := strings.TrimSpace(string(raw))
					if strings.HasPrefix(line, "gitdir:") {
						gd := strings.TrimSpace(strings.TrimPrefix(line, "gitdir:"))
						if gd != "" {
							if !filepath.IsAbs(gd) {
								gd = filepath.Join(cur, gd)
							}
							gd = filepath.Clean(gd)
							if _, hErr := os.Stat(filepath.Join(gd, "HEAD")); hErr == nil {
								cd := gd
								if cRaw, cErr := os.ReadFile(filepath.Join(gd, "commondir")); cErr == nil {
									relCD := strings.TrimSpace(string(cRaw))
									if relCD != "" {
										if !filepath.IsAbs(relCD) {
											cd = filepath.Clean(filepath.Join(gd, relCD))
										} else {
											cd = filepath.Clean(relCD)
										}
									}
								}
								return gd, cd, true
							}
						}
					}
				}
			}
		}
		parent := filepath.Dir(cur)
		if parent == cur {
			break
		}
		cur = parent
	}
	return "", "", false
}

// hasGitRemote checks .git/config in pure Go to avoid running `git fetch` on local-only repositories.
func hasGitRemote(dir string) bool {
	_, commonDir, ok := resolveGitDir(dir)
	if !ok {
		return false
	}
	raw, err := os.ReadFile(filepath.Join(commonDir, "config"))
	if err != nil {
		return false
	}
	return strings.Contains(string(raw), "[remote ")
}

// resolveGitRefSHA resolves HEAD or a full ref (e.g. refs/heads/main, refs/remotes/origin/main)
// to its commit hex SHA in pure Go via loose refs and packed-refs. Returns "" for unborn/reftable/missing refs.
func resolveGitRefSHA(gitDir, commonDir, ref string) string {
	cur := strings.TrimSpace(ref)
	for depth := 0; depth < 6 && cur != ""; depth++ {
		if isHexSHA(cur) {
			return strings.ToLower(cur)
		}
		// 1. Loose ref in gitDir (handles HEAD and per-worktree refs), then commonDir.
		var raw []byte
		var err error
		if cur == "HEAD" {
			raw, err = os.ReadFile(filepath.Join(gitDir, "HEAD"))
		} else {
			rel := filepath.FromSlash(cur)
			raw, err = os.ReadFile(filepath.Join(gitDir, rel))
			if err != nil && commonDir != "" && commonDir != gitDir {
				raw, err = os.ReadFile(filepath.Join(commonDir, rel))
			}
		}
		if err == nil {
			val := strings.TrimSpace(string(raw))
			if strings.HasPrefix(val, "ref:") {
				cur = strings.TrimSpace(strings.TrimPrefix(val, "ref:"))
				continue
			}
			if isHexSHA(val) {
				return strings.ToLower(val)
			}
			return ""
		}
		// 2. Fallback to packed-refs in commonDir.
		if cur != "HEAD" && commonDir != "" {
			if packed, pErr := os.ReadFile(filepath.Join(commonDir, "packed-refs")); pErr == nil {
				for _, line := range strings.Split(string(packed), "\n") {
					if len(line) < 42 || line[0] == '#' || line[0] == '^' {
						continue
					}
					sp := strings.IndexByte(line, ' ')
					if sp <= 0 {
						continue
					}
					name := strings.TrimSpace(line[sp+1:])
					if name == cur {
						sha := strings.TrimSpace(line[:sp])
						if isHexSHA(sha) {
							return strings.ToLower(sha)
						}
					}
				}
			}
		}
		return ""
	}
	return ""
}

func readGitHEADPureGo(dir string) (branch string, detached bool, shortSHA string, ok bool) {
	gitDir, _, found := resolveGitDir(dir)
	if !found {
		return "", false, "", false
	}
	raw, err := os.ReadFile(filepath.Join(gitDir, "HEAD"))
	if err != nil {
		return "", false, "", false
	}
	head := strings.TrimSpace(string(raw))
	if strings.HasPrefix(head, "ref: refs/heads/") {
		b := strings.TrimPrefix(head, "ref: refs/heads/")
		if b != "" {
			return b, false, "", true
		}
	}
	if isHexSHA(head) {
		return "", true, strings.ToLower(head[:7]), true
	}
	return "", false, "", false
}

func IsGitRepo(dir string) bool {
	if dir == "" {
		return false
	}
	st, err := os.Stat(dir)
	if err != nil || !st.IsDir() {
		return false
	}
	if _, _, ok := resolveGitDir(dir); ok {
		return true
	}
	return false
}

// CurrentBranchStrict distinguishes an attached branch from a detached HEAD state.
func CurrentBranchStrict(dir string) (branch string, detached bool, err error) {
	if b, det, _, ok := readGitHEADPureGo(dir); ok {
		return b, det, nil
	}
	b, sErr := runGit(context.Background(), dir, nil, "symbolic-ref", "--short", "-q", "HEAD")
	if sErr == nil && b != "" {
		return b, false, nil
	}
	sha, rErr := runGit(context.Background(), dir, nil, "rev-parse", "--short", "HEAD")
	if rErr == nil && sha != "" {
		return "", true, nil
	}
	// Unborn branch before initial commit: check rev-parse --abbrev-ref HEAD
	ab, aErr := runGit(context.Background(), dir, nil, "rev-parse", "--abbrev-ref", "HEAD")
	if aErr == nil && ab != "" && ab != "HEAD" {
		return ab, false, nil
	}
	if ab == "HEAD" {
		return "", true, nil
	}
	return "", false, sErr
}

func CurrentBranch(dir string) string {
	if b, det, shortSHA, ok := readGitHEADPureGo(dir); ok {
		if !det && b != "" {
			return b
		}
		if det {
			if shortSHA != "" {
				return "detached@" + shortSHA
			}
			return "HEAD"
		}
	}
	b, detached, err := CurrentBranchStrict(dir)
	if err == nil && !detached && b != "" {
		return b
	}
	if detached {
		if sha, rErr := runGit(context.Background(), dir, nil, "rev-parse", "--short", "HEAD"); rErr == nil && sha != "" {
			return "detached@" + sha
		}
		return "HEAD"
	}
	return "main"
}

func validateBranchName(branch string) error {
	b := strings.TrimSpace(branch)
	if b == "" || strings.HasPrefix(b, "-") || strings.ContainsAny(b, " \t\r\n") {
		return fmt.Errorf("无效分支名: %q", branch)
	}
	return nil
}

func EnsureProjectRepo(ctx context.Context, rawPath string, autoInit bool) (resolvedPath string, branch string, err error) {
	resolvedPath = ExpandHome(rawPath)
	if resolvedPath == "" {
		resolvedPath = ExpandHome("~/Workspace/milo-project")
	}
	if mkErr := os.MkdirAll(resolvedPath, 0o755); mkErr != nil {
		return resolvedPath, "main", mkErr
	}
	if IsGitRepo(resolvedPath) {
		return resolvedPath, CurrentBranch(resolvedPath), nil
	}
	if !autoInit {
		return resolvedPath, "main", nil
	}
	if _, err := runGit(ctx, resolvedPath, nil, "init", "-b", "main"); err != nil {
		// Older git fallback
		_, _ = runGit(ctx, resolvedPath, nil, "init")
		_, _ = runGit(ctx, resolvedPath, nil, "checkout", "-b", "main")
	}
	readmePath := filepath.Join(resolvedPath, "README.md")
	if _, statErr := os.Stat(readmePath); os.IsNotExist(statErr) {
		_ = os.WriteFile(readmePath, []byte("# "+filepath.Base(resolvedPath)+"\n\nInitialized by Milo Workspace.\n"), 0o644)
	}
	_, _ = runGit(ctx, resolvedPath, nil, "add", "-A")
	_, _ = runGit(ctx, resolvedPath, []string{
		"GIT_AUTHOR_NAME=Milo",
		"GIT_AUTHOR_EMAIL=milo@local",
		"GIT_COMMITTER_NAME=Milo",
		"GIT_COMMITTER_EMAIL=milo@local",
	}, "commit", "-m", "chore: initial workspace", "--allow-empty")
	return resolvedPath, CurrentBranch(resolvedPath), nil
}

func EnsureSessionWorktree(
	ctx context.Context,
	projectPath string,
	projectName string,
	sessionID string,
	locationMode string,
	branchPrefix string,
	autoPull bool,
) (wtPath string, branchName string, err error) {
	return EnsureSessionWorktreeWithStrategy(ctx, projectPath, projectName, sessionID, locationMode, branchPrefix, "branch-off", "", autoPull)
}

// IsProjectWorktree requires a distinct checkout root sharing the project's Git common directory.
// IsGitRepo also accepts arbitrary subdirectories and unrelated repositories.
func IsProjectWorktree(project, checkout string) bool {
	project, checkout = ExpandHome(project), ExpandHome(checkout)
	marker, err := os.Stat(filepath.Join(checkout, ".git"))
	if err != nil || !marker.Mode().IsRegular() {
		return false
	}
	root, common, ok := resolveGitDir(project)
	other, otherCommon, found := resolveGitDir(checkout)
	return ok && found && canonicalPath(root) != canonicalPath(other) && canonicalPath(common) == canonicalPath(otherCommon)
}

func EnsureSessionWorktreeWithStrategy(
	ctx context.Context,
	projectPath string,
	projectName string,
	sessionID string,
	locationMode string,
	branchPrefix string,
	strategy string,
	targetBranch string,
	autoPull bool,
) (wtPath string, branchName string, err error) {
	repoPath := ExpandHome(projectPath)
	if !IsGitRepo(repoPath) {
		return repoPath, "main", nil
	}

	slug := sanitizeSlug(sessionID)
	if branchPrefix == "" {
		branchPrefix = "feat/"
	}
	branchName = branchPrefix + slug

	projSlug := sanitizeSlug(projectName)
	if projSlug == "" {
		projSlug = filepath.Base(repoPath)
	}

	switch locationMode {
	case "SIBLING_DIR":
		wtPath = filepath.Join(filepath.Dir(repoPath), projSlug+"--"+slug)
	case "REPO_HIDDEN":
		wtPath = filepath.Join(repoPath, ".worktrees", slug)
		excludeFile := filepath.Join(repoPath, ".git", "info", "exclude")
		if data, rErr := os.ReadFile(excludeFile); rErr == nil && !strings.Contains(string(data), ".worktrees/") {
			_ = os.MkdirAll(filepath.Dir(excludeFile), 0o755)
			_ = os.WriteFile(excludeFile, append(data, []byte("\n.worktrees/\n")...), 0o644)
		}
	default: // CENTRAL_CACHE
		home, _ := os.UserHomeDir()
		wtPath = filepath.Join(home, ".milo", "worktrees", projSlug, slug)
	}

	// Fast path: reuse existing worktree via pure-Go checks BEFORE any remote `git fetch`.
	if IsProjectWorktree(repoPath, wtPath) {
		return wtPath, CurrentBranch(wtPath), nil
	}
	// Same project basename and session ID can survive a cross-project move.
	if _, err := os.Lstat(wtPath); err == nil {
		digest := sha256.Sum256([]byte(canonicalPath(repoPath)))
		wtPath += fmt.Sprintf("-%x", digest[:6])
		if IsProjectWorktree(repoPath, wtPath) {
			return wtPath, CurrentBranch(wtPath), nil
		}
	}
	if mkErr := os.MkdirAll(filepath.Dir(wtPath), 0o755); mkErr != nil {
		return repoPath, CurrentBranch(repoPath), mkErr
	}

	// Only fetch when actually creating a brand-new worktree on a repo with a configured remote,
	// with a short bounded timeout so unreachable remotes never stall turn startup.
	if autoPull && hasGitRemote(repoPath) {
		_, _ = runGitWithTimeout(ctx, 8*time.Second, true, repoPath, nil, "fetch", "--quiet", "--prune")
	}

	switch strategy {
	case "checkout-pr":
		prNum := strings.TrimSpace(strings.TrimPrefix(strings.TrimPrefix(strings.ToLower(targetBranch), "pr-"), "#"))
		if prNum != "" {
			prBranch := "pr-" + prNum
			if _, fErr := runGitNet(ctx, repoPath, nil, "fetch", "origin", fmt.Sprintf("pull/%s/head:%s", prNum, prBranch)); fErr == nil {
				if _, wErr := runGit(ctx, repoPath, nil, "worktree", "add", wtPath, prBranch); wErr == nil {
					return wtPath, prBranch, nil
				}
			}
		}
	case "checkout-branch":
		tb := strings.TrimSpace(targetBranch)
		if tb != "" && validateBranchName(tb) == nil {
			if _, wErr := runGit(ctx, repoPath, nil, "worktree", "add", "--", wtPath, tb); wErr == nil {
				return wtPath, tb, nil
			}
			// Fallback tracking remote branch
			if _, wErr := runGit(ctx, repoPath, nil, "worktree", "add", "-b", tb, "--", wtPath, "origin/"+tb); wErr == nil {
				return wtPath, tb, nil
			}
		}
	}

	startRef := "HEAD"
	tb := strings.TrimSpace(targetBranch)
	if tb != "" && validateBranchName(tb) == nil {
		if _, err := runGit(ctx, repoPath, nil, "rev-parse", "--verify", "--quiet", tb); err == nil {
			startRef = tb
		}
	} else if autoPull {
		if gitDir, commonDir, ok := resolveGitDir(repoPath); ok {
			for _, cand := range []struct{ name, full string }{
				{"origin/main", "refs/remotes/origin/main"},
				{"origin/master", "refs/remotes/origin/master"},
			} {
				if resolveGitRefSHA(gitDir, commonDir, cand.full) != "" {
					startRef = cand.name
					break
				}
			}
		} else {
			for _, cand := range []string{"origin/main", "origin/master"} {
				if _, err := runGit(ctx, repoPath, nil, "rev-parse", "--verify", "--quiet", cand); err == nil {
					startRef = cand
					break
				}
			}
		}
	}

	if _, err := runGit(ctx, repoPath, nil, "worktree", "add", "-B", branchName, wtPath, startRef); err != nil {
		return repoPath, CurrentBranch(repoPath), err
	}
	return wtPath, branchName, nil
}

func canonicalPath(raw string) string {
	p := filepath.Clean(ExpandHome(raw))
	if p == "" {
		return ""
	}
	if abs, err := filepath.Abs(p); err == nil {
		p = abs
	}
	if ev, err := filepath.EvalSymlinks(p); err == nil {
		return ev
	}
	// Resolve parent symlinks if leaf doesn't exist yet (e.g. /var -> /private/var on macOS).
	parent := filepath.Dir(p)
	if evParent, err := filepath.EvalSymlinks(parent); err == nil {
		return filepath.Join(evParent, filepath.Base(p))
	}
	return p
}

func isStrictlyInsideDir(child, parent string) bool {
	if child == "" || parent == "" {
		return false
	}
	rel, err := filepath.Rel(parent, child)
	if err != nil || rel == "" || rel == "." || rel == ".." {
		return false
	}
	return !strings.HasPrefix(rel, ".."+string(filepath.Separator))
}

func isManagedWorktreePath(canonRepo, canonWt string) bool {
	if canonWt == "" || canonWt == "/" {
		return false
	}
	if canonRepo != "" && canonWt == canonRepo {
		return false
	}
	// Allow ~/.milo/worktrees/<proj>/<slug> (require at least 2 nested path segments).
	if home, err := os.UserHomeDir(); err == nil && home != "" {
		centralRoot := canonicalPath(filepath.Join(home, ".milo", "worktrees"))
		if isStrictlyInsideDir(canonWt, centralRoot) {
			if rel, rErr := filepath.Rel(centralRoot, canonWt); rErr == nil {
				parts := strings.Split(filepath.ToSlash(rel), "/")
				if len(parts) >= 2 {
					return true
				}
			}
		}
	}
	// Allow <repo>/.worktrees/<slug>.
	if canonRepo != "" {
		repoHiddenRoot := filepath.Join(canonRepo, ".worktrees")
		if isStrictlyInsideDir(canonWt, repoHiddenRoot) {
			return true
		}
	}
	return false
}

func RemoveSessionWorktree(ctx context.Context, projectPath, wtPath string) error {
	wt := ExpandHome(wtPath)
	if wt == "" {
		return nil
	}
	repo := ExpandHome(projectPath)
	canonWt := canonicalPath(wt)
	canonRepo := ""
	if repo != "" {
		canonRepo = canonicalPath(repo)
	}
	if canonRepo != "" && canonWt == canonRepo {
		return fmt.Errorf("refusing to delete main project directory: %s", wt)
	}
	if IsGitRepo(repo) {
		registered := false
		if wtOut, err := runGit(ctx, repo, nil, "worktree", "list", "--porcelain"); err == nil {
			for _, line := range strings.Split(wtOut, "\n") {
				if strings.HasPrefix(line, "worktree ") {
					entry := canonicalPath(strings.TrimSpace(strings.TrimPrefix(line, "worktree ")))
					if entry != "" && entry != canonRepo && entry == canonWt {
						registered = true
						break
					}
				}
			}
		}
		if !registered && !isManagedWorktreePath(canonRepo, canonWt) {
			return fmt.Errorf("refusing to remove unregistered/unmanaged worktree path: %s", wt)
		}
		_, err := runGit(ctx, repo, nil, "worktree", "remove", "--force", "--", wt)
		_, _ = runGit(ctx, repo, nil, "worktree", "prune")
		return err
	}
	// Non-git projects never own isolated worktrees; refuse any os.RemoveAll to prevent catastrophic project deletion.
	return fmt.Errorf("refusing to remove worktree for non-git project: %s", wt)
}

func MergeWorktreeBranch(ctx context.Context, targetDir, sourceWorkdir, sourceBranch string) (string, error) {
	tgt := ExpandHome(targetDir)
	if !IsGitRepo(tgt) {
		return "", fmt.Errorf("目标目录不是 Git 仓库: %s", tgt)
	}
	sb := strings.TrimSpace(sourceBranch)
	if err := validateBranchName(sb); err != nil {
		return "", fmt.Errorf("未指定合法待合并分支: %w", err)
	}
	if sw := ExpandHome(sourceWorkdir); sw != "" {
		if !IsProjectWorktree(tgt, sw) {
			return "", fmt.Errorf("待合并工作树不属于目标仓库")
		}
		stOut, _ := runGitRaw(ctx, sw, nil, "status", "--porcelain")
		if strings.TrimSpace(stOut) != "" {
			_, _ = runGit(ctx, sw, nil, "add", "-A")
			_, _ = runGit(ctx, sw, []string{
				"GIT_AUTHOR_NAME=Milo",
				"GIT_AUTHOR_EMAIL=milo@local",
				"GIT_COMMITTER_NAME=Milo",
				"GIT_COMMITTER_EMAIL=milo@local",
			}, "commit", "-m", "chore: snapshot subagent changes for merge")
		}
	}
	out, err := runGit(ctx, tgt, []string{
		"GIT_AUTHOR_NAME=Milo",
		"GIT_AUTHOR_EMAIL=milo@local",
		"GIT_COMMITTER_NAME=Milo",
		"GIT_COMMITTER_EMAIL=milo@local",
	}, "merge", "--no-edit", sb)
	if err != nil {
		// Never leave the target repo wedged in an unresolved conflicted merge state.
		if _, mErr := runGit(ctx, tgt, nil, "rev-parse", "-q", "--verify", "MERGE_HEAD"); mErr == nil {
			_, _ = runGit(ctx, tgt, nil, "merge", "--abort")
		}
	}
	return out, err
}

func InspectRepoStatus(ctx context.Context, rawDir string) proto.GitStatusSummary {
	dir := ExpandHome(rawDir)
	res := proto.GitStatusSummary{RepoDir: dir}
	if !IsGitRepo(dir) {
		return res
	}
	res.IsRepo = true
	res.Branch = CurrentBranch(dir)

	if brOut, err := runGit(ctx, dir, nil, "for-each-ref", "--format=%(refname:short)", "refs/heads/", "refs/remotes/origin/"); err == nil {
		seen := map[string]bool{}
		for _, line := range strings.Split(brOut, "\n") {
			b := strings.TrimSpace(line)
			if b == "" || b == "origin/HEAD" || b == "origin" {
				continue
			}
			b = strings.TrimPrefix(b, "origin/")
			if !seen[b] {
				seen[b] = true
				res.Branches = append(res.Branches, b)
			}
		}
	}
	if stOut, err := runGitRaw(ctx, dir, nil, "status", "--porcelain"); err == nil && stOut != "" {
		count := 0
		for _, line := range strings.Split(stOut, "\n") {
			if len(line) >= 3 {
				count++
			}
		}
		res.DirtyCount = count
	}
	if abOut, err := runGit(ctx, dir, nil, "rev-list", "--left-right", "--count", "@{upstream}...HEAD"); err == nil {
		parts := strings.Fields(abOut)
		if len(parts) == 2 {
			res.Behind, _ = strconv.Atoi(parts[0])
			res.Ahead, _ = strconv.Atoi(parts[1])
		}
	}
	if wtOut, err := runGit(ctx, dir, nil, "worktree", "list", "--porcelain"); err == nil {
		count := 0
		for _, line := range strings.Split(wtOut, "\n") {
			if strings.HasPrefix(line, "worktree ") {
				count++
			}
		}
		res.ActiveWorktrees = count
	}
	return res
}

func CheckoutBranch(ctx context.Context, rawDir, branch string, create bool) (string, error) {
	dir := ExpandHome(rawDir)
	b := strings.TrimSpace(branch)
	if !IsGitRepo(dir) || validateBranchName(b) != nil {
		return "", fmt.Errorf("无效的仓库或分支名")
	}
	if create {
		if _, err := runGit(ctx, dir, nil, "checkout", "-b", b); err != nil {
			return "", err
		}
	} else {
		if _, err := runGit(ctx, dir, nil, "checkout", b, "--"); err != nil {
			return "", err
		}
	}
	return CurrentBranch(dir), nil
}

func CommitAll(ctx context.Context, rawDir, message string, push bool) (string, error) {
	dir := ExpandHome(rawDir)
	if !IsGitRepo(dir) {
		return "", fmt.Errorf("目录不是 Git 仓库: %s", dir)
	}
	curBranch, detached, _ := CurrentBranchStrict(dir)
	if push && (detached || curBranch == "") {
		return "", fmt.Errorf("当前处于游离 HEAD 状态，请先切换到具体分支后再推送")
	}
	msg := strings.TrimSpace(message)
	if msg == "" {
		msg = "chore: update workspace via Milo"
	}
	if _, err := runGit(ctx, dir, nil, "add", "-A"); err != nil {
		return "", err
	}
	// Locale-independent clean-tree check: use exit code of `git diff --cached --quiet`
	// (or `git status --porcelain` when HEAD is unborn).
	hasChanges := false
	if _, headErr := runGit(ctx, dir, nil, "rev-parse", "--verify", "--quiet", "HEAD"); headErr == nil {
		if _, dErr := runGit(ctx, dir, nil, "diff", "--cached", "--quiet"); dErr != nil {
			hasChanges = true
		}
	} else {
		stOut, _ := runGitRaw(ctx, dir, nil, "status", "--porcelain")
		hasChanges = stOut != ""
	}
	if !hasChanges {
		if push {
			pOut, pErr := runGitNet(ctx, dir, nil, "push", "-u", "origin", "--", curBranch)
			return pOut, pErr
		}
		return "工作区干净，无需提交", nil
	}
	out, err := runGit(ctx, dir, nil, "commit", "-m", msg)
	if err != nil {
		return out, err
	}
	if push {
		pOut, pErr := runGitNet(ctx, dir, nil, "push", "-u", "origin", "--", curBranch)
		if pErr != nil {
			return out + "\n" + pOut, pErr
		}
		return out + "\n" + pOut, nil
	}
	return out, nil
}

func PushCurrentBranch(ctx context.Context, rawDir string) (string, error) {
	dir := ExpandHome(rawDir)
	if !IsGitRepo(dir) {
		return "", fmt.Errorf("目录不是 Git 仓库: %s", dir)
	}
	curBranch, detached, _ := CurrentBranchStrict(dir)
	if detached || curBranch == "" {
		return "", fmt.Errorf("当前处于游离 HEAD 状态，请先切换到具体分支后再推送")
	}
	return runGitNet(ctx, dir, nil, "push", "-u", "origin", "--", curBranch)
}

func runGH(ctx context.Context, dir string, args ...string) (string, error) {
	ghBin, err := exec.LookPath("gh")
	if err != nil {
		home, _ := os.UserHomeDir()
		cands := []string{
			"/opt/homebrew/bin/gh",
			"/usr/local/bin/gh",
			"/usr/bin/gh",
			"/snap/bin/gh",
			"/home/linuxbrew/.linuxbrew/bin/gh",
		}
		if home != "" {
			cands = append(cands, filepath.Join(home, ".local", "bin", "gh"))
		}
		for _, cand := range cands {
			if st, sErr := os.Stat(cand); sErr == nil && !st.IsDir() {
				ghBin = cand
				break
			}
		}
	}
	if ghBin == "" {
		return "", fmt.Errorf("未检测到 GitHub CLI (gh)，请先安装并执行 gh auth login")
	}
	cctx, cancel := context.WithTimeout(ctx, 60*time.Second)
	defer cancel()
	cmd := exec.CommandContext(cctx, ghBin, args...)
	cmd.Dir = dir
	cmd.WaitDelay = 2 * time.Second
	cmd.Env = append(os.Environ(), "GH_PROMPT_DISABLED=1", "GIT_TERMINAL_PROMPT=0")
	var out, errBuf bytes.Buffer
	cmd.Stdout = &out
	cmd.Stderr = &errBuf
	if err := cmd.Run(); err != nil {
		return "", fmt.Errorf("gh %s: %v (%s)", strings.Join(args, " "), err, strings.TrimSpace(errBuf.String()))
	}
	return strings.TrimSpace(out.String()), nil
}

func ListPullRequests(ctx context.Context, rawDir string) ([]proto.PullRequestSummary, error) {
	dir := ExpandHome(rawDir)
	raw, err := runGH(ctx, dir, "pr", "list", "--limit", "15", "--json", "number,title,state,headRefName,url,updatedAt")
	if err != nil {
		return nil, err
	}
	var items []struct {
		Number      int    `json:"number"`
		Title       string `json:"title"`
		State       string `json:"state"`
		HeadRefName string `json:"headRefName"`
		URL         string `json:"url"`
		UpdatedAt   string `json:"updatedAt"`
	}
	if err := json.Unmarshal([]byte(raw), &items); err != nil {
		return nil, err
	}
	out := make([]proto.PullRequestSummary, 0, len(items))
	for _, it := range items {
		out = append(out, proto.PullRequestSummary{
			Number:      it.Number,
			Title:       it.Title,
			State:       it.State,
			Branch:      it.HeadRefName,
			HeadRefName: it.HeadRefName,
			URL:         it.URL,
			UpdatedAt:   it.UpdatedAt,
		})
	}
	return out, nil
}

func CreatePullRequest(ctx context.Context, rawDir, title, body, base string) (*proto.PullRequestSummary, error) {
	dir := ExpandHome(rawDir)
	cur, detached, _ := CurrentBranchStrict(dir)
	if detached || cur == "" {
		return nil, fmt.Errorf("当前处于游离 HEAD 状态，无法创建 PR，请先切换到具体分支")
	}
	if _, pErr := runGitNet(ctx, dir, nil, "push", "-u", "origin", "--", cur); pErr != nil {
		return nil, pErr
	}
	args := []string{"pr", "create", "--title", title, "--body", body}
	if b := strings.TrimSpace(base); b != "" {
		if err := validateBranchName(b); err != nil {
			return nil, err
		}
		args = append(args, "--base", b)
	}
	urlOut, err := runGH(ctx, dir, args...)
	if err != nil {
		return nil, err
	}
	return &proto.PullRequestSummary{
		Title:       title,
		State:       "OPEN",
		Branch:      cur,
		HeadRefName: cur,
		URL:         strings.TrimSpace(urlOut),
	}, nil
}

func ListIssues(ctx context.Context, rawDir string) ([]proto.IssueSummary, error) {
	dir := ExpandHome(rawDir)
	raw, err := runGH(ctx, dir, "issue", "list", "--limit", "15", "--json", "number,title,state,labels,url")
	if err != nil {
		return nil, err
	}
	var items []struct {
		Number int    `json:"number"`
		Title  string `json:"title"`
		State  string `json:"state"`
		Labels []struct {
			Name string `json:"name"`
		} `json:"labels"`
		URL string `json:"url"`
	}
	if err := json.Unmarshal([]byte(raw), &items); err != nil {
		return nil, err
	}
	out := make([]proto.IssueSummary, 0, len(items))
	for _, it := range items {
		var lbls []string
		for _, l := range it.Labels {
			lbls = append(lbls, l.Name)
		}
		out = append(out, proto.IssueSummary{
			Number: it.Number,
			Title:  it.Title,
			State:  it.State,
			Labels: lbls,
			URL:    it.URL,
		})
	}
	return out, nil
}

// CaptureTurnCheckpoint snapshots the current working tree into a hidden Git ref
// using an isolated temporary GIT_INDEX_FILE so the real index & working tree are untouched.
func CaptureTurnCheckpoint(ctx context.Context, workdir, sessionID string) (string, error) {
	return CaptureTurnCheckpointWithMode(ctx, workdir, sessionID, false)
}

// CaptureTurnCheckpointWithMode skips `git add -A` when readOnly is true so READ_ONLY / PlanMode
// turns do not hash untracked workspace files into `.git/objects/`.
func CaptureTurnCheckpointWithMode(ctx context.Context, workdir, sessionID string, readOnly bool) (string, error) {
	dir := ExpandHome(workdir)
	if !IsGitRepo(dir) {
		return "", nil
	}
	if readOnly {
		treeHash, err := runGit(ctx, dir, nil, "rev-parse", "--verify", "--quiet", "HEAD^{tree}")
		if err != nil {
			return "", nil
		}
		return treeHash, nil
	}
	// Fast path: when working tree & index have zero local/untracked changes, HEAD^{tree}
	// is already the exact tree snapshot — skip temp index copy, `git add -A`, and `git write-tree`.
	if statusOut, sErr := runGitRaw(ctx, dir, nil, "status", "--porcelain", "--untracked-files=normal"); sErr == nil && strings.TrimSpace(statusOut) == "" {
		if treeHash, tErr := runGit(ctx, dir, nil, "rev-parse", "--verify", "--quiet", "HEAD^{tree}"); tErr == nil && treeHash != "" {
			return treeHash, nil
		}
	}
	tmpFile, err := os.CreateTemp("", "milo-idx-*.idx")
	if err != nil {
		return "", err
	}
	tmpPath := tmpFile.Name()
	_ = tmpFile.Close()
	defer os.Remove(tmpPath)

	gitDir, err := runGit(ctx, dir, nil, "rev-parse", "--git-path", "index")
	if err == nil && gitDir != "" {
		srcIdx := gitDir
		if !filepath.IsAbs(srcIdx) {
			srcIdx = filepath.Join(dir, srcIdx)
		}
		if raw, rErr := os.ReadFile(srcIdx); rErr == nil {
			_ = os.WriteFile(tmpPath, raw, 0o600)
		} else {
			_ = os.Remove(tmpPath)
		}
	} else {
		_ = os.Remove(tmpPath)
	}

	env := []string{"GIT_INDEX_FILE=" + tmpPath}
	if _, err := runGit(ctx, dir, env, "add", "-A"); err != nil {
		return "", err
	}
	treeHash, err := runGit(ctx, dir, env, "write-tree")
	if err != nil || treeHash == "" {
		return "", err
	}
	ref := "refs/milo/checkpoints/" + sanitizeSlug(sessionID) + "/last"
	_, _ = runGit(ctx, dir, nil, "update-ref", ref, treeHash)
	return treeHash, nil
}

// RestoreTurnCheckpoint safely restores the working tree files to a previously captured
// checkpoint tree without altering HEAD, branches, or the repository's real staging index.
// Files added after the checkpoint (excluding .git and .milo) are removed, and modified or
// deleted files are restored to the exact snapshot content.
func RestoreTurnCheckpoint(ctx context.Context, workdir, treeHash string) (string, error) {
	dir := ExpandHome(workdir)
	treeHash = strings.TrimSpace(treeHash)
	if !IsGitRepo(dir) {
		return "", fmt.Errorf("工作区不是 Git 仓库，无法执行检查点回滚")
	}
	if treeHash == "" {
		return "", fmt.Errorf("未找到可回滚的检查点快照")
	}
	objType, err := runGit(ctx, dir, nil, "cat-file", "-t", treeHash)
	if err != nil || strings.TrimSpace(objType) != "tree" {
		return "", fmt.Errorf("检查点快照无效或已过期: %s", treeHash)
	}

	// Capture current state first to determine newly added files and retain a safety backup ref.
	curTree, _ := CaptureTurnCheckpointWithMode(ctx, dir, "pre_rollback", false)

	var removed []string
	if curTree != "" && curTree != treeHash {
		addedOut, diffErr := runGit(ctx, dir, nil, "diff-tree", "-r", "--name-only", "--diff-filter=A", treeHash, curTree)
		if diffErr == nil && strings.TrimSpace(addedOut) != "" {
			canonDir := canonicalPath(dir)
			for _, rawLine := range strings.Split(addedOut, "\n") {
				rel := unquoteGitPath(strings.TrimSpace(rawLine))
				if rel == "" || rel == ".git" || strings.HasPrefix(rel, ".git/") || rel == ".milo" || strings.HasPrefix(rel, ".milo/") {
					continue
				}
				full := filepath.Join(dir, filepath.FromSlash(rel))
				if !isStrictlyInsideDir(canonicalPath(full), canonDir) {
					continue
				}
				if rmErr := os.Remove(full); rmErr == nil {
					removed = append(removed, rel)
				}
			}
		}
	}

	tmpIdx, err := os.CreateTemp("", "milo-restore-*.idx")
	if err != nil {
		return "", err
	}
	tmpPath := tmpIdx.Name()
	_ = tmpIdx.Close()
	_ = os.Remove(tmpPath)
	defer os.Remove(tmpPath)

	env := []string{"GIT_INDEX_FILE=" + tmpPath}
	if _, err := runGit(ctx, dir, env, "read-tree", treeHash); err != nil {
		return "", fmt.Errorf("读取检查点树失败: %w", err)
	}
	if _, err := runGit(ctx, dir, env, "checkout-index", "-a", "-f"); err != nil {
		return "", fmt.Errorf("恢复工作区文件失败: %w", err)
	}

	summary := fmt.Sprintf("已将工作区恢复至检查点 %s", treeHash[:min(8, len(treeHash))])
	if len(removed) > 0 {
		summary += fmt.Sprintf("（移除 %d 个本轮新增文件）", len(removed))
	}
	return summary, nil
}

// PruneCheckpoints keeps at most maxRefs newest refs under refs/milo/checkpoints/
// to prevent unbounded hidden ref growth on long-running developer workstations.
func PruneCheckpoints(ctx context.Context, workdir string, maxRefs int) (int, error) {
	if maxRefs <= 0 {
		maxRefs = 64
	}
	dir := ExpandHome(workdir)
	if !IsGitRepo(dir) {
		return 0, nil
	}
	out, err := runGit(ctx, dir, nil, "for-each-ref", "--format=%(refname)", "refs/milo/checkpoints/")
	if err != nil || strings.TrimSpace(out) == "" {
		return 0, err
	}
	gitDir, gErr := runGit(ctx, dir, nil, "rev-parse", "--git-dir")
	if gErr == nil && gitDir != "" && !filepath.IsAbs(gitDir) {
		gitDir = filepath.Join(dir, gitDir)
	}
	type refEntry struct {
		name  string
		mtime int64
	}
	var refs []refEntry
	for _, line := range strings.Split(out, "\n") {
		r := strings.TrimSpace(line)
		if r == "" {
			continue
		}
		var mt int64
		if gitDir != "" {
			if st, sErr := os.Stat(filepath.Join(gitDir, filepath.FromSlash(r))); sErr == nil {
				mt = st.ModTime().UnixNano()
			}
		}
		refs = append(refs, refEntry{name: r, mtime: mt})
	}
	if len(refs) <= maxRefs {
		return 0, nil
	}
	sort.Slice(refs, func(i, j int) bool {
		if refs[i].mtime != refs[j].mtime {
			return refs[i].mtime > refs[j].mtime
		}
		return refs[i].name > refs[j].name
	})
	pruned := 0
	for _, stale := range refs[maxRefs:] {
		if _, dErr := runGit(ctx, dir, nil, "update-ref", "-d", stale.name); dErr == nil {
			pruned++
		}
	}
	return pruned, nil
}

func truncateUTF8Bytes(s string, maxBytes int) (string, bool) {
	if len(s) <= maxBytes {
		return s, false
	}
	cut := maxBytes
	for cut > 0 && !utf8.RuneStart(s[cut]) {
		cut--
	}
	return s[:cut], true
}

func unquoteGitPath(raw string) string {
	s := strings.TrimSpace(raw)
	if len(s) < 2 || s[0] != '"' || s[len(s)-1] != '"' {
		return s
	}
	inner := s[1 : len(s)-1]
	out := make([]byte, 0, len(inner))
	for i := 0; i < len(inner); i++ {
		if inner[i] != '\\' || i+1 >= len(inner) {
			out = append(out, inner[i])
			continue
		}
		i++
		switch inner[i] {
		case 'a':
			out = append(out, '\a')
		case 'b':
			out = append(out, '\b')
		case 'f':
			out = append(out, '\f')
		case 'n':
			out = append(out, '\n')
		case 'r':
			out = append(out, '\r')
		case 't':
			out = append(out, '\t')
		case 'v':
			out = append(out, '\v')
		case '\\', '"':
			out = append(out, inner[i])
		default:
			if inner[i] >= '0' && inner[i] <= '7' && i+2 < len(inner) &&
				inner[i+1] >= '0' && inner[i+1] <= '7' &&
				inner[i+2] >= '0' && inner[i+2] <= '7' {
				v := (inner[i]-'0')*64 + (inner[i+1]-'0')*8 + (inner[i+2] - '0')
				out = append(out, v)
				i += 2
			} else {
				out = append(out, inner[i])
			}
		}
	}
	return string(out)
}

func syntheticUntrackedDiff(dir, relPath string) (hunk string, addCount int) {
	full := filepath.Join(dir, filepath.FromSlash(relPath))
	// Security: never follow symlinks or open FIFOs/devices when previewing untracked files.
	st, stErr := os.Lstat(full)
	if stErr != nil {
		return "@@ -0,0 +1,1 @@\n+" + relPath, 1
	}
	if !st.Mode().IsRegular() {
		return "@@ -0,0 +1,1 @@\n+[symlink/special] " + relPath, 1
	}
	if !isStrictlyInsideDir(canonicalPath(full), canonicalPath(dir)) {
		return "@@ -0,0 +1,1 @@\n+[outside-workspace] " + relPath, 1
	}
	f, err := os.Open(full)
	if err != nil {
		return "@@ -0,0 +1,1 @@\n+" + relPath, 1
	}
	defer f.Close()
	buf, err := io.ReadAll(io.LimitReader(f, 64*1024))
	if err != nil || len(buf) == 0 {
		return "@@ -0,0 +1,1 @@\n+" + relPath, 1
	}
	if bytes.IndexByte(buf, 0) >= 0 {
		return "@@ -0,0 +1,1 @@\n+[binary file] " + relPath, 1
	}
	lines := strings.Split(strings.TrimRight(string(buf), "\n"), "\n")
	if len(lines) == 0 {
		return "@@ -0,0 +1,1 @@\n+" + relPath, 1
	}
	var sb strings.Builder
	fmt.Fprintf(&sb, "@@ -0,0 +1,%d @@\n", len(lines))
	for _, ln := range lines {
		ln = strings.TrimRight(ln, "\r")
		if sb.Len()+len(ln)+2 > 8192 {
			sb.WriteString("... (truncated)")
			break
		}
		sb.WriteByte('+')
		sb.WriteString(ln)
		sb.WriteByte('\n')
	}
	return strings.TrimRight(sb.String(), "\n"), len(lines)
}

const (
	// Keep diff payloads well below the 64 MiB desktop / 32 MiB mobile WebSocket frame limits
	// even on repositories with thousands of untracked files (e.g. ~/Documents).
	MaxDiffFilesPerScope = 200
	MaxTotalDiffFiles    = 400
	MaxTotalDiffBytes    = 512 * 1024
)

// CapDiffFiles bounds a ProjectDiffFile slice by count per turnScope and total hunk byte budget.
// Returns the trimmed slice and whether any truncation occurred.
func CapDiffFiles(files []proto.ProjectDiffFile) ([]proto.ProjectDiffFile, bool) {
	if len(files) == 0 {
		return files, false
	}
	scopeCount := make(map[string]int, 2)
	out := make([]proto.ProjectDiffFile, 0, min(len(files), MaxTotalDiffFiles))
	totalBytes := 0
	trimmed := false
	for _, f := range files {
		if len(out) >= MaxTotalDiffFiles {
			trimmed = true
			break
		}
		sc := f.TurnScope
		if scopeCount[sc] >= MaxDiffFilesPerScope {
			trimmed = true
			continue
		}
		hunk := f.Hunk
		if trunc, wasTrunc := truncateUTF8Bytes(hunk, 8192); wasTrunc {
			hunk = trunc + "\n... (truncated)"
			trimmed = true
		}
		if totalBytes+len(hunk) > MaxTotalDiffBytes {
			if totalBytes >= MaxTotalDiffBytes {
				hunk = ""
				trimmed = true
			} else {
				rem := MaxTotalDiffBytes - totalBytes
				if rem > 64 {
					trunc, _ := truncateUTF8Bytes(hunk, rem)
					hunk = trunc + "\n... (truncated)"
				} else {
					hunk = ""
				}
				trimmed = true
			}
		}
		f.Hunk = hunk
		totalBytes += len(f.Hunk)
		scopeCount[sc]++
		out = append(out, f)
	}
	if !trimmed && len(out) == len(files) {
		return files, false
	}
	return out, true
}

// ComputeDualDiffs computes last_turn (against preTurnTree or HEAD) and branch (against HEAD/base)
// unified diffs without modifying the working tree.
func ComputeDualDiffs(ctx context.Context, workdir, preTurnTree string) (files []proto.ProjectDiffFile, addedTotal, removedTotal int) {
	dir := ExpandHome(workdir)
	if !IsGitRepo(dir) {
		return nil, 0, 0
	}

	seenLast := make(map[string]bool)
	seenBranch := make(map[string]bool)

	baseRef := resolveBaseRef(ctx, dir)
	statusOut, statusErr := runGitRaw(ctx, dir, nil, "status", "--porcelain", "--untracked-files=all")
	cleanTree := statusErr == nil && strings.TrimSpace(statusOut) == ""

	if cleanTree && baseRef == "HEAD" && preTurnTree == "" {
		return nil, 0, 0
	}

	skipLastDiff := false
	if cleanTree && preTurnTree != "" {
		if headTree, tErr := runGit(ctx, dir, nil, "rev-parse", "--verify", "--quiet", "HEAD^{tree}"); tErr == nil && headTree == preTurnTree {
			skipLastDiff = true
			if baseRef == "HEAD" {
				return nil, 0, 0
			}
		}
	}

	if preTurnTree != "" && !skipLastDiff {
		rawLast, _ := runGitRaw(ctx, dir, nil, "diff", "--no-color", "--unified=3", preTurnTree)
		lastFiles, addL, delL := ParseUnifiedDiff(rawLast, "last_turn")
		for _, f := range lastFiles {
			seenLast[f.Path] = true
		}
		files = append(files, lastFiles...)
		addedTotal += addL
		removedTotal += delL
	}

	if !(cleanTree && baseRef == "HEAD") {
		rawBranch, _ := runGitRaw(ctx, dir, nil, "diff", "--no-color", "--unified=3", baseRef)
		branchFiles, addB, delB := ParseUnifiedDiff(rawBranch, "branch")
		for _, f := range branchFiles {
			seenBranch[f.Path] = true
		}
		files = append(files, branchFiles...)

		if preTurnTree == "" {
			addedTotal = addB
			removedTotal = delB
		}
	}

	// Always include untracked new files (even when tracked files also have diffs),
	// and fallback to status entries when git diff produced nothing (e.g. unborn HEAD).
	// Cap untracked scanning so huge directories (e.g. ~/Documents) never bloat sync snapshots.
	hadTrackedDiffs := len(files) > 0
	lastCount := len(seenLast)
	branchCount := len(seenBranch)
	hunkBytes := 0
	for _, f := range files {
		hunkBytes += len(f.Hunk)
	}
	if statusOut != "" {
		for _, line := range strings.Split(statusOut, "\n") {
			if lastCount >= MaxDiffFilesPerScope && branchCount >= MaxDiffFilesPerScope {
				break
			}
			if len(line) < 4 {
				continue
			}
			code := line[:2]
			rawP := line[3:]
			if idx := strings.Index(rawP, " -> "); idx >= 0 && (code[0] == 'R' || code[1] == 'R' || code[0] == 'C' || code[1] == 'C') {
				rawP = rawP[idx+4:]
			}
			p := unquoteGitPath(rawP)
			if p == "" {
				continue
			}
			isUntracked := code == "??"
			if !isUntracked && hadTrackedDiffs {
				continue
			}
			st := "modified"
			if isUntracked || strings.Contains(code, "A") {
				st = "added"
			} else if strings.Contains(code, "D") {
				st = "deleted"
			}
			hunk := "@@ -0,0 +1,1 @@\n+" + p
			addN := 1
			if isUntracked && hunkBytes < MaxTotalDiffBytes {
				hunk, addN = syntheticUntrackedDiff(dir, p)
			}
			if !seenLast[p] && lastCount < MaxDiffFilesPerScope {
				seenLast[p] = true
				lastCount++
				files = append(files, proto.ProjectDiffFile{
					UID:       "df_last_" + strconv.Itoa(len(files)) + "_" + sanitizeSlug(p),
					Path:      p,
					Status:    st,
					Additions: addN,
					Deletions: 0,
					TurnScope: "last_turn",
					Hunk:      hunk,
				})
				hunkBytes += len(hunk)
				addedTotal += addN
			}
			if isUntracked && !seenBranch[p] && branchCount < MaxDiffFilesPerScope {
				seenBranch[p] = true
				branchCount++
				files = append(files, proto.ProjectDiffFile{
					UID:       "df_branch_" + strconv.Itoa(len(files)) + "_" + sanitizeSlug(p),
					Path:      p,
					Status:    st,
					Additions: addN,
					Deletions: 0,
					TurnScope: "branch",
					Hunk:      hunk,
				})
				hunkBytes += len(hunk)
			}
		}
	}
	files, _ = CapDiffFiles(files)
	return files, addedTotal, removedTotal
}

func resolveBaseRef(ctx context.Context, dir string) string {
	// Fast pure-Go ref resolution: zero git subprocesses for standard loose/packed refs.
	if gitDir, commonDir, ok := resolveGitDir(dir); ok {
		headSHA := resolveGitRefSHA(gitDir, commonDir, "HEAD")
		if headSHA != "" {
			for _, cand := range []struct{ name, full string }{
				{"origin/main", "refs/remotes/origin/main"},
				{"origin/master", "refs/remotes/origin/master"},
				{"main", "refs/heads/main"},
				{"master", "refs/heads/master"},
			} {
				if target := resolveGitRefSHA(gitDir, commonDir, cand.full); target != "" && target != headSHA {
					return cand.name
				}
			}
			return "HEAD"
		}
	}
	// Single-command fallback for reftable or unusual git layouts.
	out, err := runGit(ctx, dir, nil, "for-each-ref", "--format=%(refname:short) %(objectname)", "refs/remotes/origin/main", "refs/remotes/origin/master", "refs/heads/main", "refs/heads/master")
	if err != nil || out == "" {
		return "HEAD"
	}
	headSHA, hErr := runGit(ctx, dir, nil, "rev-parse", "--verify", "--quiet", "HEAD")
	if hErr != nil || headSHA == "" {
		return "HEAD"
	}
	refMap := make(map[string]string, 4)
	for _, line := range strings.Split(out, "\n") {
		if sp := strings.IndexByte(line, ' '); sp > 0 {
			refMap[strings.TrimSpace(line[:sp])] = strings.TrimSpace(line[sp+1:])
		}
	}
	for _, cand := range []string{"origin/main", "origin/master", "main", "master"} {
		if target := refMap[cand]; target != "" && target != headSHA {
			return cand
		}
	}
	return "HEAD"
}

// ParseUnifiedDiff converts `git diff --no-color --unified=3` output into structured ProjectDiffFiles
// using a zero-split linear byte scanner with zero-copy hunk slicing on LF diffs.
func ParseUnifiedDiff(raw string, scope string) (out []proto.ProjectDiffFile, totalAdd int, totalDel int) {
	n := len(raw)
	if n == 0 {
		return nil, 0, 0
	}
	var curPath string
	curStatus := "modified"
	curAdd, curDel := 0, 0
	inHunk := false
	hunkStart := -1
	hunkEnd := 0
	hunkHasCR := false

	// Pre-size output slice on typical multi-file diffs (~1-2 KB/file) without extra scanning.
	estFiles := n / 512
	if estFiles < 4 {
		estFiles = 4
	} else if estFiles > 64 {
		estFiles = 64
	}
	out = make([]proto.ProjectDiffFile, 0, estFiles)

	flush := func() {
		if curPath == "" {
			return
		}
		var hunk string
		if hunkStart >= 0 && hunkEnd > hunkStart {
			if !hunkHasCR {
				sliceEnd := hunkEnd
				for sliceEnd > hunkStart && raw[sliceEnd-1] == '\n' {
					sliceEnd--
				}
				seg := raw[hunkStart:sliceEnd]
				if trunc, wasTrunc := truncateUTF8Bytes(seg, 8192); wasTrunc {
					hunk = strings.Clone(trunc) + "\n... (truncated)"
				} else {
					hunk = strings.Clone(seg)
				}
			} else {
				seg := strings.ReplaceAll(raw[hunkStart:hunkEnd], "\r", "")
				seg = strings.TrimRight(seg, "\n")
				if trunc, wasTrunc := truncateUTF8Bytes(seg, 8192); wasTrunc {
					hunk = trunc + "\n... (truncated)"
				} else {
					hunk = seg
				}
			}
		}
		var uidBuf [80]byte
		uidLen := copy(uidBuf[:], "df_")
		uidLen += copy(uidBuf[uidLen:], scope)
		uidBuf[uidLen] = '_'
		uidLen++
		uidSlice := strconv.AppendInt(uidBuf[:uidLen], int64(len(out)), 10)
		uidSlice = append(uidSlice, '_')
		uidSlice = appendSanitizedSlug(uidSlice, curPath)
		out = append(out, proto.ProjectDiffFile{
			UID:       string(uidSlice),
			Path:      curPath,
			Status:    curStatus,
			Additions: curAdd,
			Deletions: curDel,
			TurnScope: scope,
			Hunk:      hunk,
		})
		totalAdd += curAdd
		totalDel += curDel
	}

	for off := 0; off < n; {
		lineStart := off
		nl := strings.IndexByte(raw[off:], '\n')
		var line string
		var lineEnd int
		if nl < 0 {
			line = raw[off:]
			lineEnd = n
			off = n
		} else {
			line = raw[off : off+nl]
			lineEnd = off + nl
			off += nl + 1
		}
		hasCR := false
		if len(line) > 0 && line[len(line)-1] == '\r' {
			line = line[:len(line)-1]
			hasCR = true
		}

		if strings.HasPrefix(line, "diff --git ") {
			flush()
			curPath = ""
			curStatus = "modified"
			curAdd = 0
			curDel = 0
			inHunk = false
			hunkStart = -1
			hunkEnd = 0
			hunkHasCR = false
			if idx := strings.LastIndex(line, ` "b/`); idx >= 0 {
				rawB := unquoteGitPath(line[idx+1:])
				curPath = strings.TrimPrefix(rawB, "b/")
			} else if idx := strings.LastIndex(line, " b/"); idx >= 0 {
				curPath = unquoteGitPath(strings.TrimSpace(line[idx+3:]))
			}
			continue
		}
		if strings.HasPrefix(line, "new file mode ") {
			curStatus = "added"
			continue
		}
		if strings.HasPrefix(line, "deleted file mode ") {
			curStatus = "deleted"
			continue
		}
		if !inHunk && strings.HasPrefix(line, `+++ "b/`) {
			rawB := unquoteGitPath(line[4:])
			curPath = strings.TrimPrefix(rawB, "b/")
			continue
		}
		if !inHunk && strings.HasPrefix(line, "+++ b/") {
			curPath = unquoteGitPath(line[6:])
			continue
		}
		if strings.HasPrefix(line, "@@ ") {
			inHunk = true
			if hunkStart < 0 {
				hunkStart = lineStart
			}
			hunkEnd = lineEnd
			if hasCR {
				hunkHasCR = true
			}
			continue
		}
		if inHunk && len(line) > 0 {
			switch line[0] {
			case '+':
				curAdd++
			case '-':
				curDel++
			}
			if hunkStart < 0 {
				hunkStart = lineStart
			}
			hunkEnd = lineEnd
			if hasCR {
				hunkHasCR = true
			}
		}
	}
	flush()
	return out, totalAdd, totalDel
}

func ToBotDiffFiles(files []proto.ProjectDiffFile) []proto.BotDiffFile {
	if len(files) == 0 {
		return nil
	}
	out := make([]proto.BotDiffFile, 0, len(files))
	for _, f := range files {
		if f.TurnScope != "last_turn" && len(out) >= 12 {
			continue
		}
		out = append(out, proto.BotDiffFile{
			UID:         f.UID,
			Path:        f.Path,
			Additions:   f.Additions,
			Deletions:   f.Deletions,
			DiffSnippet: f.Hunk,
		})
	}
	return out
}

func appendSanitizedSlug(dst []byte, s string) []byte {
	var tmp [40]byte
	n := 0
	for i := 0; i < len(s) && n < 40; i++ {
		c := s[i]
		if c >= 'A' && c <= 'Z' {
			c += 'a' - 'A'
		}
		switch {
		case (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9'):
			tmp[n] = c
			n++
		case c == '-' || c == '_':
			tmp[n] = '-'
			n++
		}
	}
	start, end := 0, n
	for start < end && tmp[start] == '-' {
		start++
	}
	for end > start && tmp[end-1] == '-' {
		end--
	}
	if start >= end {
		return append(dst, "ws"...)
	}
	return append(dst, tmp[start:end]...)
}

func sanitizeSlug(s string) string {
	var buf [40]byte
	return string(appendSanitizedSlug(buf[:0], s))
}
