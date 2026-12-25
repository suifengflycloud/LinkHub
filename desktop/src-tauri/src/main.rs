#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use rand::RngCore;
use serde::Serialize;
use std::fs::{self, File, OpenOptions};
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tauri::{Manager, RunEvent, State};

#[cfg(target_os = "windows")]
use std::os::windows::process::CommandExt;

#[derive(Serialize, Clone)]
struct BackendConnectionInfo {
    base_url: String,
    ws_url: String,
    session_token: String,
    ready: bool,
    startup_error: Option<String>,
    log_path: Option<String>,
}

struct JavaSidecarState {
    info: Arc<Mutex<BackendConnectionInfo>>,
    child: Arc<Mutex<Option<Child>>>,
}

#[tauri::command]
fn get_backend_config(state: State<'_, JavaSidecarState>) -> BackendConnectionInfo {
    state.info.lock().expect("backend info lock poisoned").clone()
}

/// Strips the Windows extended-length verbatim path prefix (`\\?\` or `\\?\UNC\`).
/// Tauri's `resource_dir()` calls `fs::canonicalize()` on Windows, which prepends `\\?\`.
/// Passing `\\?\...` directly to `java.exe -jar` breaks Spring Boot's nested JAR loader.
fn strip_windows_verbatim_prefix(path: PathBuf) -> PathBuf {
    #[cfg(target_os = "windows")]
    {
        let s = path.to_string_lossy();
        if let Some(rest) = s.strip_prefix(r"\\?\UNC\") {
            return PathBuf::from(format!(r"\\{}", rest));
        }
        if let Some(rest) = s.strip_prefix(r"\\?\") {
            return PathBuf::from(rest);
        }
    }
    path
}

fn linkhub_data_dir() -> PathBuf {
    if let Ok(custom) = std::env::var("LINKHUB_DATA_DIR") {
        let trimmed = custom.trim();
        if !trimmed.is_empty() {
            return PathBuf::from(trimmed);
        }
    }
    let home = std::env::var_os("USERPROFILE")
        .or_else(|| std::env::var_os("HOME"))
        .map(PathBuf::from)
        .unwrap_or_else(std::env::temp_dir);
    home.join(".linkhub")
}

fn append_launcher_log(log_dir: &Path, line: &str) {
    let _ = fs::create_dir_all(log_dir);
    if let Ok(mut f) = OpenOptions::new()
        .create(true)
        .append(true)
        .open(log_dir.join("launcher.log"))
    {
        let _ = writeln!(f, "{}", line);
    }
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

fn candidate_base_dirs(resource_dir: Option<&PathBuf>) -> Vec<PathBuf> {
    let mut dirs = Vec::new();
    if let Some(res_dir) = resource_dir {
        dirs.push(strip_windows_verbatim_prefix(res_dir.clone()));
    }
    if let Ok(exe_path) = std::env::current_exe() {
        if let Some(parent) = exe_path.parent() {
            let clean = strip_windows_verbatim_prefix(parent.to_path_buf());
            if !dirs.iter().any(|d| d == &clean) {
                dirs.push(clean);
            }
        }
    }
    dirs
}

fn resolve_java_binary(base_dirs: &[PathBuf]) -> PathBuf {
    let exe = if cfg!(target_os = "windows") { "java.exe" } else { "java" };

    for base in base_dirs {
        let bundled = base.join("resources").join("jre").join("bin").join(exe);
        if bundled.exists() {
            return strip_windows_verbatim_prefix(bundled);
        }
        let bundled_flat = base.join("jre").join("bin").join(exe);
        if bundled_flat.exists() {
            return strip_windows_verbatim_prefix(bundled_flat);
        }
    }

    if let Ok(java_home) = std::env::var("JAVA_HOME") {
        let home_java = PathBuf::from(java_home).join("bin").join(exe);
        if home_java.exists() {
            return strip_windows_verbatim_prefix(home_java);
        }
    }

    PathBuf::from(exe)
}

fn resolve_engine_jar(base_dirs: &[PathBuf]) -> Option<PathBuf> {
    if let Ok(override_jar) = std::env::var("LINKHUB_ENGINE_JAR") {
        let p = strip_windows_verbatim_prefix(PathBuf::from(override_jar));
        if p.exists() {
            return Some(p);
        }
    }

    for base in base_dirs {
        let bundled = base.join("resources").join("engine").join("linkhub-server.jar");
        if bundled.exists() {
            return Some(strip_windows_verbatim_prefix(bundled));
        }
        let bundled_flat = base.join("engine").join("linkhub-server.jar");
        if bundled_flat.exists() {
            return Some(strip_windows_verbatim_prefix(bundled_flat));
        }
    }

    let dev_candidates = [
        PathBuf::from("../../backend/linkhub-server/target/linkhub-server-1.0.1.jar"),
        PathBuf::from("../backend/linkhub-server/target/linkhub-server-1.0.1.jar"),
        PathBuf::from("../../backend/linkhub-server/target/linkhub-server-1.0.0.jar"),
        PathBuf::from("../backend/linkhub-server/target/linkhub-server-1.0.0.jar"),
    ];
    dev_candidates.into_iter().find(|p| p.exists())
}

fn read_log_tail(log_file: &Path, max_lines: usize) -> String {
    match fs::read_to_string(log_file) {
        Ok(content) => {
            let lines: Vec<&str> = content
                .lines()
                .filter(|l| !l.trim().is_empty())
                .collect();
            let start = lines.len().saturating_sub(max_lines);
            lines[start..].join(" | ")
        }
        Err(_) => String::new(),
    }
}

fn probe_engine_health(port: u16) -> bool {
    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    let probe = format!(
        "GET /api/v1/system/health HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nConnection: close\r\n\r\n",
        port
    );
    if let Ok(mut stream) = TcpStream::connect_timeout(&addr, Duration::from_millis(250)) {
        let _ = stream.set_read_timeout(Some(Duration::from_millis(350)));
        let _ = stream.set_write_timeout(Some(Duration::from_millis(250)));
        if stream.write_all(probe.as_bytes()).is_ok() {
            let mut buf = [0u8; 256];
            if let Ok(n) = stream.read(&mut buf) {
                let head = String::from_utf8_lossy(&buf[..n]);
                return head.contains("200");
            }
        }
    }
    false
}

fn spawn_java_engine(
    base_dirs: &[PathBuf],
    data_dir: &Path,
    log_file: &Path,
    port: u16,
    token: &str,
) -> Result<Child, String> {
    let log_dir = data_dir.join("logs");
    let _ = fs::create_dir_all(&log_dir);

    append_launcher_log(
        &log_dir,
        &format!(
            "[LinkHub] Starting engine: base_dirs={:?}, data_dir={:?}, port={}",
            base_dirs, data_dir, port
        ),
    );

    let jar_path = resolve_engine_jar(base_dirs).ok_or_else(|| {
        let msg = format!(
            "Bundled linkhub-server.jar not found in {:?}",
            base_dirs
        );
        append_launcher_log(&log_dir, &format!("[LinkHub] ERROR: {}", msg));
        msg
    })?;

    let java_bin = resolve_java_binary(base_dirs);
    append_launcher_log(
        &log_dir,
        &format!("[LinkHub] Resolved java={:?}, jar={:?}", java_bin, jar_path),
    );

    let mut cmd = Command::new(&java_bin);
    cmd.arg("-Xms128m")
        .arg("-Xmx1024m")
        .arg("-XX:+UseG1GC")
        .arg("-Dfile.encoding=UTF-8")
        .arg("-jar")
        .arg(&jar_path)
        .env("LINKHUB_PORT", port.to_string())
        .env("LINKHUB_SESSION_TOKEN", token)
        .env("LINKHUB_DEV_MODE", "false")
        .env("LINKHUB_DATA_DIR", data_dir)
        .stdin(Stdio::null());

    if let Some(parent) = jar_path.parent() {
        cmd.current_dir(parent);
    }

    if let Ok(out_file) = File::create(log_file) {
        if let Ok(err_file) = out_file.try_clone() {
            cmd.stdout(Stdio::from(out_file));
            cmd.stderr(Stdio::from(err_file));
        } else {
            cmd.stdout(Stdio::from(out_file));
            cmd.stderr(Stdio::null());
        }
    } else {
        cmd.stdout(Stdio::null());
        cmd.stderr(Stdio::null());
    }

    #[cfg(target_os = "windows")]
    {
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }

    cmd.spawn().map_err(|err| {
        let msg = format!("Failed to spawn Java engine ({:?}): {}", java_bin, err);
        append_launcher_log(&log_dir, &format!("[LinkHub] ERROR: {}", msg));
        msg
    })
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
        ready: false,
        startup_error: None,
        log_path: None,
    };

    let state = JavaSidecarState {
        info: Arc::new(Mutex::new(initial_info)),
        child: Arc::new(Mutex::new(None)),
    };

    let app = tauri::Builder::default()
        .manage(state)
        .setup(|app| {
            let resource_dir = app.path().resource_dir().ok();
            let base_dirs = candidate_base_dirs(resource_dir.as_ref());
            let data_dir = strip_windows_verbatim_prefix(linkhub_data_dir());
            let log_dir = data_dir.join("logs");
            let engine_log = log_dir.join("engine.log");
            let engine_log_str = engine_log.to_string_lossy().to_string();

            let port = find_free_localhost_port();
            let token = generate_256bit_token();

            if let Some(sidecar) = app.try_state::<JavaSidecarState>() {
                match spawn_java_engine(&base_dirs, &data_dir, &engine_log, port, &token) {
                    Ok(child) => {
                        if let Ok(mut guard) = sidecar.child.lock() {
                            *guard = Some(child);
                        }
                        if let Ok(mut info) = sidecar.info.lock() {
                            *info = BackendConnectionInfo {
                                base_url: format!("http://127.0.0.1:{}", port),
                                ws_url: format!("ws://127.0.0.1:{}", port),
                                session_token: token,
                                ready: false,
                                startup_error: None,
                                log_path: Some(engine_log_str.clone()),
                            };
                        }

                        // Monitor engine health asynchronously up to 45s while also performing a brief
                        // initial wait (up to 4s) so fast boots are ready before the window renders.
                        let info_arc = Arc::clone(&sidecar.info);
                        let child_arc = Arc::clone(&sidecar.child);
                        let log_file_clone = engine_log.clone();
                        let log_dir_clone = log_dir.clone();

                        std::thread::spawn(move || {
                            let deadline = Instant::now() + Duration::from_secs(45);
                            while Instant::now() < deadline {
                                if probe_engine_health(port) {
                                    if let Ok(mut info) = info_arc.lock() {
                                        info.ready = true;
                                        info.startup_error = None;
                                    }
                                    append_launcher_log(&log_dir_clone, "[LinkHub] Engine health check PASSED.");
                                    return;
                                }

                                // Detect early JVM crash immediately instead of waiting 45s.
                                let exited_status = {
                                    let mut guard = child_arc.lock().ok();
                                    guard
                                        .as_mut()
                                        .and_then(|opt| opt.as_mut())
                                        .and_then(|proc| proc.try_wait().ok().flatten())
                                };
                                if let Some(status) = exited_status {
                                    let tail = read_log_tail(&log_file_clone, 6);
                                    let err_msg = if tail.is_empty() {
                                        format!("Java engine exited early ({}). See {}", status, log_file_clone.display())
                                    } else {
                                        format!("Java engine exited early ({}): {}", status, tail)
                                    };
                                    append_launcher_log(&log_dir_clone, &format!("[LinkHub] ERROR: {}", err_msg));
                                    if let Ok(mut info) = info_arc.lock() {
                                        info.ready = false;
                                        info.startup_error = Some(err_msg);
                                    }
                                    return;
                                }

                                std::thread::sleep(Duration::from_millis(150));
                            }

                            let tail = read_log_tail(&log_file_clone, 4);
                            let err_msg = if tail.is_empty() {
                                format!("Timed out waiting for local Java engine on port {}. See {}", port, log_file_clone.display())
                            } else {
                                format!("Engine startup timed out: {}", tail)
                            };
                            append_launcher_log(&log_dir_clone, &format!("[LinkHub] ERROR: {}", err_msg));
                            if let Ok(mut info) = info_arc.lock() {
                                if !info.ready {
                                    info.startup_error = Some(err_msg);
                                }
                            }
                        });

                        // Brief non-blocking wait (max 4s) so normal boots connect immediately without UI delay
                        let brief_deadline = Instant::now() + Duration::from_secs(4);
                        while Instant::now() < brief_deadline {
                            let done = sidecar
                                .info
                                .lock()
                                .map(|i| i.ready || i.startup_error.is_some())
                                .unwrap_or(true);
                            if done {
                                break;
                            }
                            std::thread::sleep(Duration::from_millis(100));
                        }
                    }
                    Err(err_msg) => {
                        if let Ok(mut info) = sidecar.info.lock() {
                            info.ready = false;
                            info.startup_error = Some(err_msg);
                            info.log_path = Some(engine_log_str);
                        }
                    }
                }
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
