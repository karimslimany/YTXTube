package com.tensei.ytxtube

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec






class SecureStore(context: Context, name: String) {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    fun put(key: String, value: String?, commit: Boolean = false) {
        if (value == null) {
            prefs.edit().remove(key).also { if (commit) it.commit() else it.apply() }
            return
        }
        // A KeyStore failure must not crash sign-in/out on the main thread.
        runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val sealed = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            prefs.edit().putString(key, Base64.encodeToString(sealed, Base64.NO_WRAP))
                .also { if (commit) it.commit() else it.apply() }
        }
    }


    fun get(key: String): String? {
        val stored = runCatching { prefs.getString(key, null) }.getOrNull() ?: return null
        return try {
            val sealed = Base64.decode(stored, Base64.NO_WRAP)
            if (sealed.size <= IV_BYTES) {
                prefs.edit().remove(key).apply()
                return null
            }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, sealed, 0, IV_BYTES))
            String(cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES), Charsets.UTF_8)
        } catch (_: javax.crypto.AEADBadTagException) {
            prefs.edit().remove(key).apply()
            null
        } catch (_: IllegalArgumentException) {
            prefs.edit().remove(key).apply()
            null
        } catch (_: Throwable) {
            null
        }
    }

    fun remove(key: String, commit: Boolean = false) {
        prefs.edit().remove(key).also { if (commit) it.commit() else it.apply() }
    }

    fun clear() = prefs.edit().clear().apply()

    @Volatile private var cachedKey: SecretKey? = null

    @Synchronized
    private fun secretKey(): SecretKey {
        cachedKey?.let { return it }
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            cachedKey = it.secretKey
            return it.secretKey
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey().also { cachedKey = it }
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        // Legacy keystore alias, kept so existing signed-in sessions survive the rebrand.
    const val ALIAS = "flashtube_account"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
