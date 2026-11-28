package dev.aether.ai.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Seals a secret with a key that never leaves the Android Keystore.
 *
 * The app used to write the provider API key into SharedPreferences as plain
 * text, which means any rooted device, ADB backup or file-level copy could read
 * every billable key the user had entered. The Keystore holds a hardware-backed
 * AES key instead, and only the ciphertext is persisted.
 *
 * The format is `base64(iv + ciphertext + tag)`. GCM is used because it also
 * detects tampering: a corrupted or swapped ciphertext fails to open rather than
 * decrypting into garbage that gets sent to a provider.
 *
 * Everything is best-effort by design. If the Keystore is unavailable the
 * caller gets `null` and can decide what to do; this never throws into UI code.
 */
object SecureKey {

    private const val ALIAS = "aether.secret.v1"
    private const val TRANSFORM = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                // A fresh IV per write; the cipher refuses a repeated one.
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    fun seal(plain: String): String? {
        if (plain.isEmpty()) return ""
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            Base64.encodeToString(cipher.iv + body, Base64.NO_WRAP)
        }.getOrNull()
    }

    fun open(sealed: String): String? {
        if (sealed.isEmpty()) return ""
        return runCatching {
            val raw = Base64.decode(sealed, Base64.NO_WRAP)
            if (raw.size <= IV_BYTES) return ""
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(
                Cipher.DECRYPT_MODE,
                key(),
                GCMParameterSpec(TAG_BITS, raw, 0, IV_BYTES),
            )
            String(cipher.doFinal(raw, IV_BYTES, raw.size - IV_BYTES), Charsets.UTF_8)
        }.getOrNull()
    }
}
