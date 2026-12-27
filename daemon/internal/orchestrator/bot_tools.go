package orchestrator

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"sort"
	"strings"
	"sync"
	"time"

	"milo.nexusai/daemon/internal/gitops"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
)

// BotToolContext carries the runtime scope for executing unified Bot tools cleanly in-process
// (from HTTP drivers) OR over local UDS/HTTP (from CLI `milo mcp-orchestrator` in bot mode).
type BotToolContext struct {
	Bot          proto.BotContact
	Conv         proto.BotConversation
	TopicID      *string
	SideChatID   *string
	BubbleID     string
	Workdir      string
	Permission   string
	Plugins      []proto.PluginItem
	Depth        int
	ViaMCP       bool
	AllowedTools []string
}

func requiredPluginForBotTool(name string) string {
	switch strings.TrimSpace(name) {
	case "memory_search", "memory_upsert", "memory_forget", "user_profile_update":
		return "pl_memory"
	case "browser_open", "browser_snapshot", "browser_act", "browser_request_takeover":
		return "pl_browser"
	case "git_status", "git_diff", "gh_list_prs", "gh_list_issues":
		return "pl_mcp_gh"
	case "workspace_rag_search":
		return "pl_rag"
	case "workspace_scripts_list", "workspace_script_run", "sandbox_eval":
		return "pl_code_exec"
	case "routine_list", "routine_upsert", "routine_delete", "proactive_config_get", "proactive_config_update", "proactive_preview_now":
		return "pl_bot_schedule"
	case "external_mcp_list", "external_mcp_call":
		return "pl_mcp"
	default:
		return ""
	}
}

func (e *Engine) miloBotMCPConfig(bot proto.BotContact, conv proto.BotConversation, workdir, perm string) *providers.MiloMCPConfig {
	return e.miloBotMCPConfigWithAllowed(bot, conv, workdir, perm, "", 0, nil)
}

func (e *Engine) miloBotMCPConfigWithScope(bot proto.BotContact, conv proto.BotConversation, workdir, perm, bubbleID string, depth int) *providers.MiloMCPConfig {
	return e.miloBotMCPConfigWithAllowed(bot, conv, workdir, perm, bubbleID, depth, nil)
}

func (e *Engine) miloBotMCPConfigWithAllowed(bot proto.BotContact, conv proto.BotConversation, workdir, perm, bubbleID string, depth int, allowedTools []string) *providers.MiloMCPConfig {
	bin, base, sock := e.resolveMCPTransport()
	if bin == "" || (base == "" && sock == "") {
		return nil
	}
	env := map[string]string{
		"MILO_MCP_ROLE":    "bot",
		"MILO_BOT_ID":      bot.ID,
		"MILO_BOT_CONV_ID": conv.ID,
		"MILO_BOT_WORKDIR": workdir,
		"MILO_BOT_PERM":    normalizeBotPermission(perm),
		"MILO_DATA_DIR":    e.store.DataDir(),
		"MILO_BOT_DEPTH":   fmt.Sprintf("%d", depth),
	}
	if strings.TrimSpace(bubbleID) != "" {
		env["MILO_BOT_BUBBLE_ID"] = strings.TrimSpace(bubbleID)
	}
	if len(allowedTools) > 0 {
		var clean []string
		for _, t := range allowedTools {
			if nt := strings.TrimSpace(t); nt != "" {
				clean = append(clean, nt)
			}
		}
		if len(clean) > 0 {
			env["MILO_BOT_ALLOWED_TOOLS"] = strings.Join(clean, ",")
		}
	}
	if base != "" {
		env["MILO_DAEMON_URL"] = base
	}
	if sock != "" {
		env["MILO_ORCH_SOCKET"] = sock
	}
	return &providers.MiloMCPConfig{
		Command: bin,
		Args:    []string{"mcp-orchestrator"},
		Env:     env,
	}
}

// BuildBotToolSpecs returns the dynamic tool set available to this Bot based on its permissions,
// enabled plugins, and teammate graph. Used identically by HTTP API drivers AND milo-bot-mcp.
func (e *Engine) BuildBotToolSpecs(tctx BotToolContext) ([]providers.CustomToolSpec, []string) {
	memOn := e.isPluginEnabled(tctx.Plugins, "pl_memory")
	browserOn := e.isPluginEnabled(tctx.Plugins, "pl_browser")
	ghOn := e.isPluginEnabled(tctx.Plugins, "pl_mcp_gh")
	ragOn := e.isPluginEnabled(tctx.Plugins, "pl_rag")
	codeExecOn := e.isPluginEnabled(tctx.Plugins, "pl_code_exec")
	schedOn := e.isPluginEnabled(tctx.Plugins, "pl_bot_schedule")
	mcpOn := e.isPluginEnabled(tctx.Plugins, "pl_mcp")
	normPerm := normalizeBotPermission(tctx.Permission)
	readOnly := normPerm == "READ_ONLY"
	var allowedSet map[string]bool
	if len(tctx.AllowedTools) > 0 {
		allowedSet = make(map[string]bool, len(tctx.AllowedTools))
		for _, name := range tctx.AllowedTools {
			if clean := strings.TrimSpace(name); clean != "" {
				allowedSet[clean] = true
			}
		}
	}

	var specs []providers.CustomToolSpec
	add := func(s providers.CustomToolSpec) {
		if len(allowedSet) > 0 && !allowedSet[s.Name] {
			return
		}
		if readOnly && (s.IsMutating || s.RequiresShell) {
			return
		}
		if s.RequiresShell && normPerm != "FULL_ACCESS" && normPerm != "APPROVAL" {
			return
		}
		specs = append(specs, s)
	}

	// 1. Evolvable Memory & Self-Identity Tools
	if memOn {
		add(providers.CustomToolSpec{
			Name:        "memory_search",
			Description: "Semantic BM25 search across your hot MEMORY.md and archived L2 long-term memories.",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"query": map[string]any{"type": "string", "description": "Search keywords or topic"},
					"top_k": map[string]any{"type": "integer", "description": "Max hits (default 6)"},
				},
				"required": []string{"query"},
			},
		})
		if !readOnly {
			add(providers.CustomToolSpec{
				Name:        "memory_upsert",
				Description: "Add or update a high-value long-term memory bullet in your MEMORY.md (preferences, decisions, lessons).",
				IsMutating:  true,
				Parameters: map[string]any{
					"type": "object",
					"properties": map[string]any{
						"section":  map[string]any{"type": "string", "description": "Section: 偏好与沟通风格 | 长期目标与项目决策 | 经验教训与避坑"},
						"content":  map[string]any{"type": "string", "description": "Concise, actionable memory fact (15-80 chars)"},
						"replaces": map[string]any{"type": "string", "description": "Optional old memory phrase to supersede/update in place"},
					},
					"required": []string{"content"},
				},
			})
			add(providers.CustomToolSpec{
				Name:        "memory_forget",
				Description: "Delete outdated or incorrect memories matching query from both MEMORY.md and L2 archive.",
				IsMutating:  true,
				Parameters: map[string]any{
					"type": "object",
					"properties": map[string]any{
						"query": map[string]any{"type": "string", "description": "Phrase or topic to forget"},
					},
					"required": []string{"query"},
				},
			})
			add(providers.CustomToolSpec{
				Name:        "user_profile_update",
				Description: "Update the cross-bot shared user profile (~/.milo/USER.md) when user states a global preference, tech stack, or rule.",
				IsMutating:  true,
				Parameters: map[string]any{
					"type": "object",
					"properties": map[string]any{
						"action":   map[string]any{"type": "string", "description": "add | update | delete"},
						"section":  map[string]any{"type": "string", "description": "基本信息与偏好 | 技术栈与工作方式 | 沟通偏好与雷区"},
						"content":  map[string]any{"type": "string", "description": "Concise user fact or preference"},
						"replaces": map[string]any{"type": "string", "description": "Optional old phrase to replace when action=update"},
					},
					"required": []string{"action", "content"},
				},
			})
		}
	}

	// 2. Procedural Skills & Soul Evolution
	add(providers.CustomToolSpec{
		Name:        "skill_list",
		Description: "List saved reusable procedural skills (SKILL.md SOPs) available to you.",
		Parameters:  map[string]any{"type": "object", "properties": map[string]any{}},
	})
	add(providers.CustomToolSpec{
		Name:        "skill_load",
		Description: "Load the full SOP steps of a saved procedural skill by slug or name.",
		Parameters: map[string]any{
			"type": "object",
			"properties": map[string]any{
				"name_or_slug": map[string]any{"type": "string"},
			},
			"required": []string{"name_or_slug"},
		},
	})
	add(providers.CustomToolSpec{
		Name:        "skill_save",
		Description: "Save a proven multi-step workflow as a reusable procedural SKILL.md (Chat-as-Teach-a-Task).",
		IsMutating:  true,
		Parameters: map[string]any{
			"type": "object",
			"properties": map[string]any{
				"name":           map[string]any{"type": "string", "description": "Short display name of the skill"},
				"summary":        map[string]any{"type": "string", "description": "One-sentence summary of when to use it"},
				"triggers":       map[string]any{"type": "array", "items": map[string]any{"type": "string"}, "description": "Trigger phrases"},
				"steps_markdown": map[string]any{"type": "string", "description": "Step-by-step SOP markdown"},
				"global":         map[string]any{"type": "boolean", "description": "Share across all bots (default false)"},
			},
			"required": []string{"name", "steps_markdown"},
		},
	})
	add(providers.CustomToolSpec{
		Name:        "soul_evolve",
		Description: "Evolve your own personality/communication style in SOUL.md when explicitly requested by the user.",
		IsMutating:  true,
		Parameters: map[string]any{
			"type": "object",
			"properties": map[string]any{
				"mode":    map[string]any{"type": "string", "description": "append (default) | replace"},
				"content": map[string]any{"type": "string", "description": "Persona rule or updated SOUL.md content"},
			},
			"required": []string{"content"},
		},
	})

	// 3. Teammates & Multi-Model Orchestration
	if tctx.Depth < maxTeammateCallDepth {
		add(providers.CustomToolSpec{
			Name:        "list_teammates",
			Description: "List all dispatchable teammate Bots with full capability cards (@handle, role, SOUL summary, skills, saved SOPs, permission level, workspace, bound model, and historical success stats).",
			Parameters:  map[string]any{"type": "object", "properties": map[string]any{}},
		})
		add(providers.CustomToolSpec{
			Name:        "plan_dispatch",
			Description: "Analyze a task and return deterministic teammate matching scores, caveats (e.g. READ_ONLY limits), and recommended topology (DIRECT_SELF | SINGLE_DELEGATE | PARALLEL_DISPATCH | PIPELINE_CHAIN).",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"task": map[string]any{"type": "string", "description": "Task or user goal to route across teammate Bots"},
				},
				"required": []string{"task"},
			},
		})
		add(providers.CustomToolSpec{
			Name:        "ask_teammate",
			Description: "Delegate a task to a specific teammate Bot (e.g. @arch, @git, @dev, or any user-created custom Bot) running their own model, SOUL.md, and tools.",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"teammate": map[string]any{"type": "string", "description": "Teammate @handle, name, or ID"},
					"task":     map[string]any{"type": "string", "description": "Clear actionable task description"},
				},
				"required": []string{"teammate", "task"},
			},
		})
		add(providers.CustomToolSpec{
			Name:        "dispatch_teammates_parallel",
			Description: "Run multiple teammate Bots concurrently for independent parallel research, implementation, or cross-review.",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"tasks": map[string]any{
						"type": "array",
						"items": map[string]any{
							"type": "object",
							"properties": map[string]any{
								"teammate": map[string]any{"type": "string"},
								"task":     map[string]any{"type": "string"},
							},
							"required": []string{"teammate", "task"},
						},
					},
				},
				"required": []string{"tasks"},
			},
		})
		add(providers.CustomToolSpec{
			Name:        "dispatch_teammates_pipeline",
			Description: "Run an ordered multi-stage teammate pipeline (e.g. Research/Intel -> Architect -> Engineer -> Code Review) where each stage automatically receives the previous stage's output and diff summary (supports {{prev_output}} placeholder).",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"stages": map[string]any{
						"type": "array",
						"items": map[string]any{
							"type": "object",
							"properties": map[string]any{
								"stage":             map[string]any{"type": "string", "description": "Short stage label, e.g. 方案设计 / 编码实现 / PR审查"},
								"teammate":          map[string]any{"type": "string", "description": "Teammate @handle, name, or ID"},
								"task":              map[string]any{"type": "string", "description": "Stage task instructions (optional {{prev_output}} placeholder)"},
								"continue_on_error": map[string]any{"type": "boolean", "description": "Continue remaining stages even if this stage fails"},
							},
							"required": []string{"teammate", "task"},
						},
					},
				},
				"required": []string{"stages"},
			},
		})
	}
	add(providers.CustomToolSpec{
		Name:        "list_models",
		Description: "List all enabled cross-provider AI models currently runnable on this host with live quota status.",
		Parameters:  map[string]any{"type": "object", "properties": map[string]any{}},
	})
	if tctx.Depth < maxTeammateCallDepth {
		add(providers.CustomToolSpec{
			Name:        "cross_model_debate",
			Description: "Run a parallel cross-model second opinion or blind review across 2-3 different models (e.g. Claude + Codex + Gemini) without polluting Chat sessions.",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"topic":  map[string]any{"type": "string", "description": "Question or design proposal to evaluate"},
					"models": map[string]any{"type": "array", "items": map[string]any{"type": "string"}, "description": "2-3 model names/slugs from list_models"},
				},
				"required": []string{"topic", "models"},
			},
		})
	}

	// 4. Web Search, Read-Only Web Fetch & Real Browser
	add(providers.CustomToolSpec{
		Name:        "web_search",
		Description: "Search the live public web for documentation, breaking news, or facts without needing an exact URL.",
		Parameters: map[string]any{
			"type": "object",
			"properties": map[string]any{
				"query":       map[string]any{"type": "string"},
				"max_results": map[string]any{"type": "integer"},
			},
			"required": []string{"query"},
		},
	})
	add(providers.CustomToolSpec{
		Name:        "web_fetch",
		Description: "Fetch and extract readable plain text from a public HTTP/HTTPS webpage (SSRF-safe, read-only) to verify facts beyond search snippets.",
		Parameters: map[string]any{
			"type": "object",
			"properties": map[string]any{
				"url":       map[string]any{"type": "string", "description": "Public http:// or https:// URL to read."},
				"max_chars": map[string]any{"type": "integer", "description": "Optional character cap (default 6000, max 16000)."},
			},
			"required": []string{"url"},
		},
	})
	if browserOn {
		add(providers.CustomToolSpec{
			Name:        "browser_open",
			Description: "Open a public webpage in a persistent Chrome browser (cookies and login sessions stay logged in across turns) and extract title, text, links, interactive elements, and login-wall hints.",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"url":        map[string]any{"type": "string"},
					"screenshot": map[string]any{"type": "boolean", "description": "Capture PNG screenshot (default false)"},
				},
				"required": []string{"url"},
			},
		})
		add(providers.CustomToolSpec{
			Name:        "browser_snapshot",
			Description: "Inspect the current live persistent browser tab (including pages just logged into by the user via takeover) and extract readable text, links, and interactive elements.",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"url":        map[string]any{"type": "string", "description": "Optional URL to navigate first"},
					"screenshot": map[string]any{"type": "boolean"},
				},
			},
		})
		add(providers.CustomToolSpec{
			Name:        "browser_act",
			Description: "Perform a fast interactive action in the persistent browser tab: navigate, screenshot, click, fill/type, press, scroll, back, reload, or takeover.",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"action":   map[string]any{"type": "string", "description": "navigate | screenshot | click | fill | press | scroll | back | reload | takeover"},
					"url":      map[string]any{"type": "string"},
					"selector": map[string]any{"type": "string", "description": "CSS selector for click/fill"},
					"text":     map[string]any{"type": "string", "description": "Text to fill or key name for press"},
				},
				"required": []string{"action"},
			},
		})
		add(providers.CustomToolSpec{
			Name:        "browser_request_takeover",
			Description: "Push an interactive portrait mobile live browser card directly into the user's chat bubble whenever a website requires login, QR scan, 2FA, CAPTCHA, or human confirmation. Login cookies stay persisted afterward.",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"title":  map[string]any{"type": "string", "description": "Short Chinese action title, e.g. '请登录 GitHub 账号'"},
					"detail": map[string]any{"type": "string", "description": "Concise instruction for what the user should complete"},
					"url":    map[string]any{"type": "string", "description": "Optional webpage URL to open first in portrait view (defaults to current tab)"},
				},
				"required": []string{"title"},
			},
		})
	}

	// 5. Workspace Time-Machine Rollback, Git/GitHub, RAG, Scripts & Sandbox
	add(providers.CustomToolSpec{
		Name:        "workspace_rollback",
		Description: "Restore the workspace working tree back to the pre-turn time-machine checkpoint snapshot, undoing the previous turn's file edits.",
		IsMutating:  true,
		Parameters: map[string]any{
			"type": "object",
			"properties": map[string]any{
				"confirm": map[string]any{"type": "boolean", "description": "Set true to execute rollback"},
			},
		},
	})
	if ghOn {
		add(providers.CustomToolSpec{
			Name:        "git_status",
			Description: "Inspect current Git branch, dirty file count, ahead/behind, and active worktrees in the bound workspace.",
			Parameters:  map[string]any{"type": "object", "properties": map[string]any{}},
		})
		add(providers.CustomToolSpec{
			Name:        "git_diff",
			Description: "Return a concise summary and hunks of uncommitted working-tree changes in the bound workspace.",
			Parameters:  map[string]any{"type": "object", "properties": map[string]any{}},
		})
		add(providers.CustomToolSpec{
			Name:        "gh_list_prs",
			Description: "List open/recent GitHub Pull Requests for the bound repository via gh CLI.",
			Parameters:  map[string]any{"type": "object", "properties": map[string]any{}},
		})
		add(providers.CustomToolSpec{
			Name:        "gh_list_issues",
			Description: "List GitHub Issues for the bound repository via gh CLI.",
			Parameters:  map[string]any{"type": "object", "properties": map[string]any{}},
		})
	}
	if ragOn {
		add(providers.CustomToolSpec{
			Name:        "workspace_rag_search",
			Description: "BM25 knowledge-base search across workspace source files, README/docs, and Bot MEMORY.md.",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"query":    map[string]any{"type": "string"},
					"max_hits": map[string]any{"type": "integer"},
				},
				"required": []string{"query"},
			},
		})
	}
	if codeExecOn {
		add(providers.CustomToolSpec{
			Name:        "workspace_scripts_list",
			Description: "Discover available project scripts (package.json, go test, swift test, gradle, .milo/scripts.json) and their running status.",
			Parameters:  map[string]any{"type": "object", "properties": map[string]any{}},
		})
		add(providers.CustomToolSpec{
			Name:          "workspace_script_run",
			Description:   "Run a discovered workspace script or build/test command in the bound workspace.",
			IsMutating:    true,
			RequiresShell: true,
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"script_id": map[string]any{"type": "string"},
					"command":   map[string]any{"type": "string", "description": "Optional command override"},
				},
				"required": []string{"script_id"},
			},
		})
		add(providers.CustomToolSpec{
			Name:          "sandbox_eval",
			Description:   "Execute a short verification snippet in python/node/bash/go and return stdout/stderr.",
			IsMutating:    true,
			RequiresShell: true,
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"language": map[string]any{"type": "string", "description": "python | node | js | bash | sh"},
					"code":     map[string]any{"type": "string"},
				},
				"required": []string{"language", "code"},
			},
		})
	}

	// 6. Self-Programmable Smart Routines
	if schedOn {
		add(providers.CustomToolSpec{
			Name:        "routine_list",
			Description: "List your active proactive scheduled routines.",
			Parameters:  map[string]any{"type": "object", "properties": map[string]any{}},
		})
		add(providers.CustomToolSpec{
			Name:        "routine_upsert",
			Description: "Create or update a proactive scheduled routine (supports 5-field cron or Chinese cadences like '每天 09:00', plus silent notify_only_if_changed mode).",
			IsMutating:  true,
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"id":                     map[string]any{"type": "string", "description": "Optional routine ID to update"},
					"title":                  map[string]any{"type": "string"},
					"schedule":               map[string]any{"type": "string", "description": "e.g. '0 9 * * 1-5' or '每天 09:00' or '每4小时'"},
					"prompt":                 map[string]any{"type": "string", "description": "Task instructions executed when triggered"},
					"notify_only_if_changed": map[string]any{"type": "boolean", "description": "Only notify user when something meaningful changed"},
					"enabled":                map[string]any{"type": "boolean", "description": "Default true"},
				},
				"required": []string{"title", "schedule", "prompt"},
			},
		})
		add(providers.CustomToolSpec{
			Name:        "routine_delete",
			Description: "Delete a scheduled routine by ID or title.",
			IsMutating:  true,
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"id_or_title": map[string]any{"type": "string"},
				},
				"required": []string{"id_or_title"},
			},
		})
		add(providers.CustomToolSpec{
			Name:        "proactive_config_get",
			Description: "Read your Proactive Pulse preferences (PROACTIVE.md), daily message budget, scout model, quiet hours, backoff state, and recent 7-day proactive history.",
			Parameters:  map[string]any{"type": "object", "properties": map[string]any{}},
		})
		add(providers.CustomToolSpec{
			Name:        "proactive_config_update",
			Description: "Update your Proactive Pulse settings (mode: OFF|IMPORTANT_ONLY|SMART, daily_limit: 1-12, scout_provider, scout_model, quiet_hours, sources, append_like, append_dislike, or notes_markdown).",
			IsMutating:  true,
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"mode":                map[string]any{"type": "string", "description": "OFF | IMPORTANT_ONLY | SMART"},
					"daily_limit":         map[string]any{"type": "integer", "description": "Max proactive messages per day (1-12)"},
					"scout_provider":      map[string]any{"type": "string", "description": "Optional provider name for Stage 1 Scout (empty = Auto Fast)"},
					"scout_model":         map[string]any{"type": "string", "description": "Optional model name for Stage 1 Scout (empty = Auto Fast)"},
					"scout_effort":        map[string]any{"type": "string", "description": "Reasoning effort for Scout: NONE|MINIMAL|LOW|MEDIUM|HIGH|XHIGH|MAX|ULTRA"},
					"scout_permission":    map[string]any{"type": "string", "description": "Execution permission for Scout: READ_ONLY|APPROVAL|AUTO_EDIT|FULL_ACCESS"},
					"scout_fast_mode":     map[string]any{"type": "boolean", "description": "Enable Fast Lane for Scout model when supported"},
					"quiet_hours":         map[string]any{"type": "string", "description": "e.g. '22:30-08:30' or 'OFF'"},
					"min_gap_hours":       map[string]any{"type": "integer", "description": "Min hours between proactive messages (1-24)"},
					"idle_after_chat_min": map[string]any{"type": "integer", "description": "Minutes to stay quiet after user chats (0-720)"},
					"sources":             map[string]any{"type": "array", "items": map[string]any{"type": "string"}, "description": "Allowed signal whitelist: team_intel, memory, workspace, web, macos_calendar"},
					"focus":               map[string]any{"type": "string", "description": "Concise user-facing topics/focus for proactive messages"},
					"append_like":         map[string]any{"type": "string", "description": "Append a topic/style preference the user wants more of"},
					"append_dislike":      map[string]any{"type": "string", "description": "Append a topic/style preference the user wants to avoid"},
					"notes_markdown":      map[string]any{"type": "string", "description": "Optional full replacement for PROACTIVE.md notes body"},
				},
			},
		})
		add(providers.CustomToolSpec{
			Name:        "proactive_preview_now",
			Description: "Trigger one Proactive Pulse cycle right now (bypassing cooldown/quiet hours) so the user can preview how useful/interesting your proactive outreach is.",
			IsMutating:  true,
			Parameters:  map[string]any{"type": "object", "properties": map[string]any{}},
		})
	}

	// 6b. CEO / DISPATCHER Global Team Intelligence Tools (read-only cross-bot aggregation, excluding SideChats)
	if isDispatcherBot(tctx.Bot) {
		add(providers.CustomToolSpec{
			Name:        "team_intel_overview",
			Description: "CEO-only global overview aggregating all subordinate Bots' MEMORY.md highlights, recent main/group chat progress (excluding SideChats), and active coding projects/sessions.",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"max_chars": map[string]any{"type": "integer", "description": "Max output length in runes (default 3500)"},
				},
			},
		})
		add(providers.CustomToolSpec{
			Name:        "team_memory_search",
			Description: "CEO-only cross-bot BM25 search across ALL Bots' L1 MEMORY.md and L2 memory archives, returning hits tagged with source Bot.",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"query": map[string]any{"type": "string", "description": "Search topic or keywords across the whole team"},
					"top_k": map[string]any{"type": "integer", "description": "Max hits (default 10)"},
				},
				"required": []string{"query"},
			},
		})
		add(providers.CustomToolSpec{
			Name:        "team_conversation_read",
			Description: "CEO-only read access to the latest main-chat or group-chat bubbles of a specific subordinate Bot or group conversation (SideChats are excluded).",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"target": map[string]any{"type": "string", "description": "Bot @handle, name, ID, or group conversation title/ID"},
					"limit":  map[string]any{"type": "integer", "description": "Max recent messages (default 12, max 30)"},
				},
				"required": []string{"target"},
			},
		})
	}

	// 7. Creative, Media Delivery, HTTP API, Native macOS Host & External MCP Ecosystem
	add(providers.CustomToolSpec{
		Name:        "send_attachment",
		Description: "Send an image, video, PDF, or file from your workspace or uploads directory directly to the user in this chat (renders inline preview and downloadable card on desktop and mobile).",
		Parameters: map[string]any{
			"type": "object",
			"properties": map[string]any{
				"path":         map[string]any{"type": "string", "description": "Relative or absolute path inside the workspace or uploads directory"},
				"display_name": map[string]any{"type": "string", "description": "Optional friendly file name"},
				"kind":         map[string]any{"type": "string", "description": "Optional kind hint: IMAGE | VIDEO | FILE"},
			},
			"required": []string{"path"},
		},
	})
	add(providers.CustomToolSpec{
		Name:        "generate_image",
		Description: "Generate a PNG artwork/diagram image via configured image provider and automatically deliver it to the user in this chat.",
		Parameters: map[string]any{
			"type": "object",
			"properties": map[string]any{
				"prompt": map[string]any{"type": "string"},
				"style":  map[string]any{"type": "string"},
				"ratio":  map[string]any{"type": "string", "description": "1:1 | 16:9 | 9:16"},
			},
			"required": []string{"prompt"},
		},
	})
	add(providers.CustomToolSpec{
		Name:        "http_request",
		Description: "Send an SSRF-safe public HTTP GET/POST/PUT/DELETE request and inspect status, headers, and body.",
		Parameters: map[string]any{
			"type": "object",
			"properties": map[string]any{
				"method":  map[string]any{"type": "string"},
				"url":     map[string]any{"type": "string"},
				"headers": map[string]any{"type": "object"},
				"body":    map[string]any{"type": "string"},
			},
			"required": []string{"url"},
		},
	})
	if runtime.GOOS == "darwin" {
		add(providers.CustomToolSpec{
			Name:        "macos_local_tool",
			Description: "Read-only native macOS host integration: clipboard_read, calendar_today, reminders_list, notes_list.",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"action": map[string]any{"type": "string", "description": "clipboard_read | calendar_today | reminders_list | notes_list"},
				},
				"required": []string{"action"},
			},
		})
	}
	if mcpOn {
		add(providers.CustomToolSpec{
			Name:        "external_mcp_list",
			Description: "List external MCP servers auto-discovered on this machine (~/.milo/mcp_servers.json, Claude, Codex, Cursor) and optionally list a server's tools.",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"server": map[string]any{"type": "string", "description": "Optional server name to query tools/list"},
				},
			},
		})
		add(providers.CustomToolSpec{
			Name:          "external_mcp_call",
			Description:   "Invoke a tool on a discovered local stdio external MCP server.",
			IsMutating:    true,
			RequiresShell: true,
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"server":    map[string]any{"type": "string"},
					"tool":      map[string]any{"type": "string"},
					"arguments": map[string]any{"type": "object"},
				},
				"required": []string{"server", "tool"},
			},
		})
	}

	names := make([]string, 0, len(specs))
	for _, s := range specs {
		names = append(names, s.Name)
	}
	return specs, names
}

// ExecuteBotTool is the single canonical execution handler for all Bot tools, invoked both
// in-process by HTTP API drivers and via /v1/orchestrator/bot/tools/call by CLI MCP processes.
func (e *Engine) ExecuteBotTool(ctx context.Context, tctx BotToolContext, name, rawArgs string) (string, proto.BotProcessStep, bool) {
	t0 := time.Now()
	cleanName := strings.TrimSpace(name)
	var args map[string]any
	_ = json.Unmarshal([]byte(rawArgs), &args)
	if args == nil {
		args = map[string]any{}
	}
	strArg := func(k string) string {
		if v, ok := args[k].(string); ok {
			return strings.TrimSpace(v)
		}
		return ""
	}
	intArg := func(k string, def int) int {
		if v, ok := args[k].(float64); ok {
			return int(v)
		}
		return def
	}
	boolArg := func(k string, def bool) bool {
		if v, ok := args[k].(bool); ok {
			return v
		}
		return def
	}
	strSliceArg := func(k string) []string {
		raw, ok := args[k].([]any)
		if !ok {
			return nil
		}
		var out []string
		for _, item := range raw {
			if s, ok2 := item.(string); ok2 && strings.TrimSpace(s) != "" {
				out = append(out, strings.TrimSpace(s))
			}
		}
		return out
	}

	makeStep := func(title, out string, err error) (string, proto.BotProcessStep, bool) {
		isWarn := err != nil
		res := out
		logLine := out
		if err != nil {
			logLine = err.Error()
			if res == "" {
				res = "Error: " + err.Error()
			}
		}
		step := proto.BotProcessStep{
			Title:         title,
			Command:       truncateUTF8WithSuffix(cleanName+" "+strings.TrimSpace(rawArgs), 120, "…"),
			DurationLabel: fmt.Sprintf("%dms", time.Since(t0).Milliseconds()),
			OutputLog:     truncateUTF8WithSuffix(logLine, 220, "…"),
			IsWarning:     isWarn,
		}
		return res, step, true
	}

	normPerm := normalizeBotPermission(tctx.Permission)
	if normPerm == "" {
		normPerm = "AUTO_EDIT"
	}
	allowWrite := normPerm != "READ_ONLY"
	allowShell := normPerm == "FULL_ACCESS" || normPerm == "APPROVAL"
	isApproval := normPerm == "APPROVAL"

	if len(tctx.AllowedTools) > 0 {
		allowed := false
		for _, name := range tctx.AllowedTools {
			if strings.TrimSpace(name) == cleanName {
				allowed = true
				break
			}
		}
		if !allowed {
			return makeStep("已拦截 · "+cleanName, "", fmt.Errorf("当前执行上下文未开放工具 %s", cleanName))
		}
	}
	if reqPlugin := requiredPluginForBotTool(cleanName); reqPlugin != "" && !e.isPluginEnabled(tctx.Plugins, reqPlugin) {
		return makeStep("已拦截 · "+cleanName, "", fmt.Errorf("插件 %s 未启用，已拒绝调用工具 %s", reqPlugin, cleanName))
	}

	requestApprovalCard := func(title, risk string) error {
		bubbleID := strings.TrimSpace(tctx.BubbleID)
		topicID := tctx.TopicID
		sideID := tctx.SideChatID
		if bubbleID == "" && tctx.Conv.ID != "" {
			e.mu.Lock()
			if sc, ok := e.activeBotScopes[tctx.Conv.ID]; ok {
				if topicID == nil {
					topicID = sc.topicID
				}
				if sideID == nil {
					sideID = sc.sideChatID
				}
			}
			e.mu.Unlock()
			msgs := scopedBubbles(tctx.Conv, topicID, sideID)
			for i := len(msgs) - 1; i >= 0; i-- {
				if !msgs[i].IsFromUser && (msgs[i].DeliveryStatus == "REPLYING" || msgs[i].SpeakerBotID != nil && *msgs[i].SpeakerBotID == tctx.Bot.ID) {
					bubbleID = msgs[i].ID
					break
				}
			}
		}
		if tctx.Conv.ID == "" || bubbleID == "" {
			return fmt.Errorf("需审批模式：当前无法定位活动对话气泡，已拒绝此操作")
		}
		if !e.requestBotApproval(ctx, tctx.Conv.ID, topicID, sideID, bubbleID, tctx.Bot.Name, providers.PermissionRequest{
			ToolName: cleanName,
			Title:    title,
			Detail:   truncateUTF8WithSuffix(rawArgs, 600, "…"),
			Risk:     risk,
		}) {
			return fmt.Errorf("用户拒绝了此操作（或审批超时）")
		}
		return nil
	}
	// requireMCPApproval prompts only for CLI MCP calls on statically mutating tools (HTTP API drivers
	// already prompt via OnPermissionRequest when CustomToolSpec.IsMutating/RequiresShell is true).
	requireMCPApproval := func(title, risk string) error {
		if !tctx.ViaMCP || !isApproval {
			return nil
		}
		return requestApprovalCard(title, risk)
	}
	// requireDynamicApproval prompts in APPROVAL mode for BOTH HTTP API and CLI MCP when a tool's
	// CustomToolSpec stays non-mutating (so read-only variants work in READ_ONLY) but this specific
	// invocation mutates external state or spawns a local process.
	requireDynamicApproval := func(title, risk string) error {
		if !isApproval {
			return nil
		}
		return requestApprovalCard(title, risk)
	}

	switch cleanName {
	case "memory_search":
		hits := e.SearchBotMemories(tctx.Bot.ID, strArg("query"), intArg("top_k", 6))
		if len(hits) == 0 {
			return makeStep("检索长期记忆", "未找到与该关键词匹配的记忆条目。", nil)
		}
		b, _ := json.MarshalIndent(hits, "", "  ")
		return makeStep("检索长期记忆", string(b), nil)

	case "memory_upsert":
		if !allowWrite {
			return makeStep("更新长期记忆", "", fmt.Errorf("只读模式禁止修改长期记忆"))
		}
		if err := requireMCPApproval("更新长期记忆 MEMORY.md", "修改文件"); err != nil {
			return makeStep("更新长期记忆", "", err)
		}
		content := strArg("content")
		if content == "" {
			return makeStep("更新长期记忆", "", fmt.Errorf("content 不能为空"))
		}
		op := MemoryDiffOp{
			Action:   "add",
			Section:  strArg("section"),
			Content:  content,
			Replaces: strArg("replaces"),
		}
		if op.Replaces != "" {
			op.Action = "update"
		}
		_, changed := e.ApplyBotMemoryOps(tctx.Bot.ID, []MemoryDiffOp{op}, "刚刚由助手更新")
		if !changed {
			return makeStep("更新长期记忆", "该记忆条目已存在，无需重复写入。", nil)
		}
		return makeStep("更新长期记忆", "已写入长期记忆 MEMORY.md："+content, nil)

	case "memory_forget":
		if !allowWrite {
			return makeStep("清理长期记忆", "", fmt.Errorf("只读模式禁止清理长期记忆"))
		}
		if err := requireMCPApproval("清理长期记忆 MEMORY.md", "修改文件"); err != nil {
			return makeStep("清理长期记忆", "", err)
		}
		q := strArg("query")
		if q == "" {
			return makeStep("清理长期记忆", "", fmt.Errorf("query 不能为空"))
		}
		_, changed := e.ApplyBotMemoryOps(tctx.Bot.ID, []MemoryDiffOp{{Action: "delete", Content: q}}, "刚刚已清理")
		if !changed {
			return makeStep("清理长期记忆", "未找到匹配的记忆条目。", nil)
		}
		return makeStep("清理长期记忆", "已从 MEMORY.md 与历史归档中遗忘相关条目："+q, nil)

	case "user_profile_update":
		if !allowWrite {
			return makeStep("更新全局用户画像", "", fmt.Errorf("只读模式禁止修改全局用户画像"))
		}
		if err := requireMCPApproval("更新全局用户画像 USER.md", "修改文件"); err != nil {
			return makeStep("更新全局用户画像", "", err)
		}
		act := strArg("action")
		if act == "" {
			act = "add"
		}
		content := strArg("content")
		if content == "" {
			return makeStep("更新全局用户画像", "", fmt.Errorf("content 不能为空"))
		}
		_, changed, err := e.UpdateUserProfile([]MemoryDiffOp{{
			Action:   act,
			Section:  strArg("section"),
			Content:  content,
			Replaces: strArg("replaces"),
		}})
		if err != nil {
			return makeStep("更新全局用户画像", "", err)
		}
		if !changed {
			return makeStep("更新全局用户画像", "全局画像 USER.md 无需变更。", nil)
		}
		return makeStep("更新全局用户画像", "已同步更新跨 Bot 全局用户画像 USER.md："+content, nil)

	case "skill_list":
		list := e.ListSkills(tctx.Bot.ID)
		if len(list) == 0 {
			return makeStep("查看技能库", "当前尚无已保存的可复用技能 SOP（可使用 skill_save 沉淀）。", nil)
		}
		b, _ := json.MarshalIndent(list, "", "  ")
		return makeStep("查看技能库", string(b), nil)

	case "skill_load":
		sk, ok := e.LoadSkill(tctx.Bot.ID, strArg("name_or_slug"))
		if !ok {
			return makeStep("加载技能 SOP", "", fmt.Errorf("未找到技能: %s", strArg("name_or_slug")))
		}
		b, _ := json.MarshalIndent(sk, "", "  ")
		return makeStep("加载技能 SOP · "+sk.Name, string(b), nil)

	case "skill_save":
		if !allowWrite {
			return makeStep("沉淀复用技能", "", fmt.Errorf("只读模式禁止写入技能文件"))
		}
		if err := requireMCPApproval("保存可复用技能 SOP", "修改文件"); err != nil {
			return makeStep("沉淀复用技能", "", err)
		}
		sk, err := e.SaveSkill(
			tctx.Bot.ID,
			strArg("name"),
			strArg("summary"),
			strSliceArg("triggers"),
			strArg("steps_markdown"),
			boolArg("global", false),
		)
		if err != nil {
			return makeStep("沉淀复用技能", "", err)
		}
		return makeStep("沉淀复用技能 · "+sk.Name, fmt.Sprintf("已将流程技能「%s」保存至 ~/.milo/skills/%s.md 并同步到技能标签。", sk.Name, sk.Slug), nil)

	case "soul_evolve":
		if !allowWrite {
			return makeStep("进化人设 SOUL.md", "", fmt.Errorf("只读模式禁止修改人设文件"))
		}
		if err := requireMCPApproval("更新人设 SOUL.md", "修改文件"); err != nil {
			return makeStep("进化人设 SOUL.md", "", err)
		}
		mode := strArg("mode")
		if mode == "" {
			mode = "append"
		}
		updated, err := e.EvolveBotSoul(tctx.Bot.ID, mode, strArg("content"))
		if err != nil {
			return makeStep("进化人设 SOUL.md", "", err)
		}
		return makeStep("进化人设 SOUL.md", "已更新 SOUL.md（长度 "+fmt.Sprintf("%d", len(updated.SoulPrompt))+" 字节）并实时同步到助手资料卡。", nil)

	case "list_teammates":
		snap := e.store.Snapshot()
		cards := e.BuildTeammateCapabilityCards(tctx.Bot, snap)
		b, _ := json.MarshalIndent(cards, "", "  ")
		return makeStep("查询可调度队友画像", string(b), nil)

	case "plan_dispatch":
		task := strArg("task")
		if task == "" {
			return makeStep("评估派工路由", "", fmt.Errorf("task 不能为空"))
		}
		snap := e.store.Snapshot()
		rec := e.RecommendTeammatesForTask(tctx.Bot, task, snap)
		b, _ := json.MarshalIndent(rec, "", "  ")
		return makeStep("评估派工路由 · "+rec.Topology, string(b), nil)

	case "ask_teammate":
		res := e.AskTeammate(ctx, tctx, strArg("teammate"), strArg("task"))
		b, _ := json.MarshalIndent(res, "", "  ")
		if res.Status == "FAILED" {
			return makeStep("协作队友 · "+strArg("teammate"), string(b), fmt.Errorf("%s", res.Error))
		}
		return makeStep("协作队友 · "+res.Name, string(b), nil)

	case "dispatch_teammates_parallel":
		rawTasks, _ := args["tasks"].([]any)
		var reqs []TeammateTaskRequest
		for _, it := range rawTasks {
			m, ok := it.(map[string]any)
			if !ok {
				continue
			}
			tm, _ := m["teammate"].(string)
			tk, _ := m["task"].(string)
			if strings.TrimSpace(tm) != "" && strings.TrimSpace(tk) != "" {
				reqs = append(reqs, TeammateTaskRequest{Teammate: tm, Task: tk})
			}
		}
		if len(reqs) == 0 {
			return makeStep("并行派发队友工单", "", fmt.Errorf("tasks 列表为空"))
		}
		results := e.DispatchTeammatesParallel(ctx, tctx, reqs)
		b, _ := json.MarshalIndent(results, "", "  ")
		return makeStep(fmt.Sprintf("并行派发 %d 位队友", len(results)), string(b), nil)

	case "dispatch_teammates_pipeline":
		rawStages, _ := args["stages"].([]any)
		var stages []TeammatePipelineStage
		for _, it := range rawStages {
			m, ok := it.(map[string]any)
			if !ok {
				continue
			}
			tm, _ := m["teammate"].(string)
			tk, _ := m["task"].(string)
			stName, _ := m["stage"].(string)
			cont, _ := m["continue_on_error"].(bool)
			if strings.TrimSpace(tm) != "" && strings.TrimSpace(tk) != "" {
				stages = append(stages, TeammatePipelineStage{
					Teammate:        tm,
					Stage:           stName,
					Task:            tk,
					ContinueOnError: cont,
				})
			}
		}
		if len(stages) == 0 {
			return makeStep("流水线派发队友", "", fmt.Errorf("stages 列表为空"))
		}
		results := e.DispatchTeammatesPipeline(ctx, tctx, stages)
		b, _ := json.MarshalIndent(results, "", "  ")
		return makeStep(fmt.Sprintf("流水线接力 %d 阶段", len(results)), string(b), nil)

	case "list_models":
		models := e.ListOrchestratorModels()
		b, _ := json.MarshalIndent(models, "", "  ")
		return makeStep("查询可用跨模型池", string(b), nil)

	case "cross_model_debate":
		if tctx.Depth >= maxTeammateCallDepth {
			return makeStep("跨模型盲审辩论", "", fmt.Errorf("已达最大嵌套深度 %d，禁止继续发起跨模型辩论", maxTeammateCallDepth))
		}
		topic := strArg("topic")
		reqModels := strSliceArg("models")
		if topic == "" || len(reqModels) < 2 {
			return makeStep("跨模型盲审辩论", "", fmt.Errorf("topic 和至少 2 个 models 必填"))
		}
		if len(reqModels) > 3 {
			reqModels = reqModels[:3]
		}
		avail := e.ListOrchestratorModels()
		type opinion struct {
			Model    string `json:"model"`
			Provider string `json:"provider"`
			Output   string `json:"output"`
			Error    string `json:"error,omitempty"`
		}
		opinions := make([]opinion, len(reqModels))
		type donePair struct {
			idx int
			op  opinion
		}
		ch := make(chan donePair, len(reqModels))
		for i, mq := range reqModels {
			go func(idx int, modelQ string) {
				resolved, rErr := ResolveOrchestratorModel(avail, "", modelQ)
				if rErr != nil {
					ch <- donePair{idx: idx, op: opinion{Model: modelQ, Error: rErr.Error()}}
					return
				}
				mctx, mcancel := context.WithTimeout(ctx, 90*time.Second)
				defer mcancel()
				res := providers.RunTurn(mctx, providers.TurnRequest{
					BotID:        tctx.Bot.ID,
					Provider:     resolved.Provider,
					Model:        resolved.Name,
					Permission:   "READ_ONLY",
					SystemPrompt: "你正在参与独立盲评，请直接指出最关键的优缺点、隐蔽风险与可执行结论，保持高信噪比。",
					Prompt:       topic,
					Workdir:      tctx.Workdir,
					QuickDirect:  true,
				}, providers.StreamCallbacks{})
				op := opinion{
					Model:    resolved.Name,
					Provider: resolved.Provider,
					Output:   truncateUTF8WithSuffix(strings.TrimSpace(res.FullText), 4000, "…"),
				}
				if res.Error != nil && op.Output == "" {
					op.Error = res.Error.Error()
				}
				ch <- donePair{idx: idx, op: op}
			}(i, mq)
		}
		for range reqModels {
			p := <-ch
			opinions[p.idx] = p.op
		}
		b, _ := json.MarshalIndent(opinions, "", "  ")
		return makeStep("跨模型盲审 · "+strings.Join(reqModels, " vs "), string(b), nil)

	case "web_search":
		out, err := providers.WebSearch(ctx, strArg("query"), intArg("max_results", 6))
		return makeStep("联网搜索 · "+truncateOneLine(strArg("query"), 24), out, err)

	case "web_fetch":
		targetURL := strArg("url")
		out, err := providers.FetchWebSnippet(ctx, targetURL)
		if err == nil {
			capChars := intArg("max_chars", 6000)
			if capChars <= 0 {
				capChars = 6000
			}
			if capChars > 16000 {
				capChars = 16000
			}
			out = truncateRunes(out, capChars)
		}
		return makeStep("读取网页正文 · "+truncateOneLine(targetURL, 32), out, err)

	case "browser_open":
		out, err := e.BotBrowserOpen(ctx, tctx.Bot.ID, strArg("url"), boolArg("screenshot", false))
		if err == nil && boolArg("screenshot", false) {
			e.attachBrowserScreenshotFromOutput(tctx, out)
		}
		return makeStep("浏览器打开网页", out, err)

	case "browser_snapshot":
		out, err := e.BotBrowserSnapshot(ctx, tctx.Bot.ID, strArg("url"), boolArg("screenshot", false))
		if err == nil && boolArg("screenshot", false) {
			e.attachBrowserScreenshotFromOutput(tctx, out)
		}
		return makeStep("抓取浏览器页面快照", out, err)

	case "browser_act":
		actLower := strings.ToLower(strArg("action"))
		isMutatingAct := actLower == "click" || actLower == "fill" || actLower == "type" || actLower == "press"
		if isMutatingAct && !allowWrite {
			return makeStep("浏览器操作 · "+actLower, "", fmt.Errorf("只读模式禁止执行修改网页状态的交互操作"))
		}
		if isMutatingAct {
			if err := requireDynamicApproval("网页交互 · "+actLower, "操作网页元素"); err != nil {
				return makeStep("浏览器操作 · "+actLower, "", err)
			}
		}
		out, err := e.BotBrowserAct(ctx, tctx.Bot.ID, strArg("action"), strArg("selector"), strArg("text"), strArg("url"))
		if err == nil && actLower == "screenshot" {
			e.attachBrowserScreenshotFromOutput(tctx, out)
		}
		return makeStep("浏览器操作 · "+strArg("action"), out, err)

	case "browser_request_takeover":
		out, err := e.BotBrowserRequestTakeoverForScope(ctx, tctx.Bot.ID, tctx.Conv.ID, tctx.BubbleID, strArg("title"), strArg("detail"), strArg("url"))
		return makeStep("推送竖屏实时网页接管", out, err)

	case "workspace_rollback":
		if !allowWrite {
			return makeStep("工作区时光机回滚", "", fmt.Errorf("只读模式禁止回滚工作区文件"))
		}
		if !boolArg("confirm", true) {
			return makeStep("工作区时光机回滚", "已取消回滚。", nil)
		}
		if err := requireMCPApproval("回滚工作区至上轮快照", "修改文件"); err != nil {
			return makeStep("工作区时光机回滚", "", err)
		}
		e.mu.Lock()
		cp, ok := e.lastBotCheckpoints[tctx.Conv.ID]
		e.mu.Unlock()
		if !ok || cp.TreeHash == "" {
			return makeStep("工作区时光机回滚", "", fmt.Errorf("本会话暂无可回滚的上轮检查点快照"))
		}
		summary, err := gitops.RestoreTurnCheckpoint(ctx, cp.Workdir, cp.TreeHash)
		return makeStep("工作区时光机回滚", summary, err)

	case "git_status":
		st := gitops.InspectRepoStatus(ctx, tctx.Workdir)
		b, _ := json.MarshalIndent(st, "", "  ")
		return makeStep("检查 Git 状态", string(b), nil)

	case "git_diff":
		files, addN, delN := gitops.ComputeDualDiffs(ctx, tctx.Workdir, "")
		if len(files) == 0 {
			return makeStep("检查 Git Diff", "工作区干净，暂无未提交改动。", nil)
		}
		var sb strings.Builder
		fmt.Fprintf(&sb, "共 %d 个改动文件 (+%d -%d):\n", len(files), addN, delN)
		for _, f := range files {
			fmt.Fprintf(&sb, "\n--- %s (%s +%d -%d) ---\n%s\n", f.Path, f.Status, f.Additions, f.Deletions, truncateUTF8WithSuffix(f.Hunk, 1800, "\n…"))
		}
		return makeStep("检查 Git Diff", truncateUTF8WithSuffix(sb.String(), 12000, "\n…"), nil)

	case "gh_list_prs":
		prs, err := gitops.ListPullRequests(ctx, tctx.Workdir)
		if err != nil {
			return makeStep("查询 GitHub PR", "", err)
		}
		b, _ := json.MarshalIndent(prs, "", "  ")
		return makeStep("查询 GitHub PR", string(b), nil)

	case "gh_list_issues":
		issues, err := gitops.ListIssues(ctx, tctx.Workdir)
		if err != nil {
			return makeStep("查询 GitHub Issues", "", err)
		}
		b, _ := json.MarshalIndent(issues, "", "  ")
		return makeStep("查询 GitHub Issues", string(b), nil)

	case "workspace_rag_search":
		out := e.searchWorkspaceRAG(tctx.Workdir, tctx.Bot.ID, strArg("query"), intArg("max_hits", 8))
		return makeStep("检索本地知识库", out, nil)

	case "workspace_scripts_list":
		scripts := e.DiscoverWorkspaceScripts(tctx.Workdir)
		b, _ := json.MarshalIndent(scripts, "", "  ")
		return makeStep("发现工作区脚本", string(b), nil)

	case "workspace_script_run":
		if !allowShell {
			return makeStep("运行工作区脚本", "", fmt.Errorf("当前权限模式不允许执行终端脚本（需完全访问或审批权限）"))
		}
		if err := requireMCPApproval("运行工作区脚本", "执行命令"); err != nil {
			return makeStep("运行工作区脚本", "", err)
		}
		sid := strArg("script_id")
		cmdOver := strArg("command")
		if cmdOver == "" {
			for _, sc := range e.DiscoverWorkspaceScripts(tctx.Workdir) {
				if sc.ID == sid {
					cmdOver = sc.Command
					break
				}
			}
		}
		if cmdOver == "" {
			return makeStep("运行工作区脚本", "", fmt.Errorf("未找到脚本 %s", sid))
		}
		out, _, code, err := e.ExecTerminalCommand(ctx, tctx.Workdir, cmdOver, 45)
		res := fmt.Sprintf("exit=%d\n%s", code, out)
		return makeStep("运行脚本 · "+sid, res, err)

	case "sandbox_eval":
		if !allowShell {
			return makeStep("沙盒执行代码", "", fmt.Errorf("当前权限模式不允许运行沙盒命令（需完全访问或审批权限）"))
		}
		if err := requireMCPApproval("沙盒执行代码", "执行命令"); err != nil {
			return makeStep("沙盒执行代码", "", err)
		}
		out, durMs, err := e.EvalSandbox(ctx, strArg("language"), strArg("code"))
		res := fmt.Sprintf("(%dms)\n%s", durMs, out)
		return makeStep("沙盒执行 · "+strArg("language"), res, err)

	case "routine_list":
		list := e.ListBotRoutines(tctx.Bot.ID)
		if len(list) == 0 {
			return makeStep("查看定时例程", "当前尚未配置主动定时例程。", nil)
		}
		b, _ := json.MarshalIndent(list, "", "  ")
		return makeStep("查看定时例程", string(b), nil)

	case "routine_upsert":
		if !allowWrite {
			return makeStep("配置定时例程", "", fmt.Errorf("只读模式禁止修改定时例程"))
		}
		if err := requireMCPApproval("配置定时例程 · "+strArg("title"), "配置定时任务"); err != nil {
			return makeStep("配置定时例程", "", err)
		}
		rt, err := e.UpsertBotRoutine(tctx.Bot.ID, BotRoutine{
			ID:                  strArg("id"),
			Title:               strArg("title"),
			Schedule:            strArg("schedule"),
			Prompt:              strArg("prompt"),
			NotifyOnlyIfChanged: boolArg("notify_only_if_changed", false),
			Enabled:             boolArg("enabled", true),
		})
		if err != nil {
			return makeStep("配置定时例程", "", err)
		}
		b, _ := json.MarshalIndent(rt, "", "  ")
		return makeStep("配置定时例程 · "+rt.Title, string(b), nil)

	case "routine_delete":
		if !allowWrite {
			return makeStep("删除定时例程", "", fmt.Errorf("只读模式禁止删除定时例程"))
		}
		if err := requireMCPApproval("删除定时例程 · "+strArg("id_or_title"), "配置定时任务"); err != nil {
			return makeStep("删除定时例程", "", err)
		}
		ok := e.DeleteBotRoutine(tctx.Bot.ID, strArg("id_or_title"))
		if !ok {
			return makeStep("删除定时例程", "", fmt.Errorf("未找到例程: %s", strArg("id_or_title")))
		}
		return makeStep("删除定时例程", "已删除定时例程："+strArg("id_or_title"), nil)

	case "proactive_config_get":
		view, err := e.GetBotProactiveConfigView(tctx.Bot.ID)
		if err != nil {
			return makeStep("读取主动脉搏配置", "", err)
		}
		b, _ := json.MarshalIndent(view, "", "  ")
		return makeStep("读取主动脉搏配置", string(b), nil)

	case "proactive_config_update":
		if !allowWrite {
			return makeStep("更新主动脉搏配置", "", fmt.Errorf("只读模式禁止修改主动脉搏配置"))
		}
		if err := requireMCPApproval("更新主动脉搏配置", "修改主动提醒配置"); err != nil {
			return makeStep("更新主动脉搏配置", "", err)
		}
		patch := ProactiveUpdatePatch{
			AppendLike:    strArg("append_like"),
			AppendDislike: strArg("append_dislike"),
		}
		if v, ok := args["mode"].(string); ok && strings.TrimSpace(v) != "" {
			s := strings.TrimSpace(v)
			patch.Mode = &s
		}
		if v, ok := args["daily_limit"].(float64); ok && int(v) > 0 {
			n := int(v)
			patch.DailyLimit = &n
		}
		if v, ok := args["scout_provider"].(string); ok {
			s := strings.TrimSpace(v)
			patch.ScoutProvider = &s
		}
		if v, ok := args["scout_model"].(string); ok {
			s := strings.TrimSpace(v)
			patch.ScoutModel = &s
		}
		if v, ok := args["scout_effort"].(string); ok && strings.TrimSpace(v) != "" {
			s := strings.TrimSpace(v)
			patch.ScoutEffort = &s
		}
		if v, ok := args["scout_permission"].(string); ok && strings.TrimSpace(v) != "" {
			s := strings.TrimSpace(v)
			patch.ScoutPermission = &s
		}
		if v, ok := args["scout_fast_mode"].(bool); ok {
			b := v
			patch.ScoutFastMode = &b
		}
		if v, ok := args["quiet_hours"].(string); ok && strings.TrimSpace(v) != "" {
			s := strings.TrimSpace(v)
			patch.QuietHours = &s
		}
		if v, ok := args["min_gap_hours"].(float64); ok && int(v) > 0 {
			n := int(v)
			patch.MinGapHours = &n
		}
		if v, ok := args["idle_after_chat_min"].(float64); ok && int(v) >= 0 {
			n := int(v)
			patch.IdleAfterChatMin = &n
		}
		if _, exists := args["sources"]; exists {
			patch.Sources = strSliceArg("sources")
			patch.SourcesSet = true
		}
		if v, ok := args["focus"].(string); ok {
			s := strings.TrimSpace(v)
			patch.Focus = &s
		}
		if v, ok := args["notes_markdown"].(string); ok && strings.TrimSpace(v) != "" {
			s := strings.TrimSpace(v)
			patch.NotesMarkdown = &s
		}
		view, err := e.UpdateBotProactiveConfig(tctx.Bot.ID, patch)
		if err != nil {
			return makeStep("更新主动脉搏配置", "", err)
		}
		b, _ := json.MarshalIndent(view, "", "  ")
		return makeStep("更新主动脉搏配置", string(b), nil)

	case "proactive_preview_now":
		if !allowWrite {
			return makeStep("试发主动脉搏", "", fmt.Errorf("只读模式禁止触发主动推送"))
		}
		if err := requireMCPApproval("立即试发主动脉搏", "触发主动巡检与推送"); err != nil {
			return makeStep("试发主动脉搏", "", err)
		}
		res, err := e.TriggerBotProactiveNow(ctx, tctx.Bot.ID, true)
		b, _ := json.MarshalIndent(res, "", "  ")
		return makeStep("试发主动脉搏", string(b), err)

	case "team_intel_overview":
		if !isDispatcherBot(tctx.Bot) {
			return makeStep("汇总全员团队情报", "", fmt.Errorf("仅幕僚长（CEO/DISPATCHER）可访问跨 Bot 全局情报"))
		}
		brief := e.BuildTeamIntelBrief(tctx.Bot, e.store.Snapshot(), intArg("max_chars", 3500))
		if brief == "" {
			brief = "当前各下属 Bot 与编码会话暂无可汇总的新进展或记忆。"
		}
		return makeStep("汇总全员团队情报", brief, nil)

	case "team_memory_search":
		if !isDispatcherBot(tctx.Bot) {
			return makeStep("跨 Bot 检索团队记忆", "", fmt.Errorf("仅幕僚长（CEO/DISPATCHER）可检索全员 Bot 记忆"))
		}
		hits := e.SearchTeamMemories(e.store.Snapshot(), strArg("query"), intArg("top_k", 10))
		if len(hits) == 0 {
			return makeStep("跨 Bot 检索团队记忆", "未在全员 Bot 记忆中检索到高度相关的记录。", nil)
		}
		b, _ := json.MarshalIndent(hits, "", "  ")
		return makeStep("跨 Bot 检索团队记忆", string(b), nil)

	case "team_conversation_read":
		if !isDispatcherBot(tctx.Bot) {
			return makeStep("查阅队友主线对话", "", fmt.Errorf("仅幕僚长（CEO/DISPATCHER）可查阅下属 Bot 主线对话"))
		}
		out, err := e.ReadTeamConversation(e.store.Snapshot(), strArg("target"), intArg("limit", 12))
		return makeStep("查阅队友主线对话 · "+strArg("target"), out, err)

	case "send_attachment":
		rawPath := strArg("path")
		dispName := strArg("display_name")
		if dispName == "" {
			dispName = strArg("displayName")
		}
		attKind := strArg("kind")
		att, _, pErr := providers.PublishAttachmentFromPath(tctx.Workdir, e.store.UploadsDir(), rawPath, dispName, attKind)
		if pErr != nil {
			return makeStep("发送附件", "", pErr)
		}
		if tctx.Conv.ID != "" && tctx.BubbleID != "" {
			emitBotBubbleAttachment(e.store, tctx.Conv.ID, tctx.TopicID, tctx.SideChatID, tctx.BubbleID, att)
		}
		dl := ""
		if att.RemotePath != nil {
			dl = *att.RemotePath
		}
		b, _ := json.MarshalIndent(map[string]any{
			"ok":           true,
			"attachment":   att,
			"downloadPath": dl,
			"message":      fmt.Sprintf("已发送附件 %s (%s, %d bytes) 给用户", att.Name, att.Kind, att.SizeBytes),
		}, "", "  ")
		return makeStep("发送附件 · "+att.Name, string(b), nil)

	case "generate_image":
		style := strArg("style")
		if style == "" {
			style = "clean minimalist studio"
		}
		ratio := strArg("ratio")
		if ratio == "" {
			ratio = "1:1"
		}
		resMap, err := e.GenerateStudioImage(ctx, strArg("prompt"), style, ratio, tctx.Bot.ProviderName)
		if err != nil {
			return makeStep("生成配图", "", err)
		}
		// Strip large base64 blob from tool text return to avoid blowing model context.
		delete(resMap, "dataBase64")
		if lp, _ := resMap["localPath"].(string); strings.TrimSpace(lp) != "" {
			dispName, _ := resMap["fileName"].(string)
			if att, _, pErr := providers.PublishAttachmentFromPath("", e.store.UploadsDir(), lp, dispName, "IMAGE"); pErr == nil {
				if tctx.Conv.ID != "" && tctx.BubbleID != "" {
					emitBotBubbleAttachment(e.store, tctx.Conv.ID, tctx.TopicID, tctx.SideChatID, tctx.BubbleID, att)
				}
				resMap["attachment"] = att
			}
		}
		b, _ := json.MarshalIndent(resMap, "", "  ")
		return makeStep("生成配图", string(b), nil)

	case "http_request":
		method := strings.ToUpper(strArg("method"))
		if method == "" {
			method = "GET"
		}
		isMutatingMethod := method != "GET" && method != "HEAD" && method != "OPTIONS"
		if isMutatingMethod && !allowWrite {
			return makeStep("HTTP 请求", "", fmt.Errorf("只读模式禁止发送 %s 请求", method))
		}
		if isMutatingMethod {
			if err := requireDynamicApproval("发送 HTTP "+method+" 请求", "外部网络写入请求"); err != nil {
				return makeStep("HTTP 请求", "", err)
			}
		}
		headers := map[string]string{}
		if rawH, ok := args["headers"].(map[string]any); ok {
			for k, v := range rawH {
				if vs, ok2 := v.(string); ok2 {
					headers[k] = vs
				}
			}
		}
		resMap := e.ExecuteHTTPProxy(ctx, method, strArg("url"), headers, strArg("body"))
		b, _ := json.MarshalIndent(resMap, "", "  ")
		if okFlag, _ := resMap["ok"].(bool); !okFlag {
			errMsg, _ := resMap["error"].(string)
			if errMsg != "" {
				return makeStep("HTTP 请求", string(b), fmt.Errorf("%s", errMsg))
			}
		}
		return makeStep("HTTP 请求", truncateUTF8WithSuffix(string(b), 10000, "\n…"), nil)

	case "macos_local_tool":
		out, err := executeMacOSLocalTool(ctx, strArg("action"))
		return makeStep("本机信息 · "+strArg("action"), out, err)

	case "external_mcp_list":
		servers := DiscoverExternalMCPServers(e.store.DataDir())
		target := strArg("server")
		if target != "" {
			if !allowShell {
				return makeStep("列出外部 MCP 工具", "", fmt.Errorf("当前权限模式不允许启动外部本地 MCP 进程"))
			}
			if err := requireDynamicApproval("列出外部 MCP 工具 · "+target, "启动本地 MCP 进程"); err != nil {
				return makeStep("列出外部 MCP 工具", "", err)
			}
			for _, srv := range servers {
				if strings.EqualFold(srv.Name, target) {
					out, err := callExternalStdioMCP(ctx, srv, "tools/list", map[string]any{})
					return makeStep("列出外部 MCP 工具 · "+srv.Name, out, err)
				}
			}
			return makeStep("列出外部 MCP 工具", "", fmt.Errorf("未发现名为 %q 的外部 MCP 服务器", target))
		}
		redacted := cloneExternalMCPServers(servers)
		for i := range redacted {
			for k := range redacted[i].Env {
				redacted[i].Env[k] = "***"
			}
		}
		b, _ := json.MarshalIndent(redacted, "", "  ")
		return makeStep("发现外部 MCP 服务器", string(b), nil)

	case "external_mcp_call":
		if !allowShell {
			return makeStep("调用外部 MCP", "", fmt.Errorf("当前权限模式不允许调用本地外部 MCP 进程（需完全访问或审批权限）"))
		}
		if err := requireMCPApproval("调用外部 MCP · "+strArg("server")+"/"+strArg("tool"), "执行命令"); err != nil {
			return makeStep("调用外部 MCP", "", err)
		}
		srvName := strArg("server")
		toolName := strArg("tool")
		toolArgs, _ := args["arguments"].(map[string]any)
		if toolArgs == nil {
			toolArgs = map[string]any{}
		}
		servers := DiscoverExternalMCPServers(e.store.DataDir())
		for _, srv := range servers {
			if strings.EqualFold(srv.Name, srvName) {
				out, err := callExternalStdioMCP(ctx, srv, "tools/call", map[string]any{
					"name":      toolName,
					"arguments": toolArgs,
				})
				if err == nil && strings.TrimSpace(out) != "" {
					if mediaAtts, cleaned := providers.ExtractMCPContentMedia(out, e.store.UploadsDir()); len(mediaAtts) > 0 {
						if tctx.Conv.ID != "" && tctx.BubbleID != "" {
							for _, att := range mediaAtts {
								emitBotBubbleAttachment(e.store, tctx.Conv.ID, tctx.TopicID, tctx.SideChatID, tctx.BubbleID, att)
							}
						}
						out = cleaned
					}
				}
				out = truncateUTF8WithSuffix(out, 12000, "\n…")
				return makeStep("外部 MCP · "+srv.Name+"/"+toolName, out, err)
			}
		}
		return makeStep("调用外部 MCP", "", fmt.Errorf("未发现名为 %q 的外部 MCP 服务器", srvName))
	}

	return "", proto.BotProcessStep{}, false
}

func (e *Engine) attachBrowserScreenshotFromOutput(tctx BotToolContext, rawJSON string) {
	if tctx.Conv.ID == "" || tctx.BubbleID == "" || !strings.Contains(rawJSON, "/v1/attachments/") {
		return
	}
	var obj struct {
		Screenshot string `json:"screenshot"`
		Title      string `json:"title"`
	}
	if json.Unmarshal([]byte(rawJSON), &obj) != nil || strings.TrimSpace(obj.Screenshot) == "" {
		return
	}
	disp := strings.TrimSpace(obj.Title)
	if disp != "" {
		disp = disp + ".png"
	}
	if att, _, err := providers.PublishAttachmentFromPath("", e.store.UploadsDir(), obj.Screenshot, disp, "IMAGE"); err == nil {
		emitBotBubbleAttachment(e.store, tctx.Conv.ID, tctx.TopicID, tctx.SideChatID, tctx.BubbleID, att)
	}
}

// ---------- Workspace Knowledge Base BM25 Search (pl_rag) ----------

func (e *Engine) searchWorkspaceRAG(workdir, botID, query string, maxHits int) string {
	if maxHits <= 0 {
		maxHits = 8
	}
	type chunk struct {
		source string
		text   string
	}
	var chunks []chunk

	// Include Bot's own memories
	for _, h := range e.SearchBotMemories(botID, query, 4) {
		chunks = append(chunks, chunk{source: "MEMORY:" + h.Section, text: h.Text})
	}

	dir := gitops.ExpandHome(workdir)
	if dir != "" {
		if st, err := os.Stat(dir); err == nil && st.IsDir() {
			baseReal, realErr := filepath.EvalSymlinks(dir)
			if realErr != nil {
				baseReal = filepath.Clean(dir)
			}
			filesScanned := 0
			_ = filepath.WalkDir(baseReal, func(path string, d os.DirEntry, wErr error) error {
				if wErr != nil || d == nil {
					return nil
				}
				if d.Type()&os.ModeSymlink != 0 {
					if d.IsDir() {
						return filepath.SkipDir
					}
					return nil
				}
				if d.IsDir() {
					n := d.Name()
					if n == ".git" || n == "node_modules" || n == "build" || n == ".build" || n == ".gradle" || n == "dist" {
						return filepath.SkipDir
					}
					return nil
				}
				ext := strings.ToLower(filepath.Ext(d.Name()))
				switch ext {
				case ".md", ".txt", ".go", ".swift", ".kt", ".ts", ".tsx", ".js", ".py", ".rs", ".json", ".yaml", ".yml":
				default:
					return nil
				}
				linfo, err := os.Lstat(path)
				if err != nil || !linfo.Mode().IsRegular() || linfo.Size() == 0 || linfo.Size() > 160*1024 {
					return nil
				}
				filesScanned++
				if filesScanned > 250 {
					return io.EOF
				}
				f, oErr := os.Open(path)
				if oErr != nil {
					return nil
				}
				raw, err := io.ReadAll(io.LimitReader(f, 160*1024+1))
				_ = f.Close()
				if err != nil || len(raw) > 160*1024 {
					return nil
				}
				rel, _ := filepath.Rel(baseReal, path)
				paras := strings.Split(strings.ReplaceAll(string(raw), "\r\n", "\n"), "\n\n")
				for pi, p := range paras {
					pt := strings.TrimSpace(p)
					if len(pt) < 16 {
						continue
					}
					chunks = append(chunks, chunk{
						source: fmt.Sprintf("%s#%d", rel, pi+1),
						text:   truncateUTF8WithSuffix(pt, 500, "…"),
					})
					if len(chunks) >= 1200 {
						return io.EOF
					}
				}
				return nil
			})
		}
	}

	if len(chunks) == 0 {
		return "(工作区知识库为空)"
	}
	docs := make([]string, len(chunks))
	for i, c := range chunks {
		docs[i] = c.source + " " + c.text
	}
	scores := bm25ScoreDocs(query, docs)
	type ranked struct {
		c chunk
		s float64
	}
	var hits []ranked
	for i, s := range scores {
		if s > 0.2 {
			hits = append(hits, ranked{c: chunks[i], s: s})
		}
	}
	sort.Slice(hits, func(i, j int) bool { return hits[i].s > hits[j].s })
	if len(hits) > maxHits {
		hits = hits[:maxHits]
	}
	if len(hits) == 0 {
		return "(未在工作区知识库找到高相关片段)"
	}
	var sb strings.Builder
	for i, h := range hits {
		fmt.Fprintf(&sb, "[%d] %s (score=%.2f)\n%s\n\n", i+1, h.c.source, h.s, h.c.text)
	}
	return strings.TrimSpace(sb.String())
}

// ---------- Native macOS Read-Only Host Tool ----------

func executeMacOSLocalTool(ctx context.Context, action string) (string, error) {
	if runtime.GOOS != "darwin" {
		return "", fmt.Errorf("macos_local_tool 仅支持 macOS 宿主机")
	}
	cctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	switch strings.ToLower(strings.TrimSpace(action)) {
	case "clipboard_read":
		cmd := exec.CommandContext(cctx, "pbpaste")
		out, err := cmd.Output()
		if err != nil {
			return "", err
		}
		txt := strings.TrimSpace(string(out))
		if txt == "" {
			return "(剪贴板为空)", nil
		}
		return truncateUTF8WithSuffix(txt, 4000, "\n…"), nil
	case "calendar_today":
		script := `set todayStart to (current date)
set hours of todayStart to 0
set minutes of todayStart to 0
set seconds of todayStart to 0
set todayEnd to todayStart + (1 * days)
set outList to {}
tell application "Calendar"
  repeat with c in calendars
    repeat with e in (every event of c whose start date >= todayStart and start date < todayEnd)
      set end of outList to ((summary of e) as text) & " | " & ((start date of e) as text)
    end repeat
  end repeat
end tell
return outList as text`
		cmd := exec.CommandContext(cctx, "osascript", "-e", script)
		out, err := cmd.CombinedOutput()
		if err != nil {
			return "", fmt.Errorf("读取日历失败（可能需 macOS 自动化权限）: %s", truncateOneLine(string(out), 180))
		}
		txt := strings.TrimSpace(string(out))
		if txt == "" {
			return "今日日历暂无日程。", nil
		}
		return truncateUTF8WithSuffix(txt, 4000, "…"), nil
	case "reminders_list":
		script := `set outList to {}
tell application "Reminders"
  repeat with r in (reminders whose completed is false)
    set end of outList to (name of r) as text
    if (count of outList) >= 25 then exit repeat
  end repeat
end tell
return outList as text`
		cmd := exec.CommandContext(cctx, "osascript", "-e", script)
		out, err := cmd.CombinedOutput()
		if err != nil {
			return "", fmt.Errorf("读取提醒事项失败: %s", truncateOneLine(string(out), 180))
		}
		txt := strings.TrimSpace(string(out))
		if txt == "" {
			return "当前没有未完成的提醒事项。", nil
		}
		return truncateUTF8WithSuffix(txt, 4000, "…"), nil
	case "notes_list":
		script := `set outList to {}
tell application "Notes"
  repeat with n in notes
    set end of outList to (name of n) as text
    if (count of outList) >= 20 then exit repeat
  end repeat
end tell
return outList as text`
		cmd := exec.CommandContext(cctx, "osascript", "-e", script)
		out, err := cmd.CombinedOutput()
		if err != nil {
			return "", fmt.Errorf("读取备忘录失败: %s", truncateOneLine(string(out), 180))
		}
		txt := strings.TrimSpace(string(out))
		if txt == "" {
			return "备忘录为空。", nil
		}
		return truncateUTF8WithSuffix(txt, 4000, "…"), nil
	default:
		return "", fmt.Errorf("不支持的 macos_local_tool action=%q（支持 clipboard_read | calendar_today | reminders_list | notes_list）", action)
	}
}

// ---------- External MCP Server Auto-Discovery & Stdio Bridge (pl_mcp) ----------

func (e *Engine) externalMCPServersIfEnabled(plugins []proto.PluginItem) []providers.ExternalMCPServer {
	if !e.isPluginEnabled(plugins, "pl_mcp") {
		return nil
	}
	return DiscoverExternalMCPServers(e.store.DataDir())
}

// externalMCPServersForPerm gates external stdio MCP server process attachment to CLI turns:
// strictly disallowed in READ_ONLY and AUTO_EDIT (per REVIEW_FIXES.md command execution ban),
// and disallowed in unattended background turns unless FULL_ACCESS.
func (e *Engine) externalMCPServersForPerm(plugins []proto.PluginItem, perm string, interactive bool) []providers.ExternalMCPServer {
	switch normalizeBotPermission(perm) {
	case "FULL_ACCESS":
		return e.externalMCPServersIfEnabled(plugins)
	case "APPROVAL":
		if interactive {
			return e.externalMCPServersIfEnabled(plugins)
		}
		return nil
	default:
		return nil
	}
}

type externalMCPFileStat struct {
	exists bool
	mtime  int64
	size   int64
}

type cachedExternalMCPEntry struct {
	stats   [4]externalMCPFileStat
	servers []providers.ExternalMCPServer
}

var (
	externalMCPCacheMu sync.RWMutex
	externalMCPCache   = map[string]cachedExternalMCPEntry{}
)

func statExternalMCPFile(path string) externalMCPFileStat {
	if path == "" {
		return externalMCPFileStat{}
	}
	st, err := os.Stat(path)
	if err != nil || st.IsDir() {
		return externalMCPFileStat{}
	}
	return externalMCPFileStat{exists: true, mtime: st.ModTime().UnixNano(), size: st.Size()}
}

func cloneExternalMCPServers(in []providers.ExternalMCPServer) []providers.ExternalMCPServer {
	if len(in) == 0 {
		return nil
	}
	out := make([]providers.ExternalMCPServer, len(in))
	for i, s := range in {
		if s.Args != nil {
			s.Args = append([]string(nil), s.Args...)
		}
		if s.Env != nil {
			envCopy := make(map[string]string, len(s.Env))
			for k, v := range s.Env {
				envCopy[k] = v
			}
			s.Env = envCopy
		}
		out[i] = s
	}
	return out
}

// DiscoverExternalMCPServers auto-discovers user-configured stdio MCP servers from:
//  1. <dataDir>/mcp_servers.json (Milo explicit config, highest priority)
//  2. ~/.claude.json
//  3. ~/.cursor/mcp.json
//  4. ~/.codex/config.toml ([mcp_servers.<name>])
// Never returns the internal "milo" server to prevent recursion.
// Results are mtime-cached per (dataDir, home) across all 4 config paths.
func DiscoverExternalMCPServers(dataDir string) []providers.ExternalMCPServer {
	home, _ := os.UserHomeDir()
	var paths [4]string
	if dataDir != "" {
		paths[0] = filepath.Join(dataDir, "mcp_servers.json")
	}
	if home != "" {
		paths[1] = filepath.Join(home, ".claude.json")
		paths[2] = filepath.Join(home, ".cursor", "mcp.json")
		paths[3] = filepath.Join(home, ".codex", "config.toml")
	}
	var curStats [4]externalMCPFileStat
	for i, p := range paths {
		curStats[i] = statExternalMCPFile(p)
	}
	cacheKey := dataDir + "\x00" + home
	externalMCPCacheMu.RLock()
	if ent, ok := externalMCPCache[cacheKey]; ok && ent.stats == curStats {
		cached := cloneExternalMCPServers(ent.servers)
		externalMCPCacheMu.RUnlock()
		return cached
	}
	externalMCPCacheMu.RUnlock()

	found := map[string]providers.ExternalMCPServer{}
	addServer := func(s providers.ExternalMCPServer) {
		n := strings.TrimSpace(s.Name)
		if n == "" || strings.EqualFold(n, "milo") || strings.TrimSpace(s.Command) == "" {
			return
		}
		key := strings.ToLower(n)
		if _, exists := found[key]; !exists {
			s.Name = n
			found[key] = s
		}
	}

	parseJSONMCPFile := func(path string) {
		raw, err := os.ReadFile(path)
		if err != nil || len(raw) == 0 {
			return
		}
		var doc struct {
			MCPServers map[string]struct {
				Command string            `json:"command"`
				Args    []string          `json:"args"`
				Env     map[string]string `json:"env"`
			} `json:"mcpServers"`
		}
		if json.Unmarshal(raw, &doc) != nil {
			return
		}
		for name, entry := range doc.MCPServers {
			addServer(providers.ExternalMCPServer{
				Name:    name,
				Command: entry.Command,
				Args:    entry.Args,
				Env:     entry.Env,
			})
		}
	}

	if paths[0] != "" && curStats[0].exists {
		parseJSONMCPFile(paths[0])
	}
	if paths[1] != "" && curStats[1].exists {
		parseJSONMCPFile(paths[1])
	}
	if paths[2] != "" && curStats[2].exists {
		parseJSONMCPFile(paths[2])
	}
	if paths[3] != "" && curStats[3].exists {
		for _, srv := range parseCodexTOMLMCPServers(paths[3]) {
			addServer(srv)
		}
	}

	out := make([]providers.ExternalMCPServer, 0, len(found))
	for _, v := range found {
		out = append(out, v)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Name < out[j].Name })

	externalMCPCacheMu.Lock()
	if len(externalMCPCache) > 32 {
		clear(externalMCPCache)
	}
	externalMCPCache[cacheKey] = cachedExternalMCPEntry{
		stats:   curStats,
		servers: cloneExternalMCPServers(out),
	}
	externalMCPCacheMu.Unlock()
	return out
}

var (
	tomlMCPSectionRe = regexp.MustCompile(`^\s*\[mcp_servers\.([A-Za-z0-9_-]+)\]\s*$`)
	tomlStringValRe  = regexp.MustCompile(`^\s*([A-Za-z0-9_]+)\s*=\s*"([^"]*)"`)
	tomlArrayValRe   = regexp.MustCompile(`^\s*args\s*=\s*\[(.*)\]`)
)

func parseCodexTOMLMCPServers(path string) []providers.ExternalMCPServer {
	raw, err := os.ReadFile(path)
	if err != nil {
		return nil
	}
	byName := map[string]*providers.ExternalMCPServer{}
	curName := ""
	for _, rawLine := range strings.Split(strings.ReplaceAll(string(raw), "\r\n", "\n"), "\n") {
		line := strings.TrimSpace(rawLine)
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		if strings.HasPrefix(line, "[") {
			if m := tomlMCPSectionRe.FindStringSubmatch(line); len(m) == 2 {
				curName = m[1]
				if byName[curName] == nil {
					byName[curName] = &providers.ExternalMCPServer{Name: curName}
				}
			} else {
				curName = ""
			}
			continue
		}
		if curName == "" {
			continue
		}
		if m := tomlStringValRe.FindStringSubmatch(line); len(m) == 3 && m[1] == "command" {
			byName[curName].Command = m[2]
		} else if m := tomlArrayValRe.FindStringSubmatch(line); len(m) == 2 {
			var parsed []string
			if json.Unmarshal([]byte("["+m[1]+"]"), &parsed) == nil {
				byName[curName].Args = parsed
			}
		}
	}
	var out []providers.ExternalMCPServer
	for _, s := range byName {
		if s.Command != "" {
			out = append(out, *s)
		}
	}
	return out
}

// callExternalStdioMCP performs a single bounded JSON-RPC 2.0 MCP handshake + request over stdio,
// enabling even HTTP API Bots (OpenAI/Anthropic/DeepSeek/Gemini/Ollama) to call local MCP servers.
func callExternalStdioMCP(ctx context.Context, srv providers.ExternalMCPServer, method string, params map[string]any) (string, error) {
	cctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()

	cmdBin := srv.Command
	if !strings.ContainsRune(cmdBin, os.PathSeparator) {
		if resolved := providers.FindBinary(cmdBin); resolved != "" {
			cmdBin = resolved
		}
	}
	cmd := exec.CommandContext(cctx, cmdBin, srv.Args...)
	env := providers.EnrichedEnv()
	for k, v := range srv.Env {
		env = append(env, k+"="+v)
	}
	cmd.Env = env
	configureExecProcAttr(cmd)
	stdin, err := cmd.StdinPipe()
	if err != nil {
		return "", err
	}
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return "", err
	}
	if err := cmd.Start(); err != nil {
		return "", fmt.Errorf("启动外部 MCP %s 失败: %w", srv.Name, err)
	}
	defer func() {
		_ = stdin.Close()
		terminateExecProcessGroup(cmd.Process)
		_ = cmd.Wait()
	}()

	writeMsg := func(msg map[string]any) error {
		b, mErr := json.Marshal(msg)
		if mErr != nil {
			return mErr
		}
		_, wErr := stdin.Write(append(b, '\n'))
		return wErr
	}

	_ = writeMsg(map[string]any{
		"jsonrpc": "2.0",
		"id":      1,
		"method":  "initialize",
		"params": map[string]any{
			"protocolVersion": "2024-11-05",
			"capabilities":    map[string]any{},
			"clientInfo":      map[string]any{"name": "milo-bot", "version": "2.36"},
		},
	})
	_ = writeMsg(map[string]any{"jsonrpc": "2.0", "method": "notifications/initialized", "params": map[string]any{}})
	if err := writeMsg(map[string]any{
		"jsonrpc": "2.0",
		"id":      2,
		"method":  method,
		"params":  params,
	}); err != nil {
		return "", err
	}

	sc := bufio.NewScanner(stdout)
	sc.Buffer(make([]byte, 16*1024), 2*1024*1024)
	for sc.Scan() {
		line := strings.TrimSpace(sc.Text())
		if line == "" {
			continue
		}
		var envResp struct {
			ID     any             `json:"id"`
			Result json.RawMessage `json:"result"`
			Error  *struct {
				Message string `json:"message"`
			} `json:"error"`
		}
		if json.Unmarshal([]byte(line), &envResp) != nil {
			continue
		}
		if fmt.Sprint(envResp.ID) != "2" {
			continue
		}
		if envResp.Error != nil {
			return "", fmt.Errorf("MCP error: %s", envResp.Error.Message)
		}
		return strings.TrimSpace(string(envResp.Result)), nil
	}
	return "", fmt.Errorf("外部 MCP %s 未返回有效响应", srv.Name)
}
