package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import com.example.model.TradeLog
import com.example.model.TradeOutcome
import com.example.ui.components.formatCryptoPrice
import com.example.ui.components.formatUsd
import com.example.ui.theme.AmberRisk
import com.example.ui.theme.CrimsonLoss
import com.example.ui.theme.CyanTelemetry
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.MonoNumericStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class LogFilter(val label: String) {
    ALL("ALL"),
    EXECUTED("EXECUTED"),
    VETOED("VETOED"),
    HALTED("HALTED")
}

@Composable
fun AuditLogScreen(
    tradeLogs: List<TradeLog>,
    modifier: Modifier = Modifier
) {
    var activeFilter by remember { mutableStateOf(LogFilter.ALL) }

    val filtered = remember(tradeLogs, activeFilter) {
        when (activeFilter) {
            LogFilter.ALL -> tradeLogs
            LogFilter.EXECUTED -> tradeLogs.filter { it.outcomeEnum.isTradeExecuted }
            LogFilter.VETOED -> tradeLogs.filter {
                it.outcomeEnum == TradeOutcome.REJECTED_BY_SKEPTIC ||
                    it.outcomeEnum == TradeOutcome.REJECTED_BY_RISK ||
                    it.outcomeEnum == TradeOutcome.BLOCKED_READ_ONLY ||
                    it.outcomeEnum == TradeOutcome.NO_TRADE_NO_EVIDENCE ||
                    it.outcomeEnum == TradeOutcome.NO_TRADE_NOISE
            }
            LogFilter.HALTED -> tradeLogs.filter { it.outcomeEnum == TradeOutcome.HALTED_TOOL_FAILURE }
        }
    }

    val executedCount = tradeLogs.count { it.outcomeEnum.isTradeExecuted }
    val blockedCount = tradeLogs.count { !it.outcomeEnum.isTradeExecuted && it.outcomeEnum != TradeOutcome.HALTED_TOOL_FAILURE }
    val totalRealized = tradeLogs.sumOf { it.realizedPnlUsd ?: 0.0 }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Immutability Banner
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
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = EmeraldPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "LOGGER • IMMUTABLE AUDIT LEDGER",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        text = "Every SCOUT, ANALYST, SKEPTIC, RISK, and EXECUTOR record is permanently locked in Firestore. Losing trades cannot be deleted from history.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatChip("RUNS: ${tradeLogs.size}", CyanTelemetry, Modifier.weight(1f))
                        StatChip("FILLED: $executedCount", EmeraldPrimary, Modifier.weight(1f))
                        StatChip("BLOCKED: $blockedCount", AmberRisk, Modifier.weight(1f))
                        StatChip(
                            "PNL: ${formatUsd(totalRealized, showSign = true)}",
                            if (totalRealized >= 0) EmeraldPrimary else CrimsonLoss,
                            Modifier.weight(1.3f)
                        )
                    }
                }
            }
        }

        // Filter Chips
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LogFilter.entries.forEach { filter ->
                    val selected = filter == activeFilter
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .border(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                RoundedCornerShape(10.dp)
                            )
                            .clickable { activeFilter = filter }
                            .testTag("log_filter_${filter.name}")
                    ) {
                        Text(
                            text = filter.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
                ) {
                    Column(modifier = Modifier.padding(20.dp)) {
                        Text(
                            text = "No Audit Records Yet",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Run the Six-Agent Desk to record live market evidence, skeptic vetoes, risk sizing, and fills.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(filtered, key = { it.id }) { log ->
                AuditLogItemCard(log = log)
            }
        }
    }
}

@Composable
private fun StatChip(text: String, color: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = color.copy(alpha = 0.12f),
        modifier = modifier
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            maxLines = 1
        )
    }
}

@Composable
private fun AuditLogItemCard(log: TradeLog) {
    var expanded by remember { mutableStateOf(false) }
    val outcome = log.outcomeEnum
    val badgeColor = when {
        outcome.isTradeExecuted -> EmeraldPrimary
        outcome == TradeOutcome.HALTED_TOOL_FAILURE -> CrimsonLoss
        else -> AmberRisk
    }
    val dateStr = remember(log.createdAt) {
        val date = log.createdAt?.toDate() ?: Date()
        SimpleDateFormat("MMM dd, HH:mm:ss", Locale.US).format(date)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            .clickable { expanded = !expanded }
            .testTag("audit_log_card_${log.id}")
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
                    Text(
                        text = log.symbol,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = badgeColor.copy(alpha = 0.15f)
                    ) {
                        Text(
                            text = outcome.label.uppercase(Locale.US),
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeColor,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }

                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse audit log" else "Expand audit log",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "$dateStr • ${log.executionMode}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (log.realizedPnlUsd != null) {
                    val pnl = log.realizedPnlUsd
                    Text(
                        text = "Realized ${formatUsd(pnl, showSign = true)}",
                        style = MonoNumericStyle.copy(fontWeight = FontWeight.Bold),
                        color = if (pnl >= 0) EmeraldPrimary else CrimsonLoss
                    )
                } else if (log.approvedNotionalUsd > 0.0) {
                    Text(
                        text = "Size ${formatUsd(log.approvedNotionalUsd)}",
                        style = MonoNumericStyle,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            if (log.fillPrice != null && log.fillPrice > 0.0) {
                Text(
                    text = "Fill ${formatCryptoPrice(log.fillPrice)} • SL ${formatCryptoPrice(log.stopLoss ?: 0.0)} • TP ${formatCryptoPrice(log.takeProfit ?: 0.0)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = CyanTelemetry
                )
            }

            Text(
                text = "Invalidation: ${log.invalidationCondition}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            AnimatedVisibility(visible = expanded) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 6.dp)
                ) {
                    AuditSection("1. SCOUT", log.scoutSummary)
                    AuditSection("2. ANALYST", log.analystThesis)
                    AuditSection("3. SKEPTIC", log.skepticVerdict)
                    AuditSection("4. RISK", log.riskDecision)
                    AuditSection("5. EXECUTOR", log.executorReport)
                    if (!log.binanceOrderId.isNullOrBlank()) {
                        AuditSection("BINANCE ORDER ID", log.binanceOrderId)
                    }
                }
            }
        }
    }
}

@Composable
private fun AuditSection(title: String, body: String) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = CyanTelemetry
            )
            Text(
                text = body.ifBlank { "—" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
