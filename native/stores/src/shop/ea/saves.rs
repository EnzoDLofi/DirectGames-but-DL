//! EA's cloud saves. A game's save there is a list (manifest.xml) with the files beside it; reading and writing
//! need a lock, and every transfer an address signed for it. The format is DroidDeck's `EaCloud` and
//! `EaSaveRules` (GPL-3.0), found out from EA's own program and proven with it on both ends.

use super::account::{millis, AGENT};
use super::super::http::{client, refusal, send};
use super::super::sync::Rules;
use super::super::{find, says, text, Cloud, CloudFile, Place, Res, Start, Wrong};
use super::xml::{esc, read, Node};
use super::{code, game, Account, Ea};
use crate::{base64, md5_small::md5};
use serde_json::json;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::time::UNIX_EPOCH;

pub const CATALOG: (&str, &str) = ("getLegacyCatalogDefs", include_str!("getLegacyCatalogDefs.gql"));
const NOBODY: &str = "{00000000-0000-0000-0000-000000000000}";

/// What is known of a game's corner of the cloud, by the number the app has for the game.
#[derive(Debug, Clone, Default)]
pub struct Sky {
    /// The names it may have there; EA's program has used three kinds.
    keys: Vec<String>,
    /// The one that is there, once looked.
    key: Option<String>,
    /// Beginning of all names ("%SAVED_GAMES%/Studio/Game/"), and its folder here.
    base: String,
    folder: PathBuf,
    rules: Rules,
    /// What was listed last: our name, EA's address and checksum.
    files: HashMap<String, (String, String)>,
}

#[derive(Debug, Clone, Default, PartialEq)]
struct Entry { size: u64, href: String, md5: String, created: String, modified: String, name: String }
#[derive(Debug, Clone, Default, PartialEq)]
struct Manifest { lineage: String, files: Vec<Entry>, snapshots: Vec<String> }

struct Ask<'a> { verb: &'a str, what: &'a str, md5: Option<&'a str>, kind: Option<&'a str> }

fn hexed(sum: &str) -> Option<String> { base64::decode(sum.trim()).filter(|b| b.len() == 16).map(|b| code::hex(&b)) }
fn slashes(p: &str) -> String { p.replace('\\', "/") }

/// EA puts two Z behind its times.
fn stamp(ms: i64) -> String {
    let s = ms.div_euclid(1000);
    let (y, m, d) = code::date(s.div_euclid(86_400));
    let s = s.rem_euclid(86_400);
    format!("{y:04}-{m:02}-{d:02}T{:02}:{:02}:{:02}ZZ", s / 3600, s / 60 % 60, s % 60)
}

fn time(t: &str) -> i64 {
    let n: Vec<i64> = t.trim_end_matches('Z').split(['-', 'T', ':', '.']).map_while(|p| p.parse().ok()).collect();
    let [y, m, d, h, min, s, ..] = n[..] else { return 0 };
    if !(1..=12).contains(&m) { return 0; }
    let (y, m) = if m <= 2 { (y - 1, m + 9) } else { (y, m - 3) };
    let era = y.div_euclid(400);
    let days = era * 146_097 + { let y = y - era * 400; y * 365 + y / 4 - y / 100 + (153 * m + 2) / 5 + d - 1 } - 719_468;
    (days * 86_400 + h * 3600 + min * 60 + s) * 1000
}

fn parse(t: &str) -> Res<Manifest> {
    let bad = || says("EA's list of saves is not whole");
    let x = read(t).filter(|n| n.name == "manifest").ok_or_else(bad)?;
    let files = x.nodes.iter().filter(|n| n.name == "file").filter_map(|f| f.nodes.iter().rfind(|n| n.name == "localName").map(|l| Entry { size: f.attr("size").parse().unwrap_or(0), href: f.attr("href").into(), md5: f.attr("md5").into(), created: l.attr("created").into(), modified: l.attr("lastModified").into(), name: l.text.clone() })).collect();
    Ok(Manifest { lineage: Some(x.attr("lineage")).filter(|l| !l.is_empty()).unwrap_or(NOBODY).into(), files, snapshots: x.nodes.iter().filter(|n| n.name == "snapshot").map(|n| n.text.clone()).collect() })
}

fn write(m: &Manifest) -> String {
    let mut o = format!("<manifest xmlns=\"http://origin.com/cloudsaves/manifest\" lineage=\"{}\">\n", esc(&m.lineage));
    for f in &m.files { o += &format!(" <file size=\"{}\" href=\"{}\" md5=\"{}\">\n  <localName created=\"{}\" lastModified=\"{}\">{}</localName>\n </file>\n", f.size, esc(&f.href), esc(&f.md5), esc(&f.created), esc(&f.modified), esc(&f.name)); }
    for s in &m.snapshots { o += &format!(" <snapshot>{}</snapshot>\n", esc(s)); }
    o + "</manifest>\n"
}

/// EA's program knows a state of the saves by this: the checksum over the files' checksums in ascending order. It
/// looks at nothing else, so without a new one it would take ours for unchanged and put its own saves over them.
fn snapshot(files: &[Entry]) -> Option<String> {
    let mut all = files.iter().map(|f| base64::decode(f.md5.trim()).filter(|b| b.len() == 16)).collect::<Option<Vec<_>>>()?;
    all.sort();
    Some(base64::encode(&md5(&all.concat())))
}

/// The folder in the game's Windows that the beginning of the names means.
fn folder(base: &str, start: &Start) -> Option<PathBuf> {
    let (word, rest) = base.strip_prefix('%')?.split_once('%')?;
    let home = start.drive_c().join("users/xuser");
    let mut at = match word.to_lowercase().as_str() {
        "saved_games" | "savedgames" => home.join("Saved Games"),
        "documents" => home.join("Documents"),
        "localappdata" => home.join("AppData/Local"),
        "locallowappdata" => home.join("AppData/LocalLow"),
        "appdata" => home.join("AppData/Roaming"),
        "programdata" => start.drive_c().join("ProgramData"),
        "userprofile" => home,
        "installdir" | "install" => start.folder.clone(),
        _ => return None,
    };
    for p in rest.split('/').filter(|p| !p.is_empty()) {
        if p == ".." || p == "." { return None; }
        at = find(&at, p).unwrap_or_else(|| at.join(p));
    }
    Some(at)
}

/// A name in the cloud as the files here are written, so that both sides compare.
fn as_here(root: &Path, name: &str) -> String {
    match find(root, name) { Some(p) => p.strip_prefix(root).ok().and_then(|p| p.to_str()).unwrap_or(name).into(), None => {
        // Only the folders may be there.
        let Some((dir, file)) = name.rsplit_once('/') else { return name.into() };
        format!("{}/{file}", as_here(root, dir))
    } }
}

/// Speaks with EA's cloud for one player.
struct Line<'a> { me: &'a Account, access: String, user: String }

impl Line<'_> {
    fn url(&self, rest: &str) -> String { format!("{}cloudsync.juno.ea.com/{rest}", self.me.web) }
    fn head(&self, r: reqwest::blocking::RequestBuilder) -> reqwest::blocking::RequestBuilder { r.header("User-Agent", AGENT).header("X-Origin-AuthToken", &self.access) }

    /// `how` works while we hold the lock. None = nothing of that name is there.
    fn locked<T>(&self, kind: &str, key: &str, how: impl FnOnce(&str, &str) -> Res<T>) -> Res<Option<T>> {
        let a = match send(self.head(client().post(self.url(&format!("lock/{kind}/{}/{key}", self.user)))).header("Content-Type", "application/xml").body(""))? { Ok(a) => a, Err(r) if r.code == 404 => return Ok(None), Err(r) => return Err(refusal(&r)) };
        let lock = a.headers().get("X-Origin-Sync-Lock").and_then(|h| h.to_str().ok()).map(String::from).ok_or_else(|| says("EA does not let us at the saves right now"))?;
        let done = a.text().map_err(|_| says("The connection broke off")).and_then(|body| how(&lock, &body));
        let _ = self.head(client().delete(self.url(&format!("lock/delete/{}", self.user)))).header("X-Origin-Sync-Lock", &lock).send();
        done.map(Some)
    }

    fn manifest(&self, body: &str) -> Res<Option<Manifest>> {
        let mut at = vec![];
        let x = read(body);
        if let Some(x) = &x { if x.name == "manifest" { at.push(x); } x.all("manifest", &mut at); }
        let Some(url) = at.iter().map(|n| n.text.trim()).find(|t| t.starts_with("http")) else { return Ok(None) };
        match send(client().get(url).header("User-Agent", AGENT))? { Ok(a) => parse(&a.text().map_err(|_| says("The connection broke off"))?).map(Some), Err(r) if r.code == 404 => Ok(None), Err(r) => Err(refusal(&r)) }
    }

    /// Addresses for transfers, each with the headers it was signed with.
    fn signed(&self, lock: &str, all: &[Ask]) -> Res<Vec<(String, Vec<(String, String)>)>> {
        let mut b = String::from("<requests>");
        for (i, a) in all.iter().enumerate() {
            b += &format!("<request id=\"{i}\"><verb>{}</verb><resource>{}</resource>", a.verb, esc(a.what));
            if let Some(m) = a.md5 { b += &format!("<md5>{m}</md5>"); }
            if let Some(k) = a.kind { b += &format!("<content-type>{k}</content-type>"); }
            b += "</request>";
        }
        b += "</requests>";
        let a = send(self.head(client().put(self.url(&format!("lock/authorize/{}", self.user)))).header("X-Origin-Sync-Lock", lock).header("Content-Type", "application/xml").body(b))?.map_err(|r| refusal(&r))?;
        let x = read(&a.text().map_err(|_| says("The connection broke off"))?).unwrap_or_default();
        let mut found: Vec<&Node> = vec![];
        x.all("request", &mut found);
        (0..all.len()).map(|i| {
            let r = found.iter().find(|r| r.attr("id") == i.to_string())?;
            let url = Some(r.of("url")).filter(|u| !u.is_empty())?.to_string();
            let mut h: Vec<&Node> = vec![];
            r.all("header", &mut h);
            Some((url, h.iter().map(|h| (h.attr("key").to_string(), h.attr("value").to_string())).filter(|h| !h.0.is_empty()).collect()))
        }).collect::<Option<Vec<_>>>().ok_or_else(|| says("EA did not sign all transfers"))
    }
}

fn with(mut r: reqwest::blocking::RequestBuilder, head: &[(String, String)]) -> reqwest::blocking::RequestBuilder { r = r.header("User-Agent", AGENT); for (k, v) in head { r = r.header(k, v); } r }

impl Ea {
    fn line(&self) -> Res<Line<'_>> {
        let access = self.me.token()?;
        let user = text(&self.me.read(), "user");
        if user.is_empty() { return Err(Wrong::SignedOut); }
        Ok(Line { me: &self.me, access, user })
    }
    fn sky(&self, app: &str) -> Res<Sky> { self.skies.lock().unwrap_or_else(|e| e.into_inner()).get(app).cloned().ok_or_else(|| says("This store keeps no saves")) }
    fn keep(&self, app: &str, sky: Sky) { self.skies.lock().unwrap_or_else(|e| e.into_inner()).insert(app.into(), sky); }
}

impl Cloud for Ea {
    fn places(&self, start: &Start) -> Res<Vec<Place>> {
        let Some(g) = game::folder(&start.exe).and_then(|f| game::look(&f, &start.language)) else { return Ok(vec![]) };
        let v = self.me.graph(&self.me.token()?, CATALOG, json!({ "offerIds": g.offers }))?;
        // All editions of a game keep their saves in the same place.
        for o in v["legacyOffers"].as_array().into_iter().flatten() {
            let (title, more) = (text(o, "primaryMasterTitleId"), text(o, "multiplayerId"));
            let Some(rules) = Rules::read(&text(o, "cloudSaveConfigurationOverride")).filter(|_| !title.is_empty()) else { continue };
            let Some(base) = rules.base() else { continue };
            let Some(folder) = folder(&base, start) else { continue };
            let keys = if more.is_empty() { vec![title.clone(), format!("{title}_{title}"), format!("{title}_")] } else { vec![format!("{title}_{more}")] };
            self.keep(&start.app, Sky { keys, key: None, base: base.clone(), folder: folder.clone(), rules: rules.clone(), files: HashMap::new() });
            return Ok(vec![Place { name: base, folder, patterns: vec![], deep: true, only: Some(rules) }]);
        }
        Ok(vec![])
    }

    fn list(&self, app: &str) -> Res<Vec<CloudFile>> {
        let (mut sky, line) = (self.sky(app)?, self.line()?);
        let mut there = None;
        for k in &sky.keys {
            if let Some(Some(m)) = line.locked("read", k, |_, body| line.manifest(body))? { there = Some((k.clone(), m)); break; }
        }
        sky.key = there.as_ref().map(|t| t.0.clone());
        sky.files.clear();
        let mut out = vec![];
        for e in there.map(|t| t.1.files).unwrap_or_default() {
            let path = slashes(&e.name);
            if !path.get(..sky.base.len()).is_some_and(|b| b.eq_ignore_ascii_case(&sky.base)) || !sky.rules.wants(&path) { continue; }
            let sum = hexed(&e.md5).ok_or_else(|| says("EA's list of saves is not whole"))?;
            let name = format!("{}{}", sky.base, as_here(&sky.folder, &path[sky.base.len()..]));
            if sky.files.insert(name.clone(), (e.href, sum)).is_some() { return Err(says("EA has two saves of the same name")); }
            out.push(CloudFile { name, modified: time(&e.modified), bytes: e.size });
        }
        self.keep(app, sky);
        Ok(out)
    }

    fn get(&self, app: &str, file: &CloudFile, to: &Path) -> Res<()> {
        let (sky, line) = (self.sky(app)?, self.line()?);
        let gone = || says("EA's saves have changed in the meantime");
        let ((href, sum), key) = (sky.files.get(&file.name).ok_or_else(gone)?, sky.key.as_ref().ok_or_else(gone)?);
        let data = line.locked("read", key, |lock, _| {
            let (url, head) = line.signed(lock, &[Ask { verb: "GET", what: href, md5: None, kind: None }])?.remove(0);
            Ok(send(with(client().get(url), &head))?.map_err(|r| refusal(&r))?.bytes().map_err(|_| says("The connection broke off"))?)
        })?.ok_or_else(gone)?;
        if code::hex(&md5(&data)) != *sum { return Err(says("A save arrived damaged")); }
        Ok(std::fs::write(to, &data)?)
    }

    fn put(&self, app: &str, files: &[(String, PathBuf)]) -> Res<()> {
        let (sky, line) = (self.sky(app)?, self.line()?);
        // With nothing there yet EA's program makes one under the last name.
        let key = sky.key.as_ref().or(sky.keys.last()).ok_or_else(|| says("This store keeps no saves"))?;
        let mut mine = vec![];
        for (name, path) in files {
            let data = std::fs::read(path)?;
            let sum = md5(&data);
            // The same content needs no new date.
            if sky.files.get(name).is_some_and(|f| f.1 == code::hex(&sum)) { continue; }
            let at = std::fs::metadata(path)?.modified().ok().and_then(|t| t.duration_since(UNIX_EPOCH).ok()).map_or(millis() as i64, |d| d.as_millis() as i64);
            mine.push((name, data, sum, stamp(at)));
        }
        if mine.is_empty() { return Ok(()); }
        let same = |e: &Entry, name: &str| slashes(&e.name).eq_ignore_ascii_case(name);
        line.locked("write", key, |lock, body| {
            let old = line.manifest(body)?;
            if old.is_none() && sky.key.is_some() { return Err(says("EA's saves have changed in the meantime")); }
            let old = old.unwrap_or(Manifest { lineage: NOBODY.into(), ..Default::default() });
            // Somebody else wrote since we looked: then the user decides anew.
            for (name, ..) in &mine { if old.files.iter().find(|e| same(e, name)).map(|e| hexed(&e.md5)) != sky.files.get(*name).map(|f| Some(f.1.clone())) { return Err(says("EA's saves have changed in the meantime")); } }
            let fresh: Vec<Entry> = mine.iter().map(|(name, data, sum, at)| Entry { size: data.len() as u64, href: format!("content/{}-{}", data.len(), code::hex(sum)), md5: base64::encode(sum), created: old.files.iter().find(|e| same(e, name)).map_or(at.clone(), |e| e.created.clone()), modified: at.clone(), name: name.to_string() }).collect();
            let mut next = Manifest { files: old.files.iter().filter(|e| !mine.iter().any(|(n, ..)| same(e, n))).cloned().chain(fresh.iter().cloned()).collect(), ..old.clone() };
            if let Some(s) = snapshot(&next.files).filter(|s| next.snapshots.last() != Some(s)) { next.snapshots.push(s); }
            let list = write(&next).into_bytes();
            let sum = base64::encode(&md5(&list));
            let mut asks: Vec<Ask> = fresh.iter().map(|e| Ask { verb: "PUT", what: &e.href, md5: Some(&e.md5), kind: Some("application/octet-stream") }).collect();
            asks.push(Ask { verb: "PUT", what: "manifest.xml", md5: Some(&sum), kind: Some("text/xml") });
            // The list goes last: until then the old saves are the ones that count.
            let to = line.signed(lock, &asks)?;
            for ((url, head), data) in to.iter().zip(mine.iter().map(|m| &m.1).chain([&list])) { send(with(client().put(url), head).body(data.clone()))?.map_err(|r| refusal(&r))?; }
            Ok(())
        })?.ok_or_else(|| says("EA does not let us at the saves right now"))
    }
}

#[cfg(test)]
pub mod tests {
    use super::*;

    #[test]
    fn times_are_as_ea_writes_them() {
        assert_eq!((stamp(1_797_138_123_456).as_str(), time("2026-12-13T05:02:03ZZ"), time("2026-12-13T05:02:03.5Z"), time("no")), ("2026-12-13T05:02:03ZZ", 1_797_138_123_000, 1_797_138_123_000, 0));
        for ms in [0, 951_782_400_000, 4_102_444_799_000] { assert_eq!(time(&stamp(ms)), ms); }
    }

    #[test]
    fn a_list_comes_back_as_it_was() {
        let m = Manifest { lineage: "{a}".into(), files: vec![Entry { size: 3, href: "content/3-x".into(), md5: "AAAAAAAAAAAAAAAAAAAAAA==".into(), created: "c".into(), modified: "m".into(), name: "%SAVED_GAMES%/A & B/ö.sav".into() }], snapshots: vec!["s1".into(), "s2".into()] };
        assert_eq!(parse(&write(&m)).unwrap(), m);
        assert!(parse("<manifest><file").is_err() && parse("<html></html>").is_err());
        // Nothing at all is the checksum of nothing.
        assert_eq!(snapshot(&[]).unwrap(), "1B2M2Y8AsgTpgAmY7PhCfg==");
    }
}
