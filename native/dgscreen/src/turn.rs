//! Finds out by itself how a game turns the view: the app pushes the stick (or moves the mouse), this
//! looks at small grey copies of the game's pictures and sees how fast they move sideways. One full
//! turn, noticed because the first picture comes back, makes degrees of it. Then the stick is let back
//! step by step, down to where nothing moves any more. No Android and no graphics in here.
//!
//! How fast a picture moves is not how fast the view turns: a camera that circles a figure sees near walls
//! rush by. So the pictures of the full turn are kept, each with its direction, and later ones are looked up
//! among them.

pub const W: usize = 320;
pub const H: usize = 180;

/// The one at work. While there is one, every picture of the game comes by here (post.rs).
pub static WATCH: std::sync::Mutex<Option<Turner>> = std::sync::Mutex::new(None);
pub fn watching() -> bool { WATCH.lock().unwrap().as_ref().is_some_and(|t| t.done.is_none()) }

/// One small picture and when it was made, in nanoseconds.
pub struct Small { pub at: u64, pub px: Vec<u8> }

const BLOCK: usize = 16;
/// The furthest a picture can have moved between two that are compared.
const FAR: i32 = 64;

/// How far the picture moved to the left from `a` to `b`, in points, as most of it says that moved at
/// all: a figure in the middle and what is written on the screen stand still. None when nothing can be told.
pub fn moved(a: &[u8], b: &[u8]) -> Option<f32> {
    let mut votes: Vec<(f32, f32)> = Vec::new();
    for y in (18..H - 18 - BLOCK).step_by(16) { for x in (72..W - 72 - BLOCK + 1).step_by(16) {
        let row = |p: &[u8], x: usize, y: usize| -> [i32; BLOCK] { let r = &p[y * W + x..][..BLOCK]; std::array::from_fn(|i| r[i] as i32) };
        // Only upright edges can say anything about sideways.
        let mut edges = 0;
        for j in (0..BLOCK).step_by(2) { let r = row(b, x, y + j); for i in 1..BLOCK { edges += (r[i] - r[i - 1]).abs(); } }
        if edges < 8 * 15 / 2 { continue; }
        let sad = |d: i32| -> i32 {
            let mut s = 0;
            for j in (0..BLOCK).step_by(2) { let (p, q) = (&a[(y + j) * W + (x as i32 + d) as usize..][..BLOCK], &b[(y + j) * W + x..][..BLOCK]); for i in 0..BLOCK { s += (p[i] as i32 - q[i] as i32).abs(); } }
            s
        };
        let all: Vec<i32> = (-8..=FAR).map(sad).collect();
        let (n, &best) = all.iter().enumerate().min_by_key(|(_, s)| **s).unwrap();
        let mean = all.iter().sum::<i32>() / all.len() as i32;
        // A place that looks the same everywhere, or one that is nowhere to be found.
        if best * 2 > mean || n == 0 || n == all.len() - 1 { continue; }
        let (l, c, r) = (all[n - 1] as f32, best as f32, all[n + 1] as f32);
        let part = if l + r - 2.0 * c > 0.0 { 0.5 * (l - r) / (l + r - 2.0 * c) } else { 0.0 };
        votes.push((n as f32 - 8.0 + part.clamp(-0.5, 0.5), (mean - best) as f32));
    } }
    let whole: f32 = votes.iter().map(|v| v.1).sum();
    if votes.len() < 5 { return None; }
    let mut going: Vec<_> = votes.into_iter().filter(|v| v.0.abs() > 0.3).collect();
    let part: f32 = going.iter().map(|v| v.1).sum();
    if part < whole * 0.3 { return Some(0.0); }
    going.sort_by(|p, q| p.0.total_cmp(&q.0));
    let mut sum = 0.0;
    going.iter().find(|v| { sum += v.1; sum >= part / 2.0 }).map(|v| v.0)
}

/// How much `b` looks like `a`, up to 1, and how far it lies beside it (as in [moved]).
pub fn alike(a: &[u8], b: &[u8]) -> (f32, f32) {
    const SIDE: i32 = 24;
    let score = |d: i32| -> f32 {
        let (mut n, mut sa, mut sb, mut aa, mut bb, mut ab) = (0f64, 0f64, 0f64, 0f64, 0f64, 0f64);
        for y in (12..H - 12).step_by(4) { for x in (SIDE as usize..W - SIDE as usize).step_by(3) {
            // The middle belongs to a figure that is always there.
            if (120..200).contains(&x) && y > 50 { continue; }
            let (p, q) = (a[y * W + (x as i32 + d) as usize] as f64, b[y * W + x] as f64);
            n += 1.0; sa += p; sb += q; aa += p * p; bb += q * q; ab += p * q;
        } }
        let (va, vb) = (aa - sa * sa / n, bb - sb * sb / n);
        if va < n || vb < n { 0.0 } else { ((ab - sa * sb / n) / (va * vb).sqrt()) as f32 }
    };
    let all: Vec<f32> = (-SIDE..=SIDE).map(score).collect();
    let (n, &best) = all.iter().enumerate().max_by(|p, q| p.1.total_cmp(q.1)).unwrap();
    let part = if n > 0 && n + 1 < all.len() { let (l, r) = (all[n - 1], all[n + 1]); let k = l + r - 2.0 * best; if k < 0.0 { (0.5 * (l - r) / k).clamp(-0.5, 0.5) } else { 0.0 } } else { 0.0 };
    (best, n as f32 - SIDE as f32 + part)
}

/// The pictures of one whole turn at an even speed, with their directions in degrees.
struct Map { pictures: Vec<(f32, Vec<u8>)> }

impl Map {
    /// The direction of a picture, and how sure that is (0 to 1). `near`: where it should be, when that is known.
    fn find(&self, p: &[u8], near: Option<f32>) -> Option<(f32, f32)> {
        let n = self.pictures.len();
        if n < 12 { return None; }
        let step = |i: usize| (self.pictures[(i + 1) % n].0 - self.pictures[i].0).rem_euclid(360.0);
        // Roughly first, on every sixth line.
        let mut best = (f32::MIN, 0);
        for i in 0..n {
            if let Some(d) = near { let off = (self.pictures[i].0 - d + 540.0).rem_euclid(360.0) - 180.0; if off.abs() > 25.0 { continue; } }
            let s = rough(&self.pictures[i].1, p);
            if s > best.0 { best = (s, i); }
        }
        // Then between the two that lie around it, by how far it lies beside each.
        let mut found: Option<(f32, f32)> = None;
        for i in [(best.1 + n - 1) % n, best.1] {
            let j = (i + 1) % n;
            let ((la, a), (lb, b)) = (alike(&self.pictures[i].1, p), alike(&self.pictures[j].1, p));
            let gap = a - b;
            if gap < 0.5 { continue; }
            let part = a / gap;
            if !(-0.3..=1.3).contains(&part) { continue; }
            let sure = la.max(lb) - (part - 0.5).abs().max(0.5) * 0.02;
            if found.is_none_or(|f| sure > f.1) { found = Some(((self.pictures[i].0 + part * step(i)).rem_euclid(360.0), sure)); }
        }
        found
    }
}

/// How alike two pictures are where they lie, quickly.
fn rough(a: &[u8], b: &[u8]) -> f32 {
    let (mut n, mut sa, mut sb, mut aa, mut bb, mut ab) = (0i64, 0i64, 0i64, 0i64, 0i64, 0i64);
    for y in (12..H - 12).step_by(6) { for x in (8..W - 8).step_by(4) {
        if (120..200).contains(&x) && y > 50 { continue; }
        let (p, q) = (a[y * W + x] as i64, b[y * W + x] as i64);
        n += 1; sa += p; sb += q; aa += p * p; bb += q * q; ab += p * q;
    } }
    let (va, vb) = ((n * aa - sa * sa) as f64, (n * bb - sb * sb) as f64);
    if va <= 0.0 || vb <= 0.0 { 0.0 } else { ((n * ab - sa * sb) as f64 / (va * vb).sqrt()) as f32 }
}

/// What was found: the part of the stick's way that does nothing (0 to 1), degrees a second with the stick
/// all the way, the curve (1 = straight, 2 = squared); `spread` = how far the measurements lie from that,
/// as a part. For a mouse only `top`, at the speed it was moved with.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Found { pub dead: f32, pub top: f32, pub curve: f32, pub spread: f32 }

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Why { Still, Lost, Blind }

#[derive(Clone, Copy, Debug, PartialEq)]
enum Step { Rest, Full, Level }

pub struct Turner {
    mouse: bool,
    step: Step,
    since: u64,
    began: u64,
    /// What the next picture is compared with, and what has been measured in this step.
    key: Option<Small>,
    from: u64,
    way: f32,
    lost: u32,
    /// The turn: the first picture, how far it has gone since, and how alike each later one was: way, time, likeness.
    first: Option<Small>,
    kept: Vec<(u64, Vec<u8>)>,
    map: Option<Map>,
    /// In this step: when and which way, the turns added up.
    ways: Vec<(u64, f32)>,
    seen: Vec<(f32, f64, f32)>,
    rest: f32,
    pace: f32,
    top: f32,
    level: usize,
    pub points: Vec<(f32, f32)>,
    pub pictures: u32,
    pub done: Option<Result<Found, Why>>,
}

const LEVELS: [f32; 15] = [0.9, 0.8, 0.7, 0.6, 0.53, 0.46, 0.4, 0.35, 0.3, 0.26, 0.22, 0.18, 0.14, 0.1, 0.06];
const MS: u64 = 1_000_000;

impl Turner {
    pub fn new(mouse: bool, now: u64) -> Self {
        Turner { mouse, step: Step::Rest, since: now, began: now, key: None, from: 0, way: 0.0, lost: 0, first: None, kept: vec![], map: None, ways: vec![], seen: vec![], rest: 0.0, pace: 0.0, top: 0.0, level: 0, points: vec![], pictures: 0, done: None }
    }

    /// Where the stick is to stand now; for a mouse 1 = moving.
    pub fn stick(&self) -> f32 {
        if self.done.is_some() { return 0.0; }
        match self.step { Step::Rest => 0.0, Step::Full => 1.0, Step::Level => LEVELS[self.level] }
    }

    /// 0 to 1, for the eye.
    pub fn progress(&self) -> f32 {
        match (self.done, self.step) { (Some(_), _) => 1.0, (_, Step::Rest) => 0.02, (_, Step::Full) => 0.05 + 0.45 * (self.way / 2000.0).min(1.0), (_, Step::Level) => 0.5 + 0.5 * self.level as f32 / LEVELS.len() as f32 }
    }

    fn go(&mut self, s: Step, now: u64) { (self.step, self.since, self.key, self.way, self.from, self.lost) = (s, now, None, 0.0, 0, 0); self.ways.clear(); }

    /// Adds up the movement. The picture to compare with stays the same until it has moved far enough to be measured well.
    fn follow(&mut self, s: Small) -> bool {
        let Some(k) = &self.key else { self.from = s.at; self.key = Some(s); return true };
        match moved(&k.px, &s.px) {
            None => { self.lost += 1; if self.lost > 8 { self.key = Some(s); self.lost = 0; } false }
            Some(d) => {
                self.lost = 0;
                if d.abs() > 12.0 || s.at - k.at > 500 * MS { self.way += d; self.key = Some(s); true } else { false }
            }
        }
    }

    /// Degrees a second in this step: the straight line through all directions seen.
    fn turning(&self) -> Option<f32> {
        let n = self.ways.len() as f64;
        let t0 = self.ways.first()?.0;
        if self.ways.last()?.0 - t0 < 200 * MS { return None; }
        let (mut st, mut sw, mut tt, mut tw) = (0f64, 0f64, 0f64, 0f64);
        for (t, w) in &self.ways { let (t, w) = ((t - t0) as f64 / 1e9, *w as f64); st += t; sw += w; tt += t * t; tw += t * w; }
        Some(((n * tw - st * sw) / (n * tt - st * st)) as f32)
    }

    fn speed(&self) -> f32 { match &self.key { Some(k) if k.at > self.from => self.way / ((k.at - self.from) as f32 / 1e9), _ => 0.0 } }

    pub fn see(&mut self, s: Small) {
        if self.done.is_some() || s.at < self.since { return; }
        self.pictures += 1;
        let now = s.at;
        if now - self.began > 60_000 * MS { self.done = Some(Err(Why::Lost)); return; }
        let t = (now - self.since) / MS;
        match self.step {
            // How much the picture moves by itself: breathing, swaying.
            Step::Rest => {
                if t < 200 { return; }
                self.follow(s);
                if t > 1300 { self.rest = self.speed().abs(); self.go(Step::Full, now); }
            }
            Step::Full => {
                // Many games take a moment to get up to speed.
                if t < 900 { return; }
                if let Some(f) = &self.first {
                    let (like, beside) = alike(&f.px, &s.px);
                    let on = self.key.as_ref().and_then(|k| moved(&k.px, &s.px)).unwrap_or(0.0);
                    self.seen.push((self.way + on - beside, now as f64, like));
                } else { self.first = Some(Small { at: s.at, px: s.px.clone() }); }
                if self.kept.len() < 420 && self.kept.last().is_none_or(|k| s.at - k.0 > 10 * MS) { self.kept.push((s.at, s.px.clone())); }
                self.follow(s);
                let v = self.speed();
                if t > 2500 && v < (self.rest * 3.0).max(6.0) { self.done = Some(Err(if self.way == 0.0 && self.from == 0 { Why::Blind } else { Why::Still })); return; }
                if self.way > 700.0 || t > 25_000 { if let Some((way, at)) = self.turned(t > 25_000 || self.way > 3300.0) {
                    let f = self.first.as_ref().unwrap().at as f64;
                    self.top = (360.0 / ((at - f) / 1e9)) as f32;
                    self.pace = way / ((at - f) / 1e9) as f32;
                    if self.mouse { self.done = Some(Ok(Found { dead: 0.0, top: self.top, curve: 1.0, spread: 0.0 })); return; }
                    // The pictures up to where it was round, each with its direction; none needed closer than a degree and a half.
                    let mut pictures: Vec<(f32, Vec<u8>)> = Vec::new();
                    for (t, px) in std::mem::take(&mut self.kept) {
                        let d = (360.0 * (t as f64 - f) / (at - f)) as f32;
                        if d < 359.0 && pictures.last().is_none_or(|p| d - p.0 >= 1.5) { pictures.push((d, px)); }
                    }
                    self.map = Some(Map { pictures });
                    self.points.push((1.0, 1.0));
                    self.go(Step::Level, now);
                } else if t > 25_000 || self.way > 3300.0 { self.done = Some(Err(Why::Lost)); } }
            }
            Step::Level => {
                if t < 250 { return; }
                let near = self.ways.last().map(|w| w.1.rem_euclid(360.0));
                if let Some((d, _)) = self.map.as_ref().and_then(|m| m.find(&s.px, near).filter(|f| f.1 > 0.6).or_else(|| m.find(&s.px, None))).filter(|f| f.1 > 0.6) {
                    let w = self.ways.last().map_or(d, |l| l.1 + (d - l.1 + 540.0).rem_euclid(360.0) - 180.0);
                    self.ways.push((s.at, w));
                }
                self.follow(s);
                let v = self.speed();
                // Slow ones take longer to measure.
                if t < 600 || (v.abs() < 60.0 && t < 1300) { return; }
                let moves = v > (self.rest * 2.0).max(1.0);
                let part = self.turning().map(|w| w / self.top).filter(|_| self.ways.len() >= 8).unwrap_or(v / self.pace);
                self.points.push((LEVELS[self.level], if moves && part > 0.0005 { part } else { 0.0 }));
                let n = self.points.len();
                let still = !moves && n > 1 && self.points[n - 2].1 == 0.0;
                if still || self.level + 1 == LEVELS.len() { self.done = Some(self.fit()); } else { self.level += 1; self.go(Step::Level, now); }
            }
        }
    }

    /// Where the first picture came back: the first of the best likenesses. `last`: nothing more will come.
    fn turned(&self, last: bool) -> Option<(f32, f64)> {
        let far: Vec<_> = self.seen.iter().filter(|s| s.0 > 480.0).collect();
        let best = far.iter().map(|s| s.2).fold(0.0, f32::max);
        // In between nothing may look like it, or it says nothing.
        let mut sorted: Vec<f32> = far.iter().map(|s| s.2).collect();
        if sorted.is_empty() { return None; }
        sorted.sort_by(f32::total_cmp);
        let usual = sorted[sorted.len() * 7 / 10];
        if best < 0.55 || best - usual < 0.2 { return None; }
        // A turn is over once it is clearly past; while nothing was really alike, a better place may still come.
        let i = far.iter().position(|s| s.2 > best - 0.04)?;
        let mut top = i;
        while top + 1 < far.len() && far[top + 1].0 - far[i].0 < 60.0 { top += 1; }
        let top = (i..=top).max_by(|&p, &q| far[p].2.total_cmp(&far[q].2))?;
        let past = far.last()?.0 - far[top].0;
        if !last && (past < 80.0 || best < 0.82) { return None; }
        // `way` is where the first picture would lie exactly in the middle; the time belongs to it.
        let (w0, t0) = (far[top].0, far[top].1);
        let v = self.speed() as f64 / 1e9;
        let f = self.first.as_ref()?.at as f64;
        // From the steady speed the exact moment: the picture seen then lay `beside` it.
        Some((w0, if v > 0.0 { let on = (t0 - f) * v; t0 + (w0 as f64 - on) / v * 1.0_f64.min(1.0) } else { t0 }))
    }

    fn fit(&self) -> Result<Found, Why> {
        let going: Vec<_> = self.points.iter().filter(|p| p.1 > 0.0).collect();
        if going.len() < 3 { return Err(Why::Lost); }
        let low = going.iter().map(|p| p.0).fold(1.0, f32::min);
        let least = (self.rest * 2.0).max(1.0) / self.pace;
        let mut best = (f32::MAX, 0.0, 1.0);
        let mut d = 0.0;
        while d < low { let mut c = 0.4; while c <= 4.0 {
            let says = |x: f32| if x <= d { 0.0 } else { ((x - d) / (1.0 - d)).powf(c) };
            let mut e = 0.0;
            for p in &self.points {
                let m = says(p.0);
                e += if p.1 > 0.0 { let w = (p.1 / (least * 4.0)).min(1.0); let q = (m.max(1e-5) / p.1).ln(); w * q * q } else if m > least { let q = (m / least).ln(); q * q } else { 0.0 };
            }
            if e < best.0 { best = (e, d, c); }
            c += 0.02;
        } d += 0.004; }
        Ok(Found { dead: best.1, top: self.top, curve: best.2, spread: (best.0 / self.points.len() as f32).sqrt() })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    struct Dice(u32);
    impl Dice { fn roll(&mut self) -> f32 { self.0 ^= self.0 << 13; self.0 ^= self.0 >> 17; self.0 ^= self.0 << 5; (self.0 >> 8) as f32 / (1u32 << 24) as f32 } }

    /// Walls all around: patches of light and dark in several sizes.
    fn world(seed: u32) -> Vec<f32> {
        let (w, h) = (2048usize, 512usize);
        let mut d = Dice(seed); let mut out = vec![0f32; w * h];
        for (size, power) in [(128usize, 50.0f32), (48, 40.0), (16, 28.0), (6, 16.0)] {
            let (n, m) = (w / size + 1, h / size + 2);
            let grid: Vec<f32> = (0..n * m).map(|_| d.roll() - 0.5).collect();
            for y in 0..h { for x in 0..w {
                let (gx, gy) = (x as f32 / size as f32, y as f32 / size as f32);
                let (i, j) = (gx as usize, gy as usize); let (fx, fy) = (gx - i as f32, gy - j as f32);
                let at = |i: usize, j: usize| grid[j * n + if i * size >= w { 0 } else { i }];
                out[y * w + x] += power * ((at(i, j) * (1.0 - fx) + at(i + 1, j) * fx) * (1.0 - fy) + (at(i, j + 1) * (1.0 - fx) + at(i + 1, j + 1) * fx) * fy);
            } }
        }
        out
    }

    /// What a camera sees that looks `yaw` degrees to the right, with a figure in the middle and writing at the edge.
    fn look(world: &[f32], yaw: f32, fov: f32, dark: f32, d: &mut Dice) -> Vec<u8> { orbit(world, yaw, fov, dark, 0.0, d) }

    /// The same with a camera that circles a figure at `round`; walls stand one to three away.
    fn orbit(world: &[f32], yaw: f32, fov: f32, dark: f32, round: f32, d: &mut Dice) -> Vec<u8> {
        let f = W as f32 / 2.0 / (fov / 2.0).to_radians().tan();
        let place = |a: f32| -> f32 {
            if round == 0.0 { return a; }
            let c = (-round * yaw.to_radians().cos(), -round * yaw.to_radians().sin());
            let mut p = a;
            for _ in 0..12 {
                let r = 2.0 + (p.to_radians() * 2.0 + 0.6).sin() * 0.7 + (p.to_radians() * 5.0).sin() * 0.25;
                let (x, y) = (r * p.to_radians().cos() - c.0, r * p.to_radians().sin() - c.1);
                p += (a - y.atan2(x).to_degrees() + 540.0).rem_euclid(360.0) - 180.0;
            }
            p
        };
        let mut out = vec![0u8; W * H];
        for x in 0..W {
            let u = x as f32 - W as f32 / 2.0; let a = place(yaw + (u / f).atan().to_degrees());
            let wx = (a.rem_euclid(360.0) / 360.0 * 2048.0) as f32; let far = (u * u + f * f).sqrt();
            let (i, fx) = (wx as usize % 2048, wx.fract());
            for y in 0..H {
                let wy = (256.0 + ((y as f32 - 90.0) / far).atan().to_degrees() * 2048.0 / 360.0).clamp(0.0, 510.0) as usize;
                let v = world[wy * 2048 + i] * (1.0 - fx) + world[wy * 2048 + (i + 1) % 2048] * fx;
                let figure = (135..185).contains(&x) && y > 60; let text = y < 14 && x < 90 || y > 165 && x > 230;
                let v = if figure { 60.0 + ((x * 7 + y * 13) % 50) as f32 } else if text { ((x / 3 + y / 5) % 2) as f32 * 200.0 } else { 110.0 + v };
                out[y * W + x] = (v * dark + (d.roll() - 0.5) * 5.0).clamp(0.0, 255.0) as u8;
            }
        }
        out
    }

    struct Game { dead: f32, curve: f32, top: f32, fov: f32, fps: f32, sway: f32, dark: f32, round: f32 }

    fn run(g: &Game, seed: u32, mouse: bool) -> (Turner, f32) {
        let w = world(seed); let mut d = Dice(seed + 7);
        let (mut yaw, mut speed, mut now) = (seed as f32 * 37.0, 0f32, 1_000_000_000u64);
        let mut t = Turner::new(mouse, now); let start = now;
        let mut late = std::collections::VecDeque::from(vec![0f32; (0.05 * g.fps) as usize + 1]);
        while t.done.is_none() {
            late.push_back(t.stick()); let x = late.pop_front().unwrap();
            let want = if mouse { x * g.top } else if x <= g.dead { 0.0 } else { g.top * ((x - g.dead) / (1.0 - g.dead)).powf(g.curve) };
            speed += (want - speed) * (1.0 - (-1.0 / g.fps / 0.05).exp());
            yaw += speed / g.fps; now += (1e9 / g.fps) as u64;
            let s = now as f32 / 1e9; let sway = g.sway * (s * 1.7).sin();
            t.see(Small { at: now, px: orbit(&w, yaw + sway, g.fov, g.dark, g.round, &mut d) });
        }
        (t, (now - start) as f32 / 1e9)
    }

    #[test]
    fn a_turned_picture_is_measured() {
        let w = world(3); let mut d = Dice(5); let f = 160.0 / 40f32.to_radians().tan();
        let a = look(&w, 10.0, 80.0, 1.0, &mut d);
        for turn in [0.0f32, 0.3, 1.0, 5.0, 12.0] {
            let m = moved(&a, &look(&w, 10.0 + turn, 80.0, 1.0, &mut d)).unwrap();
            let want = f * turn.to_radians().tan();
            assert!((m - want).abs() < want * 0.2 + 0.25, "{turn}: {m} for {want}");
        }
        let (same, _) = alike(&a, &look(&w, 10.0, 80.0, 1.0, &mut d)); let (other, _) = alike(&a, &look(&w, 100.0, 80.0, 1.0, &mut d));
        assert!(same > 0.95 && other < 0.6, "{same} {other}");
        assert_eq!(moved(&vec![40; W * H], &vec![40; W * H]), None);
    }

    #[test]
    fn games_are_found_out() {
        for (n, g) in [
            Game { dead: 0.24, curve: 1.0, top: 120.0, fov: 80.0, fps: 60.0, sway: 0.0, dark: 1.0, round: 0.0 }, Game { dead: 0.265, curve: 1.5, top: 180.0, fov: 90.0, fps: 60.0, sway: 0.1, dark: 1.0, round: 0.0 },
            Game { dead: 0.2, curve: 2.0, top: 150.0, fov: 70.0, fps: 40.0, sway: 0.05, dark: 0.5, round: 0.0 }, Game { dead: 0.1, curve: 1.8, top: 90.0, fov: 60.0, fps: 30.0, sway: 0.0, dark: 1.0, round: 0.0 },
            Game { dead: 0.3, curve: 1.2, top: 60.0, fov: 45.0, fps: 60.0, sway: 0.1, dark: 0.6, round: 0.0 }, Game { dead: 0.25, curve: 2.66, top: 209.0, fov: 80.0, fps: 55.0, sway: 0.05, dark: 0.3, round: 0.0 },
            Game { dead: 0.25, curve: 2.0, top: 209.0, fov: 80.0, fps: 55.0, sway: 0.05, dark: 0.4, round: 0.6 }, Game { dead: 0.3, curve: 1.5, top: 120.0, fov: 70.0, fps: 45.0, sway: 0.0, dark: 0.8, round: 0.9 },
            Game { dead: 0.0, curve: 1.0, top: 240.0, fov: 100.0, fps: 60.0, sway: 0.0, dark: 1.0, round: 0.0 }, Game { dead: 0.15, curve: 3.0, top: 300.0, fov: 85.0, fps: 60.0, sway: 0.0, dark: 1.0, round: 0.0 },
        ].iter().enumerate() {
            let (t, secs) = run(g, n as u32 + 11, false);
            println!("{n}: dead {} curve {} top {} round {} -> {:?} in {secs:.1} s", g.dead, g.curve, g.top, g.round, t.done);
            for p in &t.points { let real = ((p.0 - g.dead).max(0.0) / (1.0 - g.dead)).powf(g.curve); print!(" {:.2}:{:.3}/{:.3}", p.0, p.1, real); } println!();
            let f = t.done.unwrap().unwrap();
            assert!((f.top / g.top - 1.0).abs() < 0.03, "top {} for {}", f.top, g.top);
            // What counts: how fast the game turns at every stick, down to a few degrees a second.
            for x in [0.3f32, 0.4, 0.5, 0.65, 0.8, 1.0] {
                let real = g.top * ((x - g.dead).max(0.0) / (1.0 - g.dead)).powf(g.curve); let says = f.top * ((x - f.dead).max(0.0) / (1.0 - f.dead)).powf(f.curve);
                assert!((says - real).abs() < real * 0.12 + 1.0, "{n} at {x}: {says} for {real}");
            }
        }
    }

    #[test]
    fn nothing_that_turns_is_said_so() {
        let (t, _) = run(&Game { dead: 1.0, curve: 1.0, top: 0.0, fov: 80.0, fps: 60.0, sway: 0.1, dark: 1.0, round: 0.0 }, 5, false);
        assert_eq!(t.done, Some(Err(Why::Still)));
        let mut t = Turner::new(false, 0); let mut now = 0;
        while t.done.is_none() { now += 16 * MS; t.see(Small { at: now, px: vec![0; W * H] }); }
        assert!(matches!(t.done, Some(Err(_))));
        let (t, _) = run(&Game { dead: 0.0, curve: 1.0, top: 75.0, fov: 80.0, fps: 60.0, sway: 0.0, dark: 1.0, round: 0.0 }, 9, true);
        assert!((t.done.unwrap().unwrap().top - 75.0).abs() < 2.0);
    }
}
