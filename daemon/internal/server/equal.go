package server

import "milo.nexusai/daemon/internal/proto"

func strPtrEqual(a, b *string) bool {
	if a == b {
		return true
	}
	if a == nil || b == nil {
		return false
	}
	return *a == *b
}

func intPtrEqual(a, b *int) bool {
	if a == b {
		return true
	}
	if a == nil || b == nil {
		return false
	}
	return *a == *b
}

func stringsEqual(a, b []string) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

func attachmentsEqual(a, b []proto.Attachment) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		x, y := &a[i], &b[i]
		if x.ID != y.ID || x.Kind != y.Kind || x.Name != y.Name || x.SizeBytes != y.SizeBytes ||
			!strPtrEqual(x.URIString, y.URIString) ||
			!strPtrEqual(x.RemotePath, y.RemotePath) ||
			!strPtrEqual(x.MimeType, y.MimeType) {
			return false
		}
	}
	return true
}

func processStepsEqual(a, b []proto.BotProcessStep) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		x, y := &a[i], &b[i]
		if x.UID != y.UID || x.Title != y.Title || x.Command != y.Command ||
			x.DurationLabel != y.DurationLabel || x.OutputLog != y.OutputLog ||
			x.IsWarning != y.IsWarning || x.Status != y.Status ||
			x.ToolKind != y.ToolKind || x.ToolName != y.ToolName ||
			x.Target != y.Target || x.StartedAtMs != y.StartedAtMs ||
			x.DurationMs != y.DurationMs || !intPtrEqual(x.AfterTextOffset, y.AfterTextOffset) ||
			len(x.ArgsSummary) != len(y.ArgsSummary) {
			return false
		}
		for j := range x.ArgsSummary {
			if x.ArgsSummary[j] != y.ArgsSummary[j] {
				return false
			}
		}
	}
	return true
}

func approvalCardEqual(a, b *proto.BotApprovalCard) bool {
	if a == b {
		return true
	}
	if a == nil || b == nil {
		return false
	}
	return *a == *b
}

func questionCardEqual(a, b *proto.BotQuestionCard) bool {
	if a == b {
		return true
	}
	if a == nil || b == nil {
		return false
	}
	return a.ID == b.ID && a.Question == b.Question &&
		strPtrEqual(a.SelectedOption, b.SelectedOption) &&
		stringsEqual(a.Options, b.Options)
}

func runDiffCardEqual(a, b *proto.BotRunDiffCard) bool {
	if a == b {
		return true
	}
	if a == nil || b == nil {
		return false
	}
	if a.Summary != b.Summary || len(a.Files) != len(b.Files) {
		return false
	}
	for i := range a.Files {
		if a.Files[i] != b.Files[i] {
			return false
		}
	}
	return true
}

func takeoverCardEqual(a, b *proto.BotTakeoverCard) bool {
	if a == b {
		return true
	}
	if a == nil || b == nil {
		return false
	}
	return *a == *b
}

func replyQuoteEqual(a, b *proto.BotReplyQuote) bool {
	if a == b {
		return true
	}
	if a == nil || b == nil {
		return false
	}
	return *a == *b
}

func forwardRecordEqual(a, b *proto.BotForwardRecord) bool {
	if a == b {
		return true
	}
	if a == nil || b == nil {
		return false
	}
	return a.Title == b.Title && stringsEqual(a.Lines, b.Lines)
}

func reactionsEqual(a, b []proto.BotBubbleReaction) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

func chatMessagesEqual(a, b []proto.ChatMessage) bool {
	if len(a) != len(b) {
		return false
	}
	// Quick tail-first metadata check: edits usually touch the most recent messages.
	for i := len(a) - 1; i >= 0; i-- {
		x, y := &a[i], &b[i]
		if x.ID != y.ID || x.IsUser != y.IsUser || len(x.Text) != len(y.Text) ||
			len(x.ThinkingText) != len(y.ThinkingText) || x.Timestamp != y.Timestamp ||
			len(x.Attachments) != len(y.Attachments) || len(x.ProcessSteps) != len(y.ProcessSteps) {
			return false
		}
		if x.Text != y.Text || x.ThinkingText != y.ThinkingText ||
			!strPtrEqual(x.CodeSnippet, y.CodeSnippet) ||
			!strPtrEqual(x.CodeLanguage, y.CodeLanguage) ||
			!strPtrEqual(x.ModelTag, y.ModelTag) ||
			!strPtrEqual(x.ProviderName, y.ProviderName) ||
			!strPtrEqual(x.ModelName, y.ModelName) ||
			!strPtrEqual(x.EffortLabel, y.EffortLabel) ||
			!approvalCardEqual(x.ApprovalCard, y.ApprovalCard) ||
			!runDiffCardEqual(x.RunDiffCard, y.RunDiffCard) ||
			!attachmentsEqual(x.Attachments, y.Attachments) ||
			!processStepsEqual(x.ProcessSteps, y.ProcessSteps) {
			return false
		}
	}
	return true
}

func botBubblesEqual(a, b []proto.BotChatBubble) bool {
	if len(a) != len(b) {
		return false
	}
	for i := len(a) - 1; i >= 0; i-- {
		x, y := &a[i], &b[i]
		if x.ID != y.ID || x.IsFromUser != y.IsFromUser || len(x.Text) != len(y.Text) ||
			len(x.ThinkingText) != len(y.ThinkingText) || x.Timestamp != y.Timestamp ||
			x.DeliveryStatus != y.DeliveryStatus || x.ActivityLabel != y.ActivityLabel ||
			x.IsProcessExpanded != y.IsProcessExpanded || x.IsContextResetMarker != y.IsContextResetMarker ||
			x.ProactiveKind != y.ProactiveKind || x.CreatedAtMs != y.CreatedAtMs ||
			len(x.Reactions) != len(y.Reactions) || len(x.ProcessSteps) != len(y.ProcessSteps) ||
			len(x.Attachments) != len(y.Attachments) {
			return false
		}
		if x.Text != y.Text || x.ThinkingText != y.ThinkingText ||
			!strPtrEqual(x.MiniProgramTag, y.MiniProgramTag) ||
			!strPtrEqual(x.SpeakerBotID, y.SpeakerBotID) ||
			!strPtrEqual(x.EngineBadge, y.EngineBadge) ||
			!approvalCardEqual(x.ApprovalCard, y.ApprovalCard) ||
			!questionCardEqual(x.QuestionCard, y.QuestionCard) ||
			!runDiffCardEqual(x.RunDiffCard, y.RunDiffCard) ||
			!takeoverCardEqual(x.TakeoverCard, y.TakeoverCard) ||
			!replyQuoteEqual(x.ReplyQuote, y.ReplyQuote) ||
			!forwardRecordEqual(x.ForwardRecord, y.ForwardRecord) ||
			!reactionsEqual(x.Reactions, y.Reactions) ||
			!processStepsEqual(x.ProcessSteps, y.ProcessSteps) ||
			!attachmentsEqual(x.Attachments, y.Attachments) {
			return false
		}
	}
	return true
}

func botQueuedPromptsEqual(a, b []proto.BotQueuedPrompt) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		x, y := &a[i], &b[i]
		if x.ID != y.ID || x.Text != y.Text || x.CreatedAt != y.CreatedAt ||
			x.IsLockedDispatched != y.IsLockedDispatched ||
			!strPtrEqual(x.BubbleID, y.BubbleID) ||
			!strPtrEqual(x.SideChatID, y.SideChatID) ||
			!strPtrEqual(x.TopicID, y.TopicID) ||
			!replyQuoteEqual(x.ReplyQuote, y.ReplyQuote) ||
			!attachmentsEqual(x.Attachments, y.Attachments) {
			return false
		}
	}
	return true
}

func botTopicsEqual(a, b []proto.BotGroupTopic) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		x, y := &a[i], &b[i]
		if x.ID != y.ID || x.Title != y.Title || x.DraftText != y.DraftText ||
			x.HasUnread != y.HasUnread || !botBubblesEqual(x.Messages, y.Messages) {
			return false
		}
	}
	return true
}

func botSideChatsEqual(a, b []proto.BotSideChat) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		x, y := &a[i], &b[i]
		if x.ID != y.ID || x.Title != y.Title || x.DraftText != y.DraftText ||
			x.SoulPrompt != y.SoulPrompt || x.HasUnread != y.HasUnread ||
			x.ProviderSessionID != y.ProviderSessionID || !botBubblesEqual(x.Messages, y.Messages) {
			return false
		}
	}
	return true
}
