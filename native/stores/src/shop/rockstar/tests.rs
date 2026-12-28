use super::super::testing::{folder, Box as Kept, Quiet};
use super::super::web::{serve, Answer, Asked};
use super::super::{SignIn, Wrong};
use super::*;
use std::sync::Mutex;

const TICKET: &str = r#"<?xml version="1.0"?><Response ms="1" xmlns="CreateTicketResponse"><Status>1</Status><Ticket>T#</Ticket><SessionKey>k</SessionKey><SecsUntilExpiration>86399</SecsUntilExpiration><PlayerAccountId>7</PlayerAccountId>
<ScAuthToken>secret</ScAuthToken><Services Count="1"><S Id="a" AccessToken="secret">x &amp; y</S></Services><RockstarAccount><RockstarId>4242</RockstarId><Nickname>ann_1</Nickname><Email>a@b.c</Email><LoginGuid>secret</LoginGuid></RockstarAccount></Response>"#;

fn rockstar(r: Asked, seen: &Mutex<Vec<String>>) -> Answer {
    let (path, body) = (r.path.clone(), r.text());
    let n = { let mut s = seen.lock().unwrap(); s.push(path.split('?').next().unwrap().to_string()); s.len() };
    if path.starts_with("gateway") {
        if !path.contains("code=c%2B1") { return Answer::code(401); }
        assert!(path.contains("fingerprint=%7B%22fp%22%3A%7B") && path.contains("volume_serial"), "{path}");
        return Answer::json(json!({ "ScAuthToken": "sc", "RememberedMachineToken": "m", "LoginGuid": null }));
    }
    if path.ends_with("CreateTicketScAuthToken2") {
        assert!(body.contains("platformName=pcros") && r.header("scs-mfamachinefingerprint").unwrap().contains("DIRECTGAMES"));
        if !body.contains("scAuthToken=sc&") { return Answer::ok("<Response><Status>0</Status><Error Code=\"AuthenticationFailed\" CodeEx=\"ScAuthToken\"/></Response>"); }
        assert!(body.contains("rememberedMachineToken=m"));
        return Answer::ok(TICKET.replace('#', &n.to_string()));
    }
    if path.ends_with("GetAppsAndPackages") {
        if body.contains("ticket=old") { return Answer::ok("<Response><Status>0</Status><Error Code=\"AuthenticationFailed\" CodeEx=\"Ticket\"/></Response>"); }
        return Answer::ok("<Response><Status>1</Status><Packages><PackageJson>{\"title\":\"gta5\",\"isFeatured\":false}</PackageJson><PackageJson>{\"title\":\"rdr2\",\"isFeatured\":true}</PackageJson><PackageJson>{&quot;title&quot;:&quot;gta5&quot;}</PackageJson></Packages></Response>");
    }
    Answer::code(404)
}

fn shop(name: &str, kept: Value) -> (Rockstar, Arc<Kept>, Arc<Mutex<Vec<String>>>) {
    let (vault, seen) = (Arc::new(Kept(Mutex::new(kept))), Arc::new(Mutex::new(vec![])));
    let s = seen.clone();
    let web = serve(move |r| rockstar(r, &s));
    (Rockstar { me: Arc::new(Account::at(vault.clone(), &web, folder(name).join("who.json"))) }, vault, seen)
}

const DONE: &str = "https://signin.rockstargames.com/directgames/?code=c%2B1";

#[test]
fn the_user_signs_in_on_rockstars_page() {
    let (s, vault, seen) = shop("rs-in", Value::Null);
    assert_eq!(s.account(), None);
    let SignIn::Asked { url, script } = s.sign_in() else { panic!() };
    assert!(url.starts_with("https://signin.rockstargames.com/") && script.contains(&format!("location.href !== \"{url}\"")) && !script.contains('@'));
    // The page itself, and pages of others, are no sign-in.
    for u in [url.as_str(), "https://signin.rockstargames.com/signin/user-form?cid=launcher", "https://evil.example/directgames/?code=c%2B1"] { assert_eq!(s.signed(u, None), Ok(false)); }
    assert!(seen.lock().unwrap().is_empty());
    // The same address is told more than once, but a code is good for one use.
    assert_eq!((s.signed(DONE, None), s.signed(DONE, None)), (Ok(true), Ok(true)));
    assert_eq!(*seen.lock().unwrap(), ["gateway", "services/auth.asmx/CreateTicketScAuthToken2"]);
    assert_eq!(s.account().as_deref(), Some("ann_1"));
    let t = s.me.ticket().unwrap();
    assert_eq!((t.ticket.as_str(), t.user.as_str(), t.mail.as_str()), ("T2", "4242", "a@b.c"));
    assert_eq!(seen.lock().unwrap().len(), 2, "the ticket is still good");
    assert_eq!(vault.0.lock().unwrap()["token"], "sc");
    s.sign_out();
    assert_eq!((s.account(), s.me.ticket()), (None, Err(Wrong::SignedOut)));
}

#[test]
fn a_sign_in_that_does_not_work_leaves_nobody() {
    let (s, _, _) = shop("rs-no", Value::Null);
    assert!(matches!(s.signed("https://signin.rockstargames.com/directgames/?code=bad", None), Err(Wrong::Says(t)) if t.contains("401")));
    assert!(s.signed("https://signin.rockstargames.com/directgames/?left=1", None).is_err());
    assert_eq!(s.account(), None);
}

#[test]
fn the_computer_stays_the_same() {
    let (s, _, _) = shop("rs-who", Value::Null);
    let a = s.me.who();
    s.sign_out();
    assert_eq!((s.me.who(), a["volume_serial"].as_str().unwrap().len(), a["cpu_info"].as_str().unwrap().len()), (a.clone(), 8, 16));
    let other = Account::at(Arc::new(Kept::default()), "http://x/", s.me.kept.clone().unwrap());
    assert_eq!(other.who(), a);
}

#[test]
fn a_ticket_that_has_gone_bad_is_replaced_once() {
    let (s, _, seen) = shop("rs-old", json!({ "token": "sc", "machine": "m", "ticket": "old", "until": u64::MAX }));
    assert_eq!(s.more("titles", &Value::Null, &Quiet::default()), Ok(json!(["gta5"])));
    assert_eq!(seen.lock().unwrap().len(), 3);
    let (s, _, _) = shop("rs-gone", json!({ "token": "gone", "ticket": "old", "until": u64::MAX }));
    assert_eq!(s.more("titles", &Value::Null, &Quiet::default()), Err(Wrong::SignedOut));
}

#[test]
fn the_game_gets_nothing_that_opens_the_account() {
    let (s, _, _) = shop("rs-game", json!({ "token": "sc", "machine": "m" }));
    let g = s.me.ticket().unwrap().game;
    assert!(!g.contains("secret"), "{g}");
    let n = super::super::ea::xml::read(&g).unwrap();
    assert_eq!((n.of("Ticket"), n.of("SessionKey"), n.child("RockstarAccount").unwrap().of("RockstarId"), n.child("Services").unwrap().of("S")), ("T1", "k", "4242", "x & y"));
}
