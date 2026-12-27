package server

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"strings"

	"milo.nexusai/daemon/internal/orchestrator"
	"milo.nexusai/daemon/internal/store"
)

type orchTransportCtxKey struct{}

func (s *Server) registerOrchestratorRoutes(mux *http.ServeMux) {
	mux.HandleFunc("/v1/orchestrator/models", s.handleOrchestratorModels)
	mux.HandleFunc("/v1/orchestrator/delegate", s.handleOrchestratorDelegate)
	mux.HandleFunc("/v1/orchestrator/delegate/batch", s.handleOrchestratorDelegateBatch)
	mux.HandleFunc("/v1/orchestrator/subagent", s.handleOrchestratorSubagentStatus)
	mux.HandleFunc("/v1/orchestrator/subagent/wait", s.handleOrchestratorSubagentWait)
	mux.HandleFunc("/v1/orchestrator/subagent/cancel", s.handleOrchestratorSubagentCancel)
	mux.HandleFunc("/v1/orchestrator/subagent/send", s.handleOrchestratorSubagentSend)
	mux.HandleFunc("/v1/orchestrator/subagent/diff", s.handleOrchestratorSubagentDiff)
	mux.HandleFunc("/v1/orchestrator/debate", s.handleOrchestratorDebate)
	mux.HandleFunc("/v1/orchestrator/dag", s.handleOrchestratorDAG)
	mux.HandleFunc("/v1/orchestrator/blackboard", s.handleOrchestratorBlackboard)
	mux.HandleFunc("/v1/orchestrator/claim", s.handleOrchestratorClaim)
	mux.HandleFunc("/v1/orchestrator/profiles", s.handleOrchestratorProfiles)
	mux.HandleFunc("/v1/orchestrator/hosts", s.handleOrchestratorHosts)
	mux.HandleFunc("/v1/orchestrator/bot/tools", s.handleOrchestratorBotTools)
	mux.HandleFunc("/v1/orchestrator/bot/tools/call", s.handleOrchestratorBotToolCall)
	mux.HandleFunc("/v1/orchestrator/chat/send-attachment", s.handleOrchestratorChatSendAttachment)
	mux.HandleFunc("/v1/orchestrator/chat/generate-image", s.handleOrchestratorChatGenerateImage)
}

// OrchestratorUDSHandler returns an HTTP handler exclusively for the local 0600 Unix Domain Socket bus.
// Even on the owner-only UDS socket, every request must still present a valid local_auth_token and zero browser Origin headers.
func (s *Server) OrchestratorUDSHandler() http.Handler {
	mux := http.NewServeMux()
	s.registerOrchestratorRoutes(mux)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		ctx := context.WithValue(r.Context(), orchTransportCtxKey{}, true)
		mux.ServeHTTP(w, r.WithContext(ctx))
	})
}

func (s *Server) requireOrchestratorLoopbackAuth(w http.ResponseWriter, r *http.Request) bool {
	if isUDS, _ := r.Context().Value(orchTransportCtxKey{}).(bool); isUDS {
		if isCrossSiteBrowserRequest(r) || hasForwardingHeaders(r) || !s.Store.VerifyLocalAuthToken(extractBearerToken(r)) {
			writeJSON(w, http.StatusUnauthorized, map[string]any{
				"ok":    false,
				"error": "unauthorized: valid local_auth_token required",
			})
			return false
		}
		return true
	}
	if !s.isAuthorizedLoopbackRequest(r) {
		writeJSON(w, http.StatusUnauthorized, map[string]any{
			"ok":    false,
			"error": "unauthorized: valid loopback local_auth_token required",
		})
		return false
	}
	return true
}

func (s *Server) handleOrchestratorModels(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
		return
	}
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     true,
		"models": s.Engine.ListOrchestratorModels(),
	})
}

func (s *Server) handleOrchestratorDelegate(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
		return
	}
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	var req orchestrator.DelegateSubagentRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 2*1024*1024)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid request body: " + err.Error()})
		return
	}
	res, err := s.Engine.DelegateSubagent(r.Context(), req)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":       true,
		"subagent": res,
	})
}

func (s *Server) handleOrchestratorDelegateBatch(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
		return
	}
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	var req orchestrator.DelegateSubagentsBatchRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4*1024*1024)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid request body: " + err.Error()})
		return
	}
	results, err := s.Engine.DelegateSubagentsBatch(r.Context(), req)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":        true,
		"subagents": results,
	})
}

func (s *Server) handleOrchestratorSubagentStatus(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
		return
	}
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	parentID := strings.TrimSpace(r.URL.Query().Get("parentSessionId"))
	subID := strings.TrimSpace(r.URL.Query().Get("id"))
	res, err := s.Engine.GetDelegatedSubagentStatus(parentID, subID)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":       true,
		"subagent": res,
	})
}

func (s *Server) handleOrchestratorSubagentWait(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
		return
	}
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	var req struct {
		ParentSessionID string `json:"parentSessionId"`
		SubagentID      string `json:"subagentId"`
		TimeoutSec      int    `json:"timeoutSec,omitempty"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 256*1024)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid request body: " + err.Error()})
		return
	}
	res, err := s.Engine.WaitDelegatedSubagent(r.Context(), req.ParentSessionID, req.SubagentID, req.TimeoutSec)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":       true,
		"subagent": res,
	})
}

func (s *Server) handleOrchestratorSubagentCancel(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
		return
	}
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	var req struct {
		ParentSessionID string `json:"parentSessionId"`
		SubagentID      string `json:"subagentId"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 256*1024)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid request body: " + err.Error()})
		return
	}
	res, err := s.Engine.CancelDelegatedSubagent(req.ParentSessionID, req.SubagentID)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":       true,
		"subagent": res,
	})
}

func (s *Server) handleOrchestratorSubagentSend(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
		return
	}
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	var req orchestrator.SendToSubagentRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 2*1024*1024)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid request body: " + err.Error()})
		return
	}
	res, err := s.Engine.SendToSubagent(r.Context(), req)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":       true,
		"subagent": res,
	})
}

func (s *Server) handleOrchestratorSubagentDiff(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
		return
	}
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	parentID := strings.TrimSpace(r.URL.Query().Get("parentSessionId"))
	subID := strings.TrimSpace(r.URL.Query().Get("id"))
	rep, err := s.Engine.InspectSubagentDiff(parentID, subID)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":   true,
		"diff": rep,
	})
}

func (s *Server) handleOrchestratorDebate(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
		return
	}
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	var req orchestrator.DebateRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 2*1024*1024)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid request body: " + err.Error()})
		return
	}
	res, err := s.Engine.RunDebate(r.Context(), req)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     true,
		"debate": res,
	})
}

func (s *Server) handleOrchestratorDAG(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
		return
	}
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	var req orchestrator.DAGRequest
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4*1024*1024)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid request body: " + err.Error()})
		return
	}
	res, err := s.Engine.RunDAG(r.Context(), req)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":  true,
		"dag": res,
	})
}

func (s *Server) handleOrchestratorBlackboard(w http.ResponseWriter, r *http.Request) {
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	switch r.Method {
	case http.MethodGet:
		parentID := strings.TrimSpace(r.URL.Query().Get("parentSessionId"))
		key := strings.TrimSpace(r.URL.Query().Get("key"))
		if key != "" {
			entry, ok := s.Engine.BlackboardGet(parentID, key)
			writeJSON(w, http.StatusOK, map[string]any{
				"ok":    true,
				"found": ok,
				"entry": entry,
			})
			return
		}
		entries, claims := s.Engine.BlackboardList(parentID)
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":      true,
			"entries": entries,
			"claims":  claims,
		})
	case http.MethodPost:
		var req struct {
			ParentSessionID string `json:"parentSessionId"`
			Author          string `json:"author"`
			Key             string `json:"key"`
			Value           string `json:"value"`
		}
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 512*1024)).Decode(&req); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid request body: " + err.Error()})
			return
		}
		entry, err := s.Engine.BlackboardPut(req.ParentSessionID, req.Author, req.Key, req.Value)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":    true,
			"entry": entry,
		})
	default:
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
	}
}

func (s *Server) handleOrchestratorClaim(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
		return
	}
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	var req struct {
		Action          string `json:"action"` // claim (default) | release
		ParentSessionID string `json:"parentSessionId"`
		OwnerID         string `json:"ownerId"`
		OwnerLabel      string `json:"ownerLabel,omitempty"`
		Path            string `json:"path"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 128*1024)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid request body: " + err.Error()})
		return
	}
	if strings.EqualFold(strings.TrimSpace(req.Action), "release") {
		n := s.Engine.ReleaseFile(req.ParentSessionID, req.OwnerID, req.Path)
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":       true,
			"released": n,
		})
		return
	}
	cl, conflict, acquired, err := s.Engine.ClaimFile(req.ParentSessionID, req.OwnerID, req.OwnerLabel, req.Path)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":       true,
		"acquired": acquired,
		"claim":    cl,
		"conflict": conflict,
	})
}

func (s *Server) handleOrchestratorProfiles(w http.ResponseWriter, r *http.Request) {
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	switch r.Method {
	case http.MethodGet:
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":       true,
			"profiles": s.Engine.ListProfiles(),
		})
	case http.MethodPost:
		var body struct {
			orchestrator.OrchestratorProfile
			ParentSessionID string `json:"parentSessionId"`
			SessionID       string `json:"sessionId"`
		}
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 256*1024)).Decode(&body); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid request body: " + err.Error()})
			return
		}
		sid := strings.TrimSpace(body.ParentSessionID)
		if sid == "" {
			sid = strings.TrimSpace(body.SessionID)
		}
		if sid == "" {
			sid = strings.TrimSpace(r.URL.Query().Get("parentSessionId"))
		}
		if sid == "" {
			sid = strings.TrimSpace(r.URL.Query().Get("sessionId"))
		}
		if sid != "" && s.isReadOnlyOrPlanSession(sid) {
			writeJSON(w, http.StatusForbidden, map[string]any{"ok": false, "error": "READ_ONLY or PlanMode session cannot mutate orchestrator profiles"})
			return
		}
		saved, err := s.Engine.UpsertProfile(body.OrchestratorProfile)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":      true,
			"profile": saved,
		})
	case http.MethodDelete:
		sid := strings.TrimSpace(r.URL.Query().Get("parentSessionId"))
		if sid == "" {
			sid = strings.TrimSpace(r.URL.Query().Get("sessionId"))
		}
		if sid != "" && s.isReadOnlyOrPlanSession(sid) {
			writeJSON(w, http.StatusForbidden, map[string]any{"ok": false, "error": "READ_ONLY or PlanMode session cannot mutate orchestrator profiles"})
			return
		}
		name := strings.TrimSpace(r.URL.Query().Get("name"))
		removed := s.Engine.DeleteProfile(name)
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":      true,
			"removed": removed,
		})
	default:
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
	}
}

func (s *Server) isReadOnlyOrPlanSession(sessionID string) bool {
	blocked := false
	s.Store.Read(func(d *store.DiskState) {
		for _, sess := range d.Sessions {
			if sess.ID == sessionID {
				if sess.PlanMode || strings.EqualFold(strings.TrimSpace(sess.Permission), "READ_ONLY") {
					blocked = true
				}
				return
			}
		}
	})
	return blocked
}

func (s *Server) handleOrchestratorHosts(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
		return
	}
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":    true,
		"hosts": s.Engine.ListOrchestratorHosts(),
	})
}

func (s *Server) handleOrchestratorBotTools(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
		return
	}
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	botID := strings.TrimSpace(r.URL.Query().Get("botId"))
	convID := strings.TrimSpace(r.URL.Query().Get("convId"))
	workdir := strings.TrimSpace(r.URL.Query().Get("workdir"))
	perm := strings.TrimSpace(r.URL.Query().Get("perm"))
	bubbleID := strings.TrimSpace(r.URL.Query().Get("bubbleId"))
	depth := 0
	if rawD := strings.TrimSpace(r.URL.Query().Get("depth")); rawD != "" {
		_, _ = fmt.Sscanf(rawD, "%d", &depth)
	}
	var allowedTools []string
	if rawAllowed := strings.TrimSpace(r.URL.Query().Get("allowedTools")); rawAllowed != "" {
		for _, item := range strings.Split(rawAllowed, ",") {
			if clean := strings.TrimSpace(item); clean != "" {
				allowedTools = append(allowedTools, clean)
			}
		}
	}
	tctx, err := s.Engine.ResolveBotToolContextWithAllowed(botID, convID, workdir, perm, bubbleID, depth, allowedTools)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	specs, _ := s.Engine.BuildBotToolSpecs(tctx)
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":    true,
		"tools": specs,
	})
}

func (s *Server) handleOrchestratorBotToolCall(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
		return
	}
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	var req struct {
		BotID        string          `json:"botId"`
		ConvID       string          `json:"convId"`
		Workdir      string          `json:"workdir"`
		Perm         string          `json:"perm"`
		BubbleID     string          `json:"bubbleId"`
		Depth        int             `json:"depth"`
		AllowedTools []string        `json:"allowedTools,omitempty"`
		Name         string          `json:"name"`
		Arguments    json.RawMessage `json:"arguments"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4*1024*1024)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid request body: " + err.Error()})
		return
	}
	tctx, err := s.Engine.ResolveBotToolContextWithAllowed(req.BotID, req.ConvID, req.Workdir, req.Perm, req.BubbleID, req.Depth, req.AllowedTools)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	rawArgs := strings.TrimSpace(string(req.Arguments))
	if rawArgs == "" || rawArgs == "null" {
		rawArgs = "{}"
	}
	out, step, handled := s.Engine.ExecuteBotTool(r.Context(), tctx, req.Name, rawArgs)
	if !handled {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "unknown bot tool: " + req.Name})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":        !step.IsWarning,
		"output":    out,
		"isWarning": step.IsWarning,
		"step":      step,
	})
}

func (s *Server) handleOrchestratorChatSendAttachment(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
		return
	}
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	var req struct {
		SessionID   string `json:"sessionId"`
		MessageID   string `json:"messageId"`
		Workdir     string `json:"workdir"`
		Path        string `json:"path"`
		DisplayName string `json:"displayName"`
		Kind        string `json:"kind"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1*1024*1024)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid request body: " + err.Error()})
		return
	}
	att, err := s.Engine.PublishAndAttachToChat(req.SessionID, req.MessageID, req.Workdir, req.Path, req.DisplayName, req.Kind)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	dl := ""
	if att.RemotePath != nil {
		dl = *att.RemotePath
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":           true,
		"attachment":   att,
		"downloadPath": dl,
		"message":      fmt.Sprintf("已发送附件 %s (%s, %d bytes) 给用户", att.Name, att.Kind, att.SizeBytes),
	})
}

func (s *Server) handleOrchestratorChatGenerateImage(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "error": "method not allowed"})
		return
	}
	if !s.requireOrchestratorLoopbackAuth(w, r) {
		return
	}
	var req struct {
		SessionID string `json:"sessionId"`
		MessageID string `json:"messageId"`
		Prompt    string `json:"prompt"`
		Style     string `json:"style"`
		Ratio     string `json:"ratio"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1*1024*1024)).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid request body: " + err.Error()})
		return
	}
	if strings.TrimSpace(req.Style) == "" {
		req.Style = "clean minimalist studio"
	}
	if strings.TrimSpace(req.Ratio) == "" {
		req.Ratio = "1:1"
	}
	resMap, _, err := s.Engine.GenerateAndAttachChatImage(r.Context(), req.SessionID, req.MessageID, req.Prompt, req.Style, req.Ratio)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, resMap)
}
