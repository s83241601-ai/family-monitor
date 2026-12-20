package app.familymonitor.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdminLogicTest {
    @Test fun serverUrlNormalization() {
        assertEquals("https://family.example.com", AdminLogic.normalizeServerUrl(" https://family.example.com/ "))
        assertEquals("http://10.0.2.2:8080", AdminLogic.normalizeServerUrl("http://10.0.2.2:8080/"))
        assertNull(AdminLogic.normalizeServerUrl("family.example.com"))
        assertNull(AdminLogic.normalizeServerUrl("ftp://family.example.com"))
        assertNull(AdminLogic.normalizeServerUrl("https://bad host"))
    }

    @Test fun screenStatusNeverClaimsActiveForPending() {
        assertEquals("Waiting for the family phone to accept", AdminLogic.screenStatusLabel("pending"))
        assertEquals("Declined on the family phone", AdminLogic.screenStatusLabel("declined"))
        assertEquals("Screen sharing is active", AdminLogic.screenStatusLabel("active"))
    }

    @Test fun deviceStatusPrefersSharingPaused() {
        val base = Device(
            id = "dev_1", name = "Phone", model = "Pixel", appVersion = "1.0", online = true, stale = false,
            sharingEnabled = false, batteryPct = 50.0, charging = false, lastSeen = null,
            lastLocationAt = null, lastUpdate = null, location = null, intervalSec = 30,
            retentionDays = 30, staleAfterSec = 120, screenSession = null,
        )
        assertEquals("Sharing paused", AdminLogic.deviceStatusLabel(base))
        assertEquals("Online", AdminLogic.deviceStatusLabel(base.copy(sharingEnabled = true)))
        assertEquals("Location stale", AdminLogic.deviceStatusLabel(base.copy(sharingEnabled = true, stale = true)))
        assertEquals("Offline · stale", AdminLogic.deviceStatusLabel(base.copy(sharingEnabled = true, stale = true, online = false)))
        assertEquals("Offline", AdminLogic.deviceStatusLabel(base.copy(sharingEnabled = true, online = false)))
    }
}
