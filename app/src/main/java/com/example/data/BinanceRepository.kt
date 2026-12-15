package com.example.data

import android.util.Log
import com.example.core.BinanceCredentials
import com.example.model.BinanceAssetBalance
import com.example.model.ExecutionMode
import com.example.model.KlineCandle
import com.example.model.LiveTicker
import com.example.model.OrderBookLevel
import com.example.model.OrderBookSnapshot
import com.example.security.BinancePermissionVerifier
import com.example.security.BinanceSecurityVerification
import com.example.security.TradeAuthorizationDecision
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private const val TAG = "BinanceRepository"
private const val SPOT_BASE_URL = "https://api.binance.com/"
private const val TESTNET_BASE_URL = "https://testnet.binance.vision/"
private const val SPOT_WS_BASE = "wss://stream.binance.com:9443/stream?streams="
private const val TESTNET_WS_BASE = "wss://stream.testnet.binance.vision/stream?streams="

data class BinanceOrderFillResult(
    val orderId: String,
    val executedQty: Double,
    val quoteSpent: Double,
    val avgFillPrice: Double
)

class SecurityPolicyBlockedException(message: String) : IllegalStateException(message)

class BinanceRepository {

    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val spotApi: BinanceApiService = Retrofit.Builder()
        .baseUrl(SPOT_BASE_URL)
        .client(okHttpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(BinanceApiService::class.java)

    private val testnetApi: BinanceApiService = Retrofit.Builder()
        .baseUrl(TESTNET_BASE_URL)
        .client(okHttpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(BinanceApiService::class.java)

    private fun apiFor(mode: ExecutionMode): BinanceApiService =
        if (mode == ExecutionMode.BINANCE_TESTNET) testnetApi else spotApi

    private fun wsBaseFor(mode: ExecutionMode): String =
        if (mode == ExecutionMode.BINANCE_TESTNET) TESTNET_WS_BASE else SPOT_WS_BASE

    /**
     * Real-time Binance ticker stream using WebSocket combined streams with automatic REST snapshot seeding & polling fallback.
     */
    fun observeTickers(
        symbols: List<String>,
        mode: ExecutionMode
    ): Flow<Pair<Map<String, LiveTicker>, Boolean>> = callbackFlow {
        val cleanSymbols = symbols.map { it.trim().uppercase(Locale.US) }.filter { it.isNotBlank() }.distinct()
        if (cleanSymbols.isEmpty()) {
            trySend(emptyMap<String, LiveTicker>() to false)
            close()
            return@callbackFlow
        }

        val currentTickers = LinkedHashMap<String, LiveTicker>()
        var isWsConnected = false
        var activeSocket: WebSocket? = null

        // Seed immediately via REST 24h ticker
        val pollerJob = launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    val fetched = fetch24hTickers(cleanSymbols, mode)
                    fetched.forEach { ticker ->
                        currentTickers[ticker.symbol] = ticker
                    }
                    trySend(currentTickers.toMap() to isWsConnected)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "REST ticker refresh warning: ${e.message}")
                }
                // Refresh REST every 12s when WS connected (for spread/high/low completeness), or 4s if WS offline
                delay(if (isWsConnected) 12_000L else 4_000L)
            }
        }

        // Open real-time Binance WebSocket combined ticker stream
        val streamsParam = cleanSymbols.joinToString("/") { "${it.lowercase(Locale.US)}@ticker" }
        val wsUrl = "${wsBaseFor(mode)}$streamsParam"
        val request = Request.Builder().url(wsUrl).build()

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                isWsConnected = true
                trySend(currentTickers.toMap() to true)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val root = JSONObject(text)
                    val data = root.optJSONObject("data") ?: root
                    val symbol = data.optString("s")
                    if (symbol.isNotBlank()) {
                        val lastPrice = data.optString("c").toDoubleOrNull() ?: return
                        val changePct = data.optString("P").toDoubleOrNull() ?: 0.0
                        val high = data.optString("h").toDoubleOrNull() ?: lastPrice
                        val low = data.optString("l").toDoubleOrNull() ?: lastPrice
                        val vol = data.optString("v").toDoubleOrNull() ?: 0.0
                        val qVol = data.optString("q").toDoubleOrNull() ?: 0.0
                        val bid = data.optString("b").toDoubleOrNull() ?: lastPrice
                        val ask = data.optString("a").toDoubleOrNull() ?: lastPrice

                        currentTickers[symbol] = LiveTicker(
                            symbol = symbol,
                            lastPrice = lastPrice,
                            priceChangePercent = changePct,
                            highPrice = high,
                            lowPrice = low,
                            baseVolume = vol,
                            quoteVolume = qVol,
                            bidPrice = bid,
                            askPrice = ask,
                            updatedAtMs = System.currentTimeMillis()
                        )
                        trySend(currentTickers.toMap() to true)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed parsing Binance WS ticker message: ${e.message}")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                isWsConnected = false
                Log.w(TAG, "Binance WebSocket failure (REST fallback active): ${t.message}")
                trySend(currentTickers.toMap() to false)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isWsConnected = false
                trySend(currentTickers.toMap() to false)
            }
        }

        activeSocket = okHttpClient.newWebSocket(request, listener)

        awaitClose {
            pollerJob.cancel()
            activeSocket?.close(1000, "Flow closed")
        }
    }

    suspend fun fetch24hTickers(
        symbols: List<String>,
        mode: ExecutionMode
    ): List<LiveTicker> = withContext(Dispatchers.IO) {
        val clean = symbols.map { it.trim().uppercase(Locale.US) }.filter { it.isNotBlank() }.distinct()
        val jsonArray = JSONArray(clean).toString()
        val dtos = try {
            apiFor(mode).get24hTickers(jsonArray)
        } catch (e: HttpException) {
            // If Testnet lacks one of the symbols in batch, fall back to filtering all tickers on Live Spot
            if (mode == ExecutionMode.BINANCE_TESTNET) {
                spotApi.get24hTickers(jsonArray)
            } else {
                throw e
            }
        }
        dtos.map { dto ->
            LiveTicker(
                symbol = dto.symbol,
                lastPrice = dto.lastPrice.toDoubleOrNull() ?: 0.0,
                priceChangePercent = dto.priceChangePercent.toDoubleOrNull() ?: 0.0,
                highPrice = dto.highPrice.toDoubleOrNull() ?: 0.0,
                lowPrice = dto.lowPrice.toDoubleOrNull() ?: 0.0,
                baseVolume = dto.volume.toDoubleOrNull() ?: 0.0,
                quoteVolume = dto.quoteVolume.toDoubleOrNull() ?: 0.0,
                bidPrice = dto.bidPrice.toDoubleOrNull() ?: 0.0,
                askPrice = dto.askPrice.toDoubleOrNull() ?: 0.0,
                updatedAtMs = System.currentTimeMillis()
            )
        }
    }

    suspend fun fetchKlines(
        symbol: String,
        interval: String = "15m",
        limit: Int = 48,
        mode: ExecutionMode = ExecutionMode.PAPER
    ): List<KlineCandle> = withContext(Dispatchers.IO) {
        val raw = try {
            apiFor(mode).getKlines(symbol.uppercase(Locale.US), interval, limit)
        } catch (e: Exception) {
            if (mode == ExecutionMode.BINANCE_TESTNET) {
                spotApi.getKlines(symbol.uppercase(Locale.US), interval, limit)
            } else throw e
        }
        raw.mapNotNull { row ->
            if (row.size < 7) return@mapNotNull null
            KlineCandle(
                openTimeMs = (row[0] as? Number)?.toLong() ?: 0L,
                open = row[1].toString().toDoubleOrNull() ?: 0.0,
                high = row[2].toString().toDoubleOrNull() ?: 0.0,
                low = row[3].toString().toDoubleOrNull() ?: 0.0,
                close = row[4].toString().toDoubleOrNull() ?: 0.0,
                volume = row[5].toString().toDoubleOrNull() ?: 0.0,
                closeTimeMs = (row[6] as? Number)?.toLong() ?: 0L
            )
        }
    }

    suspend fun fetchOrderBook(
        symbol: String,
        limit: Int = 20,
        mode: ExecutionMode = ExecutionMode.PAPER
    ): OrderBookSnapshot = withContext(Dispatchers.IO) {
        val dto = try {
            apiFor(mode).getOrderBook(symbol.uppercase(Locale.US), limit)
        } catch (e: Exception) {
            if (mode == ExecutionMode.BINANCE_TESTNET) {
                spotApi.getOrderBook(symbol.uppercase(Locale.US), limit)
            } else throw e
        }
        val bids = dto.bids.mapNotNull { pair ->
            val p = pair.getOrNull(0)?.toDoubleOrNull() ?: return@mapNotNull null
            val q = pair.getOrNull(1)?.toDoubleOrNull() ?: return@mapNotNull null
            OrderBookLevel(p, q)
        }
        val asks = dto.asks.mapNotNull { pair ->
            val p = pair.getOrNull(0)?.toDoubleOrNull() ?: return@mapNotNull null
            val q = pair.getOrNull(1)?.toDoubleOrNull() ?: return@mapNotNull null
            OrderBookLevel(p, q)
        }
        val bestBid = bids.firstOrNull()?.price ?: 0.0
        val bestAsk = asks.firstOrNull()?.price ?: 0.0
        val spreadBps = if (bestBid > 0.0 && bestAsk > 0.0) {
            ((bestAsk - bestBid) / bestAsk) * 10_000.0
        } else 0.0
        val bidDepthUsd = bids.sumOf { it.notionalUsd }
        val askDepthUsd = asks.sumOf { it.notionalUsd }
        val totalDepth = bidDepthUsd + askDepthUsd
        val imbalance = if (totalDepth > 0.0) bidDepthUsd / totalDepth else 0.5

        OrderBookSnapshot(
            symbol = symbol.uppercase(Locale.US),
            bestBid = bestBid,
            bestAsk = bestAsk,
            spreadBps = spreadBps,
            bidDepthUsd = bidDepthUsd,
            askDepthUsd = askDepthUsd,
            imbalanceRatio = imbalance,
            topBids = bids.take(8),
            topAsks = asks.take(8)
        )
    }

    suspend fun fetchAccountBalances(
        credentials: BinanceCredentials,
        liveTickers: Map<String, LiveTicker>,
        mode: ExecutionMode
    ): Result<List<BinanceAssetBalance>> = withContext(Dispatchers.IO) {
        if (!credentials.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Binance API Key & Secret are not configured."))
        }
        try {
            val api = apiFor(mode)
            val serverTime = try {
                api.getServerTime().serverTime
            } catch (_: Exception) {
                System.currentTimeMillis()
            }
            val recvWindow = 5000L
            val queryString = "timestamp=$serverTime&recvWindow=$recvWindow"
            val signature = signHmacSha256(queryString, credentials.apiSecret)
            val account = api.getAccount(
                apiKey = credentials.apiKey,
                timestamp = serverTime,
                recvWindow = recvWindow,
                signature = signature
            )
            val nonZero = account.balances.mapNotNull { b ->
                val free = b.free.toDoubleOrNull() ?: 0.0
                val locked = b.locked.toDoubleOrNull() ?: 0.0
                val total = free + locked
                if (total <= 0.0) return@mapNotNull null
                val usdVal = when (b.asset.uppercase(Locale.US)) {
                    "USDT", "USDC", "FDUSD", "BUSD", "USD" -> total
                    else -> {
                        val ticker = liveTickers["${b.asset.uppercase(Locale.US)}USDT"]
                        total * (ticker?.lastPrice ?: 0.0)
                    }
                }
                BinanceAssetBalance(
                    asset = b.asset,
                    free = free,
                    locked = locked,
                    usdValue = usdVal
                )
            }.sortedByDescending { it.usdValue }
            Result.success(nonZero)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpException) {
            val errBody = e.response()?.errorBody()?.string().orEmpty()
            Log.e(TAG, "Binance account HTTP ${e.code()}: $errBody")
            Result.failure(IllegalStateException("Binance API HTTP ${e.code()}: ${errBody.ifBlank { e.message() }}"))
        } catch (e: Exception) {
            Log.e(TAG, "Binance account fetch failed", e)
            Result.failure(e)
        }
    }

    /**
     * Queries Binance signed endpoints (`GET /api/v3/account` and, on Live Spot,
     * `GET /sapi/v1/account/apiRestrictions`) to verify whether the API key is
     * strictly Read-Only, permits Spot trading, or has dangerous withdrawal permissions.
     */
    suspend fun verifyApiPermissions(
        credentials: BinanceCredentials,
        mode: ExecutionMode
    ): Result<BinanceSecurityVerification> = withContext(Dispatchers.IO) {
        if (!credentials.isConfigured) {
            return@withContext Result.failure(IllegalStateException("Binance API Key & Secret are not configured."))
        }
        try {
            val api = apiFor(mode)
            val serverTime = try {
                api.getServerTime().serverTime
            } catch (_: Exception) {
                System.currentTimeMillis()
            }
            val recvWindow = 5000L
            val accountQuery = "timestamp=$serverTime&recvWindow=$recvWindow"
            val accountSig = signHmacSha256(accountQuery, credentials.apiSecret)
            val account = api.getAccount(
                apiKey = credentials.apiKey,
                timestamp = serverTime,
                recvWindow = recvWindow,
                signature = accountSig
            )

            var restrictions: BinanceApiRestrictionsDto? = null
            if (mode == ExecutionMode.BINANCE_LIVE) {
                val rTime = try {
                    api.getServerTime().serverTime
                } catch (_: Exception) {
                    System.currentTimeMillis()
                }
                val rQuery = "timestamp=$rTime&recvWindow=$recvWindow"
                val rSig = signHmacSha256(rQuery, credentials.apiSecret)
                restrictions = try {
                    api.getApiRestrictions(
                        apiKey = credentials.apiKey,
                        timestamp = rTime,
                        recvWindow = recvWindow,
                        signature = rSig
                    )
                } catch (httpErr: HttpException) {
                    if (httpErr.code() == 404) {
                        null
                    } else {
                        throw httpErr
                    }
                }
            }

            val verification = BinancePermissionVerifier.evaluatePermissions(
                account = account,
                restrictions = restrictions,
                isLiveSpotEndpoint = mode == ExecutionMode.BINANCE_LIVE
            )
            Result.success(verification)
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpException) {
            val errBody = e.response()?.errorBody()?.string().orEmpty()
            Log.e(TAG, "Binance permission verification HTTP ${e.code()}: $errBody")
            Result.failure(IllegalStateException("Binance verification HTTP ${e.code()}: ${errBody.ifBlank { e.message() }}"))
        } catch (e: Exception) {
            Log.e(TAG, "Binance permission verification failed", e)
            Result.failure(e)
        }
    }

    suspend fun placeSignedMarketBuy(
        credentials: BinanceCredentials,
        verification: BinanceSecurityVerification?,
        symbol: String,
        quoteOrderUsd: Double,
        mode: ExecutionMode
    ): Result<BinanceOrderFillResult> = withContext(Dispatchers.IO) {
        when (val decision = BinancePermissionVerifier.authorizeOrderExecution(mode, credentials, verification)) {
            is TradeAuthorizationDecision.Blocked -> {
                Log.w(TAG, "Order blocked by Security Vault: ${decision.reason}")
                return@withContext Result.failure(SecurityPolicyBlockedException(decision.reason))
            }
            is TradeAuthorizationDecision.Allowed -> Unit
        }
        try {
            val api = apiFor(mode)
            val serverTime = try {
                api.getServerTime().serverTime
            } catch (_: Exception) {
                System.currentTimeMillis()
            }
            val recvWindow = 5000L
            val formattedQuote = BigDecimal(quoteOrderUsd)
                .setScale(2, RoundingMode.DOWN)
                .toPlainString()
            val cleanSymbol = symbol.uppercase(Locale.US)
            val queryString =
                "symbol=$cleanSymbol&side=BUY&type=MARKET&quoteOrderQty=$formattedQuote&timestamp=$serverTime&recvWindow=$recvWindow"
            val signature = signHmacSha256(queryString, credentials.apiSecret)

            val response = api.placeMarketBuyOrder(
                apiKey = credentials.apiKey,
                symbol = cleanSymbol,
                side = "BUY",
                type = "MARKET",
                quoteOrderQty = formattedQuote,
                timestamp = serverTime,
                recvWindow = recvWindow,
                signature = signature
            )
            val execQty = response.executedQty.toDoubleOrNull() ?: 0.0
            val quoteSpent = response.cummulativeQuoteQty.toDoubleOrNull() ?: quoteOrderUsd
            val avgPrice = if (execQty > 0.0) quoteSpent / execQty else {
                response.fills.firstOrNull()?.price?.toDoubleOrNull() ?: 0.0
            }
            Result.success(
                BinanceOrderFillResult(
                    orderId = response.orderId.toString(),
                    executedQty = execQty,
                    quoteSpent = quoteSpent,
                    avgFillPrice = avgPrice
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpException) {
            val errBody = e.response()?.errorBody()?.string().orEmpty()
            Log.e(TAG, "Binance order HTTP ${e.code()}: $errBody")
            Result.failure(IllegalStateException("Binance Order Rejected (${e.code()}): ${errBody.ifBlank { e.message() }}"))
        } catch (e: Exception) {
            Log.e(TAG, "Binance order failed", e)
            Result.failure(e)
        }
    }

    private fun signHmacSha256(data: String, secret: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        val secretKey = SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256")
        mac.init(secretKey)
        val rawHmac = mac.doFinal(data.toByteArray(Charsets.UTF_8))
        return rawHmac.joinToString("") { "%02x".format(it) }
    }
}
