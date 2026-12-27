// SPDX-License-Identifier: GPL-3.0-only
//! Raw IPv4/IPv6 private, loopback, link-local, multicast, and tunnel-encapsulation checks.

fn is_private_ipv4([a, b, c, _]: [u8; 4]) -> bool {
    a == 0
        || a == 10
        || a == 127
        || a >= 224
        || (a == 100 && (64..=127).contains(&b))
        || (a == 169 && b == 254)
        || (a == 172 && (16..=31).contains(&b))
        || (a == 192 && b == 168)
        || (a == 192 && b == 0 && c == 0)
        || (a == 198 && (18..=19).contains(&b))
}

fn is_private_ipv6(addr: [u8; 16]) -> bool {
    // ::, ::1, ::a.b.c.d (compatible), ::ffff:a.b.c.d (mapped)
    if addr[0..10].iter().all(|&x| x == 0) {
        let mapped = addr[10] == 0xff && addr[11] == 0xff;
        let compat = addr[10] == 0 && addr[11] == 0;
        if mapped || compat {
            return is_private_ipv4([addr[12], addr[13], addr[14], addr[15]]);
        }
    }
    // ::ffff:0:a.b.c.d (IPv4-translated, RFC 2765)
    if addr[0..8].iter().all(|&x| x == 0) && addr[8..12] == [0xff, 0xff, 0, 0] {
        return is_private_ipv4([addr[12], addr[13], addr[14], addr[15]]);
    }
    let first = u16::from_be_bytes([addr[0], addr[1]]);
    // NAT64 (64:ff9b::/96)
    if first == 0x0064 && addr[2] == 0xff && addr[3] == 0x9b {
        return is_private_ipv4([addr[12], addr[13], addr[14], addr[15]]);
    }
    // 6to4 (2002::/16)
    if first == 0x2002 {
        return is_private_ipv4([addr[2], addr[3], addr[4], addr[5]]);
    }
    // Teredo (2001:0000::/32): obfuscated IPv4 in last 4 bytes (XOR 0xFF)
    if first == 0x2001 && addr[2] == 0 && addr[3] == 0 {
        return is_private_ipv4([!addr[12], !addr[13], !addr[14], !addr[15]]);
    }
    (first & 0xfe00) == 0xfc00
        || (first & 0xffc0) == 0xfe80
        || (first & 0xffc0) == 0xfec0
        || (first & 0xff00) == 0xff00
        || (first == 0x0100 && addr[2..8].iter().all(|&x| x == 0))
}

/// Returns `Some(true)` if a raw 4-byte IPv4 or 16-byte IPv6 address is private,
/// loopback, link-local, multicast, CGNAT, or encapsulates a private IPv4 address
/// (IPv4-mapped, IPv4-compatible, IPv4-translated, NAT64, 6to4, Teredo).
/// Returns `None` for invalid byte lengths.
pub fn is_private_address(addr: &[u8]) -> Option<bool> {
    if let Ok(v4) = <[u8; 4]>::try_from(addr) {
        return Some(is_private_ipv4(v4));
    }
    if let Ok(v6) = <[u8; 16]>::try_from(addr) {
        return Some(is_private_ipv6(v6));
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classifies_ipv4_and_ipv6_encapsulations() {
        assert_eq!(is_private_address(&[127, 0, 0, 1]), Some(true));
        assert_eq!(is_private_address(&[100, 64, 0, 1]), Some(true));
        assert_eq!(is_private_address(&[8, 8, 8, 8]), Some(false));
        assert_eq!(is_private_address(&[0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 0, 0, 10, 0, 0, 1]), Some(true));
        assert_eq!(is_private_address(&[0, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0, 10, 0, 0, 1]), Some(true));
        assert_eq!(is_private_address(&[0, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0, 8, 8, 8, 8]), Some(false));
        assert_eq!(is_private_address(&[0x20, 0x02, 192, 168, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]), Some(true));
        assert_eq!(is_private_address(&[0x20, 0x01, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, !127, !0, !0, !1]), Some(true));
        assert_eq!(is_private_address(&[0x26, 0x06, 0x47, 0, 0x47, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x11, 0x11]), Some(false));
        assert_eq!(is_private_address(&[1, 2, 3]), None);
    }
}
