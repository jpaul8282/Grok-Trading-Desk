package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.DeskConfig
import com.example.model.ExecutionMode
import com.example.model.LiveTicker
import com.example.model.PortfolioSummary
import com.example.model.TradePosition
import com.example.ui.components.CandlestickChartCard
import com.example.ui.components.ModeStatusPill
import com.example.ui.components.formatCompactUsd
import com.example.ui.components.formatCryptoPrice
import com.example.ui.components.formatPct
import com.example.ui.components.formatUsd
import com.example.ui.theme.AmberRisk
import com.example.ui.theme.CrimsonLoss
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.MonoNumericStyle
import com.example.ui.viewmodel.MarketDetailState
import java.util.Locale

@Composable
fun PortfolioScreen(
    config: DeskConfig,
    portfolio: PortfolioSummary,
    openPositions: List<TradePosition>,
    tickers: Map<String, LiveTicker>,
    marketDetail: MarketDetailState,
    onSelectSymbol: (String) -> Unit,
    onIntervalChange: (String) -> Unit,
    onRunDeskOnSymbol: (String) -> Unit,
    onClosePosition: (TradePosition) -> Unit,
    onRefreshBinance: () -> Unit,
    modifier: Modifier = Modifier
) {
    val watchedList = config.watchedPairs.map { symbol ->
        tickers[symbol] ?: LiveTicker(
            symbol = symbol,
            lastPrice = 0.0,
            priceChangePercent = 0.0,
            highPrice = 0.0,
            lowPrice = 0.0,
            baseVolume = 0.0,
            quoteVolume = 0.0,
            bidPrice = 0.0,
            askPrice = 0.0
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Portfolio Equity Hero Card
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.surfaceVariant,
                                MaterialTheme.colorScheme.surface
                            )
                        )
                    )
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(20.dp))
                    .padding(18.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ModeStatusPill(
                            mode = config.modeEnum,
                            isStreamLive = portfolio.isLiveStreamConnected
                        )
                        if (config.modeEnum != ExecutionMode.PAPER) {
                            IconButton(
                                onClick = onRefreshBinance,
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Refresh Binance balances",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    Column {
                        Text(
                            text = "TOTAL PORTFOLIO EQUITY",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = formatUsd(portfolio.totalEquityUsd),
                            style = MonoNumericStyle.copy(
                                fontSize = 32.sp,
                                lineHeight = 38.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        MetricTile(
                            label = "AVAILABLE CASH",
                            value = formatUsd(portfolio.availableCashUsd),
                            valueColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "UNREALIZED PNL",
                            value = formatUsd(portfolio.unrealizedPnlUsd, showSign = true),
                            valueColor = if (portfolio.unrealizedPnlUsd >= 0) EmeraldPrimary else CrimsonLoss,
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "REALIZED PNL",
                            value = formatUsd(portfolio.realizedPnlUsd, showSign = true),
                            valueColor = if (portfolio.realizedPnlUsd >= 0) EmeraldPrimary else CrimsonLoss,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // Daily Loss Limit Meter
                    val dailyLossUsed = (-portfolio.dailyRealizedPnlUsd).coerceAtLeast(0.0)
                    val lossRatio = (dailyLossUsed / config.dailyLossLimitUsd.coerceAtLeast(1.0))
                        .toFloat()
                        .coerceIn(0f, 1f)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "DAILY LOSS GUARDRAIL (${openPositions.size}/${config.maxOpenPositions} OPEN)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "${formatUsd(dailyLossUsed)} / ${formatUsd(config.dailyLossLimitUsd)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (lossRatio > 0.75f) CrimsonLoss else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        LinearProgressIndicator(
                            progress = { lossRatio },
                            color = if (lossRatio > 0.75f) CrimsonLoss else EmeraldPrimary,
                            trackColor = MaterialTheme.colorScheme.background,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(999.dp))
                        )
                    }
                }
            }
        }

        // 2. Live Binance Asset Balances (when Binance API connected)
        if (portfolio.binanceBalances.isNotEmpty()) {
            item {
                Text(
                    text = "BINANCE ACCOUNT BALANCES",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            items(portfolio.binanceBalances.take(6), key = { "bal_${it.asset}" }) { bal ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(bal.asset, style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Free ${formatCryptoPrice(bal.free)} • Locked ${formatCryptoPrice(bal.locked)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = formatUsd(bal.usdValue),
                            style = MonoNumericStyle,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }

        // 3. Active Open Positions
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "OPEN POSITIONS (${openPositions.size})",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Auto SL/TP Monitor Active",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (openPositions.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Flat — No Open Positions",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Run the 6-Agent Desk to scan Binance order books and only enter setups that survive Skeptic & Risk.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(openPositions, key = { it.id }) { pos ->
                val markPrice = tickers[pos.symbol]?.lastPrice?.takeIf { it > 0.0 } ?: pos.entryPrice
                val currentValue = pos.quantity * markPrice
                val pnl = currentValue - pos.notionalUsd
                val pnlPct = if (pos.notionalUsd > 0) (pnl / pos.notionalUsd) * 100.0 else 0.0
                val pnlColor = if (pnl >= 0) EmeraldPrimary else CrimsonLoss

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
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
                                Text(pos.symbol, style = MaterialTheme.typography.titleLarge)
                                Surface(
                                    color = EmeraldPrimary.copy(alpha = 0.16f),
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text(
                                        text = pos.side,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = EmeraldPrimary,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = formatUsd(pnl, showSign = true),
                                    style = MonoNumericStyle.copy(fontWeight = FontWeight.Bold),
                                    color = pnlColor
                                )
                                Text(
                                    text = formatPct(pnlPct),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = pnlColor
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Qty ${String.format(Locale.US, "%.5f", pos.quantity)} • Entry ${formatCryptoPrice(pos.entryPrice)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Mark ${formatCryptoPrice(markPrice)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "SL ${formatCryptoPrice(pos.stopLoss)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = CrimsonLoss
                            )
                            Text(
                                text = "TP ${formatCryptoPrice(pos.takeProfit)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = EmeraldPrimary
                            )
                        }

                        Text(
                            text = "Invalidation: ${pos.invalidationCondition}",
                            style = MaterialTheme.typography.bodySmall,
                            color = AmberRisk,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )

                        OutlinedButton(
                            onClick = { onClosePosition(pos) },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = CrimsonLoss),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(42.dp)
                                .testTag("close_position_${pos.symbol}")
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Close Position at Market", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }

        // 4. Interactive Binance Candlestick Chart & Depth
        item {
            CandlestickChartCard(
                symbol = marketDetail.symbol,
                interval = marketDetail.interval,
                klines = marketDetail.klines,
                orderBook = marketDetail.orderBook,
                isLoading = marketDetail.isLoading,
                error = marketDetail.error,
                onIntervalChange = onIntervalChange,
                onAnalyzeSymbol = onRunDeskOnSymbol
            )
        }

        // 5. Live Binance Market Watchlist
        item {
            Text(
                text = "BINANCE LIVE MARKET WATCHLIST",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }

        items(watchedList, key = { it.symbol }) { ticker ->
            val isSelected = ticker.symbol == marketDetail.symbol
            val up = ticker.priceChangePercent >= 0.0
            val changeColor = if (up) EmeraldPrimary else CrimsonLoss

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (isSelected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .border(
                        1.dp,
                        if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        RoundedCornerShape(14.dp)
                    )
                    .clickable { onSelectSymbol(ticker.symbol) }
                    .testTag("ticker_row_${ticker.symbol}")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = ticker.symbol,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (ticker.quoteVolume > 0.0) {
                                "Vol ${formatCompactUsd(ticker.quoteVolume)} • Spread ${String.format(Locale.US, "%.1f", ticker.spreadBps)} bps"
                            } else {
                                "Syncing live Binance feed..."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = if (ticker.lastPrice > 0.0) "$${formatCryptoPrice(ticker.lastPrice)}" else "--",
                                style = MonoNumericStyle.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = if (up) Icons.AutoMirrored.Filled.TrendingUp else Icons.AutoMirrored.Filled.TrendingDown,
                                    contentDescription = null,
                                    tint = changeColor,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = formatPct(ticker.priceChangePercent),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = changeColor
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricTile(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.65f),
        modifier = modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                style = MonoNumericStyle.copy(fontWeight = FontWeight.Bold, fontSize = 13.sp),
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
