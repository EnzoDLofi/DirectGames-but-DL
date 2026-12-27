//! Achievements. EA's games report them to EA's program by number; where the copy is from Steam that program hands them on
//! to Steam. Here the app does it: it gives us Steam's list, we find the one that is meant.

use super::account::{clock, enc, AGENT};
use super::super::http::{client, send};
use super::super::{some, text};
use super::{game, Account};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::path::Path;
use std::sync::{Arc, Mutex};

/// Steam's list ("id", "name", "text", "icon", "time" when earned), and EA's: its own names ("a12") and how much each wants.
#[derive(Default)]
pub struct Book { pub list: Vec<Value>, pub totals: HashMap<String, f64> }
pub type Shared = Arc<Mutex<Book>>;

fn tail(id: &str) -> Option<u32> { let n = id.trim_end_matches(|c: char| c.is_ascii_digit()).len(); id[n..].parse().ok() }

/// Steam's entry for EA's name: "a12" is "Achievement_GOSCC_a12", and so is 12. None where the names do not tell.
fn meant<'a>(list: &'a [Value], name: &str) -> Option<&'a Value> {
    let id = |v: &'a Value| v["id"].as_str().unwrap_or_default().to_lowercase();
    let name = name.trim().to_lowercase();
    if name.is_empty() { return None; }
    if let Some(a) = list.iter().find(|a| id(a) == name) { return Some(a); }
    let end = format!("_{name}");
    let mut ends = list.iter().filter(|a| id(a).ends_with(&end));
    if let (Some(a), None, true) = (ends.next(), ends.next(), name.starts_with(|c: char| c.is_alphabetic())) { return Some(a); }
    let n: u32 = name.trim_start_matches(|c: char| c.is_alphabetic()).parse().ok()?;
    let front = |i: &str| i.trim_end_matches(|c: char| c.is_ascii_digit()).to_string();
    // All have to be numbered in the same way, else a number may be anything.
    let first = front(&id(list.first()?));
    if list.iter().any(|a| tail(&id(a)).is_none() || front(&id(a)) != first) { return None; }
    list.iter().find(|a| tail(&id(a)) == Some(n))
}

impl Book {
    /// Every one by EA's name, with the date it was earned on: EA's name, title, description, date.
    pub fn all(&self) -> Vec<(String, String, String, Option<String>)> {
        // EA's own names; without its list the plain numbers.
        let mut names: Vec<String> = if self.totals.is_empty() { self.list.iter().filter_map(|a| tail(a["id"].as_str()?)).map(|n| n.to_string()).collect() } else { self.totals.keys().cloned().collect() };
        names.sort_by_key(|n| (tail(n), n.clone()));
        names.into_iter().filter_map(|n| {
            let a = meant(&self.list, &n)?;
            // Steam counts seconds, the page milliseconds.
            let t = a["time"].as_u64().filter(|&t| t > 0).map(|t| if t < 100_000_000_000 { t * 1000 } else { t });
            Some((n, text(a, "name"), text(a, "text"), t.map(|t| { let (y, m, d, h, mi, s, _) = clock(t); format!("{y:04}-{m:02}-{d:02}T{h:02}:{mi:02}:{s:02}") })))
        }).collect()
    }

    /// The game has given `number`: Steam's entry when it is new and whole. The text says for the log what became of it.
    pub fn give(&mut self, number: &str, progress: &str) -> (Option<Value>, String) {
        let Some(id) = meant(&self.list, number).map(|a| text(a, "id")) else { return (None, format!("achievement {number}, progress '{progress}': Steam's list does not tell which")) };
        let so_far = progress.trim().parse::<f64>().ok().filter(|p| *p > 0.0);
        let whole = match (so_far, self.totals.iter().find(|t| t.0.eq_ignore_ascii_case(number.trim())).map(|t| t.1)) { (None, _) => true, (Some(p), Some(all)) => p >= *all, (Some(p), None) => p >= 100.0 };
        if !whole { return (None, format!("achievement {number} ({id}), progress '{progress}': not whole yet")); }
        let Some(a) = self.list.iter_mut().find(|a| a["id"] == id.as_str()) else { return (None, String::new()) };
        if a["time"].as_u64().unwrap_or(0) > 0 { return (None, format!("achievement {number} ({id}): Steam has it")); }
        a["time"] = json!(super::account::millis());
        (Some(a.clone()), format!("achievement {number} ({id}), progress '{progress}': earned"))
    }
}

/// How much EA wants for each: its own list of the game's achievements.
pub fn totals(me: &Account, exe: &Path, log: &dyn Fn(&str)) -> Option<HashMap<String, f64>> {
    let g = game::look(&game::folder(exe)?, "")?;
    let access = me.token().ok()?;
    let v = me.graph(&access, super::saves::CATALOG, json!({ "offerIds": g.offers })).ok()?;
    let set = v["legacyOffers"].as_array()?.iter().find_map(|o| some(o, "achievementSetOverride"));
    let Some(set) = set else { log("achievements: EA names no list for this game"); return None };
    let url = format!("{}achievements.gameservices.ea.com/achievements/personas/{}/{}/all?lang=en_US&metadata=true&fullset=true", me.web, text(&me.read(), "persona"), enc(&set));
    let a = match send(client().get(url).header("User-Agent", AGENT).header("X-AuthToken", &access).header("Accept", "application/json")).ok()? { Ok(a) => a.text().ok()?, Err(r) => { log(&format!("achievements: EA answers {} for list {set}", r.code)); return None } };
    let v: Value = serde_json::from_str(&a).ok()?;
    let all = v["achievements"].as_object().or(v.as_object())?;
    let out: HashMap<String, f64> = all.iter().filter_map(|(k, a)| Some((k.clone(), ["t", "tt", "total"].iter().find_map(|n| a[n].as_f64().or_else(|| a[n].as_str()?.trim().parse().ok()).filter(|t| *t > 0.0))?))).collect();
    log(&format!("achievements: EA's list {set} has {}, {} with an amount, such as {:?}", all.len(), out.len(), out.iter().next()));
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn book(ids: &[&str], ea: &[(&str, f64)]) -> Book { Book { list: ids.iter().map(|i| json!({ "id": i, "name": format!("N{i}"), "text": "t", "time": 0 })).collect(), totals: ea.iter().map(|(k, v)| (k.to_string(), *v)).collect() } }

    #[test]
    fn eas_names_find_their_achievement() {
        // As in Jedi: Survivor: EA counts to a hundred.
        let mut b = book(&["Achievement_GOSCC_a1", "Achievement_GOSCC_a2", "Achievement_GOSCC_a12", "Achievement_GOSCC_a21"], &[("a1", 100.0), ("a2", 100.0), ("a12", 100.0), ("a21", 100.0)]);
        let mut give = |n: &str, p: &str| b.give(n, p).0.map(|a| text(&a, "id"));
        assert_eq!((give("a1", "100").as_deref(), give("a1", "100"), give("a2", "1"), give("a2", "50"), give("A2", "100.0").as_deref(), give("a12", "").as_deref()), (Some("Achievement_GOSCC_a1"), None, None, None, Some("Achievement_GOSCC_a2"), Some("Achievement_GOSCC_a12")));
        assert_eq!((give("a3", "100"), give("", "100"), give("x", "")), (None, None, None));
        assert_eq!(b.all().iter().map(|a| (a.0.as_str(), a.3.is_some())).collect::<Vec<_>>(), [("a1", true), ("a2", true), ("a12", true), ("a21", false)]);
    }

    #[test]
    fn plain_numbers_and_names_that_do_not_tell() {
        let mut b = book(&["ACH_1", "ACH_2", "ACH_3"], &[("2", 50.0)]);
        assert!(b.give("2", "1").0.is_none() && b.give("2", "50").0.is_some() && b.give("3", "1").0.is_none() && b.give("3", "").0.is_some());
        assert_eq!(book(&["ACH_1", "ACH_2"], &[]).all().len(), 2);
        let mut b = book(&["FIRST_BLOOD", "WIN_10"], &[]);
        assert!(b.give("10", "").0.is_none() && b.give("win_10", "").0.is_some() && b.all().is_empty());
        assert!(Book::default().give("1", "").0.is_none());
    }
}
