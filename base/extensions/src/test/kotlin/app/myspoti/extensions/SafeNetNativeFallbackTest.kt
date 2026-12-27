/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.extensions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SafeNetNativeFallbackTest {
    @Test
    fun invalidByteLengthsReturnNull() {
        for (size in listOf(0, 1, 3, 5, 15, 17, 32)) {
            val raw = ByteArray(size)
            assertNull("Expected null for length $size", SafeNet.isPrivateAddress(raw))
            assertNull("Expected null in Kotlin fallback for length $size", SafeNet.isPrivateAddressKotlin(raw))
        }
    }

    @Test
    fun ipv4ClassificationMatchesKotlinReferenceAcrossBoundaries() {
        val cases = listOf(
            ipv4(0, 0, 0, 0) to true,
            ipv4(0, 255, 255, 255) to true,
            ipv4(1, 0, 0, 1) to false,
            ipv4(8, 8, 8, 8) to false,
            ipv4(10, 0, 0, 1) to true,
            ipv4(10, 255, 255, 255) to true,
            ipv4(100, 63, 255, 255) to false,
            ipv4(100, 64, 0, 0) to true,
            ipv4(100, 127, 255, 255) to true,
            ipv4(100, 128, 0, 0) to false,
            ipv4(127, 0, 0, 1) to true,
            ipv4(127, 255, 255, 254) to true,
            ipv4(169, 253, 255, 255) to false,
            ipv4(169, 254, 0, 1) to true,
            ipv4(169, 255, 0, 1) to false,
            ipv4(172, 15, 255, 255) to false,
            ipv4(172, 16, 0, 1) to true,
            ipv4(172, 31, 255, 255) to true,
            ipv4(172, 32, 0, 0) to false,
            ipv4(192, 0, 0, 1) to true,
            ipv4(192, 0, 1, 1) to false,
            ipv4(192, 168, 0, 1) to true,
            ipv4(192, 167, 255, 255) to false,
            ipv4(198, 17, 255, 255) to false,
            ipv4(198, 18, 0, 1) to true,
            ipv4(198, 19, 255, 255) to true,
            ipv4(198, 20, 0, 0) to false,
            ipv4(223, 255, 255, 255) to false,
            ipv4(224, 0, 0, 1) to true,
            ipv4(255, 255, 255, 255) to true,
        )
        for ((addr, expected) in cases) {
            assertEquals(expected, SafeNet.isPrivateAddress(addr))
            assertEquals(expected, SafeNet.isPrivateAddressKotlin(addr))
        }
    }

    @Test
    fun ipv6EncapsulationsAndRangesMatchKotlinReference() {
        val cases = listOf(
            // :: and ::1
            ipv6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) to true,
            ipv6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1) to true,
            // IPv4-compatible (::a.b.c.d)
            ipv6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 10, 0, 0, 1) to true,
            ipv6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 8, 8, 8, 8) to false,
            // IPv4-mapped (::ffff:a.b.c.d)
            ipv6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 127, 0, 0, 1) to true,
            ipv6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 8, 8, 8, 8) to false,
            // IPv4-translated RFC 2765 (::ffff:0:a.b.c.d)
            ipv6(0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 0, 0, 10, 0, 0, 1) to true,
            ipv6(0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 0, 0, 8, 8, 8, 8) to false,
            // NAT64 (64:ff9b::/96)
            ipv6(0, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0, 10, 0, 0, 1) to true,
            ipv6(0, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0, 8, 8, 8, 8) to false,
            // 6to4 (2002::/16)
            ipv6(0x20, 0x02, 192, 168, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) to true,
            ipv6(0x20, 0x02, 8, 8, 8, 8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) to false,
            // Teredo (2001:0000::/32, XOR 0xFF IPv4 in last 4 bytes)
            ipv6(0x20, 0x01, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 127 xor 0xff, 0 xor 0xff, 0 xor 0xff, 1 xor 0xff) to true,
            ipv6(0x20, 0x01, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 8 xor 0xff, 8 xor 0xff, 8 xor 0xff, 8 xor 0xff) to false,
            // ULA, link-local, site-local, multicast, discard
            ipv6(0xfc, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1) to true,
            ipv6(0xfd, 0x12, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1) to true,
            ipv6(0xfe, 0x80, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1) to true,
            ipv6(0xfe, 0xc0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1) to true,
            ipv6(0xff, 0x02, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1) to true,
            ipv6(0x01, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1) to true,
            // Public IPv6
            ipv6(0x26, 0x06, 0x47, 0x00, 0x47, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0x11, 0x11) to false,
            ipv6(0x20, 0x01, 0x48, 0x60, 0x48, 0x60, 0, 0, 0, 0, 0, 0, 0, 0, 0x88, 0x88) to false,
            ipv6(0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1) to false,
        )
        for ((addr, expected) in cases) {
            assertEquals(expected, SafeNet.isPrivateAddress(addr))
            assertEquals(expected, SafeNet.isPrivateAddressKotlin(addr))
        }
    }

    private fun ipv4(a: Int, b: Int, c: Int, d: Int): ByteArray =
        byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte())

    private fun ipv6(vararg octets: Int): ByteArray =
        ByteArray(octets.size) { i -> octets[i].toByte() }
}
