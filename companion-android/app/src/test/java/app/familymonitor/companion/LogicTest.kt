package app.familymonitor.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    @Test fun fixIsStaleWhenMissing() {
        assertTrue(Logic.isStale(null, 30, 1_000_000L))
    }

    @Test fun fixIsFreshWithinThreeIntervals() {
        val now = 1_000_000L
        assertFalse(Logic.isStale(now - 80_000L, 30, now))
    }

    @Test fun fixIsStaleAfterThreeIntervalsOrTwoMinutes() {
        val now = 10_000_000L
        assertTrue(Logic.isStale(now - 121_000L, 30, now))
        // A short interval never makes the threshold shorter than 2 minutes.
        assertFalse(Logic.isStale(now - 119_000L, 15, now))
        assertTrue(Logic.isStale(now - 121_000L, 15, now))
        // A long interval raises the threshold to three intervals (360s here).
        assertFalse(Logic.isStale(now - 300_000L, 120, now))
        assertTrue(Logic.isStale(now - 361_000L, 120, now))
    }

    @Test fun serverUrlMustBeHttpOrHttps() {
        assertEquals("https://family.example.com", Logic.normalizeServerUrl(" https://family.example.com/ "))
        assertEquals("http://10.0.2.2:8080", Logic.normalizeServerUrl("http://10.0.2.2:8080/"))
        assertNull(Logic.normalizeServerUrl("family.example.com"))
        assertNull(Logic.normalizeServerUrl("ftp://family.example.com"))
        assertNull(Logic.normalizeServerUrl("https://"))
        assertNull(Logic.normalizeServerUrl("https://bad host"))
    }

    @Test fun localAddressesAreRecognized() {
        assertTrue(Logic.isPrivateOrLoopback("http://10.0.2.2:8080"))
        assertTrue(Logic.isPrivateOrLoopback("http://192.168.1.20:8080"))
        assertFalse(Logic.isPrivateOrLoopback("https://family.example.com"))
    }
}
