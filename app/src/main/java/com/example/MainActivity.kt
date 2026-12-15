package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ai.SixAgentTradingEngine
import com.example.core.BinanceSecretsStore
import com.example.core.configureAppCheck
import com.example.data.BinanceRepository
import com.example.data.DeskFirestoreRepository
import com.example.model.DeskConfig
import com.example.ui.auth.AuthScreen
import com.example.ui.auth.signOut
import com.example.ui.screens.AuditLogScreen
import com.example.ui.screens.DeskScreen
import com.example.ui.screens.PortfolioScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.SentinelDeskTheme
import com.example.ui.viewmodel.DeskUiState
import com.example.ui.viewmodel.DeskViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore

private const val ROUTE_PORTFOLIO = "portfolio"
private const val ROUTE_DESK = "desk"
private const val ROUTE_LEDGER = "ledger"
private const val ROUTE_CONFIG = "config"

private data class DeskNavItem(
    val route: String,
    val label: String,
    val icon: ImageVector
)

private val DESK_NAV_ITEMS = listOf(
    DeskNavItem(ROUTE_PORTFOLIO, "Portfolio", Icons.Default.AccountBalanceWallet),
    DeskNavItem(ROUTE_DESK, "6-Agent Desk", Icons.Default.Hub),
    DeskNavItem(ROUTE_LEDGER, "Audit Log", Icons.Default.History),
    DeskNavItem(ROUTE_CONFIG, "Config", Icons.Default.Tune)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure App Check with launch intent before any UI, ViewModel, or Firebase operations
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            SentinelDeskTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    AppNavigation()
                }
            }
        }
    }
}

@Composable
fun AppNavigation() {
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    val user = currentUser
    if (user == null) {
        AuthScreen(onAuthSuccess = { currentUser = Firebase.auth.currentUser })
    } else {
        key(user.uid) {
            SentinelDeskMainShell(
                currentUserId = user.uid,
                userEmail = user.email
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SentinelDeskMainShell(
    currentUserId: String,
    userEmail: String?
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember { CredentialManager.create(context) }
    val snackbarHostState = remember { SnackbarHostState() }

    val viewModel: DeskViewModel = viewModel(
        key = currentUserId,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                val firestoreRepo = DeskFirestoreRepository(db)
                val binanceRepo = BinanceRepository()
                val secretsStore = BinanceSecretsStore(app)
                val engine = SixAgentTradingEngine(binanceRepo, firestoreRepo)
                DeskViewModel(
                    firestoreRepo = firestoreRepo,
                    binanceRepo = binanceRepo,
                    secretsStore = secretsStore,
                    tradingEngine = engine,
                    currentUserId = currentUserId
                )
            }
        }
    )

    val configState by viewModel.deskConfigState.collectAsStateWithLifecycle()
    val positionsState by viewModel.positionsState.collectAsStateWithLifecycle()
    val logsState by viewModel.tradeLogsState.collectAsStateWithLifecycle()
    val tickers by viewModel.tickersState.collectAsStateWithLifecycle()
    val portfolio by viewModel.portfolioSummary.collectAsStateWithLifecycle()
    val marketDetail by viewModel.marketDetail.collectAsStateWithLifecycle()
    val pipelineState by viewModel.pipelineState.collectAsStateWithLifecycle()
    val credentials by viewModel.binanceCredentials.collectAsStateWithLifecycle()
    val verification by viewModel.securityVerification.collectAsStateWithLifecycle()
    val binanceStatus by viewModel.binanceStatusMessage.collectAsStateWithLifecycle()
    val actionNotice by viewModel.actionNotice.collectAsStateWithLifecycle()

    LaunchedEffect(actionNotice) {
        val msg = actionNotice
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.dismissNotice()
        }
    }

    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: ROUTE_PORTFOLIO

    val config = (configState as? DeskUiState.Success)?.data ?: DeskConfig(userId = currentUserId)
    val allPositions = (positionsState as? DeskUiState.Success)?.data ?: emptyList()
    val openPositions = remember(allPositions) { allPositions.filter { it.status == "OPEN" } }
    val tradeLogs = (logsState as? DeskUiState.Success)?.data ?: emptyList()

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ShowChart,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "  SENTINEL DESK",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            },
            bottomBar = {
                if (!useNavRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        DESK_NAV_ITEMS.forEach { item ->
                            val selected = currentRoute == item.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(item.route) {
                                        popUpTo(navController.graph.startDestinationId) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = {
                                    Icon(imageVector = item.icon, contentDescription = item.label)
                                },
                                label = { Text(item.label, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag("nav_${item.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        DESK_NAV_ITEMS.forEach { item ->
                            val selected = currentRoute == item.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(item.route) {
                                        popUpTo(navController.graph.startDestinationId) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = {
                                    Icon(imageVector = item.icon, contentDescription = item.label)
                                },
                                label = { Text(item.label, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.testTag("rail_${item.route}")
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    val errorMsg = (configState as? DeskUiState.Error)?.message
                        ?: (positionsState as? DeskUiState.Error)?.message
                        ?: (logsState as? DeskUiState.Error)?.message

                    if (configState is DeskUiState.Loading && tickers.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else if (errorMsg != null) {
                        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            Text(
                                text = errorMsg,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    } else {
                        NavHost(
                            navController = navController,
                            startDestination = ROUTE_PORTFOLIO,
                            modifier = Modifier.widthIn(max = 860.dp).fillMaxSize()
                        ) {
                            composable(ROUTE_PORTFOLIO) {
                                PortfolioScreen(
                                    config = config,
                                    portfolio = portfolio,
                                    openPositions = openPositions,
                                    tickers = tickers,
                                    marketDetail = marketDetail,
                                    onSelectSymbol = { sym -> viewModel.loadMarketDetail(sym) },
                                    onIntervalChange = { iv -> viewModel.loadMarketDetail(marketDetail.symbol, iv) },
                                    onRunDeskOnSymbol = { sym ->
                                        navController.navigate(ROUTE_DESK) {
                                            popUpTo(navController.graph.startDestinationId) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                        viewModel.runSixAgentDesk(sym)
                                    },
                                    onClosePosition = { pos -> viewModel.closePositionManually(pos) },
                                    onRefreshBinance = { viewModel.refreshBinanceBalances() }
                                )
                            }

                            composable(ROUTE_DESK) {
                                DeskScreen(
                                    config = config,
                                    pipelineState = pipelineState,
                                    onRunPipeline = { target -> viewModel.runSixAgentDesk(target) },
                                    onSaveDirective = { directive -> viewModel.saveDeskDirective(directive) },
                                    credentials = credentials,
                                    verification = verification
                                )
                            }

                            composable(ROUTE_LEDGER) {
                                AuditLogScreen(tradeLogs = tradeLogs)
                            }

                            composable(ROUTE_CONFIG) {
                                SettingsScreen(
                                    config = config,
                                    credentials = credentials,
                                    verification = verification,
                                    binanceStatusMessage = binanceStatus,
                                    userEmail = userEmail,
                                    onSaveRiskAndMode = { mode, maxPos, maxRisk, dailyLoss, maxOpen, pairs ->
                                        viewModel.saveRiskAndModeConfig(
                                            mode = mode,
                                            maxPositionPct = maxPos,
                                            maxRiskPerTradePct = maxRisk,
                                            dailyLossLimitUsd = dailyLoss,
                                            maxOpenPositions = maxOpen,
                                            watchedPairs = pairs
                                        )
                                    },
                                    onResetPaperCash = { viewModel.resetPaperCash(10_000.0) },
                                    onSaveAndTestBinance = { key, secret, testnet ->
                                        viewModel.saveAndTestBinanceKeys(key, secret, testnet)
                                    },
                                    onReverifyPermissions = { viewModel.reverifyBinancePermissions() },
                                    onSetTradingAuthorized = { authorized -> viewModel.setTradingAuthorized(authorized) },
                                    onClearBinance = { viewModel.clearBinanceKeys() },
                                    onSignOut = {
                                        signOut(
                                            credentialManager = credentialManager,
                                            scope = scope
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
