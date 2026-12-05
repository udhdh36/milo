package store

import "milo.nexusai/daemon/internal/proto"

func cloneStrPtr(p *string) *string {
	if p == nil {
		return nil
	}
	v := *p
	return &v
}

func cloneBoolPtr(p *bool) *bool {
	if p == nil {
		return nil
	}
	v := *p
	return &v
}

func cloneStrings(in []string) []string {
	if in == nil {
		return nil
	}
	out := make([]string, len(in))
	copy(out, in)
	return out
}

func cloneAttachment(a proto.Attachment) proto.Attachment {
	a.URIString = cloneStrPtr(a.URIString)
	a.RemotePath = cloneStrPtr(a.RemotePath)
	a.MimeType = cloneStrPtr(a.MimeType)
	return a
}

func cloneAttachments(in []proto.Attachment) []proto.Attachment {
	if in == nil {
		return nil
	}
	out := make([]proto.Attachment, len(in))
	for i := range in {
		out[i] = cloneAttachment(in[i])
	}
	return out
}

func cloneIntPtr(p *int) *int {
	if p == nil {
		return nil
	}
	v := *p
	return &v
}

func cloneProcessStep(st proto.BotProcessStep) proto.BotProcessStep {
	if st.ArgsSummary != nil {
		args := make([]proto.ProcessStepArg, len(st.ArgsSummary))
		copy(args, st.ArgsSummary)
		st.ArgsSummary = args
	}
	st.AfterTextOffset = cloneIntPtr(st.AfterTextOffset)
	return st
}

func cloneProcessSteps(in []proto.BotProcessStep) []proto.BotProcessStep {
	if in == nil {
		return nil
	}
	out := make([]proto.BotProcessStep, len(in))
	for i := range in {
		out[i] = cloneProcessStep(in[i])
	}
	return out
}

func cloneApprovalCard(c *proto.BotApprovalCard) *proto.BotApprovalCard {
	if c == nil {
		return nil
	}
	cp := *c
	return &cp
}

func cloneQuestionCard(c *proto.BotQuestionCard) *proto.BotQuestionCard {
	if c == nil {
		return nil
	}
	cp := *c
	cp.Options = cloneStrings(c.Options)
	cp.SelectedOption = cloneStrPtr(c.SelectedOption)
	return &cp
}

func cloneRunDiffCard(c *proto.BotRunDiffCard) *proto.BotRunDiffCard {
	if c == nil {
		return nil
	}
	cp := *c
	if c.Files != nil {
		cp.Files = make([]proto.BotDiffFile, len(c.Files))
		copy(cp.Files, c.Files)
	}
	return &cp
}

func cloneTakeoverCard(c *proto.BotTakeoverCard) *proto.BotTakeoverCard {
	if c == nil {
		return nil
	}
	cp := *c
	return &cp
}

func cloneReplyQuote(q *proto.BotReplyQuote) *proto.BotReplyQuote {
	if q == nil {
		return nil
	}
	cp := *q
	return &cp
}

func cloneForwardRecord(f *proto.BotForwardRecord) *proto.BotForwardRecord {
	if f == nil {
		return nil
	}
	cp := *f
	cp.Lines = cloneStrings(f.Lines)
	return &cp
}

func cloneDiffFiles(in []proto.ProjectDiffFile) []proto.ProjectDiffFile {
	if in == nil {
		return nil
	}
	out := make([]proto.ProjectDiffFile, len(in))
	copy(out, in)
	return out
}

func cloneQueuedPrompts(in []proto.BotQueuedPrompt) []proto.BotQueuedPrompt {
	if in == nil {
		return nil
	}
	out := make([]proto.BotQueuedPrompt, len(in))
	for i := range in {
		q := in[i]
		q.BubbleID = cloneStrPtr(q.BubbleID)
		q.SideChatID = cloneStrPtr(q.SideChatID)
		q.TopicID = cloneStrPtr(q.TopicID)
		q.Attachments = cloneAttachments(q.Attachments)
		q.ReplyQuote = cloneReplyQuote(q.ReplyQuote)
		out[i] = q
	}
	return out
}

func cloneProject(p proto.Project) proto.Project {
	p.DiffFiles = cloneDiffFiles(p.DiffFiles)
	p.SectionName = cloneStrPtr(p.SectionName)
	return p
}

func cloneProjects(in []proto.Project) []proto.Project {
	if in == nil {
		return nil
	}
	out := make([]proto.Project, len(in))
	for i := range in {
		out[i] = cloneProject(in[i])
	}
	return out
}

func cloneChatMessage(m proto.ChatMessage) proto.ChatMessage {
	m.CodeSnippet = cloneStrPtr(m.CodeSnippet)
	m.CodeLanguage = cloneStrPtr(m.CodeLanguage)
	m.ModelTag = cloneStrPtr(m.ModelTag)
	m.Attachments = cloneAttachments(m.Attachments)
	m.ProviderName = cloneStrPtr(m.ProviderName)
	m.ModelName = cloneStrPtr(m.ModelName)
	m.EffortLabel = cloneStrPtr(m.EffortLabel)
	m.ProcessSteps = cloneProcessSteps(m.ProcessSteps)
	m.ApprovalCard = cloneApprovalCard(m.ApprovalCard)
	m.RunDiffCard = cloneRunDiffCard(m.RunDiffCard)
	return m
}

func cloneSession(s proto.ChatSession) proto.ChatSession {
	s.ProjectID = cloneStrPtr(s.ProjectID)
	s.ActiveMessageID = cloneStrPtr(s.ActiveMessageID)
	s.ForkedFromLabel = cloneStrPtr(s.ForkedFromLabel)
	s.ParentSessionID = cloneStrPtr(s.ParentSessionID)
	s.SubagentRoleBadge = cloneStrPtr(s.SubagentRoleBadge)
	s.IsolationBadge = cloneStrPtr(s.IsolationBadge)
	s.DurationLabel = cloneStrPtr(s.DurationLabel)
	s.SectionName = cloneStrPtr(s.SectionName)
	if s.Messages != nil {
		msgs := make([]proto.ChatMessage, len(s.Messages))
		for i := range s.Messages {
			msgs[i] = cloneChatMessage(s.Messages[i])
		}
		s.Messages = msgs
	}
	s.StagedAttachments = cloneAttachments(s.StagedAttachments)
	s.QueuedPrompts = cloneQueuedPrompts(s.QueuedPrompts)
	s.DiffFiles = cloneDiffFiles(s.DiffFiles)
	return s
}

func cloneSessions(in []proto.ChatSession) []proto.ChatSession {
	if in == nil {
		return nil
	}
	out := make([]proto.ChatSession, len(in))
	for i := range in {
		out[i] = cloneSession(in[i])
	}
	return out
}

func cloneBotContact(b proto.BotContact) proto.BotContact {
	b.Skills = cloneStrings(b.Skills)
	b.Memories = cloneStrings(b.Memories)
	b.CronLabel = cloneStrPtr(b.CronLabel)
	b.AuthorizedPeerIDs = cloneStrings(b.AuthorizedPeerIDs)
	return b
}

func cloneBotContacts(in []proto.BotContact) []proto.BotContact {
	if in == nil {
		return nil
	}
	out := make([]proto.BotContact, len(in))
	for i := range in {
		out[i] = cloneBotContact(in[i])
	}
	return out
}

func cloneReactions(in []proto.BotBubbleReaction) []proto.BotBubbleReaction {
	if in == nil {
		return nil
	}
	out := make([]proto.BotBubbleReaction, len(in))
	copy(out, in)
	return out
}

func cloneBotBubble(b proto.BotChatBubble) proto.BotChatBubble {
	b.MiniProgramTag = cloneStrPtr(b.MiniProgramTag)
	b.SpeakerBotID = cloneStrPtr(b.SpeakerBotID)
	b.EngineBadge = cloneStrPtr(b.EngineBadge)
	b.Reactions = cloneReactions(b.Reactions)
	b.ProcessSteps = cloneProcessSteps(b.ProcessSteps)
	b.ApprovalCard = cloneApprovalCard(b.ApprovalCard)
	b.QuestionCard = cloneQuestionCard(b.QuestionCard)
	b.RunDiffCard = cloneRunDiffCard(b.RunDiffCard)
	b.TakeoverCard = cloneTakeoverCard(b.TakeoverCard)
	b.Attachments = cloneAttachments(b.Attachments)
	b.ReplyQuote = cloneReplyQuote(b.ReplyQuote)
	b.ForwardRecord = cloneForwardRecord(b.ForwardRecord)
	return b
}

func cloneBotBubbles(in []proto.BotChatBubble) []proto.BotChatBubble {
	if in == nil {
		return nil
	}
	out := make([]proto.BotChatBubble, len(in))
	for i := range in {
		out[i] = cloneBotBubble(in[i])
	}
	return out
}

func cloneBotConv(c proto.BotConversation) proto.BotConversation {
	c.Messages = cloneBotBubbles(c.Messages)
	c.MemberBotIDs = cloneStrings(c.MemberBotIDs)
	c.ProjectID = cloneStrPtr(c.ProjectID)
	c.ActiveTopicID = cloneStrPtr(c.ActiveTopicID)
	if c.Topics != nil {
		topics := make([]proto.BotGroupTopic, len(c.Topics))
		for i := range c.Topics {
			t := c.Topics[i]
			t.Messages = cloneBotBubbles(t.Messages)
			topics[i] = t
		}
		c.Topics = topics
	}
	if c.Tickets != nil {
		tickets := make([]proto.BotTicketItem, len(c.Tickets))
		copy(tickets, c.Tickets)
		c.Tickets = tickets
	}
	c.QueuedPrompts = cloneQueuedPrompts(c.QueuedPrompts)
	c.SessionModelOverride = cloneStrPtr(c.SessionModelOverride)
	c.SessionEffortOverride = cloneStrPtr(c.SessionEffortOverride)
	if c.SideChats != nil {
		scs := make([]proto.BotSideChat, len(c.SideChats))
		for i := range c.SideChats {
			sc := c.SideChats[i]
			sc.Messages = cloneBotBubbles(sc.Messages)
			scs[i] = sc
		}
		c.SideChats = scs
	}
	c.ActiveSideChatID = cloneStrPtr(c.ActiveSideChatID)
	c.SessionProviderOverride = cloneStrPtr(c.SessionProviderOverride)
	c.SessionPermissionOverride = cloneStrPtr(c.SessionPermissionOverride)
	c.SessionFastModeOverride = cloneBoolPtr(c.SessionFastModeOverride)
	return c
}

func cloneBotConvs(in []proto.BotConversation) []proto.BotConversation {
	if in == nil {
		return nil
	}
	out := make([]proto.BotConversation, len(in))
	for i := range in {
		out[i] = cloneBotConv(in[i])
	}
	return out
}

func cloneScheduledTask(t proto.ScheduledTask) proto.ScheduledTask {
	t.LastRunLabel = cloneStrPtr(t.LastRunLabel)
	return t
}

func cloneScheduledTasks(in []proto.ScheduledTask) []proto.ScheduledTask {
	if in == nil {
		return nil
	}
	out := make([]proto.ScheduledTask, len(in))
	for i := range in {
		out[i] = cloneScheduledTask(in[i])
	}
	return out
}

func cloneProviderSubs(in []proto.ProviderSubscription) []proto.ProviderSubscription {
	if in == nil {
		return nil
	}
	out := make([]proto.ProviderSubscription, len(in))
	for i := range in {
		p := in[i]
		if p.QuotaWindows != nil {
			qw := make([]proto.QuotaWindow, len(p.QuotaWindows))
			copy(qw, p.QuotaWindows)
			p.QuotaWindows = qw
		}
		if p.UsageStats != nil {
			cp := *p.UsageStats
			p.UsageStats = &cp
		}
		out[i] = p
	}
	return out
}

func cloneModelCatalog(in []proto.ModelOption) []proto.ModelOption {
	if in == nil {
		return nil
	}
	out := make([]proto.ModelOption, len(in))
	for i := range in {
		m := in[i]
		m.SupportedEfforts = cloneStrings(m.SupportedEfforts)
		m.FastModeHint = cloneStrPtr(m.FastModeHint)
		out[i] = m
	}
	return out
}

func clonePlugins(in []proto.PluginItem) []proto.PluginItem {
	if in == nil {
		return nil
	}
	out := make([]proto.PluginItem, len(in))
	for i := range in {
		p := in[i]
		if p.Config != nil {
			cfg := make(map[string]string, len(p.Config))
			for k, v := range p.Config {
				cfg[k] = v
			}
			p.Config = cfg
		}
		out[i] = p
	}
	return out
}

func cloneProviderConfigs(in map[string]proto.ProviderUserConfig) map[string]proto.ProviderUserConfig {
	if in == nil {
		return nil
	}
	out := make(map[string]proto.ProviderUserConfig, len(in))
	for k, v := range in {
		v.CustomModels = cloneStrings(v.CustomModels)
		out[k] = v
	}
	return out
}

func cloneStudioArtworks(in []proto.StudioArtwork) []proto.StudioArtwork {
	if in == nil {
		return nil
	}
	out := make([]proto.StudioArtwork, len(in))
	copy(out, in)
	return out
}

func cloneHostInfo(h proto.HostInfo) proto.HostInfo {
	h.Endpoints = cloneStrings(h.Endpoints)
	h.TailscaleEndpoints = cloneStrings(h.TailscaleEndpoints)
	if h.PairedDevices != nil {
		pd := make([]proto.PairedDevice, len(h.PairedDevices))
		copy(pd, h.PairedDevices)
		h.PairedDevices = pd
	}
	return h
}

func cloneSettings(s proto.ExecutionSettings) proto.ExecutionSettings {
	s.DefaultFastMode = cloneBoolPtr(s.DefaultFastMode)
	return s
}

func cloneDeltaPatch(p proto.DeltaPatch) proto.DeltaPatch {
	if p.Session != nil {
		cp := cloneSession(*p.Session)
		p.Session = &cp
	}
	p.Sessions = cloneSessions(p.Sessions)
	p.TextReplace = cloneStrPtr(p.TextReplace)
	p.IsRunning = cloneBoolPtr(p.IsRunning)
	if p.Project != nil {
		cp := cloneProject(*p.Project)
		p.Project = &cp
	}
	if p.Bot != nil {
		cp := cloneBotContact(*p.Bot)
		p.Bot = &cp
	}
	if p.BotConv != nil {
		cp := cloneBotConv(*p.BotConv)
		p.BotConv = &cp
	}
	p.LiveStatusText = cloneStrPtr(p.LiveStatusText)
	p.LiveEmoji = cloneStrPtr(p.LiveEmoji)
	p.LiveAction = cloneStrPtr(p.LiveAction)
	p.LiveEye = cloneStrPtr(p.LiveEye)
	if p.ProcessStep != nil {
		cp := cloneProcessStep(*p.ProcessStep)
		p.ProcessStep = &cp
	}
	if p.Attachment != nil {
		cp := cloneAttachment(*p.Attachment)
		p.Attachment = &cp
	}
	if p.ScheduledTask != nil {
		cp := cloneScheduledTask(*p.ScheduledTask)
		p.ScheduledTask = &cp
	}
	p.ProviderSubscriptions = cloneProviderSubs(p.ProviderSubscriptions)
	p.ModelCatalog = cloneModelCatalog(p.ModelCatalog)
	if p.ConnectedHosts != nil {
		ch := make([]proto.ConnectedHost, len(p.ConnectedHosts))
		copy(ch, p.ConnectedHosts)
		p.ConnectedHosts = ch
	}
	if p.Quota != nil {
		cp := *p.Quota
		p.Quota = &cp
	}
	p.Plugins = clonePlugins(p.Plugins)
	if p.Settings != nil {
		cp := cloneSettings(*p.Settings)
		p.Settings = &cp
	}
	p.ProviderConfigs = cloneProviderConfigs(p.ProviderConfigs)
	if p.HostInfo != nil {
		cp := cloneHostInfo(*p.HostInfo)
		p.HostInfo = &cp
	}
	if p.StudioArtwork != nil {
		cp := *p.StudioArtwork
		p.StudioArtwork = &cp
	}
	p.StudioArtworks = cloneStudioArtworks(p.StudioArtworks)
	return p
}

func CloneProject(p proto.Project) proto.Project {
	return cloneProject(p)
}

func CloneSession(s proto.ChatSession) proto.ChatSession {
	return cloneSession(s)
}

func CloneBotContact(b proto.BotContact) proto.BotContact {
	return cloneBotContact(b)
}

func CloneBotConv(c proto.BotConversation) proto.BotConversation {
	return cloneBotConv(c)
}

func CloneSettings(s proto.ExecutionSettings) proto.ExecutionSettings {
	return cloneSettings(s)
}

func CloneModelCatalog(in []proto.ModelOption) []proto.ModelOption {
	return cloneModelCatalog(in)
}

func CloneProviderSubs(in []proto.ProviderSubscription) []proto.ProviderSubscription {
	return cloneProviderSubs(in)
}

func CloneProviderConfigs(in map[string]proto.ProviderUserConfig) map[string]proto.ProviderUserConfig {
	return cloneProviderConfigs(in)
}

func cloneStringMap(in map[string]string) map[string]string {
	if in == nil {
		return nil
	}
	out := make(map[string]string, len(in))
	for k, v := range in {
		out[k] = v
	}
	return out
}

func cloneStringInt64Map(in map[string]int64) map[string]int64 {
	if in == nil {
		return nil
	}
	out := make(map[string]int64, len(in))
	for k, v := range in {
		out[k] = v
	}
	return out
}

func cloneDiskState(d *DiskState) DiskState {
	out := *d
	out.DeviceTokens = cloneStringMap(d.DeviceTokens)
	out.ApprovalAckCodes = cloneStringMap(d.ApprovalAckCodes)
	out.ApprovalAckExpiresAt = cloneStringInt64Map(d.ApprovalAckExpiresAt)
	if d.PairedDevices != nil {
		pd := make([]proto.PairedDevice, len(d.PairedDevices))
		copy(pd, d.PairedDevices)
		out.PairedDevices = pd
	}
	out.Projects = cloneProjects(d.Projects)
	out.Sessions = cloneSessions(d.Sessions)
	out.Bots = cloneBotContacts(d.Bots)
	out.BotConversations = cloneBotConvs(d.BotConversations)
	out.ScheduledTasks = cloneScheduledTasks(d.ScheduledTasks)
	out.ProviderSubscriptions = cloneProviderSubs(d.ProviderSubscriptions)
	out.ModelCatalog = cloneModelCatalog(d.ModelCatalog)
	if d.ConnectedHosts != nil {
		ch := make([]proto.ConnectedHost, len(d.ConnectedHosts))
		copy(ch, d.ConnectedHosts)
		out.ConnectedHosts = ch
	}
	out.Settings = cloneSettings(d.Settings)
	out.Plugins = clonePlugins(d.Plugins)
	out.ProviderConfigs = cloneProviderConfigs(d.ProviderConfigs)
	out.StudioArtworks = cloneStudioArtworks(d.StudioArtworks)
	if d.ProviderUsageDaily != nil {
		pu := make([]proto.ProviderUsageBucket, len(d.ProviderUsageDaily))
		copy(pu, d.ProviderUsageDaily)
		out.ProviderUsageDaily = pu
	}
	return out
}

func isEmptyDeltaPatch(p proto.DeltaPatch) bool {
	return p.Session == nil &&
		p.Sessions == nil &&
		p.DeletedSessionID == "" &&
		p.SessionID == "" &&
		p.MessageID == "" &&
		p.TextAppend == "" &&
		p.TextReplace == nil &&
		p.IsRunning == nil &&
		p.Project == nil &&
		p.DeletedProjectID == "" &&
		p.Bot == nil &&
		p.DeletedBotID == "" &&
		p.BotConv == nil &&
		p.DeletedBotConvID == "" &&
		p.BotConvID == "" &&
		p.TopicID == "" &&
		p.SideChatID == "" &&
		p.BubbleID == "" &&
		p.ActivityLabel == "" &&
		p.LiveStatusText == nil &&
		p.LiveEmoji == nil &&
		p.LiveAction == nil &&
		p.LiveEye == nil &&
		p.ProcessStep == nil &&
		p.Attachment == nil &&
		p.ScheduledTask == nil &&
		p.DeletedTaskID == "" &&
		p.ProviderSubscriptions == nil &&
		p.ModelCatalog == nil &&
		p.ConnectedHosts == nil &&
		p.Quota == nil &&
		p.Plugins == nil &&
		p.Settings == nil &&
		p.ProviderConfigs == nil &&
		p.HostInfo == nil &&
		p.StudioArtwork == nil &&
		p.StudioArtworks == nil &&
		p.DeletedArtworkID == ""
}
