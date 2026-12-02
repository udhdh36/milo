package server

import (
	"encoding/json"
	"testing"

	"milo.nexusai/daemon/internal/proto"
)

func TestSessionMarkReadClearsFailedChildUnreadAndPreservesStatus(t *testing.T) {
	srv, _ := setupTestServer(t)

	parentID := "sess_failed_parent"
	failedChildID := "sa_failed_child"
	reviewChildID := "sa_review_child"

	upsertSession(t, srv, proto.ChatSession{
		ID:                  parentID,
		Title:               "父会话",
		GroupLabel:          "今天",
		UpdatedAt:           "已中断",
		SubagentStatus:      "COMPLETED",
		HasUnreadCompletion: false,
		MessageSeq:          2,
	})
	upsertSession(t, srv, proto.ChatSession{
		ID:                  failedChildID,
		Title:               "失败子代理",
		GroupLabel:          "今天",
		UpdatedAt:           "出错",
		ParentSessionID:     &parentID,
		SubagentStatus:      "FAILED",
		HasUnreadCompletion: true,
		MessageSeq:          2,
	})
	upsertSession(t, srv, proto.ChatSession{
		ID:                  reviewChildID,
		Title:               "待审子代理",
		GroupLabel:          "今天",
		UpdatedAt:           "刚刚",
		ParentSessionID:     &parentID,
		SubagentStatus:      "NEEDS_REVIEW",
		HasUnreadCompletion: true,
		MessageSeq:          2,
	})

	staleFailedCopy := sessionByID(srv, failedChildID)

	markParams, _ := json.Marshal(map[string]string{"sessionId": parentID})
	res := srv.executeSyncRPC(proto.RpcEnvelope{ID: "mr1", Method: "session.markRead", Params: markParams})
	if res.Error != "" {
		t.Fatalf("session.markRead failed: %s", res.Error)
	}

	gotFailed := sessionByID(srv, failedChildID)
	if gotFailed.HasUnreadCompletion {
		t.Fatalf("expected FAILED child hasUnreadCompletion=false after viewing parent")
	}
	if gotFailed.SubagentStatus != "FAILED" {
		t.Fatalf("expected FAILED child to keep SubagentStatus=FAILED, got %q", gotFailed.SubagentStatus)
	}
	if gotFailed.MessageSeq <= staleFailedCopy.MessageSeq {
		t.Fatalf("expected MessageSeq to advance on markRead: got %d <= %d", gotFailed.MessageSeq, staleFailedCopy.MessageSeq)
	}

	// NEEDS_REVIEW child stays pending until opened directly.
	gotReview := sessionByID(srv, reviewChildID)
	if gotReview.SubagentStatus != "NEEDS_REVIEW" || !gotReview.HasUnreadCompletion {
		t.Fatalf("expected NEEDS_REVIEW child untouched when only parent is viewed, got status=%q unread=%v", gotReview.SubagentStatus, gotReview.HasUnreadCompletion)
	}

	// A stale session.upsert copy from another device must not resurrect HasUnreadCompletion=true.
	staleFailedCopy.Title = "重命名后的失败子代理"
	upsertSession(t, srv, staleFailedCopy)
	afterStale := sessionByID(srv, failedChildID)
	if afterStale.HasUnreadCompletion {
		t.Fatalf("stale session.upsert resurrected hasUnreadCompletion=true on FAILED child")
	}
	if afterStale.Title != "重命名后的失败子代理" {
		t.Fatalf("expected metadata update to apply, got title=%q", afterStale.Title)
	}
}

func TestSessionUpsertArchivePersistsClearsUnreadAndPreservesDiffFiles(t *testing.T) {
	srv, _ := setupTestServer(t)

	sessID := "sess_archive_sync"
	secName := "自定义分组"
	upsertSession(t, srv, proto.ChatSession{
		ID:                  sessID,
		Title:               "归档同步测试",
		GroupLabel:          "今天",
		UpdatedAt:           "刚刚",
		IsPinned:            true,
		HasUnreadCompletion: true,
		SubagentStatus:      "FAILED",
		SectionName:         &secName,
		MessageSeq:          3,
		DiffFiles: []proto.ProjectDiffFile{
			{Path: "README.md", Additions: 2, Deletions: 1, Hunk: "+hello"},
		},
	})

	// Simulate mobile archiving the session (mobile wire payload omits DiffFiles).
	archived := sessionByID(srv, sessID)
	archived.IsArchived = true
	archived.DiffFiles = nil
	upsertSession(t, srv, archived)

	got := sessionByID(srv, sessID)
	if !got.IsArchived {
		t.Fatalf("expected session IsArchived=true after session.upsert")
	}
	if got.HasUnreadCompletion {
		t.Fatalf("expected archived session to clear HasUnreadCompletion")
	}
	if got.IsPinned {
		t.Fatalf("expected archived session to clear IsPinned")
	}
	if len(got.DiffFiles) != 1 || got.DiffFiles[0].Path != "README.md" {
		t.Fatalf("expected daemon DiffFiles preserved across mobile upsert, got %+v", got.DiffFiles)
	}
	if got.SectionName == nil || *got.SectionName != secName {
		t.Fatalf("expected SectionName preserved, got %v", got.SectionName)
	}
}
