package com.atlvscw.slivernotes.storage

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * App lock's saved settings (item 53), in their own settings file so nothing else changes: the
 * PIN (never kept as typed, only a salted hash of it), its length for the dots, the switch, Lock
 * after, and the 5 wrong PINs wait, which stays through closing the app.
 */
class AppLockStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    val hasPin: Boolean get() = prefs.getString(KEY_HASH, null) != null

    /** How many digits the PIN has, for the dots on the lock screen. */
    val pinLength: Int get() = prefs.getInt(KEY_LENGTH, 4)

    /** The App lock switch. Off keeps the PIN (item 53). */
    var on: Boolean
        get() = hasPin && prefs.getBoolean(KEY_ON, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ON, value).commit()
        }

    /** Lock after: 0 immediately, 1 one minute, 2 five minutes. */
    var lockAfter: Int
        get() = prefs.getInt(KEY_AFTER, 0).coerceIn(0, LOCK_AFTER_MS.size - 1)
        set(value) {
            prefs.edit().putInt(KEY_AFTER, value).commit()
        }

    val lockAfterMs: Long get() = LOCK_AFTER_MS[lockAfter]

    fun setPin(pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs.edit()
            .putString(KEY_SALT, salt.toHex())
            .putString(KEY_HASH, hash(pin, salt).toHex())
            .putInt(KEY_LENGTH, pin.length)
            .putInt(KEY_WRONG, 0)
            .putLong(KEY_WAIT, 0L)
            .commit()
    }

    fun matches(pin: String): Boolean {
        val salt = prefs.getString(KEY_SALT, null)?.fromHex() ?: return false
        val saved = prefs.getString(KEY_HASH, null)?.fromHex() ?: return false
        return MessageDigest.isEqual(hash(pin, salt), saved)
    }

    /** Milliseconds left in the 30 second wait, or 0. A clock moved backwards never makes it longer. */
    fun waitLeft(): Long {
        val left = prefs.getLong(KEY_WAIT, 0L) - System.currentTimeMillis()
        return if (left in 1..WAIT_MS) left else 0L
    }

    /** A wrong PIN. Returns true when it was the fifth, which starts the 30 second wait. */
    fun wrong(): Boolean {
        val count = prefs.getInt(KEY_WRONG, 0) + 1
        return if (count >= 5) {
            prefs.edit().putInt(KEY_WRONG, 0).putLong(KEY_WAIT, System.currentTimeMillis() + WAIT_MS).commit()
            true
        } else {
            prefs.edit().putInt(KEY_WRONG, count).commit()
            false
        }
    }

    /** The right PIN or a fingerprint clears the wrong count. */
    fun right() {
        prefs.edit().putInt(KEY_WRONG, 0).putLong(KEY_WAIT, 0L).commit()
    }

    private fun hash(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 20_000, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.fromHex(): ByteArray = ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    companion object {
        private const val FILE = "app_lock"
        private const val KEY_HASH = "pin_hash"
        private const val KEY_SALT = "pin_salt"
        private const val KEY_LENGTH = "pin_length"
        private const val KEY_ON = "on"
        private const val KEY_AFTER = "lock_after"
        private const val KEY_WRONG = "wrong"
        private const val KEY_WAIT = "wait_until"
        const val WAIT_MS = 30_000L
        val LOCK_AFTER = listOf("Immediately", "1 minute", "5 minutes")
        private val LOCK_AFTER_MS = longArrayOf(0L, 60_000L, 300_000L)
    }
}
