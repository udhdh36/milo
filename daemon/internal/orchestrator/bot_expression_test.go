package orchestrator

import (
	"path/filepath"
	"strings"
	"testing"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func TestMoodTagStreamFilterByteByByteAndParagraphTransitions(t *testing.T) {
	raw := "[[mood:😅|facepalm_sigh|chevron]]\n抱歉，刚才这一步漏了个边界。\n\n[[mood:💡|eureka_spark|star]]\n不过你看这里其实有巧解！\n\n[[mood:👌|salute_nod|happy]] 改完就彻底稳了。"
	var seen []BotExpression
	filter := NewMoodTagStreamFilter(func(expr BotExpression) {
		seen = append(seen, expr)
	})
	var sb strings.Builder
	// Feed 1 byte at a time to stress arbitrary chunk splits across UTF-8 & tag delimiters.
	for i := 0; i < len(raw); i++ {
		sb.WriteString(filter.Process(raw[i : i+1]))
	}
	sb.WriteString(filter.Flush())

	wantText := "抱歉，刚才这一步漏了个边界。\n\n不过你看这里其实有巧解！\n\n改完就彻底稳了。"
	if sb.String() != wantText {
		t.Fatalf("clean text mismatch:\n got: %q\nwant: %q", sb.String(), wantText)
	}
	if len(seen) != 3 {
		t.Fatalf("expected 3 mood expressions, got %d (%+v)", len(seen), seen)
	}
	if seen[0] != (BotExpression{Emoji: "😅", Action: "facepalm_sigh", Eye: "chevron_squeeze"}) {
		t.Errorf("seen[0] = %+v", seen[0])
	}
	if seen[1] != (BotExpression{Emoji: "💡", Action: "eureka_spark", Eye: "sparkle_star"}) {
		t.Errorf("seen[1] = %+v", seen[1])
	}
	if seen[2] != (BotExpression{Emoji: "👌", Action: "salute_nod", Eye: "happy_arc"}) {
		t.Errorf("seen[2] = %+v", seen[2])
	}
}

func TestMoodTagStreamFilterPreservesMarkdownAndCodeBlocks(t *testing.T) {
	raw := strings.Join([]string{
		"[[mood:💻|code_craft]]",
		"参考 [Milo 文档](https://example.com) 和 [[普通双括号]]。",
		"行内示例：`[[mood:🎉|celebrate_cheer]]` 应保持原样。",
		"`[[mood:🔥|excited_hop]]` 行首行内代码也应保持原样。",
		"```txt",
		"[[mood:🤯|mind_blown|dizzy]]",
		"```",
		"尾部保留单个左括号 [",
	}, "\n")

	var seen []BotExpression
	filter := NewMoodTagStreamFilter(func(expr BotExpression) {
		seen = append(seen, expr)
	})
	got := filter.Process(raw) + filter.Flush()

	if len(seen) != 1 || seen[0].Action != "code_craft" || seen[0].Emoji != "💻" {
		t.Fatalf("expected only leading tag parsed, got %+v", seen)
	}
	for _, keep := range []string{
		"[Milo 文档](https://example.com)",
		"[[普通双括号]]",
		"`[[mood:🎉|celebrate_cheer]]`",
		"`[[mood:🔥|excited_hop]]`",
		"[[mood:🤯|mind_blown|dizzy]]",
		"尾部保留单个左括号 [",
	} {
		if !strings.Contains(got, keep) {
			t.Errorf("expected cleaned text to preserve %q\nfull output:\n%s", keep, got)
		}
	}
	if strings.Contains(got, "[[mood:💻|code_craft]]") {
		t.Errorf("leading mood tag leaked into output: %q", got)
	}
}

func TestClassifyBotProcessExpressionWorkStates(t *testing.T) {
	cases := []struct {
		name       string
		step       proto.BotProcessStep
		wantEmoji  string
		wantAction string
		wantEye    string
	}{
		{"read", proto.BotProcessStep{Title: "read_file", Command: "read_file store.go"}, "📖", "book_scan", ""},
		{"search", proto.BotProcessStep{Title: "grep", Command: "rg BotAvatar"}, "🔍", "detective_search", ""},
		{"edit", proto.BotProcessStep{Title: "edit_file", Command: "edit_file engine.go"}, "✍️", "code_craft", ""},
		{"shell", proto.BotProcessStep{Title: "run_command", Command: "zsh -lc ls"}, "⚡", "terminal_rhythm", ""},
		{"test", proto.BotProcessStep{Title: "go test", Command: "go test -race ./..."}, "🧪", "test_lab_check", "skeptic_slant"},
		{"build", proto.BotProcessStep{Title: "build", Command: "gradlew assembleRelease"}, "⚙️", "build_hammer", ""},
		{"git", proto.BotProcessStep{Title: "git diff", Command: "git diff --stat"}, "🔀", "diff_compare", "skeptic_slant"},
		{"web", proto.BotProcessStep{Title: "web_search", Command: "web_search SwiftUI Canvas"}, "🌐", "web_surf_float", ""},
		{"browser", proto.BotProcessStep{Title: "browser_open", Command: "browser_open https://milo.app"}, "🖥️", "web_surf_float", "wide_surprise"},
		{"debate", proto.BotProcessStep{Title: "cross_model_debate", Command: "盲审架构"}, "⚖️", "debate_seesaw", "skeptic_slant"},
		{"teammate", proto.BotProcessStep{Title: "ask_teammate", Command: "派工审查"}, "🤝", "dispatch_conduct", ""},
		{"image", proto.BotProcessStep{Title: "generate_image", Command: "生成配图"}, "🎨", "art_sketch", "sparkle_star"},
		{"rollback", proto.BotProcessStep{Title: "workspace_rollback", Command: "回滚快照"}, "⏪", "rollback_rewind", ""},
		{"memory", proto.BotProcessStep{Title: "memory_upsert", Command: "更新长期记忆"}, "🗂️", "ponder_gaze", ""},
		{"skill", proto.BotProcessStep{Title: "skill_load", Command: "调用技能库"}, "🧩", "eureka_spark", "sparkle_star"},
		{"routine", proto.BotProcessStep{Title: "routine_upsert", Command: "定时例程"}, "⏰", "salute_nod", ""},
		{"macos", proto.BotProcessStep{Title: "macos_local", Command: "读取日历"}, "📅", "book_scan", ""},
		{"warning", proto.BotProcessStep{Title: "go test", Command: "go test ./...", IsWarning: true}, "🔧", "awkward_sweat", "chevron_squeeze"},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			phrase, expr := ClassifyBotProcessExpression(tc.step)
			if phrase == "" {
				t.Fatalf("empty humanized phrase for %+v", tc.step)
			}
			if expr.Emoji != tc.wantEmoji || expr.Action != tc.wantAction || expr.Eye != tc.wantEye {
				t.Fatalf("got %+v, want {Emoji:%q Action:%q Eye:%q}", expr, tc.wantEmoji, tc.wantAction, tc.wantEye)
			}
		})
	}
}

func TestInferBotTextExpressionContentFallback(t *testing.T) {
	cases := []struct {
		text       string
		wantAction string
		wantEye    string
	}{
		{"抱歉，刚才我把边界条件搞错了。", "facepalm_sigh", "chevron_squeeze"},
		{"千万不要直接删除这个配置文件，会有高风险。", "head_shake_no", "wide_surprise"},
		{"辛苦了，今天确实挺不容易的，别担心慢慢来。", "comfort_sway", "gentle_comfort"},
		{"哈哈哈太逗了这个段子笑死我了！", "laugh_roll", "happy_arc"},
		{"破案了！根因就在这一行提前覆盖了状态。", "eureka_spark", "sparkle_star"},
		{"我们来权衡一下方案一和方案二的优缺点对比。", "debate_seesaw", "skeptic_slant"},
		{"全部通过且 0 警告，大功告成！", "celebrate_cheer", "happy_arc"},
		{"不早了，早点休息，晚安好梦。", "cozy_doze", "sleepy_line"},
		{"谢谢你，太暖心了！", "touched_blink", "heart_eyes"},
		{"需要我顺便把这部分也一起改掉吗？", "head_tilt_curious", ""},
	}
	for _, tc := range cases {
		expr, ok := InferBotTextExpression(tc.text)
		if !ok {
			t.Fatalf("expected fallback match for %q", tc.text)
		}
		if expr.Action != tc.wantAction || expr.Eye != tc.wantEye || expr.Emoji == "" {
			t.Fatalf("for %q: got %+v, want action=%q eye=%q", tc.text, expr, tc.wantAction, tc.wantEye)
		}
	}
}

func TestEmitBotActivityWithExprAndRestartCleanup(t *testing.T) {
	dir := t.TempDir()
	st, err := store.New(dir, 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	st.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		d.BotConversations = append(d.BotConversations, proto.BotConversation{
			ID:       "conv_expr",
			BotID:    "bot_1",
			Kind:     "DIRECT",
			RunState: "RUNNING",
			Messages: []proto.BotChatBubble{
				{ID: "ba_1", IsFromUser: false, DeliveryStatus: "REPLYING"},
			},
		})
		cp := d.BotConversations[len(d.BotConversations)-1]
		return proto.DeltaPatch{BotConv: &cp}
	})

	beforeRev := st.Snapshot().Rev
	expr := BotExpression{Emoji: "🧪", Action: "test_lab_check", Eye: "skeptic_slant"}
	emitBotActivityWithExpr(st, "conv_expr", nil, nil, "ba_1", "正在运行测试验证…", "正在运行测试验证…", &expr)
	deltas, ok := st.DeltasSince(beforeRev)
	if !ok || len(deltas) == 0 {
		t.Fatalf("expected botActivity delta")
	}
	d1 := deltas[len(deltas)-1]
	if d1.LiveEmoji == nil || *d1.LiveEmoji != "🧪" ||
		d1.LiveAction == nil || *d1.LiveAction != "test_lab_check" ||
		d1.LiveEye == nil || *d1.LiveEye != "skeptic_slant" {
		t.Fatalf("unexpected botActivity expr delta: %+v", d1)
	}

	// Mid-stream expression update
	beforeRev2 := st.Snapshot().Rev
	emitBotExpressionOnly(st, "conv_expr", BotExpression{Emoji: "💡", Action: "eureka_spark", Eye: "sparkle_star"})
	deltas2, ok := st.DeltasSince(beforeRev2)
	if !ok || len(deltas2) == 0 {
		t.Fatalf("expected expression-only delta")
	}
	d2 := deltas2[len(deltas2)-1]
	if d2.LiveEmoji == nil || *d2.LiveEmoji != "💡" ||
		d2.LiveAction == nil || *d2.LiveAction != "eureka_spark" {
		t.Fatalf("unexpected expression-only delta: %+v", d2)
	}

	// Simulate daemon restart -> flush disk state, reload, and verify all transient live expression fields clear.
	st.FlushNow()
	reloaded, err := store.New(filepath.Clean(dir), 0, "")
	if err != nil {
		t.Fatalf("reload store: %v", err)
	}
	for _, c := range reloaded.Snapshot().BotConversations {
		if c.ID == "conv_expr" {
			if c.LiveStatusText != "" || c.LiveEmoji != "" || c.LiveAction != "" || c.LiveEye != "" {
				t.Fatalf("stale live expression survived restart: %+v", c)
			}
			return
		}
	}
	t.Fatalf("conv_expr not found after reload")
}
