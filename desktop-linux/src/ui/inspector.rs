use crate::i18n::{is_english, localize_dynamic, t};
use crate::icons::{icon_widget, ring_gauge_widget, MiloIcon};
use crate::models::*;
use crate::ui::{clear_box, make_scrolled_list, AppController};
use gtk4::glib;
use gtk4::pango;
use gtk4::prelude::*;
use gtk4::{Box as GtkBox, Button, Entry, Label, Orientation};
use serde_json::json;
use std::rc::Rc;

pub struct RightInspectorView {
    pub root: GtkBox,
    header_slot: GtkBox,
    body_slot: GtkBox,
}

impl RightInspectorView {
    pub fn new(ctrl: &Rc<AppController>) -> Rc<Self> {
        let root = GtkBox::new(Orientation::Vertical, 0);
        root.add_css_class("milo-inspector");
        root.set_width_request(360);
        root.set_vexpand(true);

        let header_slot = GtkBox::new(Orientation::Horizontal, 0);
        root.append(&header_slot);

        let body_slot = GtkBox::new(Orientation::Vertical, 12);
        body_slot.set_margin_top(14);
        body_slot.set_margin_bottom(18);
        body_slot.set_margin_start(14);
        body_slot.set_margin_end(14);
        root.append(&make_scrolled_list(&body_slot));

        let view = Rc::new(Self {
            root,
            header_slot,
            body_slot,
        });
        view.refresh(ctrl);
        view
    }

    pub fn refresh(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        clear_box(&self.header_slot);
        clear_box(&self.body_slot);

        let (tab, sess_opt, proj_opt, subagents, git_opt, scripts, pal) = {
            let st = ctrl.state.borrow();
            let s = st.active_session().cloned();
            let p = s
                .as_ref()
                .and_then(|x| x.project_id.as_deref())
                .and_then(|pid| st.project_by_id(pid).cloned());
            let subs: Vec<ChatSession> = s
                .as_ref()
                .map(|x| {
                    st.subagents_for_parent(&x.id)
                        .into_iter()
                        .cloned()
                        .collect()
                })
                .unwrap_or_default();
            let g = p.as_ref().and_then(|x| st.git_statuses.get(&x.id).cloned());
            let sc = p
                .as_ref()
                .and_then(|x| st.workspace_scripts.get(&x.id).cloned())
                .unwrap_or_default();
            (st.inspector_tab, s, p, subs, g, sc, ctrl.palette())
        };

        // Header tabs
        let bar = GtkBox::new(Orientation::Horizontal, 4);
        bar.add_css_class("milo-inspector-header");
        bar.set_hexpand(true);

        for (tab_item, label) in [
            (InspectorTab::Diff, t("变更与终端", "Changes & Terminal").to_string()),
            (
                InspectorTab::Agents,
                format!("{} ({})", t("子代理", "Subagents"), subagents.len()),
            ),
            (InspectorTab::Info, t("上下文", "Context").to_string()),
        ] {
            let b = Button::with_label(&label);
            b.add_css_class("milo-chip-btn");
            if tab == tab_item {
                b.add_css_class("active");
            }
            let c = ctrl.clone();
            b.connect_clicked(move |_| {
                c.state.borrow_mut().inspector_tab = tab_item;
                c.refresh_inspector();
            });
            bar.append(&b);
        }

        let sp = GtkBox::new(Orientation::Horizontal, 0);
        sp.set_hexpand(true);
        bar.append(&sp);

        let close_btn = Button::new();
        close_btn.add_css_class("milo-icon-btn");
        close_btn.set_child(Some(&icon_widget(MiloIcon::Close, 14, None, 2.0)));
        let c_cl = ctrl.clone();
        close_btn.connect_clicked(move |_| c_cl.toggle_inspector());
        bar.append(&close_btn);
        self.header_slot.append(&bar);

        match tab {
            InspectorTab::Diff => {
                self.render_diff_and_terminal(ctrl, sess_opt.as_ref(), proj_opt.as_ref(), git_opt.as_ref(), &scripts);
            }
            InspectorTab::Agents => {
                self.render_subagents(ctrl, &subagents);
            }
            InspectorTab::Info => {
                self.render_context_info(ctrl, sess_opt.as_ref(), proj_opt.as_ref(), &pal);
            }
        }
    }

    fn render_diff_and_terminal(
        &self,
        ctrl: &Rc<AppController>,
        sess_opt: Option<&ChatSession>,
        proj_opt: Option<&Project>,
        git_opt: Option<&GitStatusSummary>,
        scripts: &[WorkspaceScript],
    ) {
        if let Some(proj) = proj_opt {
            // Git Card
            let git_card = GtkBox::new(Orientation::Vertical, 8);
            git_card.add_css_class("milo-card-flat");

            let top = GtkBox::new(Orientation::Horizontal, 6);
            let br_name = git_opt
                .map(|g| g.branch.as_str())
                .filter(|s| !s.is_empty())
                .unwrap_or(&proj.branch);
            let title_lbl = Label::new(Some(&format!(
                "Git · {}",
                if br_name.is_empty() {
                    t("未初始化", "Uninitialized")
                } else {
                    br_name
                }
            )));
            title_lbl.add_css_class("milo-title");
            title_lbl.set_xalign(0.0);
            title_lbl.set_hexpand(true);
            top.append(&title_lbl);

            let ref_btn = Button::new();
            ref_btn.add_css_class("milo-icon-btn");
            ref_btn.set_tooltip_text(Some(t("刷新 Git 与 Diff", "Refresh Git & Diff")));
            ref_btn.set_child(Some(&icon_widget(MiloIcon::Refresh, 14, None, 1.9)));
            let c_r = ctrl.clone();
            let pid_r = proj.id.clone();
            ref_btn.connect_clicked(move |_| {
                c_r.daemon
                    .fire_rpc("project.diffRefresh", json!({ "projectId": pid_r }));
                c_r.refresh_project_git_and_scripts(&pid_r);
            });
            top.append(&ref_btn);
            git_card.append(&top);

            if let Some(g) = git_opt {
                let st_text = if is_english() {
                    format!(
                        "{} changed · ↑{} / ↓{} · Worktrees {}",
                        g.dirty_count, g.ahead, g.behind, g.active_worktrees
                    )
                } else {
                    format!(
                        "改动 {} 个 · 领先 {} / 落后 {} · Worktree {}",
                        g.dirty_count, g.ahead, g.behind, g.active_worktrees
                    )
                };
                let st_lbl = Label::new(Some(&st_text));
                st_lbl.add_css_class("milo-muted");
                st_lbl.set_xalign(0.0);
                git_card.append(&st_lbl);
            }

            // Branch checkout input
            let br_row = GtkBox::new(Orientation::Horizontal, 6);
            let br_e = Entry::new();
            br_e.add_css_class("milo-entry");
            br_e.set_placeholder_text(Some(t(
                "切换或新建分支名…",
                "Switch or create branch…",
            )));
            br_e.set_hexpand(true);
            let br_btn = Button::with_label(t("切换", "Checkout"));
            br_btn.add_css_class("milo-chip-btn");
            let c_br = ctrl.clone();
            let pid_br = proj.id.clone();
            let existing_branches: Vec<String> =
                git_opt.map(|g| g.branches.clone()).unwrap_or_default();
            let br_e_c = br_e.clone();
            br_btn.connect_clicked(move |_| {
                let target = br_e_c.text().trim().to_string();
                if target.is_empty() {
                    return;
                }
                let create = !existing_branches.contains(&target);
                let c2 = c_br.clone();
                let pid2 = pid_br.clone();
                let rx = c_br.daemon.call_rpc_future(
                    "git.checkout",
                    json!({ "projectId": pid_br, "branch": target, "create": create }),
                    10,
                );
                glib::MainContext::default().spawn_local(async move {
                    match rx.await {
                        Ok(Ok(_)) => {
                            c2.show_toast(t("分支切换成功", "Branch switched"));
                            c2.refresh_project_git_and_scripts(&pid2);
                        }
                        Ok(Err(e)) => {
                            c2.show_toast(&format!("{}{e}", t("切换失败：", "Checkout failed: ")))
                        }
                        Err(_) => {}
                    }
                });
            });
            br_row.append(&br_e);
            br_row.append(&br_btn);
            git_card.append(&br_row);

            // Commit & Push
            let cm_e = Entry::new();
            cm_e.add_css_class("milo-entry");
            cm_e.set_placeholder_text(Some(t("Commit 提交说明…", "Commit message…")));
            git_card.append(&cm_e);

            let cm_row = GtkBox::new(Orientation::Horizontal, 6);
            let commit_btn = Button::with_label("Commit");
            commit_btn.add_css_class("milo-pill-btn");
            commit_btn.set_hexpand(true);
            let c_cm = ctrl.clone();
            let pid_cm = proj.id.clone();
            let cme1 = cm_e.clone();
            commit_btn.connect_clicked(move |_| {
                let msg = cme1.text().trim().to_string();
                if msg.is_empty() {
                    c_cm.show_toast(t("请先填写 Commit 说明", "Please enter a commit message"));
                    return;
                }
                let c2 = c_cm.clone();
                let pid2 = pid_cm.clone();
                let cme_clr = cme1.clone();
                let rx = c_cm.daemon.call_rpc_future(
                    "git.commit",
                    json!({ "projectId": pid_cm, "message": msg, "push": false }),
                    20,
                );
                glib::MainContext::default().spawn_local(async move {
                    match rx.await {
                        Ok(Ok(_)) => {
                            cme_clr.set_text("");
                            c2.show_toast(t("Commit 提交成功", "Committed changes"));
                            c2.refresh_project_git_and_scripts(&pid2);
                        }
                        Ok(Err(e)) => {
                            c2.show_toast(&format!("{}{e}", t("提交失败：", "Commit failed: ")))
                        }
                        Err(_) => {}
                    }
                });
            });

            let push_btn = Button::with_label("Commit & Push");
            push_btn.add_css_class("milo-primary-btn");
            push_btn.set_hexpand(true);
            let c_pu = ctrl.clone();
            let pid_pu = proj.id.clone();
            let cme2 = cm_e.clone();
            push_btn.connect_clicked(move |_| {
                let msg = cme2.text().trim().to_string();
                if msg.is_empty() {
                    c_pu.show_toast(t(
                        "请填写 Commit 说明后再提交并推送",
                        "Enter a commit message before committing and pushing",
                    ));
                    return;
                }
                let c2 = c_pu.clone();
                let pid2 = pid_pu.clone();
                let cme_clr = cme2.clone();
                let rx = c_pu.daemon.call_rpc_future(
                    "git.commit",
                    json!({ "projectId": pid_pu, "message": msg, "push": true }),
                    25,
                );
                glib::MainContext::default().spawn_local(async move {
                    match rx.await {
                        Ok(Ok(_)) => {
                            cme_clr.set_text("");
                            c2.show_toast(t("已提交并推送远程", "Committed and pushed"));
                            c2.refresh_project_git_and_scripts(&pid2);
                        }
                        Ok(Err(e)) => {
                            c2.show_toast(&format!("{}{e}", t("推送失败：", "Push failed: ")))
                        }
                        Err(_) => {}
                    }
                });
            });
            cm_row.append(&commit_btn);
            cm_row.append(&push_btn);
            git_card.append(&cm_row);
            self.body_slot.append(&git_card);

            // Workspace Scripts
            if !scripts.is_empty() {
                let sc_card = GtkBox::new(Orientation::Vertical, 6);
                sc_card.add_css_class("milo-card-flat");
                let st = Label::new(Some(t("工作区脚本", "Workspace Scripts")));
                st.add_css_class("milo-title");
                st.set_xalign(0.0);
                sc_card.append(&st);
                for sc in scripts {
                    let row = GtkBox::new(Orientation::Horizontal, 6);
                    let nl = Label::new(Some(&sc.name));
                    nl.set_xalign(0.0);
                    nl.set_hexpand(true);
                    row.append(&nl);
                    let btn = Button::with_label(if sc.is_running {
                        t("停止", "Stop")
                    } else {
                        t("运行", "Run")
                    });
                    btn.add_css_class("milo-chip-btn");
                    let c_sc = ctrl.clone();
                    let pid_sc = proj.id.clone();
                    let sc_id = sc.id.clone();
                    let sc_cmd = sc.command.clone();
                    let running = sc.is_running;
                    btn.connect_clicked(move |_| {
                        if running {
                            c_sc.daemon.fire_rpc(
                                "workspace.scripts.stop",
                                json!({ "projectId": pid_sc, "scriptId": sc_id }),
                            );
                        } else {
                            c_sc.daemon.fire_rpc(
                                "workspace.scripts.start",
                                json!({ "projectId": pid_sc, "scriptId": sc_id, "command": sc_cmd }),
                            );
                        }
                        c_sc.refresh_project_git_and_scripts(&pid_sc);
                    });
                    row.append(&btn);
                    sc_card.append(&row);
                }
                self.body_slot.append(&sc_card);
            }

            // Diff Files
            if !proj.diff_files.is_empty() {
                let d_lbl = Label::new(Some(&format!(
                    "{} ({})",
                    t("变更文件", "Changed Files"),
                    proj.diff_files.len()
                )));
                d_lbl.add_css_class("milo-title");
                d_lbl.set_xalign(0.0);
                self.body_slot.append(&d_lbl);
                for f in &proj.diff_files {
                    let fc = GtkBox::new(Orientation::Vertical, 4);
                    fc.add_css_class("milo-card-flat");
                    let top = GtkBox::new(Orientation::Horizontal, 6);
                    let pl = Label::new(Some(&f.path));
                    pl.add_css_class("milo-mono");
                    pl.set_xalign(0.0);
                    pl.set_hexpand(true);
                    pl.set_ellipsize(pango::EllipsizeMode::Middle);
                    let a = Label::new(Some(&format!("+{}", f.additions)));
                    a.add_css_class("milo-diff-add");
                    let d = Label::new(Some(&format!("-{}", f.deletions)));
                    d.add_css_class("milo-diff-del");
                    top.append(&pl);
                    top.append(&a);
                    top.append(&d);
                    fc.append(&top);
                    self.body_slot.append(&fc);
                }
            }
        }

        // Quick Terminal (terminal.exec)
        let term_card = GtkBox::new(Orientation::Vertical, 8);
        term_card.add_css_class("milo-card-flat");
        let tt = Label::new(Some(t("快捷终端", "Quick Terminal")));
        tt.add_css_class("milo-title");
        tt.set_xalign(0.0);
        term_card.append(&tt);

        let cmd_row = GtkBox::new(Orientation::Horizontal, 6);
        let cmd_e = Entry::new();
        cmd_e.add_css_class("milo-entry");
        cmd_e.set_placeholder_text(Some(t(
            "输入 shell 命令（如 git status）",
            "Enter shell command (e.g. git status)",
        )));
        cmd_e.set_hexpand(true);
        let run_btn = Button::with_label(t("执行", "Run"));
        run_btn.add_css_class("milo-primary-btn");
        cmd_row.append(&cmd_e);
        cmd_row.append(&run_btn);
        term_card.append(&cmd_row);

        let term_out = Label::new(Some(""));
        term_out.add_css_class("milo-mono");
        term_out.add_css_class("milo-secondary");
        term_out.set_xalign(0.0);
        term_out.set_wrap(true);
        term_out.set_selectable(true);
        term_card.append(&term_out);

        let c_tm = ctrl.clone();
        let pid_tm = proj_opt.map(|p| p.id.clone());
        let sid_tm = sess_opt.map(|s| s.id.clone());
        let out_tm = term_out.clone();
        let run_fn = Rc::new(move |entry: &Entry| {
            let cmd = entry.text().trim().to_string();
            if cmd.is_empty() {
                return;
            }
            out_tm.set_text(t("执行中…", "Running…"));
            let o_c = out_tm.clone();
            let rx = c_tm.daemon.call_rpc_future(
                "terminal.exec",
                json!({
                    "projectId": pid_tm,
                    "sessionId": sid_tm,
                    "command": cmd,
                }),
                30,
            );
            glib::MainContext::default().spawn_local(async move {
                match rx.await {
                    Ok(Ok(v)) => {
                        let o = v.get("output").and_then(|x| x.as_str()).unwrap_or("");
                        let e = v.get("error").and_then(|x| x.as_str()).unwrap_or("");
                        let code = v.get("exitCode").and_then(|x| x.as_i64()).unwrap_or(0);
                        let ms = v.get("elapsedMs").and_then(|x| x.as_i64()).unwrap_or(0);
                        let body = if !o.is_empty() {
                            o.to_string()
                        } else if !e.is_empty() {
                            e.to_string()
                        } else {
                            format!("Exit {code} ({ms}ms)")
                        };
                        let trimmed: String = body.chars().take(1800).collect();
                        o_c.set_text(&trimmed);
                    }
                    Ok(Err(e)) => o_c.set_text(&format!("{}{e}", t("失败：", "Failed: "))),
                    Err(_) => o_c.set_text(t("请求取消", "Request cancelled")),
                }
            });
        });

        let rf1 = run_fn.clone();
        let ce1 = cmd_e.clone();
        run_btn.connect_clicked(move |_| rf1(&ce1));
        let rf2 = run_fn.clone();
        cmd_e.connect_activate(move |e| rf2(e));

        self.body_slot.append(&term_card);
    }

    fn render_subagents(&self, ctrl: &Rc<AppController>, subagents: &[ChatSession]) {
        if subagents.is_empty() {
            let em = Label::new(Some(t(
                "当前对话尚未派生子代理。开启「多 Agent」后复杂任务将自动拆分并行。",
                "No subagents spawned in this chat yet. Enable Multi-Agent to split complex tasks in parallel.",
            )));
            em.add_css_class("milo-muted");
            em.set_wrap(true);
            em.set_xalign(0.0);
            self.body_slot.append(&em);
            return;
        }
        for sub in subagents {
            let card = GtkBox::new(Orientation::Vertical, 6);
            card.add_css_class("milo-card-flat");
            let top = GtkBox::new(Orientation::Horizontal, 6);
            let title_lbl = Label::new(Some(&localize_dynamic(&sub.title)));
            title_lbl.add_css_class("milo-title");
            title_lbl.set_xalign(0.0);
            title_lbl.set_hexpand(true);
            title_lbl.set_ellipsize(pango::EllipsizeMode::End);
            let st = Label::new(Some(&localize_dynamic(&sub.subagent_status)));
            st.add_css_class(if sub.is_running {
                "milo-badge-accent"
            } else {
                "milo-badge-success"
            });
            top.append(&title_lbl);
            top.append(&st);
            card.append(&top);

            if !sub.worktree_branch.is_empty() {
                let wt = Label::new(Some(&format!("Worktree: {}", sub.worktree_branch)));
                wt.add_css_class("milo-mono");
                wt.add_css_class("milo-muted");
                wt.set_xalign(0.0);
                card.append(&wt);
            }

            let row = GtkBox::new(Orientation::Horizontal, 6);
            let open = Button::with_label(t("查看会话", "Open Chat"));
            open.add_css_class("milo-pill-btn");
            let c1 = ctrl.clone();
            let sid1 = sub.id.clone();
            open.connect_clicked(move |_| c1.select_session(&sid1));
            row.append(&open);

            if !sub.worktree_path.is_empty() {
                let merge = Button::with_label(t("合并改动", "Merge Changes"));
                merge.add_css_class("milo-primary-btn");
                let c2 = ctrl.clone();
                let sid2 = sub.id.clone();
                merge.connect_clicked(move |_| {
                    let c3 = c2.clone();
                    let rx = c2.daemon.call_rpc_future(
                        "session.mergeSubagent",
                        json!({ "sessionId": sid2, "subagentId": sid2 }),
                        15,
                    );
                    glib::MainContext::default().spawn_local(async move {
                        match rx.await {
                            Ok(Ok(_)) => c3.show_toast(t(
                                "子代理 Worktree 改动已合并",
                                "Subagent worktree changes merged",
                            )),
                            Ok(Err(e)) => {
                                c3.show_toast(&format!("{}{e}", t("合并失败：", "Merge failed: ")))
                            }
                            Err(_) => {}
                        }
                    });
                });
                row.append(&merge);
            }
            card.append(&row);
            self.body_slot.append(&card);
        }
    }

    fn render_context_info(
        &self,
        ctrl: &Rc<AppController>,
        sess_opt: Option<&ChatSession>,
        proj_opt: Option<&Project>,
        pal: &crate::theme::MiloPalette,
    ) {
        let Some(sess) = sess_opt else {
            return;
        };
        let (toks, win, frac) = ctrl.state.borrow().context_usage_fraction(sess);
        let card = GtkBox::new(Orientation::Vertical, 10);
        card.add_css_class("milo-card-flat");

        let top = GtkBox::new(Orientation::Horizontal, 12);
        let track = if pal.is_dark {
            (1.0, 1.0, 1.0, 0.14)
        } else {
            (0.0, 0.0, 0.0, 0.12)
        };
        top.append(&ring_gauge_widget(frac, 34, &pal.accent, track));
        let col = GtkBox::new(Orientation::Vertical, 2);
        let t1 = Label::new(Some(&if is_english() {
            format!("{:.1}% Context Used", frac * 100.0)
        } else {
            format!("{:.1}% 上下文占用", frac * 100.0)
        }));
        t1.add_css_class("milo-title");
        t1.set_xalign(0.0);
        let t2 = Label::new(Some(&if is_english() {
            format!("~{toks} / {win} tokens")
        } else {
            format!("约 {toks} / {win} tokens")
        }));
        t2.add_css_class("milo-muted");
        t2.set_xalign(0.0);
        col.append(&t1);
        col.append(&t2);
        top.append(&col);
        card.append(&top);

        let lines = [
            format!(
                "{}{} · {}",
                t("通道：", "Provider: "),
                sess.provider_name,
                sess.model_name
            ),
            format!(
                "{}{}",
                t("思考深度：", "Reasoning Effort: "),
                effort_label(&sess.reasoning_effort)
            ),
            format!(
                "{}{}",
                t("执行权限：", "Permission: "),
                permission_label(&sess.permission).0
            ),
            format!("{}{}", t("消息条数：", "Messages: "), sess.messages.len()),
            format!(
                "{}{}",
                t("绑定项目：", "Project: "),
                proj_opt
                    .map(|p| p.name.as_str())
                    .unwrap_or_else(|| t("无（独立对话）", "None (Standalone)"))
            ),
        ];
        for l in lines {
            let lbl = Label::new(Some(&l));
            lbl.add_css_class("milo-secondary");
            lbl.set_xalign(0.0);
            card.append(&lbl);
        }

        let compact_btn = Button::with_label(t("立即压缩上下文", "Compact Context Now"));
        compact_btn.add_css_class("milo-primary-btn");
        let c = ctrl.clone();
        let sid = sess.id.clone();
        compact_btn.connect_clicked(move |_| {
            c.daemon
                .fire_rpc("chat.compact", json!({ "sessionId": sid }));
            c.show_toast(t("正在压缩上下文…", "Compacting context…"));
        });
        card.append(&compact_btn);
        self.body_slot.append(&card);
    }
}
