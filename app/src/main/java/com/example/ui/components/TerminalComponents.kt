package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.model.ExecutionMode
import com.example.model.KlineCandle
import com.example.model.OrderBookSnapshot
import com.example.ui.theme.AmberRisk
import com.example.ui.theme.CrimsonLoss
import com.example.ui.theme.CyanTelemetry
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.MonoNumericStyle
import java.util.Locale

fun formatUsd(value: Double, showSign: Boolean = false): String {
    val absStr = String.format(Locale.US, "%,.2f", kotlin.math.abs(value))
    return when {
        value < 0 -> "-$$absStr"
        showSign && value > 0 -> "+$$absStr"
        else -> "$$absStr"
    }
}

fun formatCryptoPrice(value: Double): String = when {
    value >= 1000.0 -> String.format(Locale.US, "%,.2f", value)
    value >= 1.0 -> String.format(Locale.US, "%.4f", value)
    value > 0.0 -> String.format(Locale.US, "%.6f", value)
    else -> "0.00"
}

fun formatPct(value: Double): String {
    val sign = if (value > 0) "+" else ""
    return "$sign${String.format(Locale.US, "%.2f", value)}%"
}

fun formatCompactUsd(value: Double): String = when {
    value >= 1_000_000_000.0 -> String.format(Locale.US, "$%.2fB", value / 1_000_000_000.0)
    value >= 1_000_000.0 -> String.format(Locale.US, "$%.1fM", value / 1_000_000.0)
    value >= 1_000.0 -> String.format(Locale.US, "$%.1fK", value / 1_000.0)
    else -> String.format(Locale.US, "$%.0f", value)
}

@Composable
fun ModeStatusPill(
    mode: ExecutionMode,
    isStreamLive: Boolean,
    modifier: Modifier = Modifier
) {
    val accent = when (mode) {
        ExecutionMode.PAPER -> CyanTelemetry
        ExecutionMode.BINANCE_TESTNET -> AmberRisk
        ExecutionMode.BINANCE_LIVE -> EmeraldPrimary
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = accent.copy(alpha = 0.14f),
        modifier = modifier.border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (isStreamLive) EmeraldPrimary else AmberRisk)
            )
            Text(
                text = "${mode.displayLabel.uppercase(Locale.US)} • ${if (isStreamLive) "WS LIVE" else "REST SYNC"}",
                style = MaterialTheme.typography.labelSmall,
                color = accent
            )
        }
    }
}

@Composable
fun CandlestickChartCard(
    symbol: String,
    interval: String,
    klines: List<KlineCandle>,
    orderBook: OrderBookSnapshot?,
    isLoading: Boolean,
    error: String?,
    onIntervalChange: (String) -> Unit,
    onAnalyzeSymbol: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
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
                Column {
                    Text(
                        text = "$symbol • BINANCE CHART",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (orderBook != null) {
                        Text(
                            text = "Spread ${String.format(Locale.US, "%.2f", orderBook.spreadBps)} bps • Bid Depth ${formatCompactUsd(orderBook.bidDepthUsd)} / Ask ${formatCompactUsd(orderBook.askDepthUsd)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("15m", "1h", "4h").forEach { iv ->
                        val selected = iv == interval
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onIntervalChange(iv) }
                                .testTag("chart_interval_$iv")
                        ) {
                            Text(
                                text = iv,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(170.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.background)
                    .padding(10.dp),
                contentAlignment = Alignment.Center
            ) {
                when {
                    isLoading && klines.isEmpty() -> {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                    }
                    error != null && klines.isEmpty() -> {
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = CrimsonLoss
                        )
                    }
                    klines.isNotEmpty() -> {
                        val gridColor = MaterialTheme.colorScheme.outlineVariant
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val minLow = klines.minOf { it.low }
                            val maxHigh = klines.maxOf { it.high }
                            val priceRange = (maxHigh - minLow).coerceAtLeast(1e-8)
                            val maxVol = klines.maxOf { it.volume }.coerceAtLeast(1e-8)

                            val chartHeight = size.height * 0.78f
                            val volTop = size.height * 0.82f
                            val volHeight = size.height * 0.18f

                            // Subtle horizontal grid lines
                            for (i in 0..3) {
                                val y = (chartHeight / 3f) * i
                                drawLine(
                                    color = gridColor,
                                    start = Offset(0f, y),
                                    end = Offset(size.width, y),
                                    strokeWidth = 1f
                                )
                            }

                            val stepX = size.width / klines.size.coerceAtLeast(1)
                            val bodyWidth = (stepX * 0.62f).coerceAtLeast(2f)

                            klines.forEachIndexed { index, c ->
                                val centerX = index * stepX + stepX / 2f
                                val bullish = c.close >= c.open
                                val color = if (bullish) EmeraldPrimary else CrimsonLoss

                                fun priceToY(p: Double): Float {
                                    val ratio = ((p - minLow) / priceRange).toFloat()
                                    return chartHeight - (ratio * chartHeight)
                                }

                                val highY = priceToY(c.high)
                                val lowY = priceToY(c.low)
                                val openY = priceToY(c.open)
                                val closeY = priceToY(c.close)

                                drawLine(
                                    color = color,
                                    start = Offset(centerX, highY),
                                    end = Offset(centerX, lowY),
                                    strokeWidth = 2f
                                )

                                val rectTop = minOf(openY, closeY)
                                val rectHeight = kotlin.math.abs(closeY - openY).coerceAtLeast(2f)
                                drawRect(
                                    color = color,
                                    topLeft = Offset(centerX - bodyWidth / 2f, rectTop),
                                    size = Size(bodyWidth, rectHeight)
                                )

                                // Volume bar
                                val vRatio = (c.volume / maxVol).toFloat().coerceIn(0f, 1f)
                                val vBarH = (vRatio * volHeight).coerceAtLeast(2f)
                                drawRect(
                                    color = color.copy(alpha = 0.35f),
                                    topLeft = Offset(centerX - bodyWidth / 2f, volTop + (volHeight - vBarH)),
                                    size = Size(bodyWidth, vBarH)
                                )
                            }
                        }
                    }
                }
            }

            if (orderBook != null) {
                // Bid/Ask Imbalance bar
                val bidPct = (orderBook.imbalanceRatio * 100).toInt().coerceIn(5, 95)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "BID DEPTH $bidPct%",
                            style = MaterialTheme.typography.labelSmall,
                            color = EmeraldPrimary
                        )
                        Text(
                            text = "ASK DEPTH ${100 - bidPct}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = CrimsonLoss
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(999.dp))
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(bidPct.toFloat())
                                .height(6.dp)
                                .background(EmeraldPrimary)
                        )
                        Box(
                            modifier = Modifier
                                .weight((100 - bidPct).toFloat())
                                .height(6.dp)
                                .background(CrimsonLoss)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val lastClose = klines.lastOrNull()?.close ?: orderBook?.bestAsk ?: 0.0
                Text(
                    text = "Mark: $${formatCryptoPrice(lastClose)}",
                    style = MonoNumericStyle,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onAnalyzeSymbol(symbol) }
                        .testTag("analyze_symbol_button")
                ) {
                    Text(
                        text = "SEND TO 6-AGENT DESK",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                    )
                }
            }
        }
    }
}
