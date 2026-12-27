//! Links in a game's files, written as copies of what they point to: the phone's shared storage can
//! hold none, and macOS programs use them for their frameworks. From DroidDeck's `steam/export.rs`
//! (GPL-3.0, https://github.com/Droid-Deck/DroidDeck).

use crate::shop::{Res, Task, Wrong};
use std::fs;
use std::io;
use std::path::{Component, Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};

pub fn write(root: &Path, links: &[(String, String)], task: &dyn Task) -> Res<()> {
    let r = materialize_links(root, links, task.stop());
    task.check()?;
    r.map(|_| ()).map_err(Wrong::from)
}

/// No way out of the folder, and no absolute one.
fn path_is_safe(p: &str) -> bool { crate::shop::inside(Path::new("/"), p).is_ok() }

// Whether [path] (or, when it doesn't exist yet, its nearest existing ancestor) resolves inside [root], links followed.
fn confined(root: &Path, path: &Path) -> bool {
    let Ok(root) = root.canonicalize() else { return false };
    let mut at = path;
    loop {
        if fs::symlink_metadata(at).is_ok() {
            return at.canonicalize().map(|c| c.starts_with(&root)).unwrap_or(false);
        }
        match at.parent() {
            Some(parent) => at = parent,
            None => return false,
        }
    }
}

/// Where a link inside `root` at `link` (relative) pointing at `target` resolves, still relative to
/// `root`; None when it would leave `root` or is absolute.
fn resolve_link(link: &str, target: &str) -> Option<PathBuf> {
    if target.starts_with('/') {
        return None;
    }
    let mut out: Vec<String> = Path::new(link).parent().map(|p| p.components().filter_map(|c| match c {
        Component::Normal(s) => Some(s.to_string_lossy().into_owned()),
        _ => None,
    }).collect()).unwrap_or_default();
    for part in target.replace('\\', "/").split('/') {
        match part {
            "" | "." => {}
            ".." => {
                out.pop()?;
            }
            other => out.push(other.to_string()),
        }
    }
    Some(out.iter().collect())
}

fn cancelled_error() -> io::Error {
    io::Error::new(io::ErrorKind::Interrupted, "cancelled")
}

fn copy_tree(from: &Path, to: &Path, cancel: &AtomicBool) -> io::Result<()> {
    if cancel.load(Ordering::Relaxed) {
        return Err(cancelled_error());
    }
    if from.is_dir() {
        fs::create_dir_all(to)?;
        for entry in fs::read_dir(from)? {
            let entry = entry?;
            // A link inside what is copied could lead out of the export; the depot's own links are written separately.
            if entry.file_type()?.is_symlink() {
                continue;
            }
            copy_tree(&entry.path(), &to.join(entry.file_name()), cancel)?;
        }
        Ok(())
    } else {
        if let Some(parent) = to.parent() {
            fs::create_dir_all(parent)?;
        }
        let mut input = fs::File::open(from)?;
        let mut output = fs::File::create(to)?;
        let mut buf = vec![0u8; 1 << 20];
        loop {
            if cancel.load(Ordering::Relaxed) {
                return Err(cancelled_error());
            }
            let n = io::Read::read(&mut input, &mut buf)?;
            if n == 0 {
                break;
            }
            io::Write::write_all(&mut output, &buf[..n])?;
        }
        Ok(())
    }
}

/// Writes each link as a copy of what it points to. A link may point at another link (macOS frameworks:
/// `Foo -> Versions/Current/Foo`, `Current -> A`), so passes repeat until none makes progress. Every link's copy is
/// written afresh into a temporary sibling and then renamed over the old one, so a second export into the same folder
/// (another branch) never keeps a stale copy and a stopped one leaves nothing half-written in a link's place. A link
/// whose target contains the link itself (`alias -> .`) can't be copied finitely and is left out. Returns the links
/// copied and those left out (outside the folder, nowhere, or self-containing); an I/O error or cancellation stops it.
fn materialize_links(root: &Path, links: &[(String, String)], cancel: &AtomicBool) -> io::Result<(usize, usize)> {
    let mut pending: Vec<(&str, PathBuf)> = Vec::new();
    let mut skipped = 0;
    for (link, target) in links {
        match resolve_link(link, target) {
            Some(rel) if path_is_safe(link) && !Path::new(link).starts_with(&rel) => pending.push((link, rel)),
            _ => skipped += 1,
        }
    }
    // A link is copied only once every link inside what it points at has been, so chains resolve to final bytes.
    let mut done: std::collections::HashSet<String> = std::collections::HashSet::new();
    let mut copied = 0;
    loop {
        if cancel.load(Ordering::Relaxed) {
            return Err(cancelled_error());
        }
        let before = pending.len();
        let mut i = 0;
        while i < pending.len() {
            let (link, rel) = (pending[i].0, pending[i].1.clone());
            let waits = pending.iter().any(|(other, _)| *other != link && Path::new(other).starts_with(&rel) && !done.contains(*other))
                || pending.iter().any(|(other, _)| *other != link && rel.starts_with(other) && !done.contains(*other));
            let source = root.join(&rel);
            if waits || !source.exists() {
                i += 1;
                continue;
            }
            let dest = root.join(link);
            // A folder inside the export that is itself a link out of it must not carry a copy (or a removal) outside.
            let parent = dest.parent().unwrap_or(root);
            if !confined(root, &source) || !confined(root, parent) {
                pending.remove(i);
                skipped += 1;
                continue;
            }
            // A staging name nothing in the depot has: never delete a path this pass didn't create.
            let base = dest.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
            let temp = (0u32..)
                .map(|n| dest.with_file_name(format!(".{base}.dg-link-{}-{n}", std::process::id())))
                .find(|p| fs::symlink_metadata(p).is_err())
                .expect("a free staging name");
            if let Err(e) = copy_tree(&source, &temp, cancel) {
                let _ = fs::remove_dir_all(&temp);
                let _ = fs::remove_file(&temp);
                return Err(e);
            }
            // Whatever is there (a folder, a file, a link) makes way, so a link that became a folder replaces a file.
            let replaced = match fs::symlink_metadata(&dest) {
                Ok(m) if m.is_dir() => fs::remove_dir_all(&dest),
                Ok(_) => fs::remove_file(&dest),
                Err(_) => Ok(()),
            };
            if let Err(e) = replaced.and_then(|_| fs::rename(&temp, &dest)) {
                let _ = fs::remove_dir_all(&temp);
                let _ = fs::remove_file(&temp);
                return Err(e);
            }
            done.insert(link.to_string());
            copied += 1;
            pending.remove(i);
        }
        if pending.is_empty() || pending.len() == before {
            break;
        }
    }
    if cancel.load(Ordering::Relaxed) {
        return Err(cancelled_error());
    }
    // A link that couldn't be written now (its target is gone) must not leave an earlier export's copy behind.
    for (link, _) in &pending {
        if cancel.load(Ordering::Relaxed) {
            return Err(cancelled_error());
        }
        let dest = root.join(link);
        if !confined(root, dest.parent().unwrap_or(root)) {
            continue;
        }
        if dest.is_dir() && !fs::symlink_metadata(&dest).map(|m| m.file_type().is_symlink()).unwrap_or(false) {
            fs::remove_dir_all(&dest)?;
        } else if fs::symlink_metadata(&dest).is_ok() {
            fs::remove_file(&dest)?;
        }
    }
    if cancel.load(Ordering::Relaxed) {
        return Err(cancelled_error());
    }
    skipped += pending.len();
    Ok((copied, skipped))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resolves_links_inside_the_folder_only() {
        assert_eq!(resolve_link("A.app/Contents/Frameworks/F.framework/F", "Versions/Current/F"),
            Some(PathBuf::from("A.app/Contents/Frameworks/F.framework/Versions/Current/F")));
        assert_eq!(resolve_link("a/b/c", "../d"), Some(PathBuf::from("a/d")));
        assert_eq!(resolve_link("a", "../../etc/passwd"), None);
        assert_eq!(resolve_link("a", "/etc/passwd"), None);
    }

    #[test]
    fn writes_framework_links_as_copies_through_chained_links() {
        let root = std::env::temp_dir().join(format!("dd-export-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        let fw = root.join("G.app/Contents/Frameworks/F.framework");
        fs::create_dir_all(fw.join("Versions/A/Resources")).unwrap();
        fs::write(fw.join("Versions/A/F"), b"binary").unwrap();
        fs::write(fw.join("Versions/A/Resources/info.plist"), b"plist").unwrap();
        let base = "G.app/Contents/Frameworks/F.framework";
        let links = vec![
            (format!("{base}/F"), "Versions/Current/F".to_string()),
            (format!("{base}/Resources"), "Versions/Current/Resources".to_string()),
            (format!("{base}/Versions/Current"), "A".to_string()),
            (format!("{base}/Evil"), "../../../../../outside".to_string()),
        ];
        let (copied, skipped) = materialize_links(&root, &links, &AtomicBool::new(false)).unwrap();
        assert_eq!((copied, skipped), (3, 1));
        assert_eq!(fs::read(fw.join("F")).unwrap(), b"binary");
        assert_eq!(fs::read(fw.join("Resources/info.plist")).unwrap(), b"plist");
        assert!(fw.join("Versions/Current/F").is_file());
        assert!(!fs::symlink_metadata(fw.join("F")).unwrap().file_type().is_symlink());
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn refuses_self_containing_links_and_refreshes_old_copies() {
        let root = std::env::temp_dir().join(format!("dd-export2-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        fs::create_dir_all(root.join("v/A")).unwrap();
        fs::write(root.join("v/A/bin"), b"new").unwrap();
        fs::create_dir_all(root.join("v/Current")).unwrap();
        fs::write(root.join("v/Current/bin"), b"old").unwrap();
        let links = vec![("v/Current".to_string(), "A".to_string()), ("alias".to_string(), ".".to_string())];
        let (copied, skipped) = materialize_links(&root, &links, &AtomicBool::new(false)).unwrap();
        assert_eq!((copied, skipped), (1, 1));
        assert_eq!(fs::read(root.join("v/Current/bin")).unwrap(), b"new");
        assert!(!root.join("alias").exists());
        assert!(materialize_links(&root, &links, &AtomicBool::new(true)).is_err());
        assert!(materialize_links(&root, &[("x".to_string(), "missing".to_string())], &AtomicBool::new(true)).is_err());
        // A link whose new target is missing drops the copy an earlier export left.
        fs::write(root.join("F"), b"stale").unwrap();
        let (copied, skipped) = materialize_links(&root, &[("F".to_string(), "B".to_string())], &AtomicBool::new(false)).unwrap();
        assert_eq!((copied, skipped), (0, 1));
        assert!(!root.join("F").exists());
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn never_writes_through_a_folder_that_links_out() {
        let base = std::env::temp_dir().join(format!("dd-export3-{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        let (root, outside) = (base.join("T"), base.join("outside"));
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&outside).unwrap();
        fs::write(root.join("payload"), b"p").unwrap();
        fs::write(outside.join("alias"), b"keep").unwrap();
        std::os::unix::fs::symlink(&outside, root.join("data")).unwrap();
        let links = vec![("data/alias".to_string(), "../payload".to_string()), ("data/gone".to_string(), "../missing".to_string())];
        let (copied, skipped) = materialize_links(&root, &links, &AtomicBool::new(false)).unwrap();
        assert_eq!((copied, skipped), (0, 2));
        assert_eq!(fs::read(outside.join("alias")).unwrap(), b"keep");
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn a_folder_link_replaces_a_file_and_skips_links_inside() {
        let base = std::env::temp_dir().join(format!("dd-export5-{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        let (root, outside) = (base.join("T"), base.join("outside"));
        fs::create_dir_all(root.join("A")).unwrap();
        fs::create_dir_all(&outside).unwrap();
        fs::write(root.join("A/bin"), b"a").unwrap();
        fs::write(outside.join("secret"), b"s").unwrap();
        std::os::unix::fs::symlink(&outside, root.join("A/private")).unwrap();
        fs::write(root.join("F"), b"old file").unwrap();
        let (copied, _) = materialize_links(&root, &[("F".to_string(), "A".to_string())], &AtomicBool::new(false)).unwrap();
        assert_eq!(copied, 1);
        assert_eq!(fs::read(root.join("F/bin")).unwrap(), b"a");
        assert!(!root.join("F/private").exists());
        let _ = fs::remove_dir_all(&base);
    }
}
