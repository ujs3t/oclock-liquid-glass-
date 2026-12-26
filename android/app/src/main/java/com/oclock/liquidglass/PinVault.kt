package com.oclock.liquidglass

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * v1.9.101 — passcode storage without cleartext.
 *
 * Up to 1.9.100 the PIN lived inside the LockConfig JSON
 * (`SharedPreferences("lock_glass_native_v1")`) as the plain string `passcodePin`.
 * This class retires that field: the code is now only ever kept as a salted
 * PBKDF2-HMAC-SHA256 digest inside the separate `oclock_lock` file, next to the
 * attempt budget that [MainActivity] already owns.
 *
 * Honest scope: a 4- or 6-digit code has 10^4 / 10^6 possible values, so a salted
 * digest does not make an offline attack against a stolen prefs file infeasible.
 * What it removes is the cleartext at rest; what it costs an attacker is one full
 * KDF run per guess. The real anti-guessing guard stays [PasscodeAttemptPolicy]
 * (4 wrong entries -> 30 s cooldown), which is untouched here.
 *
 * Threading: [setPin] and [verify] are intentionally expensive (~150k iterations).
 * The lock screen runs [verify] on a worker thread; [setPinAsync] does the same for
 * writes so saving a code cannot stall the closing animation.
 */
internal class PinVault(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    /** True when a usable digest is on disk, i.e. the user has chosen a code. */
    fun hasPin(): Boolean = readDigest() != null

    /** 4 or 6 — the only two lengths this launcher accepts. */
    fun pinLength(): Int = PinVaultCrypto.normaliseLength(prefs.getInt(KEY_LENGTH, DEFAULT_LENGTH))

    /** Blocking check. Never call this on the main thread. */
    fun verify(pin: String): Boolean {
        val stored = readDigest() ?: return false
        if (pin.length != stored.pinLength) return false
        val candidate = PinVaultCrypto.derive(
            pin = pin,
            saltHex = stored.saltHex,
            iterations = stored.iterations,
            hashBytes = stored.hashHex.length / 2
        )
        return PinVaultCrypto.sameDigest(candidate, stored.hashHex)
    }

    fun verifyAsync(pin: String, onResult: (Boolean) -> Unit) {
        WORKER.execute {
            val ok = try {
                verify(pin)
            } catch (_: Throwable) {
                false
            }
            main.post { onResult(ok) }
        }
    }

    /** Blocking write — call [setPinAsync] when you are on the UI thread. */
    fun setPin(pin: String) {
        val saltHex = PinVaultCrypto.newSaltHex()
        val iterations = PinVaultCrypto.DEFAULT_ITERATIONS
        val hashHex = PinVaultCrypto.derive(pin, saltHex, iterations, PinVaultCrypto.HASH_BYTES)
        prefs.edit()
            .putInt(KEY_SCHEMA, SCHEMA_VERSION)
            .putString(KEY_SALT, saltHex)
            .putString(KEY_HASH, hashHex)
            .putInt(KEY_ITERATIONS, iterations)
            .putInt(KEY_LENGTH, PinVaultCrypto.normaliseLength(pin.length))
            .apply()
    }

    fun setPinAsync(pin: String, onDone: () -> Unit) {
        WORKER.execute {
            try {
                setPin(pin)
            } catch (_: Throwable) {
                // Keep the previous code rather than leaving the vault half-written.
            }
            main.post { onDone() }
        }
    }

    fun clearPin() {
        prefs.edit()
            .remove(KEY_SALT)
            .remove(KEY_HASH)
            .remove(KEY_ITERATIONS)
            .remove(KEY_LENGTH)
            .putInt(KEY_SCHEMA, SCHEMA_VERSION)
            .apply()
    }

    /**
     * One-shot migration away from the 1.9.100 cleartext field.
     *
     * @param rawConfigJson the stored LockConfig JSON, read verbatim so the retired
     *   key never has to come back into [LockConfig].
     * @return true when the caller must persist the config again — that rewrite is
     *   what finally erases the cleartext key from disk.
     */
    fun migrateLegacyIfNeeded(rawConfigJson: String?): Boolean {
        if (prefs.getInt(KEY_SCHEMA, 0) >= SCHEMA_VERSION) return false
        val legacy = PinMigration.legacyPinToMigrate(PinMigration.extractLegacyPin(rawConfigJson))
        if (legacy != null) {
            setPin(legacy)
        } else {
            prefs.edit().putInt(KEY_SCHEMA, SCHEMA_VERSION).apply()
        }
        return true
    }

    private fun readDigest(): StoredDigest? {
        val salt = prefs.getString(KEY_SALT, null) ?: return null
        val hash = prefs.getString(KEY_HASH, null) ?: return null
        if (!PinVaultCrypto.isHex(salt) || !PinVaultCrypto.isHex(hash)) return null
        if (salt.length < PinVaultCrypto.SALT_BYTES * 2) return null
        if (hash.length < PinVaultCrypto.MIN_HASH_HEX) return null
        val iterations = prefs.getInt(KEY_ITERATIONS, PinVaultCrypto.DEFAULT_ITERATIONS)
        if (iterations < PinVaultCrypto.MIN_ITERATIONS || iterations > PinVaultCrypto.MAX_ITERATIONS) {
            return null
        }
        return StoredDigest(salt, hash, iterations, pinLength())
    }

    private data class StoredDigest(
        val saltHex: String,
        val hashHex: String,
        val iterations: Int,
        val pinLength: Int
    )

    companion object {
        const val PREFS_NAME = "oclock_lock"
        const val SCHEMA_VERSION = 2

        private const val KEY_SCHEMA = "pin_ver"
        private const val KEY_SALT = "pin_salt"
        private const val KEY_HASH = "pin_hash"
        private const val KEY_ITERATIONS = "pin_iter"
        private const val KEY_LENGTH = "pin_len"
        private const val DEFAULT_LENGTH = 6

        private val WORKER: Executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "oclock-pin").apply { isDaemon = true }
        }
    }
}

/**
 * Pure crypto/encoding helpers: no Android types, so they are unit-tested on the
 * JVM exactly like [PasscodeAttemptPolicy] and [PinSetupSession] are.
 */
internal object PinVaultCrypto {
    /**
     * 150k iterations ~= 100–250 ms on a low-end ARM core and ~40–80 ms on the
     * JVM. The value is stored per digest (`pin_iter`), so it can be raised later
     * without invalidating existing codes. Decision rule agreed for this fix:
     * if unlocking takes longer than 400 ms on the weak test device, drop to 100k.
     */
    const val DEFAULT_ITERATIONS = 150_000
    const val SALT_BYTES = 16
    const val HASH_BYTES = 32
    const val MIN_HASH_HEX = 64
    const val MIN_ITERATIONS = 1_000
    const val MAX_ITERATIONS = 4_000_000

    private const val ALGORITHM = "PBKDF2WithHmacSHA256"
    private val HEX_DIGITS = "0123456789abcdef".toCharArray()

    fun normaliseLength(length: Int): Int = if (length == 4) 4 else 6

    fun isValidPin(pin: String?): Boolean =
        pin != null && (pin.length == 4 || pin.length == 6) && pin.all { it in '0'..'9' }

    fun newSaltHex(): String {
        val bytes = ByteArray(SALT_BYTES)
        SecureRandom().nextBytes(bytes)
        return toHex(bytes)
    }

    /**
     * PBKDF2-HMAC-SHA256. The code is digits only, so the char[]/UTF-8 ambiguity
     * of PBEKeySpec cannot bite here.
     */
    fun derive(pin: String, saltHex: String, iterations: Int, hashBytes: Int): String {
        val spec = PBEKeySpec(pin.toCharArray(), fromHex(saltHex), iterations, hashBytes * 8)
        try {
            return toHex(SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).encoded)
        } finally {
            spec.clearPassword()
        }
    }

    /** Constant-time comparison of two hex digests. */
    fun sameDigest(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        return MessageDigest.isEqual(fromHex(a), fromHex(b))
    }

    fun isHex(value: String): Boolean =
        value.isNotEmpty() && value.length % 2 == 0 && value.all { it in '0'..'9' || it in 'a'..'f' }

    fun toHex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            out.append(HEX_DIGITS[value ushr 4]).append(HEX_DIGITS[value and 0x0F])
        }
        return out.toString()
    }

    fun fromHex(value: String): ByteArray {
        val out = ByteArray(value.length / 2)
        for (i in out.indices) {
            val high = Character.digit(value[i * 2], 16)
            val low = Character.digit(value[i * 2 + 1], 16)
            require(high >= 0 && low >= 0) { "not a hex string" }
            out[i] = ((high shl 4) or low).toByte()
        }
        return out
    }
}

/** Pure migration decision: what (if anything) to carry over from 1.9.100. */
internal object PinMigration {
    /** The retired default that only ever meant "no code chosen yet". */
    const val LEGACY_DEFAULT_PIN = "000000"

    fun legacyPinToMigrate(legacyPin: String?): String? {
        if (legacyPin == null) return null
        if (!PinVaultCrypto.isValidPin(legacyPin)) return null
        if (legacyPin == LEGACY_DEFAULT_PIN) return null
        return legacyPin
    }

    /** Reads the retired key out of the stored config JSON; tolerant of junk. */
    fun extractLegacyPin(rawConfigJson: String?): String? {
        if (rawConfigJson.isNullOrEmpty()) return null
        return try {
            org.json.JSONObject(rawConfigJson)
                .optString("passcodePin", "")
                .takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        }
    }
}
