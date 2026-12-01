package com.andrerinas.openheadunit.aap

import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class LocalHotspotPolicyTest {
    private fun net(name: String, ip: String, up: Boolean = true) = ApInterfaceCandidate(name, false, up, ip)

    @Test fun keepsFiveGhzOnTheStationChannelAndDefaultsTo36WithoutAStation() {
        assertEquals(40, LocalHotspotPolicy.preferredFiveGhzChannel(5200))
        assertEquals(149, LocalHotspotPolicy.preferredFiveGhzChannel(5745))
        assertEquals(36, LocalHotspotPolicy.preferredFiveGhzChannel(null))
        assertEquals(36, LocalHotspotPolicy.preferredFiveGhzChannel(-1))
        assertEquals(36, LocalHotspotPolicy.preferredFiveGhzChannel(2437))
    }

    @Test fun neverAdvertiseExistingStationOrForeignP2pOrCellularNetwork() {
        val existing = net("wlan0", "192.168.1.25")
        val ap = net("wlan1", "192.168.43.1")
        val candidates = listOf(existing, net("p2p0", "192.168.49.1"), net("seth_lte0", "10.0.1.1"), ap)
        assertEquals(ap, LocalHotspotPolicy.pick(candidates, setOf("192.168.1.25")))
        assertNull(LocalHotspotPolicy.pick(candidates - ap, setOf("192.168.1.25")))
    }

    @Test fun ambiguityAndDownInterfacesDoNotPublishCredentials() {
        assertNull(LocalHotspotPolicy.pick(listOf(net("wlan1", "192.168.43.1"), net("ap0", "192.168.44.1")), emptySet()))
        assertNull(LocalHotspotPolicy.pick(listOf(net("wlan1", "192.168.43.1", false)), emptySet()))
        assertNull(LocalHotspotPolicy.pick(listOf(net("apcli0", "192.168.43.1")), emptySet()))
    }

    @Test fun stationDhcpChangeDuringStartupIsNeverAdvertisedAsTheAp() {
        val station = net("wlan0", "192.168.1.26")
        assertNull(LocalHotspotPolicy.pick(listOf(station), setOf("192.168.1.25"), setOf("wlan0")))
        val ap = net("ap0", "192.168.43.1")
        assertEquals(ap, LocalHotspotPolicy.pick(listOf(station, ap), setOf("192.168.1.25"), setOf("wlan0")))
    }

    @Test fun derivesMacOnlyFromLinkLocalModifiedEui64() {
        assertEquals("00:11:22:33:44:55", LocalHotspotPolicy.eui64Mac(InetAddress.getByName("fe80::211:22ff:fe33:4455").address))
        assertNull(LocalHotspotPolicy.eui64Mac(InetAddress.getByName("2001::211:22ff:fe33:4455").address))
        assertNull(LocalHotspotPolicy.eui64Mac(InetAddress.getByName("fe80::1234:5678:1234:5678").address))
    }

    @Test fun localReservationNeverUsesGlobalHotspotTeardownOrP2p() {
        val transport = NativeTransport.fromSetting(2)
        assertEquals(NativeTransport.LOCAL_HOTSPOT, transport)
        assertFalse(WifiModePolicy.usesWifiDirect(3, 0, transport))
        assertFalse(UserExitHotspotPolicy.usesHeadUnitHotspot(3, 0, transport))
        assertFalse(LinkLossTeardownPolicy.shouldTearDown(LinkLossTrigger.WIFI_STATION_DISABLING, 3, 0, transport))
        assertEquals(UnusableBssidAction.ABORT, NativeCredentialsPolicy.onUnusableBssid(transport))
    }

    // --- the snapshot a start takes --------------------------------------------------------------

    // The re-init fault: the old reservation's interface still held 192.168.43.1 when the snapshot
    // was taken, Android 11+ gave the new reservation the same address, and pick() refused it until
    // the 25 s timeout fired.
    @Test fun aReInitTakesTheAddressItsOwnClosedReservationHeld() {
        val station = net("wlan0", "192.168.1.25")
        val oldAp = net("ap0", "192.168.43.1")
        val before = LocalHotspotPolicy.addressesBefore(listOf(station, oldAp), ownPrevious = "ap0" to "192.168.43.1")
        assertEquals(setOf("192.168.1.25"), before)
        val newAp = net("ap0", "192.168.43.1")
        assertEquals(newAp, LocalHotspotPolicy.pick(listOf(station, newAp), before, setOf("wlan0")))
    }

    @Test fun withoutAnOwnReservationEveryAddressHeldBeforeIsRefused() {
        val before = LocalHotspotPolicy.addressesBefore(listOf(net("ap0", "192.168.43.1")), ownPrevious = null)
        assertEquals(setOf("192.168.43.1"), before)
        assertNull(LocalHotspotPolicy.pick(listOf(net("ap0", "192.168.43.1")), before))
    }

    // Someone else's access point that happens to carry our old address on another interface (the
    // car's own hotspot) is still refused: only the exact interface and address are taken back.
    @Test fun onlyTheExactInterfaceAndAddressOfTheOwnReservationAreTakenBack() {
        val before = LocalHotspotPolicy.addressesBefore(
            listOf(net("wlan1", "192.168.43.1"), net("ap0", "192.168.44.1")),
            ownPrevious = "ap0" to "192.168.43.1",
        )
        assertEquals(setOf("192.168.43.1", "192.168.44.1"), before)
    }

    @Test fun interfacesWithoutAnAddressAddNothing() {
        assertEquals(emptySet<String>(), LocalHotspotPolicy.addressesBefore(listOf(ApInterfaceCandidate("ap0", false, true, null)), null))
    }

    // --- band --------------------------------------------------------------------------------

    @Test fun configurationMasksNameTheirBand() {
        assertNull(LocalHotspotPolicy.bandFromConfigMask(null))
        assertNull(LocalHotspotPolicy.bandFromConfigMask(0))
        assertEquals(LocalHotspotPolicy.Band.GHZ_2_4, LocalHotspotPolicy.bandFromConfigMask(1))
        assertEquals(LocalHotspotPolicy.Band.GHZ_5, LocalHotspotPolicy.bandFromConfigMask(2))
        assertEquals(LocalHotspotPolicy.Band.GHZ_5, LocalHotspotPolicy.bandFromConfigMask(2 or 4))
        // 2.4 GHz or 5 GHz: the platform may pick either.
        assertEquals(LocalHotspotPolicy.Band.UNKNOWN, LocalHotspotPolicy.bandFromConfigMask(1 or 2))
    }

    @Test fun legacyApBandNamesItsBand() {
        assertNull(LocalHotspotPolicy.bandFromLegacyApBand(null))
        assertEquals(LocalHotspotPolicy.Band.GHZ_2_4, LocalHotspotPolicy.bandFromLegacyApBand(0))
        assertEquals(LocalHotspotPolicy.Band.GHZ_5, LocalHotspotPolicy.bandFromLegacyApBand(1))
        assertEquals(LocalHotspotPolicy.Band.UNKNOWN, LocalHotspotPolicy.bandFromLegacyApBand(-1))
    }

    @Test fun frequenciesNameTheirBand() {
        assertEquals(LocalHotspotPolicy.Band.GHZ_2_4, LocalHotspotPolicy.bandFromFrequency(2412))
        assertEquals(LocalHotspotPolicy.Band.GHZ_2_4, LocalHotspotPolicy.bandFromFrequency(2484))
        assertEquals(LocalHotspotPolicy.Band.GHZ_5, LocalHotspotPolicy.bandFromFrequency(5180))
        assertEquals(LocalHotspotPolicy.Band.GHZ_5, LocalHotspotPolicy.bandFromFrequency(5955))
        assertEquals(LocalHotspotPolicy.Band.UNKNOWN, LocalHotspotPolicy.bandFromFrequency(0))
        assertEquals(LocalHotspotPolicy.Band.UNKNOWN, LocalHotspotPolicy.bandFromFrequency(null))
        assertEquals(LocalHotspotPolicy.Band.UNKNOWN, LocalHotspotPolicy.bandFromFrequency(-1))
    }

    // 2.4 GHz used to be refused outright, and an unreadable band failed after 6 s on API 30-32.
    // Every band is accepted now; only the video cap depends on it.
    @Test fun aLiveReadingOutranksTheConfigurationAndNothingIsRefused() {
        assertEquals(LocalHotspotPolicy.Band.GHZ_2_4, LocalHotspotPolicy.resolveBand(2437, LocalHotspotPolicy.Band.GHZ_5))
        assertEquals(LocalHotspotPolicy.Band.GHZ_5, LocalHotspotPolicy.resolveBand(5745, LocalHotspotPolicy.Band.GHZ_2_4))
        assertEquals(LocalHotspotPolicy.Band.GHZ_2_4, LocalHotspotPolicy.resolveBand(null, LocalHotspotPolicy.Band.GHZ_2_4))
        assertEquals(LocalHotspotPolicy.Band.GHZ_5, LocalHotspotPolicy.resolveBand(null, LocalHotspotPolicy.Band.GHZ_5))
        assertEquals(LocalHotspotPolicy.Band.UNKNOWN, LocalHotspotPolicy.resolveBand(null, null))
        assertEquals(LocalHotspotPolicy.Band.UNKNOWN, LocalHotspotPolicy.resolveBand(0, null))
    }

    @Test fun theRadioIsGivenABandHintOnlyForAKnownBand() {
        assertEquals("2.4 GHz", LocalHotspotPolicy.radioBandHint(LocalHotspotPolicy.Band.GHZ_2_4))
        assertEquals("5 GHz", LocalHotspotPolicy.radioBandHint(LocalHotspotPolicy.Band.GHZ_5))
        assertNull(LocalHotspotPolicy.radioBandHint(LocalHotspotPolicy.Band.UNKNOWN))
        assertNull(LocalHotspotPolicy.radioBandHint(null))
    }

    // --- video cap ---------------------------------------------------------------------------

    @Test fun theAppHotspotOn2_4GhzOrAnUnknownBandCapsTheVideo() {
        assertTrue(LocalHotspotPolicy.capsVideo(true, true, LocalHotspotPolicy.Band.GHZ_2_4))
        assertTrue(LocalHotspotPolicy.capsVideo(true, true, LocalHotspotPolicy.Band.UNKNOWN))
        assertTrue(LocalHotspotPolicy.capsVideo(true, true, null))
        assertFalse(LocalHotspotPolicy.capsVideo(true, true, LocalHotspotPolicy.Band.GHZ_5))
    }

    @Test fun usbAndEveryOtherRouteAreNeverCapped() {
        for (band in listOf<LocalHotspotPolicy.Band?>(null) + LocalHotspotPolicy.Band.values()) {
            assertFalse(LocalHotspotPolicy.capsVideo(wirelessSession = false, appHotspotRoute = true, band = band))
            assertFalse(LocalHotspotPolicy.capsVideo(wirelessSession = true, appHotspotRoute = false, band = band))
        }
    }

    @Test fun theFrameRateCapOnlyEverLowers() {
        assertEquals(30, LocalHotspotPolicy.cappedFrameRate(60, caps = true))
        assertEquals(30, LocalHotspotPolicy.cappedFrameRate(30, caps = true))
        assertEquals(60, LocalHotspotPolicy.cappedFrameRate(60, caps = false))
        assertEquals(30, LocalHotspotPolicy.cappedFrameRate(30, caps = false))
    }

    @Test fun theResolutionCeilingIs720p() {
        assertEquals(com.andrerinas.openheadunit.utils.Settings.Resolution._1280x720, LocalHotspotPolicy.CAPPED_RESOLUTION)
    }

    // --- security ----------------------------------------------------------------------------

    @Test fun wpa2AndTransitionAreJoinableSaeOnlyIsWarnedAndOpenIsNot() {
        assertEquals(LocalHotspotPolicy.Security.WPA2, LocalHotspotPolicy.security(1))
        assertEquals(LocalHotspotPolicy.Security.WPA2_WPA3_TRANSITION, LocalHotspotPolicy.security(2))
        assertEquals(LocalHotspotPolicy.Security.WPA3_SAE_ONLY, LocalHotspotPolicy.security(3))
        for (type in listOf(0, 4, 5, -1, 99)) {
            assertEquals("type $type", LocalHotspotPolicy.Security.NOT_JOINABLE, LocalHotspotPolicy.security(type))
        }
    }

    @Test fun securityNamesKeepCredentialWordsOutOfTheLog() {
        for (type in -1..6) {
            val name = LocalHotspotPolicy.securityName(type).lowercase()
            for (word in listOf("password", "passphrase", "psk", "token", "payload", "hex")) {
                assertFalse("$type -> $name", word in name)
            }
        }
        assertEquals("WPA3-Personal (SAE) only", LocalHotspotPolicy.securityName(3))
    }

    // --- failures ----------------------------------------------------------------------------

    @Test fun failureReasonsAreNamed() {
        assertEquals("ERROR_NO_CHANNEL", LocalHotspotPolicy.failureName(1))
        assertEquals("ERROR_GENERIC", LocalHotspotPolicy.failureName(2))
        assertEquals("ERROR_INCOMPATIBLE_MODE", LocalHotspotPolicy.failureName(3))
        assertEquals("ERROR_TETHERING_DISALLOWED", LocalHotspotPolicy.failureName(4))
        assertEquals("reason 9", LocalHotspotPolicy.failureName(9))
    }

    @Test fun onlyATetheringRestrictionIsRefusedForGood() {
        assertTrue(LocalHotspotPolicy.refusedForGood(LocalHotspotPolicy.ERROR_TETHERING_DISALLOWED))
        for (reason in listOf(1, 2, 3, 0, 9)) assertFalse(LocalHotspotPolicy.refusedForGood(reason))
    }

    @Test fun anIncompatibleModeInTheBackgroundIsBlamedOnTheForegroundRule() {
        assertTrue(LocalHotspotPolicy.failureHint(3, 300)!!.contains("not in front"))
        assertTrue(LocalHotspotPolicy.failureHint(3, 300)!!.contains("service (300)"))
        // A foreground service: some Android versions accept it, so both causes are named.
        val service = LocalHotspotPolicy.failureHint(3, 125)!!
        assertTrue(service.contains("foreground service (125)"))
        assertTrue(service.contains("system hotspot"))
        // On screen: the foreground rule is not the cause.
        val onScreen = LocalHotspotPolicy.failureHint(3, 100)!!
        assertFalse(onScreen.contains("front") || onScreen.contains("screen"))
        assertNull(LocalHotspotPolicy.failureHint(2, 125))
    }

    @Test fun importancesAreNamed() {
        assertEquals("foreground (100)", LocalHotspotPolicy.importanceName(100))
        assertEquals("foreground service (125)", LocalHotspotPolicy.importanceName(125))
        assertEquals("cached (400)", LocalHotspotPolicy.importanceName(400))
        assertEquals("importance -1 (-1)", LocalHotspotPolicy.importanceName(-1))
    }

    // --- restarts ----------------------------------------------------------------------------

    @Test fun restartsBackOffAndThenStop() {
        val delays = (1..LocalHotspotPolicy.MAX_RESTARTS + 1).map { LocalHotspotPolicy.restartDelayMs(it) }
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L, null), delays)
    }

    @Test fun aHotspotThatHeldStartsAFreshBudget() {
        assertEquals(1, LocalHotspotPolicy.failuresAfter(0, heldReadyMs = 0))
        assertEquals(4, LocalHotspotPolicy.failuresAfter(3, heldReadyMs = 0))
        assertEquals(4, LocalHotspotPolicy.failuresAfter(3, heldReadyMs = LocalHotspotPolicy.STABLE_RUN_MS - 1))
        assertEquals(1, LocalHotspotPolicy.failuresAfter(5, heldReadyMs = LocalHotspotPolicy.STABLE_RUN_MS))
    }

    // A hotspot that keeps being stopped seconds after it comes up must still run out of restarts.
    @Test fun aHotspotThatKeepsDyingRunsOutOfRestarts() {
        var failures = 0
        var restarts = 0
        while (true) {
            failures = LocalHotspotPolicy.failuresAfter(failures, heldReadyMs = 5_000)
            LocalHotspotPolicy.restartDelayMs(failures) ?: break
            restarts++
            assertTrue(restarts <= LocalHotspotPolicy.MAX_RESTARTS)
        }
        assertEquals(LocalHotspotPolicy.MAX_RESTARTS, restarts)
    }

    @Test fun aCredentialRequestRepublishesARunningHotspotAndNeverRestartsIt() {
        assertEquals(LocalHotspotPolicy.RefreshAction.REPUBLISH, LocalHotspotPolicy.onRefresh(true, true, null, 0))
        assertEquals(LocalHotspotPolicy.RefreshAction.REPUBLISH, LocalHotspotPolicy.onRefresh(true, true, null, 60_000))
    }

    // Before, refresh() only logged, and the hotspot stayed dead until the app restarted.
    @Test fun aCredentialRequestRestartsAStoppedHotspotAtMostEveryTenSeconds() {
        val gap = LocalHotspotPolicy.REFRESH_RESTART_GAP_MS
        for (idle in listOf(LocalHotspotPolicy.Idle.BACKING_OFF, LocalHotspotPolicy.Idle.WAITING_FOR_REQUEST)) {
            assertEquals(LocalHotspotPolicy.RefreshAction.RESTART_NOW, LocalHotspotPolicy.onRefresh(false, true, idle, gap))
            assertEquals(LocalHotspotPolicy.RefreshAction.IGNORE, LocalHotspotPolicy.onRefresh(false, true, idle, gap - 1))
        }
    }

    @Test fun aCredentialRequestLeavesAStoppedRouteAndARefusalForGoodAlone() {
        assertEquals(LocalHotspotPolicy.RefreshAction.IGNORE,
            LocalHotspotPolicy.onRefresh(false, true, LocalHotspotPolicy.Idle.REFUSED_FOR_GOOD, 60_000))
        assertEquals(LocalHotspotPolicy.RefreshAction.IGNORE,
            LocalHotspotPolicy.onRefresh(false, false, LocalHotspotPolicy.Idle.WAITING_FOR_REQUEST, 60_000))
        assertEquals(LocalHotspotPolicy.RefreshAction.IGNORE, LocalHotspotPolicy.onRefresh(false, false, null, 60_000))
    }
}
