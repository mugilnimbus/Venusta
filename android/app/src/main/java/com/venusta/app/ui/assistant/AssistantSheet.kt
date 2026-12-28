package com.venusta.app.ui.assistant

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.venusta.app.assistant.AssistantEntryDraft
import com.venusta.app.assistant.AssistantUiState
import com.venusta.app.assistant.FinanceAssistantInferenceLocation
import com.venusta.app.assistant.SavedRecordRef
import com.venusta.app.data.FinanceState
import com.venusta.app.data.ScannedPhotos
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.TransactionType
import com.venusta.app.data.expenseCategories
import com.venusta.app.data.incomeCategories
import com.venusta.app.ui.AuroraBackground
import com.venusta.app.ui.GlassIconButton
import com.venusta.app.ui.MicroMotionScreen
import com.venusta.app.ui.auroraGradient
import com.venusta.app.ui.auroraReveal
import com.venusta.app.ui.backdropSource
import com.venusta.app.ui.rememberBackdropState
import com.venusta.app.ui.theme.VenustaVisuals
import kotlinx.coroutines.launch

@Composable
fun FinanceAssistantSheet(
    state: AssistantUiState,
    onDismiss: () -> Unit,
    /** The closing animation started; Home can show its bar underneath. */
    onClosing: () -> Unit = {},
    onSend: (String) -> Unit,
    /** Save, cancel, review and account choice act on one card, named by its draft id. */
    onConfirm: (String) -> Unit,
    onCancel: (String) -> Unit,
    onClear: () -> Unit,
    onOpenRuntime: () -> Unit,
    /** Moves the assistant between this phone and the server. */
    onSwitchLocation: (FinanceAssistantInferenceLocation) -> Unit = {},
    currencyCode: String = "",
    accounts: List<FinancialAccount> = emptyList(),
    onPhoto: (Uri) -> Unit = {},
    /** Holds the photos of the chat, each under the id of its message. */
    photos: ScannedPhotos,
    onReview: (AssistantEntryDraft) -> Unit = {},
    /** Opens the normal editor on a change card's proposed entry or transfer. */
    onEditChange: (AssistantEntryDraft) -> Unit = {},
    onDraftAccount: (draftId: String, accountId: String) -> Unit = { _, _ -> },
    onDraftCategory: (draftId: String, proposal: String, chosen: String) -> Unit = { _, _, _ -> },
    expenseCategories: List<String> = emptyList(),
    incomeCategories: List<String> = emptyList(),
    onEditSaved: (SavedRecordRef) -> Unit = {},
    /** Puts back what an assistant change did, named by the chat message that reported it. */
    onUndo: (String) -> Unit = {},
    /** The ledger as it is now; saved-entry cards read their record from it. */
    ledger: FinanceState? = null
) {
    // Chat moves in small steps (cursor, spinner, streamed words), so a low rate is enough.
    MicroMotionScreen()
    val history by photos.all.collectAsState()
    val withPhoto = remember(history) { history.map { it.id }.toSet() }
    LaunchedEffect(photos) { photos.load() }
    var input by remember { mutableStateOf("") }
    var photoError by remember { mutableStateOf<String?>(null) }
    var showDetails by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    fun submit() {
        val value = input.trim()
        if (value.isNotBlank() && !state.busy) {
            input = ""
            onSend(value)
        }
    }
    val scope = rememberCoroutineScope()
    val onServer = state.remoteConfigured && state.settings.inferenceLocation != FinanceAssistantInferenceLocation.ON_DEVICE
    val voice = rememberVoiceInput({ input }, { input = it }, ::submit, onServer)
    LaunchedEffect(state.messages.size, state.partial) {
        if (state.messages.isNotEmpty()) listState.animateScrollToItem(state.messages.lastIndex)
    }
    // Opening: the page fades in over Home while the message bar stays where the Home bar was;
    // the header drops in and the messages rise towards the bar. Closing plays it backwards.
    val appear = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    // The bar's edge light runs once as the assistant wakes up.
    var waking by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        launch { kotlinx.coroutines.delay(1_400); waking = false }
        appear.animateTo(1f, tween(640, easing = FastOutSlowInEasing))
    }
    fun close() {
        if (closing) return
        closing = true
        if (voice.voice.listening) voice.cancel()
        onClosing()
        scope.launch { appear.animateTo(0f, tween(340, easing = FastOutLinearInEasing)); onDismiss() }
    }
    BackHandler(onBack = ::close)
    val rise = with(LocalDensity.current) { 28.dp.toPx() }
    // The ripple starts at the centre of the message bar: 14 dp above the navigation bar, plus half the bar.
    val navBottom = WindowInsets.navigationBars.getBottom(LocalDensity.current).toFloat()
    val barCentre = with(LocalDensity.current) { 44.dp.toPx() }

    Box(Modifier.fillMaxSize().auroraReveal(appear.value) { w, h -> Offset(w / 2, h - navBottom - barCentre) }) {
        AuroraBackground()
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            Row(
                Modifier.fillMaxWidth()
                    .graphicsLayer { val p = appear.value; alpha = p; translationY = -(1 - p) * rise * .6f }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlassIconButton(onClick = ::close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close assistant", Modifier.size(20.dp)) }
                Spacer(Modifier.width(12.dp))
                Box(Modifier.size(34.dp).background(auroraGradient(), CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp), tint = Color.White)
                }
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text("Assistant", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    EngineSwitch(state, onSwitchLocation)
                }
                if (state.settings.showTechnicalDetails) ContextRing(state.telemetry.estimatedContextTokens, state.telemetry.contextLimit) { showDetails = true }
                IconButton(onClick = onClear, enabled = !state.busy) { Icon(Icons.Default.DeleteSweep, "Clear session", tint = VenustaVisuals.accents.muted) }
            }

            if (!state.inferenceAvailable) {
                Card(Modifier.fillMaxWidth().padding(12.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Install Nimbus AI or sign in to a private Venusta server.", Modifier.weight(1f), color = MaterialTheme.colorScheme.onErrorContainer)
                        TextButton(onClick = onOpenRuntime) { Icon(Icons.AutoMirrored.Filled.OpenInNew, null); Text(" Open") }
                    }
                }
            }

            if (showDetails) TelemetryDialog(state) { showDetails = false }

            // The composer floats over the messages; they scroll behind its frosted glass.
            val chatBackdrop = rememberBackdropState()
            var composerHeight by remember { mutableIntStateOf(0) }
            val density = LocalDensity.current
            Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize()
                    .graphicsLayer {
                        val p = ((appear.value - .2f) / .8f).coerceIn(0f, 1f)
                        alpha = p; translationY = (1 - p) * rise
                    }
                    .backdropSource(chatBackdrop),
                state = listState,
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp + with(density) { composerHeight.toDp() }),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (state.messages.isEmpty()) item(key = "welcome") { ChatWelcome() }
                items(state.messages, key = { it.id }) { ChatMessage(it, state, ledger, onEditSaved, onUndo, photos, withPhoto) }
                items(state.entryDrafts, key = { "draft-${it.id}" }) { draft ->
                    val change = draft.change
                    if (change != null) {
                        ChangeCard(
                            draft, change, state.busy, onSave = { onConfirm(draft.id) }, onCancel = { onCancel(draft.id) },
                            onEdit = if (change.editableInApp) ({ onEditChange(draft) }) else null
                        )
                        return@items
                    }
                    EntryDraftCard(
                        draft, currencyCode, accounts, state.busy,
                        onSave = { onConfirm(draft.id) }, onReview = { onReview(draft) }, onCancel = { onCancel(draft.id) },
                        onAccount = { onDraftAccount(draft.id, it) },
                        categories = if (draft.type == TransactionType.INCOME) incomeCategories else expenseCategories,
                        onCategory = { proposal, chosen -> onDraftCategory(draft.id, proposal, chosen) }
                    )
                }
                if (state.partial.isNotBlank() || state.busy) item(key = "working") { WorkingLine(state.progressLabel) }
                photoError?.let { message -> item(key = "photo-error") { Text(message, color = MaterialTheme.colorScheme.error) } }
                voice.voice.message?.let { message -> item(key = "voice-note") { Text(message, color = MaterialTheme.colorScheme.error) } }
            }

            MessageBar(
                input, { input = it }, ::submit, voice, state.busy, waking, chatBackdrop, onPhoto, { photoError = it },
                Modifier.align(Alignment.BottomCenter).onSizeChanged { composerHeight = it.height }
            )
            }
        }
    }
    }
}
