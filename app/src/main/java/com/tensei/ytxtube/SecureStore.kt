package com.tensei.ytxtube

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.InvalidKeyException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecureStore(context: Context, name: String) {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    /**
     * Stores [value] encrypted, or removes the key when null. Returns
     * whether the value was actually persisted (commit result when
     * [commit], otherwise true once queued); callers that care can check,
     * existing callers may ignore it. A KeyStore failure must not crash
     * sign-in/out on the main thread, so failures return false.
     */
    fun put(key: String, value: String?, commit: Boolean = false): Boolean {
        if (value == null) {
            val editor = prefs.edit().remove(key)
            return if (commit) editor.commit() else { editor.apply(); true }
        }
        // aliasLock is held across encrypt+store: a concurrent alias
        // regeneration must not slip between picking the key and writing
        // the ciphertext, or the stored value would be sealed under a
        // deleted key and unreadable forever. The lock is reentrant, so
        // secretKey()/regenerateAlias() can take it again inside.
        return synchronized(aliasLock) {
            try {
                encryptAndStore(key, value, commit)
            } catch (_: InvalidKeyException) {
                // Key permanently invalidated (lock-screen/biometric
                // change, keystore reset): every value under the alias
                // is unreadable. Delete alias, regenerate, retry once.
                // Only key invalidation regenerates — a corrupt value
                // (AEAD failure on read) must never destroy the alias
                // and every other store's values with it.
                regenerateAlias()
                prefs.edit().remove(key).apply()
                runCatching { encryptAndStore(key, value, commit) }.getOrDefault(false)
            } catch (_: Throwable) {
                false
            }
        }
    }

    private fun encryptAndStore(key: String, value: String, commit: Boolean): Boolean {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val sealed = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val editor = prefs.edit().putString(key, Base64.encodeToString(sealed, Base64.NO_WRAP))
        return if (commit) editor.commit() else { editor.apply(); true }
    }

    fun get(key: String): String? {
        val stored = runCatching { prefs.getString(key, null) }.getOrNull() ?: return null
        // Held across decrypt for the same reason as put(): the alias
        // must not be regenerated between fetching the key and using it.
        return synchronized(aliasLock) {
            try {
                val sealed = Base64.decode(stored, Base64.NO_WRAP)
                if (sealed.size <= IV_BYTES) {
                    prefs.edit().remove(key).apply()
                    return@synchronized null
                }
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, sealed, 0, IV_BYTES))
                String(cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES), Charsets.UTF_8)
            } catch (_: AEADBadTagException) {
                // This value no longer decrypts (corrupted, or written
                // under an older alias): drop ONLY this value. The alias
                // is shared by every store, so regenerating it here
                // would destroy account cookies/history that still
                // decrypt fine — one bad value must not sign the user out.
                prefs.edit().remove(key).apply()
                null
            } catch (_: InvalidKeyException) {
                // The key itself is invalidated: nothing under the alias
                // can decrypt. Drop this value and regenerate the alias
                // once per process (flag check + regenerate are atomic
                // under aliasLock, already held here).
                prefs.edit().remove(key).apply()
                regenerateAliasOncePerProcess()
                null
            } catch (_: IllegalArgumentException) {
                prefs.edit().remove(key).apply()
                null
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun remove(key: String, commit: Boolean = false) {
        prefs.edit().remove(key).also { if (commit) it.commit() else it.apply() }
    }

    fun clear() = prefs.edit().clear().apply()

    private fun secretKey(): SecretKey = synchronized(aliasLock) {
        cachedKey?.let { return it }
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            cachedKey = it.secretKey
            return it.secretKey
        }
        generateKey().also { cachedKey = it }
    }

    private fun generateKey(): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()

    /** Deletes the alias and immediately regenerates a fresh key. */
    private fun regenerateAlias() {
        synchronized(aliasLock) {
            aliasRegenerated = true
            runCatching {
                val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
                if (keyStore.containsAlias(ALIAS)) keyStore.deleteEntry(ALIAS)
            }
            cachedKey = null
            runCatching { cachedKey = generateKey() }
        }
    }

    private fun regenerateAliasOncePerProcess() {
        // Flag check and regeneration in one lock hold: two threads
        // hitting an invalidated key must not regenerate twice (the
        // second delete would kill values written under the first
        // regenerated key).
        synchronized(aliasLock) {
            if (aliasRegenerated) return
            regenerateAlias()
        }
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        // Legacy keystore alias, kept so existing signed-in sessions survive the rebrand.
        const val ALIAS = "flashtube_account"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12

        // The alias (and cached key) are shared by every SecureStore
        // instance/prefs file, so they live process-wide, not per store.
        @Volatile private var cachedKey: SecretKey? = null
        private val aliasLock = Any()
        private var aliasRegenerated = false
    }
}
