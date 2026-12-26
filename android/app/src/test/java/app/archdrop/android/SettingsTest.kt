package app.archdrop.android

import org.junit.Assert.*
import org.junit.Test

class SettingsTest {
    @Test fun validateSettings() {
        assertTrue(Options("Phone", 53317).valid)
        assertFalse(Options("Phone", 65536).valid)
        assertFalse(Options("Phone", 80).valid)
        assertFalse(Options("  ").valid)
        assertFalse(Options("x\u202ey").valid)
        assertFalse(Options("a".repeat(65)).valid)
        assertFalse(Options("PC", theme = "Unknown").valid)
    }

    @Test fun saltedPinAndRateLimit() {
        var now = 0L
        val gate = PinGate { now }
        val hash = Pin.hash("001234")
        assertNotEquals(hash, Pin.hash("001234"))
        assertFalse(Pin.valid("12345"))
        assertFalse(Pin.valid("12345a"))
        assertEquals(200, gate.check("a", null, null))
        assertEquals(401, gate.check("a", null, hash))
        repeat(5) { assertEquals(401, gate.check("a", "999999", hash)) }
        assertEquals(429, gate.check("a", "001234", hash))
        assertEquals(200, gate.check("b", "001234", hash))
        now += 60_000_000_000L
        assertEquals(200, gate.check("a", "001234", hash))
    }
}
