package com.oclock.liquidglass

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemOverlayPermissionPolicyTest {

    private val servicePackage = "com.oclock.liquidglass"
    private val serviceClass = "com.oclock.liquidglass.SystemUiGuardService"

    @Test
    fun enabledServiceMatchesFullFlattenedComponent() {
        assertTrue(
            SystemOverlayPermissionPolicy.containsEnabledComponent(
                "com.example.reader/.ReaderService:com.oclock.liquidglass/com.oclock.liquidglass.SystemUiGuardService",
                servicePackage,
                serviceClass
            )
        )
    }

    @Test
    fun enabledServiceMatchesShortFlattenedComponent() {
        assertTrue(
            SystemOverlayPermissionPolicy.containsEnabledComponent(
                "com.oclock.liquidglass/.SystemUiGuardService",
                servicePackage,
                serviceClass
            )
        )
    }

    @Test
    fun missingMalformedOrDifferentAccessibilityServiceDoesNotGrantOverlayPermission() {
        assertFalse(SystemOverlayPermissionPolicy.containsEnabledComponent(null, servicePackage, serviceClass))
        assertFalse(SystemOverlayPermissionPolicy.containsEnabledComponent("", servicePackage, serviceClass))
        assertFalse(SystemOverlayPermissionPolicy.containsEnabledComponent("com.oclock.liquidglass/", servicePackage, serviceClass))
        assertFalse(
            SystemOverlayPermissionPolicy.containsEnabledComponent(
                "com.oclock.liquidglass/.OtherService",
                servicePackage,
                serviceClass
            )
        )
    }
}
