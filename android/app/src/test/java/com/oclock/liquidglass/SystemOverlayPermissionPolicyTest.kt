package com.oclock.liquidglass

import android.content.ComponentName
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemOverlayPermissionPolicyTest {

    private val service = ComponentName(
        "com.oclock.liquidglass",
        "com.oclock.liquidglass.SystemUiGuardService"
    )

    @Test
    fun enabledServiceMatchesFullFlattenedComponent() {
        assertTrue(
            SystemOverlayPermissionPolicy.containsEnabledComponent(
                "com.example.reader/.ReaderService:${service.flattenToString()}",
                service
            )
        )
    }

    @Test
    fun enabledServiceMatchesShortFlattenedComponent() {
        assertTrue(
            SystemOverlayPermissionPolicy.containsEnabledComponent(
                "com.oclock.liquidglass/.SystemUiGuardService",
                service
            )
        )
    }

    @Test
    fun missingOrDifferentAccessibilityServiceDoesNotGrantOverlayPermission() {
        assertFalse(SystemOverlayPermissionPolicy.containsEnabledComponent(null, service))
        assertFalse(SystemOverlayPermissionPolicy.containsEnabledComponent("", service))
        assertFalse(
            SystemOverlayPermissionPolicy.containsEnabledComponent(
                "com.oclock.liquidglass/.OtherService",
                service
            )
        )
    }
}
