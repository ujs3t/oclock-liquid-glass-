package com.oclock.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Test

class StatusBarNetworkPolicyTest {
    @Test fun wifiSignalLevelsAreBoundedAndMonotonic() {
        assertEquals(4, StatusBarNetworkPolicy.wifiSignalLevel(-50))
        assertEquals(3, StatusBarNetworkPolicy.wifiSignalLevel(-60))
        assertEquals(2, StatusBarNetworkPolicy.wifiSignalLevel(-70))
        assertEquals(1, StatusBarNetworkPolicy.wifiSignalLevel(-80))
        assertEquals(0, StatusBarNetworkPolicy.wifiSignalLevel(-90))
    }

    @Test fun cellularSignalLevelsAreBoundedAndMonotonic() {
        assertEquals(4, StatusBarNetworkPolicy.cellularSignalLevel(-65))
        assertEquals(3, StatusBarNetworkPolicy.cellularSignalLevel(-85))
        assertEquals(2, StatusBarNetworkPolicy.cellularSignalLevel(-100))
        assertEquals(1, StatusBarNetworkPolicy.cellularSignalLevel(-110))
        assertEquals(0, StatusBarNetworkPolicy.cellularSignalLevel(-120))
    }
}
