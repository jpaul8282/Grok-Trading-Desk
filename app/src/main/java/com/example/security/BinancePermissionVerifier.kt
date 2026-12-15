package com.example.security

import com.example.core.BinanceCredentials
import com.example.data.BinanceAccountDto
import com.example.data.BinanceApiRestrictionsDto
import com.example.model.ExecutionMode
import com.squareup.moshi.JsonClass

enum class KeyPermissionStatus(val label: String) {
    UNVERIFIED("Unverified"),
    VERIFIED_READ_ONLY("Verified Read-Only"),
    VERIFIED_TRADING_ENABLED("Trading Enabled (Key)"),
    REJECTED_HIGH_RISK("Rejected: Withdrawals Enabled"),
    VERIFICATION_FAILED("Verification Failed")
}

enum class EffectiveAccessMode(val label: String) {
    READ_ONLY_ENFORCED("Read-Only Enforced"),
    TRADING_AUTHORIZED("Trading Authorized"),
    BLOCKED_HIGH_RISK("Blocked (High-Risk Key)")
}

@JsonClass(generateAdapter = true)
data class BinanceSecurityVerification(
    val status: KeyPermissionStatus = KeyPermissionStatus.UNVERIFIED,
    val enableReading: Boolean = false,
    val enableSpotTrading: Boolean = false,
    val enableWithdrawals: Boolean = false,
    val ipRestricted: Boolean = false,
    val canTradeOnAccount: Boolean = false,
    val accountPermissions: List<String> = emptyList(),
    val verifiedAtMs: Long = 0L,
    val isLiveSpotEndpoint: Boolean = false,
    val summary: String = "API permissions not yet verified."
) {
    fun effectiveAccessMode(tradingAuthorizedByUser: Boolean): EffectiveAccessMode = when {
        status == KeyPermissionStatus.REJECTED_HIGH_RISK || enableWithdrawals ->
            EffectiveAccessMode.BLOCKED_HIGH_RISK
        tradingAuthorizedByUser && status == KeyPermissionStatus.VERIFIED_TRADING_ENABLED && enableSpotTrading ->
            EffectiveAccessMode.TRADING_AUTHORIZED
        else ->
            EffectiveAccessMode.READ_ONLY_ENFORCED
    }
}

sealed class TradeAuthorizationDecision {
    data class Allowed(val reason: String) : TradeAuthorizationDecision()
    data class Blocked(val reason: String, val isSecurityPolicyBlock: Boolean = true) : TradeAuthorizationDecision()
}

object BinancePermissionVerifier {

    /**
     * Evaluates Binance account and (on Live Spot) API restriction flags into a canonical
     * security verification snapshot.
     *
     * Note: Binance Spot Testnet does not expose `/sapi/v1/account/apiRestrictions`, so when
     * `restrictions == null`, we derive permissions from the signed `/api/v3/account` response.
     */
    fun evaluatePermissions(
        account: BinanceAccountDto,
        restrictions: BinanceApiRestrictionsDto?,
        isLiveSpotEndpoint: Boolean,
        verifiedAtMs: Long = System.currentTimeMillis()
    ): BinanceSecurityVerification {
        val perms = account.permissions
        val spotAllowedOnAccount = account.canTrade &&
            (perms.isEmpty() || perms.any { it.equals("SPOT", ignoreCase = true) })

        if (restrictions != null) {
            val canSpotTrade = restrictions.enableSpotAndMarginTrading && spotAllowedOnAccount
            val status = when {
                restrictions.enableWithdrawals -> KeyPermissionStatus.REJECTED_HIGH_RISK
                canSpotTrade -> KeyPermissionStatus.VERIFIED_TRADING_ENABLED
                else -> KeyPermissionStatus.VERIFIED_READ_ONLY
            }
            val summary = when (status) {
                KeyPermissionStatus.REJECTED_HIGH_RISK ->
                    "HIGH RISK: Withdrawals are enabled on this Binance API key. Trading is blocked; disable withdrawals in Binance API Management."
                KeyPermissionStatus.VERIFIED_TRADING_ENABLED ->
                    "Spot trading & reading verified on Live Binance (withdrawals disabled${if (restrictions.ipRestrict) ", IP restricted" else ", no IP whitelist"}). Stays Read-Only until explicitly authorized."
                KeyPermissionStatus.VERIFIED_READ_ONLY ->
                    "Read-Only verified on Live Binance (Spot trading disabled on key). Portfolio sync allowed; order placement blocked."
                else -> "Permissions checked."
            }
            return BinanceSecurityVerification(
                status = status,
                enableReading = restrictions.enableReading,
                enableSpotTrading = canSpotTrade,
                enableWithdrawals = restrictions.enableWithdrawals,
                ipRestricted = restrictions.ipRestrict,
                canTradeOnAccount = account.canTrade,
                accountPermissions = perms,
                verifiedAtMs = verifiedAtMs,
                isLiveSpotEndpoint = isLiveSpotEndpoint,
                summary = summary
            )
        }

        // Testnet or fallback path using signed /api/v3/account
        val status = if (spotAllowedOnAccount) {
            KeyPermissionStatus.VERIFIED_TRADING_ENABLED
        } else {
            KeyPermissionStatus.VERIFIED_READ_ONLY
        }
        val summary = if (status == KeyPermissionStatus.VERIFIED_TRADING_ENABLED) {
            "HMAC-SHA256 verified (${if (isLiveSpotEndpoint) "Live Spot" else "Spot Testnet"}). Key permits Spot trading; local Read-Only lock remains active until explicitly authorized."
        } else {
            "Read-Only verified (`canTrade=false`). Portfolio tracking enabled; order execution blocked."
        }
        return BinanceSecurityVerification(
            status = status,
            enableReading = true,
            enableSpotTrading = spotAllowedOnAccount,
            enableWithdrawals = false,
            ipRestricted = false,
            canTradeOnAccount = account.canTrade,
            accountPermissions = perms,
            verifiedAtMs = verifiedAtMs,
            isLiveSpotEndpoint = isLiveSpotEndpoint,
            summary = summary
        )
    }

    /**
     * Mandatory security gate invoked before any signed order is constructed or sent to Binance.
     * Defaults strictly to Read-Only unless all verification and user authorization checks pass.
     */
    fun authorizeOrderExecution(
        mode: ExecutionMode,
        credentials: BinanceCredentials,
        verification: BinanceSecurityVerification?
    ): TradeAuthorizationDecision {
        if (mode == ExecutionMode.PAPER) {
            return TradeAuthorizationDecision.Allowed("Paper trading mode; no exchange order required.")
        }
        if (!credentials.isConfigured) {
            return TradeAuthorizationDecision.Blocked("Binance API credentials are not configured.")
        }
        if (verification == null ||
            verification.status == KeyPermissionStatus.UNVERIFIED ||
            verification.status == KeyPermissionStatus.VERIFICATION_FAILED
        ) {
            return TradeAuthorizationDecision.Blocked(
                "Binance API permissions are not verified. Connection is locked to Read-Only until API restrictions are verified."
            )
        }
        if (verification.enableWithdrawals || verification.status == KeyPermissionStatus.REJECTED_HIGH_RISK) {
            return TradeAuthorizationDecision.Blocked(
                "Security Vault rejected key: Withdrawals are enabled on this Binance API key."
            )
        }
        if (verification.status == KeyPermissionStatus.VERIFIED_READ_ONLY || !verification.enableSpotTrading) {
            return TradeAuthorizationDecision.Blocked(
                "Binance API connection is Read-Only (Spot trading not permitted on key). Order blocked."
            )
        }
        if (!credentials.tradingAuthorized) {
            return TradeAuthorizationDecision.Blocked(
                "Read-Only Enforced: Trading authorization is OFF in the Security Vault. Authorize trading in Config to place ${mode.displayLabel} orders."
            )
        }
        return TradeAuthorizationDecision.Allowed(
            "Security Vault & Binance API verification passed (${mode.displayLabel}, withdrawals disabled)."
        )
    }
}
