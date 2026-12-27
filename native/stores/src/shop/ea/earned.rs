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

/// Steam's list ("id", "name", "text", "icon", "time" when earned), and how much EA wants for each number.
#[derive(Default)]
pub struct Book { pub list: Vec<Value>, pub totals: HashMap<u32, f64> }
pub type Shared = Arc<Mutex<Book>>;

fn tail(id: &str) -> Option<u32> { let n = id.trim_end_matches(|c: char| c.is_ascii_digit()).len(); id[n..].parse().ok() }

/// Steam's name for EA's number: "Achievement_GOSCC_a12" is 12. None where the names do not tell.
fn meant<'a>(list: &'a [Value], number: &str) -> Option<&'a Value> {
    let id = |v: &'a Value| v["id"].as_str().unwrap_or_default();
    if let Some(a) = list.iter().find(|a| id(a).eq_ignore_ascii_case(number)) { return Some(a); }
    let n: u32 = number.trim().parse().ok()?;
    let front = |i: &str| i.trim_end_matches(|c: char| c.is_ascii_digit()).to_lowercase();
    // All have to be numbered in the same way, else a number may be anything.
    let first = front(id(list.first()?));
    if list.iter().any(|a| tail(id(a)).is_none() || front(id(a)) != first) { return None; }
    list.iter().find(|a| tail(id(a)) == Some(n))
}

impl Book {
    /// Every one by EA's number, with the date it was earned on: number, name, description, date.
    pub fn all(&self) -> Vec<(u32, String, String, Option<String>)> {
        self.list.iter().filter_map(|a| {
            let n = tail(a["id"].as_str()?)?;
            // Steam counts seconds, the page milliseconds.
            let t = a["time"].as_u64().filter(|&t| t > 0).map(|t| if t < 100_000_000_000 { t * 1000 } else { t });
            Some((n, text(a, "name"), text(a, "text"), t.map(|t| { let (y, m, d, h, mi, s, _) = clock(t); format!("{y:04}-{m:02}-{d:02}T{h:02}:{mi:02}:{s:02}") })))
        }).filter(|a| meant(&self.list, &a.0.to_string()).is_some()).collect()
    }

    /// The game has given `number`: Steam's entry when it is new and whole. The text says for the log what became of it.
    pub fn give(&mut self, number: &str, progress: &str) -> (Option<Value>, String) {
        let Some(id) = meant(&self.list, number).map(|a| text(a, "id")) else { return (None, format!("achievement {number}, progress '{progress}': Steam's list does not tell which")) };
        let so_far = progress.trim().parse::<f64>().ok().filter(|p| *p > 0.0);
        let whole = match (so_far, number.trim().parse().ok().and_then(|n: u32| self.totals.get(&n))) { (None, _) => true, (Some(p), Some(all)) => p >= *all, (Some(p), None) => p >= 100.0 };
        if !whole { return (None, format!("achievement {number} ({id}), progress '{progress}': not whole yet")); }
        let Some(a) = self.list.iter_mut().find(|a| a["id"] == id.as_str()) else { return (None, String::new()) };
        if a["time"].as_u64().unwrap_or(0) > 0 { return (None, format!("achievement {number} ({id}): Steam has it")); }
        a["time"] = json!(super::account::millis());
        (Some(a.clone()), format!("achievement {number} ({id}), progress '{progress}': earned"))
    }
}

/// How much EA wants for each: its own list of the game's achievements.
pub fn totals(me: &Account, exe: &Path, log: &dyn Fn(&str)) -> Option<HashMap<u32, f64>> {
    let g = game::look(&game::folder(exe)?, "")?;
    let access = me.token().ok()?;
    let v = me.graph(&access, super::saves::CATALOG, json!({ "offerIds": g.offers })).ok()?;
    let set = v["legacyOffers"].as_array()?.iter().find_map(|o| some(o, "achievementSetOverride"));
    let Some(set) = set else { log("achievements: EA names no list for this game"); return None };
    let url = format!("{}achievements.gameservices.ea.com/achievements/personas/{}/{}/all?lang=en_US&metadata=true&fullset=true", me.web, text(&me.read(), "persona"), enc(&set));
    let a = match send(client().get(url).header("User-Agent", AGENT).header("X-AuthToken", &access).header("Accept", "application/json")).ok()? { Ok(a) => a.text().ok()?, Err(r) => { log(&format!("achievements: EA answers {} for list {set}", r.code)); return None } };
    let v: Value = serde_json::from_str(&a).ok()?;
    let all = v["achievements"].as_object().or(v.as_object())?;
    let out: HashMap<u32, f64> = all.iter().filter_map(|(k, a)| Some((k.parse().ok()?, ["t", "tt", "total"].iter().find_map(|n| a[n].as_f64().or_else(|| a[n].as_str()?.trim().parse().ok()).filter(|t| *t > 0.0))?))).collect();
    log(&format!("achievements: EA's list {set} has {}, {} with an amount, {} of them 1; one has {}", all.len(), out.len(), out.values().filter(|t| **t == 1.0).count(), all.iter().next().map(|(k, a)| format!("number {k}, {}", ["p", "t", "pt", "tt", "tc", "cnt", "u", "e", "complete", "state"].map(|n| format!("{n} {}", a[n])).join(", "))).unwrap_or_default()));
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn book(ids: &[&str]) -> Book { Book { list: ids.iter().map(|i| json!({ "id": i, "name": format!("N{i}"), "text": "t", "time": 0 })).collect(), totals: HashMap::from([(2, 50.0), (3, 1.0)]) } }

    #[test]
    fn numbers_find_their_achievement() {
        let mut b = book(&["Achievement_GOSCC_a1", "Achievement_GOSCC_a2", "Achievement_GOSCC_a3", "Achievement_GOSCC_a12"]);
        let mut give = |n: &str, p: &str| b.give(n, p).0.map(|a| text(&a, "id"));
        assert_eq!((give("1", "").as_deref(), give("1", ""), give("12", "1"), give("12", "100").as_deref()), (Some("Achievement_GOSCC_a1"), None, None, Some("Achievement_GOSCC_a12")));
        // One that counts to fifty, and one that is there or not.
        assert_eq!((give("2", "1"), give("2", "50").as_deref(), give("3", "1").as_deref(), give("77", ""), give("x", "")), (None, Some("Achievement_GOSCC_a2"), Some("Achievement_GOSCC_a3"), None, None));
        assert_eq!(b.all().iter().map(|a| (a.0, a.3.is_some())).collect::<Vec<_>>(), [(1, true), (2, true), (3, true), (12, true)]);
        // Names that do not tell are left alone.
        let mut b = book(&["FIRST_BLOOD", "WIN_10"]);
        assert!(b.give("10", "").0.is_none() && b.give("win_10", "").0.is_some() && b.all().is_empty());
        assert!(Book::default().give("1", "").0.is_none());
    }
}
