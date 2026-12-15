package com.example.security

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.example.core.BinanceCredentials
import com.example.core.BinanceSecretsStore
import com.example.data.BinanceAccountDto
import com.example.data.BinanceApiRestrictionsDto
import com.example.model.ExecutionMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

private class InMemoryAesKeyProvider : AesKeyProvider {
    private var key: SecretKey? = null

    override fun getOrCreateKey(): SecretKey {
        return key ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also {
            key = it
        }
    }

    override fun resetKey() {
        key = null
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecurityModuleTest {

    @Test
    fun `aes gcm cipher encrypts with random IVs and authenticates ciphertext`() {
        val cipher = AesGcmCredentialCipher(InMemoryAesKeyProvider())
        val secret = "binance_secret_top_confidential_987654"

        val enc1 = cipher.encrypt(secret)
        val enc2 = cipher.encrypt(secret)

        assertTrue(enc1.startsWith("v1:"))
        assertFalse(enc1.contains(secret))
        assertNotEquals("Each encryption must use a fresh random IV", enc1, enc2)
        assertEquals(secret, cipher.decrypt(enc1))
        assertEquals(secret, cipher.decrypt(enc2))

        // Tamper with ciphertext payload -> must fail GCM authentication
        val parts = enc1.split(":")
        val tamperedChar = if (parts[2].first() == 'A') 'B' else 'A'
        val tampered = "${parts[0]}:${parts[1]}:$tamperedChar${parts[2].drop(1)}"
        var failed = false
        try {
            cipher.decrypt(tampered)
        } catch (_: CryptoException) {
            failed = true
        }
        assertTrue("Tampered ciphertext must throw CryptoException", failed)
    }

    @Test
    fun `credential masker and toString never expose raw secrets`() {
        val creds = BinanceCredentials(
            apiKey = "AbCd1234567890WxYz",
            apiSecret = "SUPER_SECRET_PRIVATE_KEY_NEVER_LOG",
            useTestnet = false,
            tradingAuthorized = false,
            isEncryptedAtRest = true
        )
        assertEquals("AbCd••••WxYz", creds.maskedApiKey)
        val logText = creds.toString()
        assertFalse(logText.contains("SUPER_SECRET_PRIVATE_KEY_NEVER_LOG"))
        assertFalse(logText.contains("1234567890"))
        assertTrue(logText.contains("AbCd••••WxYz"))
    }

    @Test
    fun `secrets store encrypts at rest, defaults to read-only, and resets authorization on rotation`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(Dispatchers.IO + Job())
        val dsFile = File(context.filesDir, "vault_test_${UUID.randomUUID()}.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) { dsFile }
        val store = BinanceSecretsStore(
            context = context,
            cipher = AesGcmCredentialCipher(InMemoryAesKeyProvider()),
            dataStore = dataStore
        )

        try {
            val rawKey = "LIVE_API_KEY_12345678"
            val rawSecret = "LIVE_API_SECRET_ABCDEFGH"

            store.saveCredentials(rawKey, rawSecret, useTestnet = false)

            // Stored raw value in DataStore is encrypted, not plaintext
            val storedCiphertext = store.readRawStoredKeyValueForAudit()
            assertTrue(storedCiphertext != null && storedCiphertext.startsWith("v1:"))
            assertNotEquals(rawKey, storedCiphertext)

            val loaded = store.getCredentials()
            assertEquals(rawKey, loaded.apiKey)
            assertEquals(rawSecret, loaded.apiSecret)
            assertFalse("New credentials must default to Read-Only (tradingAuthorized=false)", loaded.tradingAuthorized)
            assertTrue(loaded.isEncryptedAtRest)

            // Authorize trading after verification passes
            store.saveVerification(
                BinanceSecurityVerification(
                    status = KeyPermissionStatus.VERIFIED_TRADING_ENABLED,
                    enableReading = true,
                    enableSpotTrading = true,
                    enableWithdrawals = false,
                    canTradeOnAccount = true,
                    isLiveSpotEndpoint = true
                )
            )
            store.setTradingAuthorized(true)
            assertTrue(store.getCredentials().tradingAuthorized)

            // Rotating keys must immediately revoke trading authorization & clear old verification
            store.saveCredentials("ROTATED_KEY_99990000", "ROTATED_SECRET_11112222", useTestnet = true)
            val rotated = store.getCredentials()
            assertFalse(rotated.tradingAuthorized)
            assertNull(store.getVerification())

            // Wipe vault
            store.clearCredentials()
            val cleared = store.getCredentials()
            assertFalse(cleared.isConfigured)
            assertEquals("", cleared.apiKey)
            assertEquals("", cleared.apiSecret)
        } finally {
            scope.cancel()
            dsFile.delete()
        }
    }

    @Test
    fun `permission verifier enforces read-only default and blocks high-risk withdrawal keys`() {
        val account = BinanceAccountDto(
            canTrade = true,
            accountType = "SPOT",
            permissions = listOf("SPOT")
        )

        // Case 1: Live Spot Read-Only key
        val readOnlyRes = BinancePermissionVerifier.evaluatePermissions(
            account = account.copy(canTrade = false),
            restrictions = BinanceApiRestrictionsDto(
                enableReading = true,
                enableSpotAndMarginTrading = false,
                enableWithdrawals = false
            ),
            isLiveSpotEndpoint = true
        )
        assertEquals(KeyPermissionStatus.VERIFIED_READ_ONLY, readOnlyRes.status)
        val readOnlyDecision = BinancePermissionVerifier.authorizeOrderExecution(
            mode = ExecutionMode.BINANCE_LIVE,
            credentials = BinanceCredentials("key12345678", "sec12345678", useTestnet = false, tradingAuthorized = true),
            verification = readOnlyRes
        )
        assertTrue(readOnlyDecision is TradeAuthorizationDecision.Blocked)

        // Case 2: Live Spot Trading-enabled key, but user has NOT explicitly authorized trading -> Read-Only Enforced
        val tradingKeyVerification = BinancePermissionVerifier.evaluatePermissions(
            account = account,
            restrictions = BinanceApiRestrictionsDto(
                enableReading = true,
                enableSpotAndMarginTrading = true,
                enableWithdrawals = false,
                ipRestrict = true
            ),
            isLiveSpotEndpoint = true
        )
        assertEquals(KeyPermissionStatus.VERIFIED_TRADING_ENABLED, tradingKeyVerification.status)
        assertEquals(EffectiveAccessMode.READ_ONLY_ENFORCED, tradingKeyVerification.effectiveAccessMode(tradingAuthorizedByUser = false))
        val lockedDecision = BinancePermissionVerifier.authorizeOrderExecution(
            mode = ExecutionMode.BINANCE_LIVE,
            credentials = BinanceCredentials("key12345678", "sec12345678", useTestnet = false, tradingAuthorized = false),
            verification = tradingKeyVerification
        )
        assertTrue(lockedDecision is TradeAuthorizationDecision.Blocked)

        // Case 3: Trading-enabled key AND explicitly authorized -> Allowed
        assertEquals(EffectiveAccessMode.TRADING_AUTHORIZED, tradingKeyVerification.effectiveAccessMode(tradingAuthorizedByUser = true))
        val allowedDecision = BinancePermissionVerifier.authorizeOrderExecution(
            mode = ExecutionMode.BINANCE_LIVE,
            credentials = BinanceCredentials("key12345678", "sec12345678", useTestnet = false, tradingAuthorized = true),
            verification = tradingKeyVerification
        )
        assertTrue(allowedDecision is TradeAuthorizationDecision.Allowed)

        // Case 4: Withdrawals enabled -> Rejected High-Risk even if tradingAuthorized=true
        val highRiskVerification = BinancePermissionVerifier.evaluatePermissions(
            account = account,
            restrictions = BinanceApiRestrictionsDto(
                enableReading = true,
                enableSpotAndMarginTrading = true,
                enableWithdrawals = true
            ),
            isLiveSpotEndpoint = true
        )
        assertEquals(KeyPermissionStatus.REJECTED_HIGH_RISK, highRiskVerification.status)
        val highRiskDecision = BinancePermissionVerifier.authorizeOrderExecution(
            mode = ExecutionMode.BINANCE_LIVE,
            credentials = BinanceCredentials("key12345678", "sec12345678", useTestnet = false, tradingAuthorized = true),
            verification = highRiskVerification
        )
        assertTrue(highRiskDecision is TradeAuthorizationDecision.Blocked)
    }
}
