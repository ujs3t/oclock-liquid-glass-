package com.oclock.liquidglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.9.101 — the PIN is stored as a salted PBKDF2-HMAC-SHA256 digest instead of the
 * cleartext `passcodePin` string that 1.9.100 kept in the config JSON.
 *
 * These are the pure parts, so they run on the JVM with no Android/Robolectric:
 * the same split the project already uses for PasscodeAttemptPolicy and PinSetupSession.
 */
class PasscodeHashTest {

    private val salt = PinVaultCrypto.toHex(ByteArray(PinVaultCrypto.SALT_BYTES) { (it + 1).toByte() })

    @Test
    fun hexRoundTripIsLossless() {
        val bytes = byteArrayOf(0x00, 0x0f, 0x10, 0x7f, -1, -128)
        assertEquals("000f107fff80", PinVaultCrypto.toHex(bytes))
        assertTrue(PinVaultCrypto.fromHex("000f107fff80").contentEquals(bytes))
    }

    @Test
    fun isHexRejectsOddAndNonHex() {
        assertTrue(PinVaultCrypto.isHex("00ff"))
        assertFalse(PinVaultCrypto.isHex(""))
        assertFalse(PinVaultCrypto.isHex("0f0"))
        assertFalse(PinVaultCrypto.isHex("0g"))
        assertFalse(PinVaultCrypto.isHex("ABCD"))
    }

    @Test
    fun deriveIsDeterministicForTheSameSaltAndIterations() {
        val a = PinVaultCrypto.derive("1234", salt, 1_000, PinVaultCrypto.HASH_BYTES)
        val b = PinVaultCrypto.derive("1234", salt, 1_000, PinVaultCrypto.HASH_BYTES)
        assertEquals(a, b)
        assertEquals(PinVaultCrypto.HASH_BYTES * 2, a.length)
        assertTrue(PinVaultCrypto.isHex(a))
    }

    @Test
    fun aDifferentSaltOrPinOrIterationCountChangesTheDigest() {
        val base = PinVaultCrypto.derive("1234", salt, 1_000, PinVaultCrypto.HASH_BYTES)
        val otherSalt = PinVaultCrypto.toHex(ByteArray(PinVaultCrypto.SALT_BYTES) { (it + 9).toByte() })
        assertNotEquals(base, PinVaultCrypto.derive("1234", otherSalt, 1_000, PinVaultCrypto.HASH_BYTES))
        assertNotEquals(base, PinVaultCrypto.derive("4321", salt, 1_000, PinVaultCrypto.HASH_BYTES))
        assertNotEquals(base, PinVaultCrypto.derive("1234", salt, 2_000, PinVaultCrypto.HASH_BYTES))
    }

    @Test
    fun sameDigestAcceptsOnlyAnIdenticalDigest() {
        val a = PinVaultCrypto.derive("7392", salt, 1_000, PinVaultCrypto.HASH_BYTES)
        val b = PinVaultCrypto.derive("7392", salt, 1_000, PinVaultCrypto.HASH_BYTES)
        val c = PinVaultCrypto.derive("7393", salt, 1_000, PinVaultCrypto.HASH_BYTES)
        assertTrue(PinVaultCrypto.sameDigest(a, b))
        assertFalse(PinVaultCrypto.sameDigest(a, c))
        assertFalse(PinVaultCrypto.sameDigest(a, a.dropLast(1)))
    }

    @Test
    fun saltsAreRandomAndFullLength() {
        val first = PinVaultCrypto.newSaltHex()
        val second = PinVaultCrypto.newSaltHex()
        assertEquals(PinVaultCrypto.SALT_BYTES * 2, first.length)
        assertTrue(PinVaultCrypto.isHex(first))
        assertNotEquals(first, second)
    }

    @Test
    fun onlyFourOrSixDigitsCountAsAValidPin() {
        assertTrue(PinVaultCrypto.isValidPin("1234"))
        assertTrue(PinVaultCrypto.isValidPin("192837"))
        assertFalse(PinVaultCrypto.isValidPin(null))
        assertFalse(PinVaultCrypto.isValidPin(""))
        assertFalse(PinVaultCrypto.isValidPin("123"))
        assertFalse(PinVaultCrypto.isValidPin("12345"))
        assertFalse(PinVaultCrypto.isValidPin("1234567"))
        assertFalse(PinVaultCrypto.isValidPin("12a4"))
        assertFalse(PinVaultCrypto.isValidPin("12 4"))
    }

    @Test
    fun normaliseLengthKeepsOnlyFourOrSix() {
        assertEquals(4, PinVaultCrypto.normaliseLength(4))
        assertEquals(6, PinVaultCrypto.normaliseLength(6))
        assertEquals(6, PinVaultCrypto.normaliseLength(0))
        assertEquals(6, PinVaultCrypto.normaliseLength(5))
        assertEquals(6, PinVaultCrypto.normaliseLength(999))
    }

    @Test
    fun legacyMigrationCarriesRealCodesAndDropsTheRetiredDefault() {
        assertNull(PinMigration.legacyPinToMigrate(null))
        assertNull(PinMigration.legacyPinToMigrate(""))
        // 1.9.100 used "000000" to mean "no code chosen yet" — it must never become a code.
        assertNull(PinMigration.legacyPinToMigrate(PinMigration.LEGACY_DEFAULT_PIN))
        assertNull(PinMigration.legacyPinToMigrate("12345"))
        assertNull(PinMigration.legacyPinToMigrate("12a4"))
        assertEquals("1234", PinMigration.legacyPinToMigrate("1234"))
        assertEquals("739281", PinMigration.legacyPinToMigrate("739281"))
    }

    @Test
    fun theProductionIterationCountStillProducesAValidDigest() {
        // Guards the algorithm name and the agreed 150k cost on the JVM.
        val digest = PinVaultCrypto.derive("192837", salt, PinVaultCrypto.DEFAULT_ITERATIONS, PinVaultCrypto.HASH_BYTES)
        assertEquals(PinVaultCrypto.HASH_BYTES * 2, digest.length)
        assertTrue(PinVaultCrypto.sameDigest(digest, PinVaultCrypto.derive("192837", salt, PinVaultCrypto.DEFAULT_ITERATIONS, PinVaultCrypto.HASH_BYTES)))
    }
}
