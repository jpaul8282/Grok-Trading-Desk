package com.example.core

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.security.AesGcmCredentialCipher
import com.example.security.BinanceSecurityVerification
import com.example.security.CredentialCipher
import com.example.security.CredentialMasker
import com.example.security.CryptoException
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private const val TAG = "BinanceSecretsStore"

private val Context.binancePrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "binance_credentials_store"
)

data class BinanceCredentials(
    val apiKey: String = "",
    val apiSecret: String = "",
    val useTestnet: Boolean = true,
    val tradingAuthorized: Boolean = false,
    val isEncryptedAtRest: Boolean = false,
    val encryptionAlgorithm: String = ""
) {
    val isConfigured: Boolean
        get() = apiKey.isNotBlank() && apiSecret.isNotBlank()

    val maskedApiKey: String
        get() = CredentialMasker.maskApiKey(apiKey)

    override fun toString(): String {
        return "BinanceCredentials(maskedApiKey=$maskedApiKey, useTestnet=$useTestnet, " +
            "tradingAuthorized=$tradingAuthorized, isEncryptedAtRest=$isEncryptedAtRest)"
    }
}

class BinanceSecretsStore(
    private val context: Context,
    private val cipher: CredentialCipher = AesGcmCredentialCipher(),
    private val dataStore: DataStore<Preferences> = context.binancePrefsDataStore
) {
    private object Keys {
        // Legacy plaintext keys removed during upgrade
        val LEGACY_API_KEY = stringPreferencesKey("binance_api_key")
        val LEGACY_API_SECRET = stringPreferencesKey("binance_api_secret")

        // Encrypted AES-256-GCM vault keys
        val ENC_API_KEY = stringPreferencesKey("enc_binance_api_key_v1")
        val ENC_API_SECRET = stringPreferencesKey("enc_binance_api_secret_v1")
        val USE_TESTNET = stringPreferencesKey("binance_use_testnet")
        val TRADING_AUTHORIZED = booleanPreferencesKey("binance_trading_authorized")
        val VERIFICATION_JSON = stringPreferencesKey("binance_security_verification_v1")
    }

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val verificationAdapter = moshi.adapter(BinanceSecurityVerification::class.java)

    val credentialsFlow: Flow<BinanceCredentials> = dataStore.data.map { prefs ->
        val encKey = prefs[Keys.ENC_API_KEY].orEmpty()
        val encSecret = prefs[Keys.ENC_API_SECRET].orEmpty()

        val decryptedKey = safeDecrypt(encKey)
        val decryptedSecret = safeDecrypt(encSecret)
        val hasValidEncryptedPair = decryptedKey.isNotBlank() && decryptedSecret.isNotBlank()

        BinanceCredentials(
            apiKey = decryptedKey,
            apiSecret = decryptedSecret,
            useTestnet = prefs[Keys.USE_TESTNET]?.toBooleanStrictOrNull() ?: true,
            tradingAuthorized = if (hasValidEncryptedPair) {
                prefs[Keys.TRADING_AUTHORIZED] ?: false
            } else {
                false
            },
            isEncryptedAtRest = hasValidEncryptedPair,
            encryptionAlgorithm = if (hasValidEncryptedPair) cipher.algorithmLabel else ""
        )
    }

    val verificationFlow: Flow<BinanceSecurityVerification?> = dataStore.data.map { prefs ->
        val json = prefs[Keys.VERIFICATION_JSON] ?: return@map null
        runCatching { verificationAdapter.fromJson(json) }.getOrNull()
    }

    suspend fun getCredentials(): BinanceCredentials = credentialsFlow.first()

    suspend fun getVerification(): BinanceSecurityVerification? = verificationFlow.first()

    /**
     * Encrypts API key & secret with Android Keystore AES-256-GCM before storing in DataStore.
     * Rotating or saving new keys ALWAYS resets `tradingAuthorized = false` (Read-Only Default)
     * and clears stale permission verification until the new key is verified.
     */
    suspend fun saveCredentials(apiKey: String, apiSecret: String, useTestnet: Boolean) {
        val cleanKey = apiKey.trim()
        val cleanSecret = apiSecret.trim()
        if (cleanKey.isBlank() || cleanSecret.isBlank()) {
            throw IllegalArgumentException("API Key and Secret cannot be blank.")
        }
        val encryptedKey = cipher.encrypt(cleanKey)
        val encryptedSecret = cipher.encrypt(cleanSecret)

        dataStore.edit { prefs ->
            prefs.remove(Keys.LEGACY_API_KEY)
            prefs.remove(Keys.LEGACY_API_SECRET)
            prefs[Keys.ENC_API_KEY] = encryptedKey
            prefs[Keys.ENC_API_SECRET] = encryptedSecret
            prefs[Keys.USE_TESTNET] = useTestnet.toString()
            // Enforce Read-Only default on every credential save/rotation
            prefs[Keys.TRADING_AUTHORIZED] = false
            prefs.remove(Keys.VERIFICATION_JSON)
        }
    }

    suspend fun saveVerification(verification: BinanceSecurityVerification) {
        val json = verificationAdapter.toJson(verification)
        dataStore.edit { prefs ->
            prefs[Keys.VERIFICATION_JSON] = json
            // Automatically revoke trading authorization if verification finds Read-Only or High-Risk key
            if (!verification.enableSpotTrading || verification.enableWithdrawals) {
                prefs[Keys.TRADING_AUTHORIZED] = false
            }
        }
    }

    suspend fun setTradingAuthorized(authorized: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.TRADING_AUTHORIZED] = authorized
        }
    }

    suspend fun clearCredentials() {
        dataStore.edit { prefs ->
            prefs.remove(Keys.LEGACY_API_KEY)
            prefs.remove(Keys.LEGACY_API_SECRET)
            prefs.remove(Keys.ENC_API_KEY)
            prefs.remove(Keys.ENC_API_SECRET)
            prefs.remove(Keys.TRADING_AUTHORIZED)
            prefs.remove(Keys.VERIFICATION_JSON)
        }
    }

    /**
     * Reads raw stored ciphertext/legacy entries for diagnostics/testing without decrypting.
     */
    suspend fun readRawStoredKeyValueForAudit(): String? = dataStore.data.first()[Keys.ENC_API_KEY]

    private fun safeDecrypt(encoded: String): String {
        if (encoded.isBlank()) return ""
        return try {
            cipher.decrypt(encoded)
        } catch (e: CryptoException) {
            Log.w(TAG, "Unable to decrypt stored Binance credential payload (vault locked/reset required).")
            ""
        }
    }
}
