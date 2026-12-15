package com.example.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties

enum class ExecutionMode(val wireValue: String, val displayLabel: String) {
    PAPER("PAPER", "Paper Sandbox"),
    BINANCE_TESTNET("BINANCE_TESTNET", "Binance Testnet"),
    BINANCE_LIVE("BINANCE_LIVE", "Binance Live");

    companion object {
        fun fromWire(raw: String?): ExecutionMode =
            entries.firstOrNull { it.wireValue == raw } ?: PAPER
    }
}

enum class TradeOutcome(val wireValue: String, val label: String, val isTradeExecuted: Boolean) {
    EXECUTED_PAPER("EXECUTED_PAPER", "Executed (Paper)", true),
    EXECUTED_BINANCE("EXECUTED_BINANCE", "Executed (Binance)", true),
    REJECTED_BY_SKEPTIC("REJECTED_BY_SKEPTIC", "Killed by Skeptic", false),
    REJECTED_BY_RISK("REJECTED_BY_RISK", "Rejected by Risk", false),
    BLOCKED_READ_ONLY("BLOCKED_READ_ONLY", "Blocked (Read-Only)", false),
    NO_TRADE_NO_EVIDENCE("NO_TRADE_NO_EVIDENCE", "No Evidence", false),
    NO_TRADE_NOISE("NO_TRADE_NOISE", "Noise Filtered", false),
    HALTED_TOOL_FAILURE("HALTED_TOOL_FAILURE", "Halted (Tool Error)", false);

    companion object {
        fun fromWire(raw: String?): TradeOutcome =
            entries.firstOrNull { it.wireValue == raw } ?: NO_TRADE_NO_EVIDENCE
    }
}

const val DEFAULT_DESK_DIRECTIVE =
    "Six-Agent Separation of Powers: SCOUT discovers unusual volume, spread shifts, and momentum setups without approval power. ANALYST validates against live OHLCV & order book depth and defines an exact invalidation condition. SKEPTIC hunts stale signals, thin liquidity, and conflicting candles to kill weak trades. RISK enforces strict position size caps and daily loss limits (can only reduce or reject). EXECUTOR places only the locked approved order. LOGGER permanently records every decision and outcome."

val DEFAULT_WATCHED_PAIRS = listOf(
    "BTCUSDT",
    "ETHUSDT",
    "SOLUSDT",
    "BNBUSDT",
    "XRPUSDT",
    "AVAXUSDT",
    "LINKUSDT",
    "SUIUSDT"
)

@Keep
@IgnoreExtraProperties
data class DeskConfig(
    @DocumentId val id: String = "deskConfig",
    val userId: String = "",
    val executionMode: String = ExecutionMode.PAPER.wireValue,
    val paperCashUsdt: Double = 10_000.0,
    val maxPositionPct: Double = 20.0,
    val maxRiskPerTradePct: Double = 2.0,
    val dailyLossLimitUsd: Double = 500.0,
    val maxOpenPositions: Int = 4,
    val watchedPairs: List<String> = DEFAULT_WATCHED_PAIRS,
    val deskDirective: String = DEFAULT_DESK_DIRECTIVE,
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
) {
    val modeEnum: ExecutionMode
        get() = ExecutionMode.fromWire(executionMode)

    fun toCreateMap(uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "executionMode" to executionMode,
        "paperCashUsdt" to paperCashUsdt,
        "maxPositionPct" to maxPositionPct,
        "maxRiskPerTradePct" to maxRiskPerTradePct,
        "dailyLossLimitUsd" to dailyLossLimitUsd,
        "maxOpenPositions" to maxOpenPositions,
        "watchedPairs" to watchedPairs.take(15).ifEmpty { DEFAULT_WATCHED_PAIRS },
        "deskDirective" to deskDirective.take(4000).ifBlank { DEFAULT_DESK_DIRECTIVE },
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp()
    )
}

@Keep
@IgnoreExtraProperties
data class TradePosition(
    @DocumentId val id: String = "",
    val userId: String = "",
    val symbol: String = "",
    val side: String = "LONG",
    val quantity: Double = 0.0,
    val entryPrice: Double = 0.0,
    val notionalUsd: Double = 0.0,
    val stopLoss: Double = 0.0,
    val takeProfit: Double = 0.0,
    val invalidationCondition: String = "",
    val status: String = "OPEN",
    val exitPrice: Double? = null,
    val realizedPnlUsd: Double? = null,
    val tradeLogId: String = "",
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
) {
    fun toCreateMap(uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "symbol" to symbol,
        "side" to "LONG",
        "quantity" to quantity,
        "entryPrice" to entryPrice,
        "notionalUsd" to notionalUsd,
        "stopLoss" to stopLoss,
        "takeProfit" to takeProfit,
        "invalidationCondition" to invalidationCondition.take(500),
        "status" to "OPEN",
        "tradeLogId" to tradeLogId,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp()
    )
}

@Keep
@IgnoreExtraProperties
data class TradeLog(
    @DocumentId val id: String = "",
    val userId: String = "",
    val symbol: String = "",
    val outcome: String = TradeOutcome.NO_TRADE_NO_EVIDENCE.wireValue,
    val executionMode: String = ExecutionMode.PAPER.wireValue,
    val scoutSummary: String = "",
    val analystThesis: String = "",
    val invalidationCondition: String = "",
    val skepticVerdict: String = "",
    val riskDecision: String = "",
    val executorReport: String = "",
    val direction: String = "FLAT",
    val approvedNotionalUsd: Double = 0.0,
    val fillPrice: Double? = null,
    val fillQuantity: Double? = null,
    val stopLoss: Double? = null,
    val takeProfit: Double? = null,
    val binanceOrderId: String? = null,
    val status: String = "LOGGED_ONLY",
    val exitPrice: Double? = null,
    val realizedPnlUsd: Double? = null,
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
) {
    val outcomeEnum: TradeOutcome
        get() = TradeOutcome.fromWire(outcome)

    fun toCreateMap(uid: String): Map<String, Any> {
        val raw = mutableMapOf<String, Any?>(
            "userId" to uid,
            "symbol" to symbol.take(20).ifBlank { "MARKET" },
            "outcome" to outcome,
            "executionMode" to executionMode,
            "scoutSummary" to scoutSummary.take(1500),
            "analystThesis" to analystThesis.take(1500),
            "invalidationCondition" to invalidationCondition.take(500),
            "skepticVerdict" to skepticVerdict.take(1500),
            "riskDecision" to riskDecision.take(1500),
            "executorReport" to executorReport.take(1500),
            "direction" to if (direction == "LONG") "LONG" else "FLAT",
            "approvedNotionalUsd" to approvedNotionalUsd.coerceAtLeast(0.0),
            "fillPrice" to fillPrice?.takeIf { it > 0.0 },
            "fillQuantity" to fillQuantity?.takeIf { it > 0.0 },
            "stopLoss" to stopLoss?.takeIf { it > 0.0 },
            "takeProfit" to takeProfit?.takeIf { it > 0.0 },
            "binanceOrderId" to binanceOrderId?.take(100)?.takeIf { it.isNotBlank() },
            "status" to status,
            "exitPrice" to exitPrice?.takeIf { it > 0.0 },
            "realizedPnlUsd" to realizedPnlUsd,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        @Suppress("UNCHECKED_CAST")
        return raw.filterValues { it != null } as Map<String, Any>
    }
}

// Live Binance Market Data Models
data class LiveTicker(
    val symbol: String,
    val lastPrice: Double,
    val priceChangePercent: Double,
    val highPrice: Double,
    val lowPrice: Double,
    val baseVolume: Double,
    val quoteVolume: Double,
    val bidPrice: Double,
    val askPrice: Double,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val spreadBps: Double
        get() = if (bidPrice > 0.0 && askPrice > 0.0) {
            ((askPrice - bidPrice) / askPrice) * 10_000.0
        } else 0.0
}

data class KlineCandle(
    val openTimeMs: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
    val closeTimeMs: Long
)

data class OrderBookLevel(
    val price: Double,
    val quantity: Double
) {
    val notionalUsd: Double get() = price * quantity
}

data class OrderBookSnapshot(
    val symbol: String,
    val bestBid: Double,
    val bestAsk: Double,
    val spreadBps: Double,
    val bidDepthUsd: Double,
    val askDepthUsd: Double,
    val imbalanceRatio: Double,
    val topBids: List<OrderBookLevel>,
    val topAsks: List<OrderBookLevel>
)

data class BinanceAssetBalance(
    val asset: String,
    val free: Double,
    val locked: Double,
    val usdValue: Double
) {
    val total: Double get() = free + locked
}

data class PortfolioSummary(
    val totalEquityUsd: Double,
    val availableCashUsd: Double,
    val deployedCapitalUsd: Double,
    val unrealizedPnlUsd: Double,
    val realizedPnlUsd: Double,
    val dailyRealizedPnlUsd: Double,
    val openPositionCount: Int,
    val binanceBalances: List<BinanceAssetBalance> = emptyList(),
    val isLiveStreamConnected: Boolean = false
)

// Six-Agent Pipeline Models
enum class AgentRole(
    val title: String,
    val mandate: String,
    val restriction: String
) {
    SCOUT(
        title = "SCOUT",
        mandate = "Monitors unusual volume, liquidity shifts & momentum",
        restriction = "CANNOT approve, size, or execute"
    ),
    ANALYST(
        title = "ANALYST",
        mandate = "Validates signal against OHLCV/depth + writes invalidation",
        restriction = "CANNOT approve final trade or size"
    ),
    SKEPTIC(
        title = "SKEPTIC",
        mandate = "Hunts stale data, thin books & flaws to kill the trade",
        restriction = "Veto power only"
    ),
    RISK(
        title = "RISK",
        mandate = "Enforces position cap, stop-loss & daily loss guardrails",
        restriction = "Can REDUCE or REJECT — never enlarge"
    ),
    EXECUTOR(
        title = "EXECUTOR",
        mandate = "Executes exact approved spec on Binance or Paper Desk",
        restriction = "CANNOT change asset, size, stop, or exit"
    ),
    LOGGER(
        title = "LOGGER",
        mandate = "Records full evidence chain & fill into immutable ledger",
        restriction = "Losing trades CANNOT be deleted"
    )
}

enum class AgentStepStatus {
    PENDING,
    RUNNING,
    PASSED,
    VETOED,
    HALTED
}

data class AgentStepResult(
    val role: AgentRole,
    val status: AgentStepStatus,
    val headline: String,
    val detail: String,
    val durationMs: Long = 0L
)

data class PipelineRunState(
    val isRunning: Boolean = false,
    val targetSymbol: String = "AUTO",
    val activeRole: AgentRole? = null,
    val steps: List<AgentStepResult> = AgentRole.entries.map {
        AgentStepResult(
            role = it,
            status = AgentStepStatus.PENDING,
            headline = "Awaiting pipeline run",
            detail = it.mandate
        )
    },
    val finalOutcome: TradeOutcome? = null,
    val errorMessage: String? = null,
    val completedLogId: String? = null
)

// Structured AI Agent Outputs
data class ScoutOutput(
    val candidateSymbol: String,
    val direction: String,
    val signalType: String,
    val evidenceSummary: String,
    val confidenceScore: Int,
    val hasEnoughEvidence: Boolean
)

data class AnalystOutput(
    val isSupportedByData: Boolean,
    val thesis: String,
    val exactInvalidationCondition: String,
    val proposedEntryPrice: Double,
    val proposedStopPrice: Double,
    val proposedTargetPrice: Double,
    val supportingMetrics: List<String>
)

data class SkepticOutput(
    val verdict: String,
    val liquidityRiskScore: Int,
    val killReasons: List<String>,
    val conflictingSignals: List<String>,
    val missedRisksSummary: String
)

data class RiskOutput(
    val approved: Boolean,
    val approvedNotionalUsd: Double,
    val approvedStopLoss: Double,
    val approvedTakeProfit: Double,
    val riskRewardRatio: Double,
    val decisionSummary: String,
    val rejectionReason: String
)
