package com.example.ui.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.SixAgentTradingEngine
import com.example.core.BinanceCredentials
import com.example.core.BinanceSecretsStore
import com.example.data.BinanceRepository
import com.example.data.DeskFirestoreRepository
import com.example.model.AgentRole
import com.example.model.AgentStepResult
import com.example.model.AgentStepStatus
import com.example.model.BinanceAssetBalance
import com.example.model.DEFAULT_DESK_DIRECTIVE
import com.example.model.DeskConfig
import com.example.model.ExecutionMode
import com.example.model.KlineCandle
import com.example.model.LiveTicker
import com.example.model.OrderBookSnapshot
import com.example.model.PipelineRunState
import com.example.model.PortfolioSummary
import com.example.model.TradeLog
import com.example.model.TradePosition
import com.example.security.BinanceSecurityVerification
import com.example.security.KeyPermissionStatus
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale

private const val TAG = "DeskViewModel"
private const val STOP_TIMEOUT_MS = 5_000L

sealed interface DeskUiState<out T> {
    data object Loading : DeskUiState<Nothing>
    data class Success<T>(val data: T) : DeskUiState<T>
    data class Error(val message: String) : DeskUiState<Nothing>
}

data class MarketDetailState(
    val symbol: String = "BTCUSDT",
    val interval: String = "15m",
    val klines: List<KlineCandle> = emptyList(),
    val orderBook: OrderBookSnapshot? = null,
    val isLoading: Boolean = false,
    val error: String? = null
)

class DeskViewModel(
    private val firestoreRepo: DeskFirestoreRepository,
    private val binanceRepo: BinanceRepository,
    private val secretsStore: BinanceSecretsStore,
    private val tradingEngine: SixAgentTradingEngine,
    private val currentUserId: String
) : ViewModel() {

    val deskConfigState: StateFlow<DeskUiState<DeskConfig>> = firestoreRepo.observeDeskConfig(currentUserId)
        .map<DeskConfig, DeskUiState<DeskConfig>> { DeskUiState.Success(it) }
        .catch { error ->
            val fsErr = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (fsErr == null && error is CancellationException) throw error
            val root = fsErr ?: error
            Log.w(TAG, "Error observing deskConfig", root)
            emit(DeskUiState.Error(root.message ?: "Failed to load desk configuration"))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), DeskUiState.Loading)

    val positionsState: StateFlow<DeskUiState<List<TradePosition>>> = firestoreRepo.observePositions(currentUserId)
        .map<List<TradePosition>, DeskUiState<List<TradePosition>>> { DeskUiState.Success(it) }
        .catch { error ->
            val fsErr = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (fsErr == null && error is CancellationException) throw error
            val root = fsErr ?: error
            Log.w(TAG, "Error observing positions", root)
            emit(DeskUiState.Error(root.message ?: "Failed to load positions"))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), DeskUiState.Loading)

    val tradeLogsState: StateFlow<DeskUiState<List<TradeLog>>> = firestoreRepo.observeTradeLogs(currentUserId)
        .map<List<TradeLog>, DeskUiState<List<TradeLog>>> { DeskUiState.Success(it) }
        .catch { error ->
            val fsErr = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (fsErr == null && error is CancellationException) throw error
            val root = fsErr ?: error
            Log.w(TAG, "Error observing tradeLogs", root)
            emit(DeskUiState.Error(root.message ?: "Failed to load trade logs"))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), DeskUiState.Loading)

    val binanceCredentials: StateFlow<BinanceCredentials> = secretsStore.credentialsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), BinanceCredentials())

    val securityVerification: StateFlow<BinanceSecurityVerification?> = secretsStore.verificationFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    private val _tickersState = MutableStateFlow<Map<String, LiveTicker>>(emptyMap())
    val tickersState: StateFlow<Map<String, LiveTicker>> = _tickersState.asStateFlow()

    private val _isStreamConnected = MutableStateFlow(false)
    val isStreamConnected: StateFlow<Boolean> = _isStreamConnected.asStateFlow()

    private val _binanceBalances = MutableStateFlow<List<BinanceAssetBalance>>(emptyList())
    private val _binanceStatusMessage = MutableStateFlow<String?>(null)
    val binanceStatusMessage: StateFlow<String?> = _binanceStatusMessage.asStateFlow()

    private val _marketDetail = MutableStateFlow(MarketDetailState())
    val marketDetail: StateFlow<MarketDetailState> = _marketDetail.asStateFlow()

    private val _pipelineState = MutableStateFlow(PipelineRunState())
    val pipelineState: StateFlow<PipelineRunState> = _pipelineState.asStateFlow()

    private val _actionNotice = MutableStateFlow<String?>(null)
    val actionNotice: StateFlow<String?> = _actionNotice.asStateFlow()

    private val closingPositionIds = mutableSetOf<String>()
    private var pipelineJob: Job? = null

    val portfolioSummary: StateFlow<PortfolioSummary> = combine(
        deskConfigState,
        positionsState,
        _tickersState,
        _binanceBalances,
        _isStreamConnected
    ) { cfgState, posState, tickers, binBalances, wsConnected ->
        val cfg = (cfgState as? DeskUiState.Success)?.data ?: DeskConfig(userId = currentUserId)
        val allPositions = (posState as? DeskUiState.Success)?.data ?: emptyList()
        val openPositions = allPositions.filter { it.status == "OPEN" }
        val closedPositions = allPositions.filter { it.status != "OPEN" }

        val startOfDayMs = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val realizedPnl = closedPositions.sumOf { it.realizedPnlUsd ?: 0.0 }
        val dailyRealizedPnl = closedPositions
            .filter { (it.updatedAt?.toDate()?.time ?: 0L) >= startOfDayMs }
            .sumOf { it.realizedPnlUsd ?: 0.0 }

        var unrealizedPnl = 0.0
        var deployedValue = 0.0
        openPositions.forEach { pos ->
            val livePrice = tickers[pos.symbol]?.lastPrice ?: pos.entryPrice
            val marketValue = pos.quantity * livePrice
            deployedValue += marketValue
            unrealizedPnl += (marketValue - pos.notionalUsd)
        }

        if (cfg.modeEnum != ExecutionMode.PAPER && binBalances.isNotEmpty()) {
            val stableCash = binBalances
                .filter { it.asset in setOf("USDT", "USDC", "FDUSD", "BUSD", "USD") }
                .sumOf { it.free }
            val totalBinanceEquity = binBalances.sumOf { balance ->
                if (balance.asset in setOf("USDT", "USDC", "FDUSD", "BUSD", "USD")) {
                    balance.total
                } else {
                    val livePx = tickers["${balance.asset}USDT"]?.lastPrice ?: 0.0
                    if (livePx > 0.0) balance.total * livePx else balance.usdValue
                }
            }
            PortfolioSummary(
                totalEquityUsd = totalBinanceEquity,
                availableCashUsd = stableCash,
                deployedCapitalUsd = (totalBinanceEquity - stableCash).coerceAtLeast(0.0),
                unrealizedPnlUsd = unrealizedPnl,
                realizedPnlUsd = realizedPnl,
                dailyRealizedPnlUsd = dailyRealizedPnl,
                openPositionCount = openPositions.size,
                binanceBalances = binBalances,
                isLiveStreamConnected = wsConnected
            )
        } else {
            val totalEquity = cfg.paperCashUsdt + deployedValue
            PortfolioSummary(
                totalEquityUsd = totalEquity,
                availableCashUsd = cfg.paperCashUsdt,
                deployedCapitalUsd = deployedValue,
                unrealizedPnlUsd = unrealizedPnl,
                realizedPnlUsd = realizedPnl,
                dailyRealizedPnlUsd = dailyRealizedPnl,
                openPositionCount = openPositions.size,
                binanceBalances = emptyList(),
                isLiveStreamConnected = wsConnected
            )
        }
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        PortfolioSummary(
            totalEquityUsd = 10_000.0,
            availableCashUsd = 10_000.0,
            deployedCapitalUsd = 0.0,
            unrealizedPnlUsd = 0.0,
            realizedPnlUsd = 0.0,
            dailyRealizedPnlUsd = 0.0,
            openPositionCount = 0
        )
    )

    init {
        viewModelScope.launch {
            firestoreRepo.ensureDefaultDeskConfig(currentUserId)
        }
        startTickerStream()
        observeStopLossAndTakeProfit()
        loadMarketDetail(_marketDetail.value.symbol, _marketDetail.value.interval)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun startTickerStream() {
        viewModelScope.launch {
            deskConfigState
                .map { state ->
                    val cfg = (state as? DeskUiState.Success)?.data ?: DeskConfig(userId = currentUserId)
                    cfg.watchedPairs to cfg.modeEnum
                }
                .distinctUntilChanged()
                .flatMapLatest { (pairs, mode) ->
                    binanceRepo.observeTickers(pairs, mode)
                }
                .catch { error ->
                    if (error is CancellationException) throw error
                    Log.w(TAG, "Ticker stream warning: ${error.message}")
                }
                .collect { (tickers, connected) ->
                    if (tickers.isNotEmpty()) {
                        _tickersState.value = tickers
                    }
                    _isStreamConnected.value = connected
                }
        }
    }

    private fun observeStopLossAndTakeProfit() {
        viewModelScope.launch {
            combine(deskConfigState, positionsState, _tickersState) { cfgState, posState, tickers ->
                Triple(
                    (cfgState as? DeskUiState.Success)?.data,
                    (posState as? DeskUiState.Success)?.data ?: emptyList(),
                    tickers
                )
            }.collect { (cfg, positions, tickers) ->
                if (cfg == null || cfg.modeEnum != ExecutionMode.PAPER) return@collect
                val openPositions = positions.filter { it.status == "OPEN" }
                for (pos in openPositions) {
                    val ticker = tickers[pos.symbol] ?: continue
                    val markPrice = if (ticker.bidPrice > 0.0) ticker.bidPrice else ticker.lastPrice
                    if (markPrice <= 0.0) continue

                    val closeReason = when {
                        markPrice <= pos.stopLoss -> "CLOSED_SL"
                        markPrice >= pos.takeProfit -> "CLOSED_TP"
                        else -> null
                    } ?: continue

                    if (closingPositionIds.add(pos.id)) {
                        val grossExit = pos.quantity * markPrice
                        val fee = grossExit * 0.001
                        val netProceeds = grossExit - fee
                        val realized = netProceeds - pos.notionalUsd
                        val newCash = cfg.paperCashUsdt + netProceeds
                        val label = if (closeReason == "CLOSED_TP") "Take Profit" else "Stop Loss"
                        val report = "Auto-closed on $label @ ${String.format(Locale.US, "%.4f", markPrice)} | Realized PnL: ${String.format(Locale.US, "$%.2f", realized)}"

                        val res = firestoreRepo.closePositionAndLog(
                            userId = currentUserId,
                            position = pos,
                            exitPrice = markPrice,
                            closeStatus = closeReason,
                            realizedPnlUsd = realized,
                            updatedPaperCashUsdt = newCash,
                            closeReport = report
                        )
                        if (res.isFailure) {
                            closingPositionIds.remove(pos.id)
                        } else {
                            _actionNotice.value = "${pos.symbol} closed via $label (${String.format(Locale.US, "$%.2f", realized)})"
                        }
                    }
                }
            }
        }
    }

    fun loadMarketDetail(symbol: String, interval: String = _marketDetail.value.interval) {
        val cleanSymbol = symbol.trim().uppercase(Locale.US)
        viewModelScope.launch {
            _marketDetail.value = _marketDetail.value.copy(
                symbol = cleanSymbol,
                interval = interval,
                isLoading = true,
                error = null
            )
            try {
                val mode = (deskConfigState.value as? DeskUiState.Success)?.data?.modeEnum ?: ExecutionMode.PAPER
                val klines = binanceRepo.fetchKlines(cleanSymbol, interval, 48, mode)
                val depth = binanceRepo.fetchOrderBook(cleanSymbol, 20, mode)
                _marketDetail.value = MarketDetailState(
                    symbol = cleanSymbol,
                    interval = interval,
                    klines = klines,
                    orderBook = depth,
                    isLoading = false,
                    error = null
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed loading market detail for $cleanSymbol", e)
                _marketDetail.value = _marketDetail.value.copy(
                    isLoading = false,
                    error = e.localizedMessage ?: "Failed to load Binance chart & depth"
                )
            }
        }
    }

    fun runSixAgentDesk(targetSymbol: String? = null) {
        if (_pipelineState.value.isRunning) return
        val cfg = (deskConfigState.value as? DeskUiState.Success)?.data ?: DeskConfig(userId = currentUserId)
        val allPositions = (positionsState.value as? DeskUiState.Success)?.data ?: emptyList()
        val openPositions = allPositions.filter { it.status == "OPEN" }
        val portfolio = portfolioSummary.value
        val creds = binanceCredentials.value
        val verification = securityVerification.value

        if (cfg.modeEnum != ExecutionMode.PAPER && !creds.isConfigured) {
            _actionNotice.value = "Configure your Binance API Key & Secret in Config before running ${cfg.modeEnum.displayLabel}."
            return
        }

        val initialSteps = AgentRole.entries.map {
            AgentStepResult(it, AgentStepStatus.PENDING, "Waiting...", it.mandate)
        }
        val targetLabel = targetSymbol?.takeIf { it.isNotBlank() } ?: "AUTO"
        _pipelineState.value = PipelineRunState(
            isRunning = true,
            targetSymbol = targetLabel,
            activeRole = AgentRole.SCOUT,
            steps = initialSteps
        )

        pipelineJob = viewModelScope.launch {
            try {
                val (outcome, logId) = tradingEngine.runDeskPipeline(
                    userId = currentUserId,
                    targetSymbol = targetSymbol,
                    config = cfg,
                    portfolio = portfolio,
                    openPositions = openPositions,
                    binanceCredentials = creds,
                    binanceVerification = verification,
                    onStepUpdate = { role, stepResult, nextActive ->
                        val updated = _pipelineState.value.steps.map {
                            if (it.role == role) stepResult else it
                        }
                        _pipelineState.value = _pipelineState.value.copy(
                            steps = updated,
                            activeRole = nextActive
                        )
                    }
                )
                _pipelineState.value = _pipelineState.value.copy(
                    isRunning = false,
                    activeRole = null,
                    finalOutcome = outcome,
                    completedLogId = logId
                )
                if (cfg.modeEnum != ExecutionMode.PAPER && creds.isConfigured) {
                    refreshBinanceBalances()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Six-agent pipeline crashed", e)
                _pipelineState.value = _pipelineState.value.copy(
                    isRunning = false,
                    activeRole = null,
                    errorMessage = e.localizedMessage ?: "Pipeline execution failed"
                )
            }
        }
    }

    fun closePositionManually(position: TradePosition) {
        if (position.status != "OPEN") return
        val cfg = (deskConfigState.value as? DeskUiState.Success)?.data ?: return
        val ticker = _tickersState.value[position.symbol]
        val markPrice = ticker?.bidPrice?.takeIf { it > 0.0 }
            ?: ticker?.lastPrice?.takeIf { it > 0.0 }
            ?: position.entryPrice

        viewModelScope.launch {
            val grossExit = position.quantity * markPrice
            val fee = grossExit * 0.001
            val netProceeds = grossExit - fee
            val realized = netProceeds - position.notionalUsd
            val newCash = if (cfg.modeEnum == ExecutionMode.PAPER) cfg.paperCashUsdt + netProceeds else null
            val report = "Manual close @ ${String.format(Locale.US, "%.4f", markPrice)} | Realized PnL: ${String.format(Locale.US, "$%.2f", realized)}"

            val res = firestoreRepo.closePositionAndLog(
                userId = currentUserId,
                position = position,
                exitPrice = markPrice,
                closeStatus = "CLOSED_MANUAL",
                realizedPnlUsd = realized,
                updatedPaperCashUsdt = newCash,
                closeReport = report
            )
            _actionNotice.value = if (res.isSuccess) {
                "Closed ${position.symbol} (${String.format(Locale.US, "$%.2f", realized)})"
            } else {
                res.exceptionOrNull()?.message ?: "Failed to close position"
            }
        }
    }

    fun saveDeskDirective(newDirective: String) {
        val cfg = (deskConfigState.value as? DeskUiState.Success)?.data ?: DeskConfig(userId = currentUserId)
        viewModelScope.launch {
            val res = firestoreRepo.updateDeskConfig(
                userId = currentUserId,
                executionMode = cfg.modeEnum,
                paperCashUsdt = cfg.paperCashUsdt,
                maxPositionPct = cfg.maxPositionPct,
                maxRiskPerTradePct = cfg.maxRiskPerTradePct,
                dailyLossLimitUsd = cfg.dailyLossLimitUsd,
                maxOpenPositions = cfg.maxOpenPositions,
                watchedPairs = cfg.watchedPairs,
                deskDirective = newDirective.ifBlank { DEFAULT_DESK_DIRECTIVE }
            )
            _actionNotice.value = if (res.isSuccess) "Desk prompt updated" else res.exceptionOrNull()?.message
        }
    }

    fun saveRiskAndModeConfig(
        mode: ExecutionMode,
        maxPositionPct: Double,
        maxRiskPerTradePct: Double,
        dailyLossLimitUsd: Double,
        maxOpenPositions: Int,
        watchedPairs: List<String>
    ) {
        val cfg = (deskConfigState.value as? DeskUiState.Success)?.data ?: DeskConfig(userId = currentUserId)
        viewModelScope.launch {
            val res = firestoreRepo.updateDeskConfig(
                userId = currentUserId,
                executionMode = mode,
                paperCashUsdt = cfg.paperCashUsdt,
                maxPositionPct = maxPositionPct,
                maxRiskPerTradePct = maxRiskPerTradePct,
                dailyLossLimitUsd = dailyLossLimitUsd,
                maxOpenPositions = maxOpenPositions,
                watchedPairs = watchedPairs,
                deskDirective = cfg.deskDirective
            )
            if (res.isSuccess) {
                _actionNotice.value = "Guardrails & ${mode.displayLabel} saved"
                if (mode != ExecutionMode.PAPER && binanceCredentials.value.isConfigured) {
                    refreshBinanceBalances()
                }
            } else {
                _actionNotice.value = res.exceptionOrNull()?.message ?: "Failed to save config"
            }
        }
    }

    fun resetPaperCash(amountUsdt: Double = 10_000.0) {
        val cfg = (deskConfigState.value as? DeskUiState.Success)?.data ?: DeskConfig(userId = currentUserId)
        viewModelScope.launch {
            val res = firestoreRepo.updateDeskConfig(
                userId = currentUserId,
                executionMode = cfg.modeEnum,
                paperCashUsdt = amountUsdt,
                maxPositionPct = cfg.maxPositionPct,
                maxRiskPerTradePct = cfg.maxRiskPerTradePct,
                dailyLossLimitUsd = cfg.dailyLossLimitUsd,
                maxOpenPositions = cfg.maxOpenPositions,
                watchedPairs = cfg.watchedPairs,
                deskDirective = cfg.deskDirective
            )
            _actionNotice.value = if (res.isSuccess) "Paper cash set to $${amountUsdt.toInt()}" else res.exceptionOrNull()?.message
        }
    }

    fun saveAndTestBinanceKeys(apiKey: String, apiSecret: String, useTestnet: Boolean) {
        viewModelScope.launch {
            try {
                secretsStore.saveCredentials(apiKey, apiSecret, useTestnet)
                val savedCreds = secretsStore.getCredentials()
                val mode = if (useTestnet) ExecutionMode.BINANCE_TESTNET else ExecutionMode.BINANCE_LIVE
                _binanceStatusMessage.value = "Encrypted in Android Keystore. Verifying ${mode.displayLabel} permissions..."

                val verifyRes = binanceRepo.verifyApiPermissions(savedCreds, mode)
                val balanceRes = binanceRepo.fetchAccountBalances(
                    credentials = savedCreds,
                    liveTickers = _tickersState.value,
                    mode = mode
                )

                val balances = balanceRes.getOrDefault(emptyList())
                if (balanceRes.isSuccess) {
                    _binanceBalances.value = balances
                }

                if (verifyRes.isSuccess) {
                    val verification = verifyRes.getOrThrow()
                    secretsStore.saveVerification(verification)
                    val balancePart = if (balanceRes.isSuccess) "${balances.size} non-zero asset balance(s) synced. " else ""
                    _binanceStatusMessage.value = "$balancePart${verification.summary}"
                } else {
                    val errMsg = verifyRes.exceptionOrNull()?.message ?: "Permission verification failed"
                    secretsStore.saveVerification(
                        BinanceSecurityVerification(
                            status = KeyPermissionStatus.VERIFICATION_FAILED,
                            isLiveSpotEndpoint = mode == ExecutionMode.BINANCE_LIVE,
                            verifiedAtMs = System.currentTimeMillis(),
                            summary = errMsg
                        )
                    )
                    _binanceStatusMessage.value = errMsg
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed saving or verifying Binance credentials", e)
                _binanceStatusMessage.value = e.message ?: "Failed to encrypt or verify credentials"
            }
        }
    }

    fun reverifyBinancePermissions() {
        val creds = binanceCredentials.value
        if (!creds.isConfigured) {
            _actionNotice.value = "Save Binance API credentials first."
            return
        }
        viewModelScope.launch {
            val mode = if (creds.useTestnet) ExecutionMode.BINANCE_TESTNET else ExecutionMode.BINANCE_LIVE
            _binanceStatusMessage.value = "Verifying Binance API restrictions on ${mode.displayLabel}..."
            val verifyRes = binanceRepo.verifyApiPermissions(creds, mode)
            if (verifyRes.isSuccess) {
                val verification = verifyRes.getOrThrow()
                secretsStore.saveVerification(verification)
                _binanceStatusMessage.value = verification.summary
                _actionNotice.value = "API permissions verified: ${verification.status.label}"
            } else {
                val errMsg = verifyRes.exceptionOrNull()?.message ?: "Permission verification failed"
                secretsStore.saveVerification(
                    BinanceSecurityVerification(
                        status = KeyPermissionStatus.VERIFICATION_FAILED,
                        isLiveSpotEndpoint = mode == ExecutionMode.BINANCE_LIVE,
                        verifiedAtMs = System.currentTimeMillis(),
                        summary = errMsg
                    )
                )
                _binanceStatusMessage.value = errMsg
            }
        }
    }

    fun setTradingAuthorized(authorized: Boolean) {
        viewModelScope.launch {
            if (!authorized) {
                secretsStore.setTradingAuthorized(false)
                _actionNotice.value = "Security Vault locked: Binance connection is strictly Read-Only."
                return@launch
            }
            val creds = secretsStore.getCredentials()
            if (!creds.isConfigured) {
                _actionNotice.value = "Configure Binance API credentials first."
                return@launch
            }
            val mode = if (creds.useTestnet) ExecutionMode.BINANCE_TESTNET else ExecutionMode.BINANCE_LIVE
            var verification = secretsStore.getVerification()
            if (verification == null || verification.status == KeyPermissionStatus.UNVERIFIED || verification.status == KeyPermissionStatus.VERIFICATION_FAILED) {
                val verifyRes = binanceRepo.verifyApiPermissions(creds, mode)
                if (verifyRes.isSuccess) {
                    verification = verifyRes.getOrThrow()
                    secretsStore.saveVerification(verification)
                } else {
                    _actionNotice.value = "Cannot authorize trading: API permission verification failed."
                    return@launch
                }
            }

            when {
                verification.enableWithdrawals || verification.status == KeyPermissionStatus.REJECTED_HIGH_RISK -> {
                    secretsStore.setTradingAuthorized(false)
                    _actionNotice.value = "Blocked: API key has Withdrawals enabled. Disable withdrawals on Binance first."
                }
                !verification.enableSpotTrading || verification.status == KeyPermissionStatus.VERIFIED_READ_ONLY -> {
                    secretsStore.setTradingAuthorized(false)
                    _actionNotice.value = "Blocked: This Binance API key is Read-Only and cannot place orders."
                }
                else -> {
                    secretsStore.setTradingAuthorized(true)
                    _actionNotice.value = "Trading authorized for ${mode.displayLabel} (withdrawals verified OFF)."
                }
            }
        }
    }

    fun refreshBinanceBalances() {
        val creds = binanceCredentials.value
        val cfg = (deskConfigState.value as? DeskUiState.Success)?.data ?: return
        if (!creds.isConfigured || cfg.modeEnum == ExecutionMode.PAPER) return
        viewModelScope.launch {
            val res = binanceRepo.fetchAccountBalances(creds, _tickersState.value, cfg.modeEnum)
            if (res.isSuccess) {
                _binanceBalances.value = res.getOrDefault(emptyList())
                _binanceStatusMessage.value = "Synced ${_binanceBalances.value.size} Binance balances"
            } else {
                _binanceStatusMessage.value = res.exceptionOrNull()?.message ?: "Sync failed"
            }
        }
    }

    fun clearBinanceKeys() {
        viewModelScope.launch {
            secretsStore.clearCredentials()
            _binanceBalances.value = emptyList()
            _binanceStatusMessage.value = "Encrypted Binance API keys wiped from device."
        }
    }

    fun dismissNotice() {
        _actionNotice.value = null
    }
}
