//! Another graphics card for games that draw with Vulkan themselves: DG_CARD=vendor:device:name. DXVK, vkd3d and Zink
//! get to know the real one, as they work around faults of single drivers; what the game sees they are told elsewhere.

use crate::{api, instance};
use ash::vk;
use std::ffi::c_char;
use std::sync::OnceLock;

#[derive(Debug, PartialEq, Eq)]
struct Card { vendor: u32, device: u32, name: String }

fn read(text: &str) -> Option<Card> {
    let mut p = text.splitn(3, ':');
    let mut number = || u32::from_str_radix(p.next()?, 16).ok().filter(|&n| n > 0 && n < 0x10000);
    let (vendor, device) = (number()?, number()?);
    Some(Card { vendor, device, name: p.next()?.into() })
}

fn chosen() -> Option<&'static Card> {
    static CARD: OnceLock<Option<Card>> = OnceLock::new();
    CARD.get_or_init(|| read(&std::env::var("DG_CARD").ok()?)).as_ref()
}

fn put(c: &Card, p: &mut vk::PhysicalDeviceProperties) {
    (p.vendor_id, p.device_id, p.device_type) = (c.vendor, c.device, if c.vendor == 0x8086 { vk::PhysicalDeviceType::INTEGRATED_GPU } else { vk::PhysicalDeviceType::DISCRETE_GPU });
    p.device_name = [0; vk::MAX_PHYSICAL_DEVICE_NAME_SIZE];
    for (to, from) in p.device_name[..vk::MAX_PHYSICAL_DEVICE_NAME_SIZE - 1].iter_mut().zip(c.name.bytes()) { *to = from as c_char; }
}

pub fn tell(gpu: vk::PhysicalDevice, p: &mut vk::PhysicalDeviceProperties) {
    if let Some(c) = chosen() { if instance::api_of(gpu) == api::VULKAN { put(c, p); } }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_card_is_read_and_told() {
        let c = read("10de:2484:NVIDIA GeForce RTX 3070").unwrap();
        assert_eq!(c, Card { vendor: 0x10de, device: 0x2484, name: "NVIDIA GeForce RTX 3070".into() });
        for t in ["", "10de", "10de:2484", "0:1:x", "x:1:y", "12345:1:y"] { assert_eq!(read(t), None, "{t}"); }
        let mut p = vk::PhysicalDeviceProperties::default();
        put(&c, &mut p);
        assert_eq!((p.vendor_id, p.device_id, p.device_name_as_c_str().unwrap()), (0x10de, 0x2484, c"NVIDIA GeForce RTX 3070"));
        put(&Card { vendor: 1, device: 1, name: "x".repeat(400) }, &mut p);
        assert_eq!(p.device_name_as_c_str().unwrap().to_bytes().len(), 255);
    }
}
