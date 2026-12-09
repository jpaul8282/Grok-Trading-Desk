package com.example.data

import android.content.Context
import com.example.R
import com.example.core.OperationType
import com.example.core.handleFirestoreError
import com.example.model.DEFAULT_DESK_DIRECTIVE
import com.example.model.DEFAULT_WATCHED_PAIRS
import com.example.model.DeskConfig
import com.example.model.ExecutionMode
import com.example.model.TradeLog
import com.example.model.TradePosition
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

private const val CONFIG_DOC_ID = "deskConfig"

class DeskFirestoreRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    fun observeDeskConfig(userId: String): Flow<DeskConfig> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Signed-in user mismatch" }
        val docRef = db.collection("users").document(uid)
            .collection("settings").document(CONFIG_DOC_ID)
        emitAll(
            docRef.snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            DeskConfig::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        ) ?: DeskConfig(userId = uid)
                    } else {
                        DeskConfig(userId = uid)
                    }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, docRef.path)
                    }
                    throw error
                }
        )
    }

    suspend fun ensureDefaultDeskConfig(userId: String): Result<Unit> {
        var docPath = "users/$userId/settings/$CONFIG_DOC_ID"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch" }
            val docRef = db.collection("users").document(uid)
                .collection("settings").document(CONFIG_DOC_ID)
            docPath = docRef.path
            val snap = docRef.get().await()
            if (!snap.exists()) {
                val defaultConfig = DeskConfig(userId = uid)
                docRef.set(defaultConfig.toCreateMap(uid)).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateDeskConfig(
        userId: String,
        executionMode: ExecutionMode,
        paperCashUsdt: Double,
        maxPositionPct: Double,
        maxRiskPerTradePct: Double,
        dailyLossLimitUsd: Double,
        maxOpenPositions: Int,
        watchedPairs: List<String>,
        deskDirective: String
    ): Result<Unit> {
        var docPath = "users/$userId/settings/$CONFIG_DOC_ID"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch" }
            val docRef = db.collection("users").document(uid)
                .collection("settings").document(CONFIG_DOC_ID)
            docPath = docRef.path

            val safePairs = watchedPairs
                .map { it.trim().uppercase() }
                .filter { it.length in 3..20 }
                .distinct()
                .take(15)
                .ifEmpty { DEFAULT_WATCHED_PAIRS }

            val safeDirective = deskDirective.trim().take(4000).ifBlank { DEFAULT_DESK_DIRECTIVE }
            val updates = mapOf(
                "executionMode" to executionMode.wireValue,
                "paperCashUsdt" to paperCashUsdt.coerceIn(0.0, 100_000_000.0),
                "maxPositionPct" to maxPositionPct.coerceIn(1.0, 100.0),
                "maxRiskPerTradePct" to maxRiskPerTradePct.coerceIn(0.1, 25.0),
                "dailyLossLimitUsd" to dailyLossLimitUsd.coerceIn(10.0, 10_000_000.0),
                "maxOpenPositions" to maxOpenPositions.coerceIn(1, 20),
                "watchedPairs" to safePairs,
                "deskDirective" to safeDirective,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(updates).await()
            } else {
                val created = DeskConfig(
                    userId = uid,
                    executionMode = executionMode.wireValue,
                    paperCashUsdt = paperCashUsdt.coerceIn(0.0, 100_000_000.0),
                    maxPositionPct = maxPositionPct.coerceIn(1.0, 100.0),
                    maxRiskPerTradePct = maxRiskPerTradePct.coerceIn(0.1, 25.0),
                    dailyLossLimitUsd = dailyLossLimitUsd.coerceIn(10.0, 10_000_000.0),
                    maxOpenPositions = maxOpenPositions.coerceIn(1, 20),
                    watchedPairs = safePairs,
                    deskDirective = safeDirective
                )
                docRef.set(created.toCreateMap(uid)).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    fun observePositions(userId: String): Flow<List<TradePosition>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Signed-in user mismatch" }
        val colRef = db.collection("users").document(uid).collection("positions")
        emitAll(
            colRef.orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        TradePosition::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, colRef.path)
                    }
                    throw error
                }
        )
    }

    fun observeTradeLogs(userId: String): Flow<List<TradeLog>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Signed-in user mismatch" }
        val colRef = db.collection("users").document(uid).collection("tradeLogs")
        emitAll(
            colRef.orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        TradeLog::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, colRef.path)
                    }
                    throw error
                }
        )
    }

    /**
     * LOGGER creates an immutable trade audit record. Returns the new document ID.
     * Missing logs = no trade: EXECUTOR relies on this succeeding before committing fills.
     */
    suspend fun createTradeLog(userId: String, log: TradeLog): Result<String> {
        var docPath = "users/$userId/tradeLogs"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch" }
            val docRef = db.collection("users").document(uid).collection("tradeLogs").document()
            docPath = docRef.path
            docRef.set(log.toCreateMap(uid)).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun createPositionAndDebitCash(
        userId: String,
        position: TradePosition,
        updatedPaperCashUsdt: Double?
    ): Result<String> {
        var docPath = "users/$userId/positions"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch" }
            val posRef = db.collection("users").document(uid).collection("positions").document()
            docPath = posRef.path

            val batch = db.batch()
            batch.set(posRef, position.toCreateMap(uid))

            if (updatedPaperCashUsdt != null) {
                val configRef = db.collection("users").document(uid)
                    .collection("settings").document(CONFIG_DOC_ID)
                batch.update(
                    configRef,
                    mapOf(
                        "paperCashUsdt" to updatedPaperCashUsdt.coerceAtLeast(0.0),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            batch.commit().await()
            Result.success(posRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun closePositionAndLog(
        userId: String,
        position: TradePosition,
        exitPrice: Double,
        closeStatus: String,
        realizedPnlUsd: Double,
        updatedPaperCashUsdt: Double?,
        closeReport: String
    ): Result<Unit> {
        var docPath = "users/$userId/positions/${position.id}"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch" }
            require(position.id.isNotBlank()) { "Position ID cannot be blank" }
            require(exitPrice > 0.0) { "Exit price must be positive" }
            require(closeStatus in listOf("CLOSED_TP", "CLOSED_SL", "CLOSED_MANUAL")) {
                "Invalid close status: $closeStatus"
            }

            val posRef = db.collection("users").document(uid)
                .collection("positions").document(position.id)
            docPath = posRef.path

            val batch = db.batch()
            batch.update(
                posRef,
                mapOf(
                    "status" to closeStatus,
                    "exitPrice" to exitPrice,
                    "realizedPnlUsd" to realizedPnlUsd,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )

            if (position.tradeLogId.isNotBlank()) {
                val logRef = db.collection("users").document(uid)
                    .collection("tradeLogs").document(position.tradeLogId)
                val logSnap = logRef.get().await()
                if (logSnap.exists() && logSnap.getString("status") == "OPEN") {
                    batch.update(
                        logRef,
                        mapOf(
                            "status" to "CLOSED",
                            "exitPrice" to exitPrice,
                            "realizedPnlUsd" to realizedPnlUsd,
                            "executorReport" to closeReport.take(1500),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
            }

            if (updatedPaperCashUsdt != null) {
                val configRef = db.collection("users").document(uid)
                    .collection("settings").document(CONFIG_DOC_ID)
                batch.update(
                    configRef,
                    mapOf(
                        "paperCashUsdt" to updatedPaperCashUsdt.coerceAtLeast(0.0),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }

            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }
}
