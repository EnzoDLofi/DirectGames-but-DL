//! Rockstar's games without the Rockstar Games Launcher: the user signs in on Rockstar's own page, and we
//! know what the account has. How it is done is DroidDeck's (GPL-3.0).

mod account;
#[cfg(test)]
mod tests;

use super::ea::xml::Node;
use super::{says, Installed, Offer, Owned, Res, Shop, SignIn, Task, Vault, Wish};
use account::Account;
use serde_json::{json, Value};
use std::sync::Arc;

pub struct Rockstar { me: Arc<Account> }

/// What an account has: games by Rockstar's short names ("gta5"), without those that are only advertised.
fn titles(all: &Node) -> Vec<String> {
    let mut found = vec![];
    all.all("PackageJson", &mut found);
    let mut names: Vec<String> = found.iter().filter_map(|p| serde_json::from_str::<Value>(p.text.trim()).ok()).filter(|p| p["isFeatured"] != true)
        .filter_map(|p| p["title"].as_str().filter(|t| !t.is_empty()).map(String::from)).collect();
    names.sort();
    names.dedup();
    names
}

impl Rockstar {
    pub fn new(vault: Arc<dyn Vault>) -> Self { Rockstar { me: Arc::new(Account::new(vault)) } }
}

impl Shop for Rockstar {
    fn account(&self) -> Option<String> { self.me.name() }
    fn sign_in(&self) -> SignIn { SignIn::Asked { url: account::START.into(), script: self.me.script() } }
    fn signed(&self, url: &str, _: Option<&str>) -> Res<bool> { self.me.signed(url) }
    fn sign_out(&self) { self.me.out(); }
    fn owned(&self) -> Res<Vec<Owned>> { self.me.ticket().map(|_| vec![]) }
    fn offer(&self, _: &Owned, _: Option<&str>) -> Res<Offer> { Err(says("This store does not have that")) }
    fn install(&self, _: &Owned, _: &Wish, _: &dyn Task) -> Res<Installed> { Err(says("This store does not have that")) }
    fn newest(&self, _: &Owned) -> Res<Option<String>> { Ok(None) }

    /// "titles": what the account has.
    fn more(&self, what: &str, _: &Value, _: &dyn Task) -> Res<Value> {
        Ok(match what {
            "titles" => json!(titles(&self.me.ask("app.asmx/GetAppsAndPackages", &[])?)),
            _ => return Err(says("This store does not have that")),
        })
    }
}
