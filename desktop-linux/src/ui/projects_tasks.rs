use crate::i18n::{is_english, localize_dynamic, t};
use crate::icons::{icon_widget, MiloIcon};
use crate::models::*;
use crate::ui::{make_scrolled_list, AppController};
use gtk4::pango;
use gtk4::prelude::*;
use gtk4::{
    Align, Box as GtkBox, Button, Entry, FileDialog, Label, Orientation, Switch, TextView, Window,
    WrapMode,
};
use serde_json::json;
use std::rc::Rc;

fn cadence_label(raw: &str) -> String {
    match raw.trim().to_ascii_uppercase().as_str() {
        "DAILY" => t("每天", "Daily").to_string(),
        "WEEKDAYS" => t("工作日", "Weekdays").to_string(),
        "WEEKLY" => t("每周", "Weekly").to_string(),
        "HOURLY" => t("每小时", "Hourly").to_string(),
        "FOUR_HOURS" => t("每 4 小时", "Every 4h").to_string(),
        "ONCE" => t("单次", "Once").to_string(),
        _ => localize_dynamic(raw),
    }
}

pub fn build_projects_hub(ctrl: &Rc<AppController>) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 0);
    root.add_css_class("milo-canvas");
    root.set_hexpand(true);
    root.set_vexpand(true);

    let bar = GtkBox::new(Orientation::Horizontal, 8);
    bar.add_css_class("milo-topbar");
    let sb = Button::new();
    sb.add_css_class("milo-icon-btn");
    sb.set_child(Some(&icon_widget(MiloIcon::PanelLeft, 17, None, 1.85)));
    let c_sb = ctrl.clone();
    sb.connect_clicked(move |_| c_sb.toggle_sidebar());
    bar.append(&sb);

    let title = Label::new(Some(t("项目工作区", "Project Workspaces")));
    title.add_css_class("milo-title");
    title.set_halign(Align::Start);
    title.set_hexpand(true);
    bar.append(&title);

    let create_btn = Button::with_label(t("+ 新建项目", "+ New Project"));
    create_btn.add_css_class("milo-primary-btn");
    let c_cr = ctrl.clone();
    create_btn.connect_clicked(move |_| open_project_form_dialog(&c_cr, None));
    bar.append(&create_btn);
    root.append(&bar);

    let body = GtkBox::new(Orientation::Vertical, 14);
    body.set_margin_top(20);
    body.set_margin_bottom(24);
    body.set_margin_start(28);
    body.set_margin_end(28);
    body.set_width_request(760);
    body.set_halign(Align::Center);

    let (projects, sessions) = {
        let st = ctrl.state.borrow();
        (st.projects.clone(), st.sessions.clone())
    };

    if projects.is_empty() {
        let empty = GtkBox::new(Orientation::Vertical, 10);
        empty.add_css_class("milo-card");
        empty.set_margin_top(40);
        let title_lbl = Label::new(Some(t("暂无已纳管的本地项目", "No Local Projects Yet")));
        title_lbl.add_css_class("milo-title");
        empty.append(&title_lbl);
        body.append(&empty);
    } else {
        for proj in projects {
            let count = sessions
                .iter()
                .filter(|s| s.project_id.as_deref() == Some(proj.id.as_str()))
                .count();
            let card = GtkBox::new(Orientation::Vertical, 8);
            card.add_css_class("milo-card");

            let top = GtkBox::new(Orientation::Horizontal, 8);
            top.append(&icon_widget(
                MiloIcon::Folder,
                18,
                if proj.accent_color.is_empty() {
                    None
                } else {
                    Some(&proj.accent_color)
                },
                1.9,
            ));
            let name = Label::new(Some(&proj.name));
            name.add_css_class("milo-title");
            name.set_ellipsize(pango::EllipsizeMode::End);
            name.set_xalign(0.0);
            name.set_hexpand(true);
            top.append(&name);

            if !proj.branch.is_empty() {
                let br = Label::new(Some(&proj.branch));
                br.add_css_class("milo-badge");
                top.append(&br);
            }
            let cnt = Label::new(Some(&if is_english() {
                format!("{count} chats")
            } else {
                format!("{count} 条对话")
            }));
            cnt.add_css_class("milo-badge-accent");
            top.append(&cnt);
            card.append(&top);

            let path = Label::new(Some(&proj.workspace_path));
            path.add_css_class("milo-mono");
            path.add_css_class("milo-muted");
            path.set_xalign(0.0);
            path.set_ellipsize(pango::EllipsizeMode::Middle);
            card.append(&path);

            let actions = GtkBox::new(Orientation::Horizontal, 8);
            let open_btn = Button::with_label(t("打开项目总览", "Open Overview"));
            open_btn.add_css_class("milo-pill-btn");
            let c1 = ctrl.clone();
            let pid1 = proj.id.clone();
            open_btn.connect_clicked(move |_| c1.open_project_overview(&pid1));

            let chat_btn = Button::with_label(t("+ 新建项目对话", "+ New Project Chat"));
            chat_btn.add_css_class("milo-primary-btn");
            let c2 = ctrl.clone();
            let pid2 = proj.id.clone();
            chat_btn.connect_clicked(move |_| c2.create_new_chat(Some(pid2.clone())));

            let edit_btn = Button::with_label(t("编辑", "Edit"));
            edit_btn.add_css_class("milo-chip-btn");
            let c3 = ctrl.clone();
            let p3 = proj.clone();
            edit_btn.connect_clicked(move |_| open_project_form_dialog(&c3, Some(p3.clone())));

            let del_btn = Button::with_label(t("移除", "Remove"));
            del_btn.add_css_class("milo-chip-btn");
            let c4 = ctrl.clone();
            let pid4 = proj.id.clone();
            del_btn.connect_clicked(move |_| {
                c4.daemon.fire_rpc(
                    "project.delete",
                    json!({ "projectId": pid4, "deleteInnerSessions": false }),
                );
                c4.show_toast(t(
                    "已移除项目纳管（会话保留）",
                    "Removed project (chats kept)",
                ));
            });

            actions.append(&open_btn);
            actions.append(&chat_btn);
            actions.append(&edit_btn);
            actions.append(&del_btn);
            card.append(&actions);
            body.append(&card);
        }
    }

    root.append(&make_scrolled_list(&body));
    root
}

pub fn build_project_overview(ctrl: &Rc<AppController>) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 0);
    root.add_css_class("milo-canvas");
    root.set_hexpand(true);
    root.set_vexpand(true);

    let (proj_opt, sessions) = {
        let st = ctrl.state.borrow();
        let pid = st.viewing_project_id.as_deref().unwrap_or("");
        let p = st.project_by_id(pid).cloned();
        let ss: Vec<ChatSession> = st
            .sessions
            .iter()
            .filter(|s| s.project_id.as_deref() == Some(pid))
            .cloned()
            .collect();
        (p, ss)
    };
    let Some(proj) = proj_opt else {
        return build_projects_hub(ctrl);
    };

    let bar = GtkBox::new(Orientation::Horizontal, 8);
    bar.add_css_class("milo-topbar");
    let back = Button::with_label(t("← 项目列表", "← Projects"));
    back.add_css_class("milo-chip-btn");
    let c_b = ctrl.clone();
    back.connect_clicked(move |_| c_b.open_projects_hub());
    bar.append(&back);

    let title = Label::new(Some(&proj.name));
    title.add_css_class("milo-title");
    title.set_halign(Align::Start);
    title.set_hexpand(true);
    bar.append(&title);

    let ref_btn = Button::with_label(t("刷新 Diff", "Refresh Diff"));
    ref_btn.add_css_class("milo-pill-btn");
    let c_r = ctrl.clone();
    let pid_r = proj.id.clone();
    ref_btn.connect_clicked(move |_| {
        c_r.daemon
            .fire_rpc("project.diffRefresh", json!({ "projectId": pid_r }));
        c_r.show_toast(t("正在刷新工作区变更…", "Refreshing workspace diff…"));
    });
    bar.append(&ref_btn);

    let new_chat = Button::with_label(t("+ 新建对话", "+ New Chat"));
    new_chat.add_css_class("milo-primary-btn");
    let c_nc = ctrl.clone();
    let pid_nc = proj.id.clone();
    new_chat.connect_clicked(move |_| c_nc.create_new_chat(Some(pid_nc.clone())));
    bar.append(&new_chat);
    root.append(&bar);

    let body = GtkBox::new(Orientation::Vertical, 14);
    body.set_margin_top(20);
    body.set_margin_bottom(24);
    body.set_margin_start(28);
    body.set_margin_end(28);
    body.set_width_request(760);
    body.set_halign(Align::Center);

    let info = GtkBox::new(Orientation::Vertical, 6);
    info.add_css_class("milo-card");
    let p_lbl = Label::new(Some(&format!(
        "{}{}",
        t("路径：", "Path: "),
        proj.workspace_path
    )));
    p_lbl.add_css_class("milo-mono");
    p_lbl.set_xalign(0.0);
    p_lbl.set_selectable(true);
    let branch_text = if proj.branch.is_empty() {
        t("未知", "Unknown")
    } else {
        &proj.branch
    };
    let b_lbl = Label::new(Some(&if is_english() {
        format!(
            "Branch: {} · Changed files: {}",
            branch_text,
            proj.diff_files.len()
        )
    } else {
        format!(
            "分支：{} · 变更文件：{} 个",
            branch_text,
            proj.diff_files.len()
        )
    }));
    b_lbl.add_css_class("milo-secondary");
    b_lbl.set_xalign(0.0);
    info.append(&p_lbl);
    info.append(&b_lbl);
    body.append(&info);

    // Project sessions
    let s_head = Label::new(Some(t("项目内对话", "Project Chats")));
    s_head.add_css_class("milo-title");
    s_head.set_xalign(0.0);
    body.append(&s_head);

    if sessions.is_empty() {
        let em = Label::new(Some(t("暂无项目对话", "No project chats yet")));
        em.add_css_class("milo-muted");
        em.set_xalign(0.0);
        body.append(&em);
    } else {
        let now_ms = chrono::Utc::now().timestamp_millis();
        for s in sessions {
            let b = Button::new();
            b.add_css_class("milo-card-flat");
            let r = GtkBox::new(Orientation::Horizontal, 8);
            let title_lbl = Label::new(Some(&localize_dynamic(&s.title)));
            title_lbl.set_xalign(0.0);
            title_lbl.set_hexpand(true);
            let m = Label::new(Some(&format!(
                "{} · {}",
                s.model_name,
                format_session_sidebar_time(&s, s.is_running, now_ms)
            )));
            m.add_css_class("milo-muted");
            r.append(&title_lbl);
            r.append(&m);
            b.set_child(Some(&r));
            let c = ctrl.clone();
            let sid = s.id.clone();
            b.connect_clicked(move |_| c.select_session(&sid));
            body.append(&b);
        }
    }

    // Diff files
    if !proj.diff_files.is_empty() {
        let d_head = Label::new(Some(t("工作区文件变更", "Workspace Changes")));
        d_head.add_css_class("milo-title");
        d_head.set_xalign(0.0);
        body.append(&d_head);

        for f in &proj.diff_files {
            let card = GtkBox::new(Orientation::Vertical, 4);
            card.add_css_class("milo-card-flat");
            let top = GtkBox::new(Orientation::Horizontal, 8);
            let pl = Label::new(Some(&f.path));
            pl.add_css_class("milo-mono");
            pl.set_xalign(0.0);
            pl.set_hexpand(true);
            let add = Label::new(Some(&format!("+{}", f.additions)));
            add.add_css_class("milo-diff-add");
            let del = Label::new(Some(&format!("-{}", f.deletions)));
            del.add_css_class("milo-diff-del");
            top.append(&pl);
            top.append(&add);
            top.append(&del);
            card.append(&top);
            if !f.hunk.is_empty() {
                let preview: String = f.hunk.chars().take(600).collect();
                let hk = Label::new(Some(&preview));
                hk.add_css_class("milo-mono");
                hk.add_css_class("milo-muted");
                hk.set_xalign(0.0);
                hk.set_wrap(true);
                hk.set_selectable(true);
                card.append(&hk);
            }
            body.append(&card);
        }
    }

    root.append(&make_scrolled_list(&body));
    root
}

pub fn build_scheduled_tasks(ctrl: &Rc<AppController>) -> GtkBox {
    let root = GtkBox::new(Orientation::Vertical, 0);
    root.add_css_class("milo-canvas");
    root.set_hexpand(true);
    root.set_vexpand(true);

    let bar = GtkBox::new(Orientation::Horizontal, 8);
    bar.add_css_class("milo-topbar");
    let sb = Button::new();
    sb.add_css_class("milo-icon-btn");
    sb.set_child(Some(&icon_widget(MiloIcon::PanelLeft, 17, None, 1.85)));
    let c_sb = ctrl.clone();
    sb.connect_clicked(move |_| c_sb.toggle_sidebar());
    bar.append(&sb);

    let title = Label::new(Some(t("定时任务", "Scheduled Tasks")));
    title.add_css_class("milo-title");
    title.set_halign(Align::Start);
    title.set_hexpand(true);
    bar.append(&title);

    let add_btn = Button::with_label(t("+ 新建定时任务", "+ New Scheduled Task"));
    add_btn.add_css_class("milo-primary-btn");
    let c_add = ctrl.clone();
    add_btn.connect_clicked(move |_| open_schedule_form_dialog(&c_add, None, None));
    bar.append(&add_btn);
    root.append(&bar);

    let body = GtkBox::new(Orientation::Vertical, 12);
    body.set_margin_top(20);
    body.set_margin_bottom(24);
    body.set_margin_start(28);
    body.set_margin_end(28);
    body.set_width_request(760);
    body.set_halign(Align::Center);

    let tasks = ctrl.state.borrow().scheduled_tasks.clone();
    if tasks.is_empty() {
        let empty = GtkBox::new(Orientation::Vertical, 8);
        empty.add_css_class("milo-card");
        empty.set_margin_top(40);
        let title_lbl = Label::new(Some(t("暂无定时任务", "No Scheduled Tasks")));
        title_lbl.add_css_class("milo-title");
        empty.append(&title_lbl);
        body.append(&empty);
    } else {
        for task in tasks {
            let card = GtkBox::new(Orientation::Vertical, 8);
            card.add_css_class("milo-card");

            let top = GtkBox::new(Orientation::Horizontal, 8);
            let tl = Label::new(Some(&task.title));
            tl.add_css_class("milo-title");
            tl.set_xalign(0.0);
            tl.set_hexpand(true);
            top.append(&tl);

            let cad = Label::new(Some(&format!(
                "{} · {}",
                cadence_label(&task.cadence),
                task.time_label
            )));
            cad.add_css_class("milo-badge");
            top.append(&cad);

            let sw = Switch::new();
            sw.set_active(task.is_enabled);
            sw.set_valign(Align::Center);
            let c_sw = ctrl.clone();
            let t_sw = task.clone();
            sw.connect_state_set(move |_, active| {
                let mut next = t_sw.clone();
                next.is_enabled = active;
                if let Ok(v) = serde_json::to_value(&next) {
                    c_sw.daemon.fire_rpc("schedule.upsert", v);
                }
                gtk4::glib::Propagation::Proceed
            });
            top.append(&sw);
            card.append(&top);

            let prompt = Label::new(Some(&task.prompt));
            prompt.add_css_class("milo-secondary");
            prompt.set_xalign(0.0);
            prompt.set_wrap(true);
            card.append(&prompt);

            let foot = GtkBox::new(Orientation::Horizontal, 8);
            let next_lbl = localize_dynamic(&task.next_run_label);
            let last_part = task
                .last_run_label
                .as_deref()
                .map(|l| format!(" · {}{}", t("上次：", "Last: "), localize_dynamic(l)))
                .unwrap_or_default();
            let meta = Label::new(Some(&format!(
                "{}{}{}",
                t("下次：", "Next: "),
                next_lbl,
                last_part
            )));
            meta.add_css_class("milo-muted");
            meta.set_xalign(0.0);
            meta.set_hexpand(true);
            foot.append(&meta);

            let run_btn = Button::with_label(t("立即运行", "Run Now"));
            run_btn.add_css_class("milo-pill-btn");
            let c_run = ctrl.clone();
            let tid_r = task.id.clone();
            run_btn.connect_clicked(move |_| {
                c_run
                    .daemon
                    .fire_rpc("schedule.runNow", json!({ "taskId": tid_r }));
                c_run.show_toast(t("已触发定时任务执行", "Triggered scheduled task"));
            });

            let ed_btn = Button::with_label(t("编辑", "Edit"));
            ed_btn.add_css_class("milo-chip-btn");
            let c_ed = ctrl.clone();
            let t_ed = task.clone();
            ed_btn.connect_clicked(move |_| {
                open_schedule_form_dialog(&c_ed, Some(t_ed.clone()), None);
            });

            let del_btn = Button::with_label(t("删除", "Delete"));
            del_btn.add_css_class("milo-chip-btn");
            let c_del = ctrl.clone();
            let tid_d = task.id.clone();
            del_btn.connect_clicked(move |_| {
                c_del
                    .daemon
                    .fire_rpc("schedule.delete", json!({ "taskId": tid_d }));
                c_del.show_toast(t("已删除定时任务", "Deleted scheduled task"));
            });

            foot.append(&run_btn);
            foot.append(&ed_btn);
            foot.append(&del_btn);
            card.append(&foot);
            body.append(&card);
        }
    }

    root.append(&make_scrolled_list(&body));
    root
}

pub fn open_project_form_dialog(ctrl: &Rc<AppController>, existing: Option<Project>) {
    let win = Window::builder()
        .transient_for(&ctrl.window)
        .modal(true)
        .title(if existing.is_some() {
            t("编辑项目", "Edit Project")
        } else {
            t("新建项目工作区", "New Project Workspace")
        })
        .default_width(480)
        .build();
    win.add_css_class("milo-window");

    let box_el = GtkBox::new(Orientation::Vertical, 12);
    box_el.set_margin_top(18);
    box_el.set_margin_bottom(18);
    box_el.set_margin_start(18);
    box_el.set_margin_end(18);

    let name_entry = Entry::new();
    name_entry.add_css_class("milo-entry");
    name_entry.set_placeholder_text(Some(t("项目名称", "Project name")));
    if let Some(ref p) = existing {
        name_entry.set_text(&p.name);
    }

    let path_row = GtkBox::new(Orientation::Horizontal, 6);
    let path_entry = Entry::new();
    path_entry.add_css_class("milo-entry");
    path_entry.set_placeholder_text(Some(t(
        "本地工作区目录（如 /home/fc/my-app）",
        "Local workspace path (e.g. /home/fc/my-app)",
    )));
    path_entry.set_hexpand(true);
    if let Some(ref p) = existing {
        path_entry.set_text(&p.workspace_path);
    }
    let browse = Button::with_label(t("选择目录", "Browse"));
    browse.add_css_class("milo-pill-btn");
    let win_b = win.clone();
    let pe_b = path_entry.clone();
    let ne_b = name_entry.clone();
    browse.connect_clicked(move |_| {
        let dlg = FileDialog::builder()
            .title(t("选择项目文件夹", "Select Project Folder"))
            .build();
        let pe2 = pe_b.clone();
        let ne2 = ne_b.clone();
        dlg.select_folder(Some(&win_b), gtk4::gio::Cancellable::NONE, move |res| {
            if let Ok(file) = res {
                if let Some(p) = file.path() {
                    pe2.set_text(&p.display().to_string());
                    if ne2.text().trim().is_empty() {
                        if let Some(nm) = p.file_name().and_then(|s| s.to_str()) {
                            ne2.set_text(nm);
                        }
                    }
                }
            }
        });
    });
    path_row.append(&path_entry);
    path_row.append(&browse);

    let sub_entry = Entry::new();
    sub_entry.add_css_class("milo-entry");
    sub_entry.set_placeholder_text(Some(t("项目简介（可选）", "Description (optional)")));
    if let Some(ref p) = existing {
        sub_entry.set_text(&p.subtitle);
    }

    box_el.append(&Label::new(Some(t("项目名称", "Project Name"))));
    box_el.append(&name_entry);
    box_el.append(&Label::new(Some(t("本地目录路径", "Local Folder Path"))));
    box_el.append(&path_row);
    box_el.append(&Label::new(Some(t("说明", "Description"))));
    box_el.append(&sub_entry);

    let btns = GtkBox::new(Orientation::Horizontal, 8);
    btns.set_halign(Align::End);
    let cancel = Button::with_label(t("取消", "Cancel"));
    cancel.add_css_class("milo-pill-btn");
    let win_c = win.clone();
    cancel.connect_clicked(move |_| win_c.close());

    let save = Button::with_label(t("保存", "Save"));
    save.add_css_class("milo-primary-btn");
    let c_s = ctrl.clone();
    let win_s = win.clone();
    save.connect_clicked(move |_| {
        let name = name_entry.text().trim().to_string();
        let path = path_entry.text().trim().to_string();
        if name.is_empty() || path.is_empty() {
            c_s.show_toast(t(
                "请填写项目名称和本地目录路径",
                "Please enter project name and local folder path",
            ));
            return;
        }
        let is_edit = existing.is_some();
        let mut proj = existing.clone().unwrap_or_else(|| Project {
            id: format!("proj_{}", uuid::Uuid::new_v4().simple()),
            accent_color: "#4F46E5".into(),
            ..Default::default()
        });
        proj.name = name;
        proj.workspace_path = path;
        proj.subtitle = sub_entry.text().trim().to_string();
        if let Ok(v) = serde_json::to_value(&proj) {
            c_s.daemon
                .fire_rpc(if is_edit { "project.update" } else { "project.create" }, v);
        }
        c_s.show_toast(if is_edit {
            t("已更新项目", "Project updated")
        } else {
            t("已创建项目工作区", "Project workspace created")
        });
        win_s.close();
    });
    btns.append(&cancel);
    btns.append(&save);
    box_el.append(&btns);

    win.set_child(Some(&box_el));
    win.present();
}

pub fn open_schedule_form_dialog(
    ctrl: &Rc<AppController>,
    existing: Option<ScheduledTask>,
    default_session_id: Option<String>,
) {
    let win = Window::builder()
        .transient_for(&ctrl.window)
        .modal(true)
        .title(if existing.is_some() {
            t("编辑定时任务", "Edit Scheduled Task")
        } else {
            t("新建定时任务", "New Scheduled Task")
        })
        .default_width(500)
        .build();
    win.add_css_class("milo-window");

    let box_el = GtkBox::new(Orientation::Vertical, 10);
    box_el.set_margin_top(18);
    box_el.set_margin_bottom(18);
    box_el.set_margin_start(18);
    box_el.set_margin_end(18);

    let title_e = Entry::new();
    title_e.add_css_class("milo-entry");
    title_e.set_placeholder_text(Some(t(
        "任务标题（如：每日仓库健康巡检）",
        "Task title (e.g. Daily repo health check)",
    )));
    if let Some(ref task) = existing {
        title_e.set_text(&task.title);
    }

    let cadence_e = Entry::new();
    cadence_e.add_css_class("milo-entry");
    cadence_e.set_placeholder_text(Some(t(
        "周期：每天 / 工作日 / 每小时 / 每周",
        "Cadence: Daily / Weekdays / Hourly / Weekly",
    )));
    cadence_e.set_text(
        existing
            .as_ref()
            .map(|task| task.cadence.as_str())
            .unwrap_or_else(|| t("每天", "Daily")),
    );

    let time_e = Entry::new();
    time_e.add_css_class("milo-entry");
    time_e.set_placeholder_text(Some(t(
        "执行时间（如 09:00）",
        "Trigger time (e.g. 09:00)",
    )));
    time_e.set_text(
        existing
            .as_ref()
            .map(|task| task.time_label.as_str())
            .unwrap_or("09:00"),
    );

    let prompt_tv = TextView::new();
    prompt_tv.add_css_class("milo-textarea");
    prompt_tv.set_wrap_mode(WrapMode::WordChar);
    prompt_tv.set_height_request(110);
    if let Some(ref task) = existing {
        prompt_tv.buffer().set_text(&task.prompt);
    }

    box_el.append(&Label::new(Some(t("任务名称", "Task Name"))));
    box_el.append(&title_e);
    box_el.append(&Label::new(Some(t("执行周期", "Cadence"))));
    box_el.append(&cadence_e);
    box_el.append(&Label::new(Some(t("触发时间", "Trigger Time"))));
    box_el.append(&time_e);
    box_el.append(&Label::new(Some(t("执行指令（Prompt）", "Prompt"))));
    box_el.append(&prompt_tv);

    let btns = GtkBox::new(Orientation::Horizontal, 8);
    btns.set_halign(Align::End);
    let cancel = Button::with_label(t("取消", "Cancel"));
    cancel.add_css_class("milo-pill-btn");
    let win_c = win.clone();
    cancel.connect_clicked(move |_| win_c.close());

    let save = Button::with_label(t("保存任务", "Save Task"));
    save.add_css_class("milo-primary-btn");
    let c_s = ctrl.clone();
    let win_s = win.clone();
    save.connect_clicked(move |_| {
        let title = title_e.text().trim().to_string();
        let pb = prompt_tv.buffer();
        let prompt = pb
            .text(&pb.start_iter(), &pb.end_iter(), false)
            .trim()
            .to_string();
        if title.is_empty() || prompt.is_empty() {
            c_s.show_toast(t(
                "请填写任务名称和执行指令",
                "Please enter task name and prompt",
            ));
            return;
        }
        let sid = existing
            .as_ref()
            .map(|task| task.session_id.clone())
            .or_else(|| default_session_id.clone())
            .unwrap_or_else(|| c_s.state.borrow().active_session_id.clone());
        let model = c_s
            .state
            .borrow()
            .active_session()
            .map(|s| s.model_name.clone())
            .unwrap_or_else(|| "Gemini 3 Pro".into());
        let task = ScheduledTask {
            id: existing
                .as_ref()
                .map(|task| task.id.clone())
                .unwrap_or_else(|| format!("task_{}", uuid::Uuid::new_v4().simple())),
            session_id: sid,
            title,
            prompt,
            cadence: cadence_e.text().trim().to_string(),
            time_label: time_e.text().trim().to_string(),
            model_name: model,
            is_enabled: existing.as_ref().map(|task| task.is_enabled).unwrap_or(true),
            next_run_label: t("等待调度", "Pending Schedule").into(),
            last_run_label: existing.as_ref().and_then(|task| task.last_run_label.clone()),
        };
        if let Ok(v) = serde_json::to_value(&task) {
            c_s.daemon.fire_rpc("schedule.upsert", v);
        }
        c_s.show_toast(t("已保存定时任务", "Saved scheduled task"));
        win_s.close();
    });
    btns.append(&cancel);
    btns.append(&save);
    box_el.append(&btns);

    win.set_child(Some(&box_el));
    win.present();
}
