package com.example.ai

import android.util.Log
import com.example.core.BinanceCredentials
import com.example.data.BinanceRepository
import com.example.data.DeskFirestoreRepository
import com.example.data.SecurityPolicyBlockedException
import com.example.model.AgentRole
import com.example.model.AgentStepResult
import com.example.model.AgentStepStatus
import com.example.model.AnalystOutput
import com.example.model.DeskConfig
import com.example.model.ExecutionMode
import com.example.model.KlineCandle
import com.example.model.LiveTicker
import com.example.model.OrderBookSnapshot
import com.example.model.PortfolioSummary
import com.example.model.RiskOutput
import com.example.model.ScoutOutput
import com.example.model.SkepticOutput
import com.example.model.TradeLog
import com.example.model.TradeOutcome
import com.example.model.TradePosition
import com.example.security.BinancePermissionVerifier
import com.example.security.BinanceSecurityVerification
import com.example.security.TradeAuthorizationDecision
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToLong

private const val TAG = "SixAgentEngine"
private const val PRIMARY_MODEL = "gemini-4-hydrogen"
private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

private data class ApprovedOrderSpec(
    val symbol: String,
    val side: String,
    val notionalUsd: Double,
    val stopLoss: Double,
    val takeProfit: Double,
    val invalidationCondition: String
)

class SixAgentTradingEngine(
    private val binanceRepository: BinanceRepository,
    private val firestoreRepository: DeskFirestoreRepository
) {
    // --- Structured Schemas (Schema.obj per Firebase AI Logic SDK) ---
    private val scoutSchema = Schema.obj(
        properties = mapOf(
            "candidateSymbol" to Schema.string("Uppercase Binance symbol e.g. BTCUSDT"),
            "direction" to Schema.enumeration(listOf("LONG", "FLAT"), "LONG if actionable spot setup exists, else FLAT"),
            "signalType" to Schema.string("Short signal label e.g. VOLUME_SURGE, MOMENTUM_BREAKOUT, SPREAD_COMPRESSION, NONE"),
            "evidenceSummary" to Schema.string("Concise factual summary referencing exact ticker volume/price/spread numbers"),
            "confidenceScore" to Schema.integer("Confidence 0 to 100"),
            "hasEnoughEvidence" to Schema.boolean("True only if real market data supports investigating a setup")
        )
    )

    private val analystSchema = Schema.obj(
        properties = mapOf(
            "isSupportedByData" to Schema.boolean("True if OHLCV and orderbook depth confirm the Scout signal"),
            "thesis" to Schema.string("Analytical thesis grounded in candle structure and orderbook imbalance"),
            "exactInvalidationCondition" to Schema.string("Exact price/candle condition that proves the thesis wrong"),
            "proposedEntryPrice" to Schema.double("Current ask/reference entry price"),
            "proposedStopPrice" to Schema.double("Strict stop loss price below entry for LONG"),
            "proposedTargetPrice" to Schema.double("Take profit target price above entry for LONG"),
            "supportingMetrics" to Schema.array(Schema.string(), "2-4 factual data points from candles/depth")
        )
    )

    private val skepticSchema = Schema.obj(
        properties = mapOf(
            "verdict" to Schema.enumeration(listOf("KILL", "PASS_WITH_WARNINGS"), "KILL if thin liquidity, weak evidence, stale signal, or adverse wick/exhaustion"),
            "liquidityRiskScore" to Schema.integer("1 (deep) to 10 (dangerously thin)"),
            "killReasons" to Schema.array(Schema.string(), "Specific flaws or kill reasons; empty if passing"),
            "conflictingSignals" to Schema.array(Schema.string(), "Conflicting indicators or book imbalances"),
            "missedRisksSummary" to Schema.string("What the Analyst missed or understated")
        )
    )

    private val riskSchema = Schema.obj(
        properties = mapOf(
            "approved" to Schema.boolean("True only if trade passes position cap, stop-loss, R:R, and daily loss limit"),
            "approvedNotionalUsd" to Schema.double("Approved USD notional; MUST NOT exceed hardMaxNotionalUsd"),
            "approvedStopLoss" to Schema.double("Stop loss price; may be tightened but never widened"),
            "approvedTakeProfit" to Schema.double("Take profit price"),
            "riskRewardRatio" to Schema.double("Expected reward-to-risk ratio"),
            "decisionSummary" to Schema.string("Clear explanation of sizing and risk constraints applied"),
            "rejectionReason" to Schema.string("Reason if rejected, or empty string if approved")
        )
    )

    private fun structuredConfig(schema: Schema, level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = schema
        maxOutputTokens = 4096
        thinkingConfig = com.google.firebase.ai.type.thinkingConfig {
            thinkingLevel = level
        }
    }

    // Lazy models initialized on first inference
    private val scoutPrimary by lazy { Firebase.ai.generativeModel(PRIMARY_MODEL, generationConfig = structuredConfig(scoutSchema, ThinkingLevel.LOW)) }
    private val scoutFallback by lazy { Firebase.ai.generativeModel(FALLBACK_MODEL, generationConfig = structuredConfig(scoutSchema, ThinkingLevel.MINIMAL)) }

    private val analystPrimary by lazy { Firebase.ai.generativeModel(PRIMARY_MODEL, generationConfig = structuredConfig(analystSchema, ThinkingLevel.LOW)) }
    private val analystFallback by lazy { Firebase.ai.generativeModel(FALLBACK_MODEL, generationConfig = structuredConfig(analystSchema, ThinkingLevel.MINIMAL)) }

    private val skepticPrimary by lazy { Firebase.ai.generativeModel(PRIMARY_MODEL, generationConfig = structuredConfig(skepticSchema, ThinkingLevel.LOW)) }
    private val skepticFallback by lazy { Firebase.ai.generativeModel(FALLBACK_MODEL, generationConfig = structuredConfig(skepticSchema, ThinkingLevel.MINIMAL)) }

    private val riskPrimary by lazy { Firebase.ai.generativeModel(PRIMARY_MODEL, generationConfig = structuredConfig(riskSchema, ThinkingLevel.LOW)) }
    private val riskFallback by lazy { Firebase.ai.generativeModel(FALLBACK_MODEL, generationConfig = structuredConfig(riskSchema, ThinkingLevel.MINIMAL)) }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase(Locale.US)
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { it in message }
        }
        return false
    }

    private suspend fun runStructuredPrompt(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        prompt: String
    ): JSONObject {
        val rawJson = try {
            withTimeout(PRIMARY_TIMEOUT_MS) { streamToText(primary, prompt) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
            withTimeout(FALLBACK_TIMEOUT_MS) { streamToText(fallback, prompt) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Primary model hit transient error; falling back", e)
            withTimeout(FALLBACK_TIMEOUT_MS) { streamToText(fallback, prompt) }
        }
        check(rawJson.isNotBlank()) { "Gemini returned an empty JSON response." }
        return JSONObject(rawJson)
    }

    private suspend fun streamToText(model: GenerativeModel, prompt: String): String {
        val buffer = StringBuilder()
        model.generateContentStream(prompt).collect { chunk ->
            val delta = chunk.text
            if (!delta.isNullOrEmpty()) {
                buffer.append(delta)
            }
        }
        return buffer.toString()
    }

    /**
     * Executes the full 6-Agent Separation-of-Powers Pipeline:
     * SCOUT -> ANALYST -> SKEPTIC -> RISK -> EXECUTOR -> LOGGER
     */
    suspend fun runDeskPipeline(
        userId: String,
        targetSymbol: String?, // null or "AUTO" scans watchedPairs
        config: DeskConfig,
        portfolio: PortfolioSummary,
        openPositions: List<TradePosition>,
        binanceCredentials: BinanceCredentials,
        binanceVerification: BinanceSecurityVerification? = null,
        onStepUpdate: (AgentRole, AgentStepResult, AgentRole?) -> Unit
    ): Pair<TradeOutcome, String?> {
        val mode = config.modeEnum
        val scanSymbols = if (!targetSymbol.isNullOrBlank() && targetSymbol != "AUTO") {
            listOf(targetSymbol.uppercase(Locale.US))
        } else {
            config.watchedPairs.ifEmpty { listOf("BTCUSDT", "ETHUSDT", "SOLUSDT") }
        }

        // --- STAGE 1: SCOUT (Discovery Only) ---
        val scoutStart = System.currentTimeMillis()
        onStepUpdate(
            AgentRole.SCOUT,
            AgentStepResult(AgentRole.SCOUT, AgentStepStatus.RUNNING, "Scanning Binance 24h markets...", "Fetching live tickers for ${scanSymbols.joinToString(", ")}"),
            AgentRole.SCOUT
        )

        val tickers: List<LiveTicker> = try {
            binanceRepository.fetch24hTickers(scanSymbols, mode)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val errMsg = "Binance 24h ticker tool failed: ${e.message ?: "Network error"}"
            val scoutFail = AgentStepResult(AgentRole.SCOUT, AgentStepStatus.HALTED, "Broken tool: Market feed unavailable", errMsg, System.currentTimeMillis() - scoutStart)
            onStepUpdate(AgentRole.SCOUT, scoutFail, null)
            val logId = recordLogStrict(
                userId = userId,
                symbol = scanSymbols.firstOrNull() ?: "MARKET",
                outcome = TradeOutcome.HALTED_TOOL_FAILURE,
                mode = mode,
                scoutSummary = errMsg,
                analystThesis = "Not run (broken tool circuit breaker)",
                invalidationCondition = "N/A",
                skepticVerdict = "Not run",
                riskDecision = "Halted — broken tool stops run instead of retrying",
                executorReport = "No execution",
                direction = "FLAT",
                approvedNotionalUsd = 0.0,
                onStepUpdate = onStepUpdate
            )
            return TradeOutcome.HALTED_TOOL_FAILURE to logId
        }

        if (tickers.isEmpty()) {
            val scoutEmpty = AgentStepResult(AgentRole.SCOUT, AgentStepStatus.HALTED, "No market data returned", "Binance returned 0 tickers. Halting run.", System.currentTimeMillis() - scoutStart)
            onStepUpdate(AgentRole.SCOUT, scoutEmpty, null)
            val logId = recordLogStrict(
                userId = userId,
                symbol = scanSymbols.firstOrNull() ?: "MARKET",
                outcome = TradeOutcome.HALTED_TOOL_FAILURE,
                mode = mode,
                scoutSummary = "Binance returned empty ticker list",
                analystThesis = "Not run",
                invalidationCondition = "N/A",
                skepticVerdict = "Not run",
                riskDecision = "Halted",
                executorReport = "No execution",
                direction = "FLAT",
                approvedNotionalUsd = 0.0,
                onStepUpdate = onStepUpdate
            )
            return TradeOutcome.HALTED_TOOL_FAILURE to logId
        }

        val tickerTable = tickers.joinToString("\n") { t ->
            "${t.symbol}: last=${fmt(t.lastPrice)}, 24hChange=${String.format(Locale.US, "%.2f", t.priceChangePercent)}%, high=${fmt(t.highPrice)}, low=${fmt(t.lowPrice)}, quoteVolUSD=${String.format(Locale.US, "%.0f", t.quoteVolume)}, spreadBps=${String.format(Locale.US, "%.2f", t.spreadBps)}"
        }

        val scoutPrompt = """
            You are SCOUT on a 6-agent cryptocurrency spot trading desk.
            ROLE CONSTRAINT: You ONLY monitor unusual volume, liquidity shifts, spread compression, and price action to find at most ONE candidate symbol. You are STRICTLY FORBIDDEN from approving, sizing, or executing trades.
            If no pair has clear factual evidence, set direction="FLAT" and hasEnoughEvidence=false. No evidence means no trade.
            Desk Directive: ${config.deskDirective}
            Live Binance 24h Market Snapshot:
            $tickerTable
        """.trimIndent()

        val scoutOutput = try {
            val json = runStructuredPrompt(scoutPrimary, scoutFallback, scoutPrompt)
            ScoutOutput(
                candidateSymbol = json.getString("candidateSymbol").uppercase(Locale.US),
                direction = json.getString("direction").uppercase(Locale.US),
                signalType = json.getString("signalType"),
                evidenceSummary = json.getString("evidenceSummary"),
                confidenceScore = json.optInt("confidenceScore", 0),
                hasEnoughEvidence = json.optBoolean("hasEnoughEvidence", false)
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val errMsg = "SCOUT AI inference failed: ${e.message ?: "Unknown error"}"
            onStepUpdate(AgentRole.SCOUT, AgentStepResult(AgentRole.SCOUT, AgentStepStatus.HALTED, "SCOUT halted on AI error", errMsg, System.currentTimeMillis() - scoutStart), null)
            val logId = recordLogStrict(
                userId, scanSymbols.first(), TradeOutcome.HALTED_TOOL_FAILURE, mode,
                errMsg, "Not run", "N/A", "Not run", "Halted", "No execution", "FLAT", 0.0, onStepUpdate
            )
            return TradeOutcome.HALTED_TOOL_FAILURE to logId
        }

        val scoutElapsed = System.currentTimeMillis() - scoutStart
        if (!scoutOutput.hasEnoughEvidence || scoutOutput.direction == "FLAT" || tickers.none { it.symbol == scoutOutput.candidateSymbol }) {
            val res = AgentStepResult(
                AgentRole.SCOUT,
                AgentStepStatus.VETOED,
                "No actionable evidence (${scoutOutput.candidateSymbol})",
                scoutOutput.evidenceSummary,
                scoutElapsed
            )
            onStepUpdate(AgentRole.SCOUT, res, AgentRole.LOGGER)
            val logId = recordLogStrict(
                userId = userId,
                symbol = scoutOutput.candidateSymbol.ifBlank { scanSymbols.first() },
                outcome = TradeOutcome.NO_TRADE_NO_EVIDENCE,
                mode = mode,
                scoutSummary = "${scoutOutput.signalType}: ${scoutOutput.evidenceSummary}",
                analystThesis = "Skipped — Scout found insufficient evidence",
                invalidationCondition = "N/A",
                skepticVerdict = "Skipped",
                riskDecision = "No trade — no evidence rule enforced",
                executorReport = "No execution",
                direction = "FLAT",
                approvedNotionalUsd = 0.0,
                onStepUpdate = onStepUpdate
            )
            return TradeOutcome.NO_TRADE_NO_EVIDENCE to logId
        }

        val candidateTicker = tickers.first { it.symbol == scoutOutput.candidateSymbol }
        onStepUpdate(
            AgentRole.SCOUT,
            AgentStepResult(
                AgentRole.SCOUT,
                AgentStepStatus.PASSED,
                "Flagged ${candidateTicker.symbol} (${scoutOutput.signalType}, ${scoutOutput.confidenceScore}%)",
                scoutOutput.evidenceSummary,
                scoutElapsed
            ),
            AgentRole.ANALYST
        )

        // --- STAGE 2: ANALYST (Data Verification + Mandatory Invalidation Condition) ---
        val analystStart = System.currentTimeMillis()
        onStepUpdate(
            AgentRole.ANALYST,
            AgentStepResult(AgentRole.ANALYST, AgentStepStatus.RUNNING, "Auditing OHLCV & order book...", "Fetching 15m/1h Binance klines and depth for ${candidateTicker.symbol}"),
            AgentRole.ANALYST
        )

        val klines15m: List<KlineCandle>
        val klines1h: List<KlineCandle>
        val orderBook: OrderBookSnapshot
        try {
            klines15m = binanceRepository.fetchKlines(candidateTicker.symbol, "15m", 32, mode)
            klines1h = binanceRepository.fetchKlines(candidateTicker.symbol, "1h", 24, mode)
            orderBook = binanceRepository.fetchOrderBook(candidateTicker.symbol, 20, mode)
            check(klines15m.isNotEmpty() && klines1h.isNotEmpty() && orderBook.bestAsk > 0.0) {
                "Incomplete market depth or klines returned by Binance."
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val errMsg = "Binance klines/depth tool error: ${e.message ?: "Failed"}"
            onStepUpdate(AgentRole.ANALYST, AgentStepResult(AgentRole.ANALYST, AgentStepStatus.HALTED, "Broken tool: Depth/Klines failed", errMsg, System.currentTimeMillis() - analystStart), null)
            val logId = recordLogStrict(
                userId, candidateTicker.symbol, TradeOutcome.HALTED_TOOL_FAILURE, mode,
                scoutOutput.evidenceSummary, errMsg, "N/A", "Not run", "Halted", "No execution", "FLAT", 0.0, onStepUpdate
            )
            return TradeOutcome.HALTED_TOOL_FAILURE to logId
        }

        val candleSummary15m = summarizeCandles("15m", klines15m)
        val candleSummary1h = summarizeCandles("1h", klines1h)
        val bookSummary = "bestBid=${fmt(orderBook.bestBid)}, bestAsk=${fmt(orderBook.bestAsk)}, spreadBps=${String.format(Locale.US, "%.2f", orderBook.spreadBps)}, top20BidDepthUSD=${String.format(Locale.US, "%.0f", orderBook.bidDepthUsd)}, top20AskDepthUSD=${String.format(Locale.US, "%.0f", orderBook.askDepthUsd)}, bidImbalance=${String.format(Locale.US, "%.1f", orderBook.imbalanceRatio * 100)}%"

        val analystPrompt = """
            You are ANALYST on a 6-agent cryptocurrency spot trading desk.
            ROLE CONSTRAINT: Check whether SCOUT's signal for ${candidateTicker.symbol} is genuinely supported by current market data or is only noise.
            You MUST write the exact invalidation condition that proves the thesis wrong. You CANNOT approve or size the final position.
            For LONG spot setups: proposedStopPrice MUST be strictly < proposedEntryPrice, and proposedTargetPrice MUST be strictly > proposedEntryPrice.
            SCOUT Signal: ${scoutOutput.signalType} — ${scoutOutput.evidenceSummary}
            24h Ticker: price=${fmt(candidateTicker.lastPrice)}, change=${String.format(Locale.US, "%.2f", candidateTicker.priceChangePercent)}%, high=${fmt(candidateTicker.highPrice)}, low=${fmt(candidateTicker.lowPrice)}, quoteVolUSD=${String.format(Locale.US, "%.0f", candidateTicker.quoteVolume)}
            $candleSummary15m
            $candleSummary1h
            Order Book: $bookSummary
            Desk Directive: ${config.deskDirective}
        """.trimIndent()

        val analystOutput = try {
            val json = runStructuredPrompt(analystPrimary, analystFallback, analystPrompt)
            val metricsArr = json.optJSONArray("supportingMetrics")
            val metrics = if (metricsArr != null) (0 until metricsArr.length()).map { metricsArr.getString(it) } else emptyList()
            AnalystOutput(
                isSupportedByData = json.optBoolean("isSupportedByData", false),
                thesis = json.getString("thesis"),
                exactInvalidationCondition = json.getString("exactInvalidationCondition"),
                proposedEntryPrice = json.optDouble("proposedEntryPrice", orderBook.bestAsk),
                proposedStopPrice = json.optDouble("proposedStopPrice", 0.0),
                proposedTargetPrice = json.optDouble("proposedTargetPrice", 0.0),
                supportingMetrics = metrics
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val errMsg = "ANALYST AI failed: ${e.message ?: "Error"}"
            onStepUpdate(AgentRole.ANALYST, AgentStepResult(AgentRole.ANALYST, AgentStepStatus.HALTED, "ANALYST halted on error", errMsg, System.currentTimeMillis() - analystStart), null)
            val logId = recordLogStrict(
                userId, candidateTicker.symbol, TradeOutcome.HALTED_TOOL_FAILURE, mode,
                scoutOutput.evidenceSummary, errMsg, "N/A", "Not run", "Halted", "No execution", "FLAT", 0.0, onStepUpdate
            )
            return TradeOutcome.HALTED_TOOL_FAILURE to logId
        }

        val analystElapsed = System.currentTimeMillis() - analystStart
        val invalidLevels = analystOutput.proposedEntryPrice <= 0.0 ||
            analystOutput.proposedStopPrice <= 0.0 ||
            analystOutput.proposedStopPrice >= analystOutput.proposedEntryPrice ||
            analystOutput.proposedTargetPrice <= analystOutput.proposedEntryPrice
        if (!analystOutput.isSupportedByData || analystOutput.exactInvalidationCondition.isBlank() || invalidLevels) {
            val reason = if (analystOutput.exactInvalidationCondition.isBlank()) {
                "Missing mandatory invalidation condition."
            } else if (invalidLevels) {
                "Invalid stop/target levels relative to entry."
            } else {
                "Signal rejected as market noise."
            }
            onStepUpdate(
                AgentRole.ANALYST,
                AgentStepResult(AgentRole.ANALYST, AgentStepStatus.VETOED, "Rejected as noise", "${analystOutput.thesis} ($reason)", analystElapsed),
                AgentRole.LOGGER
            )
            val logId = recordLogStrict(
                userId, candidateTicker.symbol, TradeOutcome.NO_TRADE_NOISE, mode,
                scoutOutput.evidenceSummary,
                "${analystOutput.thesis} | $reason",
                analystOutput.exactInvalidationCondition.ifBlank { "Missing invalidation" },
                "Skipped", "No trade — signal not supported by data", "No execution", "FLAT", 0.0, onStepUpdate
            )
            return TradeOutcome.NO_TRADE_NOISE to logId
        }

        onStepUpdate(
            AgentRole.ANALYST,
            AgentStepResult(
                AgentRole.ANALYST,
                AgentStepStatus.PASSED,
                "Thesis verified • Invalidation locked",
                "${analystOutput.thesis}\nInvalidation: ${analystOutput.exactInvalidationCondition}",
                analystElapsed
            ),
            AgentRole.SKEPTIC
        )

        // --- STAGE 3: SKEPTIC (Paid to Kill the Trade) ---
        val skepticStart = System.currentTimeMillis()
        onStepUpdate(
            AgentRole.SKEPTIC,
            AgentStepResult(AgentRole.SKEPTIC, AgentStepStatus.RUNNING, "Attacking thesis & liquidity...", "Searching for stale signals, thin order book, or conflicting candles"),
            AgentRole.SKEPTIC
        )

        val skepticPrompt = """
            You are SKEPTIC on a 6-agent cryptocurrency trading desk. You are PAID TO KILL THE TRADE.
            Search aggressively for stale signals, weak evidence, thin liquidity (low bid/ask depth or wide spreadBps), conflicting 15m vs 1h trend, overextended wicks, or anything ANALYST missed.
            If conflicting data or thin liquidity exists, output verdict="KILL". Conflicting data means no trade.
            Candidate: ${candidateTicker.symbol}
            SCOUT: ${scoutOutput.signalType} — ${scoutOutput.evidenceSummary}
            ANALYST Thesis: ${analystOutput.thesis}
            ANALYST Levels: entry=${fmt(analystOutput.proposedEntryPrice)}, stop=${fmt(analystOutput.proposedStopPrice)}, target=${fmt(analystOutput.proposedTargetPrice)}
            ANALYST Invalidation: ${analystOutput.exactInvalidationCondition}
            $candleSummary15m
            $candleSummary1h
            Order Book: $bookSummary
        """.trimIndent()

        val skepticOutput = try {
            val json = runStructuredPrompt(skepticPrimary, skepticFallback, skepticPrompt)
            val killsArr = json.optJSONArray("killReasons")
            val kills = if (killsArr != null) (0 until killsArr.length()).map { killsArr.getString(it) } else emptyList()
            val conflictsArr = json.optJSONArray("conflictingSignals")
            val conflicts = if (conflictsArr != null) (0 until conflictsArr.length()).map { conflictsArr.getString(it) } else emptyList()
            SkepticOutput(
                verdict = json.getString("verdict").uppercase(Locale.US),
                liquidityRiskScore = json.optInt("liquidityRiskScore", 5),
                killReasons = kills,
                conflictingSignals = conflicts,
                missedRisksSummary = json.getString("missedRisksSummary")
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val errMsg = "SKEPTIC AI failed: ${e.message ?: "Error"}"
            onStepUpdate(AgentRole.SKEPTIC, AgentStepResult(AgentRole.SKEPTIC, AgentStepStatus.HALTED, "SKEPTIC halted on error", errMsg, System.currentTimeMillis() - skepticStart), null)
            val logId = recordLogStrict(
                userId, candidateTicker.symbol, TradeOutcome.HALTED_TOOL_FAILURE, mode,
                scoutOutput.evidenceSummary, analystOutput.thesis, analystOutput.exactInvalidationCondition,
                errMsg, "Halted", "No execution", "FLAT", 0.0, onStepUpdate
            )
            return TradeOutcome.HALTED_TOOL_FAILURE to logId
        }

        val skepticElapsed = System.currentTimeMillis() - skepticStart
        val skepticText = "${skepticOutput.verdict} (LiqRisk ${skepticOutput.liquidityRiskScore}/10): ${skepticOutput.missedRisksSummary}" +
            if (skepticOutput.killReasons.isNotEmpty()) " | Kills: ${skepticOutput.killReasons.joinToString("; ")}" else ""

        if (skepticOutput.verdict == "KILL") {
            onStepUpdate(
                AgentRole.SKEPTIC,
                AgentStepResult(AgentRole.SKEPTIC, AgentStepStatus.VETOED, "KILLED by Skeptic", skepticText, skepticElapsed),
                AgentRole.LOGGER
            )
            val logId = recordLogStrict(
                userId, candidateTicker.symbol, TradeOutcome.REJECTED_BY_SKEPTIC, mode,
                scoutOutput.evidenceSummary, analystOutput.thesis, analystOutput.exactInvalidationCondition,
                skepticText, "Blocked — Skeptic vetoed trade", "No execution", "FLAT", 0.0, onStepUpdate
            )
            return TradeOutcome.REJECTED_BY_SKEPTIC to logId
        }

        onStepUpdate(
            AgentRole.SKEPTIC,
            AgentStepResult(AgentRole.SKEPTIC, AgentStepStatus.PASSED, "Survived Skeptic (LiqRisk ${skepticOutput.liquidityRiskScore}/10)", skepticText, skepticElapsed),
            AgentRole.RISK
        )

        // --- STAGE 4: RISK (Reduce or Reject Only — NEVER Enlarge) ---
        val riskStart = System.currentTimeMillis()
        onStepUpdate(
            AgentRole.RISK,
            AgentStepResult(AgentRole.RISK, AgentStepStatus.RUNNING, "Computing position cap & loss limits...", "Checking max position %, per-trade risk %, and daily loss limit"),
            AgentRole.RISK
        )

        // Deterministic Hard Ceilings (Code-enforced so RISK AI can NEVER exceed account limits)
        if (openPositions.size >= config.maxOpenPositions) {
            val msg = "Rejected: Open positions (${openPositions.size}) reached max limit (${config.maxOpenPositions})."
            onStepUpdate(AgentRole.RISK, AgentStepResult(AgentRole.RISK, AgentStepStatus.VETOED, "Max open positions reached", msg, System.currentTimeMillis() - riskStart), AgentRole.LOGGER)
            val logId = recordLogStrict(
                userId, candidateTicker.symbol, TradeOutcome.REJECTED_BY_RISK, mode,
                scoutOutput.evidenceSummary, analystOutput.thesis, analystOutput.exactInvalidationCondition,
                skepticText, msg, "No execution", "FLAT", 0.0, onStepUpdate
            )
            return TradeOutcome.REJECTED_BY_RISK to logId
        }

        if (portfolio.dailyRealizedPnlUsd <= -config.dailyLossLimitUsd) {
            val msg = "Rejected: Daily realized loss (${fmtUsd(portfolio.dailyRealizedPnlUsd)}) exceeded limit (-${fmtUsd(config.dailyLossLimitUsd)})."
            onStepUpdate(AgentRole.RISK, AgentStepResult(AgentRole.RISK, AgentStepStatus.VETOED, "Daily loss limit breached", msg, System.currentTimeMillis() - riskStart), AgentRole.LOGGER)
            val logId = recordLogStrict(
                userId, candidateTicker.symbol, TradeOutcome.REJECTED_BY_RISK, mode,
                scoutOutput.evidenceSummary, analystOutput.thesis, analystOutput.exactInvalidationCondition,
                skepticText, msg, "No execution", "FLAT", 0.0, onStepUpdate
            )
            return TradeOutcome.REJECTED_BY_RISK to logId
        }

        val liveEntry = orderBook.bestAsk
        val proposedStop = min(analystOutput.proposedStopPrice, liveEntry * 0.992)
        val stopDistPct = ((liveEntry - proposedStop) / liveEntry).coerceAtLeast(0.005)
        val maxNotionalByPct = portfolio.totalEquityUsd * (config.maxPositionPct / 100.0)
        val maxNotionalByRisk = (portfolio.totalEquityUsd * (config.maxRiskPerTradePct / 100.0)) / stopDistPct
        val maxNotionalByCash = portfolio.availableCashUsd * 0.98
        val hardMaxNotionalUsd = minOf(maxNotionalByPct, maxNotionalByRisk, maxNotionalByCash)

        if (hardMaxNotionalUsd < 15.0) {
            val msg = "Rejected: Available capital/risk budget (${fmtUsd(hardMaxNotionalUsd)}) is below $15 minimum spot notional."
            onStepUpdate(AgentRole.RISK, AgentStepResult(AgentRole.RISK, AgentStepStatus.VETOED, "Insufficient risk budget", msg, System.currentTimeMillis() - riskStart), AgentRole.LOGGER)
            val logId = recordLogStrict(
                userId, candidateTicker.symbol, TradeOutcome.REJECTED_BY_RISK, mode,
                scoutOutput.evidenceSummary, analystOutput.thesis, analystOutput.exactInvalidationCondition,
                skepticText, msg, "No execution", "FLAT", 0.0, onStepUpdate
            )
            return TradeOutcome.REJECTED_BY_RISK to logId
        }

        val riskPrompt = """
            You are RISK on a 6-agent cryptocurrency trading desk.
            ROLE CONSTRAINT: You set maximum position size, stop-loss, and account-level loss guardrails.
            You CAN ONLY REDUCE or REJECT the trade. You can NEVER make approvedNotionalUsd larger than hardMaxNotionalUsd=${String.format(Locale.US, "%.2f", hardMaxNotionalUsd)}.
            Minimum notional is $15.00. If risk-reward ratio < 1.3 or Skeptic liquidityRiskScore >= 8, you should reject (approved=false).
            Account Equity: ${fmtUsd(portfolio.totalEquityUsd)}, Available Cash: ${fmtUsd(portfolio.availableCashUsd)}
            Open Positions: ${openPositions.size}/${config.maxOpenPositions}, Daily Realized PnL: ${fmtUsd(portfolio.dailyRealizedPnlUsd)} (Limit: -${fmtUsd(config.dailyLossLimitUsd)})
            Max Position %: ${config.maxPositionPct}%, Max Risk/Trade %: ${config.maxRiskPerTradePct}%
            Hard Ceiling Notional USD: ${String.format(Locale.US, "%.2f", hardMaxNotionalUsd)}
            Symbol: ${candidateTicker.symbol}, Live Ask: ${fmt(liveEntry)}, Analyst Stop: ${fmt(proposedStop)}, Analyst Target: ${fmt(analystOutput.proposedTargetPrice)}
            Skeptic Assessment: $skepticText
        """.trimIndent()

        val riskOutput = try {
            val json = runStructuredPrompt(riskPrimary, riskFallback, riskPrompt)
            RiskOutput(
                approved = json.optBoolean("approved", false),
                approvedNotionalUsd = json.optDouble("approvedNotionalUsd", 0.0),
                approvedStopLoss = json.optDouble("approvedStopLoss", proposedStop),
                approvedTakeProfit = json.optDouble("approvedTakeProfit", analystOutput.proposedTargetPrice),
                riskRewardRatio = json.optDouble("riskRewardRatio", 0.0),
                decisionSummary = json.getString("decisionSummary"),
                rejectionReason = json.optString("rejectionReason", "")
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val errMsg = "RISK AI failed: ${e.message ?: "Error"}"
            onStepUpdate(AgentRole.RISK, AgentStepResult(AgentRole.RISK, AgentStepStatus.HALTED, "RISK halted on error", errMsg, System.currentTimeMillis() - riskStart), null)
            val logId = recordLogStrict(
                userId, candidateTicker.symbol, TradeOutcome.HALTED_TOOL_FAILURE, mode,
                scoutOutput.evidenceSummary, analystOutput.thesis, analystOutput.exactInvalidationCondition,
                skepticText, errMsg, "No execution", "FLAT", 0.0, onStepUpdate
            )
            return TradeOutcome.HALTED_TOOL_FAILURE to logId
        }

        // Enforce deterministic ceiling: RISK can never enlarge position or widen stop
        val clampedNotional = min(riskOutput.approvedNotionalUsd, hardMaxNotionalUsd)
        val clampedStop = maxOf(riskOutput.approvedStopLoss, proposedStop).coerceAtMost(liveEntry * 0.995)
        val clampedTarget = maxOf(riskOutput.approvedTakeProfit, liveEntry * 1.008)
        val riskElapsed = System.currentTimeMillis() - riskStart

        if (!riskOutput.approved || clampedNotional < 15.0) {
            val rejectMsg = riskOutput.rejectionReason.ifBlank { riskOutput.decisionSummary }
            onStepUpdate(AgentRole.RISK, AgentStepResult(AgentRole.RISK, AgentStepStatus.VETOED, "Rejected by Risk", rejectMsg, riskElapsed), AgentRole.LOGGER)
            val logId = recordLogStrict(
                userId, candidateTicker.symbol, TradeOutcome.REJECTED_BY_RISK, mode,
                scoutOutput.evidenceSummary, analystOutput.thesis, analystOutput.exactInvalidationCondition,
                skepticText, rejectMsg, "No execution", "FLAT", 0.0, onStepUpdate
            )
            return TradeOutcome.REJECTED_BY_RISK to logId
        }

        val sealedOrder = ApprovedOrderSpec(
            symbol = candidateTicker.symbol,
            side = "LONG",
            notionalUsd = (clampedNotional * 100.0).roundToLong() / 100.0,
            stopLoss = clampedStop,
            takeProfit = clampedTarget,
            invalidationCondition = analystOutput.exactInvalidationCondition
        )
        val riskSummary = "Approved ${fmtUsd(sealedOrder.notionalUsd)} (cap ${fmtUsd(hardMaxNotionalUsd)}) | Stop ${fmt(sealedOrder.stopLoss)} | TP ${fmt(sealedOrder.takeProfit)} | ${riskOutput.decisionSummary}"

        onStepUpdate(
            AgentRole.RISK,
            AgentStepResult(AgentRole.RISK, AgentStepStatus.PASSED, "Approved ${fmtUsd(sealedOrder.notionalUsd)}", riskSummary, riskElapsed),
            AgentRole.EXECUTOR
        )

        // --- STAGE 5 & 6: EXECUTOR (Locked Spec) + LOGGER (Missing logs = No Trade) ---
        val execStart = System.currentTimeMillis()
        onStepUpdate(
            AgentRole.EXECUTOR,
            AgentStepResult(AgentRole.EXECUTOR, AgentStepStatus.RUNNING, "Executing locked order (${mode.displayLabel})...", "Asset=${sealedOrder.symbol}, Notional=${fmtUsd(sealedOrder.notionalUsd)}, Stop=${fmt(sealedOrder.stopLoss)}"),
            AgentRole.EXECUTOR
        )

        return if (mode == ExecutionMode.PAPER) {
            val fillPrice = orderBook.bestAsk
            val feeUsd = sealedOrder.notionalUsd * 0.001 // 0.10% Binance spot taker fee
            val netNotional = sealedOrder.notionalUsd - feeUsd
            val fillQty = netNotional / fillPrice
            val execReport = "Paper Spot Market BUY ${String.format(Locale.US, "%.6f", fillQty)} ${sealedOrder.symbol} @ ${fmt(fillPrice)} (fee ${fmtUsd(feeUsd)})"

            // Missing logs = no trade: LOGGER writes first!
            val logEntry = TradeLog(
                userId = userId,
                symbol = sealedOrder.symbol,
                outcome = TradeOutcome.EXECUTED_PAPER.wireValue,
                executionMode = mode.wireValue,
                scoutSummary = "${scoutOutput.signalType}: ${scoutOutput.evidenceSummary}",
                analystThesis = analystOutput.thesis,
                invalidationCondition = sealedOrder.invalidationCondition,
                skepticVerdict = skepticText,
                riskDecision = riskSummary,
                executorReport = execReport,
                direction = sealedOrder.side,
                approvedNotionalUsd = sealedOrder.notionalUsd,
                fillPrice = fillPrice,
                fillQuantity = fillQty,
                stopLoss = sealedOrder.stopLoss,
                takeProfit = sealedOrder.takeProfit,
                status = "OPEN"
            )
            onStepUpdate(AgentRole.LOGGER, AgentStepResult(AgentRole.LOGGER, AgentStepStatus.RUNNING, "Recording immutable audit log...", "Writing pre-commit log to Firestore"), AgentRole.LOGGER)
            val logResult = firestoreRepository.createTradeLog(userId, logEntry)
            val logId = logResult.getOrNull()
            if (logResult.isFailure || logId.isNullOrBlank()) {
                val err = logResult.exceptionOrNull()?.message ?: "Audit log write failed"
                onStepUpdate(AgentRole.LOGGER, AgentStepResult(AgentRole.LOGGER, AgentStepStatus.HALTED, "Missing logs = No trade", err), null)
                onStepUpdate(AgentRole.EXECUTOR, AgentStepResult(AgentRole.EXECUTOR, AgentStepStatus.HALTED, "Aborted: Audit log failed", "Trade aborted because LOGGER could not persist record."), null)
                return TradeOutcome.HALTED_TOOL_FAILURE to null
            }

            val newCash = (config.paperCashUsdt - sealedOrder.notionalUsd).coerceAtLeast(0.0)
            val position = TradePosition(
                userId = userId,
                symbol = sealedOrder.symbol,
                side = sealedOrder.side,
                quantity = fillQty,
                entryPrice = fillPrice,
                notionalUsd = sealedOrder.notionalUsd,
                stopLoss = sealedOrder.stopLoss,
                takeProfit = sealedOrder.takeProfit,
                invalidationCondition = sealedOrder.invalidationCondition,
                status = "OPEN",
                tradeLogId = logId
            )
            val posResult = firestoreRepository.createPositionAndDebitCash(userId, position, newCash)
            if (posResult.isFailure) {
                val err = posResult.exceptionOrNull()?.message ?: "Position commit failed"
                onStepUpdate(AgentRole.EXECUTOR, AgentStepResult(AgentRole.EXECUTOR, AgentStepStatus.HALTED, "Execution commit failed", err, System.currentTimeMillis() - execStart), null)
                return TradeOutcome.HALTED_TOOL_FAILURE to logId
            }

            onStepUpdate(AgentRole.EXECUTOR, AgentStepResult(AgentRole.EXECUTOR, AgentStepStatus.PASSED, "Paper Fill @ ${fmt(fillPrice)}", execReport, System.currentTimeMillis() - execStart), AgentRole.LOGGER)
            onStepUpdate(AgentRole.LOGGER, AgentStepResult(AgentRole.LOGGER, AgentStepStatus.PASSED, "Audit record committed ($logId)", "Immutable TradeLog & Position saved to Firestore."), null)
            TradeOutcome.EXECUTED_PAPER to logId
        } else {
            // Live verification gate before any signed order placement
            val effectiveVerification = if (binanceVerification == null && binanceCredentials.tradingAuthorized) {
                binanceRepository.verifyApiPermissions(binanceCredentials, mode).getOrNull()
            } else {
                binanceVerification
            }
            when (val authDecision = BinancePermissionVerifier.authorizeOrderExecution(mode, binanceCredentials, effectiveVerification)) {
                is TradeAuthorizationDecision.Blocked -> {
                    onStepUpdate(
                        AgentRole.EXECUTOR,
                        AgentStepResult(
                            AgentRole.EXECUTOR,
                            AgentStepStatus.VETOED,
                            "Blocked: Read-Only Security Lock",
                            authDecision.reason,
                            System.currentTimeMillis() - execStart
                        ),
                        AgentRole.LOGGER
                    )
                    val logId = recordLogStrict(
                        userId, sealedOrder.symbol, TradeOutcome.BLOCKED_READ_ONLY, mode,
                        scoutOutput.evidenceSummary, analystOutput.thesis, sealedOrder.invalidationCondition,
                        skepticText, riskSummary, "Security policy blocked execution: ${authDecision.reason}",
                        "FLAT", sealedOrder.notionalUsd, onStepUpdate
                    )
                    return TradeOutcome.BLOCKED_READ_ONLY to logId
                }
                is TradeAuthorizationDecision.Allowed -> Unit
            }

            // Real Binance Spot or Binance Spot Testnet execution
            val orderRes = binanceRepository.placeSignedMarketBuy(
                credentials = binanceCredentials,
                verification = effectiveVerification,
                symbol = sealedOrder.symbol,
                quoteOrderUsd = sealedOrder.notionalUsd,
                mode = mode
            )
            if (orderRes.isFailure) {
                val ex = orderRes.exceptionOrNull()
                val err = ex?.message ?: "Binance order rejected"
                val isPolicyBlock = ex is SecurityPolicyBlockedException
                val outcome = if (isPolicyBlock) TradeOutcome.BLOCKED_READ_ONLY else TradeOutcome.HALTED_TOOL_FAILURE
                val stepStatus = if (isPolicyBlock) AgentStepStatus.VETOED else AgentStepStatus.HALTED
                val headline = if (isPolicyBlock) "Blocked: Read-Only Security Lock" else "Binance order failed"
                onStepUpdate(AgentRole.EXECUTOR, AgentStepResult(AgentRole.EXECUTOR, stepStatus, headline, err, System.currentTimeMillis() - execStart), AgentRole.LOGGER)
                val logId = recordLogStrict(
                    userId, sealedOrder.symbol, outcome, mode,
                    scoutOutput.evidenceSummary, analystOutput.thesis, sealedOrder.invalidationCondition,
                    skepticText, riskSummary, "Binance order error: $err", "FLAT", sealedOrder.notionalUsd, onStepUpdate
                )
                return outcome to logId
            }

            val fill = orderRes.getOrThrow()
            val execReport = "${mode.displayLabel} Order #${fill.orderId}: BUY ${String.format(Locale.US, "%.6f", fill.executedQty)} ${sealedOrder.symbol} @ ${fmt(fill.avgFillPrice)}"
            onStepUpdate(AgentRole.EXECUTOR, AgentStepResult(AgentRole.EXECUTOR, AgentStepStatus.PASSED, "Binance Fill #${fill.orderId}", execReport, System.currentTimeMillis() - execStart), AgentRole.LOGGER)

            val logEntry = TradeLog(
                userId = userId,
                symbol = sealedOrder.symbol,
                outcome = TradeOutcome.EXECUTED_BINANCE.wireValue,
                executionMode = mode.wireValue,
                scoutSummary = "${scoutOutput.signalType}: ${scoutOutput.evidenceSummary}",
                analystThesis = analystOutput.thesis,
                invalidationCondition = sealedOrder.invalidationCondition,
                skepticVerdict = skepticText,
                riskDecision = riskSummary,
                executorReport = execReport,
                direction = sealedOrder.side,
                approvedNotionalUsd = fill.quoteSpent,
                fillPrice = fill.avgFillPrice,
                fillQuantity = fill.executedQty,
                stopLoss = sealedOrder.stopLoss,
                takeProfit = sealedOrder.takeProfit,
                binanceOrderId = fill.orderId,
                status = "OPEN"
            )
            onStepUpdate(AgentRole.LOGGER, AgentStepResult(AgentRole.LOGGER, AgentStepStatus.RUNNING, "Recording Binance fill...", "Persisting immutable audit log"), AgentRole.LOGGER)
            val logId = firestoreRepository.createTradeLog(userId, logEntry).getOrNull()
            if (logId != null && fill.executedQty > 0.0 && fill.avgFillPrice > 0.0) {
                firestoreRepository.createPositionAndDebitCash(
                    userId = userId,
                    position = TradePosition(
                        userId = userId,
                        symbol = sealedOrder.symbol,
                        side = sealedOrder.side,
                        quantity = fill.executedQty,
                        entryPrice = fill.avgFillPrice,
                        notionalUsd = fill.quoteSpent,
                        stopLoss = sealedOrder.stopLoss,
                        takeProfit = sealedOrder.takeProfit,
                        invalidationCondition = sealedOrder.invalidationCondition,
                        status = "OPEN",
                        tradeLogId = logId
                    ),
                    updatedPaperCashUsdt = null
                )
            }
            onStepUpdate(AgentRole.LOGGER, AgentStepResult(AgentRole.LOGGER, AgentStepStatus.PASSED, "Binance fill logged", execReport), null)
            TradeOutcome.EXECUTED_BINANCE to logId
        }
    }

    private suspend fun recordLogStrict(
        userId: String,
        symbol: String,
        outcome: TradeOutcome,
        mode: ExecutionMode,
        scoutSummary: String,
        analystThesis: String,
        invalidationCondition: String,
        skepticVerdict: String,
        riskDecision: String,
        executorReport: String,
        direction: String,
        approvedNotionalUsd: Double,
        onStepUpdate: (AgentRole, AgentStepResult, AgentRole?) -> Unit
    ): String? {
        onStepUpdate(AgentRole.LOGGER, AgentStepResult(AgentRole.LOGGER, AgentStepStatus.RUNNING, "Logging ${outcome.label}...", "Writing immutable decision trace"), AgentRole.LOGGER)
        val res = firestoreRepository.createTradeLog(
            userId,
            TradeLog(
                userId = userId,
                symbol = symbol,
                outcome = outcome.wireValue,
                executionMode = mode.wireValue,
                scoutSummary = scoutSummary,
                analystThesis = analystThesis,
                invalidationCondition = invalidationCondition,
                skepticVerdict = skepticVerdict,
                riskDecision = riskDecision,
                executorReport = executorReport,
                direction = direction,
                approvedNotionalUsd = approvedNotionalUsd,
                status = "LOGGED_ONLY"
            )
        )
        val id = res.getOrNull()
        if (id != null) {
            onStepUpdate(AgentRole.LOGGER, AgentStepResult(AgentRole.LOGGER, AgentStepStatus.PASSED, "Decision logged ($id)", "Outcome=${outcome.label}"), null)
        } else {
            onStepUpdate(AgentRole.LOGGER, AgentStepResult(AgentRole.LOGGER, AgentStepStatus.HALTED, "Log write failed", res.exceptionOrNull()?.message ?: "Firestore write failed"), null)
        }
        return id
    }

    private fun summarizeCandles(interval: String, candles: List<KlineCandle>): String {
        if (candles.isEmpty()) return "$interval Candles: none"
        val first = candles.first()
        val last = candles.last()
        val high = candles.maxOf { it.high }
        val low = candles.minOf { it.low }
        val avgVol = candles.map { it.volume }.average()
        val recentVol = candles.takeLast(3).map { it.volume }.average()
        val volRatio = if (avgVol > 0.0) recentVol / avgVol else 1.0
        val trendPct = if (first.open > 0.0) ((last.close - first.open) / first.open) * 100.0 else 0.0
        return "$interval (${candles.size} bars): open=${fmt(first.open)}, close=${fmt(last.close)}, change=${String.format(Locale.US, "%.2f", trendPct)}%, rangeHigh=${fmt(high)}, rangeLow=${fmt(low)}, recentVolRatio=${String.format(Locale.US, "%.2fx", volRatio)}"
    }

    private fun fmt(value: Double): String = when {
        value >= 1000.0 -> String.format(Locale.US, "%.2f", value)
        value >= 1.0 -> String.format(Locale.US, "%.4f", value)
        else -> String.format(Locale.US, "%.6f", value)
    }

    private fun fmtUsd(value: Double): String = String.format(Locale.US, "$%.2f", value)
}
