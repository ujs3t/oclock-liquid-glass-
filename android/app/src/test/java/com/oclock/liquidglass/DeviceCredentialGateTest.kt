package com.oclock.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.9.99 — the app lock must be verified by Android, not by our own boolean. */
class DeviceCredentialGateTest {

    @Test fun withoutAppLockThereIsNoCredentialGate() {
        assertEquals(DeviceCredentialGate.Mode.NONE, DeviceCredentialGate.mode(passcodeEnabled = false, deviceSecure = true))
        assertFalse(DeviceCredentialGate.requiresCredential(DeviceCredentialGate.Mode.NONE))
    }

    @Test fun aSecureDeviceAlwaysVerifiesThroughTheSystem() {
        assertEquals(
            DeviceCredentialGate.Mode.SYSTEM_CREDENTIAL,
            DeviceCredentialGate.mode(passcodeEnabled = true, deviceSecure = true)
        )
        assertTrue(DeviceCredentialGate.requiresCredential(DeviceCredentialGate.Mode.SYSTEM_CREDENTIAL))
    }

    @Test fun aDeviceWithoutSecureKeyguardFallsBackToTheInternalPin() {
        assertEquals(
            DeviceCredentialGate.Mode.APP_PIN,
            DeviceCredentialGate.mode(passcodeEnabled = true, deviceSecure = false)
        )
        assertTrue(DeviceCredentialGate.requiresCredential(DeviceCredentialGate.Mode.APP_PIN))
    }

    @Test fun everyConfiguredLockRequiresACredential() {
        DeviceCredentialGate.Mode.values()
            .filter { it != DeviceCredentialGate.Mode.NONE }
            .forEach { assertTrue("$it must require a credential", DeviceCredentialGate.requiresCredential(it)) }
    }

    @Test fun nullKeyguardManagerIsNeverTreatedAsSecure() {
        assertFalse(DeviceCredentialGate.isDeviceSecure(null))
    }
}
