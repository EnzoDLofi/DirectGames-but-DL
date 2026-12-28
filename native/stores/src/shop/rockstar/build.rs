//! Rockstar's own files for its games: one program out of the launcher's newest build, and what is in it.

use super::super::ea::xml::Node;
use super::super::{http, says, Res, Task, Wrong};
use super::account::{first, word, Account};
use sha2::{Digest, Sha256};
use std::fs;
use std::path::Path;

const SETUP: &str = "Social-Club-Setup.exe";
/// Without these no game signs in.
pub const NEEDED: [&str; 3] = ["socialclub.dll", "socialclub.pak", "SocialClubHelper.exe"];
fn other() -> Wrong { says("Rockstar has changed something. This needs a newer version of the app") }

/// The door to the newest build of `app`: what one shows to get its files.
pub fn branch(all: &Node, app: &str) -> Option<String> {
    let mut apps = vec![];
    all.all("App", &mut apps);
    let list = &apps.iter().find(|a| a.attr("Name") == app)?.child("Branches")?.nodes;
    let good = |b: &&Node| b.attr("BuildId").parse::<u64>().unwrap_or(0) > 0 && !b.of("AccessToken").is_empty();
    list.iter().filter(good).find(|b| b.attr("IsDefault").eq_ignore_ascii_case("true")).or_else(|| list.iter().find(good)).map(|b| b.of("AccessToken").into())
}

#[derive(Debug, PartialEq)]
pub struct Piece { pub id: String, pub sum: String, pub at: u64, pub bytes: u64 }
#[derive(Debug, PartialEq)]
pub struct Setup { pub entry: String, pub bytes: u64, pub sum: String, pub pieces: Vec<Piece> }

/// The Social Club's installer in the list of a build's files.
pub fn setup(manifest: &Node) -> Option<Setup> {
    let mut files = vec![];
    manifest.all("FileDetails", &mut files);
    let name = |f: &Node| f.of("RelativePath").replace('\\', "/");
    let f = files.into_iter().filter(|f| name(f).rsplit('/').next().is_some_and(|n| n.eq_ignore_ascii_case(SETUP))).min_by_key(|f| name(f).len())?;
    let n = |n: &Node, k: &str| n.attr(k).parse::<u64>().ok();
    let mut pieces = f.child("FileChunks")?.nodes.iter().filter(|c| c.name == "Chunk")
        .map(|c| Some(Piece { id: c.attr("FileChunkId").into(), sum: c.attr("SHA256Hash").to_lowercase(), at: n(c, "StartByteOffset")?, bytes: n(c, "Size")? })).collect::<Option<Vec<_>>>()?;
    pieces.sort_by_key(|p| p.at);
    let bytes = n(f, "FileSize")?;
    // Without a hole, and no larger than such a file can be.
    let end = pieces.iter().try_fold(0, |at, p| (p.at == at).then_some(at + p.bytes))?;
    (end == bytes && bytes > 0 && bytes < 1 << 30).then(|| Setup { entry: f.attr("FileEntryId").into(), bytes, sum: f.of("SHA256Hash").to_lowercase(), pieces })
}

fn hex(b: &[u8]) -> String { b.iter().map(|b| format!("{b:02x}")).collect() }

fn load(me: &Account, door: &str, s: &Setup, to: &Path, task: &dyn Task) -> Res<()> {
    let mut all = Vec::with_capacity(s.bytes as usize);
    for some in s.pieces.chunks(16) {
        let names = some.iter().map(|p| format!("{}:{}", s.entry, p.id)).collect::<Vec<_>>().join(",");
        let n = me.ask("app.asmx/RetrieveFileChunkMulti", &[("branchAccessToken", door), ("fileEntryAndChunkIdCsv", &names)])?;
        let mut places = vec![];
        n.all("Chunk", &mut places);
        for p in some {
            task.check()?;
            let url = places.iter().find(|c| c.attr("FileChunkId") == p.id).map(|c| word(c, "RedirectUrl")).filter(|u| !u.is_empty()).ok_or_else(other)?;
            let b = http::send(http::client().get(url))?.map_err(|r| http::refusal(&r))?.bytes().map_err(|_| says("The connection broke off"))?;
            if b.len() as u64 != p.bytes || hex(&Sha256::digest(&b)) != p.sum { return Err(says("The connection broke off")); }
            all.extend_from_slice(&b);
            task.at(all.len() as u64, s.bytes);
        }
    }
    if !s.sum.is_empty() && hex(&Sha256::digest(&all)) != s.sum { return Err(says("The connection broke off")); }
    fs::write(to, all)?;
    Ok(())
}

/// Puts the Social Club's files into `dir`, once. A copy the game has brought along spares the way to Rockstar.
pub fn social(me: &Account, dir: &Path, own: Option<&Path>, task: &dyn Task) -> Res<()> {
    let whole = |d: &Path| NEEDED.iter().all(|f| d.join(f).is_file());
    if whole(dir) { return Ok(()); }
    let up = dir.parent().ok_or_else(other)?;
    let (file, stage) = (up.join("setup.part"), up.join("stage"));
    fs::create_dir_all(up)?;
    let _ = fs::remove_dir_all(&stage);
    let from = match own {
        Some(f) => f,
        None => {
            task.says(Some("Loading Rockstar's files"));
            let door = branch(&me.ask("app.asmx/GetAppsAndPackages", &[])?, "launcher").ok_or_else(other)?;
            let s = setup(&me.ask("app.asmx/GetBuildManifestFull", &[("branchAccessToken", &door)])?).ok_or_else(other)?;
            load(me, &door, &s, &file, task)?;
            task.says(Some("Unpacking"));
            &file
        }
    };
    let n = crate::seven::unpack(from, "x64/", &[""], &stage).map_err(|_| other());
    let _ = fs::remove_file(&file);
    n?;
    if !whole(&stage) { let _ = fs::remove_dir_all(&stage); return Err(other()); }
    let _ = fs::remove_dir_all(dir);
    fs::rename(&stage, dir)?;
    Ok(())
}

/// One copy for all games: folders of its own in this Windows, and in them links to the files.
pub fn link(from: &Path, to: &Path) -> Res<()> {
    fs::create_dir_all(to)?;
    for e in fs::read_dir(from)?.flatten() {
        let at = to.join(e.file_name());
        if e.file_type()?.is_dir() { link(&e.path(), &at)?; continue; }
        if fs::read_link(&at).is_ok_and(|t| t == e.path()) { continue; }
        let _ = fs::remove_file(&at);
        std::os::unix::fs::symlink(e.path(), at)?;
    }
    Ok(())
}

/// What went wrong at Rockstar, for the log alone.
pub fn status(n: &Node) -> String { first(n, "Status").map_or("no status".into(), |s| format!("status {}", s.text.trim())) }
