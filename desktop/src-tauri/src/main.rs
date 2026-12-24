use rand::RngCore;
use serde::Serialize;
use std::net::TcpListener;
use std::process::{Child, Command};
use std::sync::Mutex;
use tauri::{Manager, State};

#[derive(Serialize, Clone)]
struct BackendConnectionInfo {
    base_url: String,
    ws_url: String,
    session_token: String,
}

struct JavaSidecarState {
    info: BackendConnectionInfo,
    child: Mutex<Option<Child>>,
}

#[tauri::command]
fn get_backend_config(state: State<'_, JavaSidecarState>) -> BackendConnectionInfo {
    state.info.clone()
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

fn spawn_java_engine(port: u16, token: &str) -> Option<Child> {
    let jar_path = std::env::var("LINKHUB_ENGINE_JAR")
        .unwrap_or_else(|_| "../../backend/linkhub-server/target/linkhub-server-0.2.0-SNAPSHOT.jar".to_string());

    if !std::path::Path::new(&jar_path).exists() {
        return None;
    }

    Command::new("java")
        .arg("-Xms128m")
        .arg("-Xmx1024m")
        .arg("-jar")
        .arg(jar_path)
        .env("LINKHUB_PORT", port.to_string())
        .env("LINKHUB_SESSION_TOKEN", token)
        .env("LINKHUB_DEV_MODE", "false")
        .spawn()
        .ok()
}

fn main() {
    let port = find_free_localhost_port();
    let token = generate_256bit_token();
    let child = spawn_java_engine(port, &token);

    let effective_port = if child.is_some() { port } else { 18420 };
    let info = BackendConnectionInfo {
        base_url: format!("http://127.0.0.1:{}", effective_port),
        ws_url: format!("ws://127.0.0.1:{}", effective_port),
        session_token: token,
    };

    let state = JavaSidecarState {
        info,
        child: Mutex::new(child),
    };

    tauri::Builder::default()
        .manage(state)
        .invoke_handler(tauri::generate_handler![get_backend_config])
        .on_window_event(|window, event| {
            if let tauri::WindowEvent::Destroyed = event {
                if let Some(sidecar) = window.try_state::<JavaSidecarState>() {
                    if let Ok(mut guard) = sidecar.child.lock() {
                        if let Some(mut proc) = guard.take() {
                            let _ = proc.kill();
                        }
                    }
                }
            }
        })
        .run(tauri::generate_context!())
        .expect("error while running LinkHub desktop host");
}
