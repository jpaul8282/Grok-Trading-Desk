package com.example.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.core.BinanceCredentials
import com.example.model.DeskConfig
import com.example.model.ExecutionMode
import com.example.security.BinanceSecurityVerification
import com.example.security.EffectiveAccessMode
import com.example.security.KeyPermissionStatus
import com.example.ui.theme.AmberRisk
import com.example.ui.theme.CrimsonLoss
import com.example.ui.theme.CyanTelemetry
import com.example.ui.theme.EmeraldPrimary
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    config: DeskConfig,
    credentials: BinanceCredentials,
    verification: BinanceSecurityVerification?,
    binanceStatusMessage: String?,
    userEmail: String?,
    onSaveRiskAndMode: (
        mode: ExecutionMode,
        maxPositionPct: Double,
        maxRiskPerTradePct: Double,
        dailyLossLimitUsd: Double,
        maxOpenPositions: Int,
        watchedPairs: List<String>
    ) -> Unit,
    onResetPaperCash: () -> Unit,
    onSaveAndTestBinance: (apiKey: String, apiSecret: String, useTestnet: Boolean) -> Unit,
    onReverifyPermissions: () -> Unit,
    onSetTradingAuthorized: (Boolean) -> Unit,
    onClearBinance: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedMode by remember(config.executionMode) { mutableStateOf(config.modeEnum) }
    var maxPositionPct by remember(config.maxPositionPct) { mutableFloatStateOf(config.maxPositionPct.toFloat()) }
    var maxRiskPct by remember(config.maxRiskPerTradePct) { mutableFloatStateOf(config.maxRiskPerTradePct.toFloat()) }
    var dailyLossLimit by remember(config.dailyLossLimitUsd) { mutableFloatStateOf(config.dailyLossLimitUsd.toFloat()) }
    var maxOpenPos by remember(config.maxOpenPositions) { mutableFloatStateOf(config.maxOpenPositions.toFloat()) }
    var watchedPairs by remember(config.watchedPairs) { mutableStateOf(config.watchedPairs) }
    var newPairInput by remember { mutableStateOf("") }

    var apiKeyInput by remember { mutableStateOf("") }
    var apiSecretInput by remember { mutableStateOf("") }
    var useTestnet by remember(credentials.useTestnet) { mutableStateOf(credentials.useTestnet) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Execution Mode & Risk Guardrails
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = "EXECUTION MODE & RISK GUARDRAILS",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ExecutionMode.entries.forEach { mode ->
                            val selected = selectedMode == mode
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .border(
                                        1.dp,
                                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable { selectedMode = mode }
                                    .testTag("mode_option_${mode.wireValue}")
                            ) {
                                Text(
                                    text = mode.displayLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)
                                )
                            }
                        }
                    }

                    // Max Position %
                    Column {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Max Position Size", style = MaterialTheme.typography.bodyMedium)
                            Text("${maxPositionPct.roundToInt()}% equity", style = MaterialTheme.typography.labelMedium, color = CyanTelemetry)
                        }
                        Slider(
                            value = maxPositionPct,
                            onValueChange = { maxPositionPct = it },
                            valueRange = 5f..50f
                        )
                    }

                    // Max Risk / Trade %
                    Column {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Max Risk Per Trade", style = MaterialTheme.typography.bodyMedium)
                            Text("${String.format(Locale.US, "%.1f", maxRiskPct)}%", style = MaterialTheme.typography.labelMedium, color = AmberRisk)
                        }
                        Slider(
                            value = maxRiskPct,
                            onValueChange = { maxRiskPct = it },
                            valueRange = 0.5f..5.0f
                        )
                    }

                    // Daily Loss Limit USD
                    Column {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Account Daily Loss Limit", style = MaterialTheme.typography.bodyMedium)
                            Text("$${dailyLossLimit.roundToInt()}", style = MaterialTheme.typography.labelMedium, color = CrimsonLoss)
                        }
                        Slider(
                            value = dailyLossLimit,
                            onValueChange = { dailyLossLimit = it },
                            valueRange = 50f..2500f
                        )
                    }

                    // Max Open Positions
                    Column {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Max Concurrent Positions", style = MaterialTheme.typography.bodyMedium)
                            Text("${maxOpenPos.roundToInt()}", style = MaterialTheme.typography.labelMedium, color = EmeraldPrimary)
                        }
                        Slider(
                            value = maxOpenPos,
                            onValueChange = { maxOpenPos = it },
                            valueRange = 1f..10f,
                            steps = 8
                        )
                    }

                    // Watched Binance Pairs
                    Text("SCOUT Watchlist Pairs", style = MaterialTheme.typography.titleSmall)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        watchedPairs.forEach { pair ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                                ) {
                                    Text(pair, style = MaterialTheme.typography.labelMedium)
                                    if (watchedPairs.size > 1) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Remove $pair",
                                            modifier = Modifier
                                                .size(20.dp)
                                                .padding(start = 4.dp)
                                                .clickable { watchedPairs = watchedPairs.filter { it != pair } }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = newPairInput,
                            onValueChange = { newPairInput = it.uppercase(Locale.US) },
                            placeholder = { Text("Add pair e.g. DOGEUSDT") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("add_pair_input")
                        )
                        Button(
                            onClick = {
                                val cleaned = newPairInput.trim().uppercase(Locale.US)
                                if (cleaned.length in 5..15 && cleaned !in watchedPairs && watchedPairs.size < 15) {
                                    watchedPairs = watchedPairs + cleaned
                                    newPairInput = ""
                                }
                            },
                            modifier = Modifier
                                .height(52.dp)
                                .testTag("add_pair_button")
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "Add pair")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = {
                                onSaveRiskAndMode(
                                    selectedMode,
                                    maxPositionPct.toDouble(),
                                    maxRiskPct.toDouble(),
                                    dailyLossLimit.toDouble(),
                                    maxOpenPos.roundToInt(),
                                    watchedPairs
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("save_risk_config_button")
                        ) {
                            Text("Save Guardrails")
                        }

                        OutlinedButton(
                            onClick = onResetPaperCash,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("reset_paper_cash_button")
                        ) {
                            Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("$10K Paper")
                        }
                    }
                }
            }
        }

        // 2. Security Vault & Binance Spot / Testnet HMAC API Integration
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Shield, contentDescription = null, tint = EmeraldPrimary)
                        Text(
                            text = "SECURITY VAULT & BINANCE API",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        text = "Credentials are encrypted at rest with Android Keystore (AES-256-GCM). Connections default strictly to Read-Only unless trading is verified and explicitly authorized.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    // Encrypted Vault & Effective Access Summary
                    if (credentials.isConfigured) {
                        val effectiveMode = verification?.effectiveAccessMode(credentials.tradingAuthorized)
                            ?: EffectiveAccessMode.READ_ONLY_ENFORCED
                        val policyColor = when (effectiveMode) {
                            EffectiveAccessMode.READ_ONLY_ENFORCED -> CyanTelemetry
                            EffectiveAccessMode.TRADING_AUTHORIZED -> AmberRisk
                            EffectiveAccessMode.BLOCKED_HIGH_RISK -> CrimsonLoss
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, policyColor.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Lock,
                                            contentDescription = "Encrypted Keystore",
                                            tint = EmeraldPrimary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = "Key: ${credentials.maskedApiKey}",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = policyColor.copy(alpha = 0.16f)
                                    ) {
                                        Text(
                                            text = effectiveMode.label.uppercase(Locale.US),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = policyColor,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                }

                                Text(
                                    text = "Vault: ${credentials.encryptionAlgorithm.ifBlank { "AES-256-GCM" }} • Network: ${if (credentials.useTestnet) "Spot Testnet" else "Live Spot"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                // Verified Permission Chips
                                if (verification != null) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        PermissionBadge(
                                            label = if (verification.enableReading) "Reading: ON" else "Reading: OFF",
                                            color = if (verification.enableReading) EmeraldPrimary else CrimsonLoss
                                        )
                                        PermissionBadge(
                                            label = if (verification.enableSpotTrading) "Spot Key: YES" else "Spot Key: READ-ONLY",
                                            color = if (verification.enableSpotTrading) AmberRisk else CyanTelemetry
                                        )
                                        PermissionBadge(
                                            label = if (verification.enableWithdrawals) "Withdrawals: DANGER" else "Withdrawals: OFF",
                                            color = if (verification.enableWithdrawals) CrimsonLoss else EmeraldPrimary
                                        )
                                        if (verification.isLiveSpotEndpoint) {
                                            PermissionBadge(
                                                label = if (verification.ipRestricted) "IP Whitelist: ON" else "IP Whitelist: OFF",
                                                color = if (verification.ipRestricted) EmeraldPrimary else AmberRisk
                                            )
                                        }
                                    }
                                }

                                // Explicit Trade Execution Authorization Switch
                                val canAuthorizeTrading = verification?.status == KeyPermissionStatus.VERIFIED_TRADING_ENABLED &&
                                    verification.enableSpotTrading &&
                                    !verification.enableWithdrawals

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(
                                            text = "Authorize Live Order Execution",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = when {
                                                verification?.enableWithdrawals == true ->
                                                    "Blocked: Disable withdrawals on Binance key first."
                                                verification?.status == KeyPermissionStatus.VERIFIED_READ_ONLY ->
                                                    "Locked Read-Only: Binance key does not allow Spot orders."
                                                verification == null || verification.status == KeyPermissionStatus.UNVERIFIED || verification.status == KeyPermissionStatus.VERIFICATION_FAILED ->
                                                    "Verify API permissions before authorizing execution."
                                                credentials.tradingAuthorized ->
                                                    "Authorized: EXECUTOR can place signed orders."
                                                else ->
                                                    "Read-Only Enforced: Portfolio sync works; orders stay blocked."
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = credentials.tradingAuthorized,
                                        enabled = canAuthorizeTrading || credentials.tradingAuthorized,
                                        onCheckedChange = { onSetTradingAuthorized(it) },
                                        modifier = Modifier.testTag("authorize_trading_switch")
                                    )
                                }

                                OutlinedButton(
                                    onClick = onReverifyPermissions,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("reverify_binance_permissions_button")
                                ) {
                                    Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Re-Verify API Permissions")
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        label = { Text(if (credentials.isConfigured) "Rotate Binance API Key" else "Binance API Key") },
                        placeholder = {
                            if (credentials.isConfigured) Text("Encrypted (${credentials.maskedApiKey}) — enter new key to replace")
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("binance_api_key_input")
                    )

                    OutlinedTextField(
                        value = apiSecretInput,
                        onValueChange = { apiSecretInput = it },
                        label = { Text(if (credentials.isConfigured) "Rotate Binance API Secret" else "Binance API Secret") },
                        placeholder = {
                            if (credentials.isConfigured) Text("Encrypted in Android Keystore")
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("binance_api_secret_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("Use Binance Spot Testnet", style = MaterialTheme.typography.bodyMedium)
                            Text("testnet.binance.vision", style = MaterialTheme.typography.labelSmall, color = CyanTelemetry)
                        }
                        Switch(
                            checked = useTestnet,
                            onCheckedChange = { useTestnet = it },
                            modifier = Modifier.testTag("binance_testnet_switch")
                        )
                    }

                    if (!binanceStatusMessage.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = binanceStatusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = CyanTelemetry,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = {
                                onSaveAndTestBinance(apiKeyInput, apiSecretInput, useTestnet)
                                apiKeyInput = ""
                                apiSecretInput = ""
                            },
                            enabled = apiKeyInput.isNotBlank() && apiSecretInput.isNotBlank(),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("save_test_binance_button")
                        ) {
                            Text("Encrypt, Save & Verify")
                        }
                        OutlinedButton(
                            onClick = {
                                apiKeyInput = ""
                                apiSecretInput = ""
                                onClearBinance()
                            },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = CrimsonLoss),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("clear_binance_keys_button")
                        ) {
                            Text("Wipe Vault")
                        }
                    }
                }
            }
        }

        // 3. Authenticated Google Session
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = EmeraldPrimary)
                        Column {
                            Text("Google Account", style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = userEmail ?: "Authenticated Trader",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onSignOut,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = CrimsonLoss),
                        modifier = Modifier.testTag("sign_out_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Sign Out")
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionBadge(label: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.14f),
        modifier = Modifier.border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
