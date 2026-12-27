use crate::i18n::{is_english, localize_dynamic, t};
use crate::icons::{icon_widget, ring_gauge_widget, MiloIcon};
use crate::models::*;
use crate::ui::{clear_box, make_scrolled_list, AppController};
use gtk4::glib;
use gtk4::pango;
use gtk4::prelude::*;
use gtk4::{
    Align, Box as GtkBox, Button, Entry, Label, Orientation, Revealer, RevealerTransitionType,
};
use serde_json::json;
use std::cell::RefCell;
use std::rc::Rc;

struct InspectorSessionMeta {
    id: String,
    provider_name: String,
    model_name: String,
    reasoning_effort: String,
    permission: String,
    message_count: usize,
    context_usage: (usize, usize, f64),
}

struct InspectorSubagentMeta {
    id: String,
    title: String,
    subagent_status: String,
    is_running: bool,
    worktree_branch: String,
    worktree_path: String,
}

pub struct RightInspectorView {
    pub root: GtkBox,
    header_slot: GtkBox,
    body_slot: GtkBox,
    branch_draft: Rc<RefCell<String>>,
    commit_draft: Rc<RefCell<String>>,
    terminal_cmd: Rc<RefCell<String>>,
    terminal_out: Rc<RefCell<String>>,
}

impl RightInspectorView {
    pub fn new(ctrl: &Rc<AppController>) -> Rc<Self> {
        let root = GtkBox::new(Orientation::Vertical, 0);
        root.add_css_class("milo-inspector");
        root.set_hexpand(true);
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
            branch_draft: Rc::new(RefCell::new(String::new())),
            commit_draft: Rc::new(RefCell::new(String::new())),
            terminal_cmd: Rc::new(RefCell::new(String::new())),
            terminal_out: Rc::new(RefCell::new(String::new())),
        });
        view.refresh(ctrl);
        view
    }

    pub fn refresh(self: &Rc<Self>, ctrl: &Rc<AppController>) {
        clear_box(&self.header_slot);
        clear_box(&self.body_slot);

        let (tab, sess_opt, proj_opt, subagents, git_opt, scripts, pal) = {
            let st = ctrl.state.borrow();
            let s_ref = st.active_session();
            let s = s_ref.map(|x| InspectorSessionMeta {
                id: x.id.clone(),
                provider_name: x.provider_name.clone(),
                model_name: x.model_name.clone(),
                reasoning_effort: x.reasoning_effort.clone(),
                permission: x.permission.clone(),
                message_count: x.messages.len(),
                context_usage: st.context_usage_fraction(x),
            });
            let p = s_ref
                .and_then(|x| x.project_id.as_deref())
                .and_then(|pid| st.project_by_id(pid).cloned());
            let subs: Vec<InspectorSubagentMeta> = s_ref
                .map(|x| {
                    st.subagents_for_parent(&x.id)
                        .into_iter()
                        .map(|sub| InspectorSubagentMeta {
                            id: sub.id.clone(),
                            title: sub.title.clone(),
                            subagent_status: sub.subagent_status.clone(),
                            is_running: sub.is_running,
                            worktree_branch: sub.worktree_branch.clone(),
                            worktree_path: sub.worktree_path.clone(),
                        })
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

        // Header tabs (segmented track fits cleanly within 360px in both ZH and EN)
        let bar = GtkBox::new(Orientation::Horizontal, 6);
        bar.add_css_class("milo-inspector-header");
        bar.set_hexpand(true);
        bar.set_valign(Align::Center);

        let seg_track = GtkBox::new(Orientation::Horizontal, 2);
        seg_track.add_css_class("milo-segmented-track");
        seg_track.set_hexpand(true);
        seg_track.set_valign(Align::Center);
        seg_track.set_homogeneous(true);

        for (tab_item, label, tip) in [
            (
                InspectorTab::Diff,
                t("变更", "Diff").to_string(),
                t("变更与终端", "Changes & Terminal"),
            ),
            (
                InspectorTab::Agents,
                format!("{} ({})", t("代理", "Agents"), subagents.len()),
                t("子代理列表", "Subagents"),
            ),
            (
                InspectorTab::Info,
                t("上下文", "Context").to_string(),
                t("上下文与会话信息", "Context & Session Info"),
            ),
        ] {
            let b = Button::with_label(&label);
            b.add_css_class("milo-seg-btn");
            b.set_valign(Align::Center);
            b.set_tooltip_text(Some(tip));
            if tab == tab_item {
                b.add_css_class("active");
            }
            let c = ctrl.clone();
            b.connect_clicked(move |_| {
                c.state.borrow_mut().inspector_tab = tab_item;
                c.refresh_inspector();
            });
            seg_track.append(&b);
        }
        bar.append(&seg_track);

        let close_btn = Button::new();
        close_btn.add_css_class("milo-icon-btn");
        close_btn.set_valign(Align::Center);
        close_btn.set_tooltip_text(Some(t("关闭检查器", "Close Inspector")));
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
        sess_opt: Option<&InspectorSessionMeta>,
        proj_opt: Option<&Project>,
        git_opt: Option<&GitStatusSummary>,
        scripts: &[WorkspaceScript],
    ) {
        if let Some(proj) = proj_opt {
            // Git Card
            let git_card = GtkBox::new(Orientation::Vertical, 8);
            git_card.add_css_class("milo-card-flat");

            let top = GtkBox::new(Orientation::Horizontal, 6);
            top.set_valign(Align::Center);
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
            title_lbl.set_ellipsize(pango::EllipsizeMode::End);
            top.append(&title_lbl);

            let ref_btn = Button::new();
            ref_btn.add_css_class("milo-icon-btn");
            ref_btn.set_valign(Align::Center);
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
                st_lbl.set_wrap(true);
                git_card.append(&st_lbl);
            }

            // Branch checkout input (draft persisted across refreshes)
            let br_row = GtkBox::new(Orientation::Horizontal, 6);
            br_row.set_valign(Align::Center);
            let br_e = Entry::new();
            br_e.add_css_class("milo-entry");
            br_e.set_text(&self.branch_draft.borrow());
            br_e.set_placeholder_text(Some(t(
                "切换或新建分支名…",
                "Switch or create branch…",
            )));
            br_e.set_hexpand(true);
            br_e.set_valign(Align::Center);
            {
                let bd = self.branch_draft.clone();
                br_e.connect_changed(move |e| *bd.borrow_mut() = e.text().to_string());
            }
            let br_btn = Button::with_label(t("切换", "Checkout"));
            br_btn.add_css_class("milo-chip-btn");
            br_btn.set_valign(Align::Center);
            let c_br = ctrl.clone();
            let pid_br = proj.id.clone();
            let existing_branches: Vec<String> =
                git_opt.map(|g| g.branches.clone()).unwrap_or_default();
            let br_e_c = br_e.clone();
            let bd_clr = self.branch_draft.clone();
            br_btn.connect_clicked(move |btn| {
                let target = br_e_c.text().trim().to_string();
                if target.is_empty() {
                    return;
                }
                // Only create when we actually fetched the branch list and target is absent
                let create = !existing_branches.is_empty() && !existing_branches.contains(&target);
                btn.set_sensitive(false);
                let btn_done = btn.clone();
                let c2 = c_br.clone();
                let pid2 = pid_br.clone();
                let br_clr = br_e_c.clone();
                let bd_c = bd_clr.clone();
                let rx = c_br.daemon.call_rpc_future(
                    "git.checkout",
                    json!({ "projectId": pid_br, "branch": target, "create": create }),
                    10,
                );
                glib::MainContext::default().spawn_local(async move {
                    btn_done.set_sensitive(true);
                    match rx.await {
                        Ok(Ok(_)) => {
                            bd_c.borrow_mut().clear();
                            br_clr.set_text("");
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

            // Commit & Push (draft persisted across refreshes; busy guards prevent double-commit)
            let cm_e = Entry::new();
            cm_e.add_css_class("milo-entry");
            cm_e.set_text(&self.commit_draft.borrow());
            cm_e.set_placeholder_text(Some(t("Commit 提交说明…", "Commit message…")));
            {
                let cd = self.commit_draft.clone();
                cm_e.connect_changed(move |e| *cd.borrow_mut() = e.text().to_string());
            }
            git_card.append(&cm_e);

            let cm_row = GtkBox::new(Orientation::Horizontal, 6);
            let commit_btn = Button::with_label(t("提交", "Commit"));
            commit_btn.add_css_class("milo-pill-btn");
            commit_btn.set_hexpand(true);
            let c_cm = ctrl.clone();
            let pid_cm = proj.id.clone();
            let cme1 = cm_e.clone();
            let cd1 = self.commit_draft.clone();
            commit_btn.connect_clicked(move |btn| {
                let msg = cme1.text().trim().to_string();
                if msg.is_empty() {
                    c_cm.show_toast(t("请先填写 Commit 说明", "Please enter a commit message"));
                    return;
                }
                btn.set_sensitive(false);
                let btn_done = btn.clone();
                let c2 = c_cm.clone();
                let pid2 = pid_cm.clone();
                let cme_clr = cme1.clone();
                let cd_clr = cd1.clone();
                let rx = c_cm.daemon.call_rpc_future(
                    "git.commit",
                    json!({ "projectId": pid_cm, "message": msg, "push": false }),
                    20,
                );
                glib::MainContext::default().spawn_local(async move {
                    btn_done.set_sensitive(true);
                    match rx.await {
                        Ok(Ok(_)) => {
                            cd_clr.borrow_mut().clear();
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

            let push_only_btn = Button::with_label(t("推送", "Push"));
            push_only_btn.add_css_class("milo-chip-btn");
            let c_po = ctrl.clone();
            let pid_po = proj.id.clone();
            push_only_btn.connect_clicked(move |btn| {
                btn.set_sensitive(false);
                let btn_done = btn.clone();
                let c2 = c_po.clone();
                let pid2 = pid_po.clone();
                let rx = c_po
                    .daemon
                    .call_rpc_future("git.push", json!({ "projectId": pid_po }), 25);
                glib::MainContext::default().spawn_local(async move {
                    match rx.await {
                        Ok(Ok(_)) => {
                            btn_done.set_sensitive(true);
                            c2.show_toast(t("已推送至远端仓库", "Pushed to remote"));
                            c2.refresh_project_git_and_scripts(&pid2);
                        }
                        Ok(Err(e)) if should_fallback_git_push_to_terminal(&e) => {
                            let fb_rx = c2.daemon.call_rpc_future(
                                "terminal.exec",
                                json!({ "command": "git push", "projectId": pid2.clone() }),
                                25,
                            );
                            let fb_res = fb_rx.await;
                            btn_done.set_sensitive(true);
                            match fb_res {
                                Ok(Ok(val)) => match evaluate_terminal_exec_push_result(&val) {
                                    Ok(()) => {
                                        c2.show_toast(t("已推送至远端仓库", "Pushed to remote"));
                                        c2.refresh_project_git_and_scripts(&pid2);
                                    }
                                    Err(err_msg) => c2.show_toast(&format!(
                                        "{}{err_msg}",
                                        t("推送失败：", "Push failed: ")
                                    )),
                                },
                                Ok(Err(fb_err)) => c2.show_toast(&format!(
                                    "{}{fb_err}",
                                    t("推送失败：", "Push failed: ")
                                )),
                                Err(_) => {}
                            }
                        }
                        Ok(Err(e)) => {
                            btn_done.set_sensitive(true);
                            c2.show_toast(&format!("{}{e}", t("推送失败：", "Push failed: ")))
                        }
                        Err(_) => {
                            btn_done.set_sensitive(true);
                        }
                    }
                });
            });

            let push_btn = Button::with_label(t("提交并推送", "Commit & Push"));
            push_btn.add_css_class("milo-primary-btn");
            push_btn.set_hexpand(true);
            let c_pu = ctrl.clone();
            let pid_pu = proj.id.clone();
            let cme2 = cm_e.clone();
            let cd2 = self.commit_draft.clone();
            push_btn.connect_clicked(move |btn| {
                let msg = cme2.text().trim().to_string();
                if msg.is_empty() {
                    c_pu.show_toast(t(
                        "请填写 Commit 说明后再提交并推送",
                        "Enter a commit message before committing and pushing",
                    ));
                    return;
                }
                btn.set_sensitive(false);
                let btn_done = btn.clone();
                let c2 = c_pu.clone();
                let pid2 = pid_pu.clone();
                let cme_clr = cme2.clone();
                let cd_clr = cd2.clone();
                let rx = c_pu.daemon.call_rpc_future(
                    "git.commit",
                    json!({ "projectId": pid_pu, "message": msg, "push": true }),
                    25,
                );
                glib::MainContext::default().spawn_local(async move {
                    btn_done.set_sensitive(true);
                    match rx.await {
                        Ok(Ok(_)) => {
                            cd_clr.borrow_mut().clear();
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
            cm_row.append(&push_only_btn);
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
                    row.set_valign(Align::Center);
                    let nl = Label::new(Some(&sc.name));
                    nl.set_xalign(0.0);
                    nl.set_hexpand(true);
                    nl.set_ellipsize(pango::EllipsizeMode::End);
                    row.append(&nl);
                    let btn = Button::with_label(if sc.is_running {
                        t("停止", "Stop")
                    } else {
                        t("运行", "Run")
                    });
                    btn.add_css_class("milo-chip-btn");
                    btn.set_valign(Align::Center);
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

            // Diff Files (with expandable colorized diff hunk preview)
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
                    let top_btn = Button::new();
                    top_btn.add_css_class("milo-flat-btn");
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
                    top_btn.set_child(Some(&top));
                    fc.append(&top_btn);

                    if !f.hunk.trim().is_empty() {
                        let rev = Revealer::new();
                        rev.set_transition_type(RevealerTransitionType::SlideDown);
                        rev.set_transition_duration(180);
                        rev.set_reveal_child(false);
                        rev.set_child(Some(&build_colorized_diff_hunk(&f.hunk, 40)));
                        let rev_c = rev.clone();
                        top_btn.connect_clicked(move |_| {
                            rev_c.set_reveal_child(!rev_c.reveals_child());
                        });
                        fc.append(&rev);
                    }
                    self.body_slot.append(&fc);
                }
            }
        }

        // Quick Terminal (terminal.exec; preserves command & output across refreshes + passes workdir)
        let term_card = GtkBox::new(Orientation::Vertical, 8);
        term_card.add_css_class("milo-card-flat");
        let tt = Label::new(Some(t("快捷终端", "Quick Terminal")));
        tt.add_css_class("milo-title");
        tt.set_xalign(0.0);
        term_card.append(&tt);

        let cmd_row = GtkBox::new(Orientation::Horizontal, 6);
        cmd_row.set_valign(Align::Center);
        let cmd_e = Entry::new();
        cmd_e.add_css_class("milo-entry");
        cmd_e.set_text(&self.terminal_cmd.borrow());
        cmd_e.set_placeholder_text(Some(t("输入命令…", "Enter command…")));
        cmd_e.set_hexpand(true);
        cmd_e.set_valign(Align::Center);
        {
            let tc = self.terminal_cmd.clone();
            cmd_e.connect_changed(move |e| *tc.borrow_mut() = e.text().to_string());
        }
        let run_btn = Button::with_label(t("执行", "Run"));
        run_btn.add_css_class("milo-primary-btn");
        run_btn.set_valign(Align::Center);
        cmd_row.append(&cmd_e);
        cmd_row.append(&run_btn);
        term_card.append(&cmd_row);

        let term_out = Label::new(Some(&self.terminal_out.borrow()));
        term_out.add_css_class("milo-mono");
        term_out.add_css_class("milo-secondary");
        term_out.set_xalign(0.0);
        term_out.set_wrap(true);
        term_out.set_wrap_mode(pango::WrapMode::WordChar);
        term_out.set_selectable(true);
        term_card.append(&term_out);

        let c_tm = ctrl.clone();
        let pid_tm = proj_opt.map(|p| p.id.clone());
        let workdir_tm = proj_opt
            .map(|p| p.workspace_path.clone())
            .filter(|s| !s.trim().is_empty());
        let sid_tm = sess_opt.map(|s| s.id.clone());
        let out_tm = term_out.clone();
        let out_store = self.terminal_out.clone();
        let run_fn = Rc::new(move |entry: &Entry| {
            let cmd = entry.text().trim().to_string();
            if cmd.is_empty() {
                return;
            }
            let running_msg = t("执行中…", "Running…").to_string();
            *out_store.borrow_mut() = running_msg.clone();
            out_tm.set_text(&running_msg);
            let o_c = out_tm.clone();
            let os_c = out_store.clone();
            let rx = c_tm.daemon.call_rpc_future(
                "terminal.exec",
                json!({
                    "projectId": pid_tm,
                    "workdir": workdir_tm,
                    "sessionId": sid_tm,
                    "command": cmd,
                }),
                30,
            );
            glib::MainContext::default().spawn_local(async move {
                let res_text = match rx.await {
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
                        body.chars().take(2400).collect::<String>()
                    }
                    Ok(Err(e)) => format!("{}{e}", t("失败：", "Failed: ")),
                    Err(_) => t("请求取消", "Request cancelled").to_string(),
                };
                *os_c.borrow_mut() = res_text.clone();
                o_c.set_text(&res_text);
            });
        });

        let rf1 = run_fn.clone();
        let ce1 = cmd_e.clone();
        run_btn.connect_clicked(move |_| rf1(&ce1));
        let rf2 = run_fn.clone();
        cmd_e.connect_activate(move |e| rf2(e));

        self.body_slot.append(&term_card);
    }

    fn render_subagents(&self, ctrl: &Rc<AppController>, subagents: &[InspectorSubagentMeta]) {
        if subagents.is_empty() {
            let em = Label::new(Some(t("暂无子代理", "No subagents")));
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
            top.set_valign(Align::Center);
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
            st.set_valign(Align::Center);
            top.append(&title_lbl);
            top.append(&st);
            card.append(&top);

            if !sub.worktree_branch.is_empty() {
                let wt = Label::new(Some(&format!("Worktree: {}", sub.worktree_branch)));
                wt.add_css_class("milo-mono");
                wt.add_css_class("milo-muted");
                wt.set_xalign(0.0);
                wt.set_ellipsize(pango::EllipsizeMode::Middle);
                card.append(&wt);
            }

            let row = GtkBox::new(Orientation::Horizontal, 6);
            let open = Button::with_label(t("查看会话", "Open Chat"));
            open.add_css_class("milo-pill-btn");
            let c1 = ctrl.clone();
            let sid1 = sub.id.clone();
            open.connect_clicked(move |_| c1.select_session(&sid1));
            row.append(&open);

            if !sub.worktree_path.is_empty()
                && !sub.is_running
                && !sub.subagent_status.eq_ignore_ascii_case("MERGED")
            {
                let merge = Button::with_label(t("合并改动", "Merge Changes"));
                merge.add_css_class("milo-primary-btn");
                let c2 = ctrl.clone();
                let sid2 = sub.id.clone();
                merge.connect_clicked(move |btn| {
                    btn.set_sensitive(false);
                    let btn_done = btn.clone();
                    let c3 = c2.clone();
                    let rx = c2.daemon.call_rpc_future(
                        "session.mergeSubagent",
                        json!({ "sessionId": sid2, "subagentId": sid2 }),
                        15,
                    );
                    glib::MainContext::default().spawn_local(async move {
                        btn_done.set_sensitive(true);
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
        sess_opt: Option<&InspectorSessionMeta>,
        proj_opt: Option<&Project>,
        pal: &crate::theme::MiloPalette,
    ) {
        let Some(sess) = sess_opt else {
            let em = Label::new(Some(t("未选择对话", "No chat selected")));
            em.add_css_class("milo-muted");
            em.set_wrap(true);
            em.set_xalign(0.0);
            self.body_slot.append(&em);
            return;
        };
        let (toks, win, frac) = sess.context_usage;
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
            format!("{}{}", t("消息条数：", "Messages: "), sess.message_count),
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
            lbl.set_wrap(true);
            card.append(&lbl);
        }

        let compact_btn = Button::with_label(t("压缩上下文", "Compact Context"));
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

pub fn build_colorized_diff_hunk(hunk: &str, max_lines: usize) -> GtkBox {
    let box_el = GtkBox::new(Orientation::Vertical, 1);
    box_el.add_css_class("milo-diff-hunk");
    for line in hunk.lines().take(max_lines) {
        let lbl = Label::new(Some(line));
        lbl.add_css_class("milo-mono");
        lbl.set_xalign(0.0);
        lbl.set_wrap(true);
        lbl.set_wrap_mode(pango::WrapMode::WordChar);
        lbl.set_selectable(true);
        if line.starts_with('+') && !line.starts_with("+++") {
            lbl.add_css_class("milo-diff-add");
        } else if line.starts_with('-') && !line.starts_with("---") {
            lbl.add_css_class("milo-diff-del");
        } else {
            lbl.add_css_class("milo-muted");
        }
        box_el.append(&lbl);
    }
    box_el
}

pub(crate) fn should_fallback_git_push_to_terminal(err: &str) -> bool {
    err.to_ascii_lowercase().contains("unknown method: git.push")
}

pub(crate) fn evaluate_terminal_exec_push_result(val: &serde_json::Value) -> Result<(), String> {
    let exit_code = val.get("exitCode").and_then(|v| v.as_i64()).unwrap_or(0);
    let err_str = val
        .get("error")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim();
    if exit_code == 0 && err_str.is_empty() {
        return Ok(());
    }
    let out_str = val
        .get("output")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim();
    if !out_str.is_empty() {
        Err(out_str.to_string())
    } else if !err_str.is_empty() {
        Err(err_str.to_string())
    } else {
        Err(format!("exit code {exit_code}"))
    }
}

#[cfg(test)]
mod tests {
    use super::{evaluate_terminal_exec_push_result, should_fallback_git_push_to_terminal};
    use serde_json::json;

    #[test]
    fn git_push_fallback_triggers_only_on_unknown_method() {
        assert!(should_fallback_git_push_to_terminal("unknown method: git.push"));
        assert!(should_fallback_git_push_to_terminal(
            "RPC error: Unknown method: git.push"
        ));
        assert!(!should_fallback_git_push_to_terminal(
            "failed to push some refs to 'origin'"
        ));
        assert!(!should_fallback_git_push_to_terminal("RPC request timed out"));
    }

    #[test]
    fn terminal_exec_push_result_checks_exit_code_and_output() {
        assert!(evaluate_terminal_exec_push_result(&json!({
            "exitCode": 0,
            "output": "Everything up-to-date\n",
            "error": ""
        }))
        .is_ok());

        let err = evaluate_terminal_exec_push_result(&json!({
            "exitCode": 1,
            "output": "fatal: No configured push destination.\n",
            "error": "exit status 1"
        }))
        .unwrap_err();
        assert!(err.contains("No configured push destination"));
    }
}
