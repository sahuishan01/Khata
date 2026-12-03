package com.khata.app.ui.navigation

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.khata.app.sms.isComplete
import com.khata.app.ui.accounts.AccountsScreen
import com.khata.app.ui.addtxn.AddTransactionScreen
import com.khata.app.ui.admin.AdminUsersScreen
import com.khata.app.ui.analytics.AnalyticsScreen
import com.khata.app.ui.auth.LoginScreen
import com.khata.app.ui.auth.ResetPasswordScreen
import com.khata.app.ui.auth.SetupScreen
import com.khata.app.ui.budgets.BudgetsScreen
import com.khata.app.ui.categories.CategoriesScreen
import com.khata.app.ui.chat.ChatScreen
import com.khata.app.ui.dashboard.DashboardScreen
import com.khata.app.ui.debug.DebugScreen
import com.khata.app.ui.more.MoreItem
import com.khata.app.ui.more.MoreScreen
import com.khata.app.ui.portfolio.PortfolioScreen
import com.khata.app.ui.profile.ProfileScreen
import com.khata.app.ui.rules.RulesScreen
import com.khata.app.ui.theme.ThemeManager
import com.khata.app.ui.theme.KhataColors
import androidx.compose.material.icons.outlined.*
import com.khata.app.ui.transactions.TransactionsScreen
import com.khata.app.ui.upload.CombinedUploadScreen
import com.khata.app.viewmodel.MainViewModel
import com.khata.app.viewmodel.TxnFilter
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.khata.app.ui.components.shared.DeviceSyncStatus
import com.khata.app.data.SyncUiState
import com.khata.app.shortcuts.ShortcutAction
import com.khata.app.shortcuts.ShortcutSettingsScreen
import com.khata.app.shortcuts.resolveShortcutNavigation

sealed class Screen(val route: String, val label: String = "", val icon: @Composable () -> Unit = {}) {
    data object Setup : Screen("setup")
    data object Login : Screen("login")
    data object Dashboard : Screen("dashboard", "Dashboard", { Icon(Icons.Outlined.Dashboard, contentDescription = null) })
    data object Transactions : Screen("transactions", "Transactions", { Icon(Icons.Outlined.ReceiptLong, contentDescription = null) })
    data object Chat : Screen("chat", "Ask Claude", { Icon(Icons.Default.Chat, contentDescription = null) })
    data object Upload : Screen("upload", "Add", { Icon(Icons.Outlined.AddCircleOutline, contentDescription = null) })
    data object Analytics : Screen("analytics", "Analytics", { Icon(Icons.Default.Analytics, contentDescription = null) })
    data object AdminUsers : Screen("admin_users")
    data object ResetPassword : Screen("reset_password")
    data object AddTransaction : Screen("add", "Add", { Icon(Icons.Default.AddCircle, contentDescription = null) })
    data object Accounts : Screen("accounts", "Accounts", { Icon(Icons.Default.AccountBalance, contentDescription = null) })
    data object Budgets : Screen("budgets", "Budgets", { Icon(Icons.Default.Savings, contentDescription = null) })
    data object Portfolio : Screen("portfolio", "Net Worth", { Icon(Icons.Default.MonetizationOn, contentDescription = null) })
    data object Rules : Screen("rules")
    data object Categories : Screen("categories", "Categories", { Icon(Icons.Default.Label, contentDescription = null) })
    data object Profile : Screen("profile", "Settings", { Icon(Icons.Outlined.Settings, contentDescription = null) })
    data object More : Screen("more", "More", { Icon(Icons.Outlined.Apps, contentDescription = null) })
    data object Debug : Screen("debug")
    data object Shortcuts : Screen("shortcuts")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KhataNavHost(themeManager: ThemeManager, pendingShortcut: ShortcutAction? = null, onShortcutConsumed: () -> Unit = {}) {
    val navController = rememberNavController()
    val viewModel: MainViewModel = hiltViewModel()
    val authState by viewModel.authState.collectAsState()
    val dashboardState by viewModel.dashboardState.collectAsState()
    val txnState by viewModel.txnState.collectAsState()
    val chatState by viewModel.chatState.collectAsState()
    val usersState by viewModel.usersState.collectAsState()
    val accountsState by viewModel.accountsState.collectAsState()
    val rulesState by viewModel.rulesState.collectAsState()
    val budgetsState by viewModel.budgetsState.collectAsState()
    val portfolioState by viewModel.portfolioState.collectAsState()
    val categoriesState by viewModel.categoriesState.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val deviceSyncState by viewModel.deviceSyncState.collectAsState()
    val pendingSyncCount by viewModel.pendingSyncCount.collectAsState()
    val lastDeviceSync by viewModel.lastDeviceSync.collectAsState()
    val smsProgress by viewModel.smsProgress.collectAsState()
    val smsDecisionJobs by viewModel.smsDecisionJobs.collectAsState()
    val smsDecisionSummary by viewModel.smsDecisionSummary.collectAsState()
    val smsDecisionStatus: @Composable () -> Unit = {
        com.khata.app.ui.upload.SmsClassificationStatus(smsDecisionSummary,viewModel::retrySmsProcessing,smsProgress.running)
        com.khata.app.ui.upload.SmsDecisionReview(smsDecisionJobs,viewModel::retrySmsReview,viewModel::ignoreSmsReview,viewModel::resolveSmsReview)
    }
    val serverUrl by viewModel.serverUrl.collectAsState()
    val deviceSyncStatus: @Composable () -> Unit = {
        DeviceSyncStatus(pendingSyncCount, deviceSyncState, serverUrl, lastDeviceSync, smsProgress.running) { viewModel.retryDeviceSync() }
    }

    val isDark by themeManager.isDarkFlow.collectAsState(initial = false)
    var blurMode by remember { mutableStateOf(true) }
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val scope = rememberCoroutineScope()

    val bottomNavItems = listOf(Screen.Dashboard, Screen.Transactions, Screen.Upload, Screen.More, Screen.Profile)
    val drawerItems = listOf(Screen.Chat, Screen.Accounts, Screen.Rules, Screen.Budgets, Screen.Portfolio, Screen.AdminUsers, Screen.Categories, Screen.ResetPassword)
    val showBottomBar = authState.isLoggedIn && currentDestination?.route != null && bottomNavItems.any { currentDestination?.route?.startsWith(it.route) == true }

    var uploadResult by remember { mutableStateOf<String?>(null) }
    var autoOpenCompare by remember { mutableStateOf(true) }
    val uploadReview by viewModel.uploadReview.collectAsState()
    var pdfPasswordPrompt by remember { mutableStateOf(false) }
    var pdfPasswordWrong by remember { mutableStateOf(false) }

    LaunchedEffect(uploadResult) {
        when (uploadResult) {
            "PASSWORD_REQUIRED" -> { pdfPasswordPrompt = true; pdfPasswordWrong = false }
            "PASSWORD_INCORRECT" -> { pdfPasswordPrompt = true; pdfPasswordWrong = true }
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? -> uri?.let { viewModel.uploadStatement(context, it, autoOpenCompare = autoOpenCompare) { r -> uploadResult = r } } }

    if (pdfPasswordPrompt) {
        var pw by remember { mutableStateOf("") }
        var save by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { pdfPasswordPrompt = false; uploadResult = null },
            title = { Text("Password required") },
            text = {
                Column {
                    Text("This statement PDF is protected. Enter its password.", fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = pw, onValueChange = { pw = it }, singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        placeholder = { Text("Password") }, modifier = Modifier.fillMaxWidth(),
                    )
                    if (pdfPasswordWrong) {
                        Spacer(Modifier.height(4.dp))
                        Text("Incorrect password — try again.", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = save, onCheckedChange = { save = it })
                        Text("Save for future statements", fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = pw.isNotBlank(), onClick = {
                    pdfPasswordPrompt = false
                    val uri = viewModel.lastUploadUri
                    if (uri != null) viewModel.uploadStatement(context, uri, pw, save, autoOpenCompare) { r -> uploadResult = r }
                }) { Text("Unlock") }
            },
            dismissButton = { TextButton(onClick = { pdfPasswordPrompt = false; uploadResult = null }) { Text("Cancel") } },
        )
    }

    LaunchedEffect(Unit) { viewModel.checkAuth() }

    LaunchedEffect(lifecycleOwner, authState.isLoggedIn, authState.mustResetPassword, serverUrl) {
        if (authState.isLoggedIn && !authState.mustResetPassword) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var first = true
                while (isActive) {
                    viewModel.syncPendingTransactions(force = first)
                    first = false
                    delay(30_000)
                }
            }
        }
    }

    if (authState.isChecking) { SplashScreen(); return }

    LaunchedEffect(authState.isLoggedIn, authState.setupRequired, authState.mustResetPassword, pendingShortcut) {
        val next = resolveShortcutNavigation(authState.isLoggedIn, authState.setupRequired,
            authState.mustResetPassword, navController.currentDestination?.route, pendingShortcut)
        if (next != null) {
            if (next.resetStack && next.consumeShortcut) {
                // Back from a shortcut returns to the dashboard, never to the login form.
                navController.navigate(Screen.Dashboard.route) { popUpTo(0) { inclusive = true } }
            }
            navController.navigate(next.route) {
                if (next.resetStack && !next.consumeShortcut) popUpTo(0) { inclusive = true }
                else popUpTo(Screen.Dashboard.route) { inclusive = false }
                launchSingleTop = true
            }
            if (next.consumeShortcut) onShortcutConsumed()
        }
    }

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                Column {
                HorizontalDivider(color = KhataColors.hairline, thickness = 1.dp)
                NavigationBar(containerColor = KhataColors.bg, tonalElevation = 0.dp) {
                    bottomNavItems.forEach { screen ->
                        NavigationBarItem(
                            icon = screen.icon, label = { Text(screen.label, fontSize = 12.sp, maxLines = 1, softWrap = false) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = KhataColors.brand,
                                selectedTextColor = KhataColors.text,
                                indicatorColor = KhataColors.brandSoft,
                                unselectedIconColor = KhataColors.textMuted,
                                unselectedTextColor = KhataColors.textMuted,
                            ),
                            selected = currentDestination?.route?.startsWith(screen.route) == true,
                            onClick = { navController.navigate(screen.route) { popUpTo(navController.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true } }
                        )
                    }
                }
                }
            }
        },
        containerColor = KhataColors.bg,
    ) { innerPadding ->
        NavHost(navController = navController, startDestination = Screen.Setup.route, modifier = Modifier.padding(innerPadding),
            enterTransition = { fadeIn(animationSpec = tween(150)) },
            exitTransition = { fadeOut(animationSpec = tween(150)) },
            popEnterTransition = { fadeIn(animationSpec = tween(150)) },
            popExitTransition = { fadeOut(animationSpec = tween(150)) }) {
            composable(Screen.Setup.route) {
                val serverUrl by viewModel.serverUrl.collectAsState()
                SetupScreen(isLoading = authState.isLoading, error = authState.error, serverUrl = serverUrl, onServerUrlChange = { viewModel.updateServerUrl(it) }, onSetup = { e, p -> viewModel.setup(e, p) })
            }
            composable(Screen.Login.route) {
                val serverUrl by viewModel.serverUrl.collectAsState()
                LoginScreen(isLoading = authState.isLoading, error = authState.error, serverUrl = serverUrl, onServerUrlChange = { viewModel.updateServerUrl(it) }, onLogin = { e, p -> viewModel.login(e, p) })
            }

            composable(Screen.Dashboard.route) { DashboardScreen(stats = dashboardState.stats, analysis = dashboardState.analysis, isLoading = dashboardState.isLoading, error = dashboardState.error, blurMode = blurMode, onRefresh = { viewModel.refreshDashboard() }, onNavigateToTransactions = { cat ->
                viewModel.updateTxnFilter(TxnFilter(category = cat))
                navController.navigate(Screen.Transactions.route)
            }) }

            composable(Screen.Upload.route) {
                CombinedUploadScreen(
                    resultMessage = uploadResult?.takeUnless { it.startsWith("PASSWORD_") },
                    onPickFile = { filePickerLauncher.launch("*/*") },
                    onClearResult = { uploadResult = null; viewModel.dismissUploadReview() },
                    onClearAllData = { viewModel.clearAllData { msg -> uploadResult = msg } },
                    onAddTxn = { viewModel.createTxn(it) },
                    onSaveGmail = { req, cb -> viewModel.saveEmailConfig(req, cb) },
                    onLoadGmailConfig = { cb -> viewModel.loadEmailConfig(cb) },
                    onLoadLatestRun = { cb -> viewModel.latestEmailRun(cb) },
                    onSyncNow = { cb -> viewModel.startEmailSync(cb) },
                    onScanSms = { cb -> viewModel.scanSmsInbox(context, cb) },
                    smsProgress = smsProgress,
                    deviceSyncStatus = deviceSyncStatus,
                    smsDecisionStatus = smsDecisionStatus,
                    autoOpenCompare = autoOpenCompare,
                    onToggleAutoOpenCompare = { autoOpenCompare = it },
                    uploadReview = uploadReview,
                    onMarkCompareOpened = { viewModel.markUploadCompareOpened() },
                    onToggleUploadTransfer = { idx, id, isTransfer -> viewModel.toggleUploadTxnTransfer(idx, id, isTransfer) },
                    onEditUploadTxn = { idx, id, d, desc, amt, dir -> viewModel.editUploadTxn(idx, id, d, desc, amt, dir) },
                    onDeleteUploadTxn = { idx, id -> viewModel.deleteUploadTxn(idx, id) },
                )
            }

            composable(Screen.Transactions.route) {
                val filterState by viewModel.txnFilterState.collectAsState()
                val lastExcludedDuplicateId by viewModel.lastExcludedDuplicateId.collectAsState()
                TransactionsScreen(
                    txnState = txnState.txns,
                    deviceSyncStatus = {
                        if (!smsDecisionSummary.isComplete() || smsProgress.running) {
                            com.khata.app.ui.upload.SmsClassificationStatus(smsDecisionSummary,viewModel::retrySmsProcessing,smsProgress.running)
                        }
                        if (pendingSyncCount > 0 || deviceSyncState is SyncUiState.Error || deviceSyncState is SyncUiState.Conflicts) deviceSyncStatus()
                    },
                    categories = txnState.categories,
                    isLoading = txnState.isLoading,
                    error = txnState.error,
                    isLoadingMore = txnState.isLoadingMore,
                    hasMore = txnState.hasMore,
                    moreError = txnState.moreError,
                    onLoadMore = viewModel::loadMoreTransactions,
                    filter = filterState,
                    onFilterChange = viewModel::updateTxnFilter,
                    lastExcludedDuplicateId = lastExcludedDuplicateId,
                    onExcludeDuplicate = viewModel::excludeDuplicate,
                    onDeleteTransaction = viewModel::deleteTransaction,
                    onRestoreDuplicate = viewModel::restoreDuplicate,
                    onLoad = { s, d, c, f, t, p ->
                        viewModel.loadTransactions(s, d, c, f, t, p)
                    },
                    onToggleTransfer = { id, v -> viewModel.toggleTransfer(id, v) },
                    onUpdateNotes = { id, n -> viewModel.updateNotes(id, n) },
                    onUpdateTransaction = viewModel::updateTransaction,
                    onUpdateCategory = { id, cat -> viewModel.updateCategory(id, cat) }
                )
            }

            composable(Screen.Chat.route) { ChatScreen(messages = chatState.messages, isLoading = chatState.isLoading, error = chatState.error, onLoad = { viewModel.loadChatHistory() }, onSend = { q -> viewModel.sendChatMessage(q) }) }

            composable(Screen.Analytics.route) { AnalyticsScreen(stats = dashboardState.stats, analysis = dashboardState.analysis, isLoading = dashboardState.isLoading, onRefresh = { viewModel.refreshDashboard() }, onNavigateToDetail = { key, value ->
                when (key) {
                    "category" -> { viewModel.updateTxnFilter(TxnFilter(category = value)); navController.navigate(Screen.Transactions.route) }
                    "month" -> {
                        val from = "$value-01"
                        val lastDay = try { java.time.YearMonth.parse(value).lengthOfMonth() } catch (_: Exception) { 28 }
                        val to = "$value-$lastDay"
                        viewModel.updateTxnFilter(TxnFilter(from = from, to = to, preset = 5))
                        navController.navigate(Screen.Transactions.route)
                    }
                    "payee" -> { viewModel.updateTxnFilter(TxnFilter(search = value)); navController.navigate(Screen.Transactions.route) }
                    "all" -> { viewModel.updateTxnFilter(TxnFilter(preset = 0)); navController.navigate(Screen.Transactions.route) }
                    else -> { navController.navigate(Screen.Transactions.route) }
                }
            }) }

            composable(Screen.AddTransaction.route) {
                var saving by remember { mutableStateOf(false) }
                var saveError by remember { mutableStateOf<String?>(null) }
                AddTransactionScreen(isLoading = saving, error = saveError, onAdd = { request ->
                    saving = true
                    saveError = null
                    viewModel.createTxn(request) { error ->
                        saving = false
                        saveError = error
                        if (error == null && navController.currentDestination?.route == Screen.AddTransaction.route) navController.navigate(Screen.Transactions.route) {
                            popUpTo(Screen.AddTransaction.route) { inclusive = true }
                            launchSingleTop = true
                        }
                    }
                }, onBack = { navController.popBackStack() })
            }

            composable(Screen.Accounts.route) { AccountsScreen(accounts = accountsState.accounts, isLoading = accountsState.isLoading, error = accountsState.error, blurMode = blurMode, onLoad = { viewModel.loadAccounts() }, onCreate = { l, i -> viewModel.createAccount(l, i) }, onDelete = { id -> viewModel.deleteAccount(id) }) }

            composable(Screen.Rules.route) { RulesScreen(rules = rulesState.rules, isLoading = rulesState.isLoading, error = rulesState.error, onLoad = { viewModel.loadRules() }, onCreate = { p, c -> viewModel.createRule(p, c) }, onDelete = { id -> viewModel.deleteRule(id) }, onApply = { viewModel.applyRules() }) }

            composable(Screen.Budgets.route) { BudgetsScreen(budgets = budgetsState.budgets, status = budgetsState.status, isLoading = budgetsState.isLoading, error = budgetsState.error, onLoad = { viewModel.loadBudgets() }, onCreate = { c, l -> viewModel.createBudget(c, l) }, onDelete = { id -> viewModel.deleteBudget(id) }) }

            composable(Screen.Portfolio.route) { PortfolioScreen(snapshot = portfolioState.snapshot, isLoading = portfolioState.isLoading, error = portfolioState.error, onLoad = { viewModel.loadPortfolio() }, onCreateAsset = { n, t, v -> viewModel.createAsset(n, t, v) }, onDeleteAsset = { id -> viewModel.deleteAsset(id) }, onCreateLiability = { n, t, v -> viewModel.createLiability(n, t, v) }, onDeleteLiability = { id -> viewModel.deleteLiability(id) }) }

            composable(Screen.Categories.route) { CategoriesScreen(categories = categoriesState.list, isLoading = categoriesState.isLoading, error = categoriesState.error, onLoad = { viewModel.loadCategories() }, onCreate = { n, t, c, d -> viewModel.createCategory(n, t, c, d) }, onDelete = { id -> viewModel.deleteCategory(id) }) }

            composable(Screen.Profile.route) {
                val serverUrl by viewModel.serverUrl.collectAsState()
                ProfileScreen(user = authState.user, isDark = isDark, onToggleDark = { scope.launch { themeManager.setDark(!isDark) } }, blurMode = blurMode, onToggleBlur = { blurMode = !blurMode }, serverUrl = serverUrl, onServerUrlChange = { viewModel.updateServerUrl(it) }, onResetPassword = { navController.navigate(Screen.ResetPassword.route) }, onClearAllData = { viewModel.clearAllData { msg -> } }, onUpdateEmail = { email -> viewModel.updateEmail(email) }, onLogout = { viewModel.logout() })
            }

            composable(Screen.More.route) { MoreScreen(items = listOf(
                MoreItem("Widgets & shortcuts", Screen.Shortcuts.route) { Icon(Icons.Default.Widgets, contentDescription = null, modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary) },
                MoreItem("Analytics", Screen.Analytics.route) { Icon(Icons.Default.Analytics, contentDescription = null, modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary) },
                MoreItem("Chat", Screen.Chat.route) { Icon(Icons.Default.Chat, contentDescription = null, modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary) },
                MoreItem("Accounts", Screen.Accounts.route) { Icon(Icons.Default.AccountBalance, contentDescription = null, modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary) },
                MoreItem("Rules", Screen.Rules.route) { Icon(Icons.Default.Tag, contentDescription = null, modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary) },
                MoreItem("Budgets", Screen.Budgets.route) { Icon(Icons.Default.Savings, contentDescription = null, modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary) },
                MoreItem("Portfolio", Screen.Portfolio.route) { Icon(Icons.Default.MonetizationOn, contentDescription = null, modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary) },
                MoreItem("Categories", Screen.Categories.route) { Icon(Icons.Default.Label, contentDescription = null, modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary) },
                MoreItem("Users", Screen.AdminUsers.route) { Icon(Icons.Default.People, contentDescription = null, modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary) },
                MoreItem("Debug & Logs", Screen.Debug.route) { Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary) },
            ), onNavigate = { route -> navController.navigate(route) }) }

            composable(Screen.AdminUsers.route) { AdminUsersScreen(users = usersState.users, isLoading = usersState.isLoading, error = usersState.error, success = usersState.success, onLoad = { viewModel.loadUsers() }, onCreateUser = { e, p -> viewModel.createUser(e, p) }, onDeleteUser = { id -> viewModel.deleteUser(id) }) }

            composable(Screen.ResetPassword.route) { ResetPasswordScreen(isLoading = authState.isLoading, error = authState.error, onReset = { c, n -> viewModel.resetPassword(c, n) { navController.navigate(Screen.Dashboard.route) { popUpTo(0) { inclusive = true } } } }, onBack = { navController.popBackStack() }) }
            composable(Screen.Debug.route) { DebugScreen(onBack = { navController.popBackStack() }) }
            composable(Screen.Shortcuts.route) { ShortcutSettingsScreen(onBack = { navController.popBackStack() }) }
        }
    }
}

@Composable
private fun SplashScreen() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            com.khata.app.ui.components.shared.KhataMark(size = 64.dp)
            Spacer(Modifier.height(16.dp)); Text("Khata", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
            Spacer(Modifier.height(24.dp)); CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun UploadScreen(isDark: Boolean, onToggleDark: () -> Unit, resultMessage: String?, onPickFile: () -> Unit, onClearResult: () -> Unit, onClearAllData: () -> Unit) {
    var showClearDialog by remember { mutableStateOf(false) }
    if (showClearDialog) { AlertDialog(onDismissRequest = { showClearDialog = false }, title = { Text("Clear All Data?") }, text = { Text("This action cannot be undone.") }, confirmButton = { TextButton(onClick = { showClearDialog = false; onClearAllData() }) { Text("Clear", color = MaterialTheme.colorScheme.error) } }, dismissButton = { TextButton(onClick = { showClearDialog = false }) { Text("Cancel") } }) }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column { Text("Upload Statement", style = MaterialTheme.typography.headlineSmall); Text("CSV or Excel", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            IconButton(onClick = onToggleDark) { Icon(if (isDark) Icons.Default.LightMode else Icons.Default.DarkMode, contentDescription = "Theme") }
        }
        Surface(onClick = onPickFile, modifier = Modifier.fillMaxWidth().height(180.dp), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) { Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) { Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.height(12.dp)); Text("Tap to select"); Text("CSV, XLS, XLSX, PDF", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        OutlinedButton(onClick = { showClearDialog = true }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Icon(Icons.Default.DeleteForever, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Clear All Data") }
        Spacer(Modifier.weight(1f))
        resultMessage?.let { msg -> Surface(shape = MaterialTheme.shapes.medium, color = if (msg.startsWith("Error")) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer) { Text(msg, modifier = Modifier.padding(12.dp), fontSize = 13.sp) }; if (!msg.startsWith("Error")) { Spacer(Modifier.height(4.dp)); TextButton(onClick = onClearResult) { Text("Dismiss") } } }
    }
}
