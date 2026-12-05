mod avatars;
mod crypto;
mod daemon;
pub mod greeting;
pub mod i18n;
mod icons;
mod markdown;
mod models;
mod state;
mod theme;
mod ui;

use gtk4::gio::{self, ApplicationFlags};
use gtk4::glib;
use gtk4::prelude::*;
use gtk4::Application;
use std::path::PathBuf;

fn main() {
    let args: Vec<String> = std::env::args().collect();

    // Headless icon exporter mode: `milo-desktop --export-icons <dir>`
    if args.len() >= 3 && args[1] == "--export-icons" {
        let dir = PathBuf::from(&args[2]);
        for sz in [64, 128, 256, 512] {
            let p_light = dir.join(format!("milo-{sz}.png"));
            if let Err(e) = icons::export_app_icon_png(&p_light, sz, false) {
                eprintln!("Failed to export {}: {e}", p_light.display());
                std::process::exit(1);
            }
            let p_dark = dir.join(format!("milo-{sz}-dark.png"));
            if let Err(e) = icons::export_app_icon_png(&p_dark, sz, true) {
                eprintln!("Failed to export {}: {e}", p_dark.display());
                std::process::exit(1);
            }
        }
        println!("Exported Milo Light/Dark PNG icons to {}", dir.display());
        return;
    }

    // Headless live E2EE integration verifier: `milo-desktop --verify-e2ee`
    if args.len() >= 2 && args[1] == "--verify-e2ee" {
        if let Err(e) = run_live_e2ee_verification() {
            eprintln!("E2EE verification FAILED: {e}");
            std::process::exit(1);
        }
        println!("ALL LIVE E2EE VERIFICATIONS PASSED");
        return;
    }

    let mut cli_daemon_url: Option<String> = None;
    let mut cli_pair_uri: Option<String> = None;
    let mut i = 1;
    while i < args.len() {
        if args[i] == "--daemon" && i + 1 < args.len() {
            cli_daemon_url = Some(args[i + 1].clone());
            i += 2;
            continue;
        }
        if crypto::PairingOffer::is_offer_uri(&args[i]) {
            cli_pair_uri = Some(args[i].clone());
        }
        i += 1;
    }

    // Single-instance by default so `milo://` deep-links focus the active window instead of spawning
    // duplicate GTK windows + Tokio runtimes. Allow multiple isolated instances when `--daemon` is passed.
    let flags = if cli_daemon_url.is_some() {
        ApplicationFlags::HANDLES_OPEN | ApplicationFlags::NON_UNIQUE
    } else {
        ApplicationFlags::HANDLES_OPEN
    };
    let app = Application::builder()
        .application_id("com.nexusai.milo.desktop")
        .flags(flags)
        .build();

    let active_ctrl: std::rc::Rc<std::cell::RefCell<Option<std::rc::Rc<ui::AppController>>>> =
        std::rc::Rc::new(std::cell::RefCell::new(None));

    // Native desktop notification click action (`app.open-notify` with JSON-encoded `NotifyEvent`)
    {
        let open_notify_act =
            gio::SimpleAction::new("open-notify", Some(glib::VariantTy::STRING));
        let active_notif = active_ctrl.clone();
        let daemon_notif = cli_daemon_url.clone();
        let app_weak = app.downgrade();
        open_notify_act.connect_activate(move |_, param| {
            let Some(raw_json) = param.and_then(|v| v.str()) else {
                return;
            };
            let Ok(note) = serde_json::from_str::<models::NotifyEvent>(raw_json) else {
                return;
            };
            if let Some(existing) = active_notif.borrow().as_ref().cloned() {
                existing.window.present();
                existing.open_notification_target(&note);
                return;
            }
            if let Some(app_ref) = app_weak.upgrade() {
                let ctrl = ui::AppController::build(&app_ref, daemon_notif.clone(), None);
                ctrl.window.present();
                ctrl.open_notification_target(&note);
                *active_notif.borrow_mut() = Some(ctrl.clone());
                let active_drop = active_notif.clone();
                ctrl.window.connect_destroy(move |_| {
                    *active_drop.borrow_mut() = None;
                });
            }
        });
        app.add_action(&open_notify_act);
    }

    let daemon_opt = cli_daemon_url.clone();
    let pair_opt = cli_pair_uri.clone();
    let active_act = active_ctrl.clone();
    app.connect_activate(move |app| {
        if let Some(existing) = active_act.borrow().as_ref().cloned() {
            existing.window.present();
            return;
        }
        let ctrl = ui::AppController::build(app, daemon_opt.clone(), pair_opt.clone());
        ctrl.window.present();
        *active_act.borrow_mut() = Some(ctrl.clone());
        let active_drop = active_act.clone();
        ctrl.window.connect_destroy(move |_| {
            *active_drop.borrow_mut() = None;
        });
    });

    let active_open = active_ctrl.clone();
    app.connect_open(move |app, files, _| {
        let uri = files.first().map(|f| f.uri().to_string());
        if let Some(existing) = active_open.borrow().as_ref().cloned() {
            existing.window.present();
            if let Some(raw_uri) = uri {
                if crypto::PairingOffer::is_offer_uri(&raw_uri) {
                    existing.handle_deep_link(&raw_uri);
                }
            }
            return;
        }
        let ctrl = ui::AppController::build(app, cli_daemon_url.clone(), uri);
        ctrl.window.present();
        *active_open.borrow_mut() = Some(ctrl.clone());
        let active_drop = active_open.clone();
        ctrl.window.connect_destroy(move |_| {
            *active_drop.borrow_mut() = None;
        });
    });

    // Pass only argv[0] so GTK doesn't reject our custom flags
    let gtk_args = vec![args[0].clone()];
    app.run_with_args(&gtk_args);
    state::flush_private_file_writes();
}

fn run_live_e2ee_verification() -> Result<(), String> {
    use daemon::{ConnectionConfig, DaemonClient, DaemonEvent};
    use serde_json::json;
    use std::sync::{mpsc, Arc};
    use std::time::{Duration, Instant};

    let (tx, rx) = mpsc::channel::<DaemonEvent>();
    let client = DaemonClient::start(ConnectionConfig::default(), tx, Arc::new(|| {}));

    let deadline = Instant::now() + Duration::from_secs(8);
    let mut got_snapshot = false;
    let mut safety_code = String::new();
    while Instant::now() < deadline {
        match rx.recv_timeout(Duration::from_millis(200)) {
            Ok(DaemonEvent::ConnectionChanged {
                connected: true,
                safety_code: sc,
                ..
            }) => {
                if let Some(s) = sc {
                    safety_code = s;
                }
                if got_snapshot {
                    break;
                }
            }
            Ok(DaemonEvent::Snapshot(snap)) => {
                println!(
                    "[OK] Noise_NK-v2 E2EE Snapshot: host={} os={} rev={} bots={} sessions={} subs={}",
                    snap.host_info.name,
                    snap.host_info.os_kind,
                    snap.rev,
                    snap.bots.len(),
                    snap.sessions.len(),
                    snap.provider_subscriptions.len()
                );
                got_snapshot = true;
                if !safety_code.is_empty() {
                    break;
                }
            }
            _ => {}
        }
    }
    if !got_snapshot {
        return Err("timeout waiting for E2EE sync.snapshot".into());
    }
    println!("[OK] E2EE Safety Code: {safety_code}");

    // Test encrypted sandbox.eval
    let rt = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .map_err(|e| e.to_string())?;
    let sb = rt
        .block_on(client.call_rpc_future(
            "sandbox.eval",
            json!({ "language": "python", "code": "print(6 * 7)" }),
            10,
        ))
        .map_err(|_| "sandbox channel closed".to_string())??;
    let out = sb.get("output").and_then(|v| v.as_str()).unwrap_or("").trim();
    if out != "42" {
        return Err(format!("unexpected sandbox.eval output: {out:?}"));
    }
    println!("[OK] Encrypted RPC sandbox.eval -> {out}");

    // Test encrypted terminal.exec
    let tm = rt
        .block_on(client.call_rpc_future(
            "terminal.exec",
            json!({ "command": "uname -s -m" }),
            10,
        ))
        .map_err(|_| "terminal channel closed".to_string())??;
    let t_out = tm.get("output").and_then(|v| v.as_str()).unwrap_or("").trim();
    if !t_out.contains("Linux") {
        return Err(format!("unexpected terminal.exec output: {t_out:?}"));
    }
    println!("[OK] Encrypted RPC terminal.exec -> {t_out}");

    client.shutdown();
    Ok(())
}
