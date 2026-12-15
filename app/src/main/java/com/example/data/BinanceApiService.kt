package com.example.data

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Query

@JsonClass(generateAdapter = true)
data class Binance24hTickerDto(
    @Json(name = "symbol") val symbol: String = "",
    @Json(name = "priceChangePercent") val priceChangePercent: String = "0",
    @Json(name = "lastPrice") val lastPrice: String = "0",
    @Json(name = "bidPrice") val bidPrice: String = "0",
    @Json(name = "askPrice") val askPrice: String = "0",
    @Json(name = "highPrice") val highPrice: String = "0",
    @Json(name = "lowPrice") val lowPrice: String = "0",
    @Json(name = "volume") val volume: String = "0",
    @Json(name = "quoteVolume") val quoteVolume: String = "0"
)

@JsonClass(generateAdapter = true)
data class BinanceDepthDto(
    @Json(name = "lastUpdateId") val lastUpdateId: Long = 0L,
    @Json(name = "bids") val bids: List<List<String>> = emptyList(),
    @Json(name = "asks") val asks: List<List<String>> = emptyList()
)

@JsonClass(generateAdapter = true)
data class BinanceServerTimeDto(
    @Json(name = "serverTime") val serverTime: Long = 0L
)

@JsonClass(generateAdapter = true)
data class BinanceBalanceDto(
    @Json(name = "asset") val asset: String = "",
    @Json(name = "free") val free: String = "0",
    @Json(name = "locked") val locked: String = "0"
)

@JsonClass(generateAdapter = true)
data class BinanceAccountDto(
    @Json(name = "canTrade") val canTrade: Boolean = false,
    @Json(name = "accountType") val accountType: String = "",
    @Json(name = "permissions") val permissions: List<String> = emptyList(),
    @Json(name = "balances") val balances: List<BinanceBalanceDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class BinanceApiRestrictionsDto(
    @Json(name = "ipRestrict") val ipRestrict: Boolean = false,
    @Json(name = "createTime") val createTime: Long = 0L,
    @Json(name = "enableWithdrawals") val enableWithdrawals: Boolean = false,
    @Json(name = "enableInternalTransfer") val enableInternalTransfer: Boolean = false,
    @Json(name = "permitsUniversalTransfer") val permitsUniversalTransfer: Boolean = false,
    @Json(name = "enableVanillaOptions") val enableVanillaOptions: Boolean = false,
    @Json(name = "enableReading") val enableReading: Boolean = false,
    @Json(name = "enableFutures") val enableFutures: Boolean = false,
    @Json(name = "enableMargin") val enableMargin: Boolean = false,
    @Json(name = "enableSpotAndMarginTrading") val enableSpotAndMarginTrading: Boolean = false,
    @Json(name = "tradingAuthorityExpirationTime") val tradingAuthorityExpirationTime: Long? = null
)

@JsonClass(generateAdapter = true)
data class BinanceFillDto(
    @Json(name = "price") val price: String = "0",
    @Json(name = "qty") val qty: String = "0",
    @Json(name = "commission") val commission: String = "0",
    @Json(name = "commissionAsset") val commissionAsset: String = ""
)

@JsonClass(generateAdapter = true)
data class BinanceOrderResponseDto(
    @Json(name = "symbol") val symbol: String = "",
    @Json(name = "orderId") val orderId: Long = 0L,
    @Json(name = "status") val status: String = "",
    @Json(name = "executedQty") val executedQty: String = "0",
    @Json(name = "cummulativeQuoteQty") val cummulativeQuoteQty: String = "0",
    @Json(name = "fills") val fills: List<BinanceFillDto> = emptyList()
)

interface BinanceApiService {
    @GET("api/v3/time")
    suspend fun getServerTime(): BinanceServerTimeDto

    @GET("api/v3/ticker/24hr")
    suspend fun get24hTickers(
        @Query("symbols") symbolsJsonArray: String
    ): List<Binance24hTickerDto>

    @GET("api/v3/ticker/24hr")
    suspend fun getAll24hTickers(): List<Binance24hTickerDto>

    @GET("api/v3/klines")
    suspend fun getKlines(
        @Query("symbol") symbol: String,
        @Query("interval") interval: String = "15m",
        @Query("limit") limit: Int = 48
    ): List<List<Any>>

    @GET("api/v3/depth")
    suspend fun getOrderBook(
        @Query("symbol") symbol: String,
        @Query("limit") limit: Int = 20
    ): BinanceDepthDto

    @GET("api/v3/account")
    suspend fun getAccount(
        @Header("X-MBX-APIKEY") apiKey: String,
        @Query("timestamp") timestamp: Long,
        @Query("recvWindow") recvWindow: Long,
        @Query("signature") signature: String
    ): BinanceAccountDto

    @GET("sapi/v1/account/apiRestrictions")
    suspend fun getApiRestrictions(
        @Header("X-MBX-APIKEY") apiKey: String,
        @Query("timestamp") timestamp: Long,
        @Query("recvWindow") recvWindow: Long,
        @Query("signature") signature: String
    ): BinanceApiRestrictionsDto

    @POST("api/v3/order")
    suspend fun placeMarketBuyOrder(
        @Header("X-MBX-APIKEY") apiKey: String,
        @Query("symbol") symbol: String,
        @Query("side") side: String,
        @Query("type") type: String,
        @Query("quoteOrderQty") quoteOrderQty: String,
        @Query("timestamp") timestamp: Long,
        @Query("recvWindow") recvWindow: Long,
        @Query("signature") signature: String
    ): BinanceOrderResponseDto

    @POST("api/v3/order")
    suspend fun placeMarketSellOrder(
        @Header("X-MBX-APIKEY") apiKey: String,
        @Query("symbol") symbol: String,
        @Query("side") side: String,
        @Query("type") type: String,
        @Query("quantity") quantity: String,
        @Query("timestamp") timestamp: Long,
        @Query("recvWindow") recvWindow: Long,
        @Query("signature") signature: String
    ): BinanceOrderResponseDto
}
