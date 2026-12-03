package com.evenly.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InviteQrTest {
    private val code = "01234567-89ab-4def-8abc-0123456789ab"

    @Test fun acceptsPublishedEvenlyLinksAndManualInviteCodes() {
        assertEquals(code, InviteQr.parse(InviteQr.link(code), linkOnly = true))
        assertEquals(code, InviteQr.parse("  ${code.uppercase()}  "))
        assertNull(InviteQr.parse(code, linkOnly = true))
        assertEquals("https://evenly-expenses.onrender.com/join/?join=$code", InviteQr.link(code))
    }

    @Test fun rejectsNonInviteQrFormats() {
        val invalid = listOf(
            "http://evenly-expenses.onrender.com/?join=$code",
            "https://evenly-expenses.onrender.com.example.org/?join=$code",
            "https://example.org/?join=$code",
            "https://evenly-expenses.onrender.com:443/?join=$code",
            "https://evenly-expenses.onrender.com/profile?join=$code",
            "https://user@evenly-expenses.onrender.com/?join=$code",
            "https://evenly-expenses.onrender.com/%2f?join=$code",
            "https://evenly-expenses.onrender.com/?join=$code&join=$code",
            "https://evenly-expenses.onrender.com/?join=$code#join",
            "https://evenly-expenses.onrender.com/?join=not-a-code"
        )
        invalid.forEach { assertNull(it, InviteQr.parse(it, linkOnly = true)) }
    }

    @Test fun appLinkClaimsOnlyTheDedicatedRouteAndKeepsOldQrCodesScannable() {
        val base = "https://evenly-expenses.onrender.com"
        assertEquals(code, InviteQr.parseAppLink("$base/join?join=$code"))
        assertEquals(code, InviteQr.parseAppLink("$base/join/?join=$code"))
        assertEquals(code, InviteQr.parse("$base/?join=$code", linkOnly = true))
        val invalid = listOf(
            "$base/?join=$code", "$base/auth/callback?join=$code", "$base/join/extra?join=$code",
            "$base/join/?join=$code&invite=$code", "$base/join/?join=$code#preview",
            "$base/%6aoin/?join=$code", "$base/join/?join=%30${code.drop(1)}", code,
            "https://evenly-expenses.onrender.com.attacker.invalid/join/?join=$code"
        )
        invalid.forEach { assertNull(it, InviteQr.parseAppLink(it)) }
    }

    @Test fun encodedQrCanBeDecodedBackToExactlyTheSameLink() {
        val size = 360
        val qr = InviteQr.encode(code, size)
        val frame = ByteArray(size * size) { pixel -> if (qr[pixel % size, pixel / size]) 0 else 255.toByte() }
        assertEquals(InviteQr.link(code), InviteQr.decode(frame, size, size))
        val rotated = ByteArray(frame.size) { pixel -> frame[(size - 1 - pixel % size) * size + pixel / size] }
        assertEquals(InviteQr.link(code), InviteQr.decode(rotated, size, size))
    }

    @Test fun sharePathsAllowOnlyGeneratedInvitePngNames() {
        assertTrue(InviteQr.fileNameAllowed("$code.png"))
        assertFalse(InviteQr.fileNameAllowed("../$code.png"))
        assertFalse(InviteQr.fileNameAllowed("$code.html"))
    }
}
