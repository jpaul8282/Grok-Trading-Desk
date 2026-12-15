package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.BinanceCredentials
import com.example.model.AgentStepResult
import com.example.model.AgentStepStatus
import com.example.model.DEFAULT_DESK_DIRECTIVE
import com.example.model.DeskConfig
import com.example.model.ExecutionMode
import com.example.model.PipelineRunState
import com.example.model.TradeOutcome
import com.example.security.BinanceSecurityVerification
import com.example.security.EffectiveAccessMode
import com.example.ui.theme.AmberRisk
import com.example.ui.theme.CrimsonLoss
import com.example.ui.theme.CyanTelemetry
import com.example.ui.theme.EmeraldPrimary

@Composable
fun DeskScreen(
    config: DeskConfig,
    pipelineState: PipelineRunState,
    onRunPipeline: (String?) -> Unit,
    onSaveDirective: (String) -> Unit,
    credentials: BinanceCredentials = BinanceCredentials(),
    verification: BinanceSecurityVerification? = null,
    modifier: Modifier = Modifier
) {
    var selectedTarget by remember { mutableStateOf("AUTO") }
    var showPromptEditor by remember { mutableStateOf(false) }
    var directiveDraft by remember(config.deskDirective) { mutableStateOf(config.deskDirective) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header & Control Panel
        item {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "SIX-AGENT TRADING DESK",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "No agent can approve its own work. Missing data or logs halt execution.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (config.modeEnum != ExecutionMode.PAPER) {
                        val effectiveMode = verification?.effectiveAccessMode(credentials.tradingAuthorized)
                            ?: EffectiveAccessMode.READ_ONLY_ENFORCED
                        val pillColor = when (effectiveMode) {
                            EffectiveAccessMode.READ_ONLY_ENFORCED -> CyanTelemetry
                            EffectiveAccessMode.TRADING_AUTHORIZED -> AmberRisk
                            EffectiveAccessMode.BLOCKED_HIGH_RISK -> CrimsonLoss
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = pillColor.copy(alpha = 0.12f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, pillColor.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Shield,
                                    contentDescription = "Security Vault Policy",
                                    tint = pillColor,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = when (effectiveMode) {
                                        EffectiveAccessMode.READ_ONLY_ENFORCED ->
                                            "SECURITY VAULT: READ-ONLY ENFORCED (EXECUTOR will block live orders)"
                                        EffectiveAccessMode.TRADING_AUTHORIZED ->
                                            "SECURITY VAULT: TRADING AUTHORIZED (${config.modeEnum.displayLabel}, withdrawals OFF)"
                                        EffectiveAccessMode.BLOCKED_HIGH_RISK ->
                                            "SECURITY VAULT: KEY BLOCKED (Withdrawals enabled on Binance API key)"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = pillColor
                                )
                            }
                        }
                    }

                    // Pair Target Selector
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val targets = listOf("AUTO") + config.watchedPairs
                        targets.forEach { sym ->
                            val selected = selectedTarget == sym
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .border(
                                        1.dp,
                                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable(enabled = !pipelineState.isRunning) { selectedTarget = sym }
                                    .testTag("desk_target_$sym")
                            ) {
                                Text(
                                    text = if (sym == "AUTO") "AUTO SCAN" else sym,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = {
                                onRunPipeline(if (selectedTarget == "AUTO") null else selectedTarget)
                            },
                            enabled = !pipelineState.isRunning,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp)
                                .testTag("run_six_agent_desk_button")
                        ) {
                            if (pipelineState.isRunning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Running ${pipelineState.activeRole?.title ?: "Desk"}...",
                                    style = MaterialTheme.typography.labelLarge
                                )
                            } else {
                                Icon(Icons.Default.PlayArrow, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "RUN 6-AGENT DESK",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = { showPromptEditor = !showPromptEditor },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .height(50.dp)
                                .testTag("toggle_prompt_editor_button")
                        ) {
                            Icon(Icons.Default.EditNote, contentDescription = "Edit Desk Prompt")
                        }
                    }

                    // Expandable Desk Prompt ("Paste into Desk" Editor)
                    AnimatedVisibility(visible = showPromptEditor) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            Text(
                                text = "DESK STRATEGY PROMPT (SEPARATION OF POWERS REMAINS HARD-LOCKED)",
                                style = MaterialTheme.typography.labelSmall,
                                color = CyanTelemetry
                            )
                            OutlinedTextField(
                                value = directiveDraft,
                                onValueChange = { directiveDraft = it },
                                minLines = 4,
                                maxLines = 7,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("desk_directive_input")
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { directiveDraft = DEFAULT_DESK_DIRECTIVE },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Reset Default")
                                }
                                Button(
                                    onClick = {
                                        onSaveDirective(directiveDraft)
                                        showPromptEditor = false
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("save_directive_button")
                                ) {
                                    Text("Save Prompt")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Outcome Banner if finished
        if (pipelineState.finalOutcome != null || pipelineState.errorMessage != null) {
            item {
                val outcome = pipelineState.finalOutcome
                val bannerColor = when {
                    pipelineState.errorMessage != null -> CrimsonLoss
                    outcome?.isTradeExecuted == true -> EmeraldPrimary
                    outcome == TradeOutcome.HALTED_TOOL_FAILURE -> CrimsonLoss
                    else -> AmberRisk
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = bannerColor.copy(alpha = 0.14f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, bannerColor.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = pipelineState.errorMessage ?: "DESK OUTCOME: ${outcome?.label?.uppercase()}",
                            style = MaterialTheme.typography.titleMedium,
                            color = bannerColor
                        )
                        if (pipelineState.completedLogId != null) {
                            Text(
                                text = "Immutable Audit ID: ${pipelineState.completedLogId}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // 6-Agent Separation-of-Powers Pipeline Cards
        items(pipelineState.steps, key = { it.role.name }) { step ->
            AgentPipelineStepCard(step = step)
        }
    }
}

@Composable
private fun AgentPipelineStepCard(step: AgentStepResult) {
    val (statusColor, statusLabel, icon) = when (step.status) {
        AgentStepStatus.PENDING -> Triple(
            MaterialTheme.colorScheme.onSurfaceVariant,
            "STANDBY",
            Icons.Default.Schedule
        )
        AgentStepStatus.RUNNING -> Triple(
            CyanTelemetry,
            "ACTIVE",
            Icons.Default.Schedule
        )
        AgentStepStatus.PASSED -> Triple(
            EmeraldPrimary,
            "CLEARED",
            Icons.Default.CheckCircle
        )
        AgentStepStatus.VETOED -> Triple(
            AmberRisk,
            "BLOCKED",
            Icons.Default.Block
        )
        AgentStepStatus.HALTED -> Triple(
            CrimsonLoss,
            "HALTED",
            Icons.Default.ErrorOutline
        )
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = if (step.status == AgentStepStatus.RUNNING) 1.5.dp else 1.dp,
                color = if (step.status == AgentStepStatus.PENDING) MaterialTheme.colorScheme.outline else statusColor.copy(alpha = 0.65f),
                shape = RoundedCornerShape(14.dp)
            )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (step.status == AgentStepStatus.RUNNING) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = statusColor,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(statusColor.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = statusLabel,
                                tint = statusColor,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                    Text(
                        text = step.role.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = statusColor.copy(alpha = 0.14f)
                ) {
                    val timing = if (step.durationMs > 0L) " • ${step.durationMs}ms" else ""
                    Text(
                        text = "$statusLabel$timing",
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            // Separation-of-powers constraint pill
            Text(
                text = "CONSTRAINT: ${step.role.restriction}",
                style = MaterialTheme.typography.labelSmall,
                color = CyanTelemetry
            )

            Text(
                text = step.headline,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )

            Text(
                text = step.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
