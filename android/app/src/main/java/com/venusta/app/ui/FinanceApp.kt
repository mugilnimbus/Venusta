package com.venusta.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.venusta.app.FinanceViewModel
import com.venusta.app.assistant.AssistantEntryDraft
import com.venusta.app.assistant.AssistantEntrySource
import com.venusta.app.data.TransactionType
import com.venusta.app.data.incomeCategories
import com.venusta.app.ledger.LedgerRecords
import com.venusta.app.ledger.availableExpenseCategories
import com.venusta.app.ledger.categoryHistoryExamples
import com.venusta.app.reports.ReportScopeType
import com.venusta.app.sync.VenustaLink
import com.venusta.app.ui.assistant.FinanceAssistantSheet
import com.venusta.app.ui.entry.AddMenuSheet
import com.venusta.app.ui.entry.AddTarget
import com.venusta.app.ui.entry.EditorContent
import com.venusta.app.ui.entry.LedgerEditors
import com.venusta.app.ui.entry.OpenEditor
import com.venusta.app.ui.entry.SelectItemDialog
import com.venusta.app.ui.entry.editorForCard
import com.venusta.app.ui.entry.editorForSaved
import com.venusta.app.ui.entry.investmentEditor
import com.venusta.app.ui.home.HomeScreen
import com.venusta.app.ui.invoice.InvoiceScannerSheet
import com.venusta.app.ui.settings.SettingsScreen
import com.venusta.app.ui.theme.VenustaTheme
import kotlinx.coroutines.launch

/** How often the open app pulls changes from the private server. */
private const val FOREGROUND_SYNC_INTERVAL_MS = 60_000L

enum class AppTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Default.Home),
    TRANSACTIONS("Activity", Icons.AutoMirrored.Filled.ReceiptLong),
    REPORTS("Reports", Icons.Default.BarChart),
    INVESTMENTS("Invest", Icons.Default.Assessment),
    GROUPS("Groups", Icons.Default.Groups),
    SETTINGS("Settings", Icons.Default.Settings)
}

@Composable
fun FinanceApp(viewModel: FinanceViewModel, incomingLink: VenustaLink? = null, onLinkConsumed: () -> Unit = {}) {
    CompositionLocalProvider(LocalEntryDraftStore provides viewModel.entryDrafts, LocalToday provides rememberToday()) {
        FinanceAppContent(viewModel, incomingLink, onLinkConsumed)
    }
}

@Composable
private fun FinanceAppContent(viewModel: FinanceViewModel, incomingLink: VenustaLink?, onLinkConsumed: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val localDataError by viewModel.localDataError.collectAsStateWithLifecycle()
    val assistantState by viewModel.assistantState.collectAsStateWithLifecycle()
    if (assistantState.busy) KeepScreenOn()
    VenustaTheme(state.baseTheme, state.colorTheme) {
        if (localDataError != null) {
            LocalDataRecoveryScreen(viewModel, localDataError.orEmpty())
            return@VenustaTheme
        }
        var tab by rememberSaveable { mutableStateOf(AppTab.HOME) }
        var addMenu by remember { mutableStateOf(false) }
        var editor by remember { mutableStateOf<OpenEditor?>(null) }
        var assistantScanReview by remember { mutableStateOf<AssistantEntryDraft?>(null) }
        fun edit(content: EditorContent?, id: String? = null) { editor = content?.let { OpenEditor(it, id) } }
        // Android may close Venusta while the camera or the file picker is open; the result then needs this sheet again.
        var scanInvoice by rememberSaveable { mutableStateOf(false) }
        var selectGroup by remember { mutableStateOf(false) }
        var selectExpenseSet by remember { mutableStateOf(false) }
        var selectedGroupId by rememberSaveable { mutableStateOf<String?>(null) }
        var scannedLink by remember { mutableStateOf<VenustaLink?>(null) }
        var requestedReportScope by remember { mutableStateOf<Pair<ReportScopeType, String?>?>(null) }
        var scanning by remember { mutableStateOf(false) }
        var assistantOpen by rememberSaveable { mutableStateOf(false) }
        val snackbarHostState = remember { SnackbarHostState() }
        val coroutineScope = rememberCoroutineScope()
        val activeLink = scannedLink ?: incomingLink
        val bottomDestinations = remember { AppTab.entries.filterNot { it == AppTab.SETTINGS } }

        LaunchedEffect(Unit) { viewModel.syncNow() }
        // M-14: say why a change in a locked month did nothing.
        val refused by viewModel.refusedChange.collectAsStateWithLifecycle()
        LaunchedEffect(refused) {
            refused?.let { snackbarHostState.showSnackbar(it, withDismissAction = true); viewModel.clearRefusedChange() }
        }
        // Other phones and group members change shared data too: pull when the app returns to the
        // foreground and once a minute while it stays there. Stops while the app is in the background.
        val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        LaunchedEffect(lifecycleOwner) {
            lifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                while (true) {
                    viewModel.refreshFromServer()
                    kotlinx.coroutines.delay(FOREGROUND_SYNC_INTERVAL_MS)
                }
            }
        }
        LaunchedEffect(activeLink) {
            if (activeLink != null) tab = AppTab.SETTINGS
        }
        LaunchedEffect(tab) { if (tab == AppTab.SETTINGS) assistantOpen = false }
        BackHandler(enabled = scanning) { scanning = false }
        BackHandler(enabled = !scanning && tab != AppTab.HOME) {
            tab = AppTab.HOME
            selectedGroupId = null
            requestedReportScope = null
        }

        val backdrop = rememberBackdropState()
        var sectionMenu by remember { mutableStateOf(false) }
        LaunchedEffect(assistantOpen) { if (assistantOpen) sectionMenu = false }
        // The Home bar stays under the chat while it fades in or out, so the two bars cross-fade in place.
        val assistantOpenedAt = remember(assistantOpen) { if (assistantOpen) android.os.SystemClock.uptimeMillis() else 0L }
        var openingDone by remember(assistantOpen) { mutableStateOf(false) }
        LaunchedEffect(assistantOpen) { if (assistantOpen) { kotlinx.coroutines.delay(480); openingDone = true } }
        val assistantOpening = assistantOpen && !openingDone && android.os.SystemClock.uptimeMillis() - assistantOpenedAt < 480
        var assistantFading by remember { mutableStateOf(false) }
        // Settings has its own close button, so the dock stays out of the way there.
        val showDock = (!assistantOpen || assistantOpening || assistantFading) && tab != AppTab.SETTINGS
        fun openTab(destination: AppTab) {
            tab = destination
            sectionMenu = false
            if (destination != AppTab.GROUPS) selectedGroupId = null
        }
        Box(Modifier.fillMaxSize()) {
            // Everything inside this box is what the glass dock blurs.
            Box(Modifier.fillMaxSize().backdropSource(backdrop)) {
                AuroraBackground()
                Scaffold(
                    containerColor = Color.Transparent,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                    // Content runs to the bottom edge, behind the dock and the gesture bar; lists add their own bottom space.
                    contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                    snackbarHost = { SnackbarHost(snackbarHostState, Modifier.padding(bottom = DockClearance)) }
                ) { padding ->
                when (tab) {
                AppTab.HOME -> HomeScreen(
                    state, Modifier.padding(padding), onAdd = { addMenu = true },
                    onSaveBudget = viewModel.edits.budgets::saveBudget, onDeleteBudget = viewModel.edits.budgets::deleteBudget,
                    onAddLoan = { edit(EditorContent.LoanPlan()) }, onEditLoan = { edit(EditorContent.LoanPlan(it), it.id) }, onDeleteLoan = viewModel.edits.loans::deleteLoan,
                    onRecordLoanPayment = { edit(EditorContent.Payment(it)) },
                    onAddScheduledPayment = { edit(EditorContent.Schedule()) },
                    onEditScheduledPayment = { edit(EditorContent.Schedule(it), it.id) },
                    onDeleteScheduledPayment = viewModel.edits.schedules::deleteScheduledPayment,
                    onMarkScheduledPaymentPaid = { id, date ->
                        viewModel.edits.schedules.markScheduledPaymentPaid(id, date)?.let { transactionId ->
                            coroutineScope.launch {
                                val result = snackbarHostState.showSnackbar(
                                    message = "Payment recorded",
                                    actionLabel = "Undo",
                                    withDismissAction = true,
                                    duration = SnackbarDuration.Long
                                )
                                if (result == SnackbarResult.ActionPerformed) viewModel.edits.entries.deleteTransaction(transactionId)
                            }
                        }
                    },
                    onOpenInvestments = { tab = AppTab.INVESTMENTS },
                    onOpenSettings = { tab = AppTab.SETTINGS },
                    onOpenActivity = { tab = AppTab.TRANSACTIONS }
                )
                AppTab.TRANSACTIONS -> TransactionsScreen(
                    state, Modifier.padding(padding), onAdd = { addMenu = true }, onDelete = viewModel.edits.entries::deleteTransaction,
                    onEdit = { edit(EditorContent.Entry(it), it.id) }, onDeleteTransfer = viewModel.edits.entries::deleteTransfer,
                    onEditTransfer = { edit(EditorContent.Transfer(it), it.id) },
                    onDeleteSharedEntry = viewModel.edits.groups::deleteSharedEntry,
                    onEditSharedEntry = { group, entry -> edit(EditorContent.Shared(group, entry), entry.id) },
                    onDeleteSettlement = viewModel.edits.groups::deleteSettlement,
                    onEditSettlement = { group, settlement -> edit(EditorContent.GroupSettlement(group, settlement), settlement.id) },
                    onDeleteLoan = viewModel.edits.loans::deleteLoan, onEditLoan = { edit(EditorContent.LoanPlan(it), it.id) },
                    onDeleteLoanPayment = viewModel.edits.loans::deleteLoanPayment,
                    onEditLoanPayment = { loan, payment -> edit(EditorContent.Payment(loan, payment), payment.id) },
                    onDeleteInvestmentEntry = viewModel.edits.investments::deleteInvestmentEntry,
                    onEditInvestmentEntry = { edit(investmentEditor(it, state), it.id) },
                    history = { type, id -> viewModel.recordHistory(type, id) }
                )
                AppTab.REPORTS -> ReportsScreen(state, Modifier.padding(padding), requestedReportScope) { requestedReportScope = null }
                AppTab.INVESTMENTS -> InvestmentsScreen(state, viewModel, Modifier.padding(padding))
                AppTab.GROUPS -> GroupsScreen(
                    state = state, modifier = Modifier.padding(padding), selectedGroupId = selectedGroupId,
                    onSelectGroup = { selectedGroupId = it }, onBack = { selectedGroupId = null },
                    onCreate = viewModel.edits.groups::createGroup, onDelete = viewModel.edits.groups::deleteGroup,
                    onSaveSharedEntry = viewModel.edits.groups::saveSharedEntry, onDeleteSharedEntry = viewModel.edits.groups::deleteSharedEntry,
                    onSettle = viewModel.edits.groups::addSettlement,
                    onSaveExpenseSet = viewModel.edits.budgets::saveExpenseSet, onDeleteExpenseSet = viewModel.edits.budgets::deleteExpenseSet,
                    onAddToExpenseSet = { setId -> edit(EditorContent.Entry(expenseSetId = setId)) },
                    onEditTransaction = { edit(EditorContent.Entry(it), it.id) },
                    onOpenReport = { type, id -> requestedReportScope = type to id; tab = AppTab.REPORTS },
                    serverUrl = viewModel.serverUrl(), onInvite = viewModel::createGroupInvite,
                    onScanQr = { scanning = true }
                )
                    AppTab.SETTINGS -> SettingsScreen(
                        state, viewModel, Modifier.padding(padding), activeLink,
                        onBack = { tab = AppTab.HOME },
                        onLinkConsumed = {
                            if (scannedLink != null) scannedLink = null else onLinkConsumed()
                        },
                        onScanQr = { scanning = true }
                    )
                }
                }
            }
            SectionMenu(
                visible = sectionMenu && showDock,
                current = tab,
                sections = AppTab.entries,
                badges = emptyMap(),
                onSelect = ::openTab,
                onDismiss = { sectionMenu = false }
            )
            if (showDock) {
                GlassDock(
                    current = tab,
                    sections = bottomDestinations,
                    backdrop = backdrop,
                    menuOpen = sectionMenu,
                    onToggleMenu = { sectionMenu = !sectionMenu },
                    onSwipe = { step ->
                        val index = bottomDestinations.indexOf(tab).coerceAtLeast(0)
                        openTab(bottomDestinations[(index + step).coerceIn(0, bottomDestinations.lastIndex)])
                    },
                    onAsk = { viewModel.refreshAssistantRuntime(); assistantOpen = true },
                    onPhoto = { uri -> viewModel.refreshAssistantRuntime(); assistantOpen = true; viewModel.scanAssistantPhoto(uri) },
                    onAdd = { sectionMenu = false; addMenu = true },
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }

        val incomeChoices = (incomeCategories + state.categories.filter { it.type == TransactionType.INCOME && it.active }.map { it.name }).distinctBy { it.lowercase() }
        if (assistantOpen && tab != AppTab.SETTINGS) {
            FinanceAssistantSheet(
                state = assistantState,
                onDismiss = { assistantOpen = false; assistantFading = false },
                onClosing = { assistantFading = true },
                onSend = { viewModel.sendAssistantMessage(it, tab.name) },
                onConfirm = viewModel::confirmAssistantAction,
                onCancel = viewModel::cancelAssistantAction,
                onClear = viewModel::clearAssistantConversation,
                onOpenRuntime = { viewModel.openAssistantRuntime() },
                onSwitchLocation = viewModel::switchAssistantLocation,
                currencyCode = state.currencyCode,
                accounts = state.financialAccounts,
                onPhoto = viewModel::scanAssistantPhoto,
                photos = viewModel.photos,
                onReview = { card -> if (card.source == AssistantEntrySource.PHOTO && card.analysis != null) assistantScanReview = card else editor = editorForCard(card, state) },
                onEditChange = { editor = editorForCard(it, state) },
                onDraftAccount = viewModel::changeAssistantDraftAccount,
                onDraftCategory = viewModel::changeAssistantDraftCategory,
                expenseCategories = state.availableExpenseCategories(),
                incomeCategories = incomeChoices,
                onUndo = viewModel::undoAssistantChange,
                ledger = state,
                // Edit opens the normal editor on the saved record, over the chat.
                onEditSaved = { editor = editorForSaved(it, state) }
            )
        }

        if (addMenu) AddMenuSheet(state.groups.isNotEmpty(), state.expenseSets.isNotEmpty(), { addMenu = false }) { target ->
            addMenu = false
            when (target) {
                AddTarget.PERSONAL -> edit(EditorContent.Entry())
                AddTarget.SCAN_INVOICE -> scanInvoice = true
                AddTarget.SHARED_GROUP -> selectGroup = true
                AddTarget.EXPENSE_SET -> selectExpenseSet = true
                AddTarget.TRANSFER -> edit(EditorContent.Transfer())
                AddTarget.LOAN -> edit(EditorContent.LoanPlan())
                AddTarget.SCHEDULED_PAYMENT -> edit(EditorContent.Schedule())
                AddTarget.INVESTMENT -> tab = AppTab.INVESTMENTS
            }
        }
        if (scanInvoice) {
            InvoiceScannerSheet(
                currencyCode = state.currencyCode,
                categories = state.availableExpenseCategories(),
                incomeCategories = incomeChoices,
                history = state.categoryHistoryExamples(),
                accounts = state.financialAccounts,
                scanMode = state.invoiceScanMode,
                photos = viewModel.photos,
                onDismiss = { scanInvoice = false },
                onSave = viewModel.edits.entries::saveScannedInvoice,
                onSaved = {
                    scanInvoice = false
                    coroutineScope.launch { snackbarHostState.showSnackbar("Invoice saved as one itemized payment") }
                }
            )
        }
        // "Review and edit" on an assistant card opens the normal editor with the prepared values.
        assistantScanReview?.let { draft ->
            InvoiceScannerSheet(
                currencyCode = state.currencyCode,
                categories = state.availableExpenseCategories(),
                incomeCategories = incomeChoices,
                history = state.categoryHistoryExamples(),
                accounts = state.financialAccounts,
                scanMode = state.invoiceScanMode,
                photos = viewModel.photos,
                onDismiss = { assistantScanReview = null },
                onSave = viewModel.edits.entries::saveScannedInvoice,
                onSaved = {
                    assistantScanReview = null
                    viewModel.assistantDraftReviewed(draft.id)
                },
                initialAnalysis = draft.analysis,
                initialAccount = draft.accountId.ifBlank { null }
            )
        }
        if (selectGroup) SelectItemDialog("Choose shared group", state.groups, { it.name }, { selectGroup = false }) { group -> selectGroup = false; edit(EditorContent.Shared(group)) }
        if (selectExpenseSet) SelectItemDialog("Choose expense set", state.expenseSets, { it.name }, { selectExpenseSet = false }) { set -> selectExpenseSet = false; edit(EditorContent.Entry(expenseSetId = set.id)) }
        editor?.let { open ->
            LedgerEditors(open, state, viewModel.edits, onClose = { editor = null }) { before ->
                // The card stays open when the ledger refused the save, for example in a locked month.
                if (open.cardId != null && LedgerRecords.diff(before, viewModel.state.value).isNotEmpty()) viewModel.assistantDraftReviewed(open.cardId, before = before)
            }
        }
        if (scanning) {
            QrScannerScreen(
                onScanned = { link -> scanning = false; scannedLink = link; tab = AppTab.SETTINGS },
                onClose = { scanning = false }
            )
        }
    }
}
