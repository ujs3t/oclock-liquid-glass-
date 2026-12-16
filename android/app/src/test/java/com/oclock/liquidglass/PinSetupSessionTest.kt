package com.oclock.liquidglass

import org.junit.Assert.*
import org.junit.Test

class PinSetupSessionTest {
    @Test fun defaultIsNotAcceptedAsANewPin() {
        val setup = PinSetupSession()
        setup.begin(6)
        assertEquals(PinSetupSession.Outcome.INVALID, setup.submit("000000"))
        assertEquals(PinSetupSession.Outcome.CONFIRM, setup.submit("123456"))
        assertEquals(PinSetupSession.Outcome.SAVED, setup.submit("123456"))
    }
    @Test fun fourAndSixDigitPinsMustBeConfirmedBeforeSave() {
        for (pin in listOf("7392", "192837", "0123", "012345")) {
            val setup = PinSetupSession()
            setup.begin(pin.length)
            assertEquals(PinSetupSession.Outcome.CONFIRM, setup.submit(pin))
            assertEquals(PinSetupSession.Outcome.SAVED, setup.submit(pin))
        }
    }
    @Test fun mismatchRestartsWithoutSavingEitherValue() {
        val setup = PinSetupSession()
        setup.begin(4)
        assertEquals(PinSetupSession.Outcome.CONFIRM, setup.submit("1234"))
        assertEquals(PinSetupSession.Outcome.MISMATCH, setup.submit("4321"))
        assertEquals(PinSetupSession.Outcome.CONFIRM, setup.submit("6789"))
        assertEquals(PinSetupSession.Outcome.SAVED, setup.submit("6789"))
    }
    @Test fun cancellationAndLengthChangesClearPreviousCandidate() {
        val setup = PinSetupSession()
        setup.begin(6)
        setup.submit("123456")
        setup.clear()
        assertEquals(PinSetupSession.Outcome.CONFIRM, setup.submit("123456"))
        setup.begin(4)
        assertEquals(PinSetupSession.Outcome.INVALID, setup.submit("123456"))
        assertEquals(PinSetupSession.Outcome.CONFIRM, setup.submit("1234"))
    }
    @Test fun malformedCodesCannotBeCommitted() {
        val setup = PinSetupSession()
        setup.begin(4)
        for (bad in listOf("", "123", "12345", "abcd", "١٢٣٤", "12 4")) {
            assertEquals(PinSetupSession.Outcome.INVALID, setup.submit(bad))
        }
    }
}
