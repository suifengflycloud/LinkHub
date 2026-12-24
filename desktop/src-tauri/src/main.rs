#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use rand::RngCore;
use serde::Serialize;
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::path::PathBuf;
use std::process::{Child, Command, Stdio};
use std::sync::Mutex;
use std::time::{Duration, Instant};
use tauri::{Manager, RunEvent, State};

#[cfg(target_os = "windows")]
use std::os::windows::process::CommandExt;

#[derive(Serialize, Clone)]
struct BackendConnectionInfo {
    base_url: String,
    ws_url: String,
    session_token: String,
}

struct JavaSidecarState {
    info: Mutex<BackendConnectionInfo>,
    child: Mutex<Option<Child>>,
}

#[tauri::command]
fn get_backend_config(state: State<'_, JavaSidecarState>) -> BackendConnectionInfo {
    state.info.lock().expect("backend info lock poisoned").clone()
}

fn find_free_localhost_port() -> u16 {
    let listener = TcpListener::bind("127.0.0.1:0").expect("failed to bind ephemeral localhost port");
    listener.local_addr().expect("no local addr").port()
}

fn generate_256bit_token() -> String {
    let mut bytes = [0u8; 32];
    rand::thread_rng().fill_bytes(&mut bytes);
    bytes.iter().map(|b| format!("{:02x}", b)).collect()
}

fn resolve_java_binary(resource_dir: Option<&PathBuf>) -> PathBuf {
    let exe = if cfg!(target_os = "windows") { "java.exe" } else { "java" };

    if let Some(res_dir) = resource_dir {
        let bundled = res_dir.join("resources").join("jre").join("bin").join(exe);
        if bundled.exists() {
            return bundled;
        }
        let bundled_flat = res_dir.join("jre").join("bin").join(exe);
        if bundled_flat.exists() {
            return bundled_flat;
        }
    }

    if let Ok(java_home) = std::env::var("JAVA_HOME") {
        let home_java = PathBuf::from(java_home).join("bin").join(exe);
        if home_java.exists() {
            return home_java;
        }
    }

    PathBuf::from(exe)
}

fn resolve_engine_jar(resource_dir: Option<&PathBuf>) -> Option<PathBuf> {
    if let Ok(override_jar) = std::env::var("LINKHUB_ENGINE_JAR") {
        let p = PathBuf::from(override_jar);
        if p.exists() {
            return Some(p);
        }
    }

    if let Some(res_dir) = resource_dir {
        let bundled = res_dir.join("resources").join("engine").join("linkhub-server.jar");
        if bundled.exists() {
            return Some(bundled);
        }
        let bundled_flat = res_dir.join("engine").join("linkhub-server.jar");
        if bundled_flat.exists() {
            return Some(bundled_flat);
        }
    }

    let dev_candidates = [
        PathBuf::from("../../backend/linkhub-server/target/linkhub-server-0.2.0-SNAPSHOT.jar"),
        PathBuf::from("../backend/linkhub-server/target/linkhub-server-0.2.0-SNAPSHOT.jar"),
    ];
    dev_candidates.into_iter().find(|p| p.exists())
}

fn spawn_java_engine(resource_dir: Option<&PathBuf>, port: u16, token: &str) -> Option<Child> {
    let jar_path = resolve_engine_jar(resource_dir)?;
    let java_bin = resolve_java_binary(resource_dir);

    let mut cmd = Command::new(&java_bin);
    cmd.arg("-Xms128m")
        .arg("-Xmx1024m")
        .arg("-XX:+UseG1GC")
        .arg("-jar")
        .arg(&jar_path)
        .env("LINKHUB_PORT", port.to_string())
        .env("LINKHUB_SESSION_TOKEN", token)
        .env("LINKHUB_DEV_MODE", "false")
        .stdin(Stdio::null());

    #[cfg(target_os = "windows")]
    {
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }

    match cmd.spawn() {
        Ok(child) => Some(child),
        Err(err) => {
            eprintln!("[LinkHub] Failed to spawn Java engine ({:?}): {}", java_bin, err);
            None
        }
    }
}

fn wait_for_engine_health(port: u16, timeout: Duration) {
    let deadline = Instant::now() + timeout;
    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    let probe = format!(
        "GET /api/v1/system/health HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nConnection: close\r\n\r\n",
        port
    );

    while Instant::now() < deadline {
        if let Ok(mut stream) = TcpStream::connect_timeout(&addr, Duration::from_millis(200)) {
            let _ = stream.set_read_timeout(Some(Duration::from_millis(300)));
            let _ = stream.set_write_timeout(Some(Duration::from_millis(200)));
            if stream.write_all(probe.as_bytes()).is_ok() {
                let mut buf = [0u8; 256];
                if let Ok(n) = stream.read(&mut buf) {
                    let head = String::from_utf8_lossy(&buf[..n]);
                    if head.contains("200") {
                        return;
                    }
                }
            }
        }
        std::thread::sleep(Duration::from_millis(150));
    }
}

fn terminate_sidecar(app: &tauri::AppHandle) {
    if let Some(sidecar) = app.try_state::<JavaSidecarState>() {
        if let Ok(mut guard) = sidecar.child.lock() {
            if let Some(mut proc) = guard.take() {
                let _ = proc.kill();
                let _ = proc.wait();
            }
        }
    }
}

fn main() {
    let initial_info = BackendConnectionInfo {
        base_url: "http://127.0.0.1:18420".to_string(),
        ws_url: "ws://127.0.0.1:18420".to_string(),
        session_token: String::new(),
    };

    let state = JavaSidecarState {
        info: Mutex::new(initial_info),
        child: Mutex::new(None),
    };

    let app = tauri::Builder::default()
        .manage(state)
        .setup(|app| {
            let resource_dir = app.path().resource_dir().ok();
            let port = find_free_localhost_port();
            let token = generate_256bit_token();

            if let Some(child) = spawn_java_engine(resource_dir.as_ref(), port, &token) {
                if let Some(sidecar) = app.try_state::<JavaSidecarState>() {
                    if let Ok(mut guard) = sidecar.child.lock() {
                        *guard = Some(child);
                    }
                    if let Ok(mut info) = sidecar.info.lock() {
                        *info = BackendConnectionInfo {
                            base_url: format!("http://127.0.0.1:{}", port),
                            ws_url: format!("ws://127.0.0.1:{}", port),
                            session_token: token,
                        };
                    }
                }
                wait_for_engine_health(port, Duration::from_secs(20));
            }
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![get_backend_config])
        .build(tauri::generate_context!())
        .expect("error while building LinkHub desktop host");

    app.run(|app_handle, event| match event {
        RunEvent::ExitRequested { .. } | RunEvent::Exit => {
            terminate_sidecar(app_handle);
        }
        _ => {}
    });
}
