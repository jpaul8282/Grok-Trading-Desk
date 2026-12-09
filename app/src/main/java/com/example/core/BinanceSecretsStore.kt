package com.example.core

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.binancePrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "binance_credentials_store"
)

data class BinanceCredentials(
    val apiKey: String = "",
    val apiSecret: String = "",
    val useTestnet: Boolean = true
) {
    val isConfigured: Boolean
        get() = apiKey.isNotBlank() && apiSecret.isNotBlank()
}

class BinanceSecretsStore(private val context: Context) {
    private object Keys {
        val API_KEY = stringPreferencesKey("binance_api_key")
        val API_SECRET = stringPreferencesKey("binance_api_secret")
        val USE_TESTNET = stringPreferencesKey("binance_use_testnet")
    }

    val credentialsFlow: Flow<BinanceCredentials> = context.binancePrefsDataStore.data.map { prefs ->
        BinanceCredentials(
            apiKey = prefs[Keys.API_KEY].orEmpty(),
            apiSecret = prefs[Keys.API_SECRET].orEmpty(),
            useTestnet = prefs[Keys.USE_TESTNET]?.toBooleanStrictOrNull() ?: true
        )
    }

    suspend fun getCredentials(): BinanceCredentials = credentialsFlow.first()

    suspend fun saveCredentials(apiKey: String, apiSecret: String, useTestnet: Boolean) {
        context.binancePrefsDataStore.edit { prefs ->
            prefs[Keys.API_KEY] = apiKey.trim()
            prefs[Keys.API_SECRET] = apiSecret.trim()
            prefs[Keys.USE_TESTNET] = useTestnet.toString()
        }
    }

    suspend fun clearCredentials() {
        context.binancePrefsDataStore.edit { prefs ->
            prefs.remove(Keys.API_KEY)
            prefs.remove(Keys.API_SECRET)
        }
    }
}
