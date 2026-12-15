package com.example.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class CryptoException(message: String, cause: Throwable? = null) : GeneralSecurityException(message, cause)

interface CredentialCipher {
    val algorithmLabel: String
    fun encrypt(plaintext: String): String
    fun decrypt(encoded: String): String
}

interface AesKeyProvider {
    fun getOrCreateKey(): SecretKey
    fun resetKey()
}

class AndroidKeyStoreKeyProvider(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
    private val keyStoreType: String = ANDROID_KEYSTORE
) : AesKeyProvider {

    override fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(keyStoreType).apply { load(null) }
        val existingEntry = keyStore.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
        if (existingEntry != null) {
            return existingEntry.secretKey
        }
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, keyStoreType)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    override fun resetKey() {
        val keyStore = KeyStore.getInstance(keyStoreType).apply { load(null) }
        if (keyStore.containsAlias(keyAlias)) {
            keyStore.deleteEntry(keyAlias)
        }
    }

    companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val DEFAULT_KEY_ALIAS = "sentinel_desk_binance_cred_v1"
    }
}

/**
 * Encrypts and authenticates sensitive API credentials with AES-256-GCM.
 * Payload wire format: v1:<base64url(iv)>:<base64url(ciphertext+authTag)>
 */
class AesGcmCredentialCipher(
    private val keyProvider: AesKeyProvider = AndroidKeyStoreKeyProvider()
) : CredentialCipher {

    override val algorithmLabel: String = "AES-256-GCM (Android Keystore)"

    override fun encrypt(plaintext: String): String {
        if (plaintext.isEmpty()) return ""
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, keyProvider.getOrCreateKey())
            val iv = cipher.iv
            val cipherBytes = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val ivB64 = Base64.encodeToString(iv, BASE64_FLAGS)
            val ctB64 = Base64.encodeToString(cipherBytes, BASE64_FLAGS)
            "$PAYLOAD_VERSION$SEPARATOR$ivB64$SEPARATOR$ctB64"
        } catch (e: GeneralSecurityException) {
            throw CryptoException("Failed to encrypt credential with $algorithmLabel", e)
        } catch (e: Exception) {
            throw CryptoException("Unexpected encryption failure", e)
        }
    }

    override fun decrypt(encoded: String): String {
        if (encoded.isEmpty()) return ""
        val parts = encoded.split(SEPARATOR)
        if (parts.size != 3 || parts[0] != PAYLOAD_VERSION) {
            throw CryptoException("Invalid or unencrypted credential payload format")
        }
        return try {
            val iv = Base64.decode(parts[1], BASE64_FLAGS)
            val cipherBytes = Base64.decode(parts[2], BASE64_FLAGS)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val spec = GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
            cipher.init(Cipher.DECRYPT_MODE, keyProvider.getOrCreateKey(), spec)
            val plainBytes = cipher.doFinal(cipherBytes)
            String(plainBytes, Charsets.UTF_8)
        } catch (e: GeneralSecurityException) {
            throw CryptoException("Failed to decrypt or authenticate stored credential", e)
        } catch (e: IllegalArgumentException) {
            throw CryptoException("Corrupted base64 credential payload", e)
        }
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PAYLOAD_VERSION = "v1"
        private const val SEPARATOR = ":"
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val BASE64_FLAGS = Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING
    }
}

object CredentialMasker {
    fun maskApiKey(apiKey: String): String {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.length <= 8) return "••••••••"
        return "${trimmed.take(4)}••••${trimmed.takeLast(4)}"
    }
}
