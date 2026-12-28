//! The user as the Social Club keeps them on a computer: Profiles/<number>/profile.dat. Rockstar's launcher
//! writes it when the user signs in there, and a game that got its sign-in from the launcher looks for it.
//! Sealed for no computer in particular, which the Social Club allows.

use aes::cipher::{generic_array::GenericArray, BlockEncrypt, KeyInit};
use aes::Aes256;
use sha1::{Digest, Sha1};
use std::path::Path;

pub struct User<'a> { pub number: u64, pub name: &'a str, pub mail: &'a str, pub token: &'a str, pub machine: &'a str, /// Of the game's shop, 0 without.
    pub steam: u64 }

fn sum(parts: &[&[u8]]) -> [u8; 20] { let mut h = Sha1::new(); for p in parts { h.update(p); } h.finalize().into() }

fn tag(key: &[u8], parts: &[&[u8]]) -> [u8; 20] {
    if key.is_empty() { return sum(parts); }
    let mut k = [0u8; 64];
    k[..key.len()].copy_from_slice(key);
    let inner = sum(&[&[&k.map(|b| b ^ 0x36)[..]], parts].concat());
    sum(&[&k.map(|b| b ^ 0x5c), &inner])
}

fn words<const N: usize>(w: [u32; N]) -> Vec<u8> { w.iter().flat_map(|w| w.to_le_bytes()).collect() }

/// PBKDF2 with SHA-1, 2000 rounds, 32 bytes.
fn stretch(from: &[u8], salt: &[u8]) -> [u8; 32] {
    let mut out = [0u8; 40];
    for (i, part) in out.chunks_mut(20).enumerate() {
        let mut u = tag(from, &[salt, &(i as u32 + 1).to_be_bytes()]);
        part.copy_from_slice(&u);
        for _ in 1..2000 { u = tag(from, &[&u]); part.iter_mut().zip(u).for_each(|(a, b)| *a ^= b); }
    }
    out[..32].try_into().unwrap()
}

/// Block by block; what is left over stays as it is.
fn lock(key: &[u8; 32], data: &mut [u8]) {
    let a = Aes256::new(GenericArray::from_slice(key));
    for b in data.chunks_exact_mut(16) { a.encrypt_block(GenericArray::from_mut_slice(b)); }
}

fn number_key(number: u64) -> [u8; 32] { stretch(&number.to_le_bytes(), &words([0x5a889a8c, 0xff137c2e, 0x603d4cb7, 0x4ca5823e, 0x7851ca9f, 0xcae2ceb4, 0x4472e8bb, 0x24e70f38])) }

/// The name of the user's folder.
pub fn folder(number: u64) -> String {
    let mut h = 0u32;
    for b in sum(&[&number_key(number)]) { h = h.wrapping_add(b as i8 as u32).wrapping_mul(0x401); h ^= h >> 6; }
    h = h.wrapping_mul(9);
    h ^= h >> 11;
    format!("{:08X}", h.wrapping_mul(0x8001))
}

fn seal(mut data: Vec<u8>, key: &[u8], own: &[u8; 32], chance: u32, now: u64) -> Vec<u8> {
    let (n, r, t) = ((data.len() as u32).to_le_bytes(), chance.to_le_bytes(), now.to_le_bytes());
    let mut head = [&tag(&sum(&[key, &n]), &[&data])[..], &r, &t].concat();
    let k = stretch(&head, &[&words([0x1508e96f, 0x47b847d1, 0x3a658c71])[..], &r].concat());
    lock(&k, &mut head);
    lock(own, &mut head);
    let mut tail = [&head[..], &r, &t].concat();
    let mut k = stretch(&tail, &words([0xe109a542, 0xf60a133b, 0x81ac0255, 0xcc39401b]));
    lock(own, &mut k);
    lock(&k, &mut data);
    if data.len() % 16 != 0 && data.len() > 16 { let at = data.len() - 16; lock(&k, &mut data[at..]); }
    lock(&stretch(&tag(key, &[&data, &n]), &words([0x0fc919e8, 0x9a17c45f, 0xe716d46c, 0x3a159c75])), &mut tail);
    data.extend(tail);
    data
}

/// Written bit by bit, the highest first.
#[derive(Default)]
struct Bits { all: Vec<u8>, n: usize }

impl Bits {
    fn put(&mut self, v: u32, n: usize) {
        for i in (0..n).rev() {
            if self.n % 8 == 0 { self.all.push(0); }
            *self.all.last_mut().unwrap() |= ((v >> i & 1) as u8) << (7 - self.n % 8);
            self.n += 1;
        }
    }
    fn raw(&mut self, b: &[u8]) { for b in b { self.put(*b as u32, 8); } }
    fn text(&mut self, t: &str, room: usize) {
        let mut end = t.len().min(room - 1);
        while !t.is_char_boundary(end) { end -= 1; }
        let long = end + 1 > 127;
        self.put(long as u32, 1);
        self.put(end as u32 + 1, if long { 15 } else { 7 });
        self.raw(&t.as_bytes()[..end]);
        self.put(0, 8);
    }
    fn big(&mut self, v: u64, n: usize) { self.put(v as u32, 32); self.put((v >> 32) as u32, n - 32); }
}

/// The file. `own`: the Social Club's key, from the user's copy of it.
pub fn file(u: &User, own: &[u8; 32], chance: [u32; 2], now: u64) -> Vec<u8> {
    let mut b = Bits::default();
    b.raw(&number_key(u.number));
    b.put((u.number >> 63) as u32, 1);
    b.big(u.number, 63);
    b.text(u.name, 0x33);
    b.text(u.mail, 0x65);
    b.text(u.token, 0x200);
    b.put(0, 1);
    b.text("", 0x80);
    b.put(0, 32);
    b.raw(&now.to_le_bytes());
    b.big(u.steam, 64);
    let mut machine = [0u8; 0x81];
    let m = &u.machine.as_bytes()[..u.machine.len().min(0x80)];
    machine[..m.len()].copy_from_slice(m);
    b.raw(&machine);
    b.raw(&[0; 0x81 + 0x100]);
    b.raw(&now.to_le_bytes());
    b.raw(&[0; 0x40 + 0x40 + 1 + 8 + 0x16d]);
    let left = (128 - b.n % 128) % 128;
    for _ in 0..left { b.put(0, 1); }
    // The part that is tied to a password and a computer: neither.
    let inner = seal(vec![0; 0x420], &tag(&u.number.to_le_bytes(), &[u.mail.as_bytes()]), own, chance[0], now);
    let mut out = 2u32.to_be_bytes().to_vec();
    out.extend(seal([b.all, inner].concat(), &[], own, chance[1], now));
    out
}

/// The key the Social Club seals its files with, read from the library itself (64 bit).
pub fn own(library: &[u8]) -> Option<[u8; 32]> {
    let n = |at: usize| library.get(at..at + 4).map(|b| u32::from_le_bytes(b.try_into().unwrap()) as usize);
    let pe = n(0x3c)?;
    if library.get(pe..pe + 4)? != b"PE\0\0" { return None; }
    let (count, first) = (n(pe + 4)? >> 16, pe + 24 + (n(pe + 20)? & 0xffff));
    // Name, size in memory, place in memory, size in the file, place in the file.
    let parts: Vec<[usize; 3]> = (0..count).filter_map(|i| { let at = first + i * 40; Some([n(at + 12)?, n(at + 16)?, n(at + 20)?]) }).collect();
    let mut found = None;
    for at in 0..library.len().saturating_sub(18) {
        let b = &library[at..at + 18];
        if b[..7] != [0x48, 0x8b, 0x4f, 0x38, 0x48, 0x8d, 0x15] || b[11..18] != [0x48, 0x89, 0x57, 0x60, 0x4c, 0x8d, 0x05] { continue; }
        let code = parts.iter().find(|p| (p[2]..p[2] + p[1]).contains(&at))?;
        let key = (at - code[2] + code[0] + 11).wrapping_add(n(at + 7)? as u32 as i32 as isize as usize);
        let data = parts.iter().find(|p| (p[0]..p[0] + p[1]).contains(&key))?;
        let from = key - data[0] + data[2];
        if found.is_some() { return None; }
        found = Some(library.get(from..from + 32)?.try_into().unwrap());
    }
    found
}

/// Puts the user where the Social Club looks for them.
pub fn keep(prefix: &Path, library: &Path, u: &User) -> std::io::Result<bool> {
    let Some(own) = own(&std::fs::read(library)?) else { return Ok(false) };
    let now = super::account::millis() / 1000;
    let bytes = file(u, &own, [rand::random::<u32>() >> 1, rand::random::<u32>() >> 1], now);
    let users = prefix.join("drive_c/users");
    let home = std::fs::read_dir(&users)?.flatten().map(|e| e.path()).find(|p| p.is_dir() && p.file_name().is_some_and(|n| n != "Public")).unwrap_or(users.join("xuser"));
    let to = home.join("Documents/Rockstar Games/Social Club/Profiles").join(folder(u.number));
    std::fs::create_dir_all(&to)?;
    std::fs::write(to.join("profile.dat"), bytes)?;
    Ok(true)
}

/// Takes everything off again that could sign the user in.
pub fn forget(prefix: &Path) {
    for home in std::fs::read_dir(prefix.join("drive_c/users")).into_iter().flatten().flatten() {
        for p in std::fs::read_dir(home.path().join("Documents/Rockstar Games/Social Club/Profiles")).into_iter().flatten().flatten() { let _ = std::fs::remove_file(p.path().join("profile.dat")); }
    }
}
