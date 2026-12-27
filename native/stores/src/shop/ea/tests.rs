use super::*;
use super::super::testing::{Box as Kept, Quiet};
use super::super::web::{serve, Answer, Asked};

fn free() -> u16 { std::net::TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port() }

/// EA's servers.
fn ea(r: Asked, seen: &Mutex<Vec<String>>) -> Answer {
    let (body, path) = (r.text(), r.path.clone());
    seen.lock().unwrap().push(format!("{} {} {}", r.method, path.split('?').next().unwrap(), if path.contains("persistedQuery") { "known" } else { "" }));
    if path.starts_with("accounts.ea.com/connect/token") {
        if body.contains("refresh_token=gone") { return Answer { code: 400, headers: vec![], body: b"{\"error\":\"invalid_grant\"}".to_vec() }; }
        let (a, r) = if body.contains("grant_type=refresh_token") { ("jwt2", "r2") } else { assert!(body.contains("code=C0") && body.contains("code_verifier=")); ("jwt1", "r1") };
        return Answer::json(json!({ "access_token": a, "refresh_token": r, "expires_in": 3600 }));
    }
    if path.starts_with("accounts.ea.com/connect/auth") {
        assert!(path.contains("access_token=jwt") && path.contains("pc_sign="));
        return Answer::code(302).with("Location", if path.contains("response_type=token") { "qrc:/html/login_successful.html#access_token=opaque&x=1" } else { "qrc:/html/login_successful.html?code=forgame" });
    }
    if path.starts_with("service-aggregation-layer") {
        assert!(r.header("authorization").unwrap().starts_with("Bearer jwt"));
        // The first way is not known to this server.
        if r.method == "GET" { return Answer::json(json!({ "errors": [{ "message": "PersistedQueryNotFound" }] })); }
        assert!(body.contains("query GetUserPlayer"));
        return Answer::json(json!({ "data": { "me": { "pd": "100", "player": { "psd": "200", "displayName": "Ann", "uniqueName": "ann_1" } } } }));
    }
    if path.starts_with("proxy.novafusion.ea.com/licenses") {
        if path.contains("contentId=777") { return Answer { code: 403, headers: vec![], body: b"<error><failure cause=\"CG_LIMIT_EXCEEDED\"/></error>".to_vec() }; }
        if !path.contains("contentId=71628") { return Answer { code: 409, headers: vec![], body: b"<error code=\"VALIDATION_FAILED\"><failure cause=\"NOT_ENTITLED\" field=\"userId\" value=\"1\"/></error>".to_vec() }; }
        assert!(path.contains("ea_eadmtoken=jwt"));
        return Answer::ok(code::licence_seal(licence::tests::TEXT.as_bytes())).with("X-Signature", "c2ln");
    }
    Answer::code(404)
}

fn shop(kept: Value) -> (Ea, Arc<Kept>, Arc<Mutex<Vec<String>>>) {
    let (vault, seen) = (Arc::new(Kept(Mutex::new(kept))), Arc::new(Mutex::new(vec![])));
    let s = seen.clone();
    let mut me = Account::new(vault.clone());
    me.web = serve(move |r| ea(r, &s));
    (Ea { me: Arc::new(me), port: free(), live: Default::default(), skies: Default::default(), book: Default::default() }, vault, seen)
}
fn signed_in() -> Value { json!({ "access": "jwt0", "refresh": "r0", "until": millis() + 3_000_000, "user": "100", "persona": "200", "name": "ann_1", "device": "ab" }) }

#[test]
fn signing_in_and_staying_in() {
    let (s, vault, seen) = shop(json!({}));
    assert_eq!(s.account(), None);
    let SignIn::Web { url, .. } = s.sign_in() else { panic!() };
    assert!(url.contains("accounts.ea.com/connect/auth?client_id=JUNO_PC_CLIENT") && url.contains("code_challenge="));
    assert!(!s.signed("https://signin.ea.com/p/juno/login?x=1", None).unwrap());
    assert!(s.signed("qrc:///html/login_successful.html?error=1", None).is_err());
    assert!(s.signed("qrc:///html/login_successful.html?code=C0", None).unwrap());
    assert_eq!(s.account().as_deref(), Some("ann_1"));
    assert_eq!(seen.lock().unwrap()[1..], ["GET service-aggregation-layer.juno.ea.com/graphql known", "POST service-aggregation-layer.juno.ea.com/graphql "]);
    assert_eq!(s.me.token().unwrap(), "jwt1");
    // An old pass is changed for a new one, and the new key for the next time is kept.
    vault.0.lock().unwrap()["until"] = json!(1);
    assert_eq!((s.me.token().unwrap().as_str(), vault.0.lock().unwrap()["refresh"].as_str()), ("jwt2", Some("r2")));
    vault.0.lock().unwrap()["until"] = json!(1);
    vault.0.lock().unwrap()["refresh"] = json!("gone");
    assert_eq!(s.me.token(), Err(Wrong::SignedOut));
    s.sign_out();
    assert_eq!(s.account(), None);
}

fn machine_of(prefix: &Path) { std::fs::write(prefix.join("ea-machine.json"), json!({ "key": "w/f", "board": "Wine", "bios": "b", "installed": "i", "system": "s", "volume": "v", "host": "h", "vendor": "V", "eax": "1", "edx": "2", "ecx": "3" }).to_string()).unwrap(); }

#[test]
fn a_game_starts_and_is_answered() {
    let (s, _, _) = shop(signed_in());
    let d = game::tests::game("ea-start");
    std::fs::create_dir_all(d.join("Core")).unwrap();
    std::fs::write(d.join("Core/Activation.dll"), "x").unwrap();
    std::fs::write(d.join("NFS13.exe"), "x").unwrap();
    let p = d.join("windows");
    std::fs::create_dir_all(p.join("drive_c")).unwrap();
    let args = json!({ "folder": d, "exe": d.join("NFS13.exe"), "prefix": p, "language": "german", "machine": "w/f", "log": d.join("ea.log") });
    assert_eq!(s.more("game", &args, &Quiet::default()).unwrap(), json!(d));
    assert!(s.more("ask", &args, &Quiet::default()).unwrap().as_str().unwrap().ends_with("ask.bat"));
    machine_of(&p);
    assert_eq!(s.more("ask", &args, &Quiet::default()).unwrap(), Value::Null);
    let r = s.more("begin", &args, &Quiet::default()).unwrap();
    let env: std::collections::HashMap<String, String> = serde_json::from_value::<Vec<(String, String)>>(r["env"].clone()).unwrap().into_iter().collect();
    assert_eq!((env["EAGenericAuthToken"].as_str(), env["EALaunchUserAuthToken"].as_str(), env["ContentId"].as_str(), env["EALicenseToken"].as_str(), env["EALaunchEAID"].as_str()), ("jwt0", "opaque", "71628", "OFB-EAST:46851", "ann_1"));
    assert_eq!((env["EALsxPort"].as_str(), env["OriginSessionKey"].len(), env.len()), (s.port.to_string().as_str(), 36, 23));
    assert!(p.join("drive_c/ProgramData/Electronic Arts/EA Services/License/71628.dlf").is_file() && p.join("drive_c/Program Files (x86)/Origin/Origin.exe").is_file());
    assert!(r["registry"].as_array().unwrap().len() > 10);
    let (mut g, _) = lsx::tests::Game::greet(s.port, "71628");
    assert_eq!(g.ask("<GetProfile/>").attr("Persona"), "ann_1");
    assert_eq!(g.ask("<GetAuthToken/>").attr("value"), "opaque");
    assert_eq!(g.ask("<GetAuthCode ClientId=\"NFS\"/>").attr("value"), "forgame");
    assert_eq!(g.ask("<RequestLicense RequestTicket=\"t\" TicketEngine=\"d\"/>").attr("License"), "tok");
    s.more("ended", &json!({}), &Quiet::default()).unwrap();
    let log = std::fs::read_to_string(d.join("ea.log")).unwrap();
    assert!(log.contains("licence for 71628") && log.contains("no licence for 71530") && log.contains("asks GetProfile"), "{log}");
    for secret in ["jwt0", "opaque", "forgame", "ann_1", "tok"] { assert!(!log.contains(secret), "{secret} in {log}"); }
}

#[test]
fn what_keeps_a_game_from_starting() {
    let (s, _, _) = shop(json!({}));
    let d = game::tests::game("ea-refused");
    let p = d.join("windows");
    std::fs::create_dir_all(p.join("drive_c")).unwrap();
    machine_of(&p);
    let args = json!({ "folder": d, "exe": d.join("a.exe"), "prefix": p, "language": "en-US", "machine": "w/f" });
    let begin = |s: &Ea| s.more("begin", &args, &Quiet::default());
    assert_eq!(begin(&s), Err(Wrong::SignedOut));
    // A game of another account: only the extras of it have a number we know here.
    let (s, _, _) = shop(signed_in());
    std::fs::create_dir_all(d.join("Core")).unwrap();
    std::fs::write(d.join("Core/Activation.dll"), "x").unwrap();
    let f = d.join("__Installer/installerdata.xml");
    std::fs::write(&f, std::fs::read_to_string(&f).unwrap().replace("71628", "555")).unwrap();
    assert_eq!(begin(&s), Err(says("This EA account does not own the game")));
    assert!(s.live.lock().unwrap().is_none());
    std::fs::write(&f, std::fs::read_to_string(&f).unwrap().replace("71530", "777")).unwrap();
    assert_eq!(begin(&s), Err(says("EA allows no more devices today. Try again tomorrow")));
    // Without an activation there is nothing to ask a licence for.
    std::fs::remove_dir_all(d.join("Core")).unwrap();
    assert!(begin(&s).is_ok() && s.live.lock().unwrap().is_some());
    assert_eq!(s.more("game", &json!({ "exe": "/nowhere/a.exe" }), &Quiet::default()), Ok(Value::Null));
}

// ---- saves

const RULES: &str = "<saveFileCriteria><include order=\"1\">%SAVED_GAMES%/Studio/Game/*.sav</include></saveFileCriteria>";

/// EA's cloud: files by their address, and how often it was locked and freed.
#[derive(Default)]
struct Cloudy { files: std::collections::BTreeMap<String, Vec<u8>>, locks: (u32, u32) }
fn cloudy(r: Asked, base: &str, c: &Mutex<Cloudy>) -> Answer {
    let mut c = c.lock().unwrap();
    if r.path.starts_with("service-aggregation-layer") {
        if r.method == "GET" { return Answer::json(json!({ "errors": [1] })); }
        assert!(r.text().contains("getLegacyCatalogDefs") && r.text().contains("OFB-EAST:46851"));
        return Answer::json(json!({ "data": { "legacyOffers": [{ "offerId": "x", "primaryMasterTitleId": "9", "cloudSaveConfigurationOverride": null }, { "offerId": "OFB-EAST:46851", "primaryMasterTitleId": "7", "multiplayerId": null, "cloudSaveConfigurationOverride": RULES }] } }));
    }
    if let Some(name) = r.path.strip_prefix("s3/") {
        assert_eq!(r.header("x-signed"), if name == "manifest.xml" && r.method == "GET" { None } else { Some("yes") });
        if r.method == "PUT" { c.files.insert(name.into(), r.body.clone()); return Answer::code(200); }
        return c.files.get(name).map_or(Answer::code(404), |b| Answer::ok(b.clone()));
    }
    let path = r.path.strip_prefix("cloudsync.juno.ea.com/lock/").unwrap();
    assert_eq!(r.header("x-origin-authtoken"), Some("jwt0"));
    if path == "delete/100" { c.locks.1 += 1; return Answer::code(200); }
    if path == "authorize/100" {
        assert_eq!(r.header("x-origin-sync-lock"), Some("L"));
        let mut all = vec![];
        let x = xml::read(&r.text()).unwrap();
        x.all("request", &mut all);
        return Answer::ok(format!("<requests>{}</requests>", all.iter().map(|q| format!("<request id=\"{}\"><url>{base}s3/{}</url><headers><header key=\"x-signed\" value=\"yes\"/></headers></request>", q.attr("id"), q.of("resource"))).collect::<String>()));
    }
    // This one has its saves under the second kind of name.
    let there = c.files.contains_key("manifest.xml");
    if path.starts_with("read/") && !(path == "read/100/7_7" && there) { return Answer::code(404); }
    assert!(path == "read/100/7_7" || path == if there { "write/100/7_7" } else { "write/100/7_" }, "{path}");
    c.locks.0 += 1;
    Answer::ok(format!("<sync><manifest>{base}s3/manifest.xml</manifest></sync>")).with("X-Origin-Sync-Lock", "L")
}

#[test]
fn saves_go_to_ea_and_come_back() {
    let sky = Arc::new(Mutex::new(Cloudy::default()));
    let (c, base) = (sky.clone(), Arc::new(Mutex::new(String::new())));
    let b = base.clone();
    let mut me = Account::new(Arc::new(Kept(Mutex::new(signed_in()))));
    me.web = serve(move |r| cloudy(r, &b.lock().unwrap().clone(), &c));
    *base.lock().unwrap() = me.web.clone();
    let s = Ea { me: Arc::new(me), port: free(), live: Default::default(), skies: Default::default(), book: Default::default() };
    let d = game::tests::game("ea-saves");
    let (a, b) = (d.join("one"), d.join("two"));
    let saves = |p: &Path| p.join("drive_c/users/xuser/Saved Games/Studio/Game");
    let go = |what: &str, p: &Path, seen: &Value| super::super::call(&s, what, &json!({ "app": "42", "folder": d, "exe": d.join("a.exe"), "prefix": p, "language": "en-US", "seen": seen }), &Quiet::default());
    for p in [&a, &b] { std::fs::create_dir_all(p.join("drive_c")).unwrap(); }
    assert_eq!(go("cloud_look", &a, &Value::Null).unwrap()["verdict"], "same");
    // The first save of all.
    std::fs::create_dir_all(saves(&a)).unwrap();
    std::fs::write(saves(&a).join("Slot 1 & 2.sav"), "first").unwrap();
    std::fs::write(saves(&a).join("log.txt"), "no save").unwrap();
    let r = go("cloud_look", &a, &Value::Null).unwrap();
    assert_eq!(r["verdict"], "up");
    let seen = go("cloud_up", &a, &Value::Null).unwrap()["seen"].clone();
    assert_eq!(go("cloud_look", &a, &seen).unwrap()["verdict"], "same");
    { let c = sky.lock().unwrap(); let m = String::from_utf8(c.files["manifest.xml"].clone()).unwrap(); assert!(c.files.len() == 2 && m.contains("%SAVED_GAMES%/Studio/Game/Slot 1 &amp; 2.sav</localName>") && m.matches("<snapshot>").count() == 1 && !m.contains("log.txt"), "{m}"); }
    // Another device gets it, in the folder as it is written there.
    std::fs::create_dir_all(b.join("drive_c/users/xuser/Saved Games/STUDIO")).unwrap();
    assert_eq!(go("cloud_look", &b, &Value::Null).unwrap()["verdict"], "down");
    let there = go("cloud_down", &b, &Value::Null).unwrap()["seen"].clone();
    let at = b.join("drive_c/users/xuser/Saved Games/STUDIO/Game/Slot 1 & 2.sav");
    assert_eq!(std::fs::read(&at).unwrap(), b"first");
    // It plays on, and the first one gets that.
    std::fs::write(&at, "second").unwrap();
    assert_eq!(go("cloud_look", &b, &there).unwrap()["verdict"], "up");
    go("cloud_up", &b, &there).unwrap();
    assert_eq!(go("cloud_look", &a, &seen).unwrap()["verdict"], "down");
    let seen = go("cloud_down", &a, &seen).unwrap()["seen"].clone();
    assert_eq!(std::fs::read(saves(&a).join("Slot 1 & 2.sav")).unwrap(), b"second");
    assert_eq!(String::from_utf8(sky.lock().unwrap().files["manifest.xml"].clone()).unwrap().matches("<snapshot>").count(), 2);
    // Damaged on the way: the old save stays.
    let name = sky.lock().unwrap().files.keys().find(|k| k.starts_with("content/6-")).unwrap().clone();
    sky.lock().unwrap().files.insert(name, b"broken".to_vec());
    assert_eq!(go("cloud_down", &a, &seen), Err(says("A save arrived damaged")));
    assert_eq!(std::fs::read(saves(&a).join("Slot 1 & 2.sav")).unwrap(), b"second");
    let l = sky.lock().unwrap().locks;
    assert!(l.0 > 5 && l.0 == l.1, "every lock is given back: {l:?}");
}
