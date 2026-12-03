package com.andrerinas.openheadunit.utils

import android.app.UiModeManager
import android.content.res.Configuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarNightSignalTest {

    @Test
    fun `the car_mode key keeps priority`() {
        assertEquals(CarNightSignal.Result(true, CarNightSignal.Source.CAR_MODE_KEY), CarNightSignal.resolve(1, false, false))
        assertEquals(CarNightSignal.Result(false, CarNightSignal.Source.CAR_MODE_KEY), CarNightSignal.resolve(0, true, true))
    }

    @Test
    fun `without the key headlights come before the car theme`() {
        assertEquals(CarNightSignal.Result(true, CarNightSignal.Source.HEADLIGHTS), CarNightSignal.resolve(-1, true, false))
        assertEquals(CarNightSignal.Result(false, CarNightSignal.Source.CAR_THEME), CarNightSignal.resolve(-1, null, false))
        assertEquals(CarNightSignal.Result(true, CarNightSignal.Source.CAR_THEME), CarNightSignal.resolve(-1, null, true))
        assertNull(CarNightSignal.resolve(-1, null, null))
    }

    @Test
    fun `an explicit system night mode wins over the configuration`() {
        val dayConfig = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_NO
        val nightConfig = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES
        assertEquals(true, CarNightSignal.systemNight(UiModeManager.MODE_NIGHT_YES, dayConfig))
        assertEquals(false, CarNightSignal.systemNight(UiModeManager.MODE_NIGHT_NO, nightConfig))
    }

    @Test
    fun `automatic night mode follows the configuration in force`() {
        // A Sealion 06 (DiLink 5.0) reported uiMode=0x11 in the morning: normal type, night "no".
        assertEquals(false, CarNightSignal.systemNight(UiModeManager.MODE_NIGHT_AUTO, 0x11))
        assertEquals(true, CarNightSignal.systemNight(UiModeManager.MODE_NIGHT_AUTO, 0x21))
        assertNull(CarNightSignal.systemNight(UiModeManager.MODE_NIGHT_AUTO, Configuration.UI_MODE_TYPE_NORMAL))
        assertNull(CarNightSignal.systemNight(null, null))
    }
}
