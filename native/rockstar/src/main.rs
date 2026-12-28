#![cfg_attr(windows, windows_subsystem = "windows")]

// From DroidDeck (tools/rockstar-launcher, GPL-3.0). Changed here: the log goes where the app wants it,
// and the hand-over lives for ten minutes, because Steam's client signs in between the app and this program.

#[cfg(windows)]
static LOG: std::sync::OnceLock<std::path::PathBuf> = std::sync::OnceLock::new();

#[cfg(windows)]
fn log(message: &str) {
    use std::io::Write;
    let Some(path) = LOG.get() else {
        return;
    };
    if let Ok(metadata) = std::fs::symlink_metadata(path) {
        if !metadata.is_file() || metadata.len() > 65536 {
            return;
        }
    }
    if let Ok(mut file) = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(path)
    {
        let _ = writeln!(file, "{message}");
    }
}

#[cfg(windows)]
fn run() -> Result<i32, Box<dyn std::error::Error>> {
    use dgrockstar::{
        pipe::Listener,
        sdk::{Message, Session},
        sdk_connection, wait_for_game, Frame, Length,
    };
    use std::io::{Read, Write};
    use std::time::{Duration, SystemTime, UNIX_EPOCH};

    let config_path = std::env::current_exe()?.with_file_name("launch.json");
    let mut data = Vec::new();
    std::fs::File::open(&config_path)?
        .take(65537)
        .read_to_end(&mut data)?;
    std::fs::remove_file(&config_path)?;
    if data.len() > 65536 {
        return Err("launch handoff exceeds size limit".into());
    }
    let config: serde_json::Value = serde_json::from_slice(&data)?;
    let text = |key| {
        config
            .get(key)
            .and_then(|value| value.as_str())
            .ok_or("missing launch field")
    };
    if let Some(path) = config.get("log").and_then(|value| value.as_str()).filter(|path| !path.is_empty()) {
        let _ = LOG.set(path.into());
    }
    let expires = config
        .get("expiresAt")
        .and_then(|value| value.as_u64())
        .ok_or("missing launch expiry")?;
    let now = SystemTime::now().duration_since(UNIX_EPOCH)?.as_millis() as u64;
    if expires <= now || expires - now > 620_000 {
        return Err("launch handoff expired".into());
    }
    let legacy = if config.get("pipe").is_some() {
        let pipe_name = text("pipe")?.to_owned();
        if !matches!(
            pipe_name.as_str(),
            "GTA3_Pipe" | "GTA-VC_Pipe" | "GTA_SA_Pipe" | "GTAIV_Pipe" | "LANOIRE_Pipe"
        ) {
            return Err("invalid Rockstar launch pipe".into());
        }
        let material = text("material")?.as_bytes().to_vec();
        if material.len() != 640 || !material.iter().all(u8::is_ascii_hexdigit) {
            return Err("invalid launch material".into());
        }
        Some((pipe_name, material))
    } else {
        None
    };
    let session = config
        .get("session")
        .map(|value| -> Result<Session, Box<dyn std::error::Error>> {
            let account = value
                .get("accountId")
                .and_then(|v| v.as_str())
                .ok_or("missing SDK account")?
                .parse::<u64>()?;
            let identity = value
                .get("identity")
                .and_then(|v| v.as_str())
                .ok_or("missing SDK identity")?;
            let ticket = value
                .get("ticket")
                .and_then(|v| v.as_str())
                .ok_or("missing SDK ticket")?;
            let session = Session::new(account, identity.to_owned(), ticket.to_owned())?;
            Ok(if let Some(title) = value.get("titleId") {
                session.with_title(title.as_str().ok_or("invalid SDK title")?.to_owned())?
            } else {
                session
            })
        })
        .transpose()?;
    if legacy.is_none() && session.is_none() {
        return Err("missing launch protocol".into());
    }
    let root = std::fs::canonicalize(text("folder")?)?;
    let exe = std::fs::canonicalize(text("exe")?)?;
    let workdir = std::fs::canonicalize(text("workdir")?)?;
    if !exe.is_file()
        || !exe.starts_with(&root)
        || !workdir.starts_with(&root)
        || legacy.is_some()
            && !root.join("MTLX.dll").is_file()
            && !exe.parent().unwrap_or(&root).join("MTLX.dll").is_file()
    {
        return Err("invalid Rockstar game path".into());
    }
    if let Some(index) =
        std::env::args().position(|arg| arg.eq_ignore_ascii_case("-launchTitleInFolder"))
    {
        let folder = std::env::args()
            .nth(index + 1)
            .ok_or("missing game folder")?;
        if std::fs::canonicalize(folder)? != root {
            return Err("Rockstar launch folder mismatch".into());
        }
    }
    let args = config
        .get("args")
        .and_then(|value| value.as_array())
        .ok_or("missing game arguments")?;
    let args: Result<Vec<&str>, _> = args
        .iter()
        .map(|value| value.as_str().ok_or("invalid game argument"))
        .collect();
    log("launch handoff accepted");
    let legacy = legacy
        .map(|(name, material)| {
            let terminated = matches!(name.as_str(), "GTAIV_Pipe" | "LANOIRE_Pipe");
            Listener::new(&name, Duration::from_secs(90))
                .map(|listener| (listener, material, terminated))
        })
        .transpose()?;
    let instance = std::process::id();
    let first = if session.is_some() { Some(Listener::new("chrome.rgsc_gameinst_0", Duration::from_secs(90))?) } else { None };
    let mut identity_listeners = Vec::new();
    let mut identity_names = Vec::new();
    if session.is_some() {
        identity_names = dgrockstar::identity::title_pipe_names(&exe)?;
        for name in &identity_names {
            identity_listeners.push(Listener::new(name, Duration::from_secs(90))?);
        }
    }
    log(&format!(
        "launcher pipes created, identity: {}",
        if identity_names.is_empty() {
            "none".to_owned()
        } else {
            identity_names.join(", ")
        }
    ));
    let args = args?;
    // BattlEye's own program starts the game, when the app has brought what BattlEye needs here.
    let guard = std::env::var_os("PROTON_BATTLEYE_RUNTIME")
        .filter(|_| !args.iter().any(|arg| arg.eq_ignore_ascii_case("-nobattleye")))
        .and_then(|_| Some(exe.with_file_name(format!("{}_BE.exe", exe.file_stem()?.to_str()?))))
        .filter(|path| path.is_file());
    log(&format!("BattlEye: {}", if guard.is_some() { "starts the game" } else { "off" }));
    let mut command = std::process::Command::new(guard.as_ref().unwrap_or(&exe));
    command.current_dir(workdir).args(args);
    let mut child = command.spawn()?;
    let pid = child.id();
    let from: Option<std::path::PathBuf> = guard.map(|_| exe);
    log("game process started");
    let (found, sdk_listener) = std::sync::mpsc::channel();
    if session.is_some() {
        for (name, listener) in [("0", first), ("pid", Listener::new(&format!("chrome.rgsc_gameinst_{pid}"), Duration::from_secs(90)).ok())] {
            let found = found.clone();
            if let Some(listener) = listener { std::thread::spawn(move || { let r = listener.accept(); log(&format!("SDK pipe {name}: {}", if r.is_ok() { "connected" } else { "nobody" })); if r.is_ok() { let _ = found.send(r); } }); }
        }
    }
    for listener in identity_listeners {
        let from = from.clone();
        std::thread::spawn(move || {
            let serve = || -> std::io::Result<()> {
                let mut pipe = listener.accept()?.with_deadline(Duration::from_secs(90));
                if !pipe.is_from(pid, from.as_deref())? {
                    return Err(std::io::Error::new(
                        std::io::ErrorKind::PermissionDenied,
                        "unexpected launcher identity client",
                    ));
                }
                let reply = dgrockstar::identity::exchange(&mut pipe)?;
                pipe.write_all(&reply)?;
                log("launcher identity challenge complete");
                pipe = pipe.with_timeout(Duration::from_secs(86400));
                let mut progress = [0; 4096];
                while matches!(pipe.read(&mut progress), Ok(size) if size > 0) {}
                Ok(())
            };
            if let Err(error) = serve() {
                log(&format!("launcher identity exchange ended: {error}"));
            }
        });
    }
    let (result, handshake) = std::sync::mpsc::sync_channel(1);
    std::thread::spawn(move || {
        let serve = || -> std::io::Result<()> {
            let mut legacy_authenticated = false;
            if let Some((listener, material, terminated)) = legacy {
                let mut pipe = listener.accept()?;
                log("legacy launcher pipe connected");
                if !pipe.is_from(pid, from.as_deref())? {
                    return Err(std::io::Error::new(
                        std::io::ErrorKind::PermissionDenied,
                        "unexpected Rockstar pipe client",
                    ));
                }
                let request = Frame::read(&mut pipe, Length::Total)?;
                if request.tag != *b"COLE" || !request.payload.is_empty() {
                    return Err(std::io::Error::new(
                        std::io::ErrorKind::InvalidData,
                        "unexpected Rockstar greeting",
                    ));
                }
                Frame {
                    tag: *b"DUNN",
                    payload: material,
                    nul_terminated: terminated,
                }
                .write(
                    &mut pipe,
                    if terminated {
                        Length::Total
                    } else {
                        Length::Body
                    },
                )?;
                log("legacy launcher handshake complete");
                legacy_authenticated = true;
            }
            if let Some(session) = session {
                let came = sdk_listener.recv_timeout(Duration::from_secs(90)).unwrap_or_else(|_| Err(std::io::Error::new(std::io::ErrorKind::TimedOut, "nobody asked for the sign-in")));
                let Some(pipe) = sdk_connection(came, legacy_authenticated)? else {
                    log("SDK pipe unused after legacy launcher handshake");
                    return Ok(());
                };
                let mut pipe = pipe.with_deadline(Duration::from_secs(90));
                if !pipe.is_from(pid, from.as_deref())? {
                    return Err(std::io::Error::new(
                        std::io::ErrorKind::PermissionDenied,
                        "unexpected Rockstar SDK client",
                    ));
                }
                Message::hello(instance).write(&mut pipe)?;
                let mut authenticated = false;
                let mut seen = std::collections::HashSet::new();
                loop {
                    let request = match Message::read(&mut pipe) {
                        Ok(request) => request,
                        Err(_) if authenticated => return Ok(()),
                        Err(error) => return Err(error),
                    };
                    let responses = session.respond(&request)?;
                    // Which kinds are asked for, once each; nothing of what is in them, as players pass this log on.
                    if seen.insert(request.kind) { log(&format!("SDK asks {:#x}, {} answers", request.kind, responses.len())); }
                    let sends_login = request.kind == 0x40000;
                    for response in responses {
                        response.write(&mut pipe)?;
                    }
                    if sends_login && !authenticated {
                        authenticated = true;
                        pipe = pipe.with_timeout(Duration::from_secs(86400));
                        log("SDK login sent");
                        let _ = result.send(Ok(()));
                    }
                }
            }
            Ok(())
        };
        let outcome = serve();
        if let Err(error) = &outcome {
            log(&format!("launcher handshake failed: {error}"));
        }
        let _ = result.send(outcome);
    });
    let code = wait_for_game(&mut child, handshake)?.code().unwrap_or(1);
    log(&format!("game exited with code {code}"));
    Ok(code)
}

fn main() {
    #[cfg(windows)]
    let code = match run() {
        Ok(code) => code,
        Err(error) => {
            log(&format!("launch failed: {error}"));
            eprintln!("Rockstar launch failed: {error}");
            1
        }
    };
    #[cfg(not(windows))]
    let code = 1;
    std::process::exit(code);
}
