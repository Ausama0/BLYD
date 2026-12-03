package com.andrerinas.openheadunit.hud

import com.andrerinas.openheadunit.hud.DiLink50.StandaloneRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiLink50Test {

    // DiPlay verified its dashboard map on this build (docs/BYD_NAVIGATION.md).
    private val verified = "BYD-AUTO/DiLink5.0/DiLink5.0:12/SKQ1.230128.001/eng.build.20251111.182747:user/release-keys"
    // A Sealion-class SM7325 unit in DiPlay #1069.
    private val sealion = "BYD-AUTO/DiLink5.0/DiLink5.0:12/SKQ1.230128.001/eng.build.20251231.210638:user/release-keys"
    private val dilink51 = listOf(
        "BYD-AUTO/IVI/IVI:13/TP1A.220624.014/eng.build20260722.221155:user/release-keys",
        "BYD-AUTO/IVI/IVI:13/TP1A.220624.014/eng.build20260705.021352:user/release-keys",
    )

    @Test fun `DiLink 5_0 builds are recognised whatever their build date`() {
        assertTrue(DiLink50.matches(verified))
        assertTrue(DiLink50.matches(sealion))
        assertTrue(DiLink50.matches("BYD-AUTO/DiLink5.0/DiLink5.0:12/SKQ1.230128.001/eng.build.20260812.101500:user/release-keys"))
        // A later Android release on the same product still names it DiLink 5.0.
        assertTrue(DiLink50.matches("BYD-AUTO/DiLink5.0/DiLink5.0:13/TKQ1.230000.001/eng.build.20270101.000000:user/release-keys"))
    }

    @Test fun `the name is matched without regard to case or a space`() {
        assertTrue(DiLink50.matches("byd-auto/dilink5.0/dilink5.0:12/SKQ1.230128.001/x:user/release-keys"))
        assertTrue(DiLink50.matches("BYD/DiLink 5.0/DiLink 5.0:12/SKQ1.230128.001/x:user/release-keys"))
        // Product alone or device alone is enough.
        assertTrue(DiLink50.matches("BYD-AUTO/DiLink5.0/qssi:12/SKQ1.230128.001/x:user/release-keys"))
        assertTrue(DiLink50.matches("BYD-AUTO/sm7325/DiLink5.0:12/SKQ1.230128.001/x:user/release-keys"))
    }

    @Test fun `DiLink 5_1 and other generations are not DiLink 5_0`() {
        dilink51.forEach { assertFalse(it, DiLink50.matches(it)) }
        assertFalse(DiLink50.matches("BYD-AUTO/DiLink5.1/DiLink5.1:13/TP1A.220624.014/x:user/release-keys"))
        assertFalse(DiLink50.matches("BYD-AUTO/DiLink5.01/DiLink5.01:12/SKQ1/x:user/release-keys"))
        assertFalse(DiLink50.matches("BYD-AUTO/DiLink3.0/DiLink3.0:10/QKQ1.210910.001/x:user/release-keys"))
        assertFalse(DiLink50.matches("BYD-AUTO/DiLink4.0/DiLink4.0:10/QKQ1/x:user/release-keys"))
    }

    @Test fun `only a BYD brand counts`() {
        assertFalse(DiLink50.matches("OTHER/DiLink5.0/DiLink5.0:12/SKQ1.230128.001/x:user/release-keys"))
        assertFalse(DiLink50.matches("google/sdk_gphone64_arm64/emu64a:14/UE1A.230829.036/1:userdebug/dev-keys"))
        assertFalse(DiLink50.matches(""))
        assertFalse(DiLink50.matches(null))
        assertFalse(DiLink50.matches("DiLink5.0"))
    }

    @Test fun `the build fields catch a fingerprint in an unusual form`() {
        assertTrue(DiLink50.matches("unknown", "BYD-AUTO", "BYD AUTO", "DiLink5.0", "DiLink5.0"))
        assertTrue(DiLink50.matches(null, null, "BYD AUTO", null, "DiLink5.0"))
        assertFalse(DiLink50.matches("unknown", "BYD-AUTO", "BYD AUTO", "IVI", "IVI"))
        assertFalse(DiLink50.matches("unknown", "google", "Google", "DiLink5.0", "DiLink5.0"))
        assertTrue(DiLink50.matches(sealion, null, null, null, null))
    }

    @Test fun `the dashboard layer prefers the shared layer DiPlay verified on DiLink 5_0`() {
        // DiPlay #1069: only the shared layers are visible to apps.
        assertEquals(DiLink50.MAP_LAYER, DiLink50.clusterLayer(listOf(
            "shared_fission_bg_XDJAScreenProjection_0", "shared_fission_bg_XDJAScreenProjection_1")))
        assertEquals(DiLink50.MAP_LAYER, DiLink50.clusterLayer(listOf(
            "shared_fission_bg_XDJAScreenProjection_1", "shared_fission_bg_XDJAScreenProjection_0")))
        // Even where the base layer is listed too, as on a DiLink 5.1 Tang L whose map never showed on it (DiAuto #64).
        assertEquals(DiLink50.MAP_LAYER, DiLink50.clusterLayer(listOf(
            "fission_bg_XDJAScreenProjection", "shared_fission_bg_XDJAScreenProjection_0")))
    }

    @Test fun `without the shared layer the usual DiLink 5 order applies`() {
        assertEquals("fission_bg_XDJAScreenProjection", DiLink50.clusterLayer(listOf("fission_bg_XDJAScreenProjection")))
        assertEquals("other_fission_bg_XDJAScreenProjection_0", DiLink50.clusterLayer(listOf(
            "shared_fission_bg_XDJAScreenProjection_1", "other_fission_bg_XDJAScreenProjection_0")))
        assertEquals("shared_fission_bg_XDJAScreenProjection_1", DiLink50.clusterLayer(listOf(
            "Built-in Screen", "shared_fission_bg_XDJAScreenProjection_1")))
        assertNull(DiLink50.clusterLayer(listOf("Built-in Screen", null, "fission_bg_xdjaVirtualSurface")))
        assertNull(DiLink50.clusterLayer(emptyList()))
    }

    @Test fun `the validated DiLink 5_1 build keeps its route whatever the opt in says`() {
        assertEquals(StandaloneRoute.VALIDATED_DILINK51, DiLink50.standaloneRoute(validatedBuild = true, dilink50 = false, optedIn = false))
        assertEquals(StandaloneRoute.VALIDATED_DILINK51, DiLink50.standaloneRoute(validatedBuild = true, dilink50 = false, optedIn = true))
    }

    @Test fun `DiLink 5_0 uses the receiver only after the driver opts in`() {
        assertNull(DiLink50.standaloneRoute(validatedBuild = false, dilink50 = true, optedIn = false))
        assertEquals(StandaloneRoute.DILINK50_EXPERIMENT, DiLink50.standaloneRoute(validatedBuild = false, dilink50 = true, optedIn = true))
    }

    @Test fun `other firmware never uses the receiver`() {
        assertNull(DiLink50.standaloneRoute(validatedBuild = false, dilink50 = false, optedIn = true))
        assertNull(DiLink50.standaloneRoute(validatedBuild = false, dilink50 = false, optedIn = false))
    }
}
